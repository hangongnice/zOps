import { parseReport, type DiagnosisReport } from './report.ts'
import { containsReportChoices, normalizeReportChoices } from './reportChoices.ts'
import type { UsageStat } from './scenarios'

export interface HostOutcome {
  hostId: number
  name: string
  status: 'ok' | 'failed' | 'skipped' | 'unknown'
  detail: string
}
export function hostOutcomes(value: unknown): HostOutcome[] {
  return Array.isArray(value)
    ? value.filter(
        (row): row is HostOutcome =>
          row != null &&
          Number.isSafeInteger(row.hostId) &&
          typeof row.name === 'string' &&
          typeof row.detail === 'string' &&
          ['ok', 'failed', 'skipped', 'unknown'].includes(row.status)
      )
    : []
}

export type MsgPayload =
  | {
      kind: 'me'
      text: string

      queued?: boolean
    }
  | { kind: 'ai'; text: string }
  | {
      kind: 'expert'
      role: string
      key?: string
      color: string
      text: string
      ok: boolean
      /** 已开始分析、结论还没回来：显示「正在分析…」，收到结论后原地替换 */
      pending?: boolean
    }
  /** AI 给出了部署计划：正文里已显示计划内容，这里只放一行「批准执行」。 */
  | { kind: 'plan-approve'; approved: boolean }
  | { kind: 'sys'; text: string }
  | { kind: 'memory-used'; count: number }
  | { kind: 'memory-referenced'; memories: Array<{ id: number; title: string; revision: number }> }
  | { kind: 'error'; text: string }
  | {
      kind: 'think'
      text: string
      expanded: boolean
    }
  | {
      kind: 'report'
      report: DiagnosisReport
      reportId?: number | string
      remediation?: StoredRemediation
      fixExecuted: boolean
      fixOutcome?: { stage: string; text: string }
    }
  | {
      kind: 'review'
      risk: string
      allow: boolean
      reason: string
    }
  | {
      kind: 'stats'
      usage: UsageStat
      rounds: number
      totalMs: number
    }
  | {
      kind: 'tool'
      callId: string
      name: string
      command: string
      purpose: string
      exitCode: number | null
      ok: boolean
      execMs: number
      stdout: string
      hostOutcomes?: HostOutcome[]
      stderr: string
      errorMessage: string
      done: boolean
      cancelled?: boolean
      auditUnconfirmed?: boolean
      hostId?: number | null
      /**
       * 护栏判定的性质：true=只读命令，false=写操作。
       * 缺省（undefined）表示未知 —— 老会话历史里没有这个字段，
       * 人工审批通行的命令也不发 ToolCall 事件。
       */
      readOnly?: boolean
    }
  | {
      kind: 'subagent'
      /** 服务端生成的诊断专家 id，用于把 STARTED 与 FINISHED 合并成一张卡片 */
      key: string
      role: string
      task: string
      status: string
      summary: string
      error: string
      durationMs: number
    }

export interface StoredEvent {
  id: number
  type: string
  data: Record<string, unknown>
}
export interface StoredRemediation {
  reportId: number | string
  stage: string
  message: string
  fix?: { exitCode?: number; stdout?: string; stderr?: string; errorMessage?: string }
  verify?: { exitCode?: number; stdout?: string; stderr?: string; errorMessage?: string }
}
type Tool = Extract<MsgPayload, { kind: 'tool' }>

function readStoredJson(text: unknown): unknown {
  if (typeof text !== 'string') return null
  try {
    return JSON.parse(text)
  } catch {
    return null
  }
}

function newTool(id: unknown, name: unknown, args: Record<string, unknown>): Tool | undefined {
  try {
    return {
      kind: 'tool',
      callId: String(id || ''),
      name: String(name || ''),
      command: String(args.command || ''),
      purpose: String(args.purpose || ''),
      hostId: args.hostId == null ? null : Number(args.hostId),
      done: false,
      ok: false,
      exitCode: null,
      execMs: 0,
      stdout: '',
      stderr: '',
      errorMessage: ''
    }
  } catch {
    // 合法 JSON 的字段也可能无法转成字符串或数字，只丢弃当前项。
    return undefined
  }
}

function compatible(tool: Tool, { name, command, hostId }: Tool) {
  return (!name || !tool.name || tool.name === name) &&
    (!command || !tool.command || tool.command === command) &&
    (hostId == null || tool.hostId == null || tool.hostId === hostId)
}

function unconfirmed(tool: Tool, cancelled = false) {
  if (tool.done) return
  tool.done = true
  if (cancelled) tool.cancelled = true
  tool.errorMessage = cancelled ? '任务已停止，执行结果未确认' : '执行结果未确认，请核对实际状态'
}

function append(groups: Map<string, Tool[]>, key: string, tool: Tool) {
  const list = groups.get(key)
  if (list) list.push(tool)
  else groups.set(key, [tool])
}

// 消息和事件可能各自缺段。只合并双向唯一匹配的调用，缺失的命令视为通配。
function uniqueCall(tools: Tool[]) {
  const commands = new Map<string, Tool[]>()
  for (const tool of tools) append(commands, tool.command, tool)
  return (query: Tool) => {
    let found: Tool | undefined
    const lists = query.command ? [commands.get(query.command), commands.get('')] : [tools]
    for (const list of lists) {
      for (const tool of list || []) {
        if (!compatible(tool, query)) continue
        if (found) return
        found = tool
      }
    }
    return found
  }
}

export function restoreSessionHistory(
  messages: Array<Record<string, unknown>>,
  events: StoredEvent[] = [],
  remediations: StoredRemediation[] = [],
  materialOnly = false
): MsgPayload[] {
  const waiting = new Map<string, Tool[]>()
  function take(id: string, name: string) {
    const list = waiting.get(id)
    if (!list) return
    if (list.length === 1) {
      const tool = list[0]
      if (name && tool.name && tool.name !== name) return
      waiting.delete(id)
      return tool
    }
    const matches = name ? list.filter(t => !t.name || t.name === name) : list
    if (!matches.length) return
    if (matches.length === 1) return list.splice(list.indexOf(matches[0]), 1)[0]
    // 回执无法区分同名旧调用。保留两个候选证明歧义，另留最新调用接收迟到的判定。
    const counts = new Map<string, number>()
    for (const tool of matches) unconfirmed(tool)
    waiting.set(id, list.filter((tool, i) => {
      if (!tool.done || i === list.length - 1) return true
      const count = counts.get(tool.name) || 0
      if (count === 2) return false
      counts.set(tool.name, count + 1)
      return true
    }))
  }

  const declarations = new Map<string, Tool[]>()
  const callsByMessage = new Map<Record<string, unknown>, Tool[]>()
  for (const message of messages) {
    if (message.role === 'tool') {
      if (message.withoutCall === true) continue
      const tool = take(String(message.toolCallId || ''), '')
      if (!tool) continue
      const text = String(message.content || '')
      const code = /退出码[：:]\s*(-?\d+)/.exec(text)
      tool.done = true
      tool.exitCode = code ? Number(code[1]) : null
      if (text.startsWith('命令已取消') || text.startsWith('任务已停止')) tool.cancelled = true
      tool.ok = tool.exitCode === 0 && !tool.cancelled
      tool.execMs = Number(/耗时\s*(\d+)ms/.exec(text)?.[1] || 0)
      tool.stdout = text
      if (!code) tool.errorMessage = '历史工具返回值；请根据原始输出判断'
      continue
    }
    if (!message.toolCallsJson) continue
    const calls = readStoredJson(message.toolCallsJson)
    if (!Array.isArray(calls)) continue
    const declared: Tool[] = []
    for (const call of calls) {
      if (typeof call?.id !== 'string') continue
      const raw = call.function?.arguments
      const args = typeof raw === 'string' ? readStoredJson(raw) : raw ?? {}
      if (!args || typeof args !== 'object' || Array.isArray(args)) continue
      const tool = newTool(call.id, call.function?.name, args)
      if (!tool) continue
      declared.push(tool)
      append(declarations, tool.callId, tool)
      append(waiting, tool.callId, tool)
    }
    callsByMessage.set(message, declared)
  }

  waiting.clear()
  // 旧记录按事件 ID 配对工具回执，保留报告和其他内容原有的展示次序。
  let order: number[] | undefined
  if (!events.every((e, i) => !i || e.id > events[i - 1].id)) {
    const unique = new Map<number, number>()
    events.forEach((e, i) => { if (!unique.has(e.id)) unique.set(e.id, i) })
    order = [...unique.values()].sort((a, b) => events[a].id - events[b].id)
  }
  const eventCalls: (Tool | undefined)[] = []
  const groups = new Map<string, Tool[]>()
  const active = new Set<Tool>()
  for (let pos = 0; pos < (order?.length ?? events.length); pos++) {
    const i = order ? order[pos] : pos
    const event = events[i]
    const p = event.data
    if (event.type === 'ToolCall') {
      const call = newTool(p.callId, p.toolName, p)
      if (!call) continue
      const { callId: id, name, command, hostId } = call
      const candidates = waiting.get(id)
      let tool = candidates?.at(-1)
      const decision = p.pending === false || (p.pending == null && typeof p.readOnly === 'boolean')
      if (decision && candidates && candidates.length > 1) {
        // 取消后的判定可能晚于同号的其他调用，只合并唯一匹配的待判定项。
        const matches = candidates.filter(t => t.readOnly == null && compatible(t, call))
        if (matches.length > 1) continue
        if (matches.length === 1) tool = matches[0]
      }
      const lateDecision = decision && tool?.readOnly == null
      if (!tool || (tool.done && !lateDecision) || !compatible(tool, call)) {
        tool = call
        eventCalls[i] = tool
        append(waiting, id, tool)
        if (declarations.has(id)) append(groups, id, tool)
        active.add(tool)
      } else {
        tool.name ||= name
        if (hostId != null) tool.hostId = hostId
        if (command) tool.command = command
        if (call.purpose) tool.purpose = call.purpose
      }
      // pending 事件尚无可靠的护栏判定。
      if (p.pending !== true) tool.readOnly = p.readOnly === true
    } else if (event.type === 'ToolResult') {
      if (p.withoutCall === true) continue
      const tool = take(String(p.callId || ''), String(p.toolName || ''))
      if (!tool) continue
      active.delete(tool)
      tool.done = true
      tool.errorMessage = String(p.errorMessage || '')
      tool.cancelled = tool.errorMessage.startsWith('命令已取消') || tool.errorMessage.startsWith('任务已停止')
      tool.exitCode = p.exitCode == null ? null : Number(p.exitCode)
      tool.ok = p.ok === true && !tool.cancelled && (tool.exitCode == null || tool.exitCode === 0)
      if (typeof p.auditUnconfirmed === 'boolean') tool.auditUnconfirmed = p.auditUnconfirmed
      tool.execMs = Number(p.durationMs || 0)
      tool.stdout = String(p.stdout || '')
      tool.stderr = String(p.stderr || '')
      if (Array.isArray(p.hostOutcomes)) tool.hostOutcomes = hostOutcomes(p.hostOutcomes)
    } else if (event.type === 'Cancelled' || event.type === 'Failed') {
      for (const tool of active) unconfirmed(tool, event.type === 'Cancelled')
      active.clear()
    }
  }

  const matched = new Map<Tool, Tool>()
  for (const [id, group] of groups) {
    const declared = declarations.get(id)!
    const partial = declared.length !== group.length
    const declarationFor = partial && uniqueCall(declared)
    const eventFor = partial && uniqueCall(group)
    for (const [index, tool] of group.entries()) {
      const item = declarationFor ? declarationFor(tool) : declared[index]
      if (!item || (eventFor && eventFor(item) !== tool)) continue
      if (!compatible(item, tool)) continue
      if (!tool.done && item.done) {
        tool.done = true
        tool.ok = item.ok
        if (item.cancelled) tool.cancelled = true
        tool.exitCode = item.exitCode
        tool.stdout = item.stdout
        tool.execMs = item.execMs
        tool.errorMessage = item.errorMessage
      }
      tool.name ||= item.name
      tool.command ||= item.command
      tool.purpose ||= item.purpose
      tool.hostId ??= item.hostId
      matched.set(item, tool)
    }
  }
  const reports = events.filter((e) => e.type === 'Report')
  const reportFromEvent = (event: StoredEvent): DiagnosisReport => {
    const p = event.data
    return {
      severity: String(p.severity || 'unknown') as DiagnosisReport['severity'],
      rootCause: String(p.rootCause || ''),
      evidence: String(p.evidence || ''),
      fixCommand: String(p.fixCommand || ''),
      verify: String(p.verify || ''),
      verifyExpected: String(p.verifyExpected || ''),
      options: Array.isArray(p.options) ? p.options.map(String) : [],
      recommend: String(p.recommend || '')
    }
  }
  const outcomes = new Map(remediations.map((r) => [r.reportId, r]))
  const out: MsgPayload[] = []
  const shown = new Set<Tool>()
  const showTool = (tool: Tool) => {
    if (matched.size) {
      if (shown.has(tool)) return
      shown.add(tool)
    }
    out.push(tool)
  }
  const shownEvents = new Set<number>()
  let nextEvent = 0
  const showEventsThrough = (lastId = Number.POSITIVE_INFINITY) => {
    for (let i = nextEvent; i < events.length; i++) {
      const event = events[i]
      if (!order) {
        if (event.id > lastId) break
        nextEvent++
      } else {
        if (event.id > lastId || shownEvents.has(event.id)) continue
        shownEvents.add(event.id)
      }
      const tool = eventCalls[i]
      if (tool) showTool(tool)
      const p = event.data
      if (event.type === 'ExpertOpinion')
        out.push({
          kind: 'expert',
          role: String(p.role || '专家'),
          key: String(p.roleKey || ''),
          color: String(p.color || '#64748b'),
          text: String(p.text || ''),
          ok: p.ok !== false
        })
      if (event.type === 'Failed') out.push({ kind: 'error', text: String(p.message || '诊断未完成') })
      if (event.type === 'Cancelled') out.push({ kind: 'sys', text: String(p.message || '已停止') })
      if (event.type === 'MemoryUsed' && Number(p.count) > 0) {
        out.push({ kind: 'memory-used', count: Number(p.count) })
      }
      if (event.type === 'MemoryReferenced' && Array.isArray(p.memories)) {
        out.push({
          kind: 'memory-referenced',
          memories: p.memories as Array<{ id: number; title: string; revision: number }>
        })
      }
    }
  }
  const showReport = (report: DiagnosisReport, event?: StoredEvent) => {
    const reportId = event?.data.reportId as number | string | undefined
    const outcome = reportId == null ? undefined : outcomes.get(reportId)
    const attempted = !!outcome && !['NEEDS_APPROVAL', 'BLOCKED'].includes(outcome.stage)
    out.push({
      kind: 'report',
      report,
      reportId,
      remediation: outcome,
      fixExecuted: attempted || event?.data.fixExecuted === true,
      fixOutcome: outcome ? { stage: outcome.stage.toLowerCase(), text: outcome.message } : undefined
    })
    if (outcome) {
      for (const [label, result] of [
        ['修复', outcome.fix],
        ['复查', outcome.verify]
      ] as const) {
        if (result)
          out.push({
            kind: 'sys',
            text:
              label +
              '退出码：' +
              (result.exitCode ?? '未知') +
              '\n' +
              [result.stdout, result.stderr, result.errorMessage].filter(Boolean).join('\n')
          })
      }
    }
  }
  for (const message of messages) {
    for (const tool of callsByMessage.get(message) || []) showTool(matched.get(tool) || tool)
    const role = String(message.role || '')
    const text = String(message.content || '').trim()
    if (role === 'user' && text) out.push({ kind: 'me', text })
    if (role !== 'assistant') continue
    if (message.reasoningContent)
      out.push({ kind: 'think', text: String(message.reasoningContent), expanded: false })
    if (!text) continue
    if (materialOnly) {
      out.push({ kind: 'ai', text })
      continue
    }
    const { clean, report } = parseReport(text)
    if (clean) out.push({ kind: 'ai', text: clean })
    if (!report && !text.includes('```')) continue
    const index = reports.findIndex(e => report
      ? e.data.rootCause === report.rootCause && e.data.fixCommand === report.fixCommand
      : containsReportChoices(text, reportFromEvent(e))
    )
    const event = index >= 0 ? reports.splice(index, 1)[0] : undefined
    if (event) showEventsThrough(event.id)
    if (report) showReport(report, event)
    else if (event) showReport(reportFromEvent(event), event)
  }
  // 结论已落库但 transcript 未完成写入时，也能恢复结论与修复任务。
  for (const event of reports) {
    showEventsThrough(event.id)
    showReport(reportFromEvent(event), event)
  }
  showEventsThrough()

  normalizeReportChoices(out)
  return out
}

import { parseReport, type DiagnosisReport } from './report'
import { containsReportChoices, normalizeReportChoices } from './reportChoices'
import type { UsageStat } from '@/api/agent'

export interface HostOutcome { hostId: number; name: string; status: 'ok' | 'failed' | 'skipped' | 'unknown'; detail: string }
export function hostOutcomes(value: unknown): HostOutcome[] {
  return Array.isArray(value) ? value.filter((row): row is HostOutcome => row != null && Number.isSafeInteger(row.hostId)
    && typeof row.name === 'string' && typeof row.detail === 'string' && ['ok','failed','skipped','unknown'].includes(row.status)) : []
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
      reportId?: number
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
      unconfirmed?: boolean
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


export interface StoredEvent { id: number; type: string; data: Record<string, unknown> }
export interface StoredRemediation {
  reportId: number; stage: string; message: string
  fix?: { exitCode?: number; stdout?: string; stderr?: string; errorMessage?: string }
  verify?: { exitCode?: number; stdout?: string; stderr?: string; errorMessage?: string }
}
type Tool = Extract<MsgPayload, { kind: 'tool' }>

export function markUnconfirmed(tool: Tool) {
  if (tool.done) return
  tool.done = true
  tool.unconfirmed = true
  tool.errorMessage = '未收到完整执行结果，请先核对远端状态，避免重复执行。'
}

export function sameTool(tool: Tool, name: string, command: string, hostId?: number | null) {
  return (!name || !tool.name || tool.name === name)
    && (!command || !tool.command || tool.command === command)
    && (hostId == null || tool.hostId == null || tool.hostId === hostId)
}

// undefined 表示没有开始记录，null 表示判定有歧义，不能再建一张卡。
export function decisionTarget<T extends Tool>(pending: ReadonlySet<T> | undefined,
  command: string, hostId: number | null, turn?: ReadonlySet<T>) {
  if (!pending) return
  let match: T | undefined
  let latest: T | undefined
  for (const tool of pending) {
    if (turn && !turn.has(tool)) continue
    latest = tool
    if (tool.readOnly != null || (tool.done && !tool.unconfirmed)) continue
    if (!sameTool(tool, 'exec_command', command, hostId)) continue
    if (match) return null
    match = tool
  }
  if (match) return match
  // 当前调用重复补发已有判定时保留原卡，不能跨过其他工具。
  if (latest && !latest.done && sameTool(latest, 'exec_command', command, hostId)) return latest
}

// 回执没有轮次或命令。若旧调用也在等回执，不能凭同一个 ID 把成功归给新调用。
export function receiptTarget(tools: Iterable<MsgPayload>, id: string, name: string) {
  const candidates: Tool[] = []
  for (const tool of tools) {
    if (tool.kind !== 'tool' || tool.callId !== id || !sameTool(tool, name, '')) continue
    if (!tool.done || tool.unconfirmed) candidates.push(tool)
  }
  if (candidates.length === 1) return candidates[0]
  for (const tool of candidates) markUnconfirmed(tool)
}

function append<T>(groups: Map<string, T[]>, key: string, value: T) {
  const group = groups.get(key)
  if (group) group.push(value)
  else groups.set(key, [value])
}

// 截断时按命令缩小候选范围；缺失的命令仍按通配处理。
function uniqueMatch(tools: Tool[]) {
  const commands = new Map<string, Tool[]>()
  for (const tool of tools) append(commands, tool.command, tool)
  return (query: Tool) => {
    let match: Tool | undefined
    const buckets = query.command ? [commands.get(query.command), commands.get('')] : [tools]
    for (const bucket of buckets) for (const tool of bucket || []) {
      if (!sameTool(tool, query.name, query.command, query.hostId)) continue
      if (match) return
      match = tool
    }
    return match
  }
}

export function restoreSessionHistory(
  messages: Array<Record<string, unknown>>,
  events: StoredEvent[] = [],
  remediations: StoredRemediation[] = [],
  materialOnly = false,
): MsgPayload[] {
  const waiting = new Map<string, Set<Tool>>()
  function track(tool: Tool, groups: Map<string, Tool[]>) {
    const id = tool.callId
    append(groups, id, tool)
    if (!waiting.has(id)) waiting.set(id, new Set())
    waiting.get(id)!.add(tool)
  }
  function take(id: string, name: string) {
    const pending = waiting.get(id)
    if (!pending) return
    const tool = receiptTarget(pending, id, name)
    if (tool) pending.delete(tool)
    return tool
  }
  const declarations = new Map<string, Tool[]>()
  const callsByMessage = new Map<Record<string, unknown>, Tool[]>()
  for (const message of messages) {
    if (message.role === 'tool') {
      const id = String(message.toolCallId || '')
      const tool = take(id, '')
      if (!tool) continue
      const text = String(message.content || '')
      const code = /退出码[：:]\s*(-?\d+)/.exec(text)
      tool.done = true
      tool.exitCode = code ? Number(code[1]) : null
      tool.ok = tool.exitCode === 0
      tool.execMs = Number(/耗时\s*(\d+)ms/.exec(text)?.[1] || 0)
      tool.stdout = text
      if (!code) tool.errorMessage = '历史工具返回值；请根据原始输出判断'
      continue
    }
    if (!message.toolCallsJson) continue
    let calls: unknown
    try { calls = JSON.parse(String(message.toolCallsJson)) } catch { continue }
    if (!Array.isArray(calls)) continue
    const declared: Tool[] = []
    for (const call of calls) {
      if (typeof call?.id !== 'string') continue
      try {
        const raw = call.function?.arguments
        const args = typeof raw === 'string' ? JSON.parse(raw) : raw ?? {}
        if (!args || typeof args !== 'object' || Array.isArray(args)) continue
        const hostId = args.hostId == null ? null : Number(args.hostId)
        const tool: Tool = { kind: 'tool', callId: call.id, name: String(call.function?.name || ''),
          command: String(args.command || ''), purpose: String(args.purpose || ''),
          hostId, done: false, ok: false, exitCode: null, execMs: 0,
          stdout: '', stderr: '', errorMessage: '' }
        declared.push(tool)
        track(tool, declarations)
      } catch { /* 单条损坏的参数不影响同批其余调用。 */ }
    }
    callsByMessage.set(message, declared)
  }
  waiting.clear()
  const eventCalls = new Map<number, Tool>()
  const groups = new Map<string, Tool[]>()
  const pendingTools = new Set<Tool>()
  const unique = new Map<number, StoredEvent>()
  for (const event of events) if (!unique.has(event.id)) unique.set(event.id, event)
  const ordered = [...unique.values()].sort((a, b) => a.id - b.id)
  for (const event of ordered) {
    const p = event.data
    const id = String(p.callId || '')
    const name = String(p.toolName || '')
    if (event.type === 'ToolCall') {
      const command = String(p.command || '')
      const hostId = p.hostId == null ? null : Number(p.hostId)
      const decision = name === 'exec_command' && p.pending === false
      let tool = decision ? decisionTarget(waiting.get(id), command, hostId) : groups.get(id)?.at(-1)
      if (tool === null) continue
      if (!tool || (!decision && tool.done) || !sameTool(tool, name, command, hostId)) {
        tool = { kind: 'tool', callId: id, name, command, purpose: String(p.purpose || ''), hostId,
          done: false, ok: false, exitCode: null, execMs: 0, stdout: '', stderr: '', errorMessage: '' }
        track(tool, groups)
        pendingTools.add(tool)
      }
      eventCalls.set(event.id, tool)
      // pending 的那条是「刚开跑、护栏未判」，readOnly 不可信；
      // 只有执行完补发的第二条才带真实判定，用它覆盖。
      Object.assign(tool, {
        hostId: p.hostId == null ? tool.hostId : Number(p.hostId),
        command: String(p.command || tool.command),
        purpose: String(p.purpose || tool.purpose),
        ...(p.pending === true ? {} : { readOnly: p.readOnly === true }),
      })
    } else if (event.type === 'ToolResult') {
      if (p.withoutCall === true) continue
      const tool = take(id, name)
      if (!tool) continue
      pendingTools.delete(tool)
      Object.assign(tool, { done: true, ok: p.ok === true,
        unconfirmed: false, auditUnconfirmed: p.auditUnconfirmed === true,
        cancelled: String(p.errorMessage || '').startsWith('命令已取消') || String(p.errorMessage || '').startsWith('任务已停止'),
        exitCode: p.exitCode == null ? null : Number(p.exitCode), execMs: Number(p.durationMs || 0),
        stdout: String(p.stdout || ''), stderr: String(p.stderr || ''), errorMessage: String(p.errorMessage || ''),
        ...(Array.isArray(p.hostOutcomes) ? {hostOutcomes:hostOutcomes(p.hostOutcomes)} : {}) })
    } else if (event.type === 'Cancelled' || event.type === 'Failed') {
      for (const tool of pendingTools) {
        if (event.type === 'Failed') markUnconfirmed(tool)
        else Object.assign(tool, {
          done: true, cancelled: true, unconfirmed: true, errorMessage: '任务已停止，执行结果未确认',
        })
      }
      pendingTools.clear()
    }
  }
  // 两条记录流独立落库。按出现顺序匹配，缺段时只接纳唯一兼容的声明。
  const matched = new Map<Tool, Tool>()
  for (const [id, group] of groups) {
    const declared = declarations.get(id)
    if (!declared) continue
    const partial = declared.length !== group.length
    const declarationFor = partial && uniqueMatch(declared)
    const eventFor = partial && uniqueMatch(group)
    for (const [index, tool] of group.entries()) {
      const item = declarationFor ? declarationFor(tool) : declared[index]
      if (!item || (eventFor && eventFor(item) !== tool) || !sameTool(item, tool.name, tool.command, tool.hostId)) continue
      if (!tool.done && item.done) Object.assign(tool, { done: true, ok: item.ok, exitCode: item.exitCode,
        stdout: item.stdout, execMs: item.execMs, errorMessage: item.errorMessage })
      tool.command ||= item.command
      tool.name ||= item.name
      tool.purpose ||= item.purpose
      tool.hostId ??= item.hostId
      matched.set(item, tool)
    }
  }
  const reports = new Set(ordered.filter(e => e.type === 'Report'))
  const bySummary = new Map<string, StoredEvent[]>()
  const summaryKey = (root: unknown, fix: unknown) => JSON.stringify([root, fix])
  for (const event of [...reports].reverse()) {
    const key = summaryKey(event.data.rootCause, event.data.fixCommand)
    append(bySummary, key, event)
  }
  const reportFromEvent = (event: StoredEvent): DiagnosisReport => {
    const p = event.data
    return {
      severity: String(p.severity || 'unknown') as DiagnosisReport['severity'],
      rootCause: String(p.rootCause || ''), evidence: String(p.evidence || ''),
      fixCommand: String(p.fixCommand || ''), verify: String(p.verify || ''),
      verifyExpected: String(p.verifyExpected || ''),
      options: Array.isArray(p.options) ? p.options.map(String) : [],
      recommend: String(p.recommend || ''),
    }
  }
  const outcomes = new Map(remediations.map((r) => [r.reportId, r]))
  const out: MsgPayload[] = []
  const shownTools = new Set<Tool>()
  const showTool = (tool?: Tool) => {
    if (tool && !shownTools.has(tool)) { out.push(tool); shownTools.add(tool) }
  }
  let cursor = 0
  const showEventsThrough = (lastId = Number.POSITIVE_INFINITY) => {
    while (cursor < ordered.length && ordered[cursor].id <= lastId) {
      const event = ordered[cursor++]
      const p = event.data
      if (event.type === 'ToolCall') showTool(eventCalls.get(event.id))
      if (event.type === 'ExpertOpinion') out.push({ kind: 'expert',
        role: String(p.role || '专家'), key: String(p.roleKey || ''),
        color: String(p.color || '#64748b'), text: String(p.text || ''), ok: p.ok !== false })
      if (event.type === 'Failed') out.push({ kind: 'error', text: String(p.message || '诊断未完成') })
      if (event.type === 'Cancelled') out.push({ kind: 'sys', text: String(p.message || '已停止') })
      if (event.type === 'MemoryUsed' && Number(p.count) > 0) {
        out.push({ kind: 'memory-used', count: Number(p.count) })
      }
      if (event.type === 'MemoryReferenced' && Array.isArray(p.memories)) {
        out.push({ kind: 'memory-referenced', memories: p.memories as Array<{ id: number; title: string; revision: number }> })
      }
    }
  }
  const showReport = (report: DiagnosisReport, event?: StoredEvent) => {
    const reportId = event?.id
    const outcome = reportId == null ? undefined : outcomes.get(reportId)
    const attempted = !!outcome && !['NEEDS_APPROVAL', 'BLOCKED'].includes(outcome.stage)
    out.push({ kind: 'report', report, reportId, remediation: outcome,
      fixExecuted: attempted || event?.data.fixExecuted === true,
      fixOutcome: outcome ? { stage: outcome.stage.toLowerCase(), text: outcome.message } : undefined })
    if (outcome) {
      for (const [label, result] of [['修复', outcome.fix], ['复查', outcome.verify]] as const) {
        if (result) out.push({ kind: 'sys', text: label + '退出码：' + (result.exitCode ?? '未知') + '\n'
          + [result.stdout, result.stderr, result.errorMessage].filter(Boolean).join('\n') })
      }
    }
  }
  for (const message of messages) {
    for (const tool of callsByMessage.get(message) || []) showTool(matched.get(tool) || tool)
    const role = String(message.role || '')
    const text = String(message.content || '').trim()
    if (role === 'user' && text) out.push({ kind: 'me', text })
    if (role !== 'assistant') continue
    if (message.reasoningContent) out.push({ kind: 'think', text: String(message.reasoningContent), expanded: false })
    if (!text) continue
    if (materialOnly) {
      out.push({ kind: 'ai', text })
      continue
    }
    const {clean, report} = parseReport(text)
    if (clean) out.push({ kind: 'ai', text: clean })
    let event: StoredEvent | undefined
    if (!report) {
      if (!/```(?:genui|dsh-ui)/i.test(text)) continue
      for (const candidate of reports) {
        if (containsReportChoices(text, reportFromEvent(candidate))) {
          event = candidate
          break
        }
      }
      if (!event) continue
    } else {
      const matches = bySummary.get(summaryKey(report.rootCause, report.fixCommand))
      while (matches?.length && !event) {
        const candidate = matches.pop()!
        if (reports.has(candidate)) event = candidate
      }
    }
    if (event) {
      reports.delete(event)
      showEventsThrough(event.id)
    }
    showReport(report ?? reportFromEvent(event!), event)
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


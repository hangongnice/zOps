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

export function restoreSessionHistory(
  messages: Array<Record<string, unknown>>,
  events: StoredEvent[] = [],
  remediations: StoredRemediation[] = [],
  materialOnly = false,
): MsgPayload[] {
  const declarations = new Map<string, Tool[]>()
  const callsByMessage = new Map<Record<string, unknown>, Tool[]>()
  for (const message of messages) {
    if (message.role === 'tool') {
      const id = String(message.toolCallId || '')
      const tool = receiptTarget(declarations.get(id) || [], id, '')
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
    try {
      const calls = JSON.parse(String(message.toolCallsJson)) as Array<{
        id: string; function?: { name?: string; arguments?: string | Record<string, unknown> }
      }>
      const declared: Tool[] = []
      for (const call of calls) {
        const args = typeof call.function?.arguments === 'string'
          ? JSON.parse(call.function.arguments) : call.function?.arguments || {}
        const hostId = args.hostId == null ? null : Number(args.hostId)
        const tool: Tool = { kind: 'tool', callId: call.id, name: call.function?.name || '',
          command: String(args.command || ''), purpose: String(args.purpose || ''),
          hostId, done: false, ok: false, exitCode: null, execMs: 0,
          stdout: '', stderr: '', errorMessage: '' }
        declared.push(tool)
        const group = declarations.get(call.id) || []
        group.push(tool)
        declarations.set(call.id, group)
      }
      callsByMessage.set(message, declared)
    } catch { /* 旧记录格式损坏时保留其他消息 */ }
  }
  const eventCalls = new Map<number, Tool>()
  const groups = new Map<string, Tool[]>()
  const pendingTools = new Set<Tool>()
  const seen = new Set<number>()
  for (const event of events) {
    if (seen.has(event.id)) continue
    seen.add(event.id)
    const p = event.data
    const id = String(p.callId || '')
    const name = String(p.toolName || '')
    if (event.type === 'ToolCall') {
      const group = groups.get(id) || []
      const command = String(p.command || '')
      const hostId = p.hostId == null ? null : Number(p.hostId)
      let tool = group.at(-1)
      if (!tool || tool.done || !sameTool(tool, name, command, hostId)) {
        tool = { kind: 'tool', callId: id, name, command, purpose: String(p.purpose || ''), hostId,
          done: false, ok: false, exitCode: null, execMs: 0, stdout: '', stderr: '', errorMessage: '' }
        group.push(tool)
        groups.set(id, group)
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
      const tool = receiptTarget(groups.get(id) || [], id, name)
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
    const declared = declarations.get(id) || []
    for (const [index, tool] of group.entries()) {
      const compatible = (item: Tool) => sameTool(item, tool.name, tool.command, tool.hostId)
      let item = declared[index]
      if (declared.length !== group.length) {
        const options = declared.filter(compatible)
        if (options.length !== 1) continue
        item = options[0]!
        if (group.filter(other => sameTool(item, other.name, other.command, other.hostId)).length !== 1) continue
      }
      if (!item || !compatible(item) || matched.has(item)) continue
      if (!tool.done && item.done) Object.assign(tool, { done: true, ok: item.ok, exitCode: item.exitCode,
        stdout: item.stdout, execMs: item.execMs, errorMessage: item.errorMessage })
      tool.command ||= item.command
      tool.name ||= item.name
      tool.purpose ||= item.purpose
      tool.hostId ??= item.hostId
      matched.set(item, tool)
    }
  }
  const reports = events.filter((e) => e.type === 'Report').slice()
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
  const shownEvents = new Set<number>()
  const showEventsThrough = (lastId = Number.POSITIVE_INFINITY) => {
    for (const event of events) {
      if (event.id > lastId || shownEvents.has(event.id)) continue
      shownEvents.add(event.id)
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
    if (!report) {
      const index = reports.findIndex(event => containsReportChoices(text, reportFromEvent(event)))
      if (index >= 0) {
        const event = reports.splice(index, 1)[0]!
        showEventsThrough(event.id)
        showReport(reportFromEvent(event), event)
      }
      continue
    }
    const index = reports.findIndex((e) => e.data.rootCause === report.rootCause && e.data.fixCommand === report.fixCommand)
    const event = index >= 0 ? reports.splice(index, 1)[0] : undefined
    if (event) showEventsThrough(event.id)
    showReport(report, event)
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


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

export function restoreSessionHistory(
  messages: Array<Record<string, unknown>>,
  events: StoredEvent[] = [],
  remediations: StoredRemediation[] = [],
  materialOnly = false
): MsgPayload[] {
  const tools = new Map<string, Tool>()
  const callsByMessage = new Map<Record<string, unknown>, string[]>()
  for (const message of messages) {
    if (!message.toolCallsJson) continue
    try {
      const calls = JSON.parse(String(message.toolCallsJson)) as Array<{
        id: string
        function?: { name?: string; arguments?: string | Record<string, unknown> }
      }>
      const ids: string[] = []
      for (const call of calls) {
        const args =
          typeof call.function?.arguments === 'string'
            ? JSON.parse(call.function.arguments)
            : call.function?.arguments || {}
        const hostId = args.hostId == null ? null : Number(args.hostId)
        tools.set(call.id, {
          kind: 'tool',
          callId: call.id,
          name: call.function?.name || '',
          command: String(args.command || ''),
          purpose: String(args.purpose || ''),
          hostId,
          done: false,
          ok: false,
          exitCode: null,
          execMs: 0,
          stdout: '',
          stderr: '',
          errorMessage: ''
        })
        ids.push(call.id)
      }
      callsByMessage.set(message, ids)
    } catch {
      /* 旧记录格式损坏时保留其他消息 */
    }
  }
  for (const message of messages) {
    if (message.role !== 'tool') continue
    const tool = tools.get(String(message.toolCallId || ''))
    if (!tool) continue
    const text = String(message.content || '')
    const code = /退出码[：:]\s*(-?\d+)/.exec(text)
    tool.done = true
    tool.exitCode = code ? Number(code[1]) : null
    tool.ok = tool.exitCode === 0
    tool.execMs = Number(/耗时\s*(\d+)ms/.exec(text)?.[1] || 0)
    tool.stdout = text
    if (!code) tool.errorMessage = '历史工具返回值；请根据原始输出判断'
  }
  for (const event of events) {
    const p = event.data
    if (event.type === 'ToolCall') {
      const id = String(p.callId || '')
      if (!tools.has(id))
        tools.set(id, {
          kind: 'tool',
          callId: id,
          name: String(p.toolName || ''),
          command: String(p.command || ''),
          purpose: String(p.purpose || ''),
          hostId: p.hostId == null ? null : Number(p.hostId),
          done: false,
          ok: false,
          exitCode: null,
          execMs: 0,
          stdout: '',
          stderr: '',
          errorMessage: ''
        })
      const tool = tools.get(id)
      // pending 的那条是「刚开跑、护栏未判」，readOnly 不可信；
      // 只有执行完补发的第二条才带真实判定，用它覆盖。
      if (tool)
        Object.assign(tool, {
          hostId: p.hostId == null ? tool.hostId : Number(p.hostId),
          command: String(p.command || tool.command),
          purpose: String(p.purpose || tool.purpose),
          ...(p.pending === true ? {} : { readOnly: p.readOnly === true })
        })
    } else if (event.type === 'ToolResult') {
      const tool = tools.get(String(p.callId || ''))
      if (tool)
        Object.assign(tool, {
          done: true,
          ok: p.ok === true,
          cancelled:
            String(p.errorMessage || '').startsWith('命令已取消') ||
            String(p.errorMessage || '').startsWith('任务已停止'),
          exitCode: p.exitCode == null ? null : Number(p.exitCode),
          execMs: Number(p.durationMs || 0),
          stdout: String(p.stdout || ''),
          stderr: String(p.stderr || ''),
          errorMessage: String(p.errorMessage || ''),
          ...(Array.isArray(p.hostOutcomes) ? { hostOutcomes: hostOutcomes(p.hostOutcomes) } : {})
        })
    } else if (event.type === 'Cancelled') {
      for (const [id, tool] of tools) {
        const start = events.find((e) => e.type === 'ToolCall' && String(e.data.callId || '') === id)
        if (start && start.id <= event.id && !tool.done)
          Object.assign(tool, {
            done: true,
            cancelled: true,
            errorMessage: '任务已停止，执行结果未确认'
          })
      }
    }
  }
  const reports = events.filter((e) => e.type === 'Report').slice()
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
  const shownTools = new Set<string>()
  const showTool = (id: string) => {
    const tool = tools.get(id)
    if (tool && !shownTools.has(id)) {
      out.push(tool)
      shownTools.add(id)
    }
  }
  const shownEvents = new Set<number>()
  const showEventsThrough = (lastId = Number.POSITIVE_INFINITY) => {
    for (const event of events) {
      if (event.id > lastId || shownEvents.has(event.id)) continue
      shownEvents.add(event.id)
      const p = event.data
      if (event.type === 'ToolCall') showTool(String(p.callId || ''))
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
    for (const id of callsByMessage.get(message) || []) showTool(id)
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
    if (!report) {
      const index = reports.findIndex((event) => containsReportChoices(text, reportFromEvent(event)))
      if (index >= 0) {
        const event = reports.splice(index, 1)[0]!
        showEventsThrough(event.id)
        showReport(reportFromEvent(event), event)
      }
      continue
    }
    const index = reports.findIndex(
      (e) => e.data.rootCause === report.rootCause && e.data.fixCommand === report.fixCommand
    )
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

  for (const id of tools.keys()) showTool(id)
  normalizeReportChoices(out)
  return out
}

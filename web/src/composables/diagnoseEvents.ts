import { decisionTarget, hostOutcomes, markUnconfirmed, receiptTarget, sameTool } from '@/utils/sessionHistory'
import type { Ref } from 'vue'
import type { UsageStat } from '@/api/agent'
import type { MsgPayload } from '@/utils/sessionHistory'
import type { DiagnosisReport } from '@/utils/report'
import type { ExecutorInfo, Msg, SubagentView, ToolMsg } from '@/composables/diagnoseTypes'
import { currentTurnReports, normalizeReportChoices, stripDuplicateReportChoices } from '@/utils/reportChoices'

export interface DiagnoseEventCtx {
  msgs: Ref<Msg[]>
  findTool: (callId: string) => ToolMsg | null
  admitTool: (p: {
    callId: string; toolName: string; storedEventId?: number | string; command?: string; hostId?: number | null
  }, result: boolean) => boolean
  push: (m: MsgPayload) => void
  pushFromStream: (m: MsgPayload) => void
  scrollToBottom: () => void
  currentExecutor: Ref<ExecutorInfo | null>
  subagents: Ref<SubagentView[]>
  upsertSubagent: (p: {
    id: string
    role: string
    task: string
    status: string
    summary: string | null
    error: string | null
    durationMs: number
  }) => void
  approval: { reset: () => void }
  recordUsage: (usage?: UsageStat | null) => void
  startAutoChoose: (report: DiagnosisReport) => void
  taskMode: Ref<'DIAGNOSE' | 'DEPLOY'>
  running: Ref<boolean>
}

export function applyExpertStarted(ctx: DiagnoseEventCtx, p: { roleKey?: string; role: string; color: string }) {
  ctx.pushFromStream({
    kind: 'expert',
    role: p.role || '专家',
    key: p.roleKey,
    color: p.color || '#64748b',
    text: '',
    ok: true,
    pending: true,
  })
}

export function applyExpertOpinion(
  ctx: DiagnoseEventCtx,
  p: { roleKey?: string; role: string; color: string; text: string; ok: boolean },
) {
  // 结论回来时原地替换「正在分析…」，避免同一位专家留下两条气泡
  const idx = ctx.msgs.value.findIndex(
    (m) =>
      m.kind === 'expert' &&
      m.pending &&
      (p.roleKey ? m.key === p.roleKey : m.role === p.role),
  )
  if (idx >= 0) {
    ctx.msgs.value[idx] = {
      ...ctx.msgs.value[idx],
      text: p.text || '',
      ok: p.ok !== false,
      pending: false,
    } as Msg
    return
  }
  ctx.pushFromStream({
    kind: 'expert',
    role: p.role || '专家',
    key: p.roleKey,
    color: p.color || '#64748b',
    text: p.text || '',
    ok: p.ok !== false,
  })
}

export function applyToolCall(
  ctx: DiagnoseEventCtx,
  p: {
    callId: string
    toolName: string
    storedEventId?: number | string
    command: string
    purpose: string
    hostId: number | null
    readOnly: boolean
    pending?: boolean
  },
) {
  if (!ctx.admitTool(p, false)) return
  // 同一条命令会收到两条 ToolCall：开跑前一条（pending，只读/写未判定）、
  // 跑完一条（真实判定）。按 callId 原地更新，不能新建卡片，否则一次执行两张卡。
  const index = p.toolName === 'exec_command' && p.pending === false ? receiptIndex(ctx.msgs.value) : null
  const existing = index
    ? decisionTarget(index.pending.get(p.callId), p.command, p.hostId, index.turn)
    : ctx.findTool(p.callId)
  if (index && existing === null) return
  const readOnly = p.pending ? undefined : p.readOnly
  if (existing && (!existing.done || index) && sameTool(existing, p.toolName, p.command, p.hostId)) {
    existing.readOnly = readOnly
    existing.hostId = p.hostId
    if (p.command) existing.command = p.command
    if (p.purpose) existing.purpose = p.purpose
    return
  }
  ctx.push({
    kind: 'tool',
    callId: p.callId,
    name: p.toolName,
    command: p.command,
    purpose: p.purpose,
    exitCode: null,
    ok: false,
    execMs: 0,
    stdout: '',
    stderr: '',
    errorMessage: '',
    done: false,
    hostId: p.hostId,
    readOnly,
  })
}

// 诊断页追加消息，重新加载时替换数组；旧会话的索引随数组释放。
const receipts = new WeakMap<Msg[], {
  next: number
  last?: Msg
  pending: Map<string, Set<ToolMsg>>
  turn: Set<ToolMsg>
}>()

function receiptIndex(messages: Msg[]) {
  let index = receipts.get(messages)
  if (!index || index.last !== messages[index.next - 1]) {
    index = { next: 0, pending: new Map(), turn: new Set() }
    receipts.set(messages, index)
  }
  while (index.next < messages.length) {
    const msg = messages[index.next++]
    index.last = msg
    if (msg.kind === 'me' && !msg.queued) index.turn.clear()
    if (msg.kind !== 'tool' || (msg.done && !msg.unconfirmed)) continue
    if (!index.pending.has(msg.callId)) index.pending.set(msg.callId, new Set())
    index.pending.get(msg.callId)!.add(msg)
    index.turn.add(msg)
  }
  return index
}

function pendingReceipt(messages: Msg[], id: string, name: string) {
  const index = receiptIndex(messages)
  const group = index.pending.get(id)
  if (!group) return
  const tool = receiptTarget(group, id, name)
  if (tool) {
    group.delete(tool as ToolMsg)
    index.turn.delete(tool as ToolMsg)
    if (!group.size) index.pending.delete(id)
  }
  return tool
}

export function applyToolResult(
  ctx: DiagnoseEventCtx,
  p: {
    callId: string
    toolName: string
    storedEventId?: number | string
    withoutCall?: boolean
    auditUnconfirmed?: boolean
    hostOutcomes?: unknown
    exitCode: number | null
    ok: boolean
    durationMs: number
    stdout: string
    stderr: string
    errorMessage: string | null
  },
) {
  if (p.withoutCall || !ctx.admitTool(p, true)) return
  const t = pendingReceipt(ctx.msgs.value, p.callId, p.toolName)
  if (t) {
    t.done = true
    t.unconfirmed = false
    t.auditUnconfirmed = p.auditUnconfirmed === true
    t.ok = p.ok
    t.exitCode = p.exitCode
    t.execMs = p.durationMs
    t.stdout = p.stdout || ''
    if (p.hostOutcomes) t.hostOutcomes = hostOutcomes(p.hostOutcomes)
    t.stderr = p.stderr || ''
    t.errorMessage = p.errorMessage || ''
    t.cancelled = p.errorMessage?.startsWith('命令已取消') || p.errorMessage?.startsWith('任务已停止') || false
  }
  ctx.scrollToBottom()
}

export function applySubagent(
  ctx: DiagnoseEventCtx,
  p: {
    id: string
    role: string
    task: string
    status: string
    summary: string | null
    error: string | null
    durationMs: number
  },
) {
  // 顶部状态栏与详情抽屉用同一份诊断专家状态
  ctx.upsertSubagent(p)
  const existing = ctx.msgs.value.find(
    (m): m is Extract<Msg, { kind: 'subagent' }> =>
      m.kind === 'subagent' && m.key === p.id,
  )
  if (existing) {
    existing.status = p.status
    existing.summary = p.summary || ''
    existing.error = p.error || ''
    existing.durationMs = p.durationMs
  } else {
    ctx.pushFromStream({
      kind: 'subagent',
      key: p.id,
      role: p.role,
      task: p.task,
      status: p.status,
      summary: p.summary || '',
      error: p.error || '',
      durationMs: p.durationMs,
    })
  }
  ctx.scrollToBottom()
}

export function applySubagentStep(
  ctx: DiagnoseEventCtx,
  p: {
    subagentId: string
    kind: string
    command: string | null
    purpose: string | null
    text: string | null
    ok: boolean | null
    exitCode: number | null
    durationMs: number
    hostId: number | null
  },
) {
  const s = ctx.subagents.value.find((x) => x.key === p.subagentId)
  if (!s) return
  // 用量只累计到列表的 “12.3K tok”，不作为一条步骤展示
  if (p.kind === 'usage') {
    const n = Number(p.text || 0)
    if (!Number.isNaN(n)) s.tokens += n
    return
  }
  // 流式输出会把一段话拆成很多小片：相邻的 text / reasoning 合并成一段，
  // 否则详情里会被几十条碎片刷屏
  const last = s.steps[s.steps.length - 1]
  if ((p.kind === 'text' || p.kind === 'reasoning') && last && last.kind === p.kind) {
    last.text = ((last.text || '') + (p.text || '')).slice(-6000)
    return
  }
  if (s.steps.length >= 200) return
  s.steps.push({
    kind: p.kind,
    command: p.command || undefined,
    purpose: p.purpose || undefined,
    text: p.text || undefined,
    ok: p.ok,
    exitCode: p.exitCode,
    durationMs: p.durationMs,
    hostId: p.hostId,
  })
}

export function applyReport(
  ctx: DiagnoseEventCtx,
  p: {
    severity: 'high' | 'medium' | 'low' | 'none' | 'unknown'
    rootCause: string
    evidence: string
    fixCommand: string
    verify: string
    verifyExpected?: string
    fixExecuted: boolean
    reportId?: number
    options: string[]
    recommend: string
  },
) {
  const report: DiagnosisReport = {
    severity: p.severity,
    rootCause: p.rootCause,
    evidence: p.evidence,
    fixCommand: p.fixCommand,
    verify: p.verify,
    verifyExpected: p.verifyExpected,
    options: p.options || [],
    recommend: p.recommend || '',
  }
  const existing = p.reportId == null ? undefined : ctx.msgs.value.find(
    (message): message is Extract<Msg, { kind: 'report' }> => message.kind === 'report' && message.reportId === p.reportId,
  )
  if (existing) {
    Object.assign(existing.report, report)
    existing.fixExecuted ||= p.fixExecuted
  } else {
    ctx.pushFromStream({ kind: 'report', report, fixExecuted: p.fixExecuted, reportId: p.reportId })
  }
  normalizeReportChoices(ctx.msgs.value)
  ctx.scrollToBottom()
  if (!existing && !report.selectedOption) ctx.startAutoChoose(report)
}

export function applyReview(
  ctx: DiagnoseEventCtx,
  p: { callId: string; command: string; risk: string; allow: boolean; reason: string },
) {
  ctx.pushFromStream({
    kind: 'review',
    risk: p.risk,
    allow: p.allow,
    reason: p.reason,
  })
  ctx.scrollToBottom()
}

export function applyUsage(ctx: DiagnoseEventCtx, p: { usage: UsageStat; round: number }) {
  ctx.recordUsage(p.usage)
}

export function applyFinal(
  ctx: DiagnoseEventCtx,
  p: { text: string; rounds: number; totalMs: number; usage: UsageStat },
) {
  // 流式下正文已经一片片渲染进气泡了，这里只在「还没渲染过」时补一条。
  // 比较必须忽略首尾空白：气泡里是分片原样拼接（可能带尾部换行），
  // 而 Final 带的是 trim 过的文本，直接比全文会判不相等、于是重复显示一份。
  const lastAi = [...ctx.msgs.value].reverse().find((m) => m.kind === 'ai')
  const text = stripDuplicateReportChoices(p.text || '', currentTurnReports(ctx.msgs.value))
  const alreadyShown = lastAi?.kind === 'ai' && lastAi.text.trim() === text.trim()
  if (text && !alreadyShown) {
    ctx.pushFromStream({ kind: 'ai', text })
  }
  // AI 输出了 ---PLAN--- 块（部署计划）：正文里已有计划内容，
  // 这里补一行「批准执行」；批准后计划内的普通写操作不再逐条弹审批。
  if (ctx.taskMode.value === 'DEPLOY'
      && /---PLAN---[\s\S]*?---END---/.test(p.text || '')) {
    ctx.pushFromStream({ kind: 'plan-approve', approved: false })
  }
  ctx.recordUsage(p.usage)
  // 纯寒暄的快速回复没有真正跑模型，不显示「本轮结束 · 0 轮」统计行
  if (p.rounds > 0) {
    ctx.pushFromStream({ kind: 'stats', usage: p.usage, rounds: p.rounds, totalMs: p.totalMs })
  }
  ctx.running.value = false
  ctx.approval.reset()
  ctx.scrollToBottom()
}

export function applyFailed(ctx: DiagnoseEventCtx, p: { message: string }) {
  for (const message of ctx.msgs.value) {
    if (message.kind === 'tool') markUnconfirmed(message)
  }
  ctx.pushFromStream({ kind: 'error', text: p.message })
  ctx.running.value = false
  ctx.approval.reset()
  ctx.scrollToBottom()
}

/** 服务端已中断当前任务，保留已有文字和已确认结果。 */
export function applyCancelled(ctx: DiagnoseEventCtx, p: { message: string }) {
  for (const message of ctx.msgs.value) {
    if (message.kind === 'tool' && !message.done) {
      message.done = true
      message.cancelled = true
      message.unconfirmed = true
      message.errorMessage = '任务已停止，未收到完整执行结果；已执行的操作不会自动回滚'
    } else if (message.kind === 'expert' && message.pending) {
      message.pending = false
      message.text = '已停止'
    } else if (message.kind === 'subagent' && ['STARTED', 'RUNNING'].includes(message.status)) {
      message.status = 'CANCELLED'
    }
  }
  for (const item of ctx.subagents.value) {
    if (item.status === 'STARTED' || item.status === 'RUNNING') item.status = 'CANCELLED'
  }
  const text = p.message || '已停止'
  const last = ctx.msgs.value.at(-1)
  if (last?.kind !== 'sys' || last.text !== text) ctx.pushFromStream({ kind: 'sys', text })
  ctx.running.value = false
  ctx.approval.reset()
  ctx.scrollToBottom()
}

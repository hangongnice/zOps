import type { MsgPayload } from '@/utils/sessionHistory'

/** 页面消息：负载 + 稳定 id（模板 key）。 */
export type Msg = MsgPayload & { id: string; liveArrival?: boolean }

/** 本轮真正执行任务的专家；后端在部署专家带队时推送。 */
export interface ExecutorInfo {
  key: string
  name: string
  color: string
}

export interface SubagentStepView {
  kind: string
  command?: string
  purpose?: string
  text?: string
  ok?: boolean | null
  exitCode?: number | null
  durationMs?: number
  hostId?: number | null
}

export interface SubagentView {
  key: string
  role: string
  task: string
  status: string
  summary: string
  error: string
  durationMs: number
  /** 累计 token 用量（各轮 prompt + completion 之和） */
  tokens: number
  steps: SubagentStepView[]
}

export type ToolMsg = Extract<Msg, { kind: 'tool' }>
export const toolOutcomeLabels = { running: '执行中', failed: '失败', success: '完成', unknown: '待核对', cancelled: '已停止' }

/** 工具可能先返回成功标记、再补充非零退出码，记录索引与正文使用同一判定。 */
export function toolOutcome(tool: { done: boolean; ok?: boolean; exitCode?: number | null; errorMessage?: string; cancelled?: boolean; unconfirmed?: boolean }) {
  if (tool.cancelled) return 'cancelled'
  if (!tool.done) return 'running'
  if (tool.unconfirmed) return 'unknown'
  if (tool.errorMessage || tool.ok === false || (tool.exitCode != null && tool.exitCode !== 0)) return 'failed'
  return tool.ok === true || tool.exitCode === 0 ? 'success' : 'unknown'
}

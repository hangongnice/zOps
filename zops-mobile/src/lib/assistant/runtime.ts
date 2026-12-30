import type { EntityId } from '../entityId.ts'
import type { AgentSession } from '../models'
import { restoreSessionHistory, type MsgPayload } from './sessionHistory.ts'
import { routeId } from '../entityId.ts'
export interface AiConfig {
  providers?: { id: string; displayName: string; baseUrl: string; usable: boolean; note?: string }[]
  savedByUser?: {
    provider: string
    saved: Record<string, {
      model: string; hasKey: boolean; maskedKey: string; keyUnreadable?: boolean
      customBaseUrl: string; contextWindow: number; effort: string
    }>
  }
  maskedKey?: string
  webSearchMaskedKey?: string
  speechEnabled?: boolean
  speechKeyConfigured?: boolean
  model?: string
  hasKey?: boolean
  provider?: string
  contextWindow?: number
  effort?: string
  freeModel?: { usingFree: boolean; model?: string }
  webSearchTeams?: Record<string, { allowed: boolean }>
  webSearchSupported?: boolean
  webSearchMasterEnabled?: boolean
  webSearchEnabled?: boolean
  webSearchPreference?: boolean
}
export interface Workspace {
  id: EntityId
  name: string
}
export interface Expert {
  key: string
  name: string
  description: string
  color: string
  taskMode: 'DIAGNOSE' | 'DEPLOY'
  canLead?: boolean
}
export type Scene = 'DIAGNOSE' | 'DEPLOY'
export interface Attachment {
  id: EntityId
  fileName: string
  size: number
  parseStatus: string
  image?: string
  bound?: boolean
}
export type Panel =
  | 'target'
  | 'context'
  | 'history'
  | 'find'
  | 'workspace'
  | 'model'
  | 'thinking'
  | 'expert'
  | 'mode'
  | 'files'
  | 'tools'
  | 'more'
  | 'help'
  | 'search'
  | 'release'
// 仅分批挂载视图，完整记录及原始下标仍用于导出、审批和定位。
export function historyWindow(rows: readonly { kind: string }[], cursor: number, compact: boolean, forward = false) {
  let count = 0
  while (count < 40 && (forward ? cursor < rows.length : cursor > 0)) {
    const row = rows[forward ? cursor : cursor - 1]
    if (!compact || row.kind !== 'tool') count++
    cursor += forward ? 1 : -1
  }
  return cursor
}

// 只搜索会话实际展示的内容，不索引内部推理或审批载荷。
export function findTurns(rows: MsgPayload[], query: string, limit: number) {
  const key = query.trim().toLowerCase()
  const hits: { index: number; label: string; before: string; match: string; after: string }[] = []
  let count = 0
  if (!key) return { hits, count }
  for (let index = rows.length - 1; index >= 0; index--) {
    const row = rows[index]
    let fields: (string | undefined)[]
    let label: string
    switch (row.kind) {
      case 'me': case 'ai': case 'expert':
        label = row.kind === 'me' ? '提问' : row.kind === 'ai' ? '回答' : row.role
        fields = [row.text]
        break
      case 'tool':
        label = '执行记录'
        fields = [row.purpose, row.name, row.command, row.stdout, row.stderr, row.errorMessage]
        break
      case 'report': {
        const r = row.report
        label = '排查报告'
        fields = [r.rootCause, r.evidence, r.recommend, r.fixCommand, r.verify, r.verifyExpected]
        break
      }
      default: continue
    }
    for (const text of fields) {
      if (!text) continue
      const at = text.toLowerCase().indexOf(key)
      if (at < 0) continue
      if (++count > limit) break
      const end = at + key.length
      hits.push({ index, label,
        before: (at > 22 ? '…' : '') + text.slice(Math.max(0, at - 22), at),
        match: text.slice(at, end),
        after: text.slice(end, end + 36) + (text.length > end + 36 ? '…' : '')
      })
      break
    }
  }
  return { hits, count }
}

export function transcript(session: AgentSession) {
  const messages = (session.messages || []).map((m) => ({ ...m, role: String(m.role).toLowerCase() }))
  const events = (session.events || []).map((e, i) => ({
    ...e,
    id: i + 1,
    data: e.type === 'Report' ? { ...e.data, reportId: routeId(e.data.reportId) ?? routeId(e.id) } : e.data
  }))
  return restoreSessionHistory(messages, events, session.remediations, session.taskMode === 'MATERIAL')
}
export const scenes = { DIAGNOSE: '只读排查', DEPLOY: '授权部署' }
export const formats = { compact: '精简', standard: '标准', detailed: '详细' }
export type Format = keyof typeof formats
export function draftScope(base: string, account: EntityId, session: EntityId | null,
  host?: EntityId | null, group?: EntityId | null) {
  return JSON.stringify([base, String(account), String(session ?? ''), String(host ?? ''), String(group ?? '')])
}

export function shouldPollAttachment(status: string, failures: number) {
  return status === 'PARSING' || status === 'STAGING' || (status === 'UNKNOWN' && failures < 4)
}
export const attachmentStatus = (status: string) =>
  ({ OK: '已就绪', PARSING: '解析中', STAGING: '等待解析', MISSING: '不可用，请移除', BOUND: '已关联，请移除', FAILED: '解析失败', UNSUPPORTED: '格式不支持' })[
    status
  ] || '待核对'
export const priorities = { high: '高危', medium: '中危', low: '低危', none: '未发现异常', unknown: '待核实' }
export function displayTokens(n: number) {
  return n >= 1000 ? (n / 1000).toFixed(1) + 'k' : String(n)
}

import type { EntityId } from '../entityId.ts'
import type { AgentSession } from '../models'
import { restoreSessionHistory } from './sessionHistory.ts'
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
export const attachmentStatus = (status: string) =>
  ({ OK: '已就绪', PARSING: '解析中', STAGING: '等待解析', FAILED: '解析失败', UNSUPPORTED: '格式不支持' })[
    status
  ] || '待核对'
export const priorities = { high: '高危', medium: '中危', low: '低危', none: '未发现异常', unknown: '待核实' }
export function displayTokens(n: number) {
  return n >= 1000 ? (n / 1000).toFixed(1) + 'k' : String(n)
}

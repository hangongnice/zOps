import { http, type ApiResult } from './http'

export interface AuditItem {
  id: number
  hostId: number | null
  teamId?: number | null
  operator: string
  command: string

  source: string
  /** 来源的中文名，由后端字典下发（前端不再硬编码映射） */
  sourceLabel?: string
  allowed: boolean
  rejectReason: string
  exitCode: number
  durationMs: number
  createdAt: string
}

/** 审计来源字典的一项。 */
export interface AuditSourceItem {
  value: string
  label: string
  group: string
}

export const listAuditSources = () =>
  http.get<never, ApiResult<AuditSourceItem[]>>('/audits/sources')

export interface AuditDetail extends AuditItem {
  stdout: string
  stderr: string
}

export interface AuditStats {
  total: number
  blocked: number
  operatorRejected: number
  agent: number
  manual: number
  /** 定时任务与系统操作 */
  scheduled: number
}

export interface AuditPageData {
  total: number
  page: number
  size: number
  items: AuditItem[]
}

export const listAudits = (queryString: string) =>
  http.get<never, ApiResult<AuditPageData>>(`/audits?${queryString}`)

export const auditStats = () => http.get<never, ApiResult<AuditStats>>('/audits/stats')

export const auditDetail = (id: number) =>
  http.get<never, ApiResult<AuditDetail>>(`/audits/${id}`)

export interface AuditSessionRow {
  id: number
  title: string
  createdBy: string
  nickname: string
  hostId: number | null
  groupId?: number | null
  taskMode?: string
  running?: boolean
  hostName: string
  roundCount: number
  modelUsed: string
  status: string
  createdAt: string
  updatedAt: string
}

export interface AuditSessionMessage {
  role: string
  content: string
  toolCallId?: string
  toolCallsJson?: string
  reasoningContent?: string
}

export interface AuditSessionDetail extends AuditSessionRow {
  messages: AuditSessionMessage[]
}

export interface AuditSessionPage {
  total: number
  page: number
  size: number
  items: AuditSessionRow[]
}

export interface AuditHostOption { id: number; name: string; host: string; port: number }

export const listAuditHosts = () =>
  http.get<never, ApiResult<AuditHostOption[]>>('/admin/audit/hosts')

export const listAuditSessions = (query: string) =>
  http.get<never, ApiResult<AuditSessionPage>>(`/admin/audit/sessions?${query}`)

export async function auditSessionDetail(id: number, signal?: AbortSignal): Promise<ApiResult<AuditSessionDetail>> {
  const first = await http.get<never, ApiResult<AuditSessionDetail & { nextBefore?: string | null }>>(`/admin/audit/sessions/${id}/paged`, { signal })
  if (first.code === 404) return http.get<never, ApiResult<AuditSessionDetail>>(`/admin/audit/sessions/${id}`, { signal })
  if (first.code !== 0) return first
  const pages: AuditSessionMessage[][] = [first.data.messages || []]
  let cursor = first.data.nextBefore
  const seen = new Set<string>()
  while (cursor != null) {
    if (!/^\d+$/.test(cursor) || seen.has(cursor)) throw new Error('会话审计游标无效，请刷新后重试')
    seen.add(cursor)
    const page = await http.get<never, ApiResult<{ messages: AuditSessionMessage[]; nextBefore: string | null }>>(
      `/admin/audit/sessions/${id}/messages`, { params: { before: cursor }, signal },
    )
    if (page.code !== 0) return { code: page.code, message: page.message, data: first.data }
    pages.push(page.data.messages)
    cursor = page.data.nextBefore
  }
  first.data.messages = pages.reverse().flat()
  return first
}

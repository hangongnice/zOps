import { http, type ApiResult } from './http'

/** 一次登录尝试。 */
export interface LoginLogItem {
  id: number
  username: string
  ip: string | null
  /** 原始 UA 串 */
  userAgent?: string | null
  /** 解析后的设备/浏览器名，如「Chrome · Windows」 */
  uaName?: string | null
  /** IP 归属地（预留，当前为空） */
  address?: string | null
  success: boolean
  reason: string | null
  createdAt: string | null
}

export interface LoginLogPage {
  total: number
  page: number
  size: number
  items: LoginLogItem[]
}

export interface LoginLogQuery {
  status?: 'all' | 'success' | 'failed'
  keyword?: string
  from?: string
  to?: string
  page?: number
  size?: number
}

/** 分页 + 筛选查询。 */
export const queryLoginLogs = (q: LoginLogQuery = {}) =>
  http.get<never, ApiResult<LoginLogPage>>('/login-logs', {
    params: {
      status: q.status && q.status !== 'all' ? q.status : undefined,
      keyword: q.keyword || undefined,
      from: q.from || undefined,
      to: q.to || undefined,
      page: q.page ?? 0,
      size: q.size ?? 20,
    },
    timeout: 30000,
  })

/** 旧的「最近 200 条」接口，保留给还依赖它的地方。 */
export const listLoginLogs = () =>
  http.get<never, ApiResult<LoginLogItem[]>>('/login-logs/recent', { timeout: 30000 })

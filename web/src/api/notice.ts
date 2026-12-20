import type { EntityId } from '@/utils/entityId'
import { http, type ApiResult } from './http'

export interface AppNotice {
  id: EntityId
  title: string
  content: string | null
  type: 'DEPLOY_GRANT' | 'ANNOUNCEMENT'
  read: boolean
  createdAt: string
  canRevoke?: boolean
}

export interface NoticePage {
  items: AppNotice[]
  hasMore: boolean
  nextBeforeId: EntityId | null
  unreadCount: number
}

export const listNotices = (beforeId?: EntityId) =>
  http.get<never, ApiResult<NoticePage>>('/notices/page', { params: { beforeId } })

export const unreadNoticeCount = () =>
  http.get<never, ApiResult<{ count: number }>>('/notices/unread')

export const markNoticeRead = (id: EntityId) =>
  http.post<never, ApiResult<null>>(`/notices/${id}/read`)

export const markAllNoticesRead = (throughId: EntityId) =>
  http.post<never, ApiResult<{ count: number }>>('/notices/read-all', null, { params: { throughId } })

export const broadcastNotice = (title: string, content: string) =>
  http.post<never, ApiResult<{ sent: number }>>('/notices/broadcast', { title, content })

/** 管理员撤回指定公告批次。 */
export const revokeAnnouncement = (noticeId: EntityId) =>
  http.delete<never, ApiResult<{ deleted: number }>>(`/notices/announcement/${noticeId}`)

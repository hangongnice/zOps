import type { EntityId } from '@/utils/entityId'
import { workspacePath } from '@/utils/workspace'
import { http, type ApiResult } from './http'

// ==================== 类型定义 ====================
export interface NotificationItem {
  id: EntityId
  sourceType?: string
  eventCode?: string
  refType?: string
  refId?: EntityId
  actorName?: string
  canRevoke?: boolean
  taskLabel?: string
  type: 'SYSTEM' | 'TEAM' | 'ALERT' | 'INVITE' | 'HANDOFF'
  title: string
  content: string
  contentIsHtml?: boolean
  teamId: number | null
  teamName: string | null
  scope: 'PERSONAL' | 'TEAM' | 'ALL'
  read: boolean
  createdAt: string
  handoffId?: EntityId | null
  metadata?: Record<string, any>
}

export interface MarkReadRequest {
  notificationIds: EntityId[]
}

// ==================== API 接口 ====================

/**
 * 获取我的通知列表
 */
export const getMyNotifications = (params?: {
  type?: string
  read?: boolean
  limit?: number
}) => http.get<never, ApiResult<NotificationItem[]>>('/notifications/my', { params })

export interface InboxFilter { teamId?: number; scope?: string; category?: string; q?: string; unreadOnly?: boolean }
export const getNotificationPage = (beforeId?: EntityId, filter?: InboxFilter) =>
  http.get<never, ApiResult<{ items: NotificationItem[]; nextBeforeId: EntityId | null; unreadCount: number; matchedUnreadCount?: number; throughId?: EntityId }>>(
    '/notifications/page', { params: { beforeId, ...filter } },
  )

/**
 * 标记通知为已读
 */
export const markNotificationsRead = (body: MarkReadRequest) =>
  http.post<never, ApiResult<void>>('/notifications/mark-read', body)

/**
 * 标记所有通知为已读
 */
export const markAllRead = (throughId?:EntityId, filter?:InboxFilter) => throughId ?
  http.post<never, ApiResult<{count:number}>>('/notifications/read-matching', filter, {params:{throughId}}) :
  http.post<never, ApiResult<void>>('/notifications/mark-all-read', {})

/**
 * 删除通知
 */
export const deleteNotification = (id: EntityId) =>
  http.delete<never, ApiResult<void>>(`/notifications/${id}`)

/**
 * 获取未读通知数量
 */
export const getUnreadCount = () =>
  http.get<never, ApiResult<{ count: number }>>('/notifications/unread-count')

/** 为通知 WebSocket 换取一次性票据。 */
export const getNotificationTicket = () =>
  http.post<never, ApiResult<{ ticket: string }>>('/notifications/ticket', {})

/**
 * 连接通知 WebSocket；收到新通知时回调，断线每 5 秒重连。
 * 返回 close() 用于组件卸载时停止。
 */
export function openNotificationSocket(onNotify: () => void, connection?: (online: boolean) => void) {
  let closed = false
  let socket: WebSocket | null = null
  let retryTimer: number | null = null

  async function connect() {
    if (closed) return
    try {
      const resp = await getNotificationTicket()
      // 取票期间可能已经关闭：这时票据作废，绝不能顺手建 socket。
      if (closed) return
      if (resp.code !== 0 || !resp.data?.ticket) {
        throw new Error(resp.message || '取票失败')
      }
      const proto = location.protocol === 'https:' ? 'wss' : 'ws'
      const ws = new WebSocket(
        `${proto}://${location.host}${workspacePath('/ws/notifications')}?ticket=${encodeURIComponent(resp.data.ticket)}`,
      )
      socket = ws
      ws.onopen = () => { if (!closed && socket === ws) connection?.(true) }
      ws.onmessage = (ev) => {
        try {
          const msg = JSON.parse(ev.data)
          if (msg.type === 'notification') onNotify()
        } catch {
          /* 忽略非 JSON 帧 */
        }
      }
      ws.onclose = () => {
        if (socket === ws) { socket = null; connection?.(false) }
        if (!closed) retryTimer = window.setTimeout(connect, 5000)
      }
      ws.onerror = () => ws.close()
    } catch {
      if (!closed) retryTimer = window.setTimeout(connect, 8000)
    }
  }

  void connect()

  return {
    close() {
      closed = true
      connection?.(false)
      if (retryTimer != null) clearTimeout(retryTimer)
      const current = socket
      socket = null
      current?.close()
    },
  }
}

import { http, type ApiResult } from './http'

// ==================== 类型定义 ====================
export type ResourceType = 'HOST' | 'INSPECTION' | 'SCHEDULE' | 'GROUP'

export interface ResourceLock {
  id: number
  resourceType: ResourceType
  resourceId: number
  userId: number
  username: string
  action: string
  lockedAt: string
  expiresAt: string
}

export interface TryLockRequest {
  resourceType: ResourceType
  resourceId: number
  action: string
}

export interface UnlockRequest {
  resourceType: ResourceType
  resourceId: number
}

export interface LockResult {
  success: boolean
  currentLock: ResourceLock | null
}

// ==================== API 接口 ====================

/**
 * 尝试锁定资源
 */
export const tryLock = (body: TryLockRequest) =>
  http.post<never, ApiResult<LockResult>>('/collaboration/locks', body)

/**
 * 释放资源锁
 */
export const unlock = (body: UnlockRequest) =>
  http.delete<never, ApiResult<void>>('/collaboration/locks', { data: body })

/**
 * 查询资源锁定状态
 */
export const getLock = (type: ResourceType, id: number) =>
  http.get<never, ApiResult<ResourceLock | null>>(`/collaboration/locks/${type}/${id}`)

/** 批量读取可见资源的活动锁。 */
export const getLocksBatch = (type: ResourceType, ids: number[]) =>
  http.get<never, ApiResult<ResourceLock[]>>('/collaboration/locks/batch', { params: { type, ids: ids.join(',') } })

/**
 * 获取我持有的所有锁
 */
export const getMyLocks = () =>
  http.get<never, ApiResult<ResourceLock[]>>('/collaboration/locks/my')

/**
 * 获取所有活跃的锁（管理员）
 */
export const getAllLocks = () =>
  http.get<never, ApiResult<ResourceLock[]>>('/collaboration/locks/all')

/**
 * 强制释放锁（管理员）
 */
export const forceUnlock = (type: ResourceType, id: number) =>
  http.delete<never, ApiResult<void>>(`/collaboration/locks/${type}/${id}/force`)

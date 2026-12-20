import { http, type ApiResult } from './http'

export interface DeployGrant {
  id: number
  userId: number
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED' | 'REVOKED'
  purpose: string
  planText?: string | null
  /** 申请人期望的生效时间；未填表示「尽快」。 */
  requestedStart?: string | null
  /** 申请人期望的时长（小时）；未填表示由审批人定。 */
  requestedHours?: number | null
  requestedAt: string
  reviewedBy?: string | null
  reviewedAt?: string | null
  reviewNote?: string | null
  /** 授权范围：ALL = 全部主机 / HOSTS = 仅限 hostIds */
  scope?: 'ALL' | 'HOSTS' | string
  hostIds?: number[]
  expiresAt?: string | null
  valid: boolean
}

export interface DeployStatus {
  hasGrant: boolean
  pending: boolean
  latest: DeployGrant | null
  /** 管理员是否开启了「按资产授权」 */
  assetScopeEnabled?: boolean
}

export const getDeployStatus = () =>
  http.get<never, ApiResult<DeployStatus>>('/deploy/status')

export const requestDeployGrant = (
  purpose: string,
  planText?: string,
  requestedStart?: string,
  requestedHours?: number | null,
  hostIds?: number[],
) =>
  http.post<never, ApiResult<DeployGrant>>('/deploy/grants', {
    purpose,
    planText,
    requestedStart: requestedStart || null,
    requestedHours: requestedHours ?? null,
    hostIds: hostIds && hostIds.length ? hostIds : null,
  })

// ==================== 管理员 ====================

export const listPendingGrants = (status = 'PENDING') =>
  http.get<never, ApiResult<DeployGrant[]>>('/deploy/admin/grants', { params: { status } })

export const approveGrant = (id: number, hours: number) =>
  http.post<never, ApiResult<DeployGrant>>(`/deploy/admin/grants/${id}/approve`, { hours })

export const rejectGrant = (id: number, note: string) =>
  http.post<never, ApiResult<DeployGrant>>(`/deploy/admin/grants/${id}/reject`, { note })

export const revokeGrant = (id: number) =>
  http.post<never, ApiResult<DeployGrant>>(`/deploy/admin/grants/${id}/revoke`)

export const grantDeploy = (userId: number, hours: number, note?: string) =>
  http.post<never, ApiResult<DeployGrant>>(`/deploy/admin/users/${userId}/grant`, { hours, note })

/** 待审批数量（侧栏红点）。 */
export const getPendingGrantCount = () =>
  http.get<never, ApiResult<{ count: number }>>('/deploy/admin/pending-count')

/** 当前持有有效部署授权的用户 id。 */
export const listValidDeployUsers = () =>
  http.get<never, ApiResult<number[]>>('/deploy/admin/valid-users')

/** 按用户收回全部有效授权。 */
export const revokeDeployForUser = (userId: number) =>
  http.post<never, ApiResult<{ revoked: number }>>(`/deploy/admin/users/${userId}/revoke`)

import type { EntityId } from '@/utils/entityId'
import { http, type ApiResult } from './http'
import type { ApprovalAiReview } from './approval'

export type VmQuotaRequestStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELED' | 'EXPIRED'

export interface VmMemberQuota {
  userId: number
  username: string
  nickname?: string | null
  role: 'ADMIN' | 'OPERATOR' | 'READONLY' | string
  quotaConfigured: boolean
  unlimited: boolean
  maxVms: number
  maxVcpus: number
  maxMemoryMb: number
  maxDiskGb: number
  usedVms: number
  usedVcpus: number
  usedMemoryMb: number
  usedDiskGb: number
  updatedBy?: string | null
  updatedAt?: string | null
}

export interface VmAllocationItem {
  id: number
  teamId: EntityId
  hostId: number
  hostName: string
  vmName: string
  vmUuid?: string | null
  ownerUserId?: number | null
  ownerUsername?: string | null
  vcpus: number
  memoryMb: number
  diskGb: number
  assignedBy?: string | null
  assignedAt?: string | null
  canOperate: boolean
}

export interface VmGovernanceOverview {
  teamId: EntityId
  teamName: string
  myRole: 'ADMIN' | 'OPERATOR' | 'READONLY' | string
  myUserId: number
  myQuota: VmMemberQuota
  members: VmMemberQuota[]
  allocations: VmAllocationItem[]
  pendingRequestCount: number
  actionablePendingCount: number
}

export interface VmQuotaRequest {
  id: number
  teamId: EntityId
  applicantId: number
  applicant: string
  applicantInitial: string
  currentVms: number
  currentVcpus: number
  currentMemoryMb: number
  currentDiskGb: number
  requestedVms: number
  requestedVcpus: number
  requestedMemoryMb: number
  requestedDiskGb: number
  reason: string
  status: VmQuotaRequestStatus
  reviewer?: string | null
  reviewedAt?: string | null
  reviewNote?: string | null
  expiresAt?: string | null
  createdAt: string
  aiReview?: ApprovalAiReview | null
}

export const getVmGovernanceOverview = (teamId: EntityId, hostId?: number) =>
  http.get<never, ApiResult<VmGovernanceOverview>>(`/teams/${teamId}/vm-governance/overview`, {
    params: hostId != null ? { hostId } : undefined,
  })

export const setMemberVmQuota = (
  teamId: EntityId,
  userId: number,
  body: { maxVms: number; maxVcpus: number; maxMemoryMb: number; maxDiskGb: number },
) => http.put<never, ApiResult<VmMemberQuota>>(`/teams/${teamId}/vm-governance/quotas/${userId}`, body)

export const clearAdminVmQuota = (teamId: EntityId, userId: number) =>
  http.delete<never, ApiResult<void>>(`/teams/${teamId}/vm-governance/quotas/${userId}`)

export const assignVmOwner = (
  teamId: EntityId,
  body: {
    hostId: number
    vmName: string
    ownerUserId: number | null
    vcpus?: number
    memoryMb?: number
    diskGb?: number
  },
) => http.put<never, ApiResult<VmAllocationItem>>(`/teams/${teamId}/vm-governance/allocations`, body)

export const listVmQuotaRequests = (teamId: EntityId) =>
  http.get<never, ApiResult<VmQuotaRequest[]>>(`/teams/${teamId}/vm-governance/requests`)

export const getPendingVmQuotaRequestCount = (teamId: EntityId) =>
  http.get<never, ApiResult<{ count: number }>>(`/teams/${teamId}/vm-governance/requests/pending-count`)

export const submitVmQuotaRequest = (
  teamId: EntityId,
  body: {
    requestedVms: number
    requestedVcpus: number
    requestedMemoryMb: number
    requestedDiskGb: number
    reason: string
  },
) => http.post<never, ApiResult<VmQuotaRequest>>(`/teams/${teamId}/vm-governance/requests`, body)

export const approveVmQuotaRequest = (teamId: EntityId, id: number, note?: string) =>
  http.post<never, ApiResult<VmQuotaRequest>>(`/teams/${teamId}/vm-governance/requests/${id}/approve`, { note })

export const rejectVmQuotaRequest = (teamId: EntityId, id: number, note?: string) =>
  http.post<never, ApiResult<VmQuotaRequest>>(`/teams/${teamId}/vm-governance/requests/${id}/reject`, { note })

export const cancelVmQuotaRequest = (teamId: EntityId, id: number) =>
  http.post<never, ApiResult<VmQuotaRequest>>(`/teams/${teamId}/vm-governance/requests/${id}/cancel`)

export function formatQuotaMem(mb: number): string {
  if (!mb) return '0 GiB'
  if (mb >= 1024 && mb % 1024 === 0) return `${mb / 1024} GiB`
  if (mb >= 1024) return `${(mb / 1024).toFixed(1)} GiB`
  return `${mb} MiB`
}

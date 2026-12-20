import type { EntityId } from '@/utils/entityId'
import { http, type ApiResult } from './http'

export interface FaultMemory {
  id: number
  symptom: string
  rootCause: string
  fixCommand: string | null
  verifyCommand: string | null
  hitCount: number
  successCount: number
  failureCount: number
  enabled: number
  verified: number
  verificationNote?: string | null
  /** 有值 = AI 从诊断会话沉淀；为 null = 用户手动录入 */
  sourceSessionId: number | null
  updatedAt: string
  applicability?: string | null
  procedure?: string | null
  evidence?: string | null
  revision?: number
  hostId?: number | null
}

export interface MemoryReview {
  id: number; sessionId: number; title: string; at: string; status: string; retryable: boolean
}
export const listMemoryReviews = (teamId?: EntityId | null) =>
  http.get<never, ApiResult<MemoryReview[]>>('/memory/reviews', { params: scopeParams(teamId) })
export const retryMemoryReview = (id: number, teamId?: EntityId | null) =>
  http.post<never, ApiResult<null>>(`/memory/reviews/${id}/retry`, null, { params: scopeParams(teamId) })

export interface MemoryEvent {
  id: number
  memoryId: number
  sessionId: number | null
  sourceAccessible: boolean
  revision: number
  action: string
  note: string
  snapshot: Partial<FaultMemory>
  createdAt: string
}

export function memoryStatus(m: FaultMemory) {
  return !m.verified ? '待复核' : m.enabled ? '可复用' : '已停用'
}

export const listMemoryActivity = (teamId?: EntityId | null) =>
  http.get<never, ApiResult<MemoryEvent[]>>('/memory/activity', { params: scopeParams(teamId) })

export const listMemoryHistory = (id: number, teamId?: EntityId | null) =>
  http.get<never, ApiResult<MemoryEvent[]>>(`/memory/faults/${id}/history`, { params: scopeParams(teamId) })

export const getMemoryEnvironment = (teamId?: EntityId | null) =>
  http.get<never, ApiResult<Array<{ hostId: number; name: string; os: string | null }>>>('/memory/environment', { params: scopeParams(teamId) })

export interface RecallMatch {
  id: number
  symptom: string
  revision: number
  hostId: number | null
  matchSource: 'FULLTEXT' | 'KEYWORD'
  matchedTerms: string[]
}

export const previewMemoryRecall = (question: string, hostId: number | null, teamId?: EntityId | null) =>
  http.post<never, ApiResult<RecallMatch[]>>('/memory/recall-preview', { question, hostId }, { params: scopeParams(teamId) })

export interface UserMemoryItem {
  id: number
  hostId?: number | null
  sourceSessionId?: number | null
  content: string
  category: string
  enabled: number
  updatedAt: string
}

const scopeParams = (teamId?: EntityId | null) => teamId == null ? undefined : { teamId }

export const getMemoryAccess = (teamId?: EntityId | null) =>
  http.get<never, ApiResult<{ shared: boolean; teamId: EntityId | null; canManage: boolean }>>('/memory/access', { params: scopeParams(teamId) })

export const listFaultMemories = (teamId?: EntityId | null) =>
  http.get<never, ApiResult<FaultMemory[]>>('/memory/faults', { params: scopeParams(teamId) })

export const setFaultMemoryEnabled = (id: number, enabled: boolean, teamId?: EntityId | null) =>
  http.post<never, ApiResult<null>>(`/memory/faults/${id}/enabled`, { enabled }, { params: scopeParams(teamId) })

export const deleteFaultMemory = (id: number, teamId?: EntityId | null) =>
  http.delete<never, ApiResult<null>>(`/memory/faults/${id}`, { params: scopeParams(teamId) })

export const verifyFaultMemory = (id: number, note: string, teamId?: EntityId | null) =>
  http.post<never, ApiResult<null>>(`/memory/faults/${id}/verify`, { note }, { params: scopeParams(teamId) })

export const createFaultMemory = (body: {
  symptom: string; rootCause: string; fixCommand?: string; verifyCommand?: string
}, teamId?: EntityId | null) => http.post<never, ApiResult<FaultMemory>>('/memory/faults', body, { params: scopeParams(teamId) })

export const updateFaultMemory = (id: number, body: {
  symptom: string; rootCause: string; fixCommand?: string | null; verifyCommand?: string | null
}, teamId?: EntityId | null) => http.put<never, ApiResult<FaultMemory>>(`/memory/faults/${id}`, body, { params: scopeParams(teamId) })

export const listMyMemory = (teamId?: EntityId | null) =>
  http.get<never, ApiResult<{ items: UserMemoryItem[] }>>('/memory/my', { params: scopeParams(teamId) })

export const addMyMemory = (body: { content: string; category?: string; hostId?: number | null }, teamId?: EntityId | null) =>
  http.post<never, ApiResult<UserMemoryItem>>('/memory/my', body, { params: scopeParams(teamId) })

export const updateMyMemory = (
  id: number,
  body: { content?: string; category?: string; enabled?: number; hostId?: number | null },
  teamId?: EntityId | null,
) => http.put<never, ApiResult<UserMemoryItem>>(`/memory/my/${id}`, body, { params: scopeParams(teamId) })

export const deleteMyMemory = (id: number, teamId?: EntityId | null) =>
  http.delete<never, ApiResult<null>>(`/memory/my/${id}`, { params: scopeParams(teamId) })

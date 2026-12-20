import type { EntityId } from '@/utils/entityId'
import { http, type ApiResult } from './http'

export interface HandoffEvidence { callId: string; command: string; stdout: string; stderr: string }
export interface HandoffOptions {
  teamId: number
  hostId: number
  hostName: string
  rootCause: string
  evidence: HandoffEvidence[]
  recipients: Array<{ id: number; username: string; nickname: string | null }>
}
export interface HandoffItem {
  id: number
  teamId: number
  hostId: number
  hostName: string
  senderId: number
  senderName: string
  recipientId: number
  recipientName: string
  status: 'PENDING' | 'ACCEPTED' | 'REVIEWED' | 'CLOSED'
  responsibilityChanges?: { id: number; oldRecipientName: string; oldStatus: string; oldAcceptedAt: string | null; newRecipientName: string | null; operatorId: number | null; changedAt: string }[]
  createdAt: string
  acceptedAt?: string | null
  reviewedAt?: string | null
  rootCause?: string
  evidence?: HandoffEvidence[]
  nextStep?: string
}

export const handoffOptions = (sessionId: number, reportId: number) =>
  http.get<never, ApiResult<HandoffOptions>>('/team-handoffs/options', { params: { sessionId, reportId } })
export const createHandoff = (body: { sessionId: number; reportId: number; recipientId: number; evidenceCallIds: string[]; nextStep: string }) =>
  http.post<never, ApiResult<HandoffItem>>('/team-handoffs', body)
export const listHandoffs = (teamId: EntityId) =>
  http.get<never, ApiResult<HandoffItem[]>>(`/team-handoffs/team/${teamId}`)
export const getHandoff = (id: EntityId) =>
  http.get<never, ApiResult<HandoffItem>>(`/team-handoffs/${id}`)
export const acceptHandoff = (id: number) =>
  http.post<never, ApiResult<HandoffItem>>(`/team-handoffs/${id}/accept`)
export const reviewHandoff = (id: number) =>
  http.post<never, ApiResult<HandoffItem>>(`/team-handoffs/${id}/review`)

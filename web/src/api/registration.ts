import { http, type ApiResult } from './http'

export interface RegistrationInvitation {
  id: number
  maskedCode: string
  status: 'ACTIVE' | 'USED' | 'REVOKED'
  createdAt: string
  usedBy: string | null
  usedAt: string | null
}
export const listRegistrationInvitations = () => http.get<never, ApiResult<RegistrationInvitation[]>>('/registration/invitations')
export const issueRegistrationInvitation = () => http.post<never, ApiResult<{ code: string; invitation: RegistrationInvitation }>>('/registration/invitations')
export const revokeRegistrationInvitation = (id: number) => http.post<never, ApiResult<null>>(`/registration/invitations/${id}/revoke`)

export interface OnboardingState {
  required: boolean
  teams: Array<{ id: number; name: string }>
  pendingTeam: string | null
}
export interface TeamJoinRequest { id: number; userId: number; username: string; nickname: string | null; createdAt: string }
export const getRegistrationOnboarding = () => http.get<never, ApiResult<OnboardingState>>('/registration/onboarding')
export const applyRegistrationTeam = (teamId: number) => http.post<never, ApiResult<null>>('/registration/onboarding/requests', { teamId })
export const listTeamJoinRequests = (teamId: number) => http.get<never, ApiResult<TeamJoinRequest[]>>(`/teams/${teamId}/join-requests`)
export const reviewTeamJoinRequest = (teamId: number, id: number, approve: boolean) =>
  http.post<never, ApiResult<null>>(`/teams/${teamId}/join-requests/${id}/review`, { approve })

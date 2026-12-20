import { http, type ApiResult } from './http'

export interface PunishmentItem {
  id: number
  userId: number
  username: string
  nickname: string
  kind: 'BAN' | 'LIMIT'
  reason: string | null
  operator: string
  startAt: string
  expireAt: string | null
  createdAt: string
}

export const listPunishments = () =>
  http.get<never, ApiResult<PunishmentItem[]>>('/punishments')

export const punishUser = (body: {
  userId: number
  kind: 'BAN' | 'LIMIT'
  reason?: string
} & ({ hours: number; permanent?: false } | { permanent: true; hours?: never })) => http.post<never, ApiResult<unknown>>('/punishments', body)

export const revokePunishment = (id: number) =>
  http.post<never, ApiResult<null>>(`/punishments/${id}/revoke`)

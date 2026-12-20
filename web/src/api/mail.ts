import { http, type ApiResult } from './http'
export type MailEvent = 'alert' | 'inspection' | 'security'

export interface MailAdminConfig {
  enabled: boolean
  smtpHost: string
  smtpPort: number
  smtpSsl: string
  fromAddress: string
  secretSet: boolean
  codeSubject?: string
  codeBody?: string
}

export interface MailAdminConfigBody {
  enabled?: boolean
  smtpHost?: string
  smtpPort?: string
  smtpSsl?: string
  fromAddress?: string
  secret?: string
  codeSubject?: string
  codeBody?: string
}

export interface MailMyConfig {
  enabled: boolean
  address: string
  /** 注册时填的邮箱：通知邮箱留空时用它 */
  defaultAddress: string
  globalEnabled: boolean
  events?: MailEvent[]
}

export const getMailAdminConfig = () =>
  http.get<never, ApiResult<MailAdminConfig>>('/mail/config')

export const saveMailAdminConfig = (body: MailAdminConfigBody) =>
  http.post<never, ApiResult<MailAdminConfig>>('/mail/config', body)

export const testMail = (to: string) =>
  http.post<never, ApiResult<{ ok: boolean }>>('/mail/test', { to })

export const getMyMail = () =>
  http.get<never, ApiResult<MailMyConfig>>('/mail/my')

export const saveMyMail = (body: { enabled?: boolean; address?: string; events?: MailEvent[] }) =>
  http.post<never, ApiResult<MailMyConfig>>('/mail/my', body)

export const testMyMail = (to?: string) =>
  http.post<never, ApiResult<{ ok: boolean }>>('/mail/my/test', { to })

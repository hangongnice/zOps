import { http, type ApiResult } from './http'

export interface LoginResult {
  username: string
  nickname: string
  admin?: boolean
  owner?: boolean
}

export interface RegisterPayload {
  username: string
  password: string
  nickname?: string
  email?: string
  code?: string
  deploymentMode?: 'personal' | 'enterprise'
  setupToken?: string
  inviteCode?: string
}

export interface CaptchaChallenge {
  id: string
  image: string
}

/** 注册页的算式验证码：拿一道题。 */
export function fetchCaptcha() {
  return http.get<never, ApiResult<CaptchaChallenge>>('/auth/captcha')
}

/** 提交答案；答对返回一次性凭证 token。 */
export function verifyCaptcha(id: string, answer: string) {
  return http.post<never, ApiResult<{ token: string; ttlSeconds: number }>>('/auth/captcha/verify', {
    id,
    answer,
  })
}

export function sendRegisterEmailCode(email: string, captchaToken: string, inviteCode?: string) {
  return http.post<never, ApiResult<{ sent: boolean }>>('/auth/email-code', {
    email,
    captchaToken,
    inviteCode,
  })
}

/** 找回密码：发送重置验证码。 */
export function sendResetCode(account: string) {
  return http.post<never, ApiResult<{ sent: boolean }>>('/auth/reset-code', { account })
}

/** 找回密码：用验证码重置。 */
export function resetPassword(account: string, code: string, newPassword: string) {
  return http.post<never, ApiResult<{ ok: boolean }>>('/auth/reset-password', {
    account,
    code,
    newPassword,
  })
}

export function loginApi(username: string, password: string, base?: string) {
  return http.post<never, ApiResult<LoginResult>>('/auth/login', { username, password },
    base ? { baseURL: `${base}/api` } : undefined)
}

export function registerApi(payload: RegisterPayload) {
  return http.post<never, ApiResult<LoginResult>>('/auth/register', payload)
}

/** 登出：让后端清掉 HttpOnly Cookie（前端本来也读不到它）。 */
export function logoutApi() {
  return http.post<never, ApiResult<null>>('/auth/logout')
}

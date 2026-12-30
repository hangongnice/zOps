import { Capacitor, registerPlugin } from '@capacitor/core'
import { preserveIds, routeId } from './entityId'
import type { MeInfo } from './models'
import { newRequestId } from './requestId'

interface Identity {
  id: string
  username: string
}
interface Scope {
  base: string
  mode: string
}
const loginSession = registerPlugin<{
  save(o: Scope & Identity & { token: string }): Promise<void>
  read(o: Scope): Promise<Identity & { token: string }>
  clear(): Promise<void>
}>('LoginSession')

export function forgetLogin() {
  // Do this before waiting for logout, even when the server cannot be reached.
  localStorage.removeItem('v2.session')
  if (Capacitor.getPlatform() === 'android') void loginSession.clear().catch(() => {})
}

interface Request {
  url: string
  method: 'GET' | 'PUT' | 'POST' | 'DELETE'
  key?: string
  binary?: boolean
  boundary?: string
  body?: string
  token: string
  timeout: number
}
export interface DutyState {
  enabled: boolean
  notificationsAllowed: boolean
  lastSuccessAt: number
  recoveredAt: number
  failures: number
}
export const Duty = registerPlugin<{
  permission(): Promise<void>
  enable(o: { base: string; token: string; last: string; paged: boolean }): Promise<void>
  state(): Promise<DutyState>
  stop(): Promise<void>
  poke(): Promise<void>
}>('Duty')
const native = registerPlugin<{
  request(o: Request): Promise<{ status: number; text: string }>
  save(o: { url: string; token: string; size: string; name: string }): Promise<void>
}>('ZopsHttp')
async function browser({ url, token, method, key, body, timeout, binary, boundary }: Request) {
  const r = await fetch(url, {
    method,
    body: binary ? Uint8Array.from(atob(body!), (s) => s.charCodeAt(0)) : body,
    credentials: 'omit',
    redirect: 'error',
    headers: {
      ...(key ? { 'Idempotency-Key': key } : {}),
      ...(token ? { Authorization: 'Bearer ' + token } : {}),
      ...(body
        ? {
            'Content-Type': boundary
              ? 'multipart/form-data; boundary=' + boundary
              : binary
                ? 'application/octet-stream'
                : 'application/json'
          }
        : {})
    },
    signal: AbortSignal.timeout(timeout)
  })
  return { text: await r.text(), status: r.status }
}
export class ApiError extends Error {
  constructor(
    message: string,
    readonly code: number
  ) {
    super(message)
  }
}
export const message = (e: unknown) =>
  e instanceof Error && /[\u4e00-\u9fa5]/.test(e.message) ? e.message : '服务连接失败，请检查地址和网络'
export class Client {
  private token = ''
  active = true
  constructor(
    readonly base: string,
    private expired: () => void
  ) {}
  async login(username: string, password: string) {
    const data = await this.post<{ token: string }>('/auth/token', { username, password })
    this.acceptToken(data?.token)
  }
  private acceptToken(token: string) {
    if (!token || typeof token !== 'string' || /[\r\n]/.test(token)) throw Error('服务未返回客户端令牌')
    this.token = token
  }
  async remember(me: MeInfo, mode: string) {
    await loginSession.save({
      base: this.base,
      mode,
      id: String(me.id),
      username: me.username,
      token: this.token
    })
    localStorage.setItem('v2.session', '1')
  }
  async restore(mode: string): Promise<Identity> {
    const saved = await loginSession.read({ base: this.base, mode })
    if (!this.active || routeId(saved.id) == null || !saved.username) throw Error('登录状态不可用')
    this.acceptToken(saved.token)
    return { id: saved.id, username: saved.username }
  }
  async identity(expected?: Identity) {
    const me = await this.get<MeInfo>('/users/me', 9000)
    if (routeId(me?.id) == null || !me.username) throw Error('服务未返回有效身份')
    if (
      expected &&
      (String(me.id) !== expected.id || me.username !== expected.username || me.mustChangePassword)
    )
      throw new ApiError('账号状态已变化，请重新登录', 401)
    if (me.teamSelectionRequired && !me.mustChangePassword)
      throw new ApiError('请先在网页版完成团队加入申请，再登录手机端', 403)
    return me
  }
  async verifiedIdentity(mode: string, expected?: Identity) {
    const [user, space] = await Promise.allSettled([this.identity(expected), this.verifyMode(mode)])
    // 断网与身份失效同时发生时，优先处理明确拒绝，不能保留无效会话。
    for (const result of [user, space]) {
      if (result.status === 'rejected' && result.reason instanceof ApiError &&
          (result.reason.code === 401 || result.reason.code === 403)) throw result.reason
    }
    if (user.status === 'rejected') throw user.reason
    if (space.status === 'rejected') throw space.reason
    return user.value
  }
  private async verifyMode(mode: string) {
    const platform = await this.get<{ mode: string }>('/system/mode', 9000)
    if (!platform?.mode) throw Error('服务未返回有效的版本信息')
    if (platform.mode !== mode) throw new ApiError('服务版本与所选空间不符，请检查版本和团队路径', 403)
  }
  async enableDuty() {
    // 分页接口按 ID 倒序，避免同秒通知只按时间排序时漏提醒。
    let latest: { id: string | number }[], paged = true
    try {
      latest = (await this.get<{ items: typeof latest }>('/notifications/page?unreadOnly=true')).items
    } catch (e) {
      if (!(e instanceof ApiError && e.code === 404)) throw e
      paged = false
      latest = await this.get<typeof latest>('/notifications/my?read=false&limit=1')
    }
    if (!this.active || !this.token) throw Error('登录已失效')
    if (!Array.isArray(latest) || (latest.length && !routeId(latest[0]?.id))) throw Error('未能核对消息起点，请重试')
    await Duty.enable({ base: this.base, token: this.token, last: String(latest[0]?.id ?? 0), paged })
    if (!this.active) await Duty.stop()
  }
  end() {
    this.token = ''
    this.active = false
  }
  get<T>(path: string, timeout = 20000) {
    return this.request<T>('GET', path, undefined, timeout)
  }
  private async request<T>(
    method: Request['method'],
    path: string,
    body?: string,
    timeout = 30000,
    key?: string,
    binary = false,
    boundary?: string
  ): Promise<T> {
    if (!this.active) throw Error('会话已退出')
    const opts = {
      url: this.base + '/api' + path,
      token: this.token,
      method,
      key,
      body,
      timeout,
      binary,
      boundary
    }
    const { text, status } = Capacitor.isNativePlatform() ? await native.request(opts) : await browser(opts)
    // Sign-out is the only response we still need after clearing the local session.
    if (!this.active && path !== '/auth/logout') throw Error('会话已切换')
    // A proxy can return an empty or malformed 401 body.
    if (status === 401 && this.token) {
      this.expired()
      throw new ApiError('登录状态已失效，请重新登录', 401)
    }
    const data = text.trim().startsWith('{') ? JSON.parse(preserveIds(text)) : null
    if (status === 401 || data?.code === 401) {
      if (this.token) this.expired()
      throw new ApiError(data?.message || '登录已失效，请重新登录', 401)
    }
    if (status < 200 || status >= 300 || data?.code !== 0)
      throw new ApiError(
        data?.message ||
          (status === 403
            ? '当前身份无操作权限'
            : status === 404
              ? '接口不存在，请核对服务与团队路径'
              : '响应异常，请核对服务、证书与路径'),
        data?.code || status
      )
    return data.data
  }
  post<T = unknown>(path: string, data: unknown = {}, timeout = 30000, key?: string) {
    return this.request<T>('POST', path, JSON.stringify(data), timeout, key)
  }
  put<T = unknown>(path: string, data: unknown) {
    return this.request<T>('PUT', path, JSON.stringify(data))
  }
  private encoded(part: Blob) {
    return new Promise<string>((resolve, reject) => {
      const reader = new FileReader()
      reader.onload = () => resolve(String(reader.result).split(',')[1])
      reader.onerror = () => reject(Error('无法读取本地文件'))
      reader.readAsDataURL(part)
    })
  }
  async chunk(upload: string, index: number, part: Blob) {
    return this.request<void>(
      'PUT',
      '/upload/' + upload + '/chunk/' + index,
      await this.encoded(part),
      120000,
      undefined,
      true
    )
  }
  async transcribe(wav: Blob, signal: AbortSignal) {
    if (!this.base.startsWith('https:')) throw Error('语音转写需要 HTTPS 连接')
    const boundary = newRequestId()
    const raw = await this.encoded(
      new Blob([
        '--' +
          boundary +
          '\r\nContent-Disposition: form-data; name="file"; filename="speech.wav"\r\nContent-Type: audio/wav\r\n\r\n',
        wav,
        '\r\n--' + boundary + '--\r\n'
      ])
    )
    if (signal.aborted) throw Error('已取消语音转写')
    return this.request<{ text: string }>(
      'POST',
      '/llm/my/speech/transcribe',
      raw,
      90000,
      undefined,
      true,
      boundary
    )
  }
  async download(id: string, size: number, name: string) {
    if (!this.active || !/^[-0-9a-f]{36}$/i.test(id) || !Number.isSafeInteger(size) || size < 0)
      throw Error('下载信息无效')
    const url = this.base + '/api/ops/files/download/' + id
    if (Capacitor.isNativePlatform()) return native.save({ url, token: this.token, name, size: String(size) })
    const r = await fetch(url, {
      headers: { Authorization: 'Bearer ' + this.token },
      redirect: 'error',
      credentials: 'omit'
    })
    if (!r.ok || !r.headers.get('content-type')?.includes('application/octet-stream'))
      throw Error('下载失败，请检查权限')
    const blob = await r.blob()
    if (!this.active || blob.size !== size) throw Error('文件大小校验失败')
    const a = document.createElement('a')
    a.href = URL.createObjectURL(blob)
    a.download = name
    a.click()
    setTimeout(() => URL.revokeObjectURL(a.href), 30000)
  }
  remove<T = void>(path: string, data?: unknown, timeout = 30000) {
    return this.request<T>('DELETE', path, JSON.stringify(data), timeout)
  }
}

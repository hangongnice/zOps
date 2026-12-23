import axios from 'axios'
import { ElMessage } from 'element-plus'
import { preserveIds } from '@/utils/entityId'
import { useAuthStore } from '@/stores/auth'
import { workspaceBase, workspacePath } from '@/utils/workspace'

export interface ApiResult<T> {
  code: number
  message: string
  data: T
}

export async function unwrapResult<T>(request: Promise<ApiResult<T>>, fallback = '请求失败，请重试'): Promise<T> {
  const response = await request
  if (response.code !== 0) throw Object.assign(new Error(response.message || fallback), {code:response.code})
  return response.data
}

export const http = axios.create({
  baseURL: workspacePath('/api'),
  transformResponse: [
    function (data) {
      return !this.responseType || this.responseType === 'json' ? preserveIds(data) : data
    },
    ...[axios.defaults.transformResponse ?? []].flat(),
  ],
  timeout: 15000
})

function handleUnauthorized() {
  const auth = useAuthStore()
  auth.clear()
  if (!window.location.pathname.endsWith('/login')) {
    const path = window.location.pathname.slice(workspaceBase.length)
    window.location.href = workspacePath('/login') + '?expired=1&returnTo=' + encodeURIComponent(path)
  }
}

/**
 * 把后端的中文提示翻成给人看的话。
 *
 * <p>后端所有业务错误都带一句可读的中文 message（"只有添加这台主机的人可以…"）。
 * 直接把 axios 的英文原文抛给用户（"Request failed with status code 403"、
 * "Network Error"、"timeout of 15000ms exceeded"）是"专业运维平台"最容易破功的一处，
 * 所以这里统一兜住。
 */
export function toUserMessage(e: unknown, fallback = '操作失败，请稍后重试'): string {
  if (typeof e === 'string' && e.trim()) return e
  if (e && typeof e === 'object') {
    const anyE = e as {
      message?: unknown
      response?: { data?: { message?: unknown } }
    }
    const fromBody = anyE.response?.data?.message
    if (typeof fromBody === 'string' && fromBody.trim()) return fromBody
    const direct = anyE.message
    if (typeof direct === 'string' && direct.trim()) {
      // axios 的英文原文对用户没有意义，换成人话
      if (/network error/i.test(direct)) return '暂时无法连接服务，请检查网络或稍后重试'
      if (/timeout/i.test(direct)) return '请求超时，请稍后重试'
      if (/failed to fetch/i.test(direct)) return '连不上主机，请检查网络'
      if (/status code \d+/.test(direct)) {
        const m = direct.match(/status code (\d+)/)
        const code = m ? Number(m[1]) : 0
        if (code === 401) return '登录状态已失效，请重新登录'
        if (code === 403) return '无权限执行此操作'
        if (code === 404) return '请求的内容不存在'
        if (code === 409) return '数据冲突，请检查是否重复提交'
        if (code === 429) return '请求过于频繁，请稍后再试'
        return `请求失败（${code}）`
      }
      return direct
    }
  }
  return fallback
}

/**
 * 把异常转成可以直接显示给用户的一句话。
 *
 * <p>`toUserMessage` 只兜住了 axios 层的英文原文；组件里读响应字段时抛出的
 * TypeError（"Cannot read properties of null (reading 'model')"）不经过拦截器，
 * 会被 `e.message` 原样显示到界面上。后端所有业务提示都是中文，因此这里用
 * 「是否含中文」做判据：不含中文的一律视为技术异常，换成人话。
 */
export function toErrorText(e: unknown, fallback = '操作失败，请稍后重试'): string {
  const raw =
    typeof e === 'string' ? e.trim() : e instanceof Error ? (e.message || '').trim() : ''
  if (!raw) return fallback
  if (!/[\u4e00-\u9fa5]/.test(raw)) return fallback
  return raw
}

function warnIfAuditMissing(response?: { headers?: Record<string, unknown> }) {
  if (response?.headers?.['x-zops-audit'] === 'unconfirmed') {
    ElMessage.warning({ message: '审计记录未确认写入。请核对远端执行结果，避免重复操作。', duration: 0, showClose: true, grouping: true })
  }
}

http.interceptors.response.use(
  (res) => {
    warnIfAuditMissing(res)
    const body = res.data

    if (body && typeof body.code === 'number' && body.code === 401
        && useAuthStore().loggedIn) {
      handleUnauthorized()
    }
    return body
  },
  async (error) => {
    warnIfAuditMissing(error?.response)
    // 只对 GET 做一次带抖动的重试：GET 是幂等的，网络抖一下就失败太脆；
    // 写操作/模型调用绝不能重试 —— 会重复执行、双倍计费（评审 §4）。
    const cfg = error?.config as (Record<string, unknown> & { method?: string }) | undefined
    if (cfg && cfg.method === 'get' && !cfg.__retried && !error?.response) {
      cfg.__retried = true
      await new Promise((r) => setTimeout(r, 150 + Math.random() * 250))
      return http.request(cfg)
    }

    const status = error?.response?.status
    if (status === 401) {
      handleUnauthorized()
    }

    // 后端的业务错误现在用真实的 HTTP 状态码返回（400/403/404/409/429…），
    // 但 body 结构没变 —— 仍然带着 code 与中文 message。
    // 这里把它还原成"正常响应"交回调用方：调用方那 100 多处 `resp.code !== 0`
    // 的判断才能继续按同一套口径工作，也不会有一半请求改走 catch 分支。
    const body = error?.response?.data
    if (body && typeof body === 'object' && typeof body.code === 'number') {
      // 404「接口不存在」几乎总是后端进程比前端旧（新接口还没加载）。
      // 直接说清楚怎么恢复，省得对着一条 404 去查代码。
      if (body.code === 404 && typeof body.message === 'string'
          && body.message.startsWith('接口不存在')) {
        return {
          ...body,
          message: `${body.message}。后端可能还在跑旧版本，重启后端服务后再试。`,
        }
      }
      return body
    }

    // 真的连不上（后端没起 / 断网 / 超时）：抛一个带中文 message 的 Error，
    // 让各页面的 `e instanceof Error ? e.message : ...` 拿到的是人话，
    // 而不是 axios 的英文原文。
    const wrapped = new Error(toUserMessage(error))
    ;(wrapped as unknown as { code?: number }).code = status ?? 0
    return Promise.reject(wrapped)
  }
)

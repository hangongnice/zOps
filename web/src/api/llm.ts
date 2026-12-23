import type { EntityId } from '@/utils/entityId'
import { http, type ApiResult } from './http'

export interface LlmProvider {
  id: string
  displayName: string
  baseUrl: string
  usable: boolean
  note: string
}

export type WebSearchMode = 'ENABLED' | 'DISABLED' | 'INHERIT'
export interface TeamSearchPermission {
  name: string
  mode: WebSearchMode
  allowed: boolean
  canManage: boolean
}

export interface LlmConfig {
  webSearchTeams?: Record<EntityId, TeamSearchPermission>
  webSearchPlatformMode?: 'TEAMS' | 'ENABLED' | 'DISABLED'
  webSearchPlatformAdmin?: boolean
  webSearchPreference?: boolean
  provider: string
  model: string
  customBaseUrl: string
  contextWindow: number
  contextWindows: Record<string, number>
  effort: string
  efforts: Record<string, string>
  hasKey: boolean
  maskedKey: string
  keySource: string
  speechEnabled?: boolean
  speechKeyConfigured?: boolean
  webSearchSupported: boolean
  webSearchEnabled: boolean
  webSearchRawEnabled: boolean
  webSearchMasterEnabled?: boolean
  webSearchMaskedKey: string
  providers: LlmProvider[]
  saved: Record<string, { model: string; customBaseUrl: string; hasKey: boolean; maskedKey: string }>
  savedByUser?: {
    provider: string
    saved: Record<string, {
      model: string
      customBaseUrl: string
      keyUnreadable?: boolean
      hasKey: boolean
      maskedKey: string
      contextWindow: number
      effort: string
    }>
  }
  userConfigured?: boolean
  globalImportAvailable?: boolean
  freeModel?: {
    available: boolean
    provider: string
    model: string
    usingFree: boolean
    dailyRequests: number
    dailyTokens: number
    ratePerMinute: number
    todayRequests: number
    todayTokens: number
  }
}

export interface LlmTestResult {
  ok: boolean
  stage?: 'models' | 'chat'
  chatProbe?: boolean
  chatReply?: string
  hint?: string
  models?: string[]
  count?: number
  provider?: string
  currentModel?: string
  currentModelAvailable?: boolean
  durationMs: number
  error?: string
}

export const getLlmConfig = () => http.get<never, ApiResult<LlmConfig>>('/llm')

export const toggleWebSearch = (enabled: boolean) =>
  http.post<never, ApiResult<LlmConfig>>('/llm/web-search', { enabled })

// 拉模型列表在服务端同样按 llm.timeout-seconds（默认 60 秒）等上游，
// 用全局默认的 15 秒会先超时，用户看到「请求超时」而服务端还在正常等。
const MODELS_TIMEOUT = 65_000
const MODEL_TEST_TIMEOUT = 70_000

// ---------------- 普通用户自己的模型配置（只影响本人） ----------------

export const getMyLlmConfig = () => http.get<never, ApiResult<LlmConfig>>('/llm/my')

export const updateMyLlmConfig = (body: {
  provider?: string
  model?: string
  apiKey?: string
  customBaseUrl?: string
  contextWindow?: number
  effort?: string
}) => http.post<never, ApiResult<LlmConfig>>('/llm/my', body)

export const resetMyLlm = () => http.post<never, ApiResult<LlmConfig>>('/llm/my/reset')

/** 只清空本人某个厂商的配置（Key / 模型 / 地址 / 窗口 / 强度），其它厂商原样保留。 */
export const resetMyLlmProvider = (provider: string) =>
  http.post<never, ApiResult<LlmConfig>>('/llm/my/reset-provider', undefined, { params: { provider } })

export const importMyLlmFromGlobal = () =>
  http.post<never, ApiResult<LlmConfig>>('/llm/my/import-global')

export const clearMyLlmKey = (provider: string) =>
  http.post<never, ApiResult<LlmConfig>>('/llm/my/clear-key', undefined, { params: { provider } })

export const testMyLlm = () =>
  http.post<never, ApiResult<LlmTestResult>>('/llm/my/test', null, { timeout: MODEL_TEST_TIMEOUT })

export const listMyLlmModels = (draft?: { provider: string; apiKey?: string; customBaseUrl?: string }) =>
  http.post<never, ApiResult<{
    ok: boolean
    models: string[]
    /** 上游 GET /models 里声明的上下文窗口（token）；没说过的模型不在表里 */
    contextWindows?: Record<string, number>
    error?: string
  }>>(
    '/llm/my/models', draft ?? null, { timeout: MODELS_TIMEOUT, headers: { 'Content-Type': 'application/json' } })

export const setMyWebSearch = (enabled: boolean) =>
  http.post<never, ApiResult<LlmConfig>>('/llm/my/web-search', { enabled })

export const clearMyWebSearchKey = () =>
  http.delete<never, ApiResult<LlmConfig>>('/llm/my/web-search/key')

export const saveMyWebSearchKey = (apiKey: string) =>
  http.post<never, ApiResult<LlmConfig>>('/llm/my/web-search/key', { apiKey })

// ---------------- 平台免费模型（管理员配置，普通用户无 Key 时使用） ----------------

export interface FreeProviderSaved {
  /** 该厂商各自保存的模型名 */
  model: string
  /** 仅自定义厂商会用到 */
  customBaseUrl: string
  /** 只回掩码；空串表示这个厂商还没存 Key */
  maskedKey: string
  configured: boolean
}

export interface FreeModelConfig {
  enabled: boolean
  configured: boolean
  provider: string
  model: string
  customBaseUrl: string
  maskedKey: string
  dailyRequests: number
  dailyTokens: number
  ratePerMinute: number
}

export interface FreeModelUsageUser {
  /** 后端返回的用户 id */
  id: number
  /** 旧字段名，兼容早期后端 */
  userId?: number
  username: string
  nickname: string
  requests: number
  tokens: number
}

export interface FreeModelAdminView {
  config: FreeModelConfig
  /** 按厂商 id 索引的已保存配置（后端放在响应顶层，后台切厂商时回填用） */
  providers?: Record<string, FreeProviderSaved>
  today: { requests: number; tokens: number; users: number }
  users: FreeModelUsageUser[]
}

export const getFreeLlmConfig = () =>
  http.get<never, ApiResult<FreeModelAdminView>>('/llm/free')

export const updateFreeLlmConfig = (body: {
  enabled?: boolean
  provider?: string
  model?: string
  apiKey?: string
  customBaseUrl?: string
  dailyRequests?: number
  dailyTokens?: number
  ratePerMinute?: number
}) => http.post<never, ApiResult<FreeModelAdminView>>('/llm/free', body)

export const clearFreeLlmKey = (provider?: string) =>
  http.post<never, ApiResult<FreeModelAdminView>>(
    '/llm/free/clear-key',
    undefined,
    { params: provider ? { provider } : undefined },
  )

/** 「测试连接」结果：没填的字段由后端回落到该厂商已保存的值。 */
export interface FreeLlmTestResult {
  ok: boolean
  stage?: 'models' | 'chat' | 'model' | 'key'
  error?: string
  hint?: string
  models?: string[]
  count?: number
  provider?: string
  currentModel?: string
  currentModelAvailable?: boolean
  chatProbe?: boolean
  chatReply?: string
  durationMs?: number
}

export const testFreeLlmConfig = (body: {
  provider?: string
  model?: string
  apiKey?: string
  customBaseUrl?: string
}) => http.post<never, ApiResult<FreeLlmTestResult>>('/llm/free/test', body, { timeout: MODEL_TEST_TIMEOUT })

export const configureSpeech = (enabled: boolean, apiKey?: string) =>
  http.post<never, ApiResult<LlmConfig>>('/llm/my/speech', { enabled, apiKey })

export function transcribeSpeech(wav: Blob, signal: AbortSignal) {
  const body = new FormData()
  body.append('file', wav, 'speech.wav')
  return http.post<never, ApiResult<{ text: string }>>('/llm/my/speech/transcribe', body,
    { timeout: 90000, signal })
}

export const setTeamWebSearch = (teamId: EntityId, mode: WebSearchMode) =>
  http.post<never, ApiResult<LlmConfig>>('/llm/my/web-search/team', {teamId, mode})

export const delegateWebSearch = () =>
  http.post<never, ApiResult<LlmConfig>>('/llm/web-search/delegate')

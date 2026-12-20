import { http, type ApiResult } from './http'
import type { MaterialSource } from '@/utils/resourceChat'

export interface AgentSession {
  id: number
  title: string
  hostId: number | null
  groupId?: number | null
  status: string

  roundCount: number

  modelUsed: string
  createdAt: string
  updatedAt: string

  /** 列表接口带回：该会话是否还有诊断在跑（支持多会话并行后用于侧栏标记） */
  running?: boolean

  messages?: AgentMessage[]
  events?: Array<{ id: number; type: string; data: Record<string, unknown> }>
  remediations?: RemediationResult[]
}

export interface AgentMessage {
  role: string
  content: string | null
  toolCallId?: string
  toolCallsJson?: string
  reasoningContent?: string
}

export interface UsageStat {
  model: string

  promptTokens: number

  completionTokens: number

  totalTokens: number

  cachedTokens: number | null

  reasoningTokens: number | null

  contextTokens: number

  contextWindow: number

  systemTokens: number

  toolsTokens: number

  messageTokens: number
}

export type AgentEvent =

  | { Reasoning: { text: string } }

  | { AssistantText: { text: string } }

  | { Usage: { usage: UsageStat; round: number } }

  | {
      ToolCall: {
        callId: string
        toolName: string
        command: string
        purpose: string
        hostId: number | null
        readOnly: boolean
        /** true = 命令刚开跑、护栏还没判定，此时 readOnly 不可信 */
        pending?: boolean
      }
    }

  | {
      ToolResult: {
        callId: string
        toolName: string
        exitCode: number | null
        ok: boolean
        durationMs: number
        stdout: string
        stderr: string
        errorMessage: string | null
      }
    }

  | {
      ApprovalNeeded: {
        callId: string
        toolName: string
        hostId: number | null
        hostName: string
        command: string
        reason: string
        purpose: string
      }
    }

  | {
      Final: {
        text: string
        rounds: number
        totalMs: number

        usage: UsageStat
      }
    }

  | {
      Report: {
        severity: 'high' | 'medium' | 'low' | 'none' | 'unknown'
        rootCause: string
        evidence: string
        fixCommand: string
        verify: string
        verifyExpected?: string
        hostId?: number | null
        reportId?: number
        fixExecuted: boolean

        options: string[]

        recommend: string
      }
    }

  | { Review: { callId: string; command: string; risk: string; allow: boolean; reason: string } }

  | { Failed: { message: string } }

/**
 * 增强提示词：把简单描述改写成清晰的诊断请求。
 *
 * <p>这是一次**同步**的模型调用，必须单独放宽超时：后端给模型的等待上限是
 * {@code llm.timeout-seconds}（默认 60 秒），而 http.ts 的全局默认只有 15 秒。
 * 带推理的模型思考十几秒很常见，用默认超时会让浏览器先中断，
 * 用户看到一句无厘头的 "timeout of 15000ms exceeded"，而服务端还在继续等模型、
 * 额度也已经记了一次。口径与 testMyLlm 保持一致（70 秒）。
 */
export const enhancePrompt = (text: string, scope?: 'inspection') =>
  http.post<never, ApiResult<{ text: string }>>(
    '/agent/enhance', { text, scope }, { timeout: 70000 })

export const createSession = (  hostId: number | null,
  groupId?: number | null,
  taskMode?: 'DIAGNOSE' | 'DEPLOY' | 'MATERIAL',
  collabMode?: 'SOLO' | 'PANEL',
  workspaceId?: number | null,
  materialSource?: MaterialSource,
) =>
  http.post<never, ApiResult<AgentSession>>('/agent/sessions', {
    hostId,
    groupId: groupId ?? null,
    taskMode: taskMode ?? null,
    collabMode: collabMode ?? null,
    workspaceId: workspaceId ?? null,
    materialSource,
  })

/**
 * 会话列表。
 *
 * @param workspaceId 传数字只看该工作区；传 0 只看未分组；不传看全部
 */
/**
 * 批准本轮部署计划。
 *
 * 批准后普通写操作不再逐条弹审批；危险档仍由护栏和执行模式判定。
 */
export const approvePlan = (sessionId: number) =>
  http.post<never, ApiResult<{ approved: boolean }>>(
    `/agent/sessions/${sessionId}/approve-plan`,
  )

export const todayDiagnoses = () => http.get<never, ApiResult<number>>('/agent/sessions/today-count')

export const listSessions = (workspaceId?: number | null) =>
  http.get<never, ApiResult<AgentSession[]>>('/agent/sessions', {
    params: workspaceId == null ? {} : { workspaceId },
  })

/** 新服务端分批读取，再按原有契约还原历史；旧服务端仍可使用原接口。 */
export async function getSession(id: number, signal?: AbortSignal): Promise<ApiResult<AgentSession>> {
  const first = await http.get<never, ApiResult<AgentSession & { nextBefore?: string | null }>>(`/agent/sessions/${id}/paged`, { signal })
  if (first.code === 404) return http.get<never, ApiResult<AgentSession>>(`/agent/sessions/${id}`, { signal })
  if (first.code !== 0) return first
  const pages: AgentMessage[][] = [first.data.messages || []]
  let cursor = first.data.nextBefore
  const seen = new Set<string>()
  while (cursor != null) {
    if (!/^\d+$/.test(cursor) || seen.has(cursor)) throw new Error('会话历史游标无效，请刷新后重试')
    seen.add(cursor)
    const page = await http.get<never, ApiResult<{ messages: AgentMessage[]; nextBefore: string | null }>>(
      `/agent/sessions/${id}/messages`, { params: { before: cursor }, signal },
    )
    if (page.code !== 0) return { code: page.code, message: page.message, data: first.data }
    pages.push(page.data.messages)
    cursor = page.data.nextBefore
  }
  first.data.messages = pages.reverse().flat()
  return first
}

export const deleteSession = (id: number) =>
  http.delete<never, ApiResult<null>>(`/agent/sessions/${id}`)

export const deleteSessions = (ids: number[]) =>
  http.delete<never, ApiResult<{ deleted: number; skipped: number }>>('/agent/sessions', {
    data: { ids },
  })

export const chat = (
  id: number,
  message: string,
  hostId?: number,
  groupId?: number | null,
  images?: string[],
  expertKeys?: string[],
  thinkingLevel?: string,
  attachmentIds?: number[],
  expectedGroupHosts?: number[],
) =>
  http.post<never, ApiResult<{ accepted: boolean; sessionId: number }>>(
    `/agent/sessions/${id}/chat`,
    { message, hostId, groupId: groupId ?? null, images: images ?? null,
      expertKeys: expertKeys?.length ? expertKeys : null,
      thinkingLevel: thinkingLevel || null,
      attachmentIds: attachmentIds?.length ? attachmentIds : null, expectedGroupHosts }
  )

export const approve = (id: number, callId: string, approved: boolean, reason?: string) =>
  http.post<never, ApiResult<{ accepted: boolean; approved: boolean }>>(
    `/agent/sessions/${id}/approve`,
    { callId, approved, reason }
  )

export interface PendingCommandApproval {
  callId: string; toolName: string; hostId: number | null; hostName: string
  command: string; reason: string; purpose: string
}
export const getPendingApproval = (id: number) =>
  http.get<never, ApiResult<PendingCommandApproval | null>>(`/agent/sessions/${id}/pending-approval`)

export const cancelChat = (id: number) =>
  http.post<never, ApiResult<{ cancelling: boolean }>>(`/agent/sessions/${id}/cancel`)

// 结论卡等待超时后的自动选择；返回空串表示无法判断，应继续等待用户。
// 没有推荐项时这是一次同步模型调用，超时口径与 enhance 一致（后端最多等 60 秒）。
export const autoChoose = (body: {
  context?: string
  options: string[]
  recommend?: string
}) =>
  http.post<never, ApiResult<{ chosen: string }>>(
    '/agent/auto-choose', body, { timeout: 70000 })

// SSE 不能带 Authorization 头，改用一次性 ticket：建流前先换票（60 秒过期、用一次即废）
export const streamTicket = (id: number) =>
  http.post<never, ApiResult<{ ticket: string; expiresIn: number }>>(
    `/agent/sessions/${id}/stream-ticket`
  )

export interface RemediationResult {
  reportId: number
  stage: string
  message: string
  fix?: { exitCode?: number; stdout?: string; stderr?: string; errorMessage?: string }
  verify?: { exitCode?: number; stdout?: string; stderr?: string; errorMessage?: string }
}
export const remediateReport = (sessionId: number, reportId: number, force = false) =>
  http.post<never, ApiResult<RemediationResult>>(
    `/agent/sessions/${sessionId}/reports/${reportId}/remediation`, { force }, { timeout: 90000 })

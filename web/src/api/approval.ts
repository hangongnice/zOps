import type { EntityId } from '@/utils/entityId'
import { http, type ApiResult } from './http'

/**
 * 团队高危操作审批（真实后端）。
 *
 * <p>这条链路是「申请 → 同团队另一名管理员审批 → 平台真实执行 → 写入审计」，
 * 不是前端状态。批准之后命令已经在本机跑过了，结果（退出码与脱敏输出）也跟着记录回来。
 */
export type ApprovalRisk = 'LOW' | 'MEDIUM' | 'HIGH'
export type ApprovalStatus =
  | 'PENDING'
  | 'APPROVED'
  /** 已被审批人占用、命令正在执行 */
  | 'EXECUTING'
  /** 占用后结果不明，不再自动重试 */
  | 'UNKNOWN'
  | 'REJECTED'
  | 'EXPIRED'
  | 'CANCELED'

export type ApprovalAiEvaluationMode = 'AI_WITH_POLICY' | 'RULE_ONLY'
export type ApprovalAiActionMode = 'AUTO_APPROVE_AND_ESCALATE' | 'ADVISORY_ONLY'
export type ApprovalAiDecision = 'APPROVE' | 'ESCALATE' | 'REJECT'
export type ApprovalAiActionTaken = 'AUTO_APPROVED' | 'ESCALATED_TO_LEADER' | 'ADVISORY_ONLY' | 'FAILED'

export interface ApprovalAiReview {
  id: number
  teamId: number
  targetType: 'COMMAND' | 'VM_QUOTA'
  targetId: number
  triggerMode: 'MANUAL_EVAL' | 'MANUAL_AUTO_APPROVE' | 'SCHEDULED' | 'BATCH_RUN' | string
  decision: ApprovalAiDecision
  actionTaken: ApprovalAiActionTaken
  aiRisk: 'LOW' | 'MEDIUM' | 'HIGH' | 'UNKNOWN' | string
  matchedRule?: string | null
  reason: string
  suggestion?: string | null
  operatorName?: string | null
  createdAt: string
}

export interface ApprovalAiPolicy {
  legacyOnlyMatches?: number
  teamId: number
  enabled: boolean
  evaluationMode: ApprovalAiEvaluationMode
  actionMode: ApprovalAiActionMode
  scheduleCron: string
  activeHours: string
  maxAutoRisk: ApprovalRisk
  policyPrompt: string
  allowPatterns: string
  blockPatterns: string
  allowedHostIds: number[]
  autoApproveVmQuota: boolean
  vmQuotaRules: string
  notifyOnAutoApprove: boolean
  notifyOnEscalate: boolean
  delegateAdminId?: number | null
  delegateAdminName?: string | null
  lastRunAt?: string | null
  lastRunSummary?: string | null
  nextRunAt?: string | null
  totalAutoApproved: number
  totalEscalated: number
  updatedAt?: string | null
}

export interface ApprovalAiBatchRunResult {
  scanned: number
  autoApproved: number
  escalated: number
  advisory: number
  skipped: number
  summary: string
  ranAt: string
  reviews: ApprovalAiReview[]
}

export interface TeamApproval {
  changeId?: number | null
  auditId?: number | null
  id: number
  teamId: number
  applicantId: number
  applicant: string
  applicantInitial: string
  hostId: number
  hostName: string
  command: string
  reason: string
  risk: ApprovalRisk
  /** 风险判定依据（引用了护栏的哪条规则），可能为空 */
  riskReason?: string | null
  status: ApprovalStatus
  reviewer?: string | null
  reviewedAt?: string | null
  reviewNote?: string | null
  executedAt?: string | null
  exitCode?: number | null
  /** 执行输出（后端已脱敏并截断） */
  execOutput?: string | null
  /** 执行失败原因；批准了但没跑成功时才有 */
  execError?: string | null
  expiresAt?: string | null
  /** ISO 时间，前端按本地时区显示 */
  createdAt: string
  /** 最近一次 AI 联动评估 / 自动审批 / 暂停反馈记录 */
  aiReview?: ApprovalAiReview | null
}

export const listApprovals = (teamId: EntityId) =>
  http.get<never, ApiResult<TeamApproval[]>>(`/teams/${teamId}/approvals`)

export const getPendingApprovalCount = (teamId: number) =>
  http.get<never, ApiResult<{ count: number }>>(`/teams/${teamId}/approvals/pending-count`)

export const submitApproval = (teamId: number, hostId: number, command: string, reason: string, changeId?: number) =>
  http.post<never, ApiResult<TeamApproval>>(`/teams/${teamId}/approvals`, { hostId, command, reason, changeId })

export const approveApproval = (teamId: number, id: number, note?: string) =>
  http.post<never, ApiResult<TeamApproval>>(`/teams/${teamId}/approvals/${id}/approve`, { note })

export const rejectApproval = (teamId: number, id: number, note?: string) =>
  http.post<never, ApiResult<TeamApproval>>(`/teams/${teamId}/approvals/${id}/reject`, { note })

export const cancelApproval = (teamId: number, id: number) =>
  http.post<never, ApiResult<TeamApproval>>(`/teams/${teamId}/approvals/${id}/cancel`)

export const getApprovalAiPolicy = (teamId: number) =>
  http.get<never, ApiResult<ApprovalAiPolicy>>(`/teams/${teamId}/approvals/ai-policy`)

export const saveApprovalAiPolicy = (
  teamId: number,
  body: Partial<Omit<ApprovalAiPolicy, 'teamId' | 'delegateAdminId' | 'delegateAdminName' | 'lastRunAt' | 'lastRunSummary' | 'nextRunAt' | 'totalAutoApproved' | 'totalEscalated' | 'updatedAt'>>,
) => http.post<never, ApiResult<ApprovalAiPolicy>>(`/teams/${teamId}/approvals/ai-policy`, body)

export const listApprovalAiReviews = (teamId: number, limit = 30) =>
  http.get<never, ApiResult<ApprovalAiReview[]>>(`/teams/${teamId}/approvals/ai-reviews`, { params: { limit } })

export const runApprovalAiBatch = (teamId: number) =>
  http.post<never, ApiResult<ApprovalAiBatchRunResult>>(`/teams/${teamId}/approvals/ai-run`)

export const aiReviewCommandApproval = (teamId: number, id: number, autoApprove: boolean) =>
  http.post<never, ApiResult<{ approval: TeamApproval; review: ApprovalAiReview }>>(
    `/teams/${teamId}/approvals/${id}/ai-review`,
    { autoApprove },
  )

export const aiReviewVmQuotaRequest = (teamId: number, requestId: number, autoApprove: boolean) =>
  http.post<never, ApiResult<{ requestId: number; status: string; review: ApprovalAiReview }>>(
    `/teams/${teamId}/approvals/vm-quota/${requestId}/ai-review`,
    { autoApprove },
  )

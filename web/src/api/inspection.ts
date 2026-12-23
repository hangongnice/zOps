import { http, type ApiResult } from './http'

export interface InspectionPolicy {
  id: number
  name: string
  hostIds: string
  focus: string
  cronExpr: string
  nextPlannedAt?: string | null
  enabled: number
  /** 异常时是否额外发送邮件；站内通知始终发送。 */
  mailNotify: number
  createdBy: string
  lastRunAt: string | null
}

export interface InspectionRun {
  id: number
  policyId: number
  hostId: number
  sessionId: number | null
  startedAt: string
  finishedAt: string | null
  status: 'RUNNING' | 'NORMAL' | 'ABNORMAL' | 'FAILED' | 'UNKNOWN'
  severity: string | null
  summary: string | null
  notifiedAt: string | null
}

export const listPolicies = () =>
  http.get<never, ApiResult<InspectionPolicy[]>>('/inspections/policies')

export { newRequestId as newInspectionCreationKey } from '@/utils/requestId'

export const createPolicy = (body: Partial<InspectionPolicy>, requestKey?: string) =>
  http.post<never, ApiResult<InspectionPolicy>>('/inspections/policies', body,
    requestKey ? { headers: { 'Idempotency-Key': requestKey } } : undefined)

export const updatePolicy = (id: number, body: Partial<InspectionPolicy>) =>
  http.put<never, ApiResult<InspectionPolicy>>(`/inspections/policies/${id}`, body)

export const deletePolicy = (id: number) =>
  http.delete<never, ApiResult<null>>(`/inspections/policies/${id}`)

export const runPolicyNow = (id: number) =>
  http.post<never, ApiResult<{ ok: boolean; acceptedAt?: number; afterRunId?: number; hostIds?: number[] }>>(`/inspections/policies/${id}/run`)

export const listRuns = (params: { hostId?: number; policyId?: number } = {}) =>
  http.get<never, ApiResult<InspectionRun[]>>('/inspections/runs', { params })

/** 每个主机、每条策略的最新完成结果，不受历史列表分页影响。 */
export const listLatestRuns = () =>
  http.get<never, ApiResult<InspectionRun[]>>('/inspections/latest')

import { http, type ApiResult } from './http'
import type { AlertPriority } from '@/utils/alertPriority'

export type AlertLevel = 'warning' | 'critical'
export type AlertStatus = 'open' | 'ack' | 'resolved'
export type AlertMetric = 'cpu' | 'mem' | 'disk' | 'load1'
export type AlertComparator = 'gt' | 'ge' | 'lt' | 'le'

export interface AlertDiagnosis {
  status: 'RUNNING' | 'COMPLETED' | 'INCONCLUSIVE' | 'FAILED'
  sessionId: number | null
  summary: string | null
}

export interface AlertItem {
  teamId?: number | null
  comparator?: AlertComparator | null
  id: number
  ruleId: number | null
  ruleName: string | null
  hostId: number
  hostName: string | null
  metric: AlertMetric
  value: number | null
  threshold: number | null
  priority?: AlertPriority
  level: AlertLevel
  status: AlertStatus
  fireCount: number
  firstAt: string
  lastAt: string
  resolvedAt: string | null
  ackBy: string | null
  ackAt: string | null
  note: string | null
  canOperate?: boolean
  diagnosis?: AlertDiagnosis | null
}

export interface AlertStats {
  open: number
  critical: number
  ack: number
  resolvedToday: number
  matched: number
}

export interface AlertRule {
  id: number
  name: string
  metric: AlertMetric
  comparator: AlertComparator
  threshold: number
  durationCount: number
  priority?: AlertPriority
  level: AlertLevel
  scope: 'all' | 'hosts'
  targetIds: string | null
  enabled: number
  createdBy: string | null
  editable?: boolean
  createdAt: string
  updatedAt: string
}

export interface AlertRuleForm {
  name: string
  metric: AlertMetric
  comparator: AlertComparator
  threshold: number | null
  durationCount: number | null
  priority?: AlertPriority
  level: AlertLevel
  scope: 'all' | 'hosts'
  targetIds?: string | null
  enabled?: number
}

export interface AlertRuleAiDraftRequest {
  prompt?: string
  metric?: AlertMetric
  hostIds?: number[]
}

export interface AlertRuleAiDraft {
  name: string
  metric: AlertMetric
  comparator: AlertComparator
  threshold: number
  durationCount: number
  priority: AlertPriority
  level: AlertLevel
  scope: 'all' | 'hosts'
  targetIds: string | null
  enabled: number
  reason: string
  analyzedHosts: number
}

export const overviewAlerts = () => http.get<never, ApiResult<AlertItem[]>>('/alerts/overview')

export const listAlerts = (params: { status?: string; level?: string; limit?: number; page?: number } = {}) =>
  http.get<never, ApiResult<AlertItem[]>>('/alerts', { params })

export const alertStats = (params: { status?: string; level?: string } = {}) =>
  http.get<never, ApiResult<AlertStats>>('/alerts/stats', { params })

export const hostAlerts = (hostId: number, limit = 20) =>
  http.get<never, ApiResult<AlertItem[]>>(`/alerts/host/${hostId}`, { params: { limit } })

export const ackAlert = (id: number) =>
  http.post<never, ApiResult<AlertItem>>(`/alerts/${id}/ack`, null)

export const resolveAlert = (id: number) =>
  http.post<never, ApiResult<AlertItem>>(`/alerts/${id}/resolve`, null)

export const diagnoseAlert = (id: number) =>
  http.post<never, ApiResult<AlertDiagnosis>>(`/alerts/${id}/diagnose`, null)

export const listAlertRules = () =>
  http.get<never, ApiResult<AlertRule[]>>('/alert-rules')

export const createAlertRule = (form: AlertRuleForm) =>
  http.post<never, ApiResult<AlertRule>>('/alert-rules', form)

export const updateAlertRule = (id: number, form: AlertRuleForm) =>
  http.put<never, ApiResult<AlertRule>>(`/alert-rules/${id}`, form)

export const deleteAlertRule = (id: number) =>
  http.delete<never, ApiResult<null>>(`/alert-rules/${id}`)

export const draftAlertRuleWithAi = (req: AlertRuleAiDraftRequest = {}, signal?: AbortSignal) =>
  http.post<never, ApiResult<AlertRuleAiDraft>>('/alert-rules/ai-draft', req, { timeout: 90000, signal })

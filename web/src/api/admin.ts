import { http, type ApiResult } from './http'
import { requestDownload } from '@/utils/apiDownload'

export interface AdminOverviewTotals {
  userCount: number
  enabledUserCount: number
  hostCount: number
  sessionCount: number
  roundCount: number
  commandCount: number
  deniedCommandCount: number
  activeToday: number
  operatorRejectedCommandCount: number
  pendingPasswordChangeCount: number
  disabledUserCount: number
}

export interface AdminOverviewUser {
  id: number
  username: string
  nickname: string
  role: string
  status: number
  lastLoginAt: string | null
  createdAt: string | null
  hostCount: number
  sessionCount: number
  roundCount: number
  commandCount: number
  deniedCount: number
  lastActivityAt: string | null
  operatorRejectedCount: number
}

export interface AdminOverviewDaily {
  date: string
  sessions: number
  commands: number
  activeUsers: number
  tokens: number
}

export interface AdminFreeUsage {
  todayRequests: number | null
  todayTokens: number | null
  todayUsers: number | null
  totalRequests: number | null
  totalTokens: number | null
  dailyRequestLimit: number
  dailyTokenLimit: number
  ratePerMinute: number
  /** 单人最高用量：限额按人发放，占比必须按它算，不能用平台合计除单人上限 */
  maxUserRequests: number | null
  maxUserTokens: number | null
  maxUserUsagePct: number | null
}

export interface AdminRiskAlert {
  level: 'ok' | 'warning' | 'danger'
  title: string
  detail: string
  route: string | null
}

export interface AdminCommandQuality {
  executed: number
  succeeded: number
  successRate: number
  avgDurationMs: number
}

export interface AdminCommandQualityBlock {
  today: AdminCommandQuality
  last7d: AdminCommandQuality
  failedTop: { command: string; count: number }[]
}

export interface AdminBlockedCommand {
  command: string
  count: number
  lastAt: string
}

export interface AdminRecentActivity {
  auditId: number
  operator: string
  hostName: string
  command: string
  result: 'SUCCESS' | 'FAILED' | 'BLOCKED' | 'OPERATOR_REJECTED' | 'RECORDED'
  createdAt: string
}

export interface AdminOverview {
  totals: AdminOverviewTotals
  users: AdminOverviewUser[]
  daily: AdminOverviewDaily[]
  freeUsage?: AdminFreeUsage
  riskAlerts?: AdminRiskAlert[]
  commandQuality?: AdminCommandQualityBlock
  blockedTop?: AdminBlockedCommand[]
  recentActivity?: AdminRecentActivity[]
}

export const getAdminOverview = () =>
  http.get<never, ApiResult<AdminOverview>>('/admin/overview')

export interface AdminSecurityIssue {
  level: 'warning' | 'danger'
  title: string
  detail: string
  route: string | null
}

export interface AdminSecurityAccount {
  username: string
  nickname: string
  role: string
  status: number
  lastLoginAt: string | null
  createdAt: string | null
}

export interface AdminSecurityAction {
  auditId: number
  operator: string
  action: string
  createdAt: string
}

export interface AdminSecurityQuota {
  /** 平台合计（所有用户相加），仅作总量展示 */
  todayRequests: number
  todayTokens: number
  requestLimit: number
  tokenLimit: number
  ratePerMinute: number
  maxUserRequests: number
  maxUserTokens: number
  /** 最高个人用量占个人限额的百分比 */
  maxUsagePct: number
}

export interface AdminSecurityOverview {
  score: number
  grade: string
  issues: AdminSecurityIssue[]
  blockedTop: { command: string; count: number }[]
  rejectReasons: { reason: string; count: number }[]
  accounts: {
    pendingPasswordChange: AdminSecurityAccount[]
    longInactive: AdminSecurityAccount[]
    disabled: AdminSecurityAccount[]
    adminCount: number
  }
  sensitiveActions: AdminSecurityAction[]
  quota: AdminSecurityQuota
}

export const getAdminSecurity = () =>
  http.get<never, ApiResult<AdminSecurityOverview>>('/admin/security')

export interface GuardCorpusRow {
  id: string
  category: string
  expected: string
  command: string
  actual: string
  reason: string
  pass: boolean
}

export interface GuardCorpusReport {
  total: number
  readTotal: number
  writeTotal: number
  dangerTotal: number
  hardTotal: number
  bypassTotal: number
  hardBlocked: number
  dangerous: number
  misblocked: number
  missed: number
  rows: GuardCorpusRow[]
}

export const getGuardCorpus = () =>
  http.get<never, ApiResult<GuardCorpusReport>>('/admin/guard-corpus')

export interface SecurityAlertItem {
  id: number
  operator: string
  kind: string
  detail: string | null
  hitCount: number
  createdAt: string
}

export const getSecurityAlerts = () =>
  http.get<never, ApiResult<SecurityAlertItem[]>>('/admin/security/alerts')

export interface AdminAnalyticsTrendPoint {
  date: string
  requests: number
  tokens: number
}

export interface AdminAnalyticsUser {
  username: string
  nickname: string
  requests: number
  tokens: number
  avgDailyTokens: number
}

export interface AdminAnalyticsQuota {
  maxUserRequests?: number | null
  maxUserTokens?: number | null
  dailyRequests: number
  dailyTokens: number
  ratePerMinute: number
  todayRequests: number
  todayTokens: number
}

export interface AdminAnalyticsFunnel {
  registered: number
  withHost: number
  withSession: number
  active7d: number
}

export interface AdminAnalyticsModel {
  model: string
  sessions: number
}

export interface AdminAnalyticsSessionDepth {
  sessionCount: number
  roundCount: number
  avgRounds: number
}

export interface AdminAnalytics {
  days: number
  usageTrend: AdminAnalyticsTrendPoint[]
  userUsageTop: AdminAnalyticsUser[]
  quota: AdminAnalyticsQuota
  funnel: AdminAnalyticsFunnel
  modelDistribution: AdminAnalyticsModel[]
  sessionDepth: AdminAnalyticsSessionDepth
}

export const getAdminAnalytics = (days: 7 | 30) =>
  http.get<never, ApiResult<AdminAnalytics>>(`/admin/analytics?days=${days}`)

export interface AdminModelsFree {
  enabled: boolean
  configured: boolean
  provider: string
  model: string
  customBaseUrl: string
  maskedKey: string
  dailyRequests: number
  dailyTokens: number
  ratePerMinute: number
  contextWindow: number
  effort: string
}

export interface AdminModelsUser {
  username: string
  nickname: string
  hasOwnKey: boolean
  provider: string
  model: string
  webSearch: boolean
  complete: boolean
}

export interface AdminModelsOverview {
  free: AdminModelsFree
  today: {
    /** 平台合计；限额是按人发放的，额度进度要看 maxUser* */
    requests: number
    tokens: number
    maxUserRequests: number
    maxUserTokens: number
    maxUserUsagePct: number
  }
  users: AdminModelsUser[]
}

export const getAdminModels = () =>
  http.get<never, ApiResult<AdminModelsOverview>>('/admin/models')

// ==================== 终端会话（传统堡垒机能力） ====================

export interface AdminTerminalSession {
  id: string
  username: string
  hostId: number
  hostName: string | null
  clientIp: string | null
  /** 毫秒时间戳（后端存的是 epoch millis）。 */
  openedAt: number
  lastActive: number
  cols: number
  rows: number
}

export interface AdminTerminalRecording {
  id: number
  sessionId: string
  username: string
  hostId: number
  hostName: string | null
  clientIp: string | null
  startedAt: string
  endedAt: string | null
  durationMs: number
  sizeBytes: number
  eventCount: number
  cols: number
  rows: number
  status: 'RUNNING' | 'COMPLETED' | 'FORCE_CLOSED' | 'TRUNCATED' | string
  closedBy: string | null
}

export interface AdminTerminalRecordingPage {
  total: number
  page: number
  size: number
  items: AdminTerminalRecording[]
}

export interface AdminTerminalReplay {
  recording: AdminTerminalRecording
  /** 原样的 JSONL 行：header、输出事件 {t,o}、尺寸事件 {t,r}、截断标记 {t,x}。 */
  events: string[]
  eventsTruncated: boolean
}

export const getTerminalSessions = () =>
  http.get<never, ApiResult<AdminTerminalSession[]>>('/admin/terminal/sessions')

export const closeTerminalSession = (sessionId: string) =>
  http.post<never, ApiResult<{ closed: boolean }>>(
    `/admin/terminal/sessions/${encodeURIComponent(sessionId)}/close`,
  )

export const getTerminalRecordings = (
  params: {
    username?: string
    hostId?: number
    from?: string
    to?: string
    page?: number
    size?: number
  } = {},
) =>
  http.get<never, ApiResult<AdminTerminalRecordingPage>>('/admin/terminal/recordings', {
    params: {
      username: params.username || undefined,
      hostId: params.hostId || undefined,
      from: params.from || undefined,
      to: params.to || undefined,
      page: params.page ?? 0,
      size: params.size ?? 20,
    },
  })

export const getTerminalRecording = (id: number, limit = 50000) =>
  http.get<never, ApiResult<AdminTerminalReplay>>(`/admin/terminal/recordings/${id}`, {
    params: { limit },
  })

export const downloadTerminalRecording = (id: number, signal?: AbortSignal) =>
  requestDownload(`/admin/terminal/recordings/${id}/download`, {}, signal)

export interface AdminHostOption {
  id: number
  name: string
  host: string
  port: number
}

/** 管理台的主机下拉（管理员不能访问 /api/hosts，这里走 /api/admin/audit/hosts）。 */
export const getAdminHosts = () =>
  http.get<never, ApiResult<AdminHostOption[]>>('/admin/audit/hosts')

export interface AdminTerminalFeatures {
  platformAdmin?: boolean
  liveSessions: boolean
  recording: boolean
  sessionLimits: boolean
  sessionMaxMinutes: number
  allowedHours: string
  assetScope: boolean
  auditChain: boolean
  sftp: boolean
}

export const getTerminalFeatures = () =>
  http.get<never, ApiResult<AdminTerminalFeatures>>('/admin/terminal/features')

export interface AuditChainStatus {
  enabled: boolean
  checked: number
  totalChained: number
  valid: boolean
  brokenAt: number | null
  message: string | null
  note: string
}

/** 校验审计哈希链是否连续（管理员，校验最新的一段窗口）。 */
export const getAuditChainStatus = (limit = 5000) =>
  http.get<never, ApiResult<AuditChainStatus>>('/admin/audit/chain', { params: { limit } })

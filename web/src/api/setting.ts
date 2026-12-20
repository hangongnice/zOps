import { http, type ApiResult } from './http'
import { workspaceResource } from '@/utils/workspace'

interface BrandSetting {
  systemName: string
  shortName: string
  logoEmoji: string

  logoType?: string

  logoUrl?: string
}

export interface DesktopTeam {
  phase: 'offline' | 'setup' | 'ready'
  url: string
  registrationEnabled: boolean
}

export interface PublicSetting extends BrandSetting {
  desktopTeam?: DesktopTeam
  initialSetupRequired?: boolean
  deploymentMode?: '' | 'personal' | 'enterprise'
  setupMode?: '' | 'personal' | 'enterprise'
  teamLoginUrl?: string
  localTeamAvailable?: boolean
  registrationEnabled?: boolean
  registrationInvitationRequired?: boolean
  /** 注册时是否强制邮箱验证码 */
  registrationEmailVerify?: boolean
  /** 轻堡垒机：文件传输是否开启 */
  fortressSftp?: boolean
  /** 轻堡垒机：部署授权是否按资产限定 */
  fortressAssetScope?: boolean
}

export interface TeamPortalSetting {
  desktopTeam?: DesktopTeam | null
  enabled: boolean
  url: string
  fallbackConfigured: boolean
}

export const getTeamPortal = () =>
  http.get<never, ApiResult<TeamPortalSetting>>('/settings/team-portal')

export const saveTeamPortal = (setting: Pick<TeamPortalSetting, 'enabled' | 'url'>) =>
  http.post<never, ApiResult<TeamPortalSetting>>('/settings/team-portal', setting)

export interface FullSetting extends BrandSetting {
  'system.name': string
  'system.short_name': string
  'system.logo_emoji': string

  'system.logo_type': string

  'system.logo_file': string

  'agent.approval_mode': string
  'agent.team_full_auto_enabled'?: string
  teamFullAutoEnabled?: boolean
  'agent.auto_choose_enabled': string
  'agent.auto_choose_seconds': string

  'system.registration_enabled': string
  'system.personal_registration_enabled'?: string
  'system.registration_email_verify': string
  approvalModes: ApprovalModeOption[]

  guardDeny: string

  guardAsk: string

  guardAllow: string

  // 轻堡垒机开关
  'fortress.recording_enabled': string
  'fortress.live_sessions_enabled': string
  'fortress.session_limits_enabled': string
  'fortress.session_max_minutes': string
  'fortress.allowed_hours': string
  'fortress.asset_scope_enabled': string
  'fortress.sftp_enabled': string
}

export interface ApprovalModeOption {
  value: string
  label: string
  desc: string

  risk: string

  recommended?: string
}

export interface SubagentConfig {
  enabled: boolean
  /** 最多并行几个诊断专家（1-8） */
  max: number
  /** 递归层级：0 = 不再向下派出诊断专家（0-2） */
  depth: number
  /** 每个诊断专家最多几轮（2-12） */
  rounds: number
  /** 诊断专家使用的模型；空 = 跟随主模型 */
  model: string
  /** 允许 Agent 在下方授权模型里自己给子专家挑模型 */
  autoModel?: boolean
  /** 授权给 Agent 挑选的模型 */
  models?: string[]
}

export interface FullAutoAccessRequestView {
  id: number
  userId: number
  username: string
  reason: string
  requestedHours: number | null
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'REVOKED' | 'CANCELED'
  active: boolean
  expired: boolean
  reviewerId?: number | null
  reviewerName?: string | null
  reviewNote?: string | null
  reviewedAt?: string | null
  expiresAt?: string | null
  createdAt: string
}

export interface FullAutoAccessSummary {
  personalMode: boolean
  teamEnabled: boolean
  allowed: boolean
  requiresApproval: boolean
  activeGrant: FullAutoAccessRequestView | null
  pendingRequest: FullAutoAccessRequestView | null
}

export interface PlatformCapabilities {
  managedEnabled: boolean
  releaseEnabled: boolean
  mailEnabled: boolean
  mailConfigured: boolean
}

export interface MySetting {
  platformCapabilities?: PlatformCapabilities
  approvalMode: string
  approvalModes: ApprovalModeOption[]
  teamFullAutoEnabled?: boolean
  fullAutoAccess?: FullAutoAccessSummary
  autoChooseEnabled: boolean
  autoChooseSeconds: number
  isAdmin: boolean
  canWriteSharedSettings?: boolean
  /** 是否启用专家团；未配置时为 true */
  subagentsEnabled?: boolean
  /** 诊断专家的完整配置 */
  subagents?: SubagentConfig
}

export const getMySetting = () => http.get<never, ApiResult<MySetting>>('/settings/my')

export interface FileProtectionCheck { ready: boolean; hostId: number | null; message: string }
export const checkFileProtection = () =>
  http.get<never, ApiResult<FileProtectionCheck>>('/settings/my/file-protection')

export const updateMyApprovalMode = (approvalMode: string) =>
  http.post<never, ApiResult<MySetting>>('/settings/my/approval-mode', { approvalMode })

export const getMyFullAutoAccess = () =>
  http.get<never, ApiResult<FullAutoAccessSummary & { history: FullAutoAccessRequestView[] }>>('/full-auto-access/my')

export const submitFullAutoAccessRequest = (reason: string, requestedHours?: number | null) =>
  http.post<never, ApiResult<FullAutoAccessRequestView>>('/full-auto-access/requests', {
    reason,
    requestedHours: requestedHours ?? null,
  })

export const cancelFullAutoAccessRequest = (id: number) =>
  http.post<never, ApiResult<FullAutoAccessRequestView>>(`/full-auto-access/requests/${id}/cancel`)

export const listFullAutoAccessRequests = (status = 'ALL') =>
  http.get<never, ApiResult<{ pendingCount: number; items: FullAutoAccessRequestView[] }>>(
    '/full-auto-access/admin/requests',
    { params: { status } },
  )

export const approveFullAutoAccessRequest = (
  id: number,
  body?: { hours?: number | null; note?: string },
) => http.post<never, ApiResult<FullAutoAccessRequestView>>(`/full-auto-access/admin/requests/${id}/approve`, body ?? {})

export const rejectFullAutoAccessRequest = (id: number, note?: string) =>
  http.post<never, ApiResult<FullAutoAccessRequestView>>(`/full-auto-access/admin/requests/${id}/reject`, { note: note ?? '' })

export const revokeFullAutoAccessRequest = (id: number, note?: string) =>
  http.post<never, ApiResult<FullAutoAccessRequestView>>(`/full-auto-access/admin/requests/${id}/revoke`, { note: note ?? '' })

/** 用户自己的专家团开关与参数（只传要改的字段）。 */
export const updateMySubagents = (cfg: Partial<SubagentConfig>) =>
  http.post<never, ApiResult<MySetting>>('/settings/my/subagents', cfg)

export interface GuardRuleSuggestion {
  explain: string
  deny: string[]
  ask: string[]
  allow: string[]
}

/**
 * 让 AI 把口语需求翻译成护栏规则候选。
 *
 * 只返回建议，不会写入配置 —— 规则过宽会拦掉正常运维，必须由管理员确认。
 */
export const adviseGuardRules = (requirement: string) =>
  http.post<never, ApiResult<GuardRuleSuggestion>>('/settings/guard-rules/advise', {
    requirement,
  })

export async function getSetting(base?: string) {
  const response = await http.get<never, ApiResult<PublicSetting>>('/settings/public', base ? { baseURL: `${base}/api` } : undefined)
  if (response.data) response.data.logoUrl = workspaceResource(response.data.logoUrl, base)
  return response
}

export const getFullSetting = () =>
  http.get<never, ApiResult<FullSetting>>('/settings')

export const updateSetting = (body: {
  systemName?: string
  shortName?: string
  logoEmoji?: string
  logoType?: string
  approvalMode?: string
  teamFullAutoEnabled?: boolean
  guardDeny?: string
  guardAsk?: string
  guardAllow?: string
  autoChooseEnabled?: boolean
  autoChooseSeconds?: number
  registrationEnabled?: boolean
  registrationEmailVerify?: boolean
  fortressRecording?: boolean
  fortressLiveSessions?: boolean
  fortressSessionLimits?: boolean
  fortressSessionMaxMinutes?: number
  fortressAllowedHours?: string
  fortressAssetScope?: boolean
  fortressSftp?: boolean
}) => http.post<never, ApiResult<FullSetting>>('/settings', body)

export const uploadLogo = (file: File, signal?: AbortSignal) => {
  const fd = new FormData()
  fd.append('file', file)
  return http.post<never, ApiResult<{ fileName: string; url: string; logoType: string }>>(
    '/files/logo',
    fd,
    { signal, headers: { 'Content-Type': 'multipart/form-data' }, timeout: 600_000 }
  )
}

export const useEmojiLogo = () =>
  http.post<never, ApiResult<{ logoType: string }>>('/files/logo/use-emoji')

export const clearLogo = () => http.post<never, ApiResult<null>>('/files/logo/clear')

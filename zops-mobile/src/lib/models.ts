// zOps Web API 字段快照。以十进制字符串兼容超长标识。

import type { EntityId } from './entityId'

export interface MeInfo {
  id: EntityId
  username: string
  nickname: string
  role: string
  admin: boolean
  mustChangePassword: boolean
  email?: string | null
  teamSelectionRequired?: boolean
}

export interface Team {
  id: EntityId
  name: string
  description: string
  ownerId: EntityId
  createdAt: string
  updatedAt: string
  myRole?: 'ADMIN' | 'OPERATOR' | 'READONLY' | null
}

export interface Host {
  id: EntityId
  name: string
  host: string
  port: number
  username: string
  osDesc: string | null
  hostKeyType: string | null
  hostKeyFp: string | null
  authType?: 'PASSWORD' | 'PRIVATE_KEY'
  hasPrivateKey?: boolean
  hasPassphrase?: boolean
  sshVerifiedAt?: string | null
  note: string | null
  createdBy: string | null
  createdAt: string
  updatedAt: string
  env: string | null
  room: string | null
  tags: string | null
  owner: string | null
  specCpu: number | null
  specMemMb: number | null
  specDiskGb: number | null
  expireAt: string | null
  status: string | null
  lastCheckAt: string | null
  lastCheckError: string | null
  teamId: EntityId | null
  canManage?: boolean | null
  canWriteManaged?: boolean | null
}

export interface HostSummary {
  hostId: EntityId
  name: string
  address: string
  status: string
  osDesc: string | null
  lastCheckAt: string | null
  cpu: number | null
  mem: number | null
  disk: number | null
  load1: number | null
  collectedAt: string | null
  openAlerts: number
  stale: boolean
  load5: number | null
  load15: number | null
  memTotalBytes: number | null
  memUsedBytes: number | null
  memAvailableBytes: number | null
  swapTotalBytes: number | null
  swapUsedBytes: number | null
  diskTotalBytes: number | null
  diskUsedBytes: number | null
  cpuModel: string | null
  cpuCores: number | null
}

export interface MonitorSummary {
  total: number
  online: number
  offline: number
  unknown: number
  openAlerts: number
  hosts: HostSummary[]
}

export interface MetricPoint {
  t: string
  cpu: number | null
  mem: number | null
  disk: number | null
  load1: number | null
  rxRate: number | null
  txRate: number | null
  load5?: number | null
  load15?: number | null
  diskReadRate?: number | null
  diskWriteRate?: number | null
}

export interface MetricWindow {
  hours: number
  points: number
}

export interface MetricSeries {
  hostId: EntityId
  hostName: string
  window: MetricWindow
  points: MetricPoint[]
}

export type AlertLevel = 'warning' | 'critical'

export type AlertStatus = 'open' | 'ack' | 'resolved'

export type AlertMetric = 'cpu' | 'mem' | 'disk' | 'load1'

export type AlertComparator = 'gt' | 'ge' | 'lt' | 'le'

export interface AlertDiagnosis {
  status: 'RUNNING' | 'COMPLETED' | 'INCONCLUSIVE' | 'FAILED'
  sessionId: EntityId | null
  summary: string | null
}

export interface AlertItem {
  teamId?: EntityId | null
  comparator?: AlertComparator | null
  id: EntityId
  ruleId: EntityId | null
  ruleName: string | null
  hostId: EntityId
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

export interface HandoffEvidence {
  callId: string
  command: string
  stdout: string
  stderr: string
}

export interface HandoffOptions {
  teamId: EntityId
  hostId: EntityId
  hostName: string
  rootCause: string
  evidence: HandoffEvidence[]
  recipients: Array<{ id: number; username: string; nickname: string | null }>
}

export interface HandoffItem {
  id: EntityId
  teamId: EntityId
  hostId: EntityId
  hostName: string
  senderId: EntityId
  senderName: string
  recipientId: EntityId
  recipientName: string
  status: 'PENDING' | 'ACCEPTED' | 'REVIEWED' | 'CLOSED'
  responsibilityChanges?: {
    id: number
    oldRecipientName: string
    oldStatus: string
    oldAcceptedAt: string | null
    newRecipientName: string | null
    operatorId: number | null
    changedAt: string
  }[]
  createdAt: string
  acceptedAt?: string | null
  reviewedAt?: string | null
  rootCause?: string
  evidence?: HandoffEvidence[]
  nextStep?: string
}

export type ApprovalRisk = 'LOW' | 'MEDIUM' | 'HIGH'

export type ApprovalStatus =
  | 'PENDING'
  | 'APPROVED'
  | 'EXECUTING'
  | 'UNKNOWN'
  | 'REJECTED'
  | 'EXPIRED'
  | 'CANCELED'

export type ApprovalAiEvaluationMode = 'AI_WITH_POLICY' | 'RULE_ONLY'

export type ApprovalAiActionMode = 'AUTO_APPROVE_AND_ESCALATE' | 'ADVISORY_ONLY'

export type ApprovalAiDecision = 'APPROVE' | 'ESCALATE' | 'REJECT'

export type ApprovalAiActionTaken = 'AUTO_APPROVED' | 'ESCALATED_TO_LEADER' | 'ADVISORY_ONLY' | 'FAILED'

export interface ApprovalAiReview {
  id: EntityId
  teamId: EntityId
  targetType: 'COMMAND' | 'VM_QUOTA'
  targetId: EntityId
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

export interface TeamApproval {
  changeId?: EntityId | null
  auditId?: EntityId | null
  id: EntityId
  teamId: EntityId
  applicantId: EntityId
  applicant: string
  applicantInitial: string
  hostId: EntityId
  hostName: string
  command: string
  reason: string
  risk: ApprovalRisk
  riskReason?: string | null
  status: ApprovalStatus
  reviewer?: string | null
  reviewedAt?: string | null
  reviewNote?: string | null
  executedAt?: string | null
  exitCode?: number | null
  execOutput?: string | null
  execError?: string | null
  expiresAt?: string | null
  createdAt: string
  aiReview?: ApprovalAiReview | null
}

export interface AgentSession {
  taskMode?: 'DIAGNOSE' | 'DEPLOY' | 'MATERIAL'
  collabMode?: 'SOLO' | 'PANEL'
  activeExpertKey?: string
  id: EntityId
  title: string
  hostId: EntityId | null
  groupId?: EntityId | null
  status: string
  roundCount: number
  modelUsed: string
  createdAt: string
  updatedAt: string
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

export interface RemediationResult {
  reportId: EntityId
  stage: string
  message: string
  fix?: { exitCode?: number; stdout?: string; stderr?: string; errorMessage?: string }
  verify?: { exitCode?: number; stdout?: string; stderr?: string; errorMessage?: string }
}

export interface PendingCommandApproval {
  callId: string
  toolName: string
  hostId: number | null
  hostName: string
  command: string
  reason: string
  purpose: string
}

export interface AuditItem {
  id: EntityId
  hostId: EntityId | null
  teamId?: EntityId | null
  operator: string
  command: string
  source: string
  sourceLabel?: string
  allowed: boolean
  rejectReason: string
  exitCode: number
  durationMs: number
  createdAt: string
}

export interface AuditDetail extends AuditItem {
  stdout: string
  stderr: string
}

export interface AuditPageData {
  total: number
  page: number
  size: number
  items: AuditItem[]
}

export interface InspectionRun {
  id: EntityId
  policyId: EntityId
  hostId: EntityId
  sessionId: EntityId | null
  startedAt: string
  finishedAt: string | null
  status: 'RUNNING' | 'NORMAL' | 'ABNORMAL' | 'FAILED' | 'UNKNOWN'
  severity: string | null
  summary: string | null
  notifiedAt: string | null
}

export interface NotificationItem {
  id: EntityId
  sourceType?: string
  eventCode?: string
  refType?: string
  refId?: EntityId
  actorName?: string
  canRevoke?: boolean
  taskLabel?: string
  type: 'SYSTEM' | 'TEAM' | 'ALERT' | 'INVITE' | 'HANDOFF'
  title: string
  content: string
  contentIsHtml?: boolean
  teamId: EntityId | null
  teamName: string | null
  scope: 'PERSONAL' | 'TEAM' | 'ALL'
  read: boolean
  createdAt: string
  handoffId?: EntityId | null
  metadata?: Record<string, any>
}

export interface ContainerItem {
  id: string
  name: string
  image: string
  state: string
  status: string
  ports: string
}

export interface ContainerLogs {
  containerId: string
  text: string
}

export interface RemoteEntry {
  name: string
  backupIssue?: string
  dir: boolean
  size: number
  perms: string
  mtime: number
  mode?: string
  uid?: number
  gid?: number
  user?: string
  group?: string
  restricted?: boolean
  dirSize?: number
  sizeLoading?: boolean
}

import type { AlertPriority } from './alertPriority'

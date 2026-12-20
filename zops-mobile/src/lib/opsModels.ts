// 依据 zOps 网页端 API 字段定义，标识符兼容长整数。
import type { EntityId } from './entityId'

export interface ProcessItem {
  pid: number
  ppid: number
  user: string
  cpuPct: number
  memPct: number
  rssKb: number
  state: string
  elapsedSeconds: number
  command: string
  bootId: string | null
  startTicks: string | null
}

export interface ProcessList {
  hostId: EntityId
  hostName: string
  loadAverage: string
  uptimeSeconds: number
  total: number
  items: ProcessItem[]
}

export interface DiskItem {
  filesystem: string
  /** 文件系统类型（ext4 / xfs / btrfs…）；老系统 df 不支持 -T 时为空串 */
  fsType: string
  size: string
  used: string
  avail: string
  usePercent: number | null
  mountedOn: string
}

export interface DeviceItem {
  name: string
  size: string
  type: string
  model: string
  fsType?: string
  mountPoints?: string[] | null
  children?: DeviceItem[] | null
}

export interface DiskList {
  hostId: EntityId
  hostName: string
  partitions: DiskItem[]
  devices: DeviceItem[]
  warnings?: string[]
}

export interface SshInfo {
  hostId: EntityId
  hostName: string
  active: string
  enabled: string
  config: KeyValue[]
  loginUsers: string[]
}

export interface KeyValue {
  key: string
  value: string
}

export function humanDuration(seconds: number): string {
  if (!seconds || seconds < 0) return '—'
  const d = Math.floor(seconds / 86400)
  const h = Math.floor((seconds % 86400) / 3600)
  const m = Math.floor((seconds % 3600) / 60)
  const s = Math.floor(seconds % 60)
  if (d > 0) return `${d} 天 ${h} 小时`
  if (h > 0) return `${h} 小时 ${m} 分`
  if (m > 0) return `${m} 分 ${s} 秒`
  return `${s} 秒`
}

export function humanMemory(kb: number): string {
  if (!kb) return '0'
  if (kb >= 1024 * 1024) return `${(kb / 1024 / 1024).toFixed(1)} GB`
  if (kb >= 1024) return `${(kb / 1024).toFixed(1)} MB`
  return `${kb} KB`
}

export interface FirewallRule {
  num: number
  protocol: string
  source: string
  port: string
  action: string
  comment: string
  managed: boolean
  spec: string
}

export interface FirewallState {
  revision: string
  hostId: EntityId
  hostName: string
  engine: string
  available: boolean
  policy: string
  rules: FirewallRule[]
  forwards: PortForward[]
  ipForward: boolean
  icmpDisabled: boolean
  dockerPresent: boolean
  ufwActive: boolean
  note: string
  dockerUserRules: string[]
  publishedPorts: string[]
}

export interface PortForward {
  srcPort: number
  protocol: string
  destIp: string
  destPort: number
  preSpec: string
  postSpec: string
}

export interface HostLogLine {
  time: string
  priority: string
  priorityLabel: string
  priorityTone: 'danger' | 'warning' | 'info' | string
  service: string
  message: string
  raw: string
}

export interface HostLogParsed {
  type: string
  count: number
  items: HostLogLine[]
  services: string[]
}

export type HostGroupType = 'GROUP' | 'CLUSTER'

export interface HostGroupHost {
  id: EntityId
  name: string
  host: string
  port: number
}

export interface HostGroup {
  id: EntityId
  name: string
  description: string
  type: HostGroupType
  hosts: HostGroupHost[]
  hostIds: EntityId[]
  createdAt: string
  updatedAt: string
}

export interface HostGroupForm {
  name: string
  description: string
  type: HostGroupType
  hostIds: EntityId[]
}

export interface ScriptItem {
  teamId?: EntityId | null
  canEdit?: boolean
  canShare?: boolean
  id: EntityId
  name: string
  description: string | null
  groupName: string | null
  /** 全平台共享的系统内置脚本 */
  isSystem: boolean
  script: string
  createdBy: string | null
  createdAt: string | null
  updatedAt: string | null
}

export interface ScriptForm {
  teamId?: EntityId | null
  visibility?: 'PRIVATE' | 'TEAM'
  name: string
  description: string
  groupName: string
  script: string
}

export interface ScriptRunResult {
  success: boolean
  exitCode: number | null
  stdout: string
  stderr: string
  durationMs: number
  runAt: string
  error?: string
}

export interface ScheduledTask {
  id: EntityId
  name: string
  groupName: string | null
  cronExpr: string
  nextPlannedAt?: string | null
  hostId: EntityId
  command: string
  enabled: number
  createdBy: string
  lastRunAt: string | null
  lastSuccess: number | null
  lastResult: string | null
}

export interface ScheduleRun {
  id: string
  trigger: 'MANUAL' | 'SCHEDULED'
  state: 'RUNNING' | 'NOT_RUN' | 'SUCCESS' | 'FAILED' | 'UNKNOWN'
  startedAt: string
  result: string | null
}

export interface TaskRunView {
  taskId: EntityId
  taskName: string
  currentHostId: EntityId
  run: ScheduleRun
}

export interface Cluster {
  id: EntityId
  name: string
  endpoint: string
  teamId: EntityId | null
  namespaces: string[]
  canManage: boolean
  canViewNodes: boolean
  canWrite: boolean
  managedEnabled: boolean
  canCreateWorkloads?: boolean
  logsEnabled: boolean
}

export interface Metadata {
  uid: string
  name: string
  namespace?: string
  resourceVersion: string
  creationTimestamp?: string
  labels?: Record<string, string>
  ownerReferences?: { uid: string; name: string; kind: string; controller?: boolean }[]
}

export interface KubeObject {
  kind?: string
  metadata: Metadata
  spec?: {
    replicas?: number
    nodeName?: string
    unschedulable?: boolean
    type?: string
    clusterIP?: string
    selector?: Record<string, string | Record<string, string>>
    ports?: { port: number; targetPort?: string | number; protocol?: string }[]
    containers?: { name: string; image?: string }[]
    template?: { spec?: { containers?: { name: string; image?: string }[] } }
  }
  status?: {
    readyReplicas?: number
    replicas?: number
    availableReplicas?: number
    desiredNumberScheduled?: number
    numberReady?: number
    phase?: string
    conditions?: { type: string; status: string; reason?: string; message?: string }[]
    addresses?: { type: string; address: string }[]
    containerStatuses?: {
      name: string
      ready: boolean
      restartCount: number
      state?: ContainerState
      lastState?: ContainerState
    }[]
  }
  endpoints?: {
    addresses: string[]
    conditions?: { ready?: boolean }
    targetRef?: { uid?: string; name?: string }
    nodeName?: string
  }[]
  ports?: { port?: number; protocol?: string }[]
  type?: string
  reason?: string
  message?: string
  lastTimestamp?: string
  eventTime?: string
  firstTimestamp?: string
  series?: { lastObservedTime?: string }
  involvedObject?: { uid?: string; name?: string; kind?: string }
}

interface ContainerState {
  waiting?: { reason?: string }
  running?: { startedAt?: string }
  terminated?: { reason?: string; exitCode?: number }
}

export type SiteType = 'static' | 'proxy'

export interface WebsiteSite {
  name: string
  domains: string[]
  type: SiteType
  rootPath: string
  upstream: string
  port: number
  ssl: boolean
  enabled: boolean
  managed: boolean
}

export interface WebsiteState {
  hostId: EntityId
  hostName: string
  nginxInstalled: boolean
  nginxRunning: boolean
  nginxVersion: string
  /** 非空表示 nginx 由应用商店的容器提供，值是容器名 */
  nginxContainer?: string
  configDirPresent: boolean
  sites: WebsiteSite[]
  note: string
}

export interface WebsiteLogs {
  access: string[]
  error: string[]
}

export type DbEngine = 'mysql' | 'postgres' | 'redis' | 'mongodb'

export interface DetectedDatabase {
  engine: DbEngine
  vendor?: string
  name: string
  source: 'docker' | 'process' | 'systemd'
  port: number | null
  internalPort?: number | null
  local: boolean
  bindIp?: string
  status?: 'running' | 'stopped' | string
  statusDetail?: string
  version?: string
  containerId?: string
  containerName?: string
  image?: string
  unit?: string
  configPath?: string
  dataDir?: string
  pid?: number | null
}

export interface HostDbOverviewRow {
  name: string
  tables: number
  users: string[]
  owner?: string
  size?: string
  description: string | null
  createdAt: string | null
}

export interface HostDbOverview {
  connected: boolean
  authRequired: boolean
  authHint: string
  version: string
  remoteAccess: boolean
  hostAddress: string
  databases: HostDbOverviewRow[]
  redisSummary?: {
    uptime?: string
    connectedClients?: string
    usedMemoryHuman?: string
    role?: string
  } | null
}

export interface VmEnvironment {
  available: boolean
  message: string | null
  version: string
  service: string
}

export interface VmItem {
  name: string
  state: string
  vcpus: number
  memoryKb: number
  autostart: boolean
  uuid: string
  osType: string
}

export interface VmOverview {
  hostId: EntityId
  hostName: string
  env: VmEnvironment
  items: VmItem[]
  hostCpuCount?: number | null
  hostAvailableMemoryKb?: number | null
}

export interface VmDisk {
  target: string
  device: string
  type: string
  source: string
}

export interface VmNic {
  iface: string
  type: string
  source: string
  model: string
  mac: string
}

export interface VmDetail {
  item: VmItem
  disks: VmDisk[]
  nics: VmNic[]
  arch: string
  machine: string
  memoryUsedKb: number
}

export interface ReleaseProject {
  id: string
  name: string
  kind: ReleaseKind
  scopeKey: string
}

export type ReleaseKind = 'ZIP' | 'JAR' | 'DOCKER'

export interface ReleaseTarget {
  id: string
  projectId: string
  name: string
  hostId: EntityId
  port: number
  innerPort: number
  healthPath: string
  lastGood: string | null
}

export interface ReleasePackage {
  id: string
  projectId: string
  version: string
  filename: string
  digest: string
  sizeBytes: number
  uploader: string
  createdMs: number
  available: boolean
}

export interface ReleaseRun {
  id: string
  targetId: string
  packageId: string
  actor: string
  scheduledMs: number
  startedMs: number | null
  endedMs: number | null
  status: string
  stage: string
  detail: string
  recovery: boolean
}

export interface Releases {
  projects: ReleaseProject[]
  targets: ReleaseTarget[]
  packages: ReleasePackage[]
  runs: ReleaseRun[]
  writable: boolean
  releaseEnabled?: boolean
  reviews: {
    runId: string
    reviewer: string | null
    note: string | null
    reviewedMs: number | null
    immediateRequest: boolean
  }[]
}

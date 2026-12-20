import { http, type ApiResult } from './http'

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
  hostId: number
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
  hostId: number
  hostName: string
  partitions: DiskItem[]
  devices: DeviceItem[]
  warnings?: string[]
}

export const getProcesses = (hostId: number, sort: 'cpu' | 'mem' = 'cpu') =>
  http.get<never, ApiResult<ProcessList>>(`/hosts/${hostId}/processes`, { params: { sort }, timeout: 60000 })

export interface HostStatusDetails {
  cpu: { model: string; physicalCores: number | null; logicalCores: number; frequencyMHz: number | null;
    usage: Array<number | null>; load1: number; load5: number; load15: number }
  memory: { total: number; used: number; free: number; available: number; shared: number; cached: number;
    swapTotal: number; swapUsed: number }
  disk: { device: string; mount: string; type: string; total: number; used: number; free: number;
    available: number; inodesTotal: number; inodesUsed: number; inodesFree: number }
}
export const getHostStatusDetails = (hostId: number) =>
  http.get<never, ApiResult<HostStatusDetails>>(`/hosts/${hostId}/status-details`, { timeout: 30000 })

export const getDisks = (hostId: number) =>
  http.get<never, ApiResult<DiskList>>(`/hosts/${hostId}/disks`, { timeout: 60000 })

export interface KeyValue {
  key: string
  value: string
}

export interface FirewallInfo {
  hostId: number
  hostName: string
  /** ufw / nft / iptables / none */
  engine: string
  available: boolean
  text: string
}

export interface SshInfo {
  hostId: number
  hostName: string
  active: string
  enabled: string
  config: KeyValue[]
  loginUsers: string[]
}

export const getFirewall = (hostId: number) =>
  http.get<never, ApiResult<FirewallInfo>>(`/hosts/${hostId}/firewall`, { timeout: 60000 })

export const getSshInfo = (hostId: number) =>
  http.get<never, ApiResult<SshInfo>>(`/hosts/${hostId}/ssh`, { timeout: 60000 })

/** 秒数转成人话：3 天 4 小时 / 2 小时 5 分 / 42 秒。 */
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

/** 内存 KB 转 MB/GB。 */
export function humanMemory(kb: number): string {
  if (!kb) return '0'
  if (kb >= 1024 * 1024) return `${(kb / 1024 / 1024).toFixed(1)} GB`
  if (kb >= 1024) return `${(kb / 1024).toFixed(1)} MB`
  return `${kb} KB`
}

/** 结束进程：默认 SIGTERM，force=true 时用 SIGKILL。 */
export const killProcess = (hostId: number, pid: number, bootId: string, startTicks: string, force = false) =>
  http.post<never, ApiResult<void>>(`/hosts/${hostId}/processes/${pid}/kill`, null, {
    params: { force, bootId, startTicks },
    timeout: 60000,
  })

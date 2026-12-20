import { http, type ApiResult } from './http'

export interface HostSummary {
  hostId: number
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
  /** 探测状态或指标已超过后端新鲜度窗口：旧状态不能再当成当前值。 */
  stale: boolean
  // ---- 悬停详情用的明细，采集不到就是 null ----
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
  /** 长时间没有新探测结果，后端已把状态归为 unknown，不计入 offline。 */
  unknown: number
  openAlerts: number
  hosts: HostSummary[]
}

export const getMonitorSummary = (signal?: AbortSignal) =>
  http.get<never, ApiResult<MonitorSummary>>('/monitor/summary', { signal })

export interface LiveSample {
  hostId: number
  at: string
  cpu: number | null
  mem: number | null
  disk: number | null
}
export interface LiveSnapshot {
  start: string
  end: string
  summary: MonitorSummary
  samples: LiveSample[]
}
export const getLiveSnapshot = (after: number, signal: AbortSignal) =>
  http.get<never, ApiResult<LiveSnapshot>>('/monitor/live', { params: { after }, signal, timeout: 8000 })


import { http, type ApiResult } from './http'
import { requestDownload } from '@/utils/apiDownload'

/** 一条采样。速率由后端按相邻两点的差值算好，前端不再做时间换算。 */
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
  hostId: number
  hostName: string
  window: MetricWindow
  points: MetricPoint[]
}

export const getHostMetrics = (hostId: number, hours = 6, maxPoints = 360, signal?: AbortSignal) =>
  http.get<never, ApiResult<MetricSeries>>(`/hosts/${hostId}/metrics`, {
    params: { hours, maxPoints }, signal,
  })

/** 立即采一次（详情页的刷新按钮）。SSH 建连慢，超时给足。 */
export const collectHostMetrics = (hostId: number) =>
  http.post<never, ApiResult<MetricPoint>>(`/hosts/${hostId}/metrics/collect`, null, {
    timeout: 60000,
  })

export interface MetricHistoryPoint extends MetricPoint {
  diskPct: number | null
  load5: number | null
  load15: number | null
  diskReadRate: number | null
  diskWriteRate: number | null
}
export interface MetricHistory {
  hostId: number
  hostName: string
  start: string
  end: string
  disk: string
  network: string
  networks: string[]
  disks: string[]
  points: MetricHistoryPoint[]
}
export interface MetricQuery { start: string; end: string; disk: string; network: string }
export interface MetricSettings {
  enabled: boolean
  retentionDays: number
  intervalSeconds: number
  network: string
  disk: string
}
export interface MetricSettingsView {
  settings: MetricSettings
  networks: string[]
  disks: string[]
  intervals: number[]
  minRetentionDays: number
  maxRetentionDays: number
  canManage: boolean
}
export type MetricExportKind = 'cpu' | 'mem' | 'load' | 'disk' | 'network'
export type MetricExportFormat = 'csv' | 'json' | 'xlsx'

export async function getMetricHistory(hostId: number, query: MetricQuery) {
  const result = await http.get<never, ApiResult<MetricHistory>>(`/hosts/${hostId}/metrics/history`, { params: { ...query, maxPoints: 720 } })
  if (result.code === 0 && result.data) {
    result.data.points = result.data.points.map((point) => ({ ...point, disk: point.diskPct }))
  }
  return result
}
export const getMetricSettings = (hostId: number) =>
  http.get<never, ApiResult<MetricSettingsView>>(`/hosts/${hostId}/metrics/settings`)
export const updateMetricSettings = (hostId: number, body: MetricSettings) =>
  http.put<never, ApiResult<MetricSettings>>(`/hosts/${hostId}/metrics/settings`, body)
export const clearMetricHistory = (hostId: number) =>
  http.delete<never, ApiResult<number>>(`/hosts/${hostId}/metrics/history`)
export const exportMetricHistory = (hostId: number, query: MetricQuery, metrics: MetricExportKind[], format: MetricExportFormat, signal?: AbortSignal) =>
  requestDownload(`/hosts/${hostId}/metrics/export`, { ...query, metrics, format }, signal)

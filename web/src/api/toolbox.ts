import { http, type ApiResult } from './http'

/** 主机基础配置。 */
export interface DeviceInfo {
  dns: string[]
  hostsFile: string
  hostname: string
  swapBytes: number
  ntp: string
  timeZone: string
  localTime: string
}

export const getDevice = (hostId: number) =>
  http.get<never, ApiResult<DeviceInfo>>(`/hosts/${hostId}/device`, { timeout: 60000 })

export const setHostname = (hostId: number, hostname: string) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/device/hostname`, { hostname }, {
    timeout: 60000,
  })

export const setTimeZone = (hostId: number, timeZone: string) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/device/timezone`, { timeZone }, {
    timeout: 60000,
  })

export const syncTime = (hostId: number) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/device/sync-time`, null, {
    timeout: 60000,
  })

export const setNtp = (hostId: number, server: string) =>
  http.put<never, ApiResult<null>>(`/hosts/${hostId}/device/ntp`, { server })

export const changeSystemPassword = (hostId: number, username: string, password: string) =>
  http.post<never, ApiResult<null>>(`/hosts/${hostId}/device/password`, { username, password }, { timeout: 60000 })

export interface SwapInfo {
  totalBytes: number
  usedBytes: number
  freeBytes: number
  availableBytes: number
  managedPath: string
  managedSizeMb: number
  items: { path: string; type: string; sizeBytes: number; usedBytes: number; managed: boolean }[]
}
export const getSwap = (hostId: number) =>
  http.get<never, ApiResult<SwapInfo>>(`/hosts/${hostId}/device/swap`, { timeout: 60000 })
export const setSwap = (hostId: number, sizeMb: number) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/device/swap`, { sizeMb }, { timeout: 330000 })

export const writeHosts = (hostId: number, content: string) =>
  http.put<never, ApiResult<string>>(`/hosts/${hostId}/device/hosts`, { content }, {
    timeout: 60000,
  })

/** 覆盖 /etc/resolv.conf 的 nameserver，多个用逗号分隔。 */
export const setDns = (hostId: number, dns: string) =>
  http.put<never, ApiResult<string>>(`/hosts/${hostId}/device/dns`, { dns }, {
    timeout: 60000,
  })

/** 一项磁盘占用。cleanable 为真时页面才显示清理按钮。 */
export interface CleanupItem {
  name: string
  label: string
  size: string
  cleanable: boolean
}

export const getCleanup = (hostId: number) =>
  http.get<never, ApiResult<CleanupItem[]>>(`/hosts/${hostId}/cleanup`, { timeout: 60000 })

/** 一项常驻服务的检测结果。 */
export interface ToolItem {
  unit: string
  label: string
  installed: boolean
  running: boolean
  hint: string
}

export const getTools = (hostId: number) =>
  http.get<never, ApiResult<ToolItem[]>>(`/hosts/${hostId}/tools`, { timeout: 60000 })

export type ToolAction = 'install' | 'start' | 'stop' | 'restart'
export const operateTool = (hostId: number, unit: string, action: ToolAction) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/tools/${unit}/${action}`, null, {
    timeout: action === 'install' ? 330000 : 60000,
  })

export const cleanTarget = (hostId: number, target: string) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/cleanup/${target}`, null, {
    timeout: 180000,
  })

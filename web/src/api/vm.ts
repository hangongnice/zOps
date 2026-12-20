import { http, type ApiResult } from './http'

/** 目标主机的虚拟化环境。available=false 时 message 说明原因。 */
export interface VmEnvironment {
  available: boolean
  message: string | null
  version: string
  service: string
}

/** 一台虚拟机。state 是 libvirt 的原始状态词：running / shut off / paused / crashed。 */
export interface VmItem {
  name: string
  state: string
  vcpus: number
  memoryKb: number
  autostart: boolean
  uuid: string
  osType: string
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

export interface VmOverview {
  hostId: number
  hostName: string
  env: VmEnvironment
  items: VmItem[]
  hostCpuCount?: number | null
  hostAvailableMemoryKb?: number | null
}

export interface VmDetail {
  item: VmItem
  disks: VmDisk[]
  nics: VmNic[]
  arch: string
  machine: string
  memoryUsedKb: number
}

/** libvirt 虚拟网络。 */
export interface VmNetwork {
  name: string
  state: string
  autostart: boolean
  persistent: boolean
  type?: string
  cidr?: string
  gateway?: string
  dhcpStart?: string
  dhcpEnd?: string
  device?: string
  description?: string
  attachedVms?: number | null
  usedIps?: number | null
}

/** 存储池。path 来自 pool-dumpxml，取不到时为空串。 */
export interface VmStorage {
  name: string
  state: string
  autostart: boolean
  type: string
  path: string
  description?: string
}

/** 存储池里的卷。 */
export interface VmVolume {
  pool: string
  name: string
  type: string
  path: string
}

export interface VmResources {
  networks: VmNetwork[]
  storages: VmStorage[]
  volumes: VmVolume[]
}

/** 虚拟机列表；virsh 要连 libvirtd，超时给足。 */
export const getVms = (hostId: number) =>
  http.get<never, ApiResult<VmOverview>>(`/hosts/${hostId}/vms`, { timeout: 60000 })

export const getVmDetail = (hostId: number, name: string) =>
  http.get<never, ApiResult<VmDetail>>(`/hosts/${hostId}/vms/${encodeURIComponent(name)}`, {
    timeout: 60000,
  })

/** 网络、存储池与卷：虚拟机页的资源页签一次取回。 */
export const getVmResources = (hostId: number) =>
  http.get<never, ApiResult<VmResources>>(`/hosts/${hostId}/vms/resources`, { timeout: 60000 })

export interface CreateVmNetworkRequest {
  name: string
  type: 'nat' | 'bridge' | 'macvtap'
  cidr: string
  gateway: string
  dhcpStart: string
  dhcpEnd: string
  device: string
  autostart: boolean
  description: string
}

export interface CreateVmPoolRequest {
  name: string
  path: string
  autostart: boolean
  description: string
}

export const createVmNetwork = (hostId: number, body: CreateVmNetworkRequest) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/vms/resources/networks`, body, { timeout: 60000 })

export const createVmPool = (hostId: number, body: CreateVmPoolRequest) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/vms/resources/storages`, body, { timeout: 60000 })

export const setVmNetworkAutostart = (hostId: number, name: string, enabled: boolean) =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/vms/resources/networks/${encodeURIComponent(name)}/autostart`, { enabled }, { timeout: 60000 },
  )

export const setVmNetworkDescription = (hostId: number, name: string, description: string) =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/vms/resources/networks/${encodeURIComponent(name)}/description`, { description }, { timeout: 60000 },
  )

export const deleteVmNetwork = (hostId: number, name: string) =>
  http.delete<never, ApiResult<string>>(`/hosts/${hostId}/vms/resources/networks/${encodeURIComponent(name)}`, { timeout: 60000 })

/** 虚拟机模板：保存的 domain XML。 */
export interface VmTemplateItem {
  id: number
  name: string
  description: string | null
  xml: string
  createdBy: string | null
  createdAt: string | null
}

export const listVmTemplates = () =>
  http.get<never, ApiResult<VmTemplateItem[]>>('/vm-templates', { timeout: 30000 })

export const saveVmTemplate = (body: {
  hostId: number
  vmName: string
  name: string
  description: string
}) => http.post<never, ApiResult<VmTemplateItem>>('/vm-templates', body, { timeout: 60000 })

export const deleteVmTemplate = (id: number) =>
  http.delete<never, ApiResult<string>>(`/vm-templates/${id}`, { timeout: 30000 })

export interface CreateVmRequest {
  name: string
  vcpus: number
  memoryMb: number
  diskGb: number
  isoPath?: string
  isoPaths?: string[]
  osType?: 'linux' | 'windows'
  diskBus?: 'virtio' | 'sata'
  network?: string
  pool?: string
  start?: boolean
  autostart?: boolean
  description?: string
  ownerUserId?: number | null
}

export const createVm = (hostId: number, body: CreateVmRequest) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/vms`, body, { timeout: 180000 })

/** start / shutdown / reboot / destroy / suspend / resume */
export const operateVm = (hostId: number, name: string, action: string) =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/vms/${encodeURIComponent(name)}/${action}`,
    null,
    { timeout: 120000 },
  )

export const removeVm = (hostId: number, name: string, removeStorage = false) =>
  http.delete<never, ApiResult<string>>(`/hosts/${hostId}/vms/${encodeURIComponent(name)}`, {
    params: { removeStorage },
    timeout: 180000,
  })

export const renameVm = (hostId: number, name: string, newName: string) =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/vms/${encodeURIComponent(name)}/rename`,
    { newName },
    { timeout: 120000 },
  )

export interface ConsoleTicket {
  ticket: string
  port: number
}

/** 虚拟机快照。 */
export interface VmSnapshot {
  name: string
  created: string
  state: string
  parent: string
}

export const listSnapshots = (hostId: number, name: string) =>
  http.get<never, ApiResult<VmSnapshot[]>>(
    `/hosts/${hostId}/vms/${encodeURIComponent(name)}/snapshots`,
    { timeout: 60000 },
  )

export const createSnapshot = (hostId: number, name: string, snapName: string, description = '') =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/vms/${encodeURIComponent(name)}/snapshots`,
    { name: snapName, description },
    { timeout: 180000 },
  )

export const revertSnapshot = (hostId: number, name: string, snap: string) =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/vms/${encodeURIComponent(name)}/snapshots/${encodeURIComponent(snap)}/revert`,
    null,
    { timeout: 180000 },
  )

export const deleteSnapshot = (hostId: number, name: string, snap: string) =>
  http.delete<never, ApiResult<string>>(
    `/hosts/${hostId}/vms/${encodeURIComponent(name)}/snapshots/${encodeURIComponent(snap)}`,
    { timeout: 180000 },
  )

/** 换一张一次性票据，用于建立 VNC 控制台的 WebSocket。 */
export const getConsoleTicket = (hostId: number, name: string) =>
  http.post<never, ApiResult<ConsoleTicket>>(
    `/hosts/${hostId}/vms/${encodeURIComponent(name)}/console-ticket`,
    null,
    { timeout: 60000 },
  )

/** 调整 CPU 与内存；写进持久配置，下次开机生效。 */
export const updateVmConfig = (hostId: number, name: string, vcpus: number, memoryMb: number) =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/vms/${encodeURIComponent(name)}/config`,
    { vcpus, memoryMb },
    { timeout: 60000 },
  )

/** 磁盘扩容：只增不减。 */
export const resizeVmDisk = (hostId: number, name: string, target: string, diskGb: number) =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/vms/${encodeURIComponent(name)}/disks/${encodeURIComponent(target)}/resize`,
    { diskGb },
    { timeout: 180000 },
  )

/** 删除存储池里的卷（通常是 ISO）。 */
export const deleteVmVolume = (hostId: number, pool: string, volume: string) =>
  http.delete<never, ApiResult<string>>(`/hosts/${hostId}/vms/volumes`, {
    params: { pool, volume },
    timeout: 120000,
  })

// ---------------- 镜像库 ----------------

/** 镜像来源：目标机已有文件 / 浏览器上传 / 目标机自行下载。 */
export type IsoSource = 'server' | 'upload' | 'download'

/** 目标机对源文件的探测结论。`UNKNOWN` 是探测本身没成功，不代表文件状态。 */
export type IsoProbeStatus = 'EXISTS' | 'MISSING' | 'UNKNOWN'

/**
 * 一张登记过的镜像。
 *
 * <p>`exists` 由服务端每次探测目标机得出：false 表示源文件已经不在，
 * 记录仍保留（操作留痕），页面按「源文件已删除」展示。
 *
 * <p>`probeStatus` 是对同一次探测的显式结论：`EXISTS` / `MISSING` / `UNKNOWN`。
 * 探测失败（SSH 不通、超时）时是 `UNKNOWN`，此时不能当成删除，也不能当成可用；
 * 展示优先看它，`exists` 只作旧后端兼容。
 */
export interface VmIso {
  id: number
  hostId: number
  name: string
  type: string
  source: IsoSource
  path: string
  /** pending / transferring / ready / failed */
  status: string
  sizeBytes: number
  description: string | null
  error: string | null
  createdBy: string | null
  createdAt: string | null
  exists: boolean
  /** 目标机探测结论。旧后端不返回时按 `exists` 推断。 */
  probeStatus?: IsoProbeStatus
}

export const listVmIsos = (hostId: number) =>
  http.get<never, ApiResult<VmIso[]>>(`/hosts/${hostId}/vms/isos`, { timeout: 60000 })

export interface CreateIsoRequest {
  source: IsoSource
  name: string
  type: string
  path: string
  url?: string
  description?: string
}

/** 登记 / 上传准备 / 远程下载：同一个入口，`source` 决定走哪条分支。 */
export const createVmIso = (hostId: number, body: CreateIsoRequest) =>
  http.post<never, ApiResult<VmIso>>(`/hosts/${hostId}/vms/isos`, body, { timeout: 600000 })

/** 上传完成回填：文件已落到目标机。 */
export const finishVmIso = (hostId: number, id: number) =>
  http.post<never, ApiResult<VmIso>>(`/hosts/${hostId}/vms/isos/${id}/finish`, null, {
    timeout: 120000,
  })

/** 上传中断：把记录标成失败，原因留在列表里。 */
export const failVmIso = (hostId: number, id: number, reason: string) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/vms/isos/${id}/fail`, { reason }, {
    timeout: 30000,
  })

export const updateVmIso = (
  hostId: number,
  id: number,
  body: { name: string; type: string; description: string },
) => http.post<never, ApiResult<VmIso>>(`/hosts/${hostId}/vms/isos/${id}`, body, {
  timeout: 60000,
})

export const deleteVmIso = (hostId: number, id: number, deleteFile: boolean) =>
  http.delete<never, ApiResult<string>>(`/hosts/${hostId}/vms/isos/${id}`, {
    params: { deleteFile },
    timeout: 180000,
  })

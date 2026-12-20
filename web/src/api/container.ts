import { http, type ApiResult } from './http'

/** 一个容器。state 是 docker 的原始状态词：running / exited / paused / created ... */
export interface ContainerItem {
  id: string
  name: string
  image: string
  state: string
  status: string
  ports: string
}

/** 一个 docker 网络。 */
export interface NetworkItem {
  name: string
  driver: string
  subnet: string
  gateway: string
}

/** 一个 docker 存储卷。 */
export interface VolumeItem {
  name: string
  driver: string
  mountpoint: string
}

/** 一个镜像。repository 为 <none> 表示悬空镜像。 */
export interface ImageItem {
  id: string
  repository: string
  tag: string
  size: string
  createdSince: string
}

/** 一个 docker compose 项目。来自 `docker compose ls --format json`。 */
export interface ComposeItem {
  name: string
  status: string
  /** 配置文件路径，多个用逗号分隔 */
  configFiles: string
}

export interface ContainerOverview {
  hostId: number
  hostName: string
  /** 目标机上 docker 是否可用；false 时 message 说明原因 */
  available: boolean
  message: string | null
  dockerVersion: string
  total: number
  running: number
  stopped: number
  networks: number
  volumes: number
  composeProjects: number
  disk: Array<{ type: string; size: string; reclaimable: string }>
  registryMirrors: string
  containers: ContainerItem[]
  images: ImageItem[]
  networkList: NetworkItem[]
  volumeList: VolumeItem[]
  composeList: ComposeItem[]
}

export interface ContainerLogs {
  containerId: string
  text: string
}

/** 读取一台主机上的容器与镜像。SSH 建连慢，超时给足。 */
export const getContainers = (hostId: number) =>
  http.get<never, ApiResult<ContainerOverview>>(`/hosts/${hostId}/containers`, {
    timeout: 60000,
  })

export const getContainerLogs = (hostId: number, containerId: string, tail = 200) =>
  http.get<never, ApiResult<ContainerLogs>>(
    `/hosts/${hostId}/containers/${containerId}/logs`,
    { params: { tail }, timeout: 60000 },
  )

/** 启动 / 停止 / 重启 / 暂停 / 恢复 */
export const controlContainer = (hostId: number, containerId: string, action: string) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/containers/${containerId}/${action}`, null, {
    timeout: 120000,
  })

export interface RegistryInfo {
  mirrors: string[]
  auths: string[]
  available: boolean
  message: string | null
}

export const getContainerRegistry = (hostId: number) =>
  http.get<never, ApiResult<RegistryInfo>>(`/hosts/${hostId}/containers/registry`, {
    timeout: 60000,
  })

/** Docker 守护进程运行信息。 */
export interface ContainerSetting {
  available: boolean
  message: string | null
  version: string
  storageDriver: string
  dataRoot: string
  loggingDriver: string
  cgroupDriver: string
  ipv6: string
  defaultRuntime: string
  mirrors: string[]
  disk: { type: string; size: string; reclaimable: string }[]
  daemonJson: string | null
  daemonJsonReason: string | null
  /** daemon.json 的 iptables 开关；null 表示没写这一项 */
  iptables: boolean | null
  /** daemon.json 的 live-restore 开关；null 表示没写这一项 */
  liveRestore: boolean | null
  /** 探测到的 docker socket 路径；探测不到为 null */
  socketPath: string | null
  socketExists: boolean
}

export const getContainerSetting = (hostId: number) =>
  http.get<never, ApiResult<ContainerSetting>>(`/hosts/${hostId}/containers/setting`, {
    timeout: 60000,
  })

export interface ContainerDaemonConfig {
  path: string
  content: string
  revision: string
  writable: boolean
  pendingRestart: boolean
  backupPath: string
}

export const getContainerDaemonConfig = (hostId: number) =>
  http.get<never, ApiResult<ContainerDaemonConfig>>(`/hosts/${hostId}/containers/setting/config`, { timeout: 60000 })

export const saveContainerDaemonConfig = (hostId: number, content: string, revision: string) =>
  http.post<never, ApiResult<ContainerDaemonConfig>>(
    `/hosts/${hostId}/containers/setting/config`, { content, revision }, { timeout: 180000 },
  )

export const restartContainerDaemon = (hostId: number, revision: string) =>
  http.post<never, ApiResult<ContainerDaemonConfig>>(
    `/hosts/${hostId}/containers/setting/config/restart`, { revision }, { timeout: 330000 },
  )

/** 编排模板：保存的 compose 片段。 */
export interface ComposeTemplateItem {
  teamId?: number | null
  canEdit?: boolean
  canShare?: boolean
  id: number
  name: string
  description: string | null
  content: string
  createdBy: string | null
  createdAt: string | null
  updatedAt: string | null
}

export const listComposeTemplates = () =>
  http.get<never, ApiResult<ComposeTemplateItem[]>>('/compose-templates', { timeout: 30000 })

export const getComposeTemplate = (id: number) =>
  http.get<never, ApiResult<ComposeTemplateItem>>(`/compose-templates/${id}`)

export const createComposeTemplate = (body: {
  teamId?: number | null
  visibility?: "PRIVATE" | "TEAM"
  name: string
  description: string
  content: string
}) => http.post<never, ApiResult<ComposeTemplateItem>>('/compose-templates', body, { timeout: 30000 })

export const updateComposeTemplate = (
  id: number,
  body: { name: string; description: string; content: string; teamId?: number | null; visibility?: "PRIVATE" | "TEAM" },
) => http.put<never, ApiResult<ComposeTemplateItem>>(`/compose-templates/${id}`, body, { timeout: 30000 })

export const deleteComposeTemplate = (id: number) =>
  http.delete<never, ApiResult<string>>(`/compose-templates/${id}`, { timeout: 30000 })

export const removeContainer = (hostId: number, containerId: string, force = true) =>
  http.delete<never, ApiResult<string>>(`/hosts/${hostId}/containers/${containerId}`, {
    params: { force },
    timeout: 120000,
  })

/**
 * 创建容器：后端拼成 `docker run -d` 执行，所有字段都过白名单校验。
 *
 * <p>`command` 等价于「在容器内执行任意命令」，界面上必须给出醒目提示。
 * 后端不接受 `--privileged` / `--pid=host` / `--network=host` / `--cap-add` /
 * `--security-opt`，也不允许挂载宿主机的 docker socket。
 */
export interface CreateContainerForm {
  name: string
  /** 镜像名：[registry/]repo[:tag]，仓库名只能小写 */
  image: string
  /** 每项 `hostPort:containerPort` */
  ports: string[]
  /** 每项 `hostPath:containerPath`；系统关键路径与 docker socket 会被拒绝 */
  volumes: string[]
  /** 每项 `KEY=VALUE`，最多 32 条 */
  env: string[]
  /** no / always / unless-stopped / on-failure */
  restart: string
  /** 可选启动命令，≤ 512 字符；等价于在容器内执行任意命令 */
  command?: string
  note?: string
}

export interface CreatedContainer {
  containerId: string
  name: string
  image: string
  /** 实际执行的完整命令，供页面提示用 */
  command: string
  /** false 表示容器已创建但没写进 container_record，需要人工核对 */
  recorded: boolean
}

export const createContainer = (hostId: number, form: CreateContainerForm) =>
  http.post<never, ApiResult<CreatedContainer>>(`/hosts/${hostId}/containers`, form, {
    timeout: 300000,
  })

/** 拉取镜像。image 不带标签，tag 留空表示 latest。 */
export const pullContainerImage = (hostId: number, image: string, tag: string) =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/images/pull`,
    { image, tag },
    { timeout: 300000 },
  )

/** 删除镜像。imageId 可以是镜像 ID 或 仓库:标签。 */
export const removeContainerImage = (hostId: number, imageId: string, force = false) =>
  http.delete<never, ApiResult<string>>(`/hosts/${hostId}/images`, {
    params: { imageId, force },
    timeout: 120000,
  })

/** 清理悬空镜像（docker image prune -f）：只清没人引用的 <none> 镜像。 */
export const pruneContainerImages = (hostId: number) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/images/prune`, null, {
    timeout: 120000,
  })

/** 重命名容器。 */
export const renameContainer = (hostId: number, containerId: string, name: string) =>
  http.post<never, ApiResult<string>>(
    `/hosts/${hostId}/containers/${containerId}/rename`,
    { name },
    { timeout: 120000 },
  )

/**
 * 容器诊断：SSH 会话里的 docker 身份、context 与守护进程统计。
 *
 * <p>返回的是一段原文，不解析成结构 —— 排查「docker 命令为什么没权限」时，
 * 原文里的 `permission denied` 比任何整理过的字段都有用。
 */
export const getContainerDiagnostics = (hostId: number) =>
  http.get<never, ApiResult<{ text: string }>>(`/hosts/${hostId}/containers/diagnostics`, {
    timeout: 60000,
  })

/** 概览命令的原始输出，用于排查「容器列表为什么是空的」。同样是原文。 */
export const getContainerRawOutput = (hostId: number) =>
  http.get<never, ApiResult<{ text: string }>>(`/hosts/${hostId}/containers/raw`, {
    timeout: 60000,
  })

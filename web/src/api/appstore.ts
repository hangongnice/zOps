import { http, type ApiResult } from './http'

/** 安装时的「高级设置」。全部可空，不填走后端默认值。 */
export interface AdvancedForm {
  /** 容器名；为空时由平台生成 aiops-<key> */
  containerName?: string
  /** 端口是否对外网开放；false 时只绑 127.0.0.1 */
  allowPort?: boolean
  /** 重启策略：no / always / on-failure / unless-stopped */
  restartPolicy?: string
  /** CPU 上限，单位「核」；0 表示不限制 */
  cpuLimit?: number
  /** 内存上限数值；0 表示不限制 */
  memoryLimit?: number
  /** 内存单位：M 或 G */
  memoryUnit?: string
}

/** 一个可选版本。 */
export interface AppVersion {
  tag: string
  label: string
  note: string | null
}

/** 目录里的一个应用，附带它在这台主机上的安装状态。 */
export interface AppItem {
  key: string
  name: string
  summary: string
  category: string
  categoryLabel: string
  containerPort: string
  defaultPort: number
  installed: boolean
  running: boolean
  hostPort: number
  note: string | null
  versions: AppVersion[]
  envFields?: Array<{ key: string; label: string; required: boolean; secret: boolean; placeholder: string | null; defaultVal: string | null }>
  /** 已安装时实际部署的 tag */
  installedTag: string | null
  installState?: 'none' | 'legacy' | 'done' | 'running' | 'failed' | 'unknown'
  runId?: string | null
}

export interface AppStoreState {
  dockerAvailable: boolean
  message: string | null
  apps: AppItem[]
}

export interface InstalledApp {
  runId?: string
  appKey: string
  projectName: string
  dir: string
  command: string
}

/** 部署过程的进度快照。 */
export interface InstallProgress {
  check?: string
  unknown?: boolean
  /** 目标机上 install.log 的尾部 */
  log: string[]
  /** compose 命令是否已结束 */
  done: boolean
  /** 已结束时是否成功 */
  success: boolean
  /** 容器当前是否在运行 */
  running: boolean
}

/** 内置应用清单 + 安装状态。docker 读不到时仍然返回清单。 */
export const getApps = (hostId: number) =>
  http.get<never, ApiResult<AppStoreState>>(`/hosts/${hostId}/apps`, { timeout: 60000 })

/**
 * 部署一个应用。
 *
 * <p>`tag` 必须是后端目录里登记过的版本 —— 镜像仓库名由后端决定，
 * 前端只挑版本，不能指定任意镜像。
 */
export const installApp = (
  hostId: number,
  appKey: string,
  body: {
    hostPort: number
    tag: string
    env: Array<{ key: string; value: string }>
    advanced?: AdvancedForm
  },
) =>
  http.post<never, ApiResult<InstalledApp>>(`/hosts/${hostId}/apps/${appKey}/install`, body, {
    timeout: 600000,
  })

/** 部署进度：日志尾部 + 是否结束 + 是否成功。安装抽屉里轮询。 */
export const installProgress = (hostId: number, appKey: string, runId?: string) =>
  http.get<never, ApiResult<InstallProgress>>(
    `/hosts/${hostId}/apps/${appKey}/install-progress`,
    { params: { runId }, timeout: 30000 },
  )

/** start / stop / restart */
export const controlApp = (hostId: number, appKey: string, action: string) =>
  http.post<never, ApiResult<string>>(`/hosts/${hostId}/apps/${appKey}/${action}`, null, {
    timeout: 240000,
  })

/** 卸载。purgeVolume=true 时连数据卷一起删。 */
export const uninstallApp = (hostId: number, appKey: string, purgeVolume = false) =>
  http.delete<never, ApiResult<string>>(`/hosts/${hostId}/apps/${appKey}`, {
    params: { purgeVolume },
    timeout: 300000,
  })

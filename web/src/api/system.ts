import { http, type ApiResult } from './http'

/** '' = 还没选过（按企业版处理） */
export type DeploymentMode = '' | 'personal' | 'enterprise'

export interface ModeInfo {
  mode: DeploymentMode
  admin: boolean
}

export const getDeploymentMode = () =>
  http.get<never, ApiResult<ModeInfo>>('/system/mode', { timeout: 30000 })

export const saveDeploymentMode = (mode: 'personal' | 'enterprise') =>
  http.post<never, ApiResult<ModeInfo>>('/system/mode', { mode }, { timeout: 30000 })

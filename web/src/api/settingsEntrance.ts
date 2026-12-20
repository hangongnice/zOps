import { http, type ApiResult } from './http'

/** 面板安全入口设置。路径本身是访问凭据，只在已登录的管理界面里返回。 */
export interface SecurityEntranceState {
  enabled: boolean
  /** 带前导斜杠的入口路径；未启用时为空串 */
  path: string
}

export const getSecurityEntrance = () =>
  http.get<never, ApiResult<SecurityEntranceState>>('/settings/entrance')

/** 设置或修改入口；传空串等于关闭。 */
export const saveSecurityEntrance = (path: string) =>
  http.post<never, ApiResult<SecurityEntranceState>>('/settings/entrance', { path })

export const clearSecurityEntrance = () =>
  http.delete<never, ApiResult<SecurityEntranceState>>('/settings/entrance')

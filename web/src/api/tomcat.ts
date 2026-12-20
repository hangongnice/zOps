import { http, unwrapResult as result, type ApiResult } from './http'
export interface TomcatInstance {
  unit: string
  identity: string
  base: string
  home: string
  version: string
  state: string
  subState: string
  pid: string
  managerDetail: string
  apps: { name: string; path: string; state: string; source: string }[]
}
export interface TomcatState {
  instances: TomcatInstance[]
  detail: string
  canOperate: boolean
}
export const probeTomcat = (id: number, signal?: AbortSignal) =>
  result(http.get<never, ApiResult<TomcatState>>(`/hosts/${id}/tomcat`, { signal, timeout: 90000 }))
export const operateTomcat = (id: number, unit: string, identity: string, action: 'start' | 'stop' | 'restart') =>
  result(
    http.post<never, ApiResult<TomcatState>>(
      `/hosts/${id}/tomcat/actions`,
      { unit, identity, action, confirmed: true },
      { timeout: 90000 },
    ),
  )

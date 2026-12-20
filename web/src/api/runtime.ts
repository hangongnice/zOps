import { http, unwrapResult, type ApiResult } from './http'

export interface RuntimeType {
  type: string; label: string; installed: boolean; path: string; version: string
  installableVersions: string[]; note: string
}
export interface RuntimeState {
  hostId: number; hostName: string; osName: string; packageManager: string
  packageManagerLabel: string; hasNpm: boolean; hasComposer: boolean; types: RuntimeType[]
}
export interface RuntimeInstance {
  id: number; hostId: number; name: string; type: string; version: string
  path: string; createdBy: string; createdAt: string
}
const base = (hostId: number) => `/hosts/${hostId}/runtimes`
export const probeRuntimes = (hostId: number) => unwrapResult(http.get<never, ApiResult<RuntimeState>>(base(hostId), { timeout: 60000 }))
export const listRuntimeInstances = (hostId: number) => unwrapResult(http.get<never, ApiResult<RuntimeInstance[]>>(`${base(hostId)}/instances`))
export const installRuntime = (hostId: number, type: string, version: string) => unwrapResult(http.post<never, ApiResult<RuntimeState>>(`${base(hostId)}/${encodeURIComponent(type)}/install`, { version }, { timeout: 330000 }))
export const createRuntimeInstance = (hostId: number, form: { name: string; type: string; version: string }) => unwrapResult(http.post<never, ApiResult<RuntimeInstance>>(`${base(hostId)}/instances`, form, { timeout: 330000 }))
export const deleteRuntimeInstance = (hostId: number, id: number) => unwrapResult(http.delete<never, ApiResult<void>>(`${base(hostId)}/instances/${id}`, { timeout: 120000 }))
export const installRuntimeDependency = (hostId: number, id: number, packageName: string) => unwrapResult(http.post<never, ApiResult<RuntimeInstance>>(`${base(hostId)}/instances/${id}/deps`, { packageName }, { timeout: 330000 }))

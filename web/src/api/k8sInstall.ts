import { http, type ApiResult } from './http'
import { result } from './k8s'
const root = '/k8s/install'
export type NetworkMode = 'PRIVATE' | 'VPN' | 'PUBLIC_WG'
export interface NetworkCard {
  name: string
  ipv4: string
  prefix: number
  up: boolean
  mtu: number
  kind: 'LAN' | 'VPN' | 'BRIDGE'
  usable: boolean
}
export interface HostNetwork {
  hostId: number
  interfaces: NetworkCard[]
  defaultInterface?: string | null
  externalAddress?: string | null
  externalSource: 'ADMIN_MAPPING' | 'INTERFACE' | 'UNKNOWN'
  wireguardSupport: 'SUPPORTED' | 'UNAVAILABLE' | 'UNKNOWN'
  conflicts: string[]
  warnings: string[]
}
export interface InstallCheck {
  ready: boolean
  nodes: NodeCheck[]
  canSubmit?: boolean
  networkMode?: NetworkMode
  precheckHash?: string
  joinEndpoint?: string
  tlsSans?: string[]
  checks?: Array<{ stage: string; hostId: number | null; code: string; state: string; message: string }>
  blockingReasons?: string[]
}
export const readHostNetwork = (id: number, signal: AbortSignal) =>
  result(http.get<never, ApiResult<HostNetwork>>(`${root}/hosts/${id}/network`, { signal, timeout: 25000 }))
export interface InstallNode {
  hostId: number
  nodeName: string
  address: string
  interfaceName?: string
  externalAddress?: string
  precheckHash?: string
}
export interface InstallPlan {
  name: string
  controllerId: number
  allowServerWorkloads: boolean
  nodes: InstallNode[]
  requestId: string
  networkMode?: NetworkMode
  precheckHash?: string
}
export interface NodeCheck extends InstallNode {
  role: 'SERVER' | 'AGENT'
  state: string
  message: string
  attempts?: number
  externalSource?: string
  networkState?: string
}
export interface InstallJob {
  cancelled?: boolean
  id: string
  teamId: number | null
  name: string
  controllerId: number
  allowServerWorkloads: boolean
  version: string
  state: string
  nodes: NodeCheck[]
  createdAt: string
  networkMode?: NetworkMode
  networkVersion?: number
  joinEndpoint?: string
  tlsSans?: string[]
}
const post = <T>(path: string, body?: unknown) =>
  result(http.post<never, ApiResult<T>>(root + path, body, { timeout: 120000 }))
export const installOptions = () =>
  result(http.get<never, ApiResult<{ enabled: boolean; version: string; networkModes?: NetworkMode[]; networkVersion?: number }>>(root + '/options'))
export const checkPlan = (body: InstallPlan) => post<InstallCheck>('/precheck', body)
export const installCluster = (body: InstallPlan) => post<InstallJob>('/jobs', body)
export const listJobs = () => result(http.get<never, ApiResult<InstallJob[]>>(root + '/jobs'))
export const getJob = (id: string) =>
  result(http.get<never, ApiResult<InstallJob>>(root + '/jobs/' + encodeURIComponent(id)))
export const retryNode = (id: string, host: number) =>
  post<InstallJob>('/jobs/' + encodeURIComponent(id) + '/retry/' + host)
export const joinNode = (id: string, node: InstallNode) =>
  post<InstallJob>('/jobs/' + encodeURIComponent(id) + '/join', node)
export const checkJoin = (id: string, node: InstallNode) =>
  post<NodeCheck>('/jobs/' + encodeURIComponent(id) + '/join/precheck', node)
export const cancelJob = (id: string) => post<InstallJob>('/jobs/' + encodeURIComponent(id) + '/cancel')
export const verifyTransport = (id: string) =>
  post<NonNullable<InstallCheck['checks']>>('/jobs/' + encodeURIComponent(id) + '/network-check')

export interface HostDetection {
  hostId: number
  state: 'NOT_INSTALLED' | 'K3S_SERVER' | 'K3S_AGENT' | 'OTHER_KUBERNETES' | 'UNCERTAIN' | 'OFFLINE' | 'FORBIDDEN' | 'UNCONFIRMED'
  message: string
}
export const detectHostInstallation = (hostId: number, signal?: AbortSignal) =>
  result(http.get<never, ApiResult<HostDetection>>(root + '/hosts/' + hostId + '/detection', { signal, timeout: 60000 }))

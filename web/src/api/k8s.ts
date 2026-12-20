import { http, unwrapResult, type ApiResult } from './http'

export interface Cluster {
  id: number
  name: string
  endpoint: string
  teamId: number | null
  namespaces: string[]
  canManage: boolean
  canViewNodes: boolean
  canWrite: boolean
  managedEnabled: boolean
  canCreateWorkloads?: boolean
  logsEnabled: boolean
}
export type Connection = Omit<Cluster, 'id' | 'canManage' | 'managedEnabled'> & { token: string; caPem?: string }
export interface Permission {
  allowedImages?: string[] | null
  namespace: string
  canCreateWorkloads?: boolean
  canWrite: boolean
  logsEnabled: boolean
}
export interface ConnectionTest {
  reachable: boolean
  authenticated: boolean
  readable: boolean
  namespace: string
  checkedAt: string
}
export const workloadKinds = ['deployments', 'statefulsets', 'daemonsets'] as const
export type WorkloadKind = (typeof workloadKinds)[number]
export type Kind = WorkloadKind | 'replicasets' | 'pods' | 'nodes' | 'services' | 'endpointslices' | 'events'
export interface Metadata {
  uid: string
  name: string
  namespace?: string
  resourceVersion: string
  creationTimestamp?: string
  labels?: Record<string, string>
  ownerReferences?: { uid: string; name: string; kind: string; controller?: boolean }[]
}
export interface KubeObject {
  kind?: string
  metadata: Metadata
  spec?: {
    replicas?: number
    nodeName?: string
    unschedulable?: boolean
    type?: string
    clusterIP?: string
    selector?: Record<string, string | Record<string, string>>
    ports?: { port: number; targetPort?: string | number; protocol?: string }[]
    containers?: { name: string; image?: string }[]
    template?: { spec?: { containers?: { name: string; image?: string }[] } }
  }
  status?: {
    readyReplicas?: number
    replicas?: number
    availableReplicas?: number
    desiredNumberScheduled?: number
    numberReady?: number
    phase?: string
    conditions?: { type: string; status: string; reason?: string; message?: string }[]
    addresses?: { type: string; address: string }[]
    containerStatuses?: {
      name: string
      ready: boolean
      restartCount: number
      state?: ContainerState
      lastState?: ContainerState
    }[]
  }
  endpoints?: {
    addresses: string[]
    conditions?: { ready?: boolean }
    targetRef?: { uid?: string; name?: string }
    nodeName?: string
  }[]
  ports?: { port?: number; protocol?: string }[]
  type?: string
  reason?: string
  message?: string
  lastTimestamp?: string
  eventTime?: string
  firstTimestamp?: string
  series?: { lastObservedTime?: string }
  involvedObject?: { uid?: string; name?: string; kind?: string }
}
interface ContainerState {
  waiting?: { reason?: string }
  running?: { startedAt?: string }
  terminated?: { reason?: string; exitCode?: number }
}
export interface Scale {
  id: number
  namespace: string
  name: string
  uid: string
  resourceVersion: string
  base: number
  desired: number
  current: number | null
  reason: string
  status: string
  operator: string
  approver: string | null
  previousId: number | null
  createdAt: string
  expiresAt?: string | null
  detail: string
  canApprove: boolean
  canCancel: boolean
  canReapply: boolean
}
export interface CaseEntry {
  id: number
  kind: string
  name: string
  uid: string
  source: string
  sampledAt: string
  text: string
}
export interface FaultCase {
  id: number
  clusterId: number
  namespace: string
  name: string
  kind: string
  uid: string
  windowStart: string
  sessionId?: number | null
  entries: CaseEntry[]
}
export interface EvidenceInput {
  kind: 'pod' | 'event' | 'log'
  name: string
  uid: string
  container?: string
  previous?: boolean
  lineStart?: number
  lineEnd?: number
  snapshotHash?: string
}
const route = (id: number) => '/k8s/clusters/' + id
export const result = <T>(request: Promise<ApiResult<T>>) => unwrapResult(request, '集群请求失败')
const get = <T>(path: string, params?: object, signal?: AbortSignal) =>
  result(http.get<never, ApiResult<T>>(path, { params, signal }))
const post = <T>(path: string, body?: unknown) =>
  result(http.post<never, ApiResult<T>>(path, body, { timeout: 60000 }))
const put = <T>(path: string, body: unknown) => result(http.put<never, ApiResult<T>>(path, body))
const remove = <T>(path: string) => result(http.delete<never, ApiResult<T>>(path))
export const listClusters = (signal?: AbortSignal) => get<Cluster[]>('/k8s/clusters', {}, signal)
export const testConnection = (body: Connection) => post<ConnectionTest>('/k8s/clusters/test', body)
export const testSavedCluster = (id: number) => post<ConnectionTest>(route(id) + '/test')
export const saveCluster = (id: number | null, body: Connection) =>
  id === null ? post<Cluster>('/k8s/clusters', body) : put<Cluster>(route(id), body)
export const detachCluster = (id: number) => remove<void>(route(id))
export const getPermissions = (id: number, signal?: AbortSignal) =>
  get<Permission[]>(route(id) + '/permissions', {}, signal)
export const setPermissions = (id: number, body: Permission[]) => put<unknown>(route(id) + '/permissions', body)
export const resources = async (id: number, namespace: string, kind: Kind, signal?: AbortSignal) =>
  (
    await get<{ items: KubeObject[] }>(
      route(id) + '/resources/' + kind,
      kind === 'nodes' ? {} : { namespace },
      signal,
    )
  ).items
export const podLogs = (
  id: number,
  namespace: string,
  pod: Metadata,
  container: string,
  previous: boolean,
  signal?: AbortSignal,
) =>
  get<{ text: string; sampledAt: string; resourceVersion: string; snapshotHash: string }>(
    route(id) + '/logs',
    { namespace, pod: pod.name, uid: pod.uid, container, previous },
    signal,
  )
export const listScales = (id: number, namespace: string, signal?: AbortSignal) =>
  get<Scale[]>(route(id) + '/scales', { namespace }, signal)
export const requestScale = (
  id: number,
  body: {
    namespace: string
    name: string
    uid: string
    resourceVersion: string
    base: number
    desired: number
    reason: string
    requestId: string
    previousId?: number
  },
) => post<Scale>(route(id) + '/scales', body)
export const actOnScale = (id: number, sid: number, action: 'approve' | 'cancel' | 'verify') =>
  post<Scale>(route(id) + '/scales/' + sid + '/' + action)
export const listCases = (id: number, namespace: string, signal?: AbortSignal) =>
  get<FaultCase[]>(route(id) + '/cases', { namespace }, signal)
export const getCase = (id: number, cid: number, signal?: AbortSignal) =>
  get<FaultCase>(route(id) + '/cases/' + cid, {}, signal)
export const createCase = (
  id: number,
  body: { namespace: string; name: string; kind: WorkloadKind | 'jobs'; uid: string; windowStart: string; requestId: string },
) => post<FaultCase>(route(id) + '/cases', body)
export const addEvidence = (id: number, cid: number, body: EvidenceInput) =>
  post<FaultCase>(route(id) + '/cases/' + cid + '/evidence', body)
export const removeEvidence = (id: number, cid: number, eid: number) =>
  remove<FaultCase>(route(id) + '/cases/' + cid + '/evidence/' + eid)

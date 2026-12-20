import { http, type ApiResult } from './http'
import { result, type KubeObject } from './k8s'

export interface WorkloadRequest {
  namespace: string
  name: string
  kind: 'Deployment' | 'Job'
  image: string
  replicas: number
  cpuMillis: number
  memoryMi: number
  nodeName: string
  nodeUid: string
  nodeLabelKey: string
  nodeLabelValue: string
  reason: string
  requestId: string
}
export interface WorkloadRecord {
  id: number
  request: WorkloadRequest
  status: string
  detail: string
  operator: string
  approver: string | null
  createdAt: string
  resourceUid: string
  canApprove: boolean
  canCancel: boolean
  pods: KubeObject[]
  events: KubeObject[]
}
export interface WorkloadPolicy {
  allowedImages: string[]
  nodes: KubeObject[]
}
export interface DraftReply {
  nodeUid?: string
  nodeLabelKey?: string
  nodeLabelValue?: string
  clusterId: number
  namespace: string
  nodeName?: string
  kind?: 'Deployment' | 'Job'
  name?: string
  image?: string
  replicas?: number
  ready: boolean
  questions: string[]
  reply: string
}
export interface DraftMessage {
  role: 'user' | 'assistant'
  content: string
}
const path = (id: number) => `/k8s/clusters/${id}/workloads`
const post = <T>(url: string, body?: unknown) => result(http.post<never, ApiResult<T>>(url, body, { timeout: 90000 }))
export const workloadDraft = (
  id: number,
  body: { namespace: string; nodeName?: string; message: string; history: DraftMessage[] },
) => post<DraftReply>(`/k8s/clusters/${id}/workload-draft`, body)
export const workloadPolicy = (id: number, namespace: string, signal?: AbortSignal) =>
  result(http.get<never, ApiResult<WorkloadPolicy>>(path(id) + '/policy', { params: { namespace }, signal }))
export const listWorkloads = (id: number, namespace: string, signal?: AbortSignal) =>
  result(http.get<never, ApiResult<WorkloadRecord[]>>(path(id), { params: { namespace }, signal }))
export const requestWorkload = (id: number, body: WorkloadRequest) => post<WorkloadRecord>(path(id), body)
export const actWorkload = (id: number, record: number, action: 'approve' | 'verify' | 'cancel') =>
  post<WorkloadRecord>(path(id) + `/${record}/${action}`)

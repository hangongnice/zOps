import { http, type ApiResult } from './http'

export interface WebsiteClusterNode {
  targetId: string
  hostId: number
  hostName: string
  port: number
  runId: string | null
  status: string
  detail: string
}

export interface WebsiteCluster {
  id: string
  projectId: string
  groupId: number
  groupName: string
  gatewayHostId: number
  gatewayName: string
  gatewayAddress: string
  domain: string | null
  listenPort: number
  nodePort: number
  requestId: string
  packageId: string
  activePackageId: string | null
  operation: 'DEPLOY' | 'WITHDRAW'
  status: 'REVIEW' | 'QUEUED' | 'DEPLOYING' | 'ACTIVATING' | 'LIVE' | 'WITHDRAWN' | 'FAILED' | 'UNKNOWN' | 'REJECTED'
  actor: string
  detail: string
  updatedMs: number
  nodes: WebsiteClusterNode[]
}

export interface WebsiteClusterDeployment {
  requestId: string
  groupId: number
  gatewayHostId: number
  listenPort: number
  nodePort: number
  domain: string
  targetIds: string[]
  packageId: string
}

export interface WebsiteClusterDirectory {
  contexts: { scopeKey: string; hostId: number; hostName: string; writable: boolean }[]
  projects: { id: string; name: string; scopeKey: string; hostId: number; writable: boolean }[]
  groups: { id: number; name: string; scopeKey: string; hostId: number; hostIds: number[] }[]
  sites: {
    site: WebsiteCluster; projectName: string; scopeKey: string; hostId: number; writable: boolean
    requestedVersion: string | null; activeVersion: string | null; targetNames: Record<string, string>
  }[]
}

export const listWebsiteClusterDirectory = () =>
  http.get<never, ApiResult<WebsiteClusterDirectory>>('/releases/website-clusters')

const projectPath = (projectId: string) => `/releases/projects/${projectId}/website-clusters`
const sitePath = (id: string) => `/releases/website-clusters/${id}`
export const listWebsiteClusters = (projectId: string, hostId: number) =>
  http.get<never, ApiResult<WebsiteCluster[]>>(projectPath(projectId), { params: { hostId } })
export const deployWebsiteCluster = (projectId: string, body: WebsiteClusterDeployment) =>
  http.post<never, ApiResult<WebsiteCluster>>(projectPath(projectId), body)
export const withdrawWebsiteCluster = (id: string, requestId: string, expectedRequestId: string) =>
  http.post<never, ApiResult<WebsiteCluster>>(`${sitePath(id)}/withdraw`, { requestId, expectedRequestId })
export const reviewWebsiteCluster = (id: string, expectedRequestId: string, approve: boolean, note: string) =>
  http.post<never, ApiResult<WebsiteCluster>>(`${sitePath(id)}/review`, { expectedRequestId, approve, note })
export const reconcileWebsiteCluster = (id: string, expectedRequestId: string) =>
  http.post<never, ApiResult<WebsiteCluster>>(`${sitePath(id)}/reconcile`, { expectedRequestId }, { timeout: 90000 })

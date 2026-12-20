import { http, type ApiResult } from './http'
export interface JenkinsBuild {
  number: number
  building: boolean
  result: string | null
  duration: number
  timestamp: number
}
export interface JenkinsJob {
  name: string
  color: string
  buildable: boolean
  parameterized: boolean
  lastBuild: JenkinsBuild | null
}
export interface JenkinsReply {
  connected?: boolean
  endpoint?: string
  jobs?: JenkinsJob[]
  truncated?: boolean
  canBuild?: boolean
  cannotBuildReason?: string
  state?: 'QUEUED' | 'BUILDING' | 'FINISHED' | 'CANCELLED' | 'UNKNOWN'
  queueId?: number
  buildNumber?: number
  number?: number
  result?: string
  message?: string
}
export interface JenkinsRequest {
  fingerprint: string
  username: string
  apiToken: string
  port?: number
  contextPath?: string
  job?: string
  requestId?: string
  queueId?: number
  buildNumber?: number
}
export const jenkinsRequest = (
  hostId: number,
  operation: 'jobs' | 'trigger' | 'queue' | 'build',
  input: JenkinsRequest,
) => http.post<never, ApiResult<JenkinsReply>>(`/hosts/${hostId}/jenkins/${operation}`, input, { timeout: 65000 })

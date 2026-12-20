import { http, type ApiResult } from './http'

export type ReleaseKind = 'ZIP' | 'JAR' | 'DOCKER'
export interface ReleaseProject { id: string; name: string; kind: ReleaseKind; scopeKey: string }
export interface ReleaseTarget {
  id: string; projectId: string; name: string; hostId: number; port: number
  innerPort: number; healthPath: string; lastGood: string | null
}
export interface ReleasePackage {
  id: string; projectId: string; version: string; filename: string; digest: string
  sizeBytes: number; uploader: string; createdMs: number; available: boolean
}
export interface ReleaseRun {
  id: string; targetId: string; packageId: string; actor: string; scheduledMs: number
  startedMs: number | null; endedMs: number | null; status: string; stage: string; detail: string; recovery: boolean
}
export interface Releases {
  projects: ReleaseProject[]; targets: ReleaseTarget[]; packages: ReleasePackage[]; runs: ReleaseRun[]; writable: boolean; releaseEnabled?: boolean
  reviews: {runId:string; reviewer:string|null; note:string|null; reviewedMs:number|null; immediateRequest:boolean}[]
}
export interface ReleaseAiDraft {targetId:string|null; packageId:string|null; timing:'NOW'|'TIMER'|null; date:string|null; reason:string|null; question:string|null}
export const draftRelease = (hostId:number,projectId:string,instruction:string) =>
  http.post<never,ApiResult<ReleaseAiDraft>>('/releases/ai/draft',{hostId,projectId,instruction},{timeout:120000})
export const releaseDifference = (targetId:string,packageId:string) =>
  http.get<never,ApiResult<string>>(`/releases/targets/${targetId}/difference`,{params:{packageId},timeout:90000})
export const reviewRelease = (id:string,approve:boolean,note:string) =>
  http.post<never,ApiResult<void>>(`/releases/runs/${id}/review`,{approve,note})
export const loadReleases = (hostId: number) =>
  http.get<never, ApiResult<Releases>>('/releases', { params: { hostId } })
export const createReleaseProject = (body: { hostId: number; name: string; kind: ReleaseKind }) =>
  http.post<never, ApiResult<string>>('/releases/projects', body)
export const createReleaseTarget = (project: string, body: Pick<ReleaseTarget,'name'|'hostId'|'port'|'innerPort'|'healthPath'>) =>
  http.post<never, ApiResult<string>>(`/releases/projects/${project}/targets`, body)
export const scheduleRelease = (body: { targetId: string; packageId: string; scheduledMs: number | null; recovery: boolean; requestId: string }) =>
  http.post<never, ApiResult<string>>('/releases/runs', body)
export const releaseAction = (id: string, action: 'cancel' | 'reconcile') =>
  http.post<never, ApiResult<void>>(`/releases/runs/${id}/${action}`, null, action === 'reconcile' ? { timeout: 255000 } : undefined)
export const archivePackage = (id: string, hostId: number) =>
  http.post<never, ApiResult<void>>(`/releases/packages/${id}/archive`, null, { params: { hostId } })

import { http, type ApiResult } from './http'

export interface FileVersionPolicy { enabled: boolean; paths: string[] }
export interface FileVersion {
  id: string; hostId: number; createdAt: string; operator: string; sessionId: number | null
  source: 'MANUAL' | 'AI' | 'BEFORE_RESTORE' | 'BASELINE' | 'DAMAGED'; note: string; paths: string[]
  files: number; bytes: number; missing: string[]
}
export interface FileVersionState { policy: FileVersionPolicy; versions: FileVersion[]; canWrite: boolean; versionStatuses?: Record<string, string>; pendingRestoreAuditId?: string | null; unconfirmedRestoreId?: string | null }
const base = (hostId: number) => `/hosts/${hostId}/file-versions`
export const getFileVersions = (hostId: number) => http.get<unknown, ApiResult<FileVersionState>>(base(hostId))
export const setFileVersionPolicy = (hostId: number, policy: FileVersionPolicy) => http.put<unknown, ApiResult<FileVersionState>>(`${base(hostId)}/policy`, policy, { timeout: 150000 })
export const createFileVersion = (hostId: number, note: string) => http.post<unknown, ApiResult<FileVersion>>(base(hostId), { note }, { timeout: 150000 })
export const restoreFileVersion = (hostId: number, id: string) => http.post<unknown, ApiResult<FileVersion>>(`${base(hostId)}/${id}/restore`, { confirmation: '恢复文件' }, { timeout: 300000 })
export const retryFileRestoreAudit = (hostId: number, id: string) => http.post<unknown, ApiResult<void>>(`${base(hostId)}/restore-operations/${id}/retry-audit`)
export const acknowledgeFileRestore = (hostId: number, id: string) => http.post<unknown, ApiResult<void>>(`${base(hostId)}/restore-operations/${id}/acknowledge`)
export const deleteFileVersion = (hostId: number, id: string) => http.delete<unknown, ApiResult<void>>(`${base(hostId)}/${id}`)

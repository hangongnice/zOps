import { http, type ApiResult } from './http'

export type UploadPurpose = 'ATTACHMENT' | 'FILE_TRANSFER' | 'RELEASE'

export interface UploadInit {
  uploadId: string
  chunkSize: number
  totalChunks: number
  received: number[]
}

export interface UploadStatus {
  result?: UploadDone
  status: string
  received: number[]
  totalChunks: number
  chunkSize: number
  fileName: string
  fileSize: number
}

export interface UploadDone {
  packageId?: string
  attachmentId?: number
  parseStatus?: string
  pageCount?: number
  charCount?: number
  path?: string
}

export interface InitPayload {
  contentHash?: string
  fileName: string
  fileSize: number
  purpose: UploadPurpose
  targetHostId?: number
  remotePath?: string
}

export const initUpload = (payload: InitPayload) =>
  http.post<never, ApiResult<UploadInit>>('/upload/init', payload)

export const putChunk = (uploadId: string, index: number, blob: Blob, signal?: AbortSignal) =>
  http.put<never, ApiResult<void>>(`/upload/${uploadId}/chunk/${index}`, blob, {
    headers: { 'Content-Type': 'application/octet-stream' },
    signal,
    // 8MB 分片在慢速上行下需要远长于默认 15 秒
    timeout: 180_000,
  })

export const getUpload = (uploadId: string) =>
  http.get<never, ApiResult<UploadStatus>>(`/upload/${uploadId}`)

export const completeUpload = (uploadId: string) =>
  http.post<never, ApiResult<UploadDone>>(`/upload/${uploadId}/complete`, null, {
    // 合并 + 解析大文档可能超过默认超时
    timeout: 3_600_000,
  })

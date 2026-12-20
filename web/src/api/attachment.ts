import { http, type ApiResult } from './http'
export interface AttachmentInfo {
  id: number; fileName: string; size: number; parseStatus: string
  pageCount: number; charCount: number; bound?: boolean
}
export interface AttachmentPage { items: AttachmentInfo[]; total: number; usedBytes: number; quotaBytes: number }
export const getAttachment = (id: number) => http.get<never, ApiResult<AttachmentInfo>>(`/attachments/${id}`)
export const listAttachments = (page = 0) => http.get<never, ApiResult<AttachmentPage>>('/attachments', { params: { page } })
export const deleteAttachment = (id: number) => http.delete<never, ApiResult<void>>(`/attachments/${id}`, { timeout: 60_000 })
export const retryAttachment = (id: number) => http.post<never, ApiResult<void>>(`/attachments/${id}/retry`)

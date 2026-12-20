import { http, unwrapResult, type ApiResult } from './http'
export interface WebsiteTemplate { id: number; name: string; remark: string; html: string | null; updatedAt: string }
export interface TemplateForm { name: string; remark: string; html: string }
const base = '/website-templates'
export const listWebsiteTemplates = () => unwrapResult(http.get<never, ApiResult<WebsiteTemplate[]>>(base))
export const getWebsiteTemplate = (id: number) => unwrapResult(http.get<never, ApiResult<WebsiteTemplate>>(`${base}/${id}`))
export const saveWebsiteTemplate = (id: number | null, form: TemplateForm) => unwrapResult(id === null
  ? http.post<never, ApiResult<void>>(base, form) : http.put<never, ApiResult<void>>(`${base}/${id}`, form))
export const deleteWebsiteTemplate = (id: number) => unwrapResult(http.delete<never, ApiResult<void>>(`${base}/${id}`))

import { http, type ApiResult } from './http'

/** 脚本库条目。只存文本；执行走单独接口，且同样受只读护栏约束。 */
export interface ScriptItem {
  teamId?: number | null
  canEdit?: boolean
  canShare?: boolean
  id: number
  name: string
  description: string | null
  groupName: string | null
  /** 全平台共享的系统内置脚本 */
  isSystem: boolean
  script: string
  createdBy: string | null
  createdAt: string | null
  updatedAt: string | null
}

export interface ScriptForm {
  teamId?: number | null
  visibility?: "PRIVATE" | "TEAM"
  name: string
  description: string
  groupName: string
  script: string
}

export interface ScriptRunResult {
  success: boolean
  exitCode: number | null
  stdout: string
  stderr: string
  durationMs: number
  runAt: string
  error?: string
}

export interface ScriptImportResult {
  imported: number
  skipped: string[]
}

export const listScripts = () =>
  http.get<never, ApiResult<ScriptItem[]>>('/scripts', { timeout: 30000 })

export const getScript = (id: number) =>
  http.get<never, ApiResult<ScriptItem>>(`/scripts/${id}`)

export const createScript = (body: ScriptForm) =>
  http.post<never, ApiResult<ScriptItem>>('/scripts', body, { timeout: 30000 })

export const updateScript = (id: number, body: ScriptForm) =>
  http.put<never, ApiResult<ScriptItem>>(`/scripts/${id}`, body, { timeout: 30000 })

export const deleteScript = (id: number) =>
  http.delete<never, ApiResult<string>>(`/scripts/${id}`, { timeout: 30000 })

export const restoreBuiltinScripts = () =>
  http.post<never, ApiResult<number>>('/scripts/builtins/restore', null, { timeout: 30000 })

/** 复制一份给自己；内置脚本也能克隆。 */
export const cloneScript = (id: number) =>
  http.post<never, ApiResult<ScriptItem>>(`/scripts/${id}/clone`, null, { timeout: 30000 })

/** 在指定主机上执行脚本。命令必须能通过只读护栏。 */
export const runScript = (hostId: number, id: number) =>
  http.post<never, ApiResult<ScriptRunResult>>(`/hosts/${hostId}/scripts/${id}/run`, null, {
    timeout: 60000,
  })

/** 导入脚本包；同名会被跳过。 */
export const importScripts = (items: ScriptForm[]) =>
  http.post<never, ApiResult<ScriptImportResult>>('/scripts/import', items, { timeout: 60000 })

import { http, type ApiResult } from './http'

export interface Workspace {
  id: number
  name: string
}

/** 当前账号的工作区列表（只包含自己的）。 */
export const listWorkspaces = () =>
  http.get<never, ApiResult<Workspace[]>>('/workspaces')

export const createWorkspace = (name: string) =>
  http.post<never, ApiResult<Workspace>>('/workspaces', { name })

export const renameWorkspace = (id: number, name: string) =>
  http.put<never, ApiResult<Workspace>>(`/workspaces/${id}`, { name })

/** 删除工作区不会删会话，里面的会话会回到「未分组」。 */
export const deleteWorkspace = (id: number) =>
  http.delete<never, ApiResult<{ id: number }>>(`/workspaces/${id}`)

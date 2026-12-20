import { http, type ApiResult } from './http'

export interface HostGroupHost {
  id: number
  name: string
  host: string
  port: number
}

export type HostGroupType = 'GROUP' | 'CLUSTER'

export interface HostGroup {
  id: number
  name: string
  description: string
  type: HostGroupType
  hosts: HostGroupHost[]
  hostIds: number[]
  createdAt: string
  updatedAt: string
}

export interface HostGroupForm {
  name: string
  description: string
  type: HostGroupType
  hostIds: number[]
}

export const listHostGroups = () =>
  http.get<never, ApiResult<HostGroup[]>>('/host-groups')

export const createHostGroup = (body: HostGroupForm) =>
  http.post<never, ApiResult<HostGroup>>('/host-groups', body)

export const updateHostGroup = (id: number, body: HostGroupForm) =>
  http.put<never, ApiResult<HostGroup>>(`/host-groups/${id}`, body)

export const deleteHostGroup = (id: number) =>
  http.delete<never, ApiResult<void>>(`/host-groups/${id}`)

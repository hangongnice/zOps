import type { EntityId } from '@/utils/entityId'
import { http, type ApiResult } from './http'

export interface Task { kind: string; refId: EntityId; teamId: number | null; teamName: string; label: string; createdAt: string }
export interface Post { id: EntityId; title: string; content: string; requiredAck: boolean; confirmed: boolean; revoked: boolean; createdAt: string }
export interface Receipt { name: string; active: boolean; openedAt?: string; confirmedAt?: string }
export interface Draft { title: string; content: string; requiredAck: boolean; recipients: number[] | null; requestId: string }
const path = (team:number) => '/teams/'+team+'/announcements'
export const tasks = (teamId?:number,kind?:string,cursor?:string) =>
  http.get<never,ApiResult<{items:Task[];total:number;nextCursor?:string}>>('/notifications/tasks',{params:{teamId,kind,cursor}})
export const publish = (team:number,draft:Draft) =>
  http.post<never,ApiResult<{sent:number}>>(path(team),draft)
export const managed = (team:number,beforeId?:EntityId) =>
  http.get<never,ApiResult<Post[]>>(path(team),{params:{beforeId}})
export const receipts = (team:number,id:EntityId) =>
  http.get<never,ApiResult<Receipt[]>>(path(team)+'/'+id+'/receipts')
export const respond = (team:number,id:EntityId,action:'open'|'confirm') =>
  http.post<never,ApiResult<Post>>(path(team)+'/'+id+'/'+action,{})
export const revoke = (team:number,id:EntityId) =>
  http.post<never,ApiResult<void>>(path(team)+'/'+id+'/revoke',{})

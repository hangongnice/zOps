import type { EntityId } from '@/utils/entityId'
import { http, type ApiResult } from './http'

export type WorkPanel = 'alerts' | 'changes' | 'knowledge'
export interface ChangeCard {
  id:number; title:string; hostId:number; hostName:string; alertId:number | null
  ownerId:number | null; ownerName:string | null; state:'OPEN'|'CLOSED'; revision:number; updatedAt:string
}
export interface Incident {
  id:number; hostId:number; hostName:string; rule:string; priority:string; status:string; lastAt:string
}
export interface WorkBoard {
  role:'ADMIN'|'OPERATOR'|'READONLY'
  me:number
  people:Array<{id:number;username:string;nickname:string}>
  changes:ChangeCard[]
  alerts:Incident[]
}
export interface ChangeDetail {
  change:ChangeCard
  steps:Array<{kind:string;at:string;actor:string|null;note:string|null;refId:number|null;auditId:number|null}>
  alertStatus:string|null
}
export type ChangeAction='CLAIM'|'ASSIGN'|'RELEASE'|'NOTE'|'CLOSE'|'REOPEN'|'HANDOFF'
export interface ProposalDraft {
  changeId:EntityId|null; previousId:number|null; symptom:string; rootCause:string; verification:string
}
export interface Proposal extends ProposalDraft {
  id:number; revision:number; authorId:number; author:string
  state:'PENDING'|'RETURNED'|'PUBLISHED'|'WITHDRAWN'
  reviewer:string|null;reviewNote:string|null;memoryId:number|null;createdAt:string;reviewedAt:string|null
}
export type Decision='WITHDRAW'|'RETURN'|'PUBLISH'
const base=(team:EntityId)=>'/teams/'+team+'/work'
export const getBoard=(team:EntityId)=>http.get<never,ApiResult<WorkBoard>>(base(team))
export const openChange=(team:EntityId,body:{hostId:number;alertId?:number;title?:string;plan?:string})=>
  http.post<never,ApiResult<ChangeCard>>(base(team)+'/changes',body)
export const getChange=(team:EntityId,id:EntityId)=>http.get<never,ApiResult<ChangeDetail>>(base(team)+'/changes/'+id)
export const updateChange=(team:EntityId,card:ChangeCard,kind:ChangeAction,note?:string,targetId?:number)=>
  http.post<never,ApiResult<ChangeCard>>(base(team)+'/changes/'+card.id+'/actions',{kind,revision:card.revision,note,targetId})
export const listProposals=(team:EntityId)=>http.get<never,ApiResult<Proposal[]>>(base(team)+'/proposals')
export const submitProposal=(team:EntityId,draft:ProposalDraft)=>http.post<never,ApiResult<Proposal>>(base(team)+'/proposals',draft)
export const decideProposal=(team:EntityId,id:number,action:Decision,note?:string)=>
  http.post<never,ApiResult<Proposal>>(base(team)+'/proposals/'+id+'/decision',{action,note})
export const workTarget=(panel:WorkPanel,id?:EntityId,extra:Record<string,string>={})=>
  ({name:'team-overview',query:{panel,change:id ? String(id):undefined,...extra}})
export function workTime(at?:string|null) {
  if(!at) return '—'
  return new Date(at).toLocaleString('zh-CN',{month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit'})
}

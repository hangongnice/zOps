import type { EntityId } from '@/utils/entityId'
import type { RouteLocationRaw } from 'vue-router'
import { workspaceBase, workspaceKey } from './workspace'

type Target =
  | { k8sCase: true; hostId?: never; groupId?: never; allHosts?: never }
  | { scriptOnly: true; hostId?: never; groupId?: never; allHosts?: never }
  | { hostId: number; groupId?: never; allHosts?: never }
  | { groupId: number; hostIds: number[]; hostId?: never; allHosts?: never }
  | { allHosts: true; hostId?: never; groupId?: never }
export interface SqlContext { instanceId: number; hostId: number; database: string; engine: 'mysql' | 'postgres' }
export interface DiskSource { kind: 'disk'; hostId: number; device: string }
export interface WebsiteSource { kind: 'website'; hostId: number }
export interface K8sCaseSource { kind: 'k8s'; clusterId: number; caseId: number; namespace: string; name: string; uid: string }
export type MaterialSource = { kind: 'logs' } | { kind: 'script' } | ({ kind: 'sql' } & SqlContext) | DiskSource | WebsiteSource | K8sCaseSource
interface ResourceRequest { target: Target; prompt: string; start: boolean; materialSource?: MaterialSource }
let nextId = 0
const authenticatedActor = () => JSON.stringify([
  localStorage.getItem(workspaceKey('aiops.username')),
  workspaceBase,
  localStorage.getItem(workspaceKey('aiops.authGen')),
])
const handoffKey = () => globalThis.crypto?.randomUUID?.() ?? Date.now().toString(36) + '-' + String(++nextId)
// 每类交接只保留最新一份。错误链接不能消耗它，匹配后无论身份是否有效均销毁。
function handoff<T>() {
  let current: { id: string; owner: string; value: T } | null = null
  return {
    put(value: T, id = handoffKey()) {
      current = { id, owner: authenticatedActor(), value }
      return id
    },
    read(id: unknown, consume = true): T | null {
      if (!current || current.id !== id) return null
      const { owner, value } = current
      if (consume) current = null
      return owner === authenticatedActor() ? value : null
    },
    clear() { current = null },
  }
}
const chats = handoff<ResourceRequest>()
const scripts = handoff<{team:string|null; text:string}>()
const scriptTeam = () => localStorage.getItem(workspaceKey('aiops.activeTeamId'))
const queries = handoff<{context: SqlContext; text: string}>()
const reviews = handoff<string>()
const knowledge = handoff<{ teamId: EntityId; symptom: string }>()
// 巡检摘要仅在当前登录上下文中短暂保留，路由不带正文，组长确认后才写入。
export function teamKnowledgeDraft(teamId: EntityId, symptom: string): RouteLocationRaw {
  return { name: 'memory', query: { fromInspection: knowledge.put({ teamId, symptom }) } }
}
export function teamContributionDraft(teamId: EntityId, symptom: string): RouteLocationRaw {
  return { name: 'team-overview', query: {panel:'knowledge', draft:knowledge.put({teamId,symptom})} }
}
export function takeTeamKnowledgeDraft(id: unknown, teamId: EntityId) {
  const draft = knowledge.read(id, false)
  return draft?.teamId === teamId ? knowledge.read(id)!.symptom : null
}
export interface ReleaseDraft {
  hostId: number; projectId: string; targetId: string; packageId: string
  runId?: string; date: string; timed: boolean; recovery: boolean
}
const releases = handoff<ReleaseDraft>()

export function releaseChat(draft: ReleaseDraft, prompt: string): RouteLocationRaw {
  const id = chats.put({ target: { hostId: draft.hostId }, prompt, start: false })
  releases.put({ ...draft }, id)
  return { name: 'diagnose', query: { resource: id } }
}

export function releaseDraftFor(key: unknown, consume = false): ReleaseDraft | null {
  return releases.read(key, consume)
}

/** 活动仅来自当前页面的一次点击；刷新或复制 URL 不会重新发送或执行。 */
export function k8sCaseChat(source: Omit<K8sCaseSource, 'kind'>): RouteLocationRaw {
  const { clusterId, caseId, namespace, name, uid } = source
  return resourceChat({ k8sCase: true }, '请结合本次排查的证据，说明故障可能的原因、判断依据和下一步检查。', false,
    { kind: 'k8s', clusterId, caseId, namespace, name, uid })
}

export function resourceChat(target: Target, prompt: string, start = false, context?: SqlContext | DiskSource | WebsiteSource | K8sCaseSource, materialOnly = false): RouteLocationRaw {
  let materialSource: MaterialSource | undefined
  if ('scriptOnly' in target) materialSource = {kind:'script'}
  else if (context) materialSource = 'kind' in context ? { ...context } : { kind:'sql', ...context }
  else if (materialOnly) materialSource = {kind:'logs'}
  const id = chats.put({ target, prompt, start: materialSource ? false : start, materialSource })
  return { name: 'diagnose', query: { resource: id } }
}
export const takeResourceChat = (id: unknown) => chats.read(id)

export function faultReviewDraft(text: string): RouteLocationRaw {
  return { name: 'diagnose', query: { new: '1', mode: 'DIAGNOSE', review: reviews.put(text) } }
}
export const takeFaultReviewDraft = (id: unknown) => reviews.read(id)

export function clearDiagnoseHandoffs() {
  for (const slot of [chats, reviews, knowledge, releases, scripts, queries]) slot.clear()
}

export function libraryDraft(text: string): RouteLocationRaw {
  return { name: 'script-library', query: { draft: scripts.put({team:scriptTeam(),text}) } }
}
export const takeLibraryDraft = (id: unknown) => scripts.read(id, false)?.team === scriptTeam() ? scripts.read(id)!.text : null

export function queryDraft(context: SqlContext, text: string): RouteLocationRaw {
  return { name: 'databases', query: { draft: queries.put({context: { ...context }, text}) } }
}
export const takeQueryDraft = (id: unknown) => queries.read(id)

export function restoreMaterialSource(events: Array<{type: string; data: Record<string, unknown>}> | undefined, hostId: number | null | undefined): MaterialSource | null {
  const data = events?.find(e => e.type === 'MaterialSource')?.data
  if (data?.kind === 'script' && data.hostId == null && hostId == null) return {kind:'script'}
  if (data?.kind === 'k8s' && hostId == null && data.hostId == null && typeof data.clusterId === 'number' && data.clusterId > 0 && Number.isSafeInteger(data.clusterId)
      && typeof data.caseId === 'number' && data.caseId > 0 && Number.isSafeInteger(data.caseId)
      && typeof data.namespace === 'string' && typeof data.name === 'string' && typeof data.uid === 'string') {
    return { kind:'k8s', clusterId:data.clusterId, caseId:data.caseId, namespace:data.namespace, name:data.name, uid:data.uid }
  }
  if (!data || !hostId || data.hostId !== hostId) return null
  if (data.kind === 'website') return {kind:'website', hostId}
  if (data.kind === 'logs') return {kind:'logs'}
  if (data.kind === 'disk') return isDiskDeviceName(data.device) ? { kind:'disk', hostId, device:data.device } : null
  if (data.kind !== 'sql' || typeof data.instanceId !== 'number' || !Number.isSafeInteger(data.instanceId) || data.instanceId <= 0
    || typeof data.database !== 'string' || !data.database || (data.engine !== 'mysql' && data.engine !== 'postgres')) return null
  return {kind:'sql', hostId, instanceId:data.instanceId, database:data.database, engine:data.engine}
}

/** lsblk 设备名只用于定位当前清单的一行。 */
export function isDiskDeviceName(value: unknown): value is string {
  return typeof value === 'string' && /^[A-Za-z0-9][A-Za-z0-9_.!:+-]{0,254}$/.test(value)
}

import type { EntityId } from '@/utils/entityId'
import type { KubeObject, Metadata, WorkloadKind } from '@/api/k8s'
import type { Host } from '@/api/host'

export function hostChoice(h: Host, currentTeam?: EntityId | null) {
  const address = h.port ? `${h.host}:${h.port}` : h.host
  const label = `${h.name} · ${address}`
  if (currentTeam === undefined) return label
  const owner = h.teamId == null ? '个人' : h.teamId === currentTeam ? '当前团队' : `团队 #${h.teamId}`
  return `${label} · ${owner}`
}

export const typeNames: Record<WorkloadKind, string> = {
  deployments: 'Deployment',
  statefulsets: 'StatefulSet',
  daemonsets: 'DaemonSet',
}
export interface Workload {
  kind: WorkloadKind
  object: KubeObject
}
export function counts(w: Workload) {
  const { spec, status } = w.object
  if (w.kind === 'daemonsets') return [status?.numberReady ?? 0, status?.desiredNumberScheduled ?? 0] as const
  return [status?.readyReplicas ?? 0, spec?.replicas ?? 1] as const
}
export const condition = (r: KubeObject, type: string) => r.status?.conditions?.find((c) => c.type === type)?.status
export const owner = (m: Metadata) => m.ownerReferences?.find((o) => o.controller === true)
export function podsFor(w: Workload, sets: KubeObject[], pods: KubeObject[]) {
  const owners = new Set([w.object.metadata.uid])
  if (w.kind === 'deployments')
    for (const r of sets) if (owner(r.metadata)?.uid === w.object.metadata.uid) owners.add(r.metadata.uid)
  return pods
    .filter((p) => owners.has(owner(p.metadata)?.uid ?? ''))
    .sort((a, b) => Number(condition(a, 'Ready') === 'True') - Number(condition(b, 'Ready') === 'True'))
}
const serviceLabel = (s: KubeObject) => s.metadata.labels?.['kubernetes.io/service-name']

// 同一命名空间里，同名重建的服务可能留下旧切片。无控制器的切片只按名称匹配。
export function readyCounts(slices: KubeObject[]) {
  const byName = new Map<string, Map<string | undefined, number>>()
  for (const slice of slices) {
    const name = serviceLabel(slice)
    if (name === undefined) continue
    const uid = owner(slice.metadata)?.uid
    const counts = byName.get(name) ?? new Map<string | undefined, number>()
    let ready = counts.get(uid) ?? 0
    for (const e of slice.endpoints ?? []) if (e.conditions?.ready !== false) ready++
    counts.set(uid, ready)
    byName.set(name, counts)
  }
  return ({ metadata }: KubeObject) => {
    const counts = byName.get(metadata.name)
    return (counts?.get(undefined) ?? 0) + (counts?.get(metadata.uid) ?? 0)
  }
}

export function sliceEndpoints(service: KubeObject, slices: KubeObject[]) {
  return slices
    .filter(
      (s) =>
        serviceLabel(s) === service.metadata.name &&
        (!owner(s.metadata) || owner(s.metadata)?.uid === service.metadata.uid),
    )
    .flatMap((s) => (s.endpoints ?? []).map((e) => ({ ...e, ports: s.ports ?? [], slice: s.metadata.name })))
}
export function dateLabel(s?: string | null) {
  if (!s) return '—'
  const n = Date.parse(s)
  return Number.isFinite(n) ? new Date(n).toLocaleString('zh-CN', { hour12: false }) : s
}

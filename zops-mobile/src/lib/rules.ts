import { priorityOf } from './alertPriority.ts'
import type { AlertItem, HostSummary, TeamApproval } from './models.ts'
import type { EntityId } from './entityId.ts'

export function endpoint(server: string, prefix: string) {
  if (!/^https?:\/\/[^/?#\\\s]+\/?$/i.test(server.trim())) throw Error('请填写完整的服务地址，路径请单独填写')
  const u = new URL(server.trim())
  if (u.username || u.password || !u.hostname) throw Error('服务地址不能包含账号或密码')
  const path = prefix.trim().replace(/\/$/, '')
  if (path && !/^(\/[a-zA-Z0-9_-]+)+$/.test(path)) throw Error('路径格式无效，例如 /team-edition')
  return u.origin + path
}
export function byRisk(a: AlertItem, b: AlertItem) {
  return (
    priorityOf(a).localeCompare(priorityOf(b)) ||
    Number(a.status !== 'open') - Number(b.status !== 'open') ||
    Date.parse(b.lastAt) - Date.parse(a.lastAt) ||
    String(a.id).localeCompare(String(b.id))
  )
}
export const same = (a: unknown, b: unknown) => a != null && b != null && String(a) === String(b)
export const statusLabel = (h: HostSummary) =>
  h.status === 'online'
    ? h.stale
      ? '在线 · 过期'
      : '在线'
    : h.status === 'offline'
      ? '离线'
      : h.stale
        ? '过期'
        : '未知'
export const reachable = (h: HostSummary) => h.status === 'online' && !h.stale
export function mayReview(item: TeamApproval, user: EntityId, team: EntityId, role?: string | null) {
  return (
    same(item.teamId, team) &&
    role === 'ADMIN' &&
    !same(item.applicantId, user) &&
    item.status === 'PENDING' &&
    (!item.expiresAt || Date.parse(item.expiresAt) > Date.now())
  )
}
export const percent = (n: number | null | undefined) =>
  n == null || !Number.isFinite(n) ? '—' : +n.toFixed(1) + '%'
// 与页面上的百分比使用相同精度。告警状态和严重级别仍取自服务端。
export function thresholdGap({metric, value, threshold}: AlertItem) {
  if (!['cpu', 'mem', 'disk'].includes(metric) || value == null || threshold == null ||
    !Number.isFinite(value) || !Number.isFinite(threshold)) return ''
  const delta = +(Number(value.toFixed(1)) - Number(threshold.toFixed(1))).toFixed(1)
  return delta ? (delta > 0 ? '高于' : '低于') + '阈值 ' + Math.abs(delta) + ' 个百分点' : ''
}
export function measure(a: AlertItem, n: number | null) {
  return n == null
    ? '—'
    : a.metric === 'load1'
      ? n.toFixed(2)
      : String(a.metric) === 'ssh_failures'
        ? Math.round(n) + ' 次'
        : percent(n)
}
export const metricName = (m: string) =>
  (
    ({ cpu: 'CPU', mem: '内存', disk: '磁盘', load1: '系统负载', ssh_failures: 'SSH 探测失败' }) as Record<
      string,
      string
    >
  )[m] ?? m
let dateTime: Intl.DateTimeFormat | undefined
export function when(s?: string | null) {
  const time = s ? Date.parse(s) : NaN
  if (!Number.isFinite(time)) return '—'
  dateTime ??= new Intl.DateTimeFormat('zh-CN', {
    month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false
  })
  return dateTime.format(time)
}
if (typeof document !== 'undefined') {
  document.addEventListener('visibilitychange', () => { dateTime = undefined })
}

export function lines(points: { time: number; value: number | null }[], start: number, end: number, gapLimit?: number) {
  const timed = points.filter((p) => p.time >= start && p.time <= end).sort((a, b) => a.time - b.time)
  const steps = timed
    .slice(1)
    .map((p, i) => p.time - timed[i].time)
    .filter((n) => n > 0)
    .sort((a, b) => a - b)
  const gap = gapLimit ?? Math.min((end - start) / 6, (steps[Math.floor(steps.length / 2)] || 60000) * 3)
  let last = -Infinity
  const paths: string[][] = []
  for (const p of timed) {
    if (p.value == null || !Number.isFinite(p.value)) {
      last = -Infinity
      continue
    }
    if (p.time - last > gap) paths.push([])
    paths
      .at(-1)!
      .push(
        (((p.time - start) * 300) / (end - start)).toFixed(2) +
          ',' +
          (98 - Math.max(0, Math.min(p.value, 100)) * 0.94).toFixed(2)
      )
    last = p.time
  }
  return paths.map((p) => p.join(' '))
}

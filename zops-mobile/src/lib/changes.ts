import type { EntityId } from './entityId.ts'
import type { Host } from './models.ts'
import { same } from './rules.ts'

export interface HostDraft {
  name: string
  host: string
  port: number | string
  username: string
  authType: 'PASSWORD' | 'PRIVATE_KEY'
  password: string
  privateKey: string
  passphrase: string
  clearPassphrase: boolean
  teamId: EntityId | null
  env: string
  room: string
  owner: string
  tags: string
  note: string
}
export function draft(h?: Host): HostDraft {
  return {
    name: h?.name || '',
    host: h?.host || '',
    port: h?.port ?? 22,
    username: h?.username || '',
    authType: h?.authType || 'PASSWORD',
    password: '',
    privateKey: '',
    passphrase: '',
    clearPassphrase: false,
    teamId: h?.teamId ?? null,
    env: h?.env || '',
    room: h?.room || '',
    owner: h?.owner || '',
    tags: h?.tags || '',
    note: h?.note || ''
  }
}
export function hostBody(d: HostDraft, original?: Host) {
  const host = d.host.trim(),
    name = d.name.trim(),
    username = d.username.trim(),
    port = Number(d.port)
  if (!name || !username || !host || /[\s/@\\?#]/.test(host) || host.includes('://'))
    throw Error('请填写名称、主机地址和 SSH 用户，地址不含协议、路径和空格')
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw Error('端口必须为 1 至 65535 的整数')
  if (original && !original.canManage) throw Error('无权修改这台主机')
  const changed =
    !!original && (original.host !== host || original.port !== port || original.username !== username)
  const needsCredential = !original || changed || d.authType !== (original.authType || 'PASSWORD')
  const body = {
    name,
    host,
    port,
    username,
    authType: d.authType,
    env: d.env,
    room: d.room,
    owner: d.owner,
    tags: d.tags,
    note: d.note,
    teamId: original ? original.teamId : d.teamId,
    specCpu: original?.specCpu ?? null,
    specMemMb: original?.specMemMb ?? null,
    specDiskGb: original?.specDiskGb ?? null,
    expireAt: original?.expireAt ?? null
  }
  if (d.authType === 'PASSWORD') {
    if (needsCredential && !d.password.trim())
      throw Error(changed ? '连接目标已变更，请重新输入密码' : '请输入 SSH 密码')
    return d.password.trim() ? { ...body, password: d.password } : body
  }
  if (needsCredential && !d.privateKey.trim()) throw Error('请填写目标主机的 SSH 私钥')
  if (d.clearPassphrase && d.passphrase) throw Error('请勿同时填写和清除口令')
  return {
    ...body,
    ...(d.privateKey.trim() ? { privateKey: d.privateKey } : {}),
    ...(d.passphrase ? { passphrase: d.passphrase } : {}),
    ...(d.clearPassphrase ? { clearPassphrase: true } : {})
  }
}
export function checkHost(before: Host, after: Host) {
  if (
    !same(before.id, after.id) ||
    !after.canManage ||
    before.updatedAt !== after.updatedAt ||
    JSON.stringify(draft(before)) !== JSON.stringify(draft(after))
  )
    throw Error('主机资料或管理权限已变化，请返回后重新打开核对')
}
export const actions = { start: '启动', stop: '停止', pause: '暂停', unpause: '恢复', restart: '重启' }
export type Control = keyof typeof actions
export function controls(state: string): Control[] {
  if (state === 'running') return ['restart', 'pause', 'stop']
  if (state === 'paused') return ['unpause']
  if (state === 'exited' || state === 'created') return ['start']
  return []
}
export interface Plan {
  id: EntityId
  name: string
  hostIds: string
  focus: string
  cronExpr: string
  enabled: number
  mailNotify: number
  createdBy: string
  lastRunAt?: string
  nextPlannedAt?: string
}
export function planBody(
  p: Pick<Plan, 'name' | 'hostIds' | 'focus' | 'cronExpr' | 'enabled' | 'mailNotify'>
) {
  const name = p.name.trim(),
    focus = p.focus.trim(),
    cronExpr = p.cronExpr.trim().replace(/\s+/g, ' ')
  if (!name || !focus) throw Error('请填写策略名称与巡检关注点')
  if (!/^[1-9]\d*(,[1-9]\d*)*$/.test(p.hostIds)) throw Error('请至少选择一台有效主机')
  if (![5, 6].includes(cronExpr.split(' ').length)) throw Error('请使用五段或六段 Cron 表达式')
  return {
    name,
    focus,
    cronExpr,
    hostIds: p.hostIds,
    enabled: p.enabled ? 1 : 0,
    mailNotify: p.mailNotify ? 1 : 0
  }
}
export type LockTarget = 'HOST' | 'INSPECTION' | 'GROUP' | 'SCHEDULE'
interface LockClient {
  get<T>(path: string): Promise<T>
  post<T>(path: string, data: unknown): Promise<T>
  remove(path: string, data: unknown): Promise<void>
}
export async function locked<T>(
  c: LockClient,
  enterprise: boolean,
  kind: LockTarget,
  id: EntityId,
  action: string,
  task: () => Promise<T>,
  warn: (s: string) => void
) {
  if (!enterprise) return task()
  const path = '/collaboration/locks',
    resource = { resourceType: kind, resourceId: id }
  // 同一账号加锁会续期，不能误释放另一台设备已持有的锁。
  const held = await c.get<{ username: string } | null>(path + '/' + kind + '/' + id)
  if (held) throw Error('资源由 ' + held.username + ' 占用，请稍后再试')
  const lock = await c.post<{ success: boolean }>(path, { ...resource, action })
  if (lock?.success !== true) throw Error('未取得协作锁，未提交操作')
  try {
    return await task()
  } finally {
    try {
      await c.remove(path, resource)
    } catch {
      warn('未能释放协作锁，请复核协作状态')
    }
  }
}

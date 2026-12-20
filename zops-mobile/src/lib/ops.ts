import type { ProcessItem, HostGroup, HostGroupForm, ScheduledTask } from './opsModels'
import { routeId } from './entityId.ts'

export function childPath(dir: string, name: string) {
  if (
    !dir.startsWith('/') ||
    dir.split('/').some((s) => s === '.' || s === '..') ||
    !name.trim() ||
    name !== name.trim() ||
    name === '.' ||
    name === '..' ||
    /[\\/\x00-\x1f\x7f]/.test(name)
  )
    throw Error('名称无效，请勿包含路径、控制符或首尾空格')
  return dir.replace(/\/$/, '') + '/' + name
}
export function taskBody(
  f: Pick<ScheduledTask, 'name' | 'hostId' | 'cronExpr' | 'groupName' | 'command' | 'enabled'>
) {
  const hostId = routeId(f.hostId),
    name = f.name.trim(),
    groupName = f.groupName?.trim() || '',
    command = f.command.trim()
  const cronExpr = f.cronExpr.trim().replace(/\s+/g, ' ')
  if (!name || !hostId || !command || name.length > 120 || command.length > 1000 || groupName.length > 64)
    throw Error('请检查名称、目标主机、分组和命令内容')
  if (![5, 6].includes(cronExpr.split(' ').length) || cronExpr.length > 64)
    throw Error('请填写五段或六段 Cron 表达式')
  return { name, hostId, groupName, command, cronExpr, enabled: f.enabled === 1 ? 1 : 0 }
}
export function sameTask(a: ScheduledTask, b?: ScheduledTask) {
  return (
    !!b &&
    String(a.id) === String(b.id) &&
    a.createdBy === b.createdBy &&
    JSON.stringify(taskBody(a)) === JSON.stringify(taskBody(b))
  )
}
export const runLabels = {
  RUNNING: '执行中',
  NOT_RUN: '未执行',
  SUCCESS: '执行成功',
  FAILED: '执行失败',
  UNKNOWN: '待核对'
}
export function validProcess(p: ProcessItem) {
  return (
    Number.isInteger(p.pid) &&
    p.pid > 1 &&
    p.pid <= 4194304 &&
    /^[0-9a-f-]{36}$/i.test(p.bootId || '') &&
    /^\d{1,20}$/.test(p.startTicks || '')
  )
}
export function verifyProcess(before: ProcessItem, after: ProcessItem | undefined) {
  if (
    !after ||
    !validProcess(before) ||
    before.pid !== after.pid ||
    before.bootId !== after.bootId ||
    before.startTicks !== after.startTicks ||
    before.command !== after.command ||
    before.user !== after.user
  )
    throw Error('进程已退出或身份变化，请刷新后重新确认')
}
export function groupBody(v: HostGroupForm) {
  const name = v.name.trim()
  if (!name || name.length > 64 || !['CLUSTER', 'GROUP'].includes(v.type)) throw Error('请确认分组名称和类型')
  const members = [...new Set(v.hostIds.map(String))]
  if (!members.length || members.some((id) => !routeId(id))) throw Error('请至少选择一台有效主机')
  return { name, type: v.type, description: v.description.trim(), hostIds: members }
}
export function sameGroup(a: HostGroup, b: HostGroup | undefined) {
  return (
    !!b &&
    String(a.id) === String(b.id) &&
    a.updatedAt === b.updatedAt &&
    a.name === b.name &&
    a.description === b.description &&
    a.type === b.type &&
    [...a.hostIds].sort().join() === [...b.hostIds].sort().join()
  )
}

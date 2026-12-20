import type { WebsiteCluster } from '@/api/websiteReleases'

export const websiteClusterStatuses: Record<string, string> = {
  REVIEW: '待复核', QUEUED: '已排队', DEPLOYING: '节点发布中', ACTIVATING: '入口切换中', LIVE: '已上线',
  WITHDRAWN: '已撤下', FAILED: '失败', UNKNOWN: '待核实', REJECTED: '已驳回', PENDING: '待执行',
  RUNNING: '执行中', SUCCESS: '原站验收通过', VERIFIED: '节点验收通过', WAITING: '等待中',
  ROLLED_BACK: '已回退并验收', ROLLBACK_ERR: '回退未确认', READY: '就绪', CANCELLED: '已取消', INTERRUPTED: '已中断', MISSED: '错过执行时间', UNCHANGED: '节点源站保留',
}

export function websiteEntry(site: WebsiteCluster) {
  const name = site.domain || site.gatewayAddress
  if (!name || !Number.isInteger(site.listenPort) || site.listenPort < 1 || site.listenPort > 65535 || /[^a-z0-9.:-]/i.test(name)) return ''
  try { return new URL(`http://${name.includes(':') ? '[' + name + ']' : name}:${site.listenPort}/`).href } catch { return '' }
}

export function websiteReleaseRoute(hostId: number, groupId?: number, projectId?: string) {
  return { name: 'releases', query: { tab: 'sites', host: String(hostId), groupId: groupId?.toString(), projectId } }
}

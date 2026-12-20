export const hostTools = [
  { key: 'processes', label: '进程管理', icon: 'cpu', hint: 'CPU 内存 PID' },
  { key: 'disks', label: '磁盘分区', icon: 'hard-drive', hint: '容量 文件系统 挂载点' },
  { key: 'logs', label: '系统日志', icon: 'scroll-text', hint: '登录 认证 SSH' },
  { key: 'ssh', label: 'SSH 状态', icon: 'key-round', hint: '登录用户 配置' },
  { key: 'firewall', label: '防火墙', icon: 'shield-check', hint: '规则 端口转发' }
]
export const resources = [
  { key: 'websites', label: '网站管理', icon: 'globe', hint: 'Nginx 域名 证书 日志' },
  { key: 'databases', label: '数据库', icon: 'database', hint: 'MySQL Redis 实例 连接数' },
  { key: 'vms', label: '虚拟机', icon: 'monitor', hint: '虚拟化 KVM libvirt 磁盘 网卡' },
  { key: 'releases', label: '发布记录', icon: 'rocket', hint: '版本 发布包 部署' }
]
export const toolGroups = [
  {
    title: '主机与系统',
    items: [
      { label: '打开终端', icon: 'square-terminal', url: '/hosts?pick=terminal', hint: 'SSH 远程连接' },
      { label: '文件浏览', icon: 'folder-open', url: '/hosts?pick=files', hint: '上传 下载' },
      { label: '资产分组', icon: 'folder-tree', url: '/groups', hint: '主机集群 成员' },
      ...hostTools.map((t) => ({ ...t, url: '/hosts?pick=' + t.key }))
    ]
  },
  {
    title: '应用与资源',
    items: [
      { label: '容器与日志', icon: 'boxes', url: '/hosts?pick=containers', hint: 'Docker' },
      { label: 'Kubernetes', icon: 'hexagon', url: '/kube', hint: 'K8s 集群 Pod 日志 工作负载' },
      ...resources.map((t) => ({ ...t, url: '/hosts?pick=' + t.key }))
    ]
  },
  {
    title: '自动化与审计',
    items: [
      { label: '脚本库', icon: 'file-code', url: '/scripts', hint: '执行 只读脚本' },
      { label: '定时任务', icon: 'clock-3', url: '/schedules', hint: 'Cron 计划 启停' },
      { label: '执行记录', icon: 'history', url: '/schedules/runs', hint: '历史 执行结果' },
      { label: '巡检记录', icon: 'clipboard-check', url: '/records?kind=inspect', hint: 'AI 结果' },
      { label: '巡检编排', icon: 'calendar-check', url: '/inspections', hint: 'AI 策略' },
      { label: '操作审计', icon: 'scroll-text', url: '/records', hint: '命令 日志' }
    ]
  }
]
export function matchingTools(q: string) {
  const text = q.trim().toLowerCase()
  return toolGroups
    .map((g) => ({
      ...g,
      items: g.items.filter((t) => (t.label + ' ' + t.hint + ' ' + g.title).toLowerCase().includes(text))
    }))
    .filter((g) => g.items.length)
}

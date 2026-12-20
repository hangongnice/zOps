/**
 * 状态词 → 中文文案 + 语义色调。
 *
 * <p>从 `PanelStatus.vue` 拆出来，因为有两类使用方：
 *   1. 组件渲染标签（`PanelStatus`）
 *   2. 只需要文案、不要标签的地方 —— 例如虚拟机页把状态拼进「让 AI 排查」的提问里，
 *      用户界面上看到的是「已关闭」，发给模型的也必须是「已关闭」，不能是 `shut off`。
 *
 * <p>放在 `.ts` 而不是组件里，是因为 `<script setup>` 不能含 ES 模块导出。
 */
export type StatusTone = 'success' | 'danger' | 'warning' | 'info' | 'neutral'

export type StatusInfo = {
  text: string
  tone: StatusTone
}

/**
 * 精确匹配表。键一律小写。
 *
 * <p>新增状态词加到这里，不要在页面里再写一张 `STATE_TEXT` ——
 * 同一种状态在三个页面出现三种颜色，就是这么来的。
 */
const EXACT: Record<string, StatusInfo> = {
  // 通用
  running: { text: '运行中', tone: 'success' },
  started: { text: '已启动', tone: 'success' },
  active: { text: '已启用', tone: 'success' },
  enable: { text: '已启用', tone: 'success' },
  enabled: { text: '已启用', tone: 'success' },
  online: { text: '在线', tone: 'success' },
  success: { text: '成功', tone: 'success' },
  ok: { text: '正常', tone: 'success' },
  healthy: { text: '健康', tone: 'success' },
  done: { text: '已完成', tone: 'success' },
  available: { text: '可用', tone: 'success' },
  locked: { text: '已锁定', tone: 'success' },

  stopped: { text: '已停止', tone: 'danger' },
  exited: { text: '已停止', tone: 'danger' },
  disable: { text: '已停用', tone: 'danger' },
  disabled: { text: '已停用', tone: 'danger' },
  offline: { text: '离线', tone: 'danger' },
  failed: { text: '失败', tone: 'danger' },
  error: { text: '异常', tone: 'danger' },
  dead: { text: '异常', tone: 'danger' },
  unhealthy: { text: '不健康', tone: 'danger' },
  blocked: { text: '已拦截', tone: 'danger' },
  rejected: { text: '已拒绝', tone: 'danger' },
  allowed: { text: '已放行', tone: 'success' },

  // libvirt 原始状态词（virsh dominfo / net-list / snapshot-list / pool-list）
  'shut off': { text: '已关闭', tone: 'danger' },
  pmsuspended: { text: '休眠', tone: 'warning' },
  'in shutdown': { text: '关机中', tone: 'warning' },
  shutdown: { text: '关机中', tone: 'warning' },
  inactive: { text: '未激活', tone: 'neutral' },
  crashed: { text: '已崩溃', tone: 'danger' },

  created: { text: '已创建', tone: 'info' },
  paused: { text: '已暂停', tone: 'warning' },
  pending: { text: '等待中', tone: 'warning' },
  waiting: { text: '等待中', tone: 'warning' },
  // 告警记录：open / ack / resolved 是后端原词
  open: { text: '待处理', tone: 'warning' },
  ack: { text: '已确认', tone: 'info' },
  resolved: { text: '已恢复', tone: 'success' },
  restarting: { text: '重启中', tone: 'warning' },
  starting: { text: '启动中', tone: 'warning' },
  // systemctl is-active 的过渡态：数据库服务启停期间会短暂出现
  activating: { text: '启动中', tone: 'warning' },
  deactivating: { text: '停止中', tone: 'warning' },
  reloading: { text: '重载中', tone: 'warning' },
  removing: { text: '删除中', tone: 'warning' },
  unknown: { text: '未知', tone: 'neutral' },
  unchecked: { text: '未探测', tone: 'neutral' },
  // 状态或指标已超出新鲜度窗口：值不能当成当前值用，用警告色区别于真正的离线
  stale: { text: '数据过期', tone: 'warning' },
  // 装好了但没在跑：不是故障，是「需要留意」，别用危险色吓人
  installed: { text: '已安装未运行', tone: 'warning' },
  // 配置项本身没坏，但取值放开了不该放开的口子
  risky: { text: '建议关闭', tone: 'warning' },
  none: { text: '未设置', tone: 'neutral' },
}

/** 前缀匹配表：从长到短排，先命中先用。`exited(0)`、`Up 3 hours` 这类靠它命中。 */
const PREFIX: Array<[string, StatusInfo]> = [
  ['up ', { text: '运行中', tone: 'success' }],
  ['exited', { text: '已停止', tone: 'danger' }],
  ['dead', { text: '异常', tone: 'danger' }],
  ['created', { text: '已创建', tone: 'info' }],
  ['restarting', { text: '重启中', tone: 'warning' }],
  ['paused', { text: '已暂停', tone: 'warning' }],
]

/**
 * 把一个原始状态词解析成中文文案与色调。
 *
 * <p>认不出的状态原样返回、色调中性 —— 猜错颜色比不给颜色更容易误判。
 */
export function resolveStatus(status: string | null | undefined): StatusInfo {
  const key = (status || '').trim().toLowerCase()
  if (!key) return { text: '—', tone: 'neutral' }
  if (EXACT[key]) return EXACT[key]
  for (const [prefix, info] of PREFIX) {
    if (key.startsWith(prefix)) return info
  }
  return { text: String(status), tone: 'neutral' }
}

/** 只要中文文案时的快捷方式（例如拼进发给模型的提问里）。 */
export function statusText(status: string | null | undefined): string {
  return resolveStatus(status).text
}

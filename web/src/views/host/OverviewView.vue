<script setup lang="ts">
import '@/styles/pages/advanced-overview.css'
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import RIcon from '@/ridge/RIcon.vue'
defineEmits<{back:[]}>()
const gaugeIcons = {load:'activity',cpu:'cpu',mem:'memory-stick',disk:'hard-drive'}
import { fmtRelative } from '@/utils/format'
import { toErrorText } from '@/api/http'
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { listHosts, type Host } from '@/api/host'
import { listSessions, type AgentSession } from '@/api/agent'
import { getMonitorSummary, type HostSummary, type MonitorSummary } from '@/api/monitor'
import { getHostMetrics, type MetricPoint } from '@/api/metric'
import { useMetricChart, type ChartSeries } from '@/composables/useMetricChart'
import { listLatestRuns, type InspectionRun } from '@/api/inspection'
import { resourceChat } from '@/utils/resourceChat'
import { lastHost, rememberHost } from '@/utils/hostPreference'
import LoadNotice from '@/components/LoadNotice.vue'
import NavIcon from '@/components/NavIcon.vue'
import HostStatusPopover from '@/components/HostStatusPopover.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import { pendingInspections } from '@/utils/inspectionState'
import { useEdition } from '@/composables/useEdition'

const router = useRouter()
const { enterprise } = useEdition()
const ALL_HOSTS = 'all' as const

const hosts = ref<Host[]>([])
const sessions = ref<AgentSession[]>([])
const allSessions = ref<AgentSession[]>([])
const sessionTotal = ref(0)
const sessionsReady = ref(false)
const sessionsError = ref('')
const loading = ref(true)
const loadError = ref('')
const hasSnapshot = ref(false)
const updatedAt = ref('')
/** 摘要与曲线各自记录最后一次成功的时间：失败时保留旧数据，但不能把时间改成"刚刚"。 */
const summaryUpdatedAt = ref('')
const chartUpdatedAt = ref('')
const chartError = ref(false)
type HealthTone = 'ok' | 'warn' | 'danger' | 'muted'
const statusError = ref(false)

const roundTotal = computed(() =>
  allSessions.value.reduce((n, s) => n + (s.roundCount || 0), 0),
)

/** 顶部状态带主按钮：先运维、再 AI —— 没主机先接入，有待办先处理，其余走例行巡检。 */
const primaryLabel = computed(() => {
  if (!hosts.value.length) return '添加主机'
  if (summary.value?.openAlerts) return '打开告警中心'
  if (todoCount.value > 0) return '查看异常巡检'
  return '计划任务'
})

function primaryAction() {
  if (!hosts.value.length) {
    router.push({ name: 'hosts' })
    return
  }
  if (summary.value?.openAlerts) { router.push({ name: 'alerts' }); return }
  if (abnormalItems.value[0]) { openInspection(abnormalItems.value[0]); return }
  router.push({ name: 'schedules' })
}

function openInspection(run: InspectionRun) {
  router.push(run.sessionId
    ? { name: 'diagnose', query: { session: String(run.sessionId) } }
    : { name: 'schedules' })
}

async function loadAll() {
  loading.value = true
  void loadRecent()
  try {
    const h = await listHosts()
    if (h.code !== 0) throw new Error(h.message || '主机清单读取失败')
    loadError.value = ''
    hasSnapshot.value = true
    updatedAt.value = new Date().toLocaleTimeString('zh-CN')
    hosts.value = h.data || []
    if (chartHostId.value === null) {
      const saved = lastHost('overview')
      chartHostId.value = saved === ALL_HOSTS && showAllHostsOption.value
        ? ALL_HOSTS : hosts.value.find(host => String(host.id) === saved)?.id ?? null
    }
    const keepingAll = chartHostId.value === ALL_HOSTS && enterprise.value && hosts.value.length > 0
    if (!keepingAll && !hosts.value.some(host => host.id === chartHostId.value)) {
      chartHostId.value = hosts.value[0]?.id ?? null
      resetChart()
    }
  } catch (e) {
    loadError.value = toErrorText(e, '总览数据加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

async function loadRecent() {
  try {
    const s = await listSessions()
    if (s.code !== 0) throw new Error(s.message || '排查记录读取失败')
    const all = s.data || []
    allSessions.value = all
    sessionTotal.value = all.length
    sessions.value = all.filter(row => row.roundCount > 0 || row.running).slice(0, 5)
    sessionsReady.value = true
    sessionsError.value = ''
  } catch (e) {
    sessionsError.value = toErrorText(e, '排查记录读取失败')
  }
}

function openSession(s: AgentSession) {
  router.push({ name: 'diagnose', query: { session: String(s.id) } })
}

/**
 * 待处理事项：每台主机最近一次巡检为异常/失败的，加上（管理员）待审批的部署授权。
 * 这一块的请求失败只影响自己：显示「暂时无法确认」，不当成「没有待办」，也不拖垮整页。
 */
const todoRuns = ref<InspectionRun[]>([])
const todoLoaded = ref(false)
const todoUnknown = ref(false)

const abnormalItems = computed(() => pendingInspections(todoRuns.value))

// 平台级部署审批已取消：待办只剩巡检异常，团队内的审批在「审批中心」查看
const todoCount = computed(() => abnormalItems.value.length)

const hostName = (id: number): string =>
  hosts.value.find((h) => h.id === id)?.name || `主机 #${id}`

/**
 * 结论优先：先告诉用户「现在要不要管」，再给一行数字。
 * 数据没到位时只说事实，不冒充「正常」。
 */
const health = computed<{ tone: HealthTone; title: string; detail: string }>(() => {
  const total = hosts.value.length
  if (!total) {
    return {
      tone: 'muted',
      title: '尚未添加主机',
      detail: '添加第一台主机后即可查看采样与告警。',
    }
  }
  const s = summary.value
  if (!s) {
    return {
      tone: 'muted',
      title: statusError.value ? '暂无法获取主机状态数据' : '正在读取主机状态',
      detail: `${total} 台主机已登记${summaryUpdatedAt.value ? ` · 摘要更新于 ${summaryUpdatedAt.value}` : ''}`,
    }
  }
  const online = s.online ?? 0
  const offline = s.offline ?? 0
  const unknown = s.unknown ?? 0
  const parts = [`${online} 台在线`]
  if (offline) parts.push(`${offline} 台离线`)
  if (unknown) parts.push(`${unknown} 台未探测`)
  parts.push(summaryUpdatedAt.value ? `摘要更新于 ${summaryUpdatedAt.value}` : '摘要尚未成功读取')
  if (statusError.value) parts.push('本次刷新失败，显示的是上次成功的数据')
  const detail = parts.join(' · ')

  if (statusError.value) return { tone: 'muted', title: '主机摘要待更新', detail }
  const alerts = s.openAlerts ?? 0
  if (alerts > 0) return { tone: 'warn', title: `${alerts} 条告警未恢复`, detail }
  if (todoCount.value > 0) return { tone: 'warn', title: `${todoCount.value} 项巡检需要复核`, detail }
  if (offline > 0) return { tone: 'danger', title: `${offline} 台主机离线`, detail }
  if (online === 0) return { tone: 'muted', title: '等待首次探测', detail }
  if (unknown > 0) return { tone: 'muted', title: `${unknown} 台主机状态未确认`, detail }
  return { tone: 'ok', title: '已探测主机全部在线', detail }
})

// ---- 概览数字：快速统计（主机 / AI 排查 / 告警 / 巡检 / 专家）----
const overviewMetrics = computed(() => [
  {
    label: '主机',
    route: 'hosts',
    value: String(hosts.value.length),
    sub: summary.value ? `${summary.value.online}/${summary.value.total} 台在线` : '等待状态数据',
    tone: '',
  },
  {
    label: 'AI 排查',
    route: 'diagnose',
    value: sessionsReady.value ? String(sessionTotal.value) : '—',
    sub: sessionsReady.value ? `累计 ${roundTotal.value} 轮对话` : '记录尚未读到',
    tone: '',
  },
  {
    label: '活跃告警',
    route: 'alerts',
    value: summary.value ? String(summary.value.openAlerts ?? 0) : '—',
    sub: summary.value ? '尚未恢复' : '状态数据未就绪',
    tone: (summary.value?.openAlerts ?? 0) > 0 ? 'danger' : '',
  },
])

async function loadTodos() {
  const [runs] = await Promise.allSettled([listLatestRuns()])
  let unknown = false
  if (runs.status === 'fulfilled' && runs.value.code === 0) {
    todoRuns.value = runs.value.data || []
  } else {
    unknown = true
  }
  todoUnknown.value = unknown
  todoLoaded.value = true
}

// ---- 状态环形表与监控曲线（控制台首屏概览） ----
const summary = ref<MonitorSummary | null>(null)
type TrendPoint = MetricPoint & { hostCounts?: Record<string, number> }
const points = ref<TrendPoint[]>([])
const attentionHosts = computed(() => (summary.value?.hosts ?? [])
  .filter(h => h.openAlerts > 0 || h.status === 'offline')
  .sort((a, b) => b.openAlerts - a.openAlerts || a.name.localeCompare(b.name)))

const statusHint = computed(() =>
  summary.value
    ? '点击指标卡查看单台主机详情'
    : '等待监控摘要',
)

const usageSeries: ChartSeries[] = [
  { key: 'cpu', label: 'CPU', color: 'var(--rz-blue)' },
  { key: 'mem', label: '内存', color: 'var(--rz-teal)' },
  { key: 'disk', label: '磁盘', color: 'var(--disk-tone)' },
]
/**
 * 纵轴上限跟着数据走：固定在 100 时，空闲机器的 1~10% 会全贴在底线上，
 * 看起来像一条不动的直线。最低留 0~4，避免只有 0.5% 时把噪声放大成山峰。
 *
 * <p>上限必须是「步长 × 4」，否则四条刻度线会落在 8.5 / 17 / 25.5 这种数上，
 * 取整后又和真实值对不上。这里从干净的步长里挑最小的一个。
 */
const AXIS_STEPS = [1, 2, 4, 5, 10, 20, 25, 50]
const axisMax = computed(() => {
  let m = 0
  for (const p of points.value) {
    for (const k of ['cpu', 'mem', 'disk'] as const) {
      const v = p[k]
      if (v !== null && v !== undefined && v > m) m = v
    }
  }
  const raw = Math.max(1, Math.min(100, m))
  const step = AXIS_STEPS.find((s) => s * 4 >= raw) ?? 25
  return Math.min(100, step * 4)
})
const chart = useMetricChart(points, usageSeries, axisMax)
const { lines: chartLines, gridLines: chartGrid, xLabels: chartLabels, isEmpty: chartEmpty } = chart

const chartHostId = ref<number | typeof ALL_HOSTS | null>(null)
const isAllHostsSelected = computed(() => chartHostId.value === ALL_HOSTS)
const showAllHostsOption = computed(() => enterprise.value && hosts.value.length > 0)
const chartLoading = ref(false)
let chartRequest = 0

/** 合并多台主机的时间序列为集群均值曲线（按采样时间桶对齐）。 */
function mergeClusterPoints(seriesList: MetricPoint[][]): TrendPoint[] {
  const buckets = new Map<string, Map<number, MetricPoint[]>>()
  for (const [host, list] of seriesList.entries()) {
    for (const p of list) {
      if (!p?.t) continue
      const minute = p.t.slice(0, 16)
      const bucket = buckets.get(minute) ?? new Map<number, MetricPoint[]>()
      const samples = bucket.get(host) ?? []
      samples.push(p)
      bucket.set(host, samples)
      buckets.set(minute, bucket)
    }
  }
  const mean = (values: number[]) => values.reduce((sum, value) => sum + value, 0) / values.length
  return [...buckets.entries()].sort(([a], [b]) => a.localeCompare(b)).flatMap(([, bucket]) => {
    const samplesByHost = [...bucket.values()]
    const hostCounts: Record<string, number> = {}
    const point: TrendPoint = { t: samplesByHost[0][0].t, cpu: null, mem: null, disk: null,
      load1: null, rxRate: null, txRate: null, hostCounts }
    for (const key of ['cpu', 'mem', 'disk'] as const) {
      const byHost = samplesByHost.flatMap(samples => {
        const values = samples.map(sample => sample[key]).filter((v): v is number => v != null)
        return values.length ? [mean(values)] : []
      })
      hostCounts[key] = byHost.length
      if (byHost.length) point[key] = mean(byHost)
    }
    return point.cpu == null && point.mem == null && point.disk == null ? [] : [point]
  })
}
function coverage(key: string) {
  const counts = points.value.at(-1)?.hostCounts
  return counts ? `${counts[key] ?? 0}/${hosts.value.length} 台` : ''
}
function resetChart() {
  chartRequest++
  points.value = []
  chartUpdatedAt.value = ''
  chartError.value = false
  chartLoading.value = false
}
function selectChartHost() {
  if (chartHostId.value !== null) rememberHost('overview', chartHostId.value)
  resetChart()
  void loadChart()
}

type SeriesKey = 'all' | 'cpu' | 'mem' | 'disk'
const activeSeries = ref<SeriesKey>('all')
const chartTabs: Array<{ key: SeriesKey; label: string }> = [
  { key: 'all', label: '全部' },
  { key: 'cpu', label: 'CPU' },
  { key: 'mem', label: '内存' },
  { key: 'disk', label: '磁盘' },
]

/** 曲线下方铺柔和面积渐变，单指标更浓郁、全览保持轻透不互遮。 */
const showArea = computed(() => true)
const areaOpacity = computed(() => (activeSeries.value === 'all' ? 0.1 : 0.24))

const visibleLines = computed(() =>
  activeSeries.value === 'all'
    ? chartLines.value
    : chartLines.value.filter((ln) => ln.key === activeSeries.value),
)

/** 轴刻度：整数就写整数，小刻度保留一位，别把 2.5 显示成 3。 */
function axisLabel(v: number): string {
  return Number.isInteger(v) ? String(v) : (Math.round(v * 10) / 10).toFixed(1)
}

function lastValueOf(key: string): number | null | undefined {
  return chart.lastValues.value.find((v) => v.key === key)?.value
}

interface Gauge {
  /** 详情抽屉按这个键决定展开哪些明细。 */
  key: 'load' | 'cpu' | 'mem' | 'disk'
  label: string
  sub: string
  statusText: string
  display: string
  pct: number
  tone: string
  empty: boolean
}

function pctText(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : `${v.toFixed(1)}%`
}

const gauges = computed<Gauge[]>(() => {
  const rows = summary.value?.hosts ?? []
  const avg = (pick: (h: HostSummary) => number | null): number | null => {
    const vals = rows.map(pick).filter((v): v is number => v !== null && v !== undefined)
    if (!vals.length) return null
    return vals.reduce((a, b) => a + b, 0) / vals.length
  }
  const tone = (pct: number) => (pct >= 90 ? 'danger' : pct >= 75 ? 'warn' : '')
  const usageStatus = (val: number | null) => {
    if (val === null) return '暂无采样'
    if (val >= 90) return '接近上限'
    if (val >= 75) return '占用偏高'
    return '运行流畅'
  }
  const load = avg((h) => h.load1)
  const cpu = avg((h) => h.cpu)
  const mem = avg((h) => h.mem)
  const disk = avg((h) => h.disk)
  const hostNote = rows.length > 1 ? `${rows.length} 台主机均值` : '1 分钟均值'
  return [
    {
      key: 'load',
      label: '系统负载',
      sub: hostNote,
      statusText: load === null ? '暂无采样' : load >= 4 ? '负载过高' : load >= 2 ? '负载偏高' : '运行流畅',
      display: load === null ? '—' : load.toFixed(2),
      pct: load === null ? 0 : Math.min(100, load * 25),
      tone: load !== null && load >= 4 ? 'danger' : load !== null && load >= 2 ? 'warn' : '',
      empty: load === null,
    },
    {
      key: 'cpu',
      label: 'CPU',
      sub: '处理器使用率',
      statusText: usageStatus(cpu),
      display: pctText(cpu),
      pct: cpu ?? 0,
      tone: tone(cpu ?? 0),
      empty: cpu === null,
    },
    {
      key: 'mem',
      label: '内存',
      sub: '物理内存占比',
      statusText: usageStatus(mem),
      display: pctText(mem),
      pct: mem ?? 0,
      tone: tone(mem ?? 0),
      empty: mem === null,
    },
    {
      key: 'disk',
      label: '磁盘',
      sub: '根分区使用率',
      statusText: usageStatus(disk),
      display: pctText(disk),
      pct: disk ?? 0,
      tone: tone(disk ?? 0),
      empty: disk === null,
    },
  ]
})

/**
 * AI 洞察：先用本地规则把「确定的事实」挑出来，再让用户决定要不要交给模型深入。
 *
 * <p>这里不预测、不编造——只说三件有据可查的事：离线台数、接近阈值的指标、待处理巡检。
 * 真正的根因分析交给问答，避免首屏出现没有依据的结论。
 */
const aiInsights = computed<Array<{ tone: string; text: string }>>(() => {
  const list: Array<{ tone: string; text: string }> = []
  const unknown = summary.value?.unknown ?? 0
  if (unknown > 0) {
    list.push({ tone: 'muted', text: `${unknown} 台主机状态未确认，请先进行连通性探测` })
  }
  for (const g of gauges.value) {
    if (g.empty) continue
    if (g.pct >= 90) {
      list.push({ tone: 'danger', text: `${g.label} 已达 ${g.display}，接近上限` })
    } else if (g.pct >= 75) {
      list.push({ tone: 'warn', text: `${g.label} 使用 ${g.display}，建议关注` })
    }
  }
  if (!list.length) {
    list.push(gauges.value.some(g => !g.empty && g.key !== 'load')
      ? { tone: 'ok', text: '已采样的资源使用率均值低于 75%' }
      : { tone: 'muted', text: '暂无可用监控数据' })
  }
  return list.slice(0, 3)
})

function investigateAllHosts() {
  if (!hosts.value.length) return
  const metrics = activeSeries.value === 'all' ? usageSeries : usageSeries.filter(s => s.key === activeSeries.value)
  const metricNames = metrics.map(s => s.label).join('、')
  const previewNames = hosts.value.slice(0, 8).map(h => h.name).join('、')
  const hostDesc = hosts.value.length > 8 ? `${previewNames} 等 ${hosts.value.length} 台主机` : `${previewNames}（共 ${hosts.value.length} 台）`
  const s = summary.value
  const fleetBrief = s
    ? `当前总览：${s.online ?? 0} 台在线` + (s.offline ? `、${s.offline} 台离线` : '') + (s.openAlerts ? `、${s.openAlerts} 条未恢复告警` : '') + '。'
    : ''
  const latest = isAllHostsSelected.value ? points.value.at(-1) : undefined
  const sample = latest && !chartError.value
    ? `最近集群均值（${latest.t}）：${metrics.map(m => `${m.label} ${pctText(latest[m.key as 'cpu' | 'mem' | 'disk'])}（${coverage(m.key)}）`).join('，')}。`
    : isAllHostsSelected.value ? '当前没有可确认的集群趋势采样。' : ''
  const prompt = `请对全部主机（${hostDesc}）进行统一 AI 诊断，重点排查最近 1 小时的${metricNames}趋势与整体运行状态。${fleetBrief}${sample}请汇总各主机异常项、高风险指标及对应证据。`
  return router.push(resourceChat({ allHosts: true }, prompt, false))
}

function investigateChart() {
  if (chartHostId.value === ALL_HOSTS) {
    return investigateAllHosts()
  }
  const host = hosts.value.find(h => h.id === chartHostId.value)
  if (!host) return
  const metrics = activeSeries.value === 'all' ? usageSeries : usageSeries.filter(s => s.key === activeSeries.value)
  const latest = points.value.at(-1)
  const names = metrics.map(s => s.label).join('、')
  const sample = latest && !chartError.value
    ? `最近采样 ${latest.t}：${metrics.map(s => s.label + ' ' + pctText(latest[s.key as 'cpu' | 'mem' | 'disk'])).join('，')}。`
    : '暂无可确认的新采样。'
  return router.push(resourceChat({hostId: host.id}, `请排查主机「${host.name}」最近 1 小时的${names}趋势。${sample}请核对时间范围内的证据。`, false))
}

/** 状态与趋势单独加载：它们失败不应拖垮总览页其它块。 */
async function loadSummary() {
  try {
    const r = await getMonitorSummary()
    if (r.code !== 0) throw new Error(r.message || '监控摘要读取失败')
    summary.value = r.data ?? null
    statusError.value = false
    summaryUpdatedAt.value = new Date().toLocaleTimeString('zh-CN')
  } catch {
    // 刷新失败保留上一次的值：一秒钟的网络抖动不该把已经显示的数字抹掉
    statusError.value = true
  }
}

async function loadChart() {
  const id = chartHostId.value
  if (id === null) return
  const request = ++chartRequest
  chartLoading.value = true
  try {
    if (id === ALL_HOSTS) {
      const targetHosts = hosts.value
      if (!targetHosts.length) return
      const settled = await Promise.allSettled(targetHosts.map(h => getHostMetrics(h.id, 1, 180)))
      if (request !== chartRequest) return
      const validSeries: MetricPoint[][] = []
      settled.forEach((res, idx) => {
        if (res.status === 'fulfilled' && res.value.code === 0 && res.value.data?.hostId === targetHosts[idx]?.id) {
          validSeries.push(res.value.data.points ?? [])
        }
      })
      if (!validSeries.length) throw new Error('全部主机曲线数据读取失败')
      points.value = mergeClusterPoints(validSeries)
      chartError.value = false
      chartUpdatedAt.value = new Date().toLocaleTimeString('zh-CN')
      return
    }
    const r = await getHostMetrics(id, 1, 180)
    if (request !== chartRequest) return
    if (r.code !== 0) throw new Error(r.message || '曲线数据读取失败')
    if (r.data?.hostId !== id) throw new Error('返回数据不属于所选主机')
    points.value = r.data?.points ?? []
    chartError.value = false
    chartUpdatedAt.value = new Date().toLocaleTimeString('zh-CN')
  } catch {
    // 同上：保留上一次的曲线，不要清空；但要显式标成刷新失败
    if (request === chartRequest) chartError.value = true
  } finally { if (request === chartRequest) chartLoading.value = false }
}

/**
 * 后端每 10 秒采一次，页面 5 秒跟一轮：新样本落地后最多 5 秒就能看到。
 * 待办（巡检结果、待审批）变化慢，单独 60 秒刷一次，不跟着 5 秒的节奏打库。
 */
const REFRESH_MS = 5_000
const TODO_REFRESH_MS = 60_000
let refreshTimer: number | undefined
let todoTimer: number | undefined
let refreshing = false
let mounted = true

async function refreshLive() {
  if (refreshing) return
  if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return
  refreshing = true
  try {
    await Promise.all([loadSummary(), loadChart()])
    // 两块各自管自己的时间：任何一块失败时，页面上都不能出现"刚刚刷新过"的错觉
    if (!statusError.value && !chartError.value) {
      updatedAt.value = new Date().toLocaleTimeString('zh-CN')
    }
  } finally {
    refreshing = false
  }
}

function onVisibility() {
  if (document.visibilityState === 'visible') void refreshLive()
}

onMounted(async () => {
  void loadTodos()
  void loadSummary()
  await loadAll()
  if (!mounted) return
  await loadChart()
  if (!mounted) return
  refreshTimer = window.setInterval(() => void refreshLive(), REFRESH_MS)
  todoTimer = window.setInterval(() => {
    if (document.visibilityState !== 'hidden') void loadTodos()
  }, TODO_REFRESH_MS)
  document.addEventListener('visibilitychange', onVisibility)
})

onUnmounted(() => {
  mounted = false
  chartRequest++
  if (refreshTimer) window.clearInterval(refreshTimer)
  if (todoTimer) window.clearInterval(todoTimer)
  document.removeEventListener('visibilitychange', onVisibility)
})
</script>

<template>
  <div :aria-busy="loading" class="sk-page overview-workspace">
    <RefreshProgress :pending="loading" />
    <button v-if="!hasSnapshot" type="button" class="rz-link monitor-return" @click="$emit('back')"><RIcon name="arrow-left" :size="15"/>返回运维总览</button>
    <LoadNotice :error="loadError" :stale="hasSnapshot" :updated-at="updatedAt" :loading="loading" @retry="loadAll" />
    <div v-if="hasSnapshot" class="sk-body overview-content">
      <header class="fleet-header">
        <div class="rz-art" aria-hidden="true" />
        <div class="fleet-intro">
          <div class="fleet-status">
            <button type="button" class="rz-link monitor-return" @click="$emit('back')"><RIcon name="arrow-left" :size="14"/>运维总览</button>
            <div class="fleet-title"><h1>详细监控</h1>
              <span class="health-label" :class="health.tone"><i aria-hidden="true"/>{{ health.title }}</span>
            </div>
            <p>{{ health.detail }}</p>
          </div>
        </div>
        <div class="monitor-actions">
          <router-link :to="{ name: 'monitor-wall' }" class="sk-btn fleet-wall-link">
            <NavIcon name="monitor" :size="18"/>主机监控大屏
          </router-link>
          <button class="sk-btn sk-btn-ghost fleet-action" @click="primaryAction">{{ primaryLabel }}</button>
        </div>
        <div class="fleet-metrics">
          <button v-for="m in overviewMetrics" :key="m.label" :aria-label="'查看' + m.label" :title="m.sub" @click="router.push({ name: m.route })">
            <span>{{ m.label }}</span><strong :class="m.tone">{{ m.value }}</strong>
          </button>
        </div>

      </header>

      <section class="ov-panel fleet-resources">
        <div class="resources-title">
          <h2>系统状态</h2>
          <span>{{ statusHint }}</span>
        </div>
        <div class="resources-grid">
          <HostStatusPopover v-for="g in gauges" :key="g.key" :kind="g.key" sheet
            :initial-host="typeof chartHostId==='number' ? chartHostId : null" :hosts="summary?.hosts ?? []">
            <span class="metric-summary" :class="[g.key, g.tone]">
              <span class="metric-name"><RIcon :name="gaugeIcons[g.key]" :size="17"/>{{g.label}}<RIcon name="chevron-right" :size="15"/></span>
              <span class="metric-reading"><strong>{{g.display}}</strong><small :class="g.empty ? 'empty' : g.tone">{{g.statusText}}</small></span>
              <span class="metric-track" aria-hidden="true"><i v-if="!g.empty" :style="{width:Math.min(100,Math.max(0,g.pct))+'%'}"/></span>
              <span class="metric-caption">{{ g.sub }}</span>
            </span>
          </HostStatusPopover>
        </div>
      </section>

      <div class="overview-columns">
        <section class="ov-panel chart-panel">
          <header class="ov-heading">
            <div>
              <h2>资源趋势</h2>
              <p>
                {{ isAllHostsSelected ? '主机等权均值 · ' : '' }}最近 1 小时<template v-if="chartUpdatedAt"> · 更新于 {{ chartUpdatedAt }}</template>
              </p>
            </div>
            <HostSelect
              v-if="hosts.length"
              :model-value="chartHostId"
              :hosts="hosts"
              aria-label="选择趋势主机"
              :all-option="showAllHostsOption ? `全部主机（${hosts.length} 台）` : false"
              :all-value="ALL_HOSTS"
              @change="(id) => { chartHostId = id; selectChartHost() }"
              @select-all="() => { chartHostId = ALL_HOSTS; selectChartHost() }"
            />
          </header>
          <div v-if="hosts.length" class="chart-tools">
            <div class="ov-seg" role="group" aria-label="选择要显示的指标">
              <button v-for="t in chartTabs" :key="t.key" :aria-pressed="activeSeries === t.key" @click="activeSeries = t.key">{{ t.label }}</button>
            </div>
            <div v-if="chartHostId !== null" class="chart-links">
              <template v-if="isAllHostsSelected">
                <button class="sk-btn" @click="router.push({ name: 'hosts' })">主机管理</button>
                <button class="sk-btn sk-btn-ai" @click="investigateChart">全部主机 AI 诊断</button>
              </template>
              <template v-else>
                <button class="sk-btn" @click="router.push({ name: 'host-detail', params: { id: chartHostId } })">查看详情</button>
                <button class="sk-btn" @click="router.push({ name: 'host-exec', query: { id: String(chartHostId) } })">文件管理</button>
                <button v-if="enterprise && hosts.length > 1" class="sk-btn" @click="investigateAllHosts">全部主机诊断</button>
                <button class="sk-btn sk-btn-ai" @click="investigateChart">AI 诊断</button>
              </template>
            </div>
          </div>
          <p v-if="chartError" class="snapshot-error" role="alert">{{ chartUpdatedAt ? '本次刷新失败，显示的是 ' + chartUpdatedAt + ' 的曲线' : '本次刷新失败，暂时无法读取曲线' }} <button class="link-btn" @click="loadChart">重试</button></p>
          <div v-if="chartEmpty" class="ov-chart-empty">
            <p v-if="!hosts.length">添加主机后可查看资源趋势。</p>
            <p v-else-if="!chartError">{{ chartLoading ? '正在读取采样…' : '最近 1 小时内暂无采样数据' }}</p>
          </div>
          <template v-else>
            <div class="chart-frame">
            <div class="chart-y" aria-hidden="true"><span v-for="g in chartGrid" :key="g.value" :style="{top: (g.y - chart.PAD.t) / chart.PH * 100 + '%'}">{{ axisLabel(g.value) }}%</span></div>
            <svg
              class="trend"
              :viewBox="`${chart.PAD.l} ${chart.PAD.t} ${chart.PW} ${chart.PH}`"
              preserveAspectRatio="none"
              role="img"
              aria-label="CPU、内存与磁盘使用率趋势"
            >
              <defs>
                <linearGradient
                  v-for="ln in visibleLines"
                  :id="`ov-area-${ln.key}`"
                  :key="`grad-${ln.key}`"
                  x1="0"
                  y1="0"
                  x2="0"
                  y2="1"
                >
                  <stop offset="0%" :stop-color="ln.color" :stop-opacity="areaOpacity" />
                  <stop offset="100%" :stop-color="ln.color" stop-opacity="0" />
                </linearGradient>
              </defs>
              <line
                v-for="g in chartGrid"
                :key="`g${g.value}`"
                class="trend-grid"
                :x1="chart.PAD.l"
                :x2="chart.W - chart.PAD.r"
                :y1="g.y"
                :y2="g.y"
              />
              <path
                v-for="ln in showArea ? visibleLines : []"
                :key="`a-${ln.key}`"
                class="trend-area"
                :d="ln.area"
                :fill="`url(#ov-area-${ln.key})`"
              />
              <path
                v-for="ln in visibleLines"
                :key="ln.key"
                class="trend-line"
                :d="ln.d"
                :stroke="ln.color"
                fill="none"
              />
            </svg>
            <div class="chart-x" aria-hidden="true"><span v-for="l in chartLabels" :key="l.x" :style="{left: (l.x - chart.PAD.l) / chart.PW * 100 + '%'}">{{ l.label }}</span></div>
            </div>
            <div class="trend-legend">
              <span v-for="ln in visibleLines" :key="`lg${ln.key}`" class="trend-legend-item">
                <span class="trend-dot" :style="{ background: ln.color }" />
                <span>{{ ln.label }}</span>
                <b class="trend-val">{{ pctText(lastValueOf(ln.key)) }}</b>
                <span v-if="isAllHostsSelected">{{ coverage(ln.key) }}</span>
              </span>
            </div>

          </template>
        </section>

        <aside class="overview-side">
          <section class="ov-panel attention-panel">
            <header class="ov-heading"><h2>待处理</h2><button class="link-btn" @click="router.push({ name: 'alerts' })">告警中心 ↗</button></header>
            <ul v-if="attentionHosts.length" class="attention-list">
              <li v-for="host in attentionHosts.slice(0, 4)" :key="host.hostId">
                <button @click="router.push({ name: 'host-detail', params: { id: host.hostId } })"><strong>{{ host.name }}</strong>
                  <span>{{ [host.status === 'offline' ? '离线' : '', host.openAlerts ? host.openAlerts + ' 条未恢复告警' : ''].filter(Boolean).join(' · ') }}</span></button>
              </li>
            </ul>
            <div v-if="abnormalItems.length" class="inspection-list">
              <button v-for="r in abnormalItems" :key="r.id" @click="openInspection(r)">
                <b>{{ hostName(r.hostId) }}</b><span>{{ r.status === 'FAILED' ? '巡检失败' : r.status === 'UNKNOWN' ? '巡检未完成' : '巡检异常' }}<template v-if="r.summary"> · {{ r.summary }}</template></span>
              </button>
            </div>
            <p v-if="todoUnknown || statusError || !todoLoaded || !summary" class="ov-notice">{{ statusError || todoUnknown ? '部分状态暂时无法确认' : '正在读取运行状态…' }}</p>
            <p v-else-if="!attentionHosts.length && !abnormalItems.length" class="ov-notice">暂无未恢复告警或异常巡检</p>
            <div class="observations"><h3>采样观察</h3>
              <ul><li v-for="item in aiInsights" :key="item.text"><i :class="item.tone" aria-hidden="true"/>{{ item.text }}</li></ul>
            </div>
          </section>

          <section class="ov-panel recent-panel">
            <header class="ov-heading"><h2>最近排查</h2>
              <button class="link-btn" @click="router.push({ name:'diagnose', query:{new:'1'} })">新建排查</button>
            </header>
            <p v-if="sessionsError" class="snapshot-error" role="alert">{{ sessionsError }} <button class="link-btn" @click="loadRecent">重试</button></p>
            <button v-for="s in sessions" :key="s.id" class="session-line" @click="openSession(s)">
              <NavIcon name="terminal" :size="16"/><span class="session-copy"><strong>{{ s.title || '未命名会话' }}</strong>
                <small>{{ s.hostId ? hostName(s.hostId) + ' · ' : '' }}{{ s.running ? '进行中' : s.roundCount + ' 轮' }}</small></span>
              <small>{{ fmtRelative(s.updatedAt) }}</small>
            </button>
            <p v-if="!sessions.length && !sessionsError" class="ov-notice">{{ sessionsReady ? '暂无排查记录' : '正在读取排查记录…' }}</p>
          </section>
        </aside>
      </div>
    </div>
  </div>
</template>

<style scoped>
.overview-workspace { container: overview / inline-size; }
.overview-workspace .overview-content { display: grid; gap: 12px; }
.fleet-header, .ov-panel { min-width: 0; background: var(--bg-card); border: 1px solid var(--card-border); border-radius: var(--r-md); box-shadow: var(--shadow-card); overflow: hidden; }
.fleet-header { display:grid; grid-template-columns:minmax(0,1fr) auto auto; align-items:center; gap:12px 22px; padding:14px 20px; border-inline-start:3px solid var(--accent); }
.fleet-intro { display:flex; flex-wrap:wrap; align-items:center; gap:10px 32px; }
.fleet-wall-link { background:var(--accent-soft); border-color:var(--accent-border); color:var(--accent); text-decoration:none; }
.fleet-wall-link:hover { border-color:var(--accent); }
.fleet-title { display:flex; align-items:center; flex-wrap:wrap; gap:5px 12px; }
.fleet-status h1 { margin:0; color:var(--text); font-size:18px; font-weight:600; line-height:1.35; letter-spacing:-0.01em; }
.health-label { display:inline-flex; align-items:center; gap:6px; color:var(--text-muted); font-size:var(--fs-sm); }
.health-label i, .observations i { width:7px; height:7px; flex:none; border-radius:50%; background:var(--text-faint); }
.health-label.ok i { background:var(--success); }
.health-label.warn i { background:var(--warn); }
.health-label.danger i { background:var(--danger); }
.fleet-status p { margin:4px 0 0; color:var(--text-muted); font-size:var(--fs-sm); }
.chart-links, .chart-tools, .ov-seg, .resources-title { display:flex; align-items:center; flex-wrap:wrap; gap:8px 12px; }
.fleet-metrics { display:grid; grid-template-columns:repeat(3,auto); }
.fleet-metrics button { display:flex; align-items:baseline; gap:8px; border:0; padding:5px 12px; background:transparent; color:var(--text-muted); font:inherit; font-size:var(--fs-sm); cursor:pointer; }
.fleet-metrics button + button { border-left: 1px solid var(--card-border); }
.fleet-metrics button:hover, .session-line:hover, .attention-list button:hover, .inspection-list button:hover { background: var(--bg-hover); }
.fleet-metrics strong { color: var(--text); font: 600 21px/1.1 var(--font-mono); }
.fleet-metrics strong.danger { color: var(--danger-text); }
.ov-heading :is(p,span), .resources-title > span, .resource small, .session-line small { color: var(--text-muted); font-size: var(--fs-sm); }
.overview-columns { display: grid; grid-template-columns: minmax(0,1.65fr) minmax(260px,1fr); align-items: start; gap: 12px; }
.overview-side { min-width:0; display:grid; align-content:start; gap:12px; }
.ov-heading { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 10px; padding: 14px 20px 12px; border-bottom: 1px solid var(--border-faint); }
.ov-heading h2, .resources-title h2 { position: relative; padding-left: 12px; font-size: 15.5px; font-weight: 600; margin: 0; color: var(--text); }
.ov-heading h2::before, .resources-title h2::before { content: ''; position: absolute; left: 0; top: 50%; width: 4px; height: 14px; margin-top: -7px; border-radius: 10px; background: var(--accent); }
.ov-heading p { margin: 4px 0 0; }
.chart-tools { margin: 12px 18px 8px; justify-content: space-between; }
.ov-seg { gap: 0; background: var(--bg-subtle); border: 1px solid var(--card-border); border-radius: var(--r-sm); }
.ov-seg button { border: 0; border-radius: var(--r-sm); padding: 4px 9px; background: transparent; color: var(--text-muted); font: inherit; font-size: var(--fs-sm); cursor: pointer; }
.ov-seg button[aria-pressed=true] { color: var(--accent); background: var(--accent-soft); }
.chart-frame { display: grid; grid-template-columns: 38px minmax(0,1fr); row-gap: 5px; margin: 16px 18px 2px 8px; }
.chart-x, .chart-y { position: relative; color: var(--text-muted); font: 11px/1 var(--font-mono); }
.chart-y span { position: absolute; right: 5px; transform: translateY(-50%); }
.chart-x { grid-column: 2; height: 16px; }
.chart-x span { position: absolute; transform: translateX(-50%); }
.chart-x span:first-child { transform: none; } .chart-x span:last-child:not(:first-child) { transform: translateX(-100%); }
.trend { display: block; width: 100%; height: clamp(145px, 14vw, 190px); }
.trend-grid { stroke: var(--border-strong); stroke-width: .7; stroke-dasharray: 3 4; vector-effect: non-scaling-stroke; }
.trend-line { stroke-width: 1.8; stroke-linejoin: round; stroke-linecap: round; vector-effect: non-scaling-stroke; }
.trend-legend { display: flex; flex-wrap: wrap; gap: 6px 16px; padding: 6px 18px 14px; }
.trend-legend-item { display: flex; align-items: center; gap: 6px; font-size: 12px; }
.trend-dot { width: 10px; height: 3px; }
.trend-val { font-family: var(--font-mono); }
.ov-chart-empty, .ov-notice, .snapshot-error { padding: 12px 18px; margin: 0; color: var(--text-muted); }
.snapshot-error { color: var(--danger-text); }
.fleet-resources { padding: 16px 20px 18px; }
.resources-title { justify-content: space-between; }
.observations h3 { font-size: 14.5px; font-weight: 600; margin: 0; color: var(--text); }
.resources-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; margin-top: 14px; }
.resources-grid > * { min-width: 0; width: 100%; }
.attention-list, .observations ul { list-style: none; padding: 0; margin: 0; }
.attention-list button, .inspection-list button, .session-line { width: 100%; box-sizing: border-box; font: inherit; color: var(--text); text-align: start; background: transparent; border: 0; cursor: pointer; }
.attention-list button, .inspection-list button { display: flex; align-items: baseline; justify-content: space-between; gap: 6px 12px; flex-wrap: wrap; padding: 10px 18px; border-top: 1px solid var(--border); overflow-wrap: anywhere; }
.attention-list span, .inspection-list span { font-size: var(--fs-sm); color: var(--warn-text); }
.observations { border-top: 1px solid var(--border); padding: 14px 18px; }
.observations ul { display: grid; gap: 8px; margin-top: 10px; }
.observations li { display: flex; align-items: baseline; gap: 8px; color: var(--text-muted); font-size: var(--fs-sm); }
.observations i { width: 6px; height: 6px; background: var(--text-faint); }
.observations i.ok { background: var(--success); } .observations i.warn { background: var(--warn); } .observations i.danger { background: var(--danger); }
.session-line { display:grid; grid-template-columns:auto minmax(0,1fr) auto; align-items:center; gap:10px; padding:10px 18px; border-top:1px solid var(--border); }
.session-copy { display:grid; gap:3px; min-width:0; }
.session-line strong { font-weight: 500; overflow-wrap: anywhere; }
.session-line svg { color:var(--accent); }
@container overview (max-width: 820px) {
  .fleet-header { grid-template-columns:minmax(0,1fr) auto; gap:10px; }
  .fleet-action { grid-row:1; grid-column:2; }
  .fleet-metrics { grid-column:1 / -1; justify-content:start; border-top:1px solid var(--border); padding-top:7px; }
  .overview-columns { grid-template-columns: minmax(0,1fr); }
  .overview-side { display: contents; }
}
@container overview (max-width: 780px) {
  .resources-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@container overview (max-width: 440px) {
  .fleet-header { grid-template-columns:minmax(0,1fr); }
  .fleet-action { grid-area:auto; justify-self:start; }
  .fleet-metrics { display:flex; flex-wrap:wrap; gap:2px 8px; }
  .fleet-metrics button { white-space:nowrap; }
  .fleet-metrics button + button { border:0; }
  .chart-x span:not(:first-child):not(:last-child) { display: none; }
  .fleet-header { padding:10px; }
  .fleet-metrics button { gap:5px; padding:3px 8px; }
  .fleet-metrics strong { font-size:18px; }
  .ov-heading, .fleet-resources { padding: 12px; }
  .chart-tools { margin-inline: 0; }
}
</style>

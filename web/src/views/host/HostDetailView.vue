<script setup lang="ts">
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import { priorityText } from '@/utils/alertPriority'
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { getHost, probeHost, type Host } from '@/api/host'
import { getMyTeams, type Team } from '@/api/team'
import { useAuthStore } from '@/stores/auth'
import { useEdition } from '@/composables/useEdition'
import {
  collectHostMetrics,
  getHostMetrics,
  type MetricPoint,
  type MetricSeries,
} from '@/api/metric'
import { ackAlert, hostAlerts, resolveAlert, type AlertItem } from '@/api/alert'
import { formatRate, useMetricChart, type ChartSeries } from '@/composables/useMetricChart'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'

import HostFingerprintDialog from '@/components/HostFingerprintDialog.vue'
import Detail from '@/ridge/Detail.vue'
const props=defineProps<{ridge?:boolean}>()
const showDetails=ref(false)
const route = useRoute()
const auth = useAuthStore()
const { personal } = useEdition()
const teams = ref<Team[]>([])
const hostId = computed(() => Number(route.params.id))

const host = ref<Host | null>(null)
const canOperateHost = computed(() => {
  if (!host.value) return false
  if (personal.value) return true
  if (host.value.teamId == null) return host.value.createdBy === auth.username
  const role = teams.value.find(team => team.id === host.value!.teamId)?.myRole
  return role === 'ADMIN' || role === 'OPERATOR'
})
const fingerprintOpen = ref(false)
function needsFingerprint() {
  const h = host.value
  if (!h || h.id !== hostId.value) return true
  if (h.hostKeyFp) return false
  if (h.canManage === false) ElMessage.warning('请联系主机管理员确认 SSH 指纹')
  else fingerprintOpen.value = true
  return true
}
const series = ref<MetricSeries | null>(null)
const alerts = ref<AlertItem[]>([])
const loading = ref(false)
const busy = ref(false)
const hours = ref(6)
const hostError = ref('')
const metricsError = ref('')
const alertsError = ref('')
const metricsLoading = ref(false)
const usageTableOpen = ref(false)
const netTableOpen = ref(false)

/** 每个目标相关请求一个版本号：切换主机/时间范围后，旧响应直接丢弃。 */
let pageVersion = 0
let hostVersion = 0
let metricsVersion = 0
let alertsVersion = 0

const ranges = [
  { value: 1, label: '1 小时' },
  { value: 6, label: '6 小时' },
  { value: 24, label: '24 小时' },
  { value: 168, label: '7 天' },
]

/** 时间范围页签：ModuleTabs 吃的是字符串 key，选中后转回小时数。 */
const rangeTabs = ranges.map((r) => ({ key: String(r.value), label: r.label }))
const rangeTab = computed({
  get: () => String(hours.value),
  set: (v: string) => changeHours(Number(v)),
})

const points = computed<MetricPoint[]>(() => series.value?.points ?? [])

// 线型也在颜色之外再区分一次：CPU 实线、内存虚线、磁盘点线。
const usageSeries: ChartSeries[] = [
  { key: 'cpu', label: 'CPU', color: 'var(--accent)' },
  { key: 'mem', label: '内存', color: 'var(--text-muted)', dash: '6 4' },
  { key: 'disk', label: '磁盘', color: 'var(--violet-600)', dash: '2 3' },
]
const netSeries: ChartSeries[] = [
  { key: 'rxRate', label: '入站', color: 'var(--accent)' },
  { key: 'txRate', label: '出站', color: 'var(--text-muted)', dash: '6 4' },
]

const usage = useMetricChart(points, usageSeries, 100)
const net = useMetricChart(points, netSeries)

const {
  lines: usageLines,
  gridLines: usageGrid,
  xLabels: usageLabels,
  lastValues: usageLast,
  isEmpty: usageEmpty,
} = usage
const {
  lines: netLines,
  gridLines: netGrid,
  xLabels: netLabels,
  lastValues: netLast,
  isEmpty: netEmpty,
} = net

async function loadHost(version = ++hostVersion, id = hostId.value) {
  hostError.value = ''
  if (!Number.isFinite(id) || id <= 0) {
    hostError.value = '主机 ID 不合法'
    host.value = null
    return
  }
  try {
    const resp = await getHost(id)
    if (version !== hostVersion || hostId.value !== id) return
    if (resp.code !== 0) {
      hostError.value = resp.message || '读取主机信息失败'
      host.value = null
      return
    }
    host.value = resp.data ?? null
    if (!host.value) hostError.value = '未能读取主机信息'
  } catch (e) {
    if (version === hostVersion) {
      hostError.value = toErrorText(e, '读取主机信息失败')
      host.value = null
    }
  }
}

async function loadMetrics(
  version = ++metricsVersion,
  id = hostId.value,
  windowHours = hours.value,
) {
  metricsError.value = ''
  if (!Number.isFinite(id) || id <= 0) {
    metricsError.value = '主机 ID 不合法'
    series.value = null
    return
  }
  metricsLoading.value = true
  try {
    const resp = await getHostMetrics(id, windowHours, 480)
    if (version !== metricsVersion || hostId.value !== id || hours.value !== windowHours) return
    if (resp.code !== 0) {
      metricsError.value = resp.message || '读取指标失败'
      series.value = null
      return
    }
    series.value = resp.data ?? null
    if (!series.value) metricsError.value = '未能读取指标数据'
  } catch (e) {
    if (version === metricsVersion) {
      metricsError.value = toErrorText(e, '读取指标失败')
      series.value = null
    }
  } finally {
    if (version === metricsVersion) metricsLoading.value = false
  }
}

async function loadAlerts(version = ++alertsVersion, id = hostId.value) {
  alertsError.value = ''
  if (!Number.isFinite(id) || id <= 0) {
    alertsError.value = '主机 ID 不合法'
    alerts.value = []
    return
  }
  try {
    const resp = await hostAlerts(id, 30)
    if (version !== alertsVersion || hostId.value !== id) return
    if (resp.code !== 0) {
      alertsError.value = resp.message || '读取告警记录失败'
      alerts.value = []
      return
    }
    alerts.value = resp.data ?? []
  } catch (e) {
    if (version === alertsVersion) {
      alertsError.value = toErrorText(e, '读取告警记录失败')
      alerts.value = []
    }
  }
}

async function loadAll() {
  const id = hostId.value
  const pv = ++pageVersion
  const hv = ++hostVersion
  const mv = ++metricsVersion
  const av = ++alertsVersion
  loading.value = true
  host.value = null
  series.value = null
  alerts.value = []
  hostError.value = ''
  metricsError.value = ''
  alertsError.value = ''
  usageTableOpen.value = false
  netTableOpen.value = false
  metricsLoading.value = false
  teams.value = []

  if (!Number.isFinite(id) || id <= 0) {
    hostError.value = '主机 ID 不合法'
    metricsError.value = '主机 ID 不合法'
    alertsError.value = '主机 ID 不合法'
    if (pv === pageVersion) loading.value = false
    return
  }

  try {
    const access = personal.value ? Promise.resolve() : getMyTeams().then(resp => {
      if (pv === pageVersion && resp.code === 0) teams.value = resp.data ?? []
    }).catch(() => {})
    await Promise.all([loadHost(hv, id), loadMetrics(mv, id, hours.value), loadAlerts(av, id), access])
  } finally {
    if (pv === pageVersion) loading.value = false
  }
}

function changeHours(h: number) {
  if (hours.value === h) return
  hours.value = h
  series.value = null
  void loadMetrics(++metricsVersion, hostId.value, h)
}

async function onProbe() {
  if (!canOperateHost.value || needsFingerprint()) return
  busy.value = true
  try {
    const resp = await probeHost(hostId.value)
    if (resp.code !== 0) {
      ElMessage.error(resp.message || '探测失败')
      return
    }
    if (resp.data?.online) ElMessage.success('主机在线')
    else ElMessage.warning(`不可达：${resp.data?.error || '未知原因'}`)
    await loadHost()
  } catch (e) {
    ElMessage.error(toErrorText(e, '探测失败'))
  } finally {
    busy.value = false
  }
}

async function onCollect() {
  if (!canOperateHost.value || needsFingerprint()) return
  busy.value = true
  try {
    const resp = await collectHostMetrics(hostId.value)
    if (resp.code !== 0) {
      ElMessage.error(resp.message || '采集失败')
      return
    }
    if (!resp.data) {
      // 后端明确约定：离线/采不到时返回 code=0 + data=null，不能提示"已采集"。
      ElMessage.warning('本次未采集到数据，主机可能离线或 SSH 不可达')
      return
    }
    ElMessage.success('已采集一次')
    await loadMetrics()
  } catch (e) {
    ElMessage.error(toErrorText(e, '采集失败'))
  } finally {
    busy.value = false
  }
}

async function onAck(a: AlertItem) {
  try {
    const resp = await ackAlert(a.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message || '操作失败')
      return
    }
    ElMessage.success('已确认')
    await loadAlerts()
  } catch (e) {
    ElMessage.error(toErrorText(e, '操作失败'))
  }
}

async function onResolve(a: AlertItem) {
  try {
    const resp = await resolveAlert(a.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message || '操作失败')
      return
    }
    ElMessage.success('已标记恢复')
    await loadAlerts()
  } catch (e) {
    ElMessage.error(toErrorText(e, '操作失败'))
  }
}

function pct(v: number | null | undefined): string {
  return v === null || v === undefined ? '—' : `${v.toFixed(1)}%`
}

function fmt(v: number | null | undefined, digits = 1): string {
  return v === null || v === undefined ? '—' : v.toFixed(digits)
}

function timeText(iso: string | null | undefined): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return '—'
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

/** 给屏幕阅读器和图表下方的可见摘要用：时间范围 + 最新值。 */
const rangeText = computed(() => {
  const rows = points.value
  if (!rows.length) return ''
  const first = rows[0]!
  const last = rows[rows.length - 1]!
  return `${timeText(first.t)} 至 ${timeText(last.t)}，共 ${rows.length} 个采样点`
})

const usageSummary = computed(() => {
  const rows = points.value
  if (!rows.length) return '所选时间范围内暂无采样数据。'
  const last = rows[rows.length - 1]!
  return `${rangeText.value}；最新 CPU ${pct(last.cpu)}，内存 ${pct(last.mem)}，磁盘 ${pct(last.disk)}。`
})

const netSummary = computed(() => {
  const rows = points.value
  if (!rows.length) return '所选时间范围内暂无采样数据。'
  const last = rows[rows.length - 1]!
  return `${rangeText.value}；最新入站 ${formatRate(last.rxRate)}，出站 ${formatRate(last.txRate)}。`
})

/** 可展开数据表只放等距抽样的行，避免一次渲染几百条隐藏表格行。 */
function sampleRows<T>(rows: T[], max = 60): T[] {
  if (rows.length <= max) return rows
  const out: T[] = []
  const seen = new Set<number>()
  const step = (rows.length - 1) / (max - 1)
  for (let i = 0; i < max; i += 1) {
    const idx = Math.round(i * step)
    if (seen.has(idx)) continue
    seen.add(idx)
    out.push(rows[idx]!)
  }
  return out
}

const usageRows = computed(() =>
  sampleRows(points.value).map((p) => ({
    t: timeText(p.t),
    cpu: pct(p.cpu),
    mem: pct(p.mem),
    disk: pct(p.disk),
  })),
)

const netRows = computed(() =>
  sampleRows(points.value).map((p) => ({
    t: timeText(p.t),
    rx: formatRate(p.rxRate),
    tx: formatRate(p.txRate),
  })),
)

function onUsageToggle(e: Event) {
  usageTableOpen.value = (e.target as HTMLDetailsElement).open
}

function onNetToggle(e: Event) {
  netTableOpen.value = (e.target as HTMLDetailsElement).open
}

const METRIC_LABELS: Record<string, string> = {
  cpu: 'CPU',
  mem: '内存',
  disk: '磁盘',
  load1: '负载',
}

function metricText(m: string): string {
  return METRIC_LABELS[m] || m
}

function specText(h: Host): string {
  const parts: string[] = []
  if (h.specCpu) parts.push(`${h.specCpu} 核`)
  if (h.specMemMb) parts.push(`${Math.round(h.specMemMb / 1024)} GB 内存`)
  if (h.specDiskGb) parts.push(`${h.specDiskGb} GB 磁盘`)
  return parts.length ? parts.join(' · ') : '—'
}

// 详情页可能通过监控页链接、书签或前进/后退切换 id：不能只在 onMounted 加载一次。
watch(
  () => route.params.id,
  () => {
    fingerprintOpen.value = false
    if (hostId.value > 0) void loadAll()
  },
  { immediate: true },
)
</script>

<template>
  <div class="sk-page" :aria-busy="loading">
    <HostFingerprintDialog v-model:open="fingerprintOpen" :host="host" @saved="loadAll()" />
    <RefreshProgress :pending="loading && !!host" />
    <PanelState v-if="loading && !host && !hostError" kind="loading" title="正在读取主机详情…" />
    <Detail v-else-if="props.ridge&&!showDetails&&host" :key="host.id + (host.hostKeyFp || '')" :host="host" :allow="canOperateHost" :busy="busy" @probe="onProbe" @collect="onCollect" @advanced="showDetails=true"/>
    <template v-else>
    <nav class="host-archive-nav" aria-label="主机导航">
      <router-link to="/hosts" aria-label="返回主机管理">主机管理</router-link>
      <template v-if="props.ridge && showDetails">
        <span aria-hidden="true">/</span>
        <button type="button" aria-label="返回主机详情" @click="showDetails=false">主机详情</button>
      </template>
      <span aria-hidden="true">/</span>
      <span aria-current="page">资产档案与历史数据</span>
    </nav>
    <ResourceHeading class="host-archive-heading" :title="host?.name || '主机详情'">
      <template v-if="host" #badge>
        <span v-if="!host.hostKeyFp">待确认指纹</span>
        <PanelStatus v-else :status="host.status || 'unknown'" />
      </template>
      <template v-if="host" #meta>
        <span>{{ host.host }}:{{ host.port }}</span>
        <span v-if="host.owner">负责人 · {{ host.owner }}</span>
      </template>
      <template v-if="canOperateHost" #actions>
        <button class="sk-btn" :disabled="busy" @click="onProbe">{{ host?.hostKeyFp ? '探测可达性' : '核对 SSH 指纹' }}</button>
        <button class="sk-btn sk-btn-primary" :disabled="busy" @click="onCollect">立即采集</button>
      </template>
    </ResourceHeading>

    <div class="sk-body">
      <PanelState
        v-if="hostError"
        kind="error"
        title="主机信息读取失败"
        :message="hostError"
        @retry="loadHost()"
      />

      <PanelCard
        v-else-if="host"
        title="资产信息"
        :hint="host.username ? '连接账号 · ' + host.username : undefined"
        tight
      >
        <div class="meta-grid">
          <div class="meta"><span class="k">系统</span><span>{{ host.osDesc || '未探测' }}</span></div>
          <div class="meta"><span class="k">环境</span><span>{{ host.env || '—' }}</span></div>
          <div class="meta"><span class="k">机房</span><span>{{ host.room || '—' }}</span></div>
          <div class="meta"><span class="k">负责人</span><span>{{ host.owner || '—' }}</span></div>
          <div class="meta"><span class="k">规格</span><span>{{ specText(host) }}</span></div>
          <div class="meta"><span class="k">到期</span><span>{{ host.expireAt || '长期' }}</span></div>
          <div class="meta">
            <span class="k">最近探测</span>
            <span>{{ host.lastCheckAt ? timeText(host.lastCheckAt) : '尚未探测' }}</span>
          </div>
          <div class="meta"><span class="k">登记人</span><span>{{ host.createdBy || '历史数据' }}</span></div>
        </div>
        <p v-if="host.tags" class="tags">
          <el-tag v-for="t in host.tags.split(',')" :key="t" size="small" effect="plain">{{ t }}</el-tag>
        </p>
        <p v-if="host.lastCheckError" class="err">{{ host.lastCheckError }}</p>
      </PanelCard>

      <PanelState
        v-else-if="!loading"
        kind="empty"
        title="暂无资产信息"
        sub="无法读取该主机信息，可能已被删除。"
      />

      <PanelCard title="资源使用率" tight>
        <template #actions>
          <ModuleTabs v-model="rangeTab" class="range-tabs" :tabs="rangeTabs" aria-label="时间范围" />
        </template>

        <PanelState
          v-if="metricsError"
          kind="error"
          title="指标读取失败"
          :message="metricsError"
          @retry="loadMetrics()"
        />

        <PanelState v-else-if="metricsLoading && !series" kind="loading" title="正在读取指标…" />

        <template v-else>
          <div class="legend">
            <span v-for="s in usageLast" :key="s.key" class="legend-item">
              <span
                class="legend-line"
                :style="{ borderTopColor: s.color, borderTopStyle: s.dash ? 'dashed' : 'solid' }"
              />
              {{ s.label }}
              <b>{{ pct(s.value) }}</b>
            </span>
          </div>
          <p class="chart-summary">{{ usageSummary }}</p>
          <p class="chart-scroll-hint">图表较宽，可左右滑动查看完整时间轴</p>
          <div
            class="chart-scroll"
            role="region"
            aria-label="资源使用率图表，可横向滚动查看完整时间轴"
            tabindex="0"
          >
            <svg
              :viewBox="`0 0 ${usage.W} ${usage.H}`"
              class="chart"
              preserveAspectRatio="none"
              role="img"
              aria-labelledby="usage-title usage-desc"
              focusable="false"
            >
              <title id="usage-title">主机资源使用率趋势</title>
              <desc id="usage-desc">{{ usageSummary }}</desc>
              <line
                v-for="g in usageGrid"
                :key="`ug-${g.value}`"
                :x1="usage.PAD.l"
                :x2="usage.W - usage.PAD.r"
                :y1="g.y"
                :y2="g.y"
                class="grid"
              />
              <text
                v-for="g in usageGrid"
                :key="`ut-${g.value}`"
                :x="usage.PAD.l - 8"
                :y="g.y + 4"
                class="axis"
                text-anchor="end"
              >
                {{ g.value.toFixed(0) }}
              </text>
              <text
                v-for="l in usageLabels"
                :key="`ux-${l.label}-${l.x}`"
                :x="l.x"
                :y="usage.H - 8"
                class="axis"
                text-anchor="middle"
              >
                {{ l.label }}
              </text>
              <g v-for="l in usageLines" :key="l.key">
                <path
                  :d="l.d"
                  fill="none"
                  :stroke="l.color"
                  :stroke-dasharray="l.dash"
                  stroke-width="1.8"
                  stroke-linejoin="round"
                  vector-effect="non-scaling-stroke"
                />
                <circle
                  v-for="(d, i) in l.dots"
                  :key="i"
                  :cx="d.x"
                  :cy="d.y"
                  r="2.5"
                  :fill="l.color"
                />
              </g>
              <text
                v-if="usageEmpty"
                :x="usage.W / 2"
                :y="usage.H / 2"
                class="chart-empty"
                text-anchor="middle"
              >
                还没有采样数据
              </text>
            </svg>
          </div>

          <details class="chart-data" @toggle="onUsageToggle">
            <summary>查看资源使用率数据表</summary>
            <table v-if="usageTableOpen" class="data-table">
              <caption>{{ usageSummary }}</caption>
              <thead>
                <tr>
                  <th scope="col">时间</th>
                  <th scope="col">CPU</th>
                  <th scope="col">内存</th>
                  <th scope="col">磁盘</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(r, i) in usageRows" :key="i">
                  <th scope="row">{{ r.t }}</th>
                  <td>{{ r.cpu }}</td>
                  <td>{{ r.mem }}</td>
                  <td>{{ r.disk }}</td>
                </tr>
              </tbody>
            </table>
          </details>
        </template>
      </PanelCard>

      <PanelCard title="网络吞吐" tight>
        <PanelState
          v-if="metricsError"
          kind="error"
          title="指标读取失败"
          :message="metricsError"
          @retry="loadMetrics()"
        />

        <PanelState v-else-if="metricsLoading && !series" kind="loading" title="正在读取指标…" />

        <template v-else>
          <div class="legend">
            <span v-for="s in netLast" :key="s.key" class="legend-item">
              <span
                class="legend-line"
                :style="{ borderTopColor: s.color, borderTopStyle: s.dash ? 'dashed' : 'solid' }"
              />
              {{ s.label }}
              <b>{{ formatRate(s.value) }}</b>
            </span>
          </div>
          <p class="chart-summary">{{ netSummary }}</p>
          <p class="chart-scroll-hint">图表较宽，可左右滑动查看完整时间轴</p>
          <div
            class="chart-scroll"
            role="region"
            aria-label="网络吞吐图表，可横向滚动查看完整时间轴"
            tabindex="0"
          >
            <svg
              :viewBox="`0 0 ${net.W} ${net.H}`"
              class="chart"
              preserveAspectRatio="none"
              role="img"
              aria-labelledby="net-title net-desc"
              focusable="false"
            >
              <title id="net-title">主机网络吞吐趋势</title>
              <desc id="net-desc">{{ netSummary }}</desc>
              <line
                v-for="g in netGrid"
                :key="`ng-${g.value}`"
                :x1="net.PAD.l"
                :x2="net.W - net.PAD.r"
                :y1="g.y"
                :y2="g.y"
                class="grid"
              />
              <text
                v-for="g in netGrid"
                :key="`nt-${g.value}`"
                :x="net.PAD.l - 8"
                :y="g.y + 4"
                class="axis"
                text-anchor="end"
              >
                {{ formatRate(g.value) }}
              </text>
              <text
                v-for="l in netLabels"
                :key="`nx-${l.label}-${l.x}`"
                :x="l.x"
                :y="net.H - 8"
                class="axis"
                text-anchor="middle"
              >
                {{ l.label }}
              </text>
              <g v-for="l in netLines" :key="l.key">
                <path
                  :d="l.d"
                  fill="none"
                  :stroke="l.color"
                  :stroke-dasharray="l.dash"
                  stroke-width="1.8"
                  stroke-linejoin="round"
                  vector-effect="non-scaling-stroke"
                />
                <circle
                  v-for="(d, i) in l.dots"
                  :key="i"
                  :cx="d.x"
                  :cy="d.y"
                  r="2.5"
                  :fill="l.color"
                />
              </g>
              <text
                v-if="netEmpty"
                :x="net.W / 2"
                :y="net.H / 2"
                class="chart-empty"
                text-anchor="middle"
              >
                还没有采样数据
              </text>
            </svg>
          </div>

          <details class="chart-data" @toggle="onNetToggle">
            <summary>查看网络吞吐数据表</summary>
            <table v-if="netTableOpen" class="data-table">
              <caption>{{ netSummary }}</caption>
              <thead>
                <tr>
                  <th scope="col">时间</th>
                  <th scope="col">入站</th>
                  <th scope="col">出站</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(r, i) in netRows" :key="i">
                  <th scope="row">{{ r.t }}</th>
                  <td>{{ r.rx }}</td>
                  <td>{{ r.tx }}</td>
                </tr>
              </tbody>
            </table>
          </details>
        </template>
      </PanelCard>

      <PanelCard title="告警记录" :hint="`${alerts.length} 条 · 最近 30 条`" flush>
        <PanelState
          v-if="alertsError"
          kind="error"
          title="告警记录读取失败"
          :message="alertsError"
          @retry="loadAlerts()"
        />

        <el-table v-else :data="alerts" empty-text="当前主机暂无历史告警记录">
          <el-table-column label="最近一次" min-width="140">
            <template #default="{ row }">{{ timeText(row.lastAt) }}</template>
          </el-table-column>
          <el-table-column label="级别" width="90">
            <template #default="{ row }">
              <el-tag :type="row.level === 'critical' ? 'danger' : 'warning'" size="small">
                {{ priorityText(row) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="ruleName" label="规则" min-width="160" />
          <el-table-column label="触发值 / 阈值" min-width="160">
            <template #default="{ row }">
              {{ metricText(row.metric) }} {{ fmt(row.value) }}{{ ['cpu', 'mem', 'disk'].includes(row.metric) ? '%' : '' }} / {{ fmt(row.threshold) }}{{ ['cpu', 'mem', 'disk'].includes(row.metric) ? '%' : '' }}
            </template>
          </el-table-column>
          <el-table-column label="次数" width="80">
            <template #default="{ row }">{{ row.fireCount }}</template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <PanelStatus :status="row.status" />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="140" align="right">
            <template #default="{ row }">
              <div v-if="row.status !== 'resolved'" class="row-acts">
                <button class="link-btn" @click="onAck(row)">确认</button>
                <button class="link-btn" @click="onResolve(row)">恢复</button>
              </div>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
        </el-table>
      </PanelCard>
    </div>
    </template>
  </div>
</template>

<style scoped>
.host-archive-nav {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 10px;
  margin-bottom: 12px;
  font-size: 13px;
  color: var(--text-muted);
}

.host-archive-nav a,
.host-archive-nav button {
  font: inherit;
  color: var(--accent);
  background: none;
  border: 0;
  padding: 4px 0;
  cursor: pointer;
}

.host-archive-nav :is(a,button):hover { text-decoration: underline; }
.sk-page > .host-archive-heading { margin-block-end: var(--rz-gap, 16px); }
.host-archive-heading :deep(h1) { overflow-wrap: anywhere; }

/* 时间范围是筛选而不是模块页签：沿用 ModuleTabs 的样式，但收窄到不进占半条工具区。
   class 会合并到组件根节点（同时也是 .p-tabs），所以这两条直接写在本节点上 */
.range-tabs {
  padding: 3px;
  box-shadow: none;
}

.range-tabs :deep(.p-tab) {
  min-width: 0;
  height: 30px;
  padding: 0 12px;
  font-size: 13px;
}

.meta-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px 18px;
}

@media (max-width: 900px) {
  .meta-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.meta {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: var(--fs-sm);
  min-width: 0;
}

.meta .k {
  color: var(--text-faint);
  font-size: var(--fs-xs);
}

.meta span:last-child {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.muted {
  color: var(--text-faint);
}

.tags {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin: 12px 0 0;
}

.err {
  margin: 10px 0 0;
  font-size: var(--fs-sm);
  color: var(--danger);
}

/* 告警行内操作：与进程页同一套文字按钮 */
.row-acts {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
}

.legend {
  display: flex;
  gap: 18px;
  flex-wrap: wrap;
  margin: 4px 0 10px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.legend-line {
  width: 14px;
  height: 0;
  border-top-width: 2px;
  display: inline-block;
}

.legend-item b {
  color: var(--text);
  font-family: var(--font-mono);
  font-weight: 600;
}

.chart-summary {
  margin: 0 0 6px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  line-height: 1.7;
}

.chart-scroll-hint {
  display: none;
  margin: 0 0 6px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.chart-scroll {
  overflow-x: auto;
  overflow-y: hidden;
  -webkit-overflow-scrolling: touch;
}

.chart-scroll:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

.chart {
  width: 100%;
  height: auto;
  display: block;
}
@media (max-width: 900px) {
  .chart {
    min-width: 1020px;
  }

  .chart-scroll-hint {
    display: block;
  }
}

.chart-data {
  margin-top: 10px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.chart-data summary {
  cursor: pointer;
  color: var(--accent);
}

.data-table {
  width: 100%;
  margin-top: 8px;
  border-collapse: collapse;
  font-size: var(--fs-xs);
}

.data-table caption {
  padding: 4px 0 8px;
  text-align: left;
  color: var(--text-muted);
}

.data-table th,
.data-table td {
  padding: 4px 8px;
  border-bottom: 1px solid var(--border-faint);
  text-align: left;
  white-space: nowrap;
}

.data-table thead th {
  color: var(--text-faint);
  font-weight: 500;
}

.grid {
  stroke: var(--border);
  stroke-width: 1;
  stroke-dasharray: 3 4;
}

.axis {
  fill: var(--text-faint);
  font-size: var(--fs-2xs);
}

.chart-empty {
  fill: var(--text-faint);
  font-size: 13px;
}
</style>

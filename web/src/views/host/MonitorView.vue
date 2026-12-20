<script setup lang="ts">
import '@/styles/pages/monitor.css'
import HostSetupLink from '@/components/HostSetupLink.vue'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { requestedHost } from '@/composables/useHostRoute'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { listHosts, type Host } from '@/api/host'
import { toErrorText } from '@/api/http'
import { clearMetricHistory, exportMetricHistory, getMetricHistory, getMetricSettings, updateMetricSettings, type MetricHistory, type MetricSettings, type MetricSettingsView, type MetricQuery, type MetricExportKind, type MetricExportFormat } from '@/api/metric'
import { saveDownload } from '@/utils/apiDownload'
import { formatRate, type ChartSeries } from '@/composables/useMetricChart'
import { getDisks, getHostStatusDetails, humanMemory, type DiskItem, type HostStatusDetails } from '@/api/hostinfo'
import MonitorWallView from './MonitorWallView.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import MetricHistoryChart from '@/components/monitor/MetricHistoryChart.vue'
import HostStatusPopover from '@/components/HostStatusPopover.vue'

const route = useRoute()
const tabs = [{ key: 'monitor', label: '监控' }, { key: 'export', label: '导出' }, { key: 'settings', label: '设置' }]
const tab = ref('monitor')
const hosts = ref<Host[]>([])
const hostId = ref<number>()
const hostsLoading = ref(false)
const hostsError = ref('')
const hostName = computed(() => hosts.value.find((host) => host.id === hostId.value)?.name || '')
let hostsSeq = 0
let hostEpoch = 0
let historySeq = 0
let settingsSeq = 0
let alive = true

const windowHours = ref(6)
const chartView = ref('usage')
const chartViews = [{ id: 'usage', label: '资源使用率' }, { id: 'load', label: '系统负载' }, { id: 'disk', label: '磁盘 I/O' }, { id: 'network', label: '网络流量' }]
function currentRange(hours: number) { const end = new Date(); return [new Date(end.getTime() - hours * 3600000), end] }
const timeRange = ref<Date[]>(currentRange(6))
const history = ref<MetricHistory | null>(null)
const historyLoading = ref(false)
const historyError = ref('')
const disk = ref('all')
const network = ref('all')
const settings = ref<MetricSettings>({ enabled: true, retentionDays: 7, intervalSeconds: 10, disk: 'all', network: 'all' })
const metadata = ref<MetricSettingsView | null>(null)
const settingsLoading = ref(false)
const settingsLoaded = ref(false)
const settingsError = ref('')
const saving = ref(false)
const clearing = ref(false)
const exporting = ref(false)
const exportError = ref('')
const exportMetrics = ref<MetricExportKind[]>(['cpu', 'mem', 'load'])
const exportFormat = ref<MetricExportFormat>('csv')
let downloadController: AbortController | undefined
const busy = computed(() => saving.value || clearing.value || exporting.value)
const canEdit = computed(() => settingsLoaded.value && metadata.value?.canManage === true)
const networks = computed(() => [...new Set([...(metadata.value?.networks || []), ...(history.value?.networks || [])])])
const disks = computed(() => [...new Set([...(metadata.value?.disks || []), ...(history.value?.disks || [])])])

const partitions = ref<DiskItem[]>([])
const partitionsError = ref('')
const partitionsLoading = ref(false)
let diskRequest = 0
async function loadPartitions() {
  const request = ++diskRequest
  const target = hostId.value
  partitions.value = []
  partitionsError.value = ''
  partitionsLoading.value = !!target && tab.value === 'monitor'
  if (!partitionsLoading.value || !target) return
  try {
    const result = await getDisks(target)
    if (!alive || request !== diskRequest) return
    if (result.code !== 0 || !result.data) throw new Error(result.message || '磁盘信息不可用')
    partitions.value = result.data.partitions || []
  } catch (error) {
    if (alive && request === diskRequest) partitionsError.value = toErrorText(error, '读取磁盘分区失败')
  } finally {
    if (alive && request === diskRequest) partitionsLoading.value = false
  }
}
watch([hostId, tab], loadPartitions)
const latestSample = computed(() => history.value?.points.at(-1))
const statusDetails = ref<HostStatusDetails | null>(null), statusError = ref(''), statusLoading = ref(false), statusReadAt = ref('')
let statusRequest = 0
async function loadStatus() {
  const request = ++statusRequest, target = hostId.value
  statusDetails.value = null; statusError.value = ''; statusReadAt.value = ''
  statusLoading.value = !!target && tab.value === 'monitor'
  if (!target || !statusLoading.value) return
  try {
    const result = await getHostStatusDetails(target)
    if (!alive || request !== statusRequest) return
    if (result.code !== 0 || !result.data) throw Error(result.message || '状态读取失败')
    statusDetails.value = result.data; statusReadAt.value = new Date().toLocaleTimeString()
  } catch (error) { if (alive && request === statusRequest) statusError.value = toErrorText(error, '状态读取失败') }
  finally { if (alive && request === statusRequest) statusLoading.value = false }
}
watch([hostId, tab], loadStatus)
const finite = (n: unknown): n is number => typeof n === 'number' && Number.isFinite(n) && n >= 0
const measuredCores = computed(() => { const value = statusDetails.value?.cpu?.logicalCores; return finite(value) && value > 0 ? value : null })
const measuredCpu = computed(() => {
  const values = statusDetails.value?.cpu?.usage
  return values?.length && values.length === measuredCores.value && values.every(finite) ? values.reduce<number>((sum, value) => sum + (value ?? 0), 0) / values.length : null
})
const resourcePercent = (used: unknown, total: unknown) => finite(used) && finite(total) && total > 0 ? used / total * 100 : null
const bytesLabel = (value: unknown) => finite(value) ? humanMemory(value / 1024) : '—'
const statusRings = computed(() => {
  const data = statusDetails.value, cores = measuredCores.value
  const load = data?.cpu?.load1
  const root = data?.disk?.mount === '/' ? data.disk : null
  return [
    { key: 'load', label: '负载', percent: finite(load) && cores ? load / cores * 100 : null, detail: `1 分钟 ${finite(load) ? load.toFixed(2) : '—'} / ${cores ?? '—'} 逻辑核心`, secondary: `5 / 15 分钟 ${finite(data?.cpu?.load5) ? data.cpu.load5.toFixed(2) : '—'} / ${finite(data?.cpu?.load15) ? data.cpu.load15.toFixed(2) : '—'}` },
    { key: 'cpu', label: 'CPU', percent: measuredCpu.value, detail: `${cores ?? '—'} 逻辑核心`, secondary: finite(data?.cpu?.frequencyMHz) ? `${data.cpu.frequencyMHz.toFixed(0)} MHz` : '频率未知' },
    { key: 'memory', label: '内存', percent: resourcePercent(data?.memory?.used, data?.memory?.total), detail: `${bytesLabel(data?.memory?.used)} / ${bytesLabel(data?.memory?.total)}`, secondary: `可用 ${bytesLabel(data?.memory?.available)}` },
    { key: 'root', label: '根分区 /', percent: root ? resourcePercent(root.used, root.used + root.available) : null, detail: `${bytesLabel(root?.used)} / ${bytesLabel(root?.total)}`, secondary: root?.device || '根分区未知' },
  ]
})
const ringLabel = (value: number | null) => value === null ? '—' : `${value.toFixed(1)}%`
const ringFill = (value: number | null) => value === null ? 0 : Math.min(100, Math.max(0, value))
const chosenMetrics = ref(['cpu','mem','disk'])
function toggleMetric(key: string) {
  if (chosenMetrics.value.includes(key)) {
    if (chosenMetrics.value.length > 1) chosenMetrics.value = chosenMetrics.value.filter(k => k !== key)
  } else chosenMetrics.value = [...chosenMetrics.value,key]
}

const loadLines: ChartSeries[] = [{ key: 'load1', label: '1 分钟', color: 'var(--chart-blue, #4c72ec)' }, { key: 'load5', label: '5 分钟', color: 'var(--chart-teal, #73b49a)', dash: '7 3' }, { key: 'load15', label: '15 分钟', color: 'var(--chart-amber, #c9a25c)', dash: '2 3' }]
const cpuLines: ChartSeries[] = [{ key: 'cpu', label: 'CPU', color: 'var(--chart-blue, #4c72ec)' }]
const memoryLines: ChartSeries[] = [{ key: 'mem', label: '内存', color: 'var(--chart-teal, #73b49a)' }]
const usageLines: ChartSeries[] = [...cpuLines, ...memoryLines, { key: 'disk', label: '磁盘', color: 'var(--chart-amber, #a35808)', dash: '6 3' }]
const diskLines: ChartSeries[] = [{ key: 'diskReadRate', label: '读取', color: 'var(--chart-blue, #4c72ec)' }, { key: 'diskWriteRate', label: '写入', color: 'var(--chart-amber, #c9a25c)', dash: '6 3' }]
const networkLines: ChartSeries[] = [{ key: 'txRate', label: '上行', color: 'var(--chart-teal, #73b49a)' }, { key: 'rxRate', label: '下行', color: 'var(--chart-blue, #4c72ec)', dash: '6 3' }]

function applyRouteHost() {
  const wanted = requestedHost(route.query)
  hostsError.value = ''
  if (wanted !== undefined && !hosts.value.some((host) => host.id === wanted)) {
    hostId.value = undefined
    hostsError.value = '无权访问指定主机，或主机已不存在'
    return
  }
  hostId.value = wanted || (hosts.value.some((host) => host.id === hostId.value) ? hostId.value : hosts.value[0]?.id)
}

async function loadHosts() {
  const seq = ++hostsSeq
  hostsLoading.value = true
  hostsError.value = ''
  try {
    const result = await listHosts()
    if (!alive || seq !== hostsSeq) return
    if (result.code !== 0) throw new Error(result.message || '读取主机列表失败')
    hosts.value = result.data || []
    applyRouteHost()
  } catch (error) {
    if (alive && seq === hostsSeq) hostsError.value = toErrorText(error, '读取主机列表失败')
  } finally {
    if (alive && seq === hostsSeq) hostsLoading.value = false
  }
}

async function loadSettings() {
  const target = hostId.value
  const epoch = hostEpoch
  const seq = ++settingsSeq
  if (!target) return
  settingsLoaded.value = false
  settingsLoading.value = true
  settingsError.value = ''
  try {
    const result = await getMetricSettings(target)
    if (!alive || epoch !== hostEpoch || seq !== settingsSeq) return
    if (result.code !== 0 || !result.data) throw new Error(result.message || '读取监控设置失败')
    metadata.value = result.data
    settings.value = { ...result.data.settings }
    disk.value = result.data.settings.disk
    network.value = result.data.settings.network
    settingsLoaded.value = true
  } catch (error) {
    if (alive && epoch === hostEpoch && seq === settingsSeq) settingsError.value = toErrorText(error, '读取监控设置失败')
  } finally {
    if (alive && epoch === hostEpoch && seq === settingsSeq) settingsLoading.value = false
  }
}

function queryWindow(): MetricQuery | null {
  if (windowHours.value) timeRange.value = currentRange(windowHours.value)
  const [start, end] = timeRange.value || []
  if (!start || !end || !Number.isFinite(start.getTime()) || !Number.isFinite(end.getTime()) || start >= end || end.getTime() - start.getTime() > 7 * 86400000) return null
  return { start: start.toISOString(), end: end.toISOString(), disk: disk.value, network: network.value }
}

async function loadHistory() {
  const seq = ++historySeq
  const epoch = hostEpoch
  const target = hostId.value
  history.value = null
  historyError.value = ''
  historyLoading.value = false
  if (!target) return
  const query = queryWindow()
  if (!query) { historyError.value = '请选择开始时间早于结束时间、且不超过 7 天的范围'; return }
  historyLoading.value = true
  try {
    const result = await getMetricHistory(target, query)
    if (!alive || epoch !== hostEpoch || seq !== historySeq) return
    if (result.code !== 0) throw new Error(result.message || '读取监控历史失败')
    history.value = result.data
  } catch (error) {
    if (alive && epoch === hostEpoch && seq === historySeq) historyError.value = toErrorText(error, '读取监控历史失败')
  } finally {
    if (alive && epoch === hostEpoch && seq === historySeq) historyLoading.value = false
  }
}

watch(hostId, async () => {
  const epoch = ++hostEpoch
  historySeq++
  settingsSeq++
  downloadController?.abort()
  hostsError.value = ''
  history.value = null
  metadata.value = null
  historyError.value = ''
  settingsError.value = ''
  exportError.value = ''
  settingsLoaded.value = false
  historyLoading.value = false
  settingsLoading.value = false
  disk.value = 'all'
  network.value = 'all'
  if (!hostId.value) return
  await loadSettings()
  if (!alive || epoch !== hostEpoch) return
  if (tab.value === 'monitor') await loadHistory()
}, { flush: 'sync' })
watch(() => route.name === 'monitor' ? requestedHost(route.query) : undefined, () => {
  if (route.name === 'monitor' && hosts.value.length) applyRouteHost()
})
watch(tab, (value) => { if (value === 'monitor' && hostId.value && !settingsLoading.value) void loadHistory() })
function customRange() { windowHours.value = 0; if (tab.value === 'monitor') void loadHistory() }
function quickRange() { if (windowHours.value && tab.value === 'monitor') void loadHistory() }

async function saveSettings() {
  if (!canEdit.value || busy.value || !hostId.value) return
  const target = hostId.value
  const epoch = hostEpoch
  const body = { ...settings.value }
  saving.value = true
  try {
    const result = await updateMetricSettings(target, body)
    if (!alive || epoch !== hostEpoch) return
    if (result.code !== 0) throw new Error(result.message || '保存监控设置失败')
    settings.value = { ...result.data }
    disk.value = result.data.disk
    network.value = result.data.network
    ElMessage.success('监控设置已保存')
  } catch (error) {
    if (alive && epoch === hostEpoch) ElMessage.error(toErrorText(error, '保存监控设置失败'))
  } finally { saving.value = false }
}

async function clearHistory() {
  if (!canEdit.value || busy.value || !hostId.value) return
  const target = hostId.value
  const epoch = hostEpoch
  const name = hostName.value
  try {
    await ElMessageBox.confirm(`清空「${name}」的全部监控历史？删除后无法恢复。`, '清空监控记录', { type: 'warning', confirmButtonText: '清空', cancelButtonText: '取消' })
  } catch { return }
  if (!alive || epoch !== hostEpoch || busy.value) return
  clearing.value = true
  try {
    const result = await clearMetricHistory(target)
    if (!alive || epoch !== hostEpoch) return
    if (result.code !== 0) throw new Error(result.message || '清空监控记录失败')
    historySeq++
    history.value = null
    ElMessage.success(`已清空「${name}」的监控记录`)
  } catch (error) {
    if (alive && epoch === hostEpoch) ElMessage.error(toErrorText(error, '清空监控记录失败'))
  } finally { clearing.value = false }
}

async function exportHistory() {
  if (!hostId.value || busy.value) return
  exportError.value = ''
  const query = queryWindow()
  if (!query) { exportError.value = '时间范围须有效且不超过 7 天'; return }
  if (!exportMetrics.value.length) { exportError.value = '至少选择一个导出指标'; return }
  const target = hostId.value
  const epoch = hostEpoch
  const picked = [...exportMetrics.value]
  const format = exportFormat.value
  const controller = new AbortController()
  downloadController = controller
  exporting.value = true
  try {
    const file = await exportMetricHistory(target, query, picked, format, controller.signal)
    if (alive && epoch === hostEpoch) saveDownload(file)
  } catch (error) {
    if (!controller.signal.aborted && alive && epoch === hostEpoch) exportError.value = toErrorText(error, '导出监控数据失败')
  } finally { exporting.value = false }
}

onMounted(loadHosts)
onBeforeUnmount(() => { alive = false; hostsSeq++; hostEpoch++; historySeq++; settingsSeq++; downloadController?.abort() })
</script>

<template>
  <div class="sk-page monitor-page">
    <ResourceHeading :title="hostName ? '实时监控 · ' + hostName : '资源监控'">
      <template #meta>
        <span v-if="settingsLoaded">采样间隔 {{ settings.intervalSeconds }} 秒</span>
        <span v-else-if="hostName">{{ hostName }} · 实时采集平均负载、CPU、内存、磁盘 I/O 与网络流量</span>
        <span v-else>实时采集与导出主机系统资源监控指标</span>
      </template>
      <template v-if="hosts.length" #actions>
        <select v-model="tab" class="monitor-section" aria-label="主机监控分区"><option v-for="item in tabs" :key="item.key" :value="item.key">{{ item.label }}</option></select>
        <HostSelect
          v-model="hostId"
          :hosts="hosts"
          aria-label="选择监控主机"
          placeholder="请选择主机"
          :loading="hostsLoading"
          :disabled="busy"
          class="monitor-host"
        />
          <div v-if="tab === 'monitor'" class="monitor-time-buttons" role="group" aria-label="时间范围">
            <button v-for="hours in [1,6,24]" :key="hours" type="button" :aria-pressed="windowHours === hours" :disabled="exporting" @click="windowHours = hours; quickRange()">{{ hours }}h</button>
          </div>
        <details v-if="hostId && tab === 'monitor'" class="monitor-period">
          <summary>自定义时间</summary>
          <div class="monitor-period-fields">
          <el-select v-model="windowHours" aria-label="快捷时间范围" class="monitor-preset" :disabled="exporting" @change="quickRange"><el-option label="自定义" :value="0" /><el-option label="近 1 小时" :value="1" /><el-option label="近 6 小时" :value="6" /><el-option label="近 24 小时" :value="24" /><el-option label="近 7 天" :value="168" /></el-select>
          <el-date-picker v-model="timeRange" type="datetimerange" format="YYYY-MM-DD HH:mm" start-placeholder="开始时间" end-placeholder="结束时间" range-separator="至" :clearable="false" :disabled="exporting" class="monitor-range" @change="customRange" />
          </div>
        </details>
        <button v-if="hostId && tab === 'monitor'" type="button" class="sk-btn" :disabled="historyLoading || settingsLoading || statusLoading" @click="loadHistory(); loadPartitions(); loadStatus()">刷新</button>
      </template>
    </ResourceHeading>
    
    <PanelState v-if="hostsError" kind="error" title="读取主机失败" :message="hostsError" @retry="loadHosts" />
    <PanelState v-else-if="hostsLoading" kind="loading" title="正在读取主机…" />
    <PanelState v-else-if="!hostId" kind="empty" title="暂无可管理的主机" message="接入主机后，可查看 CPU、内存、磁盘和网络的使用趋势。" icon="server">
        <HostSetupLink />
      </PanelState>
    <template v-else>
      <PanelCard v-if="tab === 'export'" toolbar class="monitor-range-card">
        <template #leading>
          <el-select v-model="windowHours" aria-label="快捷时间范围" class="monitor-preset" :disabled="exporting" @change="quickRange"><el-option label="自定义" :value="0" /><el-option label="近 1 小时" :value="1" /><el-option label="近 6 小时" :value="6" /><el-option label="近 24 小时" :value="24" /><el-option label="近 7 天" :value="168" /></el-select>
          <el-date-picker v-model="timeRange" type="datetimerange" format="YYYY-MM-DD HH:mm" start-placeholder="开始时间" end-placeholder="结束时间" range-separator="至" :clearable="false" :disabled="exporting" class="monitor-range" @change="customRange" />
        </template>
      </PanelCard>
      <div v-if="tab === 'monitor'" class="monitor-live-layout">
        <section class="monitor-detail" aria-label="所选主机监控">
        <PanelCard title="状态" class="monitor-status-card" :hint="statusLoading ? '正在读取…' : statusReadAt ? '读取于 ' + statusReadAt : ''">
          <div class="monitor-status-rings">
            <div v-for="ring in statusRings" :key="ring.key" class="monitor-status-item" :data-metric="ring.key">
              <HostStatusPopover :key="hostId + '/' + ring.key" :kind="ring.key === 'memory' ? 'mem' : ring.key === 'root' ? 'disk' : ring.key === 'load' ? 'load' : 'cpu'" :hosts="[{ hostId: hostId!, name: hostName }]" :snapshot="statusDetails" :snapshot-loading="statusLoading" :snapshot-error="statusError" @refresh="loadStatus">
              <div class="monitor-status-ring" role="img" :aria-label="ring.label + ' ' + (ring.percent === null ? '未知' : ringLabel(ring.percent))">
                <svg viewBox="0 0 120 120" aria-hidden="true">
                  <circle class="monitor-ring-inner" cx="60" cy="60" r="42" />
                  <circle class="monitor-ring-track" cx="60" cy="60" r="51" />
                  <circle v-if="ring.percent !== null && ring.percent > 0" class="monitor-ring-fill" cx="60" cy="60" r="51"
                    pathLength="100" :stroke-dasharray="ringFill(ring.percent) + ' 100'" />
                </svg>
                <div class="monitor-ring-center"><strong>{{ ringLabel(ring.percent) }}</strong><span>{{ ring.label }}</span></div>
              </div>
              </HostStatusPopover>
              <p>{{ ring.detail }}</p><small>{{ ring.secondary }}</small>
            </div>
          </div>
          <p v-if="statusError" class="monitor-status-error" role="alert">{{ statusError }} <button type="button" class="link-btn" @click="loadStatus">重试状态读取</button></p>
        </PanelCard>
        <PanelState v-if="historyError" kind="error" title="监控历史读取失败" :message="historyError" @retry="loadHistory" />
        <PanelState v-else-if="historyLoading || settingsLoading" kind="loading" title="正在读取监控数据…" />
        <div v-else-if="history" class="monitor-charts">
          <div class="monitor-series-switch" role="group" aria-label="监控图表">
            <button v-for="v in chartViews" :key="v.id" type="button" :aria-pressed="chartView === v.id" @click="chartView = v.id">{{ v.label }}</button>
          </div>
          <div v-if="chartView === 'usage'" class="monitor-metrics" role="group" aria-label="显示指标">
            <span>显示指标</span>
            <label v-for="line in usageLines" :key="line.key"><input type="checkbox" :checked="chosenMetrics.includes(line.key)" :disabled="chosenMetrics.length === 1 && chosenMetrics[0] === line.key" @change="toggleMetric(line.key)" />{{ line.label }}</label>
          </div>
          <MetricHistoryChart v-if="chartView === 'usage'" title="CPU / 内存 / 磁盘使用率趋势" class="monitor-usage" :points="history.points" :series="usageLines.filter(line => chosenMetrics.includes(line.key))" unit="percent" />
          <MetricHistoryChart v-if="chartView === 'load'" title="平均负载" :points="history.points" :series="loadLines" class="monitor-load" />
          
          
          <MetricHistoryChart v-if="chartView === 'disk'" title="磁盘 I/O" :points="history.points" :series="diskLines" unit="rate"><template #controls><el-select v-model="disk" aria-label="监控磁盘" class="monitor-device" @change="loadHistory"><el-option label="所有磁盘" value="all" /><el-option v-for="name in disks" :key="name" :label="name" :value="name" /></el-select></template></MetricHistoryChart>
          <MetricHistoryChart v-if="chartView === 'network'" title="网络" :points="history.points" :series="networkLines" unit="rate"><template #controls><el-select v-model="network" aria-label="监控网卡" class="monitor-device" @change="loadHistory"><el-option label="所有网卡" value="all" /><el-option v-for="name in networks" :key="name" :label="name" :value="name" /></el-select></template></MetricHistoryChart>
          <PanelCard title="磁盘与网卡" class="monitor-resource-card">
            <table class="monitor-samples"><thead><tr><th>磁盘 / 网卡</th><th>用量 / 接收</th><th>使用率 / 发送</th><th>来源</th></tr></thead>
              <tbody>
                <tr v-for="part in partitions" :key="part.filesystem + ':' + part.mountedOn">
                  <td>{{ part.mountedOn }} <small>{{ part.filesystem }}</small></td>
                  <td>{{ part.used }} / {{ part.size }}</td><td>{{ part.usePercent == null ? '—' : part.usePercent + '%' }}</td><td>{{ part.fsType || '磁盘' }}</td>
                </tr>
                <tr v-if="partitionsLoading || partitionsError || !partitions.length"><td colspan="4">{{ partitionsLoading ? '正在读取磁盘分区…' : partitionsError || '尚无磁盘分区数据' }} <button v-if="partitionsError" type="button" class="link-btn" @click="loadPartitions">重试</button></td></tr>
                <tr><td>{{ history.network === 'all' ? '全部网卡' : history.network }}</td>
                  <td>{{ latestSample?.rxRate == null ? '—' : formatRate(latestSample.rxRate) }}</td>
                  <td>{{ latestSample?.txRate == null ? '—' : formatRate(latestSample.txRate) }}</td><td>最新采样</td>
                </tr>
              </tbody>
            </table>
          </PanelCard>
          <PanelCard v-if="history.points.length" title="最近采样" class="monitor-sample-card">
            <table class="monitor-samples"><thead><tr><th>采样时间</th><th>CPU</th><th>内存</th><th>磁盘</th><th>1 分钟负载</th></tr></thead>
              <tbody><tr v-for="sample in history.points.slice(-5).reverse()" :key="sample.t">
                <td>{{ sample.t }}</td><td>{{ sample.cpu == null ? '—' : sample.cpu.toFixed(1) + '%' }}</td>
                <td>{{ sample.mem == null ? '—' : sample.mem.toFixed(1) + '%' }}</td><td>{{ sample.disk == null ? '—' : sample.disk.toFixed(1) + '%' }}</td>
                <td>{{ sample.load1?.toFixed(2) ?? '—' }}</td>
              </tr></tbody></table>
          </PanelCard>
        </div>
        <PanelState v-else kind="empty" title="暂无监控数据"><button class="sk-btn" @click="loadHistory">刷新</button></PanelState>
        </section>
        <MonitorWallView embedded class="monitor-sidewall" />
      </div>
      <PanelCard v-else-if="tab === 'export'" class="monitor-form-card">
        <el-form label-position="left" label-width="110px" class="monitor-form" :disabled="exporting">
          <el-form-item label="导出指标"><el-checkbox-group v-model="exportMetrics"><el-checkbox value="cpu">CPU</el-checkbox><el-checkbox value="mem">内存</el-checkbox><el-checkbox value="load">平均负载</el-checkbox><el-checkbox value="disk">磁盘 I/O</el-checkbox><el-checkbox value="network">网络</el-checkbox></el-checkbox-group></el-form-item>
          <el-form-item v-if="exportMetrics.includes('disk')" label="磁盘"><el-select v-model="disk" aria-label="导出磁盘"><el-option label="所有磁盘" value="all" /><el-option v-for="name in disks" :key="name" :label="name" :value="name" /></el-select></el-form-item>
          <el-form-item v-if="exportMetrics.includes('network')" label="网卡"><el-select v-model="network" aria-label="导出网卡"><el-option label="所有网卡" value="all" /><el-option v-for="name in networks" :key="name" :label="name" :value="name" /></el-select></el-form-item>
          <el-form-item label="导出格式"><el-radio-group v-model="exportFormat"><el-radio value="csv">CSV</el-radio><el-radio value="json">JSON</el-radio><el-radio value="xlsx">Excel (xlsx)</el-radio></el-radio-group></el-form-item>
          <el-form-item><button class="sk-btn sk-btn-primary" :disabled="busy" @click="exportHistory">{{ exporting ? '导出中…' : '导出' }}</button></el-form-item>
        </el-form>
        <p v-if="exportError" class="monitor-error" role="alert">{{ exportError }}</p>
      </PanelCard>
      <PanelCard v-else-if="tab === 'settings'" title="主机监控" class="monitor-form-card">
        <PanelState v-if="settingsError" kind="error" title="读取监控设置失败" :message="settingsError" @retry="loadSettings" />
        <PanelState v-else-if="settingsLoading" kind="loading" title="正在读取设置…" />
        <el-form v-else-if="settingsLoaded" label-position="left" label-width="130px" class="monitor-form" :disabled="!canEdit || busy">
          <el-form-item label="监控状态"><el-switch v-model="settings.enabled" aria-label="启用主机监控" /></el-form-item>
          <el-form-item label="保存天数"><el-input-number v-model="settings.retentionDays" :min="metadata?.minRetentionDays || 1" :max="metadata?.maxRetentionDays || 30" controls-position="right" aria-label="监控保存天数" /></el-form-item>
          <el-form-item label="采集间隔"><el-select v-model="settings.intervalSeconds" aria-label="监控采集间隔"><el-option v-for="seconds in metadata?.intervals || []" :key="seconds" :value="seconds" :label="seconds < 60 ? `${seconds} 秒` : `${seconds / 60} 分钟`" /></el-select></el-form-item>
          <el-form-item label="默认网卡"><el-select v-model="settings.network" aria-label="默认监控网卡"><el-option label="所有网卡" value="all" /><el-option v-for="name in metadata?.networks || []" :key="name" :value="name" :label="name" /></el-select></el-form-item>
          <el-form-item label="默认磁盘"><el-select v-model="settings.disk" aria-label="默认监控磁盘"><el-option label="所有磁盘" value="all" /><el-option v-for="name in metadata?.disks || []" :key="name" :value="name" :label="name" /></el-select></el-form-item>
          <el-form-item><div class="monitor-setting-actions"><button class="sk-btn sk-btn-primary" :disabled="!canEdit || busy" @click="saveSettings">{{ saving ? '保存中…' : '保存' }}</button><button class="sk-btn" :disabled="!canEdit || busy" @click="clearHistory">{{ clearing ? '清空中…' : '清空监控记录' }}</button></div></el-form-item>
        </el-form>
      </PanelCard>
    </template>
  </div>
</template>

<style scoped>
.monitor-page { display: flex; flex-direction: column; gap: 10px; }
.monitor-page > * { flex-shrink: 0; }
.monitor-host { width: 200px; }
.monitor-preset { width: 120px; }
.monitor-range { width: 420px; max-width: 100%; }
.monitor-range-card :deep(.p-card-body) { display: none; }
.monitor-range-card :deep(.p-card-leading) { flex: 1; }
.monitor-range-card :deep(.p-card-title-wrap) { display: none; }
.monitor-range-card :deep(.el-date-editor) { box-sizing: border-box; flex: 0 1 420px; width: 420px; max-width: 100%; }
.monitor-charts { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.monitor-load { grid-column: 1 / -1; }
.monitor-device { width: 150px; }
.monitor-form-card { min-height: 340px; }
.monitor-form { max-width: 800px; margin: 20px 20px 12px; }
.monitor-form :deep(.el-form-item) { margin-bottom: 24px; }
.monitor-form :deep(.el-form-item__label) { font-size: 14px; }
.monitor-form :deep(.el-select), .monitor-form :deep(.el-input-number) { width: 100%; max-width: 480px; }
.monitor-setting-actions { display: flex; gap: 10px; flex-wrap: wrap; }
.monitor-error { margin: 12px 20px; color: var(--danger-text, var(--danger)); font-size: 14px; }
@media(max-width: 1000px) { .monitor-charts { grid-template-columns: minmax(0, 1fr); } }

.monitor-page { container:monitor-page / inline-size; }
.monitor-live-layout { display:grid; grid-template-columns:minmax(0,1.22fr) minmax(0,1fr); align-items:start; gap:14px; }
.monitor-detail { min-width:0; }
.monitor-status-card { margin-block-end:14px; }
.monitor-status-rings { display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); gap:10px; padding-block:8px; }
.monitor-status-item { text-align:center; min-width:0; }
.monitor-status-ring { position:relative; width:min(100%,124px); margin-inline:auto; aspect-ratio:1; }
.monitor-status-ring svg { width:100%; height:100%; transform:rotate(-90deg); }
.monitor-status-ring circle { fill:none; stroke-width:8; }
.monitor-ring-track { stroke:var(--border); }
.monitor-status-ring .monitor-ring-inner { stroke:var(--border); stroke-width:1; }
.monitor-ring-fill { stroke:var(--accent); stroke-linecap:round; }
.monitor-ring-center { position:absolute; inset:0; display:flex; flex-direction:column; justify-content:center; gap:4px; }
.monitor-ring-center strong { font-size:clamp(17px,1.6vw,24px); font-weight:550; font-variant-numeric:tabular-nums; }
.monitor-ring-center span { color:var(--text-muted); font-size:12px; }
.monitor-status-item p { margin:10px 0 4px; font-size:12px; overflow-wrap:anywhere; }
.monitor-status-item small { color:var(--text-muted); font-size:11px; overflow-wrap:anywhere; }
.monitor-status-error { color:var(--danger-text,var(--danger)); font-size:12px; }
@container monitor-page (max-width:520px) { .monitor-status-rings { grid-template-columns:repeat(2,minmax(0,1fr)); gap:18px 12px; } }
.monitor-sidewall { min-width:0; height:clamp(525px,75vh,850px); border:1px solid var(--card-border); border-radius:var(--r-md); overflow:hidden; box-shadow:var(--shadow-card); }
.monitor-sidewall:fullscreen,.monitor-sidewall.expanded { height:100%; border-radius:0; }
.monitor-time-buttons,.monitor-metrics,.monitor-series-switch,.monitor-period-fields { display:flex; align-items:center; flex-wrap:wrap; gap:6px; }
.monitor-series-switch { grid-column:1/-1; }
.monitor-time-buttons button,.monitor-series-switch button,.monitor-section { border:1px solid var(--card-border); border-radius:var(--r-sm); background:var(--bg-card); color:var(--text-muted); font:inherit; font-size:12px; padding:5px 8px; cursor:pointer; }
.monitor-time-buttons button[aria-pressed=true],.monitor-series-switch button[aria-pressed=true] { color:var(--accent); background:var(--accent-soft); border-color:var(--accent-border); }
.monitor-period { position:relative; }
.monitor-period summary { cursor:pointer; font-size:13px; }
.monitor-period-fields { z-index:5; position:absolute; right:0; top:100%; width:min(420px,70vw); background:var(--bg-card); border:1px solid var(--card-border); box-shadow:var(--shadow-card); padding:8px; }
.monitor-metrics { grid-column:1/-1; padding:7px 12px; border-radius:var(--r-sm); background:var(--bg-subtle); font-size:12px; }
.monitor-metrics label { display:inline-flex; align-items:center; gap:3px; }
.monitor-charts > .history-chart,.monitor-resource-card,.monitor-sample-card { grid-column:1/-1; min-width:0; }
.monitor-samples { width:100%; border-collapse:collapse; font-size:13px; }
.monitor-samples th,.monitor-samples td { padding:8px; text-align:start; border-bottom:1px solid var(--border); overflow-wrap:anywhere; }
.monitor-resource-card small { display:block; color:var(--text-muted); }
.monitor-charts :deep(.chart-plot) { height:150px; }
@container monitor-page (max-width:810px) { .monitor-live-layout { grid-template-columns:minmax(0,1fr); } }

</style>

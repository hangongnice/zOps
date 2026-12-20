<script setup lang="ts">
import { useDelayedLoading } from '@/composables/useDelayedLoading'
import { computed, onBeforeUnmount, onDeactivated, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  hostDbLogs,
  hostDbReadConfig,
  hostDbSaveConfig,
  hostDbSaveVariables,
  hostDbSlowLogs,
  hostDbStatus,
  hostDbVariables,
  type HostDbConfig,
  type HostDbTarget,
} from '@/api/database'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'

const props = defineProps<{
  readOnly?: boolean
  hostId: number
  target: HostDbTarget
  serviceName: string
  running: boolean
  port: number | null
  internalPort: number | null
  bindIp?: string
  version?: string
}>()

const emit = defineEmits<{
  (e: 'back'): void
  (e: 'refresh'): void
}>()

type SettingTab = 'status' | 'conf' | 'tuning' | 'port' | 'log' | 'slowLog'
const activeTab = ref<SettingTab>('status')
const loading = ref(false)
const delayedLoading = useDelayedLoading(loading)
const saving = ref(false)

const PLAN_OPTIONS = [
  { id: 1, title: '1-2GB', data: { key_buffer_size: 32, tmp_table_size: 32, innodb_buffer_pool_size: 64, innodb_log_buffer_size: 64, sort_buffer_size: 256, read_buffer_size: 256, read_rnd_buffer_size: 256, join_buffer_size: 512, thread_stack: 256, binlog_cache_size: 64, thread_cache_size: 64, table_open_cache: 128, max_connections: 100 } },
  { id: 2, title: '2-4GB', data: { key_buffer_size: 64, tmp_table_size: 64, innodb_buffer_pool_size: 128, innodb_log_buffer_size: 64, sort_buffer_size: 512, read_buffer_size: 512, read_rnd_buffer_size: 512, join_buffer_size: 1024, thread_stack: 256, binlog_cache_size: 64, thread_cache_size: 96, table_open_cache: 192, max_connections: 200 } },
  { id: 3, title: '4-8GB', data: { key_buffer_size: 128, tmp_table_size: 128, innodb_buffer_pool_size: 256, innodb_log_buffer_size: 64, sort_buffer_size: 1024, read_buffer_size: 1024, read_rnd_buffer_size: 768, join_buffer_size: 2048, thread_stack: 256, binlog_cache_size: 128, thread_cache_size: 128, table_open_cache: 384, max_connections: 300 } },
  { id: 4, title: '8-16GB', data: { key_buffer_size: 256, tmp_table_size: 256, innodb_buffer_pool_size: 512, innodb_log_buffer_size: 64, sort_buffer_size: 1024, read_buffer_size: 2048, read_rnd_buffer_size: 1024, join_buffer_size: 2048, thread_stack: 384, binlog_cache_size: 192, thread_cache_size: 192, table_open_cache: 1024, max_connections: 400 } },
  { id: 5, title: '16-32GB', data: { key_buffer_size: 1024, tmp_table_size: 1024, innodb_buffer_pool_size: 1024, innodb_log_buffer_size: 64, sort_buffer_size: 4096, read_buffer_size: 4096, read_rnd_buffer_size: 2048, join_buffer_size: 4096, thread_stack: 512, binlog_cache_size: 256, thread_cache_size: 256, table_open_cache: 2048, max_connections: 500 } },
]

// ---------------- 当前状态 ----------------
const statusError = ref('')
const rawStatus = ref<Record<string, unknown> | null>(null)

function fmtBytes(val: unknown): string {
  const n = Number(val || 0)
  if (!Number.isFinite(n) || n <= 0) return '0 B'
  if (n < 1024) return `${n} B`
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(2)} KB`
  if (n < 1024 * 1024 * 1024) return `${(n / 1024 / 1024).toFixed(2)} MB`
  return `${(n / 1024 / 1024 / 1024).toFixed(2)} GB`
}

const mysqlStatusView = computed(() => {
  const d = rawStatus.value || {}
  const uptime = Number(d.uptime || 0)
  const questions = Number(d.questions || 0)
  const comCommit = Number(d.comCommit || 0)
  const comRollback = Number(d.comRollback || 0)
  const connections = Number(d.connections || 0)
  const threadsCreated = Number(d.threadsCreated || 0)
  const keyReads = Number(d.keyReads || 0)
  const keyReadReq = Number(d.keyReadRequests || 0)
  const innoReads = Number(d.innodbBufferPoolReads || 0)
  const innoReq = Number(d.innodbBufferPoolReadRequests || 0)
  const qHits = Number(d.qcacheHits || 0)
  const qIns = Number(d.qcacheInserts || 0)
  const tmpDisk = Number(d.createdTmpDiskTables || 0)
  const tmpAll = Number(d.createdTmpTables || 0)

  const qps = uptime > 0 ? (questions / uptime).toFixed(2) : '0'
  const tps = uptime > 0 ? ((comCommit + comRollback) / uptime).toFixed(2) : '0'
  const threadHit = connections > 0 ? `${((1 - threadsCreated / connections) * 100).toFixed(2)}%` : '0'
  const idxHit = keyReadReq > 0 ? `${((1 - keyReads / keyReadReq) * 100).toFixed(2)}%` : '0'
  const innoHit = innoReq > 0 ? `${((1 - innoReads / innoReq) * 100).toFixed(2)}%` : '0'
  const cacheHit = (qHits + qIns) > 0 ? `${((qHits / (qHits + qIns)) * 100).toFixed(2)}%` : 'OFF'
  const tmpDiskPct = tmpAll > 0 ? `${((tmpDisk / tmpAll) * 100).toFixed(2)}%` : '0'

  return {
    run: String(d.run || '—'),
    connections,
    bytesSent: fmtBytes(d.bytesSent),
    bytesReceived: fmtBytes(d.bytesReceived),
    qps,
    tps,
    file: String(d.file || 'OFF'),
    position: String(d.position ?? 'OFF'),
    threadHit,
    idxHit,
    innoHit,
    cacheHit,
    tmpDiskPct,
    openTables: Number(d.openTables || 0),
    selectFullJoin: Number(d.selectFullJoin || 0),
    selectRangeCheck: Number(d.selectRangeCheck || 0),
    sortMergePasses: Number(d.sortMergePasses || 0),
    tableLocksWaited: Number(d.tableLocksWaited || 0),
  }
})

async function loadStatus() {
  loading.value = true
  statusError.value = ''
  try {
    const r = await hostDbStatus(props.hostId, props.target)
    if (r.code !== 0) {
      statusError.value = r.message || '读取运行状态失败'
      return
    }
    rawStatus.value = r.data || null
  } catch (e) {
    statusError.value = toErrorText(e, '读取运行状态失败')
  } finally {
    loading.value = false
  }
}

// ---------------- 配置修改 ----------------
const configState = ref<HostDbConfig | null>(null)
const configText = ref('')
const configError = ref('')
const configLines = computed(() => Math.max(12, configText.value.split('\n').length))

async function loadConfig() {
  loading.value = true
  configError.value = ''
  try {
    const r = await hostDbReadConfig(props.hostId, props.target)
    if (r.code !== 0) {
      configError.value = r.message || '读取配置文件失败'
      return
    }
    configState.value = r.data
    configText.value = r.data?.content || ''
  } catch (e) {
    configError.value = toErrorText(e, '读取配置文件失败')
  } finally {
    loading.value = false
  }
}

async function saveConfig() {
  if (props.readOnly) return
  if (!configState.value?.writable) {
    ElMessage.warning('当前配置文件为只读（容器内未挂载至宿主机），暂不支持直接在线保存')
    return
  }
  try {
    await ElMessageBox.confirm('保存配置后将自动备份原文件并重启数据库服务以生效，确认继续？', '保存配置', {
      confirmButtonText: '保存并重启',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  saving.value = true
  try {
    if (!configState.value?.revision) throw new Error('配置版本不可用，请重新读取')
    const r = await hostDbSaveConfig(props.hostId, props.target, configText.value, configState.value.revision, true)
    if (r.code !== 0) {
      ElMessage.error(r.message || '保存配置失败')
      return
    }
    ElMessage.success('配置已保存并重启生效')
    emit('refresh')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存配置失败'))
  } finally {
    saving.value = false
  }
}

// ---------------- 性能调整 ----------------
const varsError = ref('')
const rawVars = ref<Record<string, string>>({})
const selectedPlan = ref<number | undefined>(undefined)
const tuning = reactive({
  key_buffer_size: 0,
  tmp_table_size: 0,
  innodb_buffer_pool_size: 0,
  innodb_log_buffer_size: 0,
  sort_buffer_size: 0,
  read_buffer_size: 0,
  read_rnd_buffer_size: 0,
  join_buffer_size: 0,
  thread_stack: 0,
  binlog_cache_size: 0,
  thread_cache_size: 0,
  table_open_cache: 0,
  max_connections: 0,
})
const oldTuning = ref<Record<string, number>>({})

async function loadVars() {
  loading.value = true
  varsError.value = ''
  try {
    const r = await hostDbVariables(props.hostId, props.target)
    if (r.code !== 0) {
      varsError.value = r.message || '读取参数失败'
      return
    }
    const v = r.data || {}
    rawVars.value = v
    if (props.target.engine === 'mysql') {
      tuning.key_buffer_size = Math.round(Number(v.key_buffer_size || 0) / 1024 / 1024)
      tuning.tmp_table_size = Math.round(Number(v.tmp_table_size || 0) / 1024 / 1024)
      tuning.innodb_buffer_pool_size = Math.round(Number(v.innodb_buffer_pool_size || 0) / 1024 / 1024)
      tuning.innodb_log_buffer_size = Math.round(Number(v.innodb_log_buffer_size || 0) / 1024 / 1024)
      tuning.sort_buffer_size = Math.round(Number(v.sort_buffer_size || 0) / 1024)
      tuning.read_buffer_size = Math.round(Number(v.read_buffer_size || 0) / 1024)
      tuning.read_rnd_buffer_size = Math.round(Number(v.read_rnd_buffer_size || 0) / 1024)
      tuning.join_buffer_size = Math.round(Number(v.join_buffer_size || 0) / 1024)
      tuning.thread_stack = Math.round(Number(v.thread_stack || 0) / 1024)
      tuning.binlog_cache_size = Math.round(Number(v.binlog_cache_size || 0) / 1024)
      tuning.thread_cache_size = Number(v.thread_cache_size || 0)
      tuning.table_open_cache = Number(v.table_open_cache || 0)
      tuning.max_connections = Number(v.max_connections || 0)
      oldTuning.value = { ...tuning }
    }
  } catch (e) {
    varsError.value = toErrorText(e, '读取参数失败')
  } finally {
    loading.value = false
  }
}

function applyPlan(id: number | undefined) {
  const hit = PLAN_OPTIONS.find((p) => p.id === id)
  if (!hit) return
  for (const key of Object.keys(tuning) as Array<keyof typeof tuning>) {
    if (Object.hasOwn(rawVars.value, key)) tuning[key] = hit.data[key]
  }
}

async function saveTuning() {
  if (props.readOnly) return
  const changes: Array<{ param: string; value: number }> = []
  const mbKeys: Array<keyof typeof tuning> = ['key_buffer_size', 'tmp_table_size', 'innodb_buffer_pool_size', 'innodb_log_buffer_size']
  const kbKeys: Array<keyof typeof tuning> = ['sort_buffer_size', 'read_buffer_size', 'read_rnd_buffer_size', 'join_buffer_size', 'thread_stack', 'binlog_cache_size']
  const plainKeys: Array<keyof typeof tuning> = ['thread_cache_size', 'table_open_cache', 'max_connections']
  for (const k of mbKeys) if (Object.hasOwn(rawVars.value, k) && oldTuning.value[k] !== tuning[k]) changes.push({ param: k, value: tuning[k] * 1024 * 1024 })
  for (const k of kbKeys) if (Object.hasOwn(rawVars.value, k) && oldTuning.value[k] !== tuning[k]) changes.push({ param: k, value: tuning[k] * 1024 })
  for (const k of plainKeys) if (Object.hasOwn(rawVars.value, k) && oldTuning.value[k] !== tuning[k]) changes.push({ param: k, value: tuning[k] })
  if (changes.some(c => !Number.isSafeInteger(c.value) || c.value < 0 || c.value > 1024 ** 4)) {
    ElMessage.error('请填写有效的非负整数参数')
    return
  }
  if (!changes.length) {
    ElMessage.info('无需要保存的参数变更')
    return
  }
  try {
    await ElMessageBox.confirm(`将修改 ${changes.length} 项性能参数，并在配置可写时持久化到配置文件，确认保存？`, '性能调整', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  saving.value = true
  try {
    const r = await hostDbSaveVariables(props.hostId, props.target, changes, false)
    if (r.code !== 0) {
      ElMessage.error(r.message || '保存参数失败')
      return
    }
    ElMessage.success(r.data?.persisted ? '参数已生效并写入配置文件' : '参数已在运行时生效')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存参数失败'))
  } finally {
    await loadVars()
    saving.value = false
  }
}

// ---------------- 日志 ----------------
const logFilter = ref('')
const logTail = ref(100)
const logFollow = ref(false)
const logTimestamps = ref(false)
const logContent = ref('')
const logSource = ref('')
const logError = ref('')
let logTimer: ReturnType<typeof setInterval> | null = null

const filteredLogText = computed(() => {
  const q = logFilter.value.trim().toLowerCase()
  if (!q) return logContent.value
  return logContent.value.split('\n').filter((ln) => ln.toLowerCase().includes(q)).join('\n')
})

async function loadLogs(silent = false) {
  if (!silent) loading.value = true
  logError.value = ''
  try {
    const r = await hostDbLogs(props.hostId, props.target, logTail.value, logTimestamps.value)
    if (r.code !== 0) {
      logError.value = r.message || '读取日志失败'
      return
    }
    logContent.value = r.data?.content || ''
    logSource.value = r.data?.source || ''
  } catch (e) {
    logError.value = toErrorText(e, '读取日志失败')
  } finally {
    if (!silent) loading.value = false
  }
}

function downloadLogs() {
  const blob = new Blob([filteredLogText.value || ''], { type: 'text/plain;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `${props.serviceName || props.target.engine}-logs.txt`
  a.click()
  URL.revokeObjectURL(url)
}

function stopFollow() {
  if (logTimer) {
    clearInterval(logTimer)
    logTimer = null
  }
}

watch([logFollow, activeTab], ([follow, tab]) => {
  stopFollow()
  if (follow && tab === 'log') {
    logTimer = setInterval(() => void loadLogs(true), 3000)
  }
})

// ---------------- 慢日志 ----------------
const slowEnabled = ref(false)
const slowTime = ref(10)
const slowFile = ref('')
const slowContent = ref('')
const slowError = ref('')

async function loadSlowLogs() {
  loading.value = true
  slowError.value = ''
  try {
    const r = await hostDbSlowLogs(props.hostId, props.target, 200)
    if (r.code !== 0) {
      slowError.value = r.message || '读取慢日志失败'
      return
    }
    slowEnabled.value = !!r.data?.enabled
    slowTime.value = Number(r.data?.longQueryTime ?? 10)
    slowFile.value = r.data?.logFile || ''
    slowContent.value = r.data?.content || ''
  } catch (e) {
    slowError.value = toErrorText(e, '读取慢日志失败')
  } finally {
    loading.value = false
  }
}

async function saveSlowConfig() {
  if (props.readOnly) return
  if (!(slowTime.value > 0 && slowTime.value <= 600)) {
    ElMessage.warning('慢查询阈值需在 0~600 秒之间')
    return
  }
  saving.value = true
  try {
    const r = await hostDbSaveVariables(
      props.hostId,
      props.target,
      [
        { param: 'slow_query_log', value: slowEnabled.value ? 'ON' : 'OFF' },
        { param: 'long_query_time', value: slowTime.value },
      ],
      false,
    )
    if (r.code !== 0) {
      ElMessage.error(r.message || '保存慢日志设置失败')
      return
    }
    ElMessage.success('慢日志设置已更新')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存慢日志设置失败'))
  } finally {
    await loadSlowLogs()
    saving.value = false
  }
}

function switchTab(tab: SettingTab) {
  activeTab.value = tab
  if (tab === 'status') void loadStatus()
  else if (tab === 'conf') void loadConfig()
  else if (tab === 'tuning') void loadVars()
  else if (tab === 'log') void loadLogs()
  else if (tab === 'slowLog') void loadSlowLogs()
}

onMounted(() => {
  if (props.running) void loadStatus()
  else {
    activeTab.value = 'conf'
    void loadConfig()
  }
})
onDeactivated(() => { logFollow.value = false; stopFollow() })
onBeforeUnmount(() => stopFollow())
</script>

<template>
  <PanelCard toolbar class="db-set-card">
    <template #leading>
      <button type="button" class="db-set-back" @click="emit('back')">← 返回</button>
      <span class="db-set-name">{{ serviceName }}</span>
      <el-divider direction="vertical" />
      <el-button type="primary" :plain="activeTab !== 'status'" :disabled="!running" @click="switchTab('status')">当前状态</el-button>
      <el-button type="primary" :plain="activeTab !== 'conf'" @click="switchTab('conf')">配置修改</el-button>
      <el-button v-if="target.engine !== 'mongodb'" type="primary" :plain="activeTab !== 'tuning'" :disabled="!running" @click="switchTab('tuning')">性能调整</el-button>
      <el-button type="primary" :plain="activeTab !== 'port'" @click="switchTab('port')">端口</el-button>
      <el-button type="primary" :plain="activeTab !== 'log'" @click="switchTab('log')">日志</el-button>
      <el-button v-if="target.engine === 'mysql'" type="primary" :plain="activeTab !== 'slowLog'" :disabled="!running" @click="switchTab('slowLog')">慢日志</el-button>
    </template>

    <div v-loading="delayedLoading" class="db-set-body">
      <!-- 当前状态 -->
      <template v-if="activeTab === 'status'">
        <PanelState v-if="statusError" kind="error" title="无法获取当前状态" :message="statusError" @retry="loadStatus" />
        <template v-else-if="target.engine === 'mysql' && rawStatus">
          <h3 class="db-sec-title">基础参数</h3>
          <div class="db-stat-grid">
            <div class="db-stat-item"><span>启动时间</span><strong>{{ mysqlStatusView.run }}</strong></div>
            <div class="db-stat-item"><span>总连接数</span><strong>{{ mysqlStatusView.connections }}</strong></div>
            <div class="db-stat-item"><span>发送</span><strong>{{ mysqlStatusView.bytesSent }}</strong></div>
            <div class="db-stat-item"><span>接收</span><strong>{{ mysqlStatusView.bytesReceived }}</strong></div>
            <div class="db-stat-item"><span>每秒查询</span><strong>{{ mysqlStatusView.qps }}</strong></div>
            <div class="db-stat-item"><span>每秒事务</span><strong>{{ mysqlStatusView.tps }}</strong></div>
            <div class="db-stat-item"><span>File</span><strong>{{ mysqlStatusView.file }}</strong></div>
            <div class="db-stat-item"><span>Position</span><strong>{{ mysqlStatusView.position }}</strong></div>
          </div>

          <h3 class="db-sec-title is-mt">性能参数</h3>
          <div class="db-stat-grid">
            <div class="db-stat-item"><span>每秒查询</span><strong>{{ mysqlStatusView.qps }}</strong><small>若值过大，增加 max_connections</small></div>
            <div class="db-stat-item"><span>线程缓存命中率</span><strong>{{ mysqlStatusView.threadHit }}</strong><small>若过低，增加 thread_cache_size</small></div>
            <div class="db-stat-item"><span>索引命中率</span><strong>{{ mysqlStatusView.idxHit }}</strong><small>若过低，增加 key_buffer_size</small></div>
            <div class="db-stat-item"><span>Innodb 索引命中率</span><strong>{{ mysqlStatusView.innoHit }}</strong><small>若过低，增加 innodb_buffer_pool_size</small></div>
            <div class="db-stat-item"><span>查询缓存命中率</span><strong>{{ mysqlStatusView.cacheHit }}</strong><small>若过低，增加 query_cache_size</small></div>
            <div class="db-stat-item"><span>创建临时表到磁盘</span><strong>{{ mysqlStatusView.tmpDiskPct }}</strong><small>若过大，尝试增加 tmp_table_size</small></div>
            <div class="db-stat-item"><span>已打开的表</span><strong>{{ mysqlStatusView.openTables }}</strong><small>table_open_cache 配置值应大于等于此值</small></div>
            <div class="db-stat-item"><span>没有使用索引的量</span><strong>{{ mysqlStatusView.selectFullJoin }}</strong><small>若不为 0，请检查数据表的索引是否合理</small></div>
            <div class="db-stat-item"><span>没有索引的 JOIN 量</span><strong>{{ mysqlStatusView.selectRangeCheck }}</strong><small>若不为 0，请检查数据表的索引是否合理</small></div>
            <div class="db-stat-item"><span>排序后的合并次数</span><strong>{{ mysqlStatusView.sortMergePasses }}</strong><small>若值过大，增加 sort_buffer_size</small></div>
            <div class="db-stat-item"><span>锁表次数</span><strong>{{ mysqlStatusView.tableLocksWaited }}</strong><small>若值过大，请考虑增加您的数据库性能</small></div>
          </div>
        </template>
        <template v-else-if="rawStatus">
          <h3 class="db-sec-title">运行状态</h3>
          <div class="db-stat-grid">
            <div v-for="(val, key) in rawStatus" :key="String(key)" class="db-stat-item">
              <span>{{ key }}</span>
              <strong class="mono">{{ typeof val === 'object' ? JSON.stringify(val) : String(val) }}</strong>
            </div>
          </div>
        </template>
      </template>

      <!-- 配置修改 -->
      <template v-else-if="activeTab === 'conf'">
        <PanelState v-if="configError" kind="error" title="无法读取配置文件" :message="configError" @retry="loadConfig" />
        <template v-else>
          <div class="db-conf-meta">
            <span class="mono">{{ configState?.path || '未探测到配置文件路径' }}</span>
            <el-tag v-if="configState?.source === 'container'" size="small" type="info">容器内只读视图</el-tag>
            <el-tag v-else-if="configState?.writable" size="small" type="success">宿主机可编辑</el-tag>
          </div>
          <div class="db-code-box">
            <div class="db-code-gutter" aria-hidden="true">
              <span v-for="n in configLines" :key="n">{{ n }}</span>
            </div>
            <textarea
              v-model="configText"
              class="db-code-area"
              :readonly="!configState?.writable"
              spellcheck="false"
              placeholder="# 配置文件为空或无权限读取"
            />
          </div>
          <div class="db-conf-foot">
            <el-button @click="loadConfig">重新读取</el-button>
            <el-button type="primary" :loading="saving" :disabled="readOnly || !configState?.writable" @click="saveConfig">保存</el-button>
          </div>
        </template>
      </template>

      <!-- 性能调整 -->
      <template v-else-if="activeTab === 'tuning'">
        <PanelState v-if="varsError" kind="error" title="无法读取性能参数" :message="varsError" @retry="loadVars" />
        <template v-else-if="target.engine === 'mysql'">
          <div class="db-plan-row">
            <label>内存优化方案</label>
            <el-select v-model="selectedPlan" clearable placeholder="按主机内存一键填入推荐值" style="width: 240px" @change="applyPlan">
              <el-option v-for="p in PLAN_OPTIONS" :key="p.id" :label="p.title" :value="p.id" />
            </el-select>
          </div>
          <div class="db-tuning-grid">
            <div v-if="Object.hasOwn(rawVars, 'key_buffer_size')" class="db-t-item"><label>key_buffer_size</label><el-input v-model.number="tuning.key_buffer_size" ><template #append>MB</template></el-input><small>用于索引的缓冲区大小</small></div>
            <div v-if="Object.hasOwn(rawVars, 'read_rnd_buffer_size')" class="db-t-item"><label>read_rnd_buffer_size</label><el-input v-model.number="tuning.read_rnd_buffer_size" ><template #append>KB</template></el-input><small>随机读缓冲区大小</small></div>
            <div v-if="Object.hasOwn(rawVars, 'join_buffer_size')" class="db-t-item"><label>join_buffer_size</label><el-input v-model.number="tuning.join_buffer_size" ><template #append>KB</template></el-input><small>联合查询操作缓冲区大小</small></div>
            <div v-if="Object.hasOwn(rawVars, 'thread_stack')" class="db-t-item"><label>thread_stack</label><el-input v-model.number="tuning.thread_stack" ><template #append>KB</template></el-input><small>每个线程的堆栈大小</small></div>
            <div v-if="Object.hasOwn(rawVars, 'tmp_table_size')" class="db-t-item"><label>tmp_table_size</label><el-input v-model.number="tuning.tmp_table_size" ><template #append>MB</template></el-input><small>临时表缓存大小</small></div>
            <div v-if="Object.hasOwn(rawVars, 'binlog_cache_size')" class="db-t-item"><label>binlog_cache_size</label><el-input v-model.number="tuning.binlog_cache_size" ><template #append>KB</template></el-input><small>二进制日志缓存大小</small></div>
            <div v-if="Object.hasOwn(rawVars, 'innodb_buffer_pool_size')" class="db-t-item"><label>innodb_buffer_pool_size</label><el-input v-model.number="tuning.innodb_buffer_pool_size" ><template #append>MB</template></el-input><small>InnoDB 缓冲池大小（核心性能参数）</small></div>
            <div v-if="Object.hasOwn(rawVars, 'thread_cache_size')" class="db-t-item"><label>thread_cache_size</label><el-input v-model.number="tuning.thread_cache_size"  /><small>线程池缓存线程数</small></div>
            <div v-if="Object.hasOwn(rawVars, 'innodb_log_buffer_size')" class="db-t-item"><label>innodb_log_buffer_size</label><el-input v-model.number="tuning.innodb_log_buffer_size" ><template #append>MB</template></el-input><small>InnoDB 日志缓冲区大小</small></div>
            <div v-if="Object.hasOwn(rawVars, 'table_open_cache')" class="db-t-item"><label>table_open_cache</label><el-input v-model.number="tuning.table_open_cache"  /><small>表高速缓存数量</small></div>
            <div v-if="Object.hasOwn(rawVars, 'sort_buffer_size')" class="db-t-item"><label>sort_buffer_size</label><el-input v-model.number="tuning.sort_buffer_size" ><template #append>KB</template></el-input><small>排序缓冲区大小</small></div>
            <div v-if="Object.hasOwn(rawVars, 'max_connections')" class="db-t-item"><label>max_connections</label><el-input v-model.number="tuning.max_connections"  /><small>最大并发连接数</small></div>
            <div v-if="Object.hasOwn(rawVars, 'read_buffer_size')" class="db-t-item"><label>read_buffer_size</label><el-input v-model.number="tuning.read_buffer_size" ><template #append>KB</template></el-input><small>顺序读缓冲区大小</small></div>
          </div>
          <div class="db-conf-foot">
            <el-button type="primary" :loading="saving" :disabled="readOnly" @click="saveTuning">保存</el-button>
          </div>
        </template>
        <div v-else class="db-stat-grid">
          <div v-for="(val, key) in rawVars" :key="key" class="db-stat-item">
            <span>{{ key }}</span>
            <strong class="mono">{{ val || '—' }}</strong>
          </div>
        </div>
      </template>

      <!-- 端口 -->
      <template v-else-if="activeTab === 'port'">
        <div class="db-port-box">
          <dl class="db-port-dl">
            <div><dt>宿主机映射端口</dt><dd class="mono">{{ port ?? '未发布至宿主机' }}</dd></div>
            <div><dt>服务内部端口</dt><dd class="mono">{{ internalPort ?? '—' }}</dd></div>
            <div><dt>监听绑定地址</dt><dd class="mono">{{ bindIp || '默认 / 仅容器网络' }}</dd></div>
            <div><dt>运行方式</dt><dd>{{ target.source === 'docker' ? 'Docker 容器 (' + target.name + ')' : '宿主机服务 (' + (target.unit || target.name) + ')' }}</dd></div>
          </dl>
          <p class="db-port-tip">修改容器端口映射需重建容器，建议在「容器管理」或对应 Compose 编排中调整端口绑定，以避免意外中断现有应用连接。</p>
        </div>
      </template>

      <!-- 日志 -->
      <template v-else-if="activeTab === 'log'">
        <div class="db-log-bar">
          <el-input v-model="logFilter" placeholder="过滤日志关键字" clearable style="width: 200px" />
          <el-select v-model="logTail" style="width: 120px" @change="loadLogs()">
            <el-option :value="100" label="条数 100" />
            <el-option :value="200" label="条数 200" />
            <el-option :value="500" label="条数 500" />
            <el-option :value="1000" label="条数 1000" />
          </el-select>
          <el-checkbox v-model="logFollow">追踪</el-checkbox>
          <el-checkbox v-model="logTimestamps" @change="loadLogs()">时间</el-checkbox>
          <el-button @click="downloadLogs">下载</el-button>
          <el-button @click="loadLogs()">刷新</el-button>
          <span v-if="logSource" class="db-log-src">来源：{{ logSource }}</span>
        </div>
        <PanelState v-if="logError" kind="error" title="无法读取日志" :message="logError" @retry="loadLogs" />
        <pre v-else class="db-log-viewer">{{ filteredLogText || '暂无日志输出' }}</pre>
      </template>

      <!-- 慢日志 -->
      <template v-else-if="activeTab === 'slowLog'">
        <PanelState v-if="slowError" kind="error" title="无法读取慢日志" :message="slowError" @retry="loadSlowLogs" />
        <template v-else>
          <div class="db-slow-bar">
            <div class="db-slow-item">
              <span>是否开启</span>
              <el-switch v-model="slowEnabled" />
            </div>
            <div class="db-slow-item">
              <span>慢查询阈值（秒）</span>
              <el-input-number v-model="slowTime" :min="0.1" :max="600" :step="1" />
            </div>
            <el-button type="primary" :loading="saving" :disabled="readOnly" @click="saveSlowConfig">保存</el-button>
            <el-button @click="loadSlowLogs">刷新</el-button>
            <span v-if="slowFile" class="db-log-src mono">{{ slowFile }}</span>
          </div>
          <pre class="db-log-viewer">{{ slowContent || (slowEnabled ? '慢日志已开启，当前尚无慢查询记录' : '慢日志未开启') }}</pre>
        </template>
      </template>
    </div>
  </PanelCard>
</template>

<style scoped>
.db-set-back {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 5px 8px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--text);
  font: inherit;
  font-size: 13.5px;
  font-weight: 500;
  cursor: pointer;
}
.db-set-back:hover { background: var(--bg-hover); color: var(--accent); }
.db-set-name { font-weight: 400; color: var(--text); font-size: 14px; }
.db-set-body { min-height: 280px; }

.db-sec-title {
  margin: 0 0 12px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--border);
  font-size: 20px;
  font-weight: 500;
  color: var(--text);
}
.db-sec-title.is-mt { margin-top: 26px; }

.db-stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 20px 24px;
  padding: 6px 12px;
}
.db-stat-item {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}
.db-stat-item span { font-size: 14px; color: var(--text-muted); }
.db-stat-item strong {
  font-size: 24px;
  font-weight: 400;
  color: var(--text);
  font-variant-numeric: tabular-nums;
  line-height: 1.3;
  overflow-wrap: anywhere;
}
.db-stat-item small { font-size: 12px; color: var(--text-faint); line-height: 1.4; }

.db-conf-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
  font-size: 12.5px;
  color: var(--text-muted);
}
.db-code-box {
  display: flex;
  border: 1px solid var(--border-strong);
  border-radius: 6px;
  background: var(--term-bg);
  overflow: hidden;
  min-height: 380px;
  max-height: 520px;
}
.db-code-gutter {
  display: flex;
  flex-direction: column;
  padding: 12px 10px;
  background: rgba(0, 0, 0, 0.22);
  color: var(--term-faint);
  font-family: var(--font-mono, ui-monospace, Consolas, monospace);
  font-size: 12.5px;
  line-height: 1.65;
  text-align: right;
  user-select: none;
  overflow: hidden;
  min-width: 36px;
}
.db-code-area {
  flex: 1;
  min-width: 0;
  padding: 12px 14px;
  border: 0;
  background: transparent;
  color: var(--term-text);
  font-family: var(--font-mono, ui-monospace, Consolas, monospace);
  font-size: 13px;
  line-height: 1.65;
  resize: none;
  outline: none;
  overflow: auto;
  white-space: pre;
}
.db-conf-foot { display: flex; gap: 10px; margin-top: 14px; }

.db-plan-row { display: flex; align-items: center; gap: 12px; margin-bottom: 18px; font-size: 13.5px; color: var(--text-muted); }
.db-tuning-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px 32px; }
.db-t-item { display: flex; flex-direction: column; gap: 5px; }
.db-t-item label { font-size: 13px; font-weight: 500; color: var(--text); font-family: var(--font-mono); }
.db-t-item small { font-size: 12px; color: var(--text-faint); }

.db-port-box { max-width: 580px; }
.db-port-dl { margin: 0 0 14px; }
.db-port-dl > div { display: flex; justify-content: space-between; gap: 16px; padding: 11px 0; border-bottom: 1px solid var(--border); }
.db-port-dl dt { color: var(--text-muted); font-size: 13.5px; }
.db-port-dl dd { margin: 0; color: var(--text); font-size: 13.5px; font-weight: 500; }
.db-port-tip { margin: 0; padding: 10px 12px; border-radius: 6px; background: var(--accent-soft); color: var(--text-muted); font-size: 12.5px; line-height: 1.6; }

.db-log-bar, .db-slow-bar { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; margin-bottom: 12px; }
.db-slow-item { display: inline-flex; align-items: center; gap: 8px; font-size: 13.5px; color: var(--text-muted); }
.db-log-src { margin-left: auto; font-size: 12px; color: var(--text-faint); }
.db-log-viewer {
  margin: 0;
  padding: 14px 16px;
  min-height: 360px;
  max-height: 520px;
  overflow: auto;
  border-radius: 6px;
  background: var(--term-bg);
  color: var(--term-text);
  font-family: var(--font-mono, ui-monospace, Consolas, monospace);
  font-size: 12.5px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-all;
}
.mono { font-family: var(--font-mono, ui-monospace, Consolas, monospace); }

@media (max-width: 960px) {
  .db-stat-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .db-tuning-grid { grid-template-columns: 1fr; }
}
</style>

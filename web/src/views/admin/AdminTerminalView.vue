<script setup lang="ts">
import ResourceHeading from "@/components/panel/ResourceHeading.vue"
import { toErrorText } from '@/api/http'
import { useTheme, terminalTheme } from '@/composables/useTheme'
const { currentTheme } = useTheme()
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  closeTerminalSession,
  getAdminHosts,
  getTerminalFeatures,
  getTerminalRecording,
  getTerminalRecordings,
  getTerminalSessions,
  downloadTerminalRecording,
  type AdminTerminalFeatures,
  type AdminTerminalRecording,
  type AdminTerminalSession,
} from '@/api/admin'
import { listHosts } from '@/api/host'
import { saveDownload } from '@/utils/apiDownload'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelPager from '@/components/panel/PanelPager.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'

/**
 * 终端会话（传统堡垒机的两个核心能力）：
 *  1. 在线会话：管理员能看到谁连着哪台机，并能一键强制断开；
 *  2. 会话录像：按会话回放终端屏幕内容。
 */
defineOptions({ name: 'AdminTerminalView' })

const router = useRouter()
let viewAlive = true
let featuresSeq = 0

/** 轻堡垒机开关：默认关闭，管理员在「用户权限」页开启后才显示对应卡片。 */
const features = ref<AdminTerminalFeatures>({
  liveSessions: false,
  recording: false,
  sessionLimits: false,
  sessionMaxMinutes: 0,
  allowedHours: '0–24',
  assetScope: false,
  auditChain: false,
  sftp: false,
})
const featuresLoaded = ref(false)
const featuresError = ref('')

async function loadFeatures() {
  const seq = ++featuresSeq
  featuresError.value = ''
  featuresLoaded.value = false
  try {
    const r = await getTerminalFeatures()
    if (!viewAlive || seq !== featuresSeq) return
    if (r.code !== 0 || !r.data) throw new Error(r.message || '读取会话管控配置失败')
    features.value = r.data
  } catch (error) {
    if (viewAlive && seq === featuresSeq) featuresError.value = toErrorText(error, '读取会话管控配置失败')
  } finally {
    if (viewAlive && seq === featuresSeq) featuresLoaded.value = true
  }
}

function goPermissions() {
  router.push({ name: 'permissions', query: { tab:'policies' } })
}

// ==================== 在线会话 ====================

const sessions = ref<AdminTerminalSession[]>([])
const sessionsError = ref('')
const loadingSessions = ref(false)
let refreshTimer: number | undefined
let sessionsSeq = 0
let recordingsSeq = 0
const closing = ref<string | null>(null)

async function loadSessions() {
  if (!viewAlive || loadingSessions.value || featuresError.value) return
  const seq = ++sessionsSeq
  if (!features.value.liveSessions) {
    sessions.value = []
    return
  }
  loadingSessions.value = true
  try {
    const r = await getTerminalSessions()
    if (seq !== sessionsSeq) return
    if (r.code === 0) {
      sessions.value = r.data || []
      sessionsError.value = ''
    } else {
      sessionsError.value = r.message || '加载在线会话失败'
    }
  } catch (e) {
    if (seq === sessionsSeq) sessionsError.value = toErrorText(e, '加载在线会话失败')
  } finally {
    if (seq === sessionsSeq) loadingSessions.value = false
  }
}

async function kick(s: AdminTerminalSession) {
  if (closing.value !== null) return
  closing.value = s.id
  try {
    await ElMessageBox.confirm(
      `确定强制断开「${s.username}」在「${s.hostName || s.hostId}」上的终端会话吗？`,
      '强制断开',
      { type: 'warning', confirmButtonText: '断开', cancelButtonText: '取消' },
    )
  } catch {
    closing.value = null
    return
  }
  try {
    const r = await closeTerminalSession(s.id)
    if (r.code === 0) {
      ElMessage.success('已断开该会话')
      sessions.value = sessions.value.filter((item) => item.id !== s.id)
      sessionsSeq++
      loadingSessions.value = false
      await loadSessions()
    } else {
      ElMessage.error(r.message || '断开失败')
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '断开失败'))
  } finally { closing.value = null }
}

// ==================== 会话录像 ====================

const recordings = ref<AdminTerminalRecording[]>([])
const total = ref(0)
const page = ref(0)
const pageSize = 20
const loadingRecordings = ref(false)
const recordingsError = ref('')
const hostOptions = ref<{ id: number; name: string }[]>([])

const filters = ref({ username: '', hostId: '', from: '', to: '' })

async function loadHosts() {
  try {
    const r = features.value.platformAdmin ? await getAdminHosts() : await listHosts()
    if (!viewAlive) return
    if (r.code === 0) {
      hostOptions.value = (r.data || []).map((h) => ({ id: h.id, name: h.name }))
    }
  } catch {
    // 主机下拉拿不到不影响筛选
  }
}

async function loadRecordings() {
  const seq = ++recordingsSeq
  if (!viewAlive || featuresError.value) return
  loadingRecordings.value = true
  recordingsError.value = ''
  try {
    const r = await getTerminalRecordings({
      username: filters.value.username.trim() || undefined,
      hostId: filters.value.hostId ? Number(filters.value.hostId) : undefined,
      from: filters.value.from || undefined,
      to: filters.value.to || undefined,
      page: page.value,
      size: pageSize,
    })
    if (seq !== recordingsSeq) return
    if (r.code === 0) {
      recordings.value = r.data.items || []
      total.value = r.data.total || 0
    } else {
      recordingsError.value = r.message || '加载录像列表失败'
    }
  } catch (e) {
    if (seq === recordingsSeq) recordingsError.value = toErrorText(e, '加载录像列表失败')
  } finally {
    if (seq === recordingsSeq) loadingRecordings.value = false
  }
}

function search() {
  page.value = 0
  loadRecordings()
}

function resetFilters() {
  filters.value = { username: '', hostId: '', from: '', to: '' }
  search()
}

/** 翻页后重新拉取这一页的录像；PanelPager 只报页码，拉取留在页面里。 */
function goPage(p: number) {
  page.value = p
  loadRecordings()
}

// ==================== 回放 ====================

interface ReplayFrame {
  t: number
  kind: 'o' | 'r'
  data?: string
  cols?: number
  rows?: number
}

const replayOpen = ref(false)
const replayLoading = ref(false)
const replayError = ref('')
const replayMeta = ref<AdminTerminalRecording | null>(null)
const replayTruncated = ref(false)
const replayEnd = ref('')
const frames = ref<ReplayFrame[]>([])
const replayHeader = ref({ cols: 80, rows: 24 })
const termEl = ref<HTMLElement | null>(null)
const playing = ref(false)
const speed = ref(2)
const frameIdx = ref(0)
const progress = ref(0)

let term: Terminal | null = null
watch(currentTheme, () => { if (term) term.options.theme = terminalTheme() })
let playTimer: number | null = null

function parseFrames(events: string[]): { header: { cols: number; rows: number }; list: ReplayFrame[]; end: string } {
  const list: ReplayFrame[] = []
  let header = { cols: 80, rows: 24 }
  let end = ''
  for (const line of events) {
    let e: Record<string, unknown>
    try {
      e = JSON.parse(line) as Record<string, unknown>
    } catch {
      continue
    }
    if (e.type === 'header') {
      header = {
        cols: typeof e.cols === 'number' ? e.cols : 80,
        rows: typeof e.rows === 'number' ? e.rows : 24,
      }
      continue
    }
    if (typeof e.end === 'string') end = e.end
    if (typeof e.t !== 'number') continue
    if (typeof e.o === 'string') {
      list.push({ t: e.t, kind: 'o', data: e.o })
    } else if (Array.isArray(e.r) && e.r.length >= 2) {
      list.push({ t: e.t, kind: 'r', cols: Number(e.r[0]), rows: Number(e.r[1]) })
    }
    // {x: "recording truncated"} 只在列表上提示，不参与回放
  }
  return { header, list, end }
}

function disposeTerm() {
  clearTimer()
  playing.value = false
  if (term) {
    term.dispose()
    term = null
  }
}

function clearTimer() {
  if (playTimer !== null) {
    clearTimeout(playTimer)
    playTimer = null
  }
}

function initTerminal() {
  if (!termEl.value) return
  term?.dispose()
  term = new Terminal({
    cols: replayHeader.value.cols,
    rows: replayHeader.value.rows,
    cursorBlink: false,
    disableStdin: true,
    fontSize: 13,
    fontFamily: "'JetBrains Mono', Consolas, 'Courier New', monospace",
    scrollback: 10000,
    theme: terminalTheme(),
  })
  // FitAddon 只为打开渲染器；回放时尺寸以录像里的 cols/rows 为准，
  // 不调用 fit()，否则会把画面重排成和当时不一样的样子。
  term.loadAddon(new FitAddon())
  term.open(termEl.value)
}

function applyFrame(f: ReplayFrame) {
  if (!term) return
  if (f.kind === 'o' && f.data) {
    term.write(f.data)
  } else if (f.kind === 'r' && f.cols && f.rows) {
    term.resize(f.cols, f.rows)
  }
}

function scheduleNext() {
  clearTimer()
  if (!playing.value || !term) return
  const list = frames.value
  if (frameIdx.value >= list.length) {
    playing.value = false
    progress.value = 100
    return
  }
  const i = frameIdx.value
  const prevT = i === 0 ? 0 : list[i - 1].t
  const gap = Math.max(0, list[i].t - prevT)
  // 长时间空闲（比如去泡了杯咖啡）不要真的等那么久
  const delay = Math.min(gap / speed.value, 2000)
  playTimer = window.setTimeout(() => {
    applyFrame(frames.value[i])
    frameIdx.value = i + 1
    progress.value = list.length ? Math.round(((i + 1) / list.length) * 100) : 100
    scheduleNext()
  }, delay)
}

function play() {
  if (!term || !frames.value.length) return
  if (frameIdx.value >= frames.value.length) {
    replay()
    return
  }
  playing.value = true
  scheduleNext()
}

function pause() {
  playing.value = false
  clearTimer()
}

function togglePlay() {
  if (playing.value) {
    pause()
  } else {
    play()
  }
}

function replay() {
  clearTimer()
  frameIdx.value = 0
  progress.value = 0
  if (!termEl.value) return
  initTerminal()
  playing.value = true
  scheduleNext()
}

function setSpeed(v: number) {
  speed.value = v
  if (playing.value) {
    // 重新按新速度排下一帧
    scheduleNext()
  }
}

/** 回放请求序号：关闭弹窗或点另一条录像后，旧响应不能把内容画回来。 */
let replaySeq = 0

async function openReplay(row: AdminTerminalRecording) {
  const seq = ++replaySeq
  replayOpen.value = true
  replayLoading.value = true
  replayError.value = ''
  replayMeta.value = row
  replayTruncated.value = false
  replayEnd.value = ''
  frames.value = []
  frameIdx.value = 0
  progress.value = 0
  playing.value = false
  disposeTerm()

  try {
    const r = await getTerminalRecording(row.id)
    if (seq !== replaySeq) return
    if (r.code !== 0) {
      replayError.value = r.message || '加载录像失败'
      return
    }
    const parsed = parseFrames(r.data.events || [])
    replayEnd.value = parsed.end
    replayHeader.value = parsed.header
    frames.value = parsed.list
    replayTruncated.value = !!r.data.eventsTruncated
    replayMeta.value = r.data.recording
    await nextTick()
    if (seq !== replaySeq || !replayOpen.value) return
    initTerminal()
    if (frames.value.length) {
      play()
    }
  } catch (e) {
    if (seq === replaySeq) replayError.value = toErrorText(e, '加载录像失败')
  } finally {
    if (seq === replaySeq) replayLoading.value = false
  }
}

function closeReplay() {
  // 关闭时作废在途回放：重新打开另一条录像不会被旧结果覆盖
  replaySeq += 1
  replayOpen.value = false
  replayLoading.value = false
  disposeTerm()
  frames.value = []
}

watch(replayOpen, (open) => { if (!open) closeReplay() }, { flush: 'sync' })
const downloading = ref<number | null>(null)
let recordingDownload: AbortController | undefined
async function downloadRecording(row: AdminTerminalRecording) {
  if (downloading.value !== null) return
  downloading.value = row.id
  const controller = new AbortController()
  recordingDownload = controller
  try {
    const file = await downloadTerminalRecording(row.id, controller.signal)
    if (viewAlive) saveDownload(file)
  } catch (error) {
    if (viewAlive && !controller.signal.aborted) ElMessage.error(toErrorText(error, '下载录像失败'))
  } finally { downloading.value = null }
}

// ==================== 展示辅助 ====================

function fmtTime(v: string | number | null | undefined): string {
  if (v === null || v === undefined || v === '') return '—'
  const d = typeof v === 'number' ? new Date(v) : new Date(v)
  if (Number.isNaN(d.getTime())) return '—'
  return d.toLocaleString('zh-CN', { hour12: false })
}

function fmtDuration(ms: number | null | undefined): string {
  if (!ms || ms < 0) return '—'
  const s = Math.round(ms / 1000)
  if (s < 60) return `${s} 秒`
  const m = Math.floor(s / 60)
  if (m < 60) return `${m} 分 ${s % 60} 秒`
  const h = Math.floor(m / 60)
  return `${h} 小时 ${m % 60} 分`
}

function fmtSize(bytes: number | null | undefined): string {
  if (!bytes || bytes <= 0) return '—'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

function statusLabel(s: string): string {
  switch (s) {
    case 'RUNNING': return '录制中'
    case 'COMPLETED': return '已结束'
    case 'FORCE_CLOSED': return '被强制断开'
    case 'TRUNCATED': return '录制已截断'
    case 'FAILED': return '录制失败'
    default: return s
  }
}

/**
 * 录像状态 → PanelStatus 认识的词。
 *
 * <p>后端的状态词是 RUNNING / FORCE_CLOSED 这类大写枚举，直接喂给 PanelStatus 会落到
 * 「认不出就不着色」的中性灰。这里只做词表翻译，文案仍由 {@link statusLabel} 给。
 */
function statusTone(s: string): string {
  switch (s) {
    case 'RUNNING': return 'running'
    case 'COMPLETED': return 'success'
    case 'FORCE_CLOSED':
    case 'FAILED': return 'failed'
    case 'TRUNCATED': return 'paused'
    default: return s
  }
}

// ==================== 页内页签 ====================

const tab = ref<'live' | 'recordings'>('live')

const tabs = computed(() => [
  { key: 'live', label: '在线会话', count: features.value.liveSessions ? sessions.value.length : undefined },
  { key: 'recordings', label: '会话录像', count: featuresLoaded.value ? total.value : undefined },
])

// ==================== 生命周期 ====================

async function reloadFeatures() {
  await loadFeatures()
  if (!viewAlive || featuresError.value) return
  await Promise.all([loadHosts(), loadSessions(), loadRecordings()])
}
onMounted(async () => {
  await reloadFeatures()
  if (!viewAlive) return
  refreshTimer = window.setInterval(loadSessions, 10_000)
})

onBeforeUnmount(() => {
  viewAlive = false
  featuresSeq++
  sessionsSeq++
  recordingsSeq++
  replaySeq++
  recordingDownload?.abort()
  if (refreshTimer) clearInterval(refreshTimer)
  disposeTerm()
})
</script>

<template>
  <div class="sk-page admin-term-page">
    <div class="sk-body">
      <!-- 堡垒机级会话监管头栏 -->
      <ResourceHeading title="会话监管">
        <template #badge>
              <span v-if="featuresLoaded && !featuresError" class="at-state-pill" :class="{ ok: features.liveSessions }">
                <i aria-hidden="true" />{{ features.liveSessions ? '实时监管运行中' : '实时监管未开启' }}
              </span>
              <span v-if="featuresLoaded && !featuresError" class="at-state-pill" :class="{ ok: features.recording }">
                <i aria-hidden="true" />{{ features.recording ? '会话录制中' : '新录制已暂停' }}
              </span></template>
        <template #meta>集中监控团队在线终端会话与审计录像，支持一键强制阻断、倍速回放及安全留档下载</template>
        <template #actions>
        <div class="at-hero-actions">
          <button v-if="features.platformAdmin" class="sk-btn" @click="goPermissions">策略配置</button>
          <button class="sk-btn sk-btn-primary" :disabled="loadingSessions" @click="loadSessions">
            刷新在线会话
          </button>
        </div></template>
      </ResourceHeading>

      <!-- 4 列监管态势 KPI -->
      <div v-if="featuresLoaded && !featuresError" class="at-kpi-strip">
        <div class="at-kpi" :class="{ 'is-ok': features.liveSessions && sessions.length > 0 }">
          <span>当前在线会话</span>
          <strong>{{ features.liveSessions ? sessions.length : '—' }}</strong>
          <small>{{ features.liveSessions ? '每 10 秒自动刷新' : '需在用户权限开启' }}</small>
        </div>
        <div class="at-kpi is-blue">
          <span>审计录像总计</span>
          <strong>{{ total }}</strong>
          <small>支持在线回放与导出</small>
        </div>
        <div class="at-kpi">
          <span>会话时长上限</span>
          <strong>{{ features.sessionLimits && features.sessionMaxMinutes ? `${features.sessionMaxMinutes}m` : '不限' }}</strong>
          <small>{{ features.sessionLimits ? '超时自动断开' : '未启用时长限制' }}</small>
        </div>
        <div class="at-kpi">
          <span>允许访问时段</span>
          <strong class="is-sm">{{ features.allowedHours || '0–24' }}</strong>
          <small>{{ features.auditChain ? '审计链校验已启用' : '标准录像存储' }}</small>
        </div>
      </div>

      <ModuleTabs v-model="tab" :tabs="tabs" aria-label="终端会话分区" />
      <PanelState v-if="featuresError" kind="error" title="会话管控配置读取失败" :message="featuresError" @retry="reloadFeatures" />

      <!-- 在线会话 -->
      <PanelCard
        v-if="!featuresError && tab === 'live'"
        title="在线会话"
        :hint="features.liveSessions ? `当前活跃 ${sessions.length} 条 · 可随时强制阻断` : '在「用户权限」开启实时监管后生效'"
        flush
      >
        <PanelState
          v-if="featuresLoaded && !features.liveSessions"
          kind="info"
          title="在线会话监管未开启"
          message="开启后可实时查看所有团队成员正在连接的 SSH 终端，并在异常时一键强制断开。"
        >
          <button v-if="features.platformAdmin" class="sk-btn sk-btn-primary" @click="goPermissions">去「用户权限」开启</button>
        </PanelState>
        <PanelState
          v-else-if="sessionsError"
          kind="error"
          title="在线会话读取失败"
          :message="sessionsError"
          @retry="loadSessions"
        />
        <PanelState
          v-else-if="loadingSessions && !sessions.length"
          kind="loading"
          title="正在读取在线会话…"
        />
        <PanelState
          v-else-if="!sessions.length"
          kind="empty"
          title="暂无在线终端会话"
          message="用户从「终端」连上受管主机后会实时出现在这里。"
        />
        <el-table v-else :data="sessions" style="width: 100%" empty-text="暂无在线终端会话">
          <el-table-column prop="username" label="操作者" min-width="140" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="at-user-cell"><i class="at-live-dot" aria-hidden="true" />{{ row.username }}</span>
            </template>
          </el-table-column>
          <el-table-column label="目标主机" min-width="180" show-overflow-tooltip>
            <template #default="{ row }">{{ row.hostName || '#' + row.hostId }}</template>
          </el-table-column>
          <el-table-column label="来源 IP" min-width="150" show-overflow-tooltip>
            <template #default="{ row }"><span class="at-ip-pill mono">{{ row.clientIp || '—' }}</span></template>
          </el-table-column>
          <el-table-column label="开始时间" min-width="175">
            <template #default="{ row }"><span class="mono">{{ fmtTime(row.openedAt) }}</span></template>
          </el-table-column>
          <el-table-column label="最近活动" min-width="175">
            <template #default="{ row }"><span class="mono">{{ fmtTime(row.lastActive) }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="116" fixed="right">
            <template #default="{ row }">
              <button class="link-btn danger" :disabled="closing !== null" @click="kick(row)">{{ closing === row.id ? '断开中…' : '强制断开' }}</button>
            </template>
          </el-table-column>
        </el-table>
      </PanelCard>

      <!-- 会话录像 -->
      <PanelCard
        v-if="!featuresError && tab === 'recordings'"
        class="recording-panel"
        title="会话录像"
        :hint="featuresLoaded && !features.recording ? '新会话录制已关闭 · 历史录像仍可正常回放与下载' : `共 ${total} 条录像记录`"
        flush
      >
        <template #actions>
          <PanelSearch v-model="filters.username" placeholder="操作者" style="width: 150px" @search="search" />
          <HostSelect
            :model-value="filters.hostId"
            :hosts="hostOptions"
            aria-label="按主机筛选录像"
            all-option="全部主机"
            all-value=""
            @change="(id) => (filters.hostId = String(id))"
            @select-all="filters.hostId = ''"
          />
          <label class="date-field">
            <span>从</span>
            <input v-model="filters.from" type="date" class="date-ipt" />
          </label>
          <label class="date-field">
            <span>到</span>
            <input v-model="filters.to" type="date" class="date-ipt" />
          </label>
          <button class="sk-btn sk-btn-primary" @click="search">查询</button>
          <button class="sk-btn sk-btn-ghost" @click="resetFilters">重置</button>
        </template>

        <PanelState
          v-if="recordingsError"
          kind="error"
          title="录像列表读取失败"
          :message="recordingsError"
          @retry="loadRecordings"
        />
        <PanelState
          v-else-if="loadingRecordings && !recordings.length"
          kind="loading"
          title="正在读取录像列表…"
        />
        <PanelState
          v-else-if="!recordings.length"
          kind="empty"
          title="暂无录像"
          message="开启终端录像后，受管主机的交互式终端记录会自动沉淀到这里。"
        />
        <template v-else>
          <div class="recording-list">
            <table class="responsive-records recording-table" aria-label="会话录像">
              <thead>
                <tr>
                  <th scope="col">开始时间</th><th scope="col">操作者</th><th scope="col">主机</th>
                  <th scope="col">时长</th><th scope="col">大小</th><th scope="col">状态</th><th scope="col">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="row in recordings" :key="row.id">
                  <th scope="row" class="mono">{{ fmtTime(row.startedAt) }}</th>
                  <td><span class="record-label">操作者</span>{{ row.username }}</td>
                  <td><span class="record-label">主机</span>{{ row.hostName || '#' + row.hostId }}</td>
                  <td><span class="record-label">时长</span><span class="mono">{{ fmtDuration(row.durationMs) }}</span></td>
                  <td><span class="record-label">大小</span><span class="mono">{{ fmtSize(row.sizeBytes) }}</span></td>
                  <td class="record-state">
                    <PanelStatus :status="statusTone(row.status)" :label="statusLabel(row.status)" />
                    <span v-if="row.closedBy" class="closed-by">由 {{ row.closedBy }} 关闭</span>
                  </td>
                  <td>
                    <div class="at-row-acts" role="group" :aria-label="row.username + ' 的录像操作'">
                      <button class="link-btn" @click="openReplay(row)">回放</button>
                      <button class="link-btn" :disabled="downloading !== null" @click="downloadRecording(row)">{{ downloading === row.id ? '下载中…' : '下载' }}</button>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>

          <PanelPager
            :page="page"
            :page-size="pageSize"
            :total="total"
            @update:page="goPage"
          />
        </template>
      </PanelCard>
    </div>

    <!-- 回放弹窗 -->
    <el-dialog
      v-model="replayOpen"
      title="会话回放"
      width="min(900px, 94vw)"
      append-to-body
      @closed="closeReplay"
     align-center>
      <div v-if="replayMeta" class="replay-meta">
        <span><b>{{ replayMeta.username }}</b> @ {{ replayMeta.hostName || '#' + replayMeta.hostId }}</span>
        <span>{{ fmtTime(replayMeta.startedAt) }}</span>
        <span>{{ fmtDuration(replayMeta.durationMs) }}</span>
        <span v-if="replayMeta.clientIp">来源 {{ replayMeta.clientIp }}</span>
        <span v-if="replayEnd">{{ replayEnd }}</span>
      </div>

      <div v-if="replayError" class="notice">{{ replayError }}</div>
      <div v-else-if="replayLoading" class="replay-loading">正在加载录像…</div>

      <div class="replay-stage">
        <div ref="termEl" class="replay-term"></div>
      </div>

      <div v-if="replayTruncated" class="replay-warn">
        录像事件超过单次读取上限，只显示了前一部分。
      </div>
      <div v-else-if="!replayLoading && !replayError && !frames.length" class="replay-loading">
        这段录像没有可回放的输出。
      </div>

      <template #footer>
        <div class="replay-controls">
          <button class="sk-btn sk-btn-primary" :disabled="!frames.length" @click="togglePlay">
            {{ playing ? '暂停' : '播放' }}
          </button>
          <button class="sk-btn sk-btn-ghost" :disabled="!frames.length" @click="replay">重播</button>
          <div class="speed">
            <button
              v-for="v in [1, 2, 4]"
              :key="v"
              class="speed-btn"
              :class="{ on: speed === v }"
              @click="setSpeed(v)"
            >
              {{ v }}x
            </button>
          </div>
          <div class="progress">
            <div class="progress-bar" :style="{ width: progress + '%' }"></div>
          </div>
          <span class="progress-text">{{ progress }}%</span>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.at-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding: 16px 20px;
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: linear-gradient(120deg, color-mix(in srgb, var(--accent-soft) 55%, var(--bg-card)) 0%, var(--bg-card) 60%);
  box-shadow: var(--shadow-card);
}
.at-hero-left { display: flex; align-items: center; gap: 14px; min-width: 0; }
.at-hero-ico {
  width: 44px;
  height: 44px;
  flex: none;
  border-radius: 11px;
  background: linear-gradient(135deg, var(--accent) 0%, #3b82f6 100%);
  color: #fff;
  display: grid;
  place-items: center;
  box-shadow: 0 6px 14px rgb(0 94 235 / 0.22);
}
.at-hero-title { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.at-hero-title h1 { margin: 0; font-size: 18px; font-weight: 650; color: var(--text); }
.at-state-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--bg-card);
  border: 1px solid var(--border);
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 500;
}
.at-state-pill i { width: 6px; height: 6px; border-radius: 50%; background: var(--text-faint); }
.at-state-pill.ok { border-color: color-mix(in srgb, var(--success) 38%, transparent); background: var(--success-soft); color: var(--success); }
.at-state-pill.ok i { background: var(--success); }
.at-hero-left p { margin: 4px 0 0; font-size: 12.5px; color: var(--text-muted); }
.at-hero-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }

.at-kpi-strip { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.at-kpi { display: flex; flex-direction: column; gap: 4px; padding: 14px 16px; border: 1px solid var(--card-border); border-radius: var(--r-md); background: var(--bg-card); box-shadow: var(--shadow-card); }
.at-kpi span { font-size: 12.5px; color: var(--text-muted); }
.at-kpi strong { font: 700 24px/1.15 var(--font-mono); color: var(--text); font-variant-numeric: tabular-nums; }
.at-kpi strong.is-sm { font-size: 18px; }
.at-kpi.is-ok strong { color: var(--success); }
.at-kpi.is-blue strong { color: var(--accent); }
.at-kpi small { font-size: 11.5px; color: var(--text-faint); }

.at-user-cell { display: inline-flex; align-items: center; gap: 7px; font-weight: 500; }
.at-live-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--success); box-shadow: 0 0 0 3px color-mix(in srgb, var(--success) 20%, transparent); }
.at-ip-pill { padding: 1px 7px; border-radius: 4px; background: var(--bg-subtle); border: 1px solid var(--border); }
.at-row-acts { display: flex; align-items: center; gap: 12px; }
.recording-list { container: record-list / inline-size; }
.recording-table thead th:first-child { width: 192px; }
.recording-table thead th:nth-child(4),
.recording-table thead th:nth-child(5) { width: 110px; }
.recording-table thead th:last-child { width: 148px; }
.recording-table .link-btn { padding: 5px 0; min-height: 32px; }
.record-label { display: none; }
@container record-list (max-width: 960px) {
  .recording-table tbody tr {
    display: grid;
    grid-template-columns: minmax(0, 1.2fr) minmax(0, 1fr);
    align-items: center;
    gap: 10px;
    border-top: 1px solid var(--border);
    padding: 14px 16px;
  }
  .record-state { grid-area: 1 / 2; justify-self: end; }
  .record-label { display: block; margin-bottom: 3px; color: var(--text-muted); font-size: 12px; }
  .recording-table td:last-child { grid-column: 1 / -1; }
  .recording-table .link-btn { flex: 1; min-height: 36px; background: var(--bg-subtle); border-radius: 8px; }
}
@media (max-width: 600px) {
  .recording-panel :deep(.p-card-actions) { display: grid; grid-template-columns: repeat(2,minmax(0,1fr)); }
  .recording-panel :deep(.host-select), .recording-panel :deep(.p-search) { grid-column: 1 / -1; }
  .recording-panel .date-field { min-width: 0; flex-direction: column; align-items: stretch; }
  .recording-panel .date-ipt { width: 100%; min-width: 0; padding-inline: 4px; font-size: 13px; }
}

/* 录像筛选条上的日期输入：原生控件，只统一高度与描边，和旁边的搜索框、下拉对齐 */
.date-field {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.date-ipt {
  box-sizing: border-box;
  height: 36px;
  padding: 0 10px;
  border: 1px solid var(--border-strong);
  border-radius: 9px;
  background: var(--bg-input);
  color: var(--text);
  font-family: inherit;
  font-size: 14px;
  outline: none;
}

.date-ipt:focus {
  border-color: var(--accent);
}

.mono {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
}

.closed-by {
  margin-left: 6px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.replay-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  padding: 8px 0 12px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.replay-stage {
  width: 100%;
  max-height: 60vh;
  overflow: auto;
  border-radius: 8px;
  background: var(--term-bg);
}

.replay-term {
  padding: 8px;
}

.replay-loading {
  padding: 24px 0;
  text-align: center;
  color: var(--text-muted);
  font-size: var(--fs-sm);
}

.replay-warn {
  margin-top: 8px;
  padding: 8px 10px;
  border-radius: 6px;
  background: var(--warn-soft);
  color: var(--warn);
  font-size: var(--fs-xs);
}

.replay-controls {
  display: flex;
  align-items: center;
  gap: 10px;
}

.speed {
  display: flex;
  gap: 4px;
}

.speed-btn {
  border: 1px solid var(--border);
  background: transparent;
  color: var(--text-muted);
  border-radius: 6px;
  padding: 2px 8px;
  font-size: var(--fs-xs);
  cursor: pointer;
}

.speed-btn.on {
  border-color: var(--accent);
  color: var(--accent);
}

.progress {
  flex: 1;
  height: 4px;
  border-radius: 999px;
  background: var(--bg-subtle);
  overflow: hidden;
}

.progress-bar {
  height: 100%;
  background: var(--accent);
  transition: width var(--dur-fast) linear;
}

.progress-text {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  min-width: 36px;
  text-align: right;
}
</style>

<script setup lang="ts">
import '@/styles/pages/side-rail.css'
import '@/styles/pages/terminal-tools.css'
import '@/styles/pages/terminal.css'
import PageMark from "@/ridge/PageMark.vue"
import RIcon from "@/ridge/RIcon.vue"
import { workspaceKey, workspacePath } from '@/utils/workspace'
import { toErrorText } from '@/api/http'
import { useTheme, terminalTheme } from '@/composables/useTheme'
const { currentTheme } = useTheme()
import {
  computed,
  nextTick,
  onActivated,
  onBeforeUnmount,
  onDeactivated,
  onMounted,
  ref,
  shallowRef,
  watch,
} from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from '@/plugins/element-plus'
import TerminalAiSetting from '@/components/TerminalAiSetting.vue'
import TerminalBlocklistSetting from '@/components/TerminalBlocklistSetting.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import { listHosts, testHost, type Host } from '@/api/host'
import { listHostGroups, type HostGroup } from '@/api/hostGroup'
import { getMyTeams, type Team } from '@/api/team'
import { useEdition } from '@/composables/useEdition'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { firstBy } from '@/utils/rowIndex'
import { routeId } from '@/utils/entityId'
import TerminalBatchActions from './TerminalBatchActions.vue'
import { terminalTicket } from '@/api/terminal'
import { onAuthRevoked, useAuthStore } from '@/stores/auth'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'

// 必须显式声明名字：布局层用 <keep-alive include="TerminalView"> 缓存本页，
// 缓存命中靠组件名匹配。切到别的页面时组件不销毁，终端连接才不会断。
defineOptions({ name: 'TerminalView' })

const router = useRouter()
const route = useRoute()

interface TabMeta {
  hostId: number
  hostName: string
  addr: string
  teamId: number | null
}

interface Runtime {
  term: Terminal
  fit: FitAddon
  ws: WebSocket
  connected: boolean
  warned: boolean
  mode: 'interactive' | 'guarded'
}

/** 终端页四个页签：终端 / 主机 / 快速命令 / 配置。 */
type PageTab = 'terminal' | 'hosts' | 'quick' | 'config'
const pageTab = ref<PageTab>('terminal')

interface TermPrefs {
  fontSize: number
  lineHeight: number
  cursorBlink: boolean
  scrollback: number
}
const PREFS_KEY = workspaceKey('aiops.term.prefs.v1')
const DEFAULT_PREFS: TermPrefs = { fontSize: 13, lineHeight: 1.2, cursorBlink: true, scrollback: 5000 }

function loadPrefs(): TermPrefs {
  try {
    const raw = localStorage.getItem(PREFS_KEY)
    if (raw) {
      const v = JSON.parse(raw)
      return {
        fontSize: Number(v.fontSize) || DEFAULT_PREFS.fontSize,
        lineHeight: Number(v.lineHeight) || DEFAULT_PREFS.lineHeight,
        cursorBlink: v.cursorBlink !== false,
        scrollback: Number(v.scrollback) || DEFAULT_PREFS.scrollback,
      }
    }
  } catch {
    // 存储不可用就用默认值
  }
  return { ...DEFAULT_PREFS }
}

const prefs = ref<TermPrefs>(loadPrefs())

const MAX_TABS = 9
const { enterprise } = useEdition()
const { activeTeamId } = useActiveTeam()
const teamId = computed(() => enterprise.value ? activeTeamId.value : null)
const privateHosts = ref(teamId.value == null)
const team = ref<Team>()
const teamOperable = computed(() => team.value?.myRole === 'ADMIN' || team.value?.myRole === 'OPERATOR')
const teamBlocked = computed(() => !privateHosts.value && !teamOperable.value)
const directory = ref<Host[]>([])
const groups = ref<HostGroup[]>([])
const hosts = computed(() => directory.value.filter(h => privateHosts.value ? h.teamId == null : h.teamId === teamId.value))
const hostIndex = computed(() => firstBy(hosts.value, h => h.id))
const scopedGroups = computed(() => groups.value.filter(g => g.hostIds.length && g.hostIds.every(id => hostIndex.value.has(id))))
const groupError = ref('')
const tabs = shallowRef<TabMeta[]>([])
const activeId = ref<number | null>(null)
const singlePane = ref(false)
const tiled = computed(() => !singlePane.value && tabs.value.length > 1)
const tabStrip = ref<HTMLElement>()
const syncIds = ref<number[]>([])
const pickerOpen = ref(false)
const status = ref<Record<number, boolean>>({})
const opening = (id: number) => status.value[id] == null && tabs.value.some(t => t.hostId === id)
const recordingStatus = ref<Record<number, string>>({})
const sessionModes = ref<Record<number, 'interactive' | 'guarded'>>({})
const confirmations = ref<Record<number, { hostId: number; command: string; reason: string }>>({})
const pendingConfirm = computed(() => activeId.value == null ? undefined : confirmations.value[activeId.value])
const currentMode = computed(() => activeId.value == null ? undefined : sessionModes.value[activeId.value])
const currentRecordingLabel = computed(() => {
  if (activeId.value == null || !status.value[activeId.value]) return ''
  const state = recordingStatus.value[activeId.value]
  if (state === 'recording') return '录制中'
  if (state === 'failed') return '录制失败'
  if (state === 'truncated') return '录像已截断'
  return ''
})
/** AI 助手设置弹窗。 */
const aiOpen = ref(false)

/** AI 生成命令时的遮罩与结果提示。 */
const aiNotice = ref({ visible: false, loading: false, level: 'info', message: '' })
let aiNoticeTimer: ReturnType<typeof setTimeout> | null = null

const runtime = new Map<number, Runtime>()
watch(currentTheme, () => { for (const rt of runtime.values()) rt.term.options.theme = terminalTheme() })
const termEls = new Map<number, HTMLElement>()
const resizeObserver = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(() => {
  if (pageActive) refitAll()
})

function setTermEl(hostId: number, el: unknown) {
  const old = termEls.get(hostId)
  if (old === el) return
  if (old) resizeObserver?.unobserve(old)
  if (el instanceof HTMLElement) {
    termEls.set(hostId, el)
    resizeObserver?.observe(el)
  } else termEls.delete(hostId)
}

/** 内置快速命令：只读、不会改动目标机。 */
const BUILTIN_COMMANDS: Array<{ label: string; cmd: string }> = [
  { label: '系统信息', cmd: 'uname -a' },
  { label: '运行时间', cmd: 'uptime' },
  { label: '磁盘使用', cmd: 'df -h' },
  { label: '内存占用', cmd: 'free -m' },
  { label: 'CPU 前 15', cmd: 'ps aux --sort=-%cpu | head -15' },
  { label: '监听端口', cmd: 'ss -tlnp' },
  { label: '最近登录', cmd: 'last -n 10' },
  { label: '系统日志', cmd: 'journalctl -n 50 --no-pager' },
  { label: '运行中服务', cmd: 'systemctl list-units --type=service --state=running | head -20' },
  { label: '网卡地址', cmd: 'ip -brief addr' },
]

const QUICK_KEY = workspaceKey('aiops.term.quick.session')
const auth = useAuthStore()
const customCommands = ref<Array<{ label: string; cmd: string }>>(loadCustomCommands())

function loadCustomCommands(): Array<{ label: string; cmd: string }> {
  try {
    if (!auth.loggedIn || !auth.username) return []
    const raw = sessionStorage.getItem(QUICK_KEY)
    const saved = raw ? JSON.parse(raw) : null
    if (!saved || saved.username !== auth.username || !Array.isArray(saved.commands)) return []
    return saved.commands.filter((x: { label?: unknown; cmd?: unknown }) =>
      x && typeof x.label === 'string' && typeof x.cmd === 'string')
  } catch {
    return []
  }
}

const newLabel = ref('')
const newCmd = ref('')

onAuthRevoked(() => {
  customCommands.value = []
  newLabel.value = ''
  newCmd.value = ''
  loadVersion++
  directory.value = []
  groups.value = []
  routeHostHandled = ''
  closeConnections()
})

const allCommands = computed(() => [...BUILTIN_COMMANDS, ...customCommands.value])

function addCommand() {
  if (!auth.loggedIn || !auth.username) {
    ElMessage.warning('登录状态已变化，请刷新页面')
    return
  }
  const label = newLabel.value.trim()
  const cmd = newCmd.value.trim()
  if (!label || !cmd) {
    ElMessage.warning('请填写名称和命令')
    return
  }
  customCommands.value = [...customCommands.value, { label, cmd }]
  newLabel.value = ''
  newCmd.value = ''
  saveCustomCommands()
}

function removeCommand(index: number) {
  customCommands.value = customCommands.value.filter((_, i) => i !== index)
  saveCustomCommands()
}

function saveCustomCommands() {
  try {
    if (!auth.loggedIn || !auth.username) return
    sessionStorage.setItem(QUICK_KEY, JSON.stringify({ username: auth.username, commands: customCommands.value }))
  } catch {
    // 存不了就只在本次会话生效
  }
}

let loadVersion = 0
async function loadHosts() {
  const version = ++loadVersion
  void listHostGroups().then(r => {
    if (version !== loadVersion) return
    if (r.code !== 0) throw new Error(r.message)
    groups.value = r.data ?? []
    groupError.value = ''
  }).catch(e => {
    if (version !== loadVersion) return
    groups.value = []
    groupError.value = toErrorText(e, '资源组加载失败，可单独选择主机')
  })
  try {
    const [r, membership] = await Promise.all([
      listHosts(), teamId.value == null ? null : getMyTeams().catch(() => null),
    ])
    if (version !== loadVersion) return
    if (r.code !== 0) throw new Error(r.message)
    team.value = membership?.code === 0 ? membership.data.find(t => t.id === teamId.value) : undefined
    directory.value = (r.data ?? []).filter(h => h.teamId == null || h.teamId === teamId.value)
    for (const t of tabs.value) {
      const h = directory.value.find(h => h.id === t.hostId)
      if (!h || (h.teamId ?? null) !== t.teamId || (t.teamId != null && team.value?.myRole === 'READONLY')) closeTab(t.hostId)
    }
  } catch (e) {
    if (version === loadVersion) ElMessage.error(toErrorText(e, '加载主机失败'))
  }
}

const choice = ref<'connect' | 'sync' | null>(null)
const candidates = ref<Host[]>([])
const selected = ref<number[]>([])
const freeSlots = computed(() => MAX_TABS - tabs.value.length)
const syncTabs = computed(() => tabs.value.filter(t =>
  t.teamId === activeTab.value?.teamId && (t.teamId == null || teamOperable.value) &&
  status.value[t.hostId] && !confirmations.value[t.hostId]))
const canSync = computed(() => syncTabs.value.length > 1 && syncTabs.value.some(t => t.hostId === activeId.value))
const options = computed(() => choice.value === 'sync' ? syncTabs.value :
  candidates.value.filter(h => !status.value[h.id] && !opening(h.id)).map(h => ({
    hostId: h.id, hostName: h.name, addr: `${h.username}@${h.host}:${h.port}`,
  })))
const selectedNew = computed(() => selected.value.filter(id => !tabs.value.some(t => t.hostId === id)).length)

function leavePicker(event: FocusEvent) {
  if (!(event.currentTarget as HTMLElement).contains(event.relatedTarget as Node | null)) pickerOpen.value = false
}

function chooseHosts(list: Host[]) {
  pickerOpen.value = false
  candidates.value = list
  selected.value = []
  choice.value = 'connect'
}

function toggleSync() {
  if (syncIds.value.length) {
    syncIds.value = []
    if (activeId.value != null) focusTab(activeId.value)
  } else if (canSync.value && activeId.value != null) {
    selected.value = [activeId.value]
    choice.value = 'sync'
  }
}

function applyChoice() {
  const ids = options.value.map(o => o.hostId).filter(id => selected.value.includes(id))
  if (choice.value === 'sync') {
    if (ids.length < 2 || activeId.value == null || !ids.includes(activeId.value) || ids.length !== selected.value.length) return
    syncIds.value = ids
    choice.value = null
    focusTab(activeId.value)
  } else {
    choice.value = null
    void openTerminal(hosts.value.filter(h => ids.includes(h.id)))
  }
}

function stopSyncFor(id: number) {
  if (syncIds.value.includes(id)) syncIds.value = []
  if (choice.value === 'sync' && selected.value.includes(id)) choice.value = null
}

function focusTab(id: number) {
  if (activeId.value !== id) {
    activeId.value = id
    return
  }
  nextTick(() => {
    if (activeId.value !== id || !pageActive || pageTab.value !== 'terminal' || choice.value) return
    const nearest = { block: 'nearest', inline: 'nearest' } as const
    tabStrip.value?.querySelector('.term-tab-wrap.on')?.scrollIntoView?.(nearest)
    if (tiled.value) termEls.get(id)?.parentElement?.scrollIntoView?.(nearest)
    runtime.get(id)?.term.focus()
  })
}

async function openTerminal(target: Host | Host[]) {
  if (!pageActive || !auth.loggedIn || teamBlocked.value) return
  const list = Array.isArray(target) ? [...firstBy(target, h => h.id).values()] : [target]
  if (!list.length || list.some(h => (h.teamId ?? null) !== (privateHosts.value ? null : teamId.value))) return
  const fresh = list.filter(h => !tabs.value.some(t => t.hostId === h.id))
  if (fresh.length > freeSlots.value) {
    if (freeSlots.value > 0) chooseHosts(list)
    else ElMessage.warning(`已打开 ${MAX_TABS} 个终端，请先关闭不需要的会话`)
    return
  }
  pickerOpen.value = false
  pageTab.value = 'terminal'
  const previousActive = activeId.value
  const pending = list.filter(h => !status.value[h.id] && !opening(h.id))
  if (pending.length) syncIds.value = []
  if (list.length > 1) singlePane.value = false
  for (const h of pending) {
    if (runtime.has(h.id)) closeTab(h.id, false)
  }
  // 先按列表顺序占位，慢主机不会阻塞其他连接或改变焦点。
  const jobs = pending.map(h => openTab(h, previousActive))
  focusTab(pending[0]?.id ?? list[0].id)
  await Promise.all(jobs)
}

async function openTab(h: Host, previousActive: number | null) {
  const tab = { hostId: h.id, hostName: h.name, addr: `${h.host}:${h.port}`, teamId: h.teamId ?? null }
  tabs.value = [...tabs.value, tab]
  try {
    const test = await testHost(h.id)
    // 关闭后即使重开同一台主机，旧请求也不能再使用新标签。
    if (!tabs.value.includes(tab)) return
    if (test.code !== 0 || !test.data?.connected) {
      ElMessage.error(`${h.name} 连接失败：${test.data?.errorMessage || test.message || '主机连接测试失败'}`)
      closeTab(h.id, false, previousActive)
      return
    }
    const r = await terminalTicket(h.id)
    if (!tabs.value.includes(tab)) return
    if (r.code !== 0 || !r.data?.ticket) throw new Error(r.message || '换票失败')
    const el = termEls.get(h.id)
    if (!el) throw new Error('终端容器未就绪')
    const guarded = h.canManage === false || r.data.allowInteractive === false || r.data.mode === 'guarded'
    startSession(h, el, r.data.ticket, guarded ? 'guarded' : 'interactive')
  } catch (e) {
    if (!tabs.value.includes(tab)) return
    ElMessage.error(`${h.name} 连接失败：${toErrorText(e, '请检查主机和连接权限')}`)
    closeTab(h.id, false, previousActive)
  }
}

function startSession(h: Host, el: HTMLElement, ticket: string, connectMode: Runtime['mode']) {
  const proto = window.location.protocol === 'https:' ? 'wss' : 'ws'
  const base = proto + '://' + window.location.host
  const term = new Terminal({
    cursorBlink: prefs.value.cursorBlink,
    fontSize: prefs.value.fontSize,
    lineHeight: prefs.value.lineHeight,
    scrollback: prefs.value.scrollback,
    fontFamily: "'JetBrains Mono', Consolas, 'Courier New', monospace",
    theme: terminalTheme(),
  })
  const fit = new FitAddon()
  let ws: WebSocket
  try {
    term.loadAddon(fit)
    term.open(el)
    if (el.offsetWidth && el.offsetHeight) fit.fit()
    ws = new WebSocket(
      `${base}${workspacePath('/ws/terminal')}?ticket=${encodeURIComponent(ticket)}&mode=${connectMode}` +
        `&cols=${term.cols}&rows=${term.rows}`,
    )
  } catch (e) {
    term.dispose()
    throw e
  }
  const rt: Runtime = { term, fit, ws, connected: false, warned: false, mode: connectMode }
  runtime.set(h.id, rt)
  sessionModes.value[h.id] = connectMode

  ws.onopen = () => {
    send(rt, { type: 'resize', cols: term.cols, rows: term.rows })
  }
  ws.onmessage = (ev) => {
    let msg: Record<string, unknown>
    try {
      msg = JSON.parse(String(ev.data))
    } catch {
      return
    }
    if (msg.type === 'output') {
      term.write(String(msg.data ?? ''))
    } else if (msg.type === 'ready') {
      rt.connected = true
      rt.warned = false
      status.value[h.id] = true
      const actualMode = msg.mode === 'guarded' ? 'guarded' : connectMode
      rt.mode = actualMode
      sessionModes.value[h.id] = actualMode
      recordingStatus.value[h.id] = String(msg.recording ?? 'off')
      if (actualMode === 'interactive') {
        term.write('交互终端直接连接远端 Shell，仅记录会话开关，不逐条拦截或审计命令。' +
          (msg.recording === 'recording' ? '正在录制终端输出。' : '当前未录制。') + '\r\n')
      }
      if (activeId.value === h.id && !pickerOpen.value) focusTab(h.id)
    } else if (msg.type === 'recording') {
      recordingStatus.value[h.id] = String(msg.state ?? 'failed')
    } else if (msg.type === 'blocked') {
      stopSyncFor(h.id)
      delete confirmations.value[h.id]
      term.write(`\r\n\x1b[31m[安全护栏已拦截] ${msg.reason ?? '不允许执行该命令'}\x1b[0m\r\n$ `)
    } else if (msg.type === 'confirm') {
      const command = String(msg.command ?? '')
      const reason = String(msg.reason ?? '该命令属于高危操作，请确认是否执行')
      stopSyncFor(h.id)
      confirmations.value[h.id] = { hostId: h.id, command, reason }
      term.write(`\r\n\x1b[33m[需确认] ${reason}\x1b[0m\r\n`)
    } else if (msg.type === 'error') {
      term.write(`\r\n[错误] ${msg.message ?? ''}\r\n`)
    } else if (msg.type === 'closed') {
      stopSyncFor(h.id)
      delete confirmations.value[h.id]
      term.write(`\r\n[连接已断开] ${msg.message ?? ''}\r\n`)
      rt.connected = false
      rt.ws.close()
    } else if (msg.type === 'ai_notice') {
      showAiNotice(String(msg.level ?? 'info'), String(msg.message ?? ''))
    }
  }
  ws.onerror = () => { clearAiNotice(); term.write('\r\n[WebSocket 连接失败]\r\n') }
  ws.onclose = (ev) => {
    rt.connected = false
    if (routeHostHandled === String(h.id)) routeHostHandled = ''
    status.value[h.id] = false
    stopSyncFor(h.id)
    delete recordingStatus.value[h.id]
    delete sessionModes.value[h.id]
    delete confirmations.value[h.id]
    clearAiNotice()
    if (ev.code !== 1000 && !rt.warned) {
      rt.warned = true
      term.write(
        `\r\n[连接未建立] 请检查服务状态或联系管理员\r\n`,
      )
    }
  }

  let keyboardData: string | undefined
  term.onKey(({ key }) => { keyboardData = key })
  term.onData((data) => {
    const reply = keyboardData !== data && terminalReply.test(data)
    keyboardData = undefined
    if (runtime.get(h.id) === rt) handleInput(h.id, rt, data, reply)
  })
  term.onResize(({ cols, rows }) => send(rt, { type: 'resize', cols, rows }))
}

function respondPendingConfirm(approve: boolean) {
  const pending = pendingConfirm.value
  if (!pending) return
  const rt = runtime.get(pending.hostId)
  delete confirmations.value[pending.hostId]
  if (!rt || !rt.connected) return
  send(rt, { type: approve ? 'force' : 'cancel', command: pending.command })
  if (!approve) {
    rt.term.write('\x1b[90m[已取消]\x1b[0m\r\n$ ')
  }
  rt.term.focus()
}

function send(rt: Runtime, payload: unknown) {
  if (rt.ws.readyState === WebSocket.OPEN) {
    rt.ws.send(JSON.stringify(payload))
  }
}

// xterm 把 OSC、DCS、DA、DSR、光标和窗口报告也从 onData 发出。
const terminalReply = /^\x1b(?:\]\d+;.*(?:\x07|\x1b\\)|P.*\x1b\\|\[(?:[?>][\d;]*c|\d+n|\??\d+;\d+R|\??[\d;]+\$y|[\d;]+t|[IO]))$/

/** 按键原样透传：回显与行编辑都由远端 shell 负责。 */
function handleInput(id: number, rt: Runtime, data: string, reply: boolean) {
  if (reply) {
    send(rt, { type: 'input', data, line: '' })
    return
  }
  // 等 AI 出结果时冻结键盘：这段时间敲进去的字符会在命令回填后被拼到一起
  if (aiNotice.value.loading) return

  if (!pageActive || pageTab.value !== 'terminal' || choice.value || !auth.loggedIn) return
  if (syncIds.value.length) {
    if (activeId.value !== id || !syncIds.value.includes(id)) return
    const targets = syncIds.value.map(key => runtime.get(key))
    if (targets.some(t => !t?.connected || t.ws.readyState !== WebSocket.OPEN)) {
      syncIds.value = []
      ElMessage.warning('同步主机已断开，已停止同步输入')
      return
    }
    // 各终端的命令行可能不同，不能把一台的内容带给另一台。
    for (const target of targets) if (target) send(target, { type: 'input', data, line: '' })
    return
  }
  if (!rt.connected) {
    if (!rt.warned) {
      rt.warned = true
      rt.term.write('\r\n[尚未连接，输入未发送]\r\n')
    }
    return
  }

  // 只有回车才把当前行带给服务端：服务端据此识别「@ai …」并生成命令。
  const line = data === '\r' ? currentLine(rt) : ''
  send(rt, { type: 'input', data, line })
}

/**
 * 读光标所在的那一行。前端只拿得到屏幕，所以提示符（root@x:~#）也会一起带上，
 * 服务端会先切掉提示符再判断是不是 AI 触发。
 */
function currentLine(rt: Runtime): string {
  const buffer = rt.term.buffer.active
  if (!buffer) return ''
  const cursorRow = buffer.baseY + buffer.cursorY
  let startRow = cursorRow
  for (let row = cursorRow; row > 0; row--) {
    const line = buffer.getLine(row)
    if (!line?.isWrapped) {
      startRow = row
      break
    }
    startRow = row - 1
  }
  let content = ''
  for (let row = startRow; row <= cursorRow; row++) {
    const line = buffer.getLine(row)
    if (!line) continue
    content += line.translateToString(false)
  }
  return content.trimEnd()
}

function clearAiNotice() {
  if (aiNoticeTimer) {
    clearTimeout(aiNoticeTimer)
    aiNoticeTimer = null
  }
  aiNotice.value = { ...aiNotice.value, visible: false, loading: false }
}

function showAiNotice(level: string, message: string) {
  if (!message.trim()) return
  if (aiNoticeTimer) {
    clearTimeout(aiNoticeTimer)
    aiNoticeTimer = null
  }
  const resolved = ['success', 'error', 'info'].includes(level) ? level : 'info'
  aiNotice.value = { visible: true, loading: resolved === 'info', level: resolved, message }
  if (resolved === 'info') return
  aiNoticeTimer = setTimeout(() => {
    aiNotice.value = { ...aiNotice.value, visible: false, loading: false }
    aiNoticeTimer = null
  }, 2600)
}

function runQuick(cmd: string) {
  const id = activeId.value
  if (id == null) {
    ElMessage.warning('请先在「终端」页签中新建终端')
    return
  }
  const rt = runtime.get(id)
  if (!rt || !rt.connected) {
    ElMessage.warning('当前终端会话尚未建立连接')
    return
  }
  pageTab.value = 'terminal'
  send(rt, { type: 'input', data: cmd + '\r' })
  rt.term.focus()
}

function closeTab(id: number, notify = true, fallback: number | null = null) {
  stopSyncFor(id)
  const rt = runtime.get(id)
  if (rt) {
    rt.ws.onopen = rt.ws.onmessage = rt.ws.onerror = rt.ws.onclose = null
    try {
      if (notify && rt.ws.readyState === WebSocket.OPEN) {
        rt.ws.send(JSON.stringify({ type: 'close' }))
      }
      rt.ws.close()
    } catch {
      // 已关闭
    }
    rt.term.dispose()
    runtime.delete(id)
  }
  delete status.value[id]
  delete recordingStatus.value[id]
  delete sessionModes.value[id]
  delete confirmations.value[id]
  tabs.value = tabs.value.filter(t => t.hostId !== id)
  if (activeId.value === id) {
    activeId.value = tabs.value.find(t => t.hostId === fallback)?.hostId ?? tabs.value[0]?.hostId ?? null
  }
}

/** 本页是否在前台。被 keep-alive 藏起来时为 false。 */
let pageActive = true

/**
 * 重新测量所有终端。
 * 被缓存藏起来时容器不在文档里、量不出尺寸，必须跳过，
 * 否则 FitAddon 会算出 NaN 的行列数并回写给后端。
 */
function refitAll() {
  for (const [id, rt] of runtime) {
    const el = termEls.get(id)
    if (!el?.offsetWidth || !el.offsetHeight) continue
    rt.fit.fit()
  }
}

watch(activeId, id => {
  if (syncIds.value.length && (id == null || !syncIds.value.includes(id))) syncIds.value = []
  if (id != null) focusTab(id)
}, { flush: 'sync' })

watch(tiled, () => {
  if (activeId.value != null) focusTab(activeId.value)
})

watch(pageTab, page => {
  if (page === 'terminal') nextTick(refitAll)
  else resetSelection()
})

// 外观设置立即作用到已经打开的终端，并记住
watch(prefs, () => {
  for (const rt of runtime.values()) {
    rt.term.options.fontSize = prefs.value.fontSize
    rt.term.options.lineHeight = prefs.value.lineHeight
    rt.term.options.cursorBlink = prefs.value.cursorBlink
    rt.term.options.scrollback = prefs.value.scrollback
  }
  try {
    localStorage.setItem(PREFS_KEY, JSON.stringify(prefs.value))
  } catch {
    // 存不了就只在本次会话生效
  }
  nextTick(refitAll)
}, { deep: true })

function resetPrefs() {
  prefs.value = { ...DEFAULT_PREFS }
}

/** 终端区全屏：只放大终端卡片，不调用浏览器全屏 API（避免权限弹窗）。 */
const fullscreen = ref(false)
function toggleFullscreen() {
  fullscreen.value = !fullscreen.value
  nextTick(refitAll)
}
function onFullscreenKey(event: KeyboardEvent) {
  if (!pageActive || event.defaultPrevented || event.isComposing || event.keyCode === 229) return
  if (event.target instanceof Element && event.target.closest('.xterm, input, textarea, [contenteditable]')) return
  if (event.key === 'Escape' && !choice.value) {
    if (pickerOpen.value) pickerOpen.value = false
    else if (fullscreen.value) toggleFullscreen()
  }
}

/** 底部快捷命令下拉：选中即发送到当前终端，然后复位。 */
const quickPick = ref('')
function onQuickPick() {
  const cmd = quickPick.value
  quickPick.value = ''
  if (cmd) runQuick(cmd)
}

const connectedCount = computed(() => tabs.value.filter((t) => status.value[t.hostId]).length)
const activeTab = computed(() => tabs.value.find((t) => t.hostId === activeId.value) ?? null)
const hostKeyword = ref('')
const filteredHosts = computed(() => {
  const kw = hostKeyword.value.trim().toLowerCase()
  if (!kw) return hosts.value
  return hosts.value.filter((h) =>
    [h.name, h.host, h.username, h.osDesc, h.env, h.note, h.tags].some((v) => v?.toLowerCase().includes(kw)),
  )
})
function hostState(h: Host) {
  if (status.value[h.id]) return 'connected'
  return h.status === 'online' ? 'online' : h.status === 'offline' ? 'offline' : 'unknown'
}
const HOST_STATE_TEXT: Record<string, string> = {
  connected: '会话中', online: '在线', offline: '离线', unknown: '未探测',
}
function connectionLabel(h: Host) {
  return `${status.value[h.id] ? '切到终端' : '连接终端'}，${h.name}，${HOST_STATE_TEXT[hostState(h)]}，${h.username}@${h.host}:${h.port}`
}

function onWindowResize() {
  if (pageActive) refitAll()
}

/**
 * 从别的页面带 ?host=<id> 跳过来时，自动连上那台主机。
 *
 * <p>权限仍由服务端逐台判定（testHost + 换票），这里不跳过任何一步。
 * 本页被 keep-alive 缓存，再次跳过来时组件不会重新 mount，所以 query 用 watch 盯。
 *
 * <p>「已处理」标记只在<b>成功建立标签</b>之后才记录：之前先记录再连接，
 * 一旦失败（主机不可达、换票被拒），同一台主机就再也点不动了。
 */
let routeHostHandled = ''
async function consumeRouteHost() {
  if (!pageActive || route.name !== 'terminal') return
  const wanted = routeId(route.query.host)
  if (wanted == null || !directory.value.length) return
  const key = String(wanted)
  if (routeHostHandled === key) return
  const h = directory.value.find(x => x.id === wanted)
  if (!h) {
    ElMessage.warning(enterprise.value ? '请确认主机权限并切换到所属团队' : '主机不存在或无访问权限')
    return
  }
  privateHosts.value = h.teamId == null
  if (teamBlocked.value) {
    ElMessage.warning('当前团队没有终端操作权限')
    return
  }
  await openTerminal(h)
  if (pageActive && route.name === 'terminal' && String(route.query.host) === key && runtime.has(h.id)) routeHostHandled = key
}

watch(
  () => route.name === 'terminal' ? route.query.host : undefined,
  (target, previous) => {
    routeHostHandled = ''
    const old = routeId(previous)
    if (old != null && old !== routeId(target)) {
      const tab = tabs.value.find(t => t.hostId === old)
      if (tab && !runtime.has(tab.hostId)) closeTab(tab.hostId)
    }
    void consumeRouteHost()
  },
)

function resetSelection() {
  pickerOpen.value = false
  choice.value = null
  syncIds.value = []
  candidates.value = []
  selected.value = []
}

watch(privateHosts, resetSelection, { flush: 'sync' })
watch([teamId, enterprise], () => {
  loadVersion++
  resetSelection()
  team.value = undefined
  privateHosts.value = teamId.value == null
  directory.value = []
  groups.value = []
  groupError.value = ''
  for (const tab of tabs.value) if (tab.teamId != null) closeTab(tab.hostId)
  if (pageActive && auth.loggedIn) void loadHosts().then(consumeRouteHost)
}, { flush: 'sync' })

onMounted(() => {
  void loadHosts().then(() => consumeRouteHost())
  window.addEventListener('resize', onWindowResize)
  window.addEventListener('keydown', onFullscreenKey)
})



onActivated(async () => {
  const returning = !pageActive
  pageActive = true
  if (returning) await loadHosts()
  // keep-alive 回来时 query 可能已经换了，重新消费一次
  void consumeRouteHost()
  await nextTick()
  // 从缓存里插回文档后布局要一帧才稳定，等下一帧再量尺寸并重绘。
  requestAnimationFrame(() => {
    refitAll()
    for (const [id, rt] of runtime) {
      const el = termEls.get(id)
      if (!el || !el.offsetWidth) continue
      // 藏起来期间的输出可能没刷到屏幕，强制重绘一次
      rt.term.refresh(0, rt.term.rows - 1)
    }
    const rt = activeId.value != null ? runtime.get(activeId.value) : null
    rt?.term.focus()
  })
})

onDeactivated(() => {
  pageActive = false
  resetSelection()
  for (const t of tabs.value) if (opening(t.hostId)) closeTab(t.hostId)
})

function closeConnections() {
  resetSelection()
  clearAiNotice()
  for (const t of tabs.value) closeTab(t.hostId, false)
}

onBeforeUnmount(() => {
  pageActive = false
  loadVersion++
  resizeObserver?.disconnect()
  window.removeEventListener('resize', onWindowResize)
  window.removeEventListener('keydown', onFullscreenKey)
  closeConnections()
})
</script>

<template>
  <div class="term-page">
    <!-- 页面页签：终端 / 主机 / 快速命令 / 配置 -->
    <div class="term-topbar">
      <h1 class="rz-section-title"><PageMark/>终端</h1>
      <div class="term-pagetabs" role="tablist" aria-label="终端页签">
        <button
          class="ptab" :class="{ on: pageTab === 'terminal' }" role="tab"
          :aria-selected="pageTab === 'terminal'" @click="pageTab = 'terminal'"
        >会话</button>
        <button
          class="ptab" :class="{ on: pageTab === 'hosts' }" role="tab"
          :aria-selected="pageTab === 'hosts'" @click="pageTab = 'hosts'"
        >主机</button>
        <button
          class="ptab" :class="{ on: pageTab === 'quick' }" role="tab"
          :aria-selected="pageTab === 'quick'" @click="pageTab = 'quick'"
        >快速命令</button>
        <button
          class="ptab" :class="{ on: pageTab === 'config' }" role="tab"
          :aria-selected="pageTab === 'config'" @click="pageTab = 'config'"
        >配置</button>
      </div>
      <select v-if="enterprise && teamId != null" v-model="privateHosts" class="term-scope" aria-label="新建终端的主机范围">
        <option :value="false">本组主机</option>
        <option :value="true">个人主机</option>
      </select>
      <div class="term-summary" aria-live="polite">
        <span class="sum-chip"><i class="sum-dot" :class="{ on: connectedCount > 0 }" aria-hidden="true" />会话 <b>{{ connectedCount }}</b> / {{ MAX_TABS }}</span>
        <span class="sum-chip">主机 <b>{{ hosts.length }}</b></span>
      </div>
    </div>

    <!-- ============ 终端 ============ -->
    <div v-show="pageTab === 'terminal'" class="rz-terminal-grid" :class="{ 'is-tiled': tiled }">
    <div class="term-card" :class="{ 'is-full': fullscreen }">
      <div class="term-bar">
        <div ref="tabStrip" class="term-tabs" role="tablist">
          <div v-for="t in tabs" :key="t.hostId" class="term-tab-wrap" :class="{ on: t.hostId === activeId }">
            <button
              class="term-tab"
              :class="{ on: t.hostId === activeId }"
              role="tab"
              :aria-selected="t.hostId === activeId"
              :title="t.hostName + ' · ' + t.addr"
              @click="focusTab(t.hostId)"
            >
              <span class="tab-dot" :class="{ on: status[t.hostId], waiting: opening(t.hostId) }"></span>
              <span class="tab-name">{{ t.hostName }}</span>
              <span v-if="enterprise" class="tab-scope">{{ t.teamId == null ? '个人' : '本组' }}</span>
              <span v-if="confirmations[t.hostId]" class="tab-warn">待确认</span>
              <span v-else-if="syncIds.includes(t.hostId)" class="tab-sync">同步</span>
              <span v-else-if="!tiled && tabs.length < 4" class="tab-addr">{{ t.addr }}</span>
            </button>
            <button class="term-tab-close" :aria-label="'关闭终端 ' + t.hostName" title="关闭终端" @click.stop="closeTab(t.hostId)">
              ×
            </button>
          </div>
          <span v-if="!tabs.length" class="term-bar-empty">尚未建立会话</span>
        </div>

        <span v-if="currentMode === 'guarded'" class="term-guarded-badge" role="status" title="逐条检查命令风险，并记录审计结果">受控终端</span>
        <span v-else-if="currentMode === 'interactive'" class="term-guarded-badge" role="status" title="仅记录会话开关，不逐条拦截或审计命令">交互终端</span>
        <span v-if="currentRecordingLabel" class="term-rec" role="status"><i aria-hidden="true" />{{ currentRecordingLabel }}</span>
        <button v-if="tabs.length > 1" class="layout-toggle" :aria-pressed="tiled" @click="singlePane = tiled">
          <RIcon :name="tiled ? 'monitor' : 'grid-2x2'" :size="15" />{{ tiled ? '单窗' : '平铺' }}
        </button>
        <div class="term-new-wrap" @focusout="leavePicker">
          <button class="term-new" data-guide="新建终端" :aria-expanded="pickerOpen" @click="pickerOpen = !pickerOpen">＋ 新建终端</button>
          <transition name="menu-pop">
            <div v-if="pickerOpen" class="term-picker">
              <p class="term-picker-hint">{{ enterprise ? (privateHosts ? '个人主机' : '本组主机') : '选择主机' }} · 还可新建 {{ freeSlots }} 个会话</p>
              <TerminalBatchActions v-if="hosts.length" :hosts="hosts" :groups="scopedGroups" :blocked="teamBlocked" :error="groupError"
                @connect="openTerminal" @choose="chooseHosts" />
              <button
                v-for="h in hosts"
                :key="h.id"
                class="host-pick-item"
                :aria-label="connectionLabel(h)"
                :disabled="teamBlocked"
                @click="openTerminal(h)"
              >
                <span class="hp-main"><i class="hp-dot" :class="hostState(h)" aria-hidden="true" /><span class="hp-name">{{ h.name }}</span><small class="hp-state">{{ HOST_STATE_TEXT[hostState(h)] }}</small></span>
                <span class="hp-addr">{{ h.host }}:{{ h.port }}</span>
              </button>
              <p v-if="!hosts.length" class="term-picker-empty">
                暂无主机，请先到「主机管理」添加
              </p>
            </div>
          </transition>
        </div>
        <button class="term-icon-btn" :title="fullscreen ? '退出全屏（Esc）' : '全屏'" :aria-label="fullscreen ? '退出全屏' : '全屏'" @click="toggleFullscreen">
          <svg v-if="!fullscreen" viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 9V4h5M20 9V4h-5M4 15v5h5M20 15v5h-5" /></svg>
          <svg v-else viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M9 4v5H4M15 4v5h5M9 20v-5H4M15 20v-5h5" /></svg>
        </button>
      </div>

      <div class="term-stage">
        <div v-if="tabs.length" class="term-panes" :class="{ tiled, triple: tabs.length === 3, many: tabs.length > 4 }">
          <div v-for="t in tabs" v-show="tiled || t.hostId === activeId" :key="t.hostId"
            class="term-pane" :class="{ active: t.hostId === activeId, synced: syncIds.includes(t.hostId) }"
            @pointerdown="activeId = t.hostId" @focusin="activeId = t.hostId">
            <button v-if="tiled" class="pane-head" :title="'放大 ' + t.hostName" @click="focusTab(t.hostId); singlePane = true">
              <span class="tab-dot" :class="{ on: status[t.hostId], waiting: opening(t.hostId) }" />
              <b>{{ t.hostName }}</b>
              <small v-if="enterprise">{{ t.teamId == null ? '个人' : '本组' }}</small>
              <small>{{ t.addr }}</small>
              <span v-if="confirmations[t.hostId]" class="tab-warn">待确认</span>
              <span v-else-if="syncIds.includes(t.hostId)" class="tab-sync">同步</span>
              <span v-if="sessionModes[t.hostId] === 'guarded'">受控</span>
              <RIcon name="expand" :size="14" />
            </button>
            <div class="term-box" :ref="el => setTermEl(t.hostId, el)" @click="focusTab(t.hostId)"></div>
            <span v-if="opening(t.hostId)" class="pane-loading" role="status">正在连接 {{ t.hostName }}…</span>
          </div>
        </div>
        <div v-if="!tabs.length" class="term-empty">
          <div class="term-empty-ico" aria-hidden="true">
            <svg viewBox="0 0 24 24" width="28" height="28" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="16" rx="2.5" /><path d="M7 9l3 3-3 3M12.5 15H17" /></svg>
          </div>
          <p class="term-empty-title">快速连接</p>
          <p class="term-empty-hint">选择主机建立 SSH 会话，最多同时打开 {{ MAX_TABS }} 个终端</p>
          <TerminalBatchActions v-if="hosts.length" :hosts="hosts" :groups="scopedGroups" :blocked="teamBlocked" :error="groupError"
            @connect="openTerminal" @choose="chooseHosts" />
          <div v-if="hosts.length" class="term-empty-hosts">
            <button
              v-for="h in hosts.slice(0, 6)"
              :key="h.id"
              class="empty-host"
              :aria-label="connectionLabel(h)"
              :disabled="teamBlocked"
              @click="openTerminal(h)"
            >
              <i class="hp-dot" :class="hostState(h)" aria-hidden="true" />
              <span class="eh-text"><b>{{ h.name }}</b><small>{{ h.username }}@{{ h.host }}:{{ h.port }}</small></span>
              <span class="eh-go">{{ HOST_STATE_TEXT[hostState(h)] }} <span aria-hidden="true">→</span></span>
            </button>
          </div>
          <button v-else class="sk-btn sk-btn-primary" @click="router.push({ name: 'hosts' })">前往主机管理</button>
        </div>

        <div
          v-if="pendingConfirm && pendingConfirm.hostId === activeId"
          class="term-confirm-bar"
          role="alertdialog"
          aria-label="高危命令确认"
        >
          <div class="term-confirm-text">
            <strong>{{ activeTab?.hostName }} · {{ activeTab?.addr }} 高危命令待确认</strong>
            <code>{{ pendingConfirm.command }}</code>
            <span>{{ pendingConfirm.reason }}</span>
          </div>
          <div class="term-confirm-acts">
            <button type="button" class="sk-btn" @click="respondPendingConfirm(false)">取消</button>
            <button type="button" class="sk-btn sk-btn-primary" @click="respondPendingConfirm(true)">确认执行</button>
          </div>
        </div>

        <transition name="ai-mask-fade">
          <div v-if="aiNotice.loading" class="ai-notice-mask"></div>
        </transition>
        <transition name="ai-notice-fade">
          <div
            v-if="aiNotice.visible"
            class="ai-notice"
            :class="[`ai-notice--${aiNotice.level}`, { 'ai-notice--loading': aiNotice.loading }]"
          >
            {{ aiNotice.message }}
          </div>
        </transition>
      </div>

      <div class="term-foot">
        <div class="foot-left">
          <button class="foot-ai" title="AI 助手设置：在终端里输入 @ai + 空格 + 需求" @click="aiOpen = true">
            <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 3l1.8 4.6L18 9l-4.2 1.4L12 15l-1.8-4.6L6 9l4.2-1.4z" /><path d="M19 15l.8 2 2 .8-2 .8-.8 2-.8-2-2-.8 2-.8z" /></svg>
            AI 助手
          </button>
          <select
            v-model="quickPick"
            class="foot-quick"
            aria-label="发送快速命令"
            :disabled="!activeTab"
            @change="onQuickPick"
          >
            <option value="">快速命令…</option>
            <option v-for="(q, i) in allCommands" :key="q.label + i" :value="q.cmd">{{ q.label }} · {{ q.cmd }}</option>
          </select>
          <span v-if="syncIds.length" class="foot-tip tab-sync" role="status">按键和粘贴将同步发送，输入密码前请停止同步</span>
          <span v-else class="foot-tip">输入 <code>@ai 需求</code> 回车即可生成命令</span>
        </div>
        <div class="foot-right">
          <span v-if="activeTab" class="foot-meta">{{ activeTab.hostName }} · {{ prefs.fontSize }}px</span>
          <button class="foot-batch" :class="{ on: syncIds.length }" :disabled="!syncIds.length && !canSync"
            :aria-pressed="!!syncIds.length" :title="syncIds.length ? '停止同步输入' : '选择至少两台已连接的主机，实时同步键盘输入'"
            @click="toggleSync">
            <RIcon name="link-2" :size="15" />
            {{ syncIds.length ? '停止同步 · ' + syncIds.length + ' 台' : '同步输入' }}
          </button>
        </div>
      </div>
    </div>

      <aside class="rz-rail" v-if="!fullscreen && !tiled">
        <section class="rz-card rz-commands">
          <header><h2>快捷命令</h2><button class="rz-link" @click="pageTab='quick'">全部 →</button></header>
          <button v-for="q in BUILTIN_COMMANDS.slice(0,6)" :key="q.cmd" :disabled="!activeTab || !status[activeTab.hostId]" @click="runQuick(q.cmd)" :title="activeTab?'发送到当前终端 · '+q.cmd:'请先连接主机'">
            <span>{{q.label}}</span><code>{{q.cmd}}</code>
          </button>
        </section>
        <section class="rz-card rz-resources">
          <h2>会话工具</h2>
          <button @click="router.push({name:'host-exec',query:activeTab?{id:activeTab.hostId}:{}})"><RIcon name="folder-open"/>文件管理<RIcon name="chevron-right" :size="14"/></button>
          <button @click="router.push({name:'audit'})"><RIcon name="scroll-text"/>日志审计<RIcon name="chevron-right" :size="14"/></button>
          <button @click="router.push({name:'diagnose'})"><RIcon name="sparkles"/>运维助手<RIcon name="chevron-right" :size="14"/></button>
        </section>
      </aside>
    </div>
    <!-- ============ 主机 ============ -->
    <section v-show="pageTab === 'hosts'" class="term-panel term-hosts-panel">
      <div class="panel-head">
        <div>
          <h2 class="panel-title">终端主机</h2>
          <p class="panel-hint">
            {{ teamBlocked ? '当前团队暂无终端操作权限，请联系组长。' : '点击主机建立 SSH 会话。主机凭据与指纹在「主机管理」中维护。' }}
          </p>
        </div>
        <div class="host-toolbar">
          <input
            v-model="hostKeyword"
            type="search"
            class="host-search-ipt"
            aria-label="搜索终端主机"
            placeholder="搜索名称、地址或系统"
          />
          <button class="sk-btn" @click="loadHosts">刷新</button>
          <button class="sk-btn" @click="router.push({ name: 'hosts' })">前往主机管理</button>
        </div>
      </div>

      <div v-if="filteredHosts.length" class="host-table-wrap">
        <table class="host-table" aria-label="可连接主机列表">
          <thead>
            <tr>
              <th>主机名称</th>
              <th>连接地址</th>
              <th>操作系统</th>
              <th>状态</th>
              <th>标签 / 备注</th>
              <th class="col-ops">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="h in filteredHosts" :key="h.id" :class="{ 'is-live': status[h.id] }">
              <td>
                <div class="ht-name-cell">
                  <span class="ht-ico" aria-hidden="true">
                    <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="7" rx="1.5" /><rect x="3" y="13" width="18" height="7" rx="1.5" /><path d="M7 7.5h.01M7 16.5h.01" /></svg>
                  </span>
                  <span class="host-name">{{ h.name }}</span>
                  <span v-if="h.env" class="ht-env">{{ h.env }}</span>
                </div>
              </td>
              <td><code class="ht-addr">{{ h.username }}@{{ h.host }}:{{ h.port }}</code></td>
              <td><span class="ht-os">{{ h.osDesc || '未探测' }}</span></td>
              <td>
                <PanelStatus v-if="status[h.id]" status="running" label="会话中" />
                <span v-else class="host-state" :class="hostState(h)"><i aria-hidden="true" />{{ HOST_STATE_TEXT[hostState(h)] }}</span>
              </td>
              <td><span class="ht-note">{{ h.note || h.tags || '—' }}</span></td>
              <td class="col-ops">
                <div class="ht-ops">
                  <button class="sk-btn sk-btn-primary sk-btn-sm" :disabled="teamBlocked" @click="openTerminal(h)">
                    {{ status[h.id] || opening(h.id) ? '切到终端' : '连接终端' }}
                  </button>
                  <button class="link-btn" @click="router.push({ name: 'host-detail', params: { id: h.id } })">详情</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="host-empty-box">
        <p>{{ hosts.length ? '无匹配的主机' : '暂无可用主机，请先前往「主机管理」添加。' }}</p>
        <button v-if="hosts.length" class="sk-btn" @click="hostKeyword = ''">清除筛选</button>
        <button v-else class="sk-btn sk-btn-primary" @click="router.push({ name: 'hosts' })">前往主机管理</button>
      </div>
    </section>

    <!-- ============ 快速命令 ============ -->
    <section v-show="pageTab === 'quick'" class="term-panel">
      <h2 class="panel-title">快速命令</h2>
      <p class="panel-hint">点一条就发送到当前终端。内置的都是只读命令，不会改动目标机。</p>
      <div class="quick-grid">
        <div v-for="(q, i) in allCommands" :key="q.label + i" class="quick-entry">
          <button class="quick-item" :class="{ 'has-delete': i >= BUILTIN_COMMANDS.length }" @click="runQuick(q.cmd)">
            <span class="quick-label">{{ q.label }}</span>
            <code class="quick-cmd">{{ q.cmd }}</code>
          </button>
          <button
            v-if="i >= BUILTIN_COMMANDS.length"
            type="button"
            class="quick-del"
            :aria-label="`删除快捷命令 ${q.label}`"
            @click="removeCommand(i - BUILTIN_COMMANDS.length)"
          >×</button>
        </div>
      </div>
      <div class="quick-add">
        <input v-model="newLabel" class="quick-input" placeholder="名称，例如 查看 Docker" />
        <input v-model="newCmd" class="quick-input wide" placeholder="命令，例如 docker ps" />
        <button class="sk-btn sk-btn-primary" @click="addCommand">添加</button>
      </div>
    </section>

    <!-- ============ 配置 ============ -->
    <section v-show="pageTab === 'config'" class="term-panel">
      <div class="cfg-two-col">
        <div class="cfg-block">
          <h2 class="panel-title">终端显示偏好</h2>
          <p class="panel-hint">字号、行高与回滚行数实时生效，仅保存在当前浏览器。</p>
          <div class="cfg-row">
            <span class="cfg-label">字号</span>
            <input v-model.number="prefs.fontSize" type="range" min="11" max="20" step="1" />
            <span class="cfg-value">{{ prefs.fontSize }} px</span>
          </div>
          <div class="cfg-row">
            <span class="cfg-label">行高</span>
            <input v-model.number="prefs.lineHeight" type="range" min="1" max="1.8" step="0.1" />
            <span class="cfg-value">{{ prefs.lineHeight.toFixed(1) }}</span>
          </div>
          <div class="cfg-row">
            <span class="cfg-label">回滚行数</span>
            <input v-model.number="prefs.scrollback" type="range" min="1000" max="20000" step="1000" />
            <span class="cfg-value">{{ prefs.scrollback }}</span>
          </div>
          <div class="cfg-row">
            <span class="cfg-label">光标闪烁</span>
            <label class="cfg-switch">
              <input v-model="prefs.cursorBlink" type="checkbox" />
              <span>{{ prefs.cursorBlink ? '开' : '关' }}</span>
            </label>
          </div>
          <div class="cfg-preview" :style="{ fontSize: prefs.fontSize + 'px', lineHeight: prefs.lineHeight }">
            <div><span class="pv-user">root@debian</span>:<span class="pv-dir">~</span># docker ps --format "table &#123;&#123;.Names&#125;&#125;\t&#123;&#123;.Status&#125;&#125;"</div>
            <div class="pv-dim">aiops-nginx    Up 2 days (healthy)</div>
            <div><span class="pv-user">root@debian</span>:<span class="pv-dir">~</span># <span class="pv-cursor" :class="{ blink: prefs.cursorBlink }" /></div>
          </div>
          <div class="panel-actions">
            <button class="sk-btn" @click="resetPrefs">恢复默认</button>
          </div>
        </div>
        <div class="cfg-block cfg-guard">
          <TerminalBlocklistSetting />
        </div>
      </div>
    </section>

    <el-dialog v-if="choice" :model-value="true" :title="choice === 'sync' ? '同步输入' : '选择连接主机'"
      width="min(480px, 92vw)" append-to-body :z-index="3200" @update:model-value="choice = null">
      <p class="target-hint" v-if="choice === 'sync'">
        当前终端已选中。按键和粘贴内容会实时同步，按回车一起执行。请先核对各窗口提示符，输入密码前停止同步。
      </p>
      <p class="target-hint" v-else>最多 {{ MAX_TABS }} 个终端，还可新建 {{ freeSlots }} 个。已连接的会话会保留。</p>
      <div class="target-list">
        <label v-for="o in options" :key="o.hostId">
          <input type="checkbox" v-model="selected" :value="o.hostId"
            :disabled="choice === 'sync' ? o.hostId === activeId : selectedNew >= freeSlots && !selected.includes(o.hostId) && status[o.hostId] !== false" />
          <span><b>{{ o.hostName }}</b><small>{{ o.addr }}</small></span>
          <small v-if="o.hostId === activeId">当前终端</small>
          <small v-if="sessionModes[o.hostId] === 'guarded'">受控</small>
        </label>
        <p v-if="!options.length">没有可选主机</p>
      </div>
      <div class="target-actions">
        <button v-if="choice === 'sync'" class="sk-btn" @click="selected = options.map(o => o.hostId)">全选</button>
        <button class="sk-btn" @click="choice = null">取消</button>
        <button class="sk-btn sk-btn-primary apply-choice" :disabled="choice === 'sync' ? selected.length < 2 : !selected.length || selectedNew > freeSlots"
          @click="applyChoice">{{ choice === 'sync' ? '开始同步' : '连接' }} · {{ selected.length }} 台</button>
      </div>
    </el-dialog>
    <TerminalAiSetting v-model="aiOpen" />
  </div>
</template>

<style scoped>
/* 整页：灰底 + 白卡片页签 + 终端卡片。 */
.term-page {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 24px 24px 20px;
  box-sizing: border-box;
  overflow: hidden;
  background: var(--bg-app);
}

/* ---- 页面页签 ----
   视觉与 components/panel/ModuleTabs 一致（白卡 + 选中项 2px 主色描边）。
   不直接换用该组件：本页是 flex 高度链（终端要算 xterm 的 rows/cols），
   多套一层容器会让 .term-card 的 flex:1 失去参照，终端尺寸算错。 */
.term-pagetabs {
  flex: none;
  display: flex;
  gap: 0;
  width: fit-content;
  padding: 4px;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: 6px;
  box-shadow: var(--shadow-card);
}

.ptab {
  min-width: 100px;
  height: 36px;
  padding: 0 16px;
  border: 2px solid transparent;
  border-radius: 4px;
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: 14px;
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out),
    color var(--dur-fast) var(--ease-out),
    border-color var(--dur-fast) var(--ease-out);
}

.ptab:hover:not(.on) {
  color: var(--accent);
}

.ptab.on {
  border-color: var(--accent);
  background: var(--bg-input);
  color: var(--accent);
}

/* ---- 终端卡片 ---- */
.term-card {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--term-bg);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  overflow: hidden;
  box-shadow: var(--shadow-card);
}

/* 连接标签栏：做在深色终端上，深灰底 */
.term-bar {
  position: relative;
  z-index: 20;
  flex: none;
  display: flex;
  align-items: center;
  gap: 10px;
  height: 40px;
  padding: 0 8px;
  background: rgba(255, 255, 255, 0.05);
}

.term-tabs {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: stretch;
  gap: 2px;
  height: 100%;
  overflow-x: auto;
  scrollbar-width: none;
}

.term-tabs::-webkit-scrollbar {
  display: none;
}

.term-tab-wrap {
  display: inline-flex;
  align-items: stretch;
  flex: none;
}

.term-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 0 12px;
  border: 0;
  border-bottom: 2px solid transparent;
  background: transparent;
  color: var(--term-dim);
  font: inherit;
  font-size: var(--fs-sm);
  white-space: nowrap;
  cursor: pointer;
}

.term-tab.on {
  border-bottom-color: var(--accent);
  background: rgba(255, 255, 255, 0.04);
  color: var(--gray-200);
}

.term-tab-close {
  padding: 0 8px;
  border: 0;
  background: transparent;
  color: var(--term-dim);
  font-size: var(--fs-sm);
  line-height: 1;
  cursor: pointer;
}

.term-tab-close:hover {
  color: var(--red-400);
}

.term-bar-empty {
  display: flex;
  align-items: center;
  padding: 0 8px;
  font-size: var(--fs-sm);
  color: var(--term-dim);
}

.tab-name {
  color: var(--gray-200);
}

.tab-addr {
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  opacity: 0.7;
}

.tab-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--text-faint);
  flex: none;
}

.tab-dot.on {
  background: var(--term-ok);
}

.term-new-wrap {
  position: relative;
  flex: none;
}

.term-new {
  height: 28px;
  padding: 0 12px;
  border: 1px solid var(--accent);
  border-radius: var(--r-sm);
  background: var(--accent);
  color: var(--bg-card);
  font: inherit;
  font-size: var(--fs-xs);
  white-space: nowrap;
  cursor: pointer;
}

.term-new:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.term-picker {
  position: absolute;
  top: calc(100% + 6px);
  right: 0;
  z-index: 40;
  width: 300px;
  max-height: 320px;
  overflow: auto;
  padding: 8px;
  box-sizing: border-box;
  background: var(--bg-input);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-lift);
}

.term-picker-hint {
  margin: 2px 6px 8px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.host-pick-item {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
  padding: 7px 10px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text);
  font: inherit;
  font-size: var(--fs-sm);
  text-align: left;
  cursor: pointer;
}

.host-pick-item:hover {
  background: var(--accent-soft);
  color: var(--accent);
}

.hp-addr {
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  color: var(--text-faint);
}

.term-picker-empty {
  margin: 6px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.term-grant {
  flex: none;
  padding: 8px 12px;
  font-size: var(--fs-sm);
  color: var(--warn);
  background: color-mix(in srgb, var(--warn) 16%, var(--term-bg));
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}

.term-stage {
  container:stage / inline-size;
  position: relative;
  flex: 1;
  min-height: 0;
  background: var(--term-bg);
}

/* ---- AI 生成中的遮罩与提示（半透明、圆角、可读性优先） ---- */
.ai-notice-mask {
  position: absolute;
  inset: 0;
  z-index: 10;
  background: rgba(8, 10, 14, 0.12);
  backdrop-filter: blur(1.5px);
  pointer-events: auto;
  cursor: progress;
}

.ai-notice {
  position: absolute;
  left: 50%;
  top: 24px;
  transform: translateX(-50%);
  z-index: 12;
  width: fit-content;
  min-width: 240px;
  max-width: min(72%, 560px);
  padding: 9px 14px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.16);
  background: rgba(16, 18, 24, 0.78);
  color: var(--term-text);
  font-size: var(--fs-xs);
  line-height: 1.4;
  text-align: center;
  box-shadow: 0 10px 28px rgba(0, 0, 0, 0.2);
  backdrop-filter: blur(8px);
  pointer-events: none;
  white-space: pre-wrap;
}

.ai-notice--loading {
  top: 50%;
  width: min(72%, 560px);
  padding: 12px 16px;
  border-radius: 12px;
  font-size: var(--fs-sm);
  line-height: 1.5;
  transform: translate(-50%, -50%);
  background: rgba(16, 18, 24, 0.92);
  box-shadow: 0 16px 40px rgba(0, 0, 0, 0.3);
  backdrop-filter: blur(10px);
}

.ai-notice--success {
  border-color: rgba(34, 197, 94, 0.45);
  background: rgba(10, 28, 18, 0.78);
}

.ai-notice--error {
  border-color: rgba(248, 113, 113, 0.45);
  background: rgba(40, 16, 16, 0.8);
}

.ai-notice-fade-enter-active,
.ai-notice-fade-leave-active {
  transition: opacity 180ms ease, transform 180ms ease;
}

.ai-notice-fade-enter-from,
.ai-notice-fade-leave-to {
  opacity: 0;
  transform: translateX(-50%) translateY(-6px);
}

.ai-notice--loading.ai-notice-fade-enter-from,
.ai-notice--loading.ai-notice-fade-leave-to {
  transform: translate(-50%, calc(-50% + 8px));
}

.ai-mask-fade-enter-active,
.ai-mask-fade-leave-active {
  transition: opacity 180ms ease;
}

.ai-mask-fade-enter-from,
.ai-mask-fade-leave-to {
  opacity: 0;
}

.term-scope {
  background:var(--bg-card); border:1px solid var(--border); color:var(--text);
  padding:6px 10px; border-radius:8px; font:inherit; font-size:13px;
}
.rz-terminal-grid.is-tiled { grid-template-columns:minmax(0,1fr) }
.term-panes { position:absolute; inset:0 }
.term-panes.tiled {
  display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); grid-auto-rows:minmax(190px,1fr);
  overflow:auto; scrollbar-width:thin; gap:6px; padding:6px; background:#101b2e;
}
.term-pane { position:relative; display:flex; flex-direction:column; height:100%; min-width:0; overflow:hidden; background:var(--term-bg) }
.tiled .term-pane { border:1px solid #354862; box-sizing:border-box; border-radius:9px }
.tiled .term-pane.active { border-color:#73adff }
.tiled .term-pane.synced { border-color:#f1b758 }
.pane-head {
  display:flex; align-items:center; gap:9px; height:32px; flex:none; padding:0 11px;
  background:#1b2b44; border:0; color:#c5d6ef; cursor:pointer; font:inherit; font-size:12px; white-space:nowrap;
}
.active .pane-head,.pane-head:hover { background:#26456e; color:white }
.pane-head b,.pane-head small,.tab-name,.foot-meta,.term-bar-empty { overflow:hidden; text-overflow:ellipsis; white-space:nowrap }
.pane-head small,.tab-scope { color:#abc0dd; font-size:11px }
.pane-head .rz-i { margin-left:auto; flex:none }
.pane-loading { position:absolute; inset:40% 0 auto; text-align:center; color:#a2c7f6; font-size:13px; pointer-events:none }
.term-box { flex:1; min-height:0; width:100%; padding:6px 10px; box-sizing:border-box; cursor:text }
.tab-name { max-width:12em }
.term-tab .tab-dot.waiting,.pane-head .tab-dot.waiting { background:#f1b758 }
.tab-sync,.tab-warn { font-size:12px; color:#ffcd78 }
.layout-toggle,.foot-right .foot-batch {
  display:inline-flex; align-items:center; justify-content:center; gap:6px; flex:none;
  height:30px; padding:0 10px; font-size:13px; color:#c4dbfa; white-space:nowrap;
  background:transparent; border:1px solid #405677; border-radius:7px; cursor:pointer;
}
.layout-toggle:hover,.foot-right .foot-batch:enabled:hover { background:#294365; color:white }
.foot-right .foot-batch.on { background:#503a22; color:#ffd487; border-color:#dd9f47 }
.foot-right { flex:none }
.foot-meta { max-width:12em }
.target-hint { margin:0 0 14px; line-height:1.7; color:var(--text-muted) }
.target-list { overflow:auto; max-height:42vh }
.target-list label {
  display:flex; align-items:center; gap:12px; padding:10px; border-radius:8px;
  color:var(--text); cursor:pointer;
}
.target-list label:hover,.target-list label:has(:checked) { background:var(--accent-soft) }
.target-list input { width:16px; height:16px; accent-color:var(--accent); flex:none }
.target-list span { display:grid; flex:1; min-width:0; gap:3px; overflow-wrap:anywhere }
.target-list small { color:var(--text-muted); font-size:12px }
.target-actions { display:flex; gap:10px; justify-content:flex-end; margin-top:16px }
@container stage (min-width:840px) {
  .tiled.triple .term-pane:first-child { grid-row:span 2 }
}
@container stage (840px <= width < 1320px) {
  .tiled.many .term-pane:last-child:nth-child(odd) { grid-column:span 2 }
}
@container stage (min-width:1320px) {
  .tiled.many { grid-template-columns:repeat(6,minmax(0,1fr)) }
  .tiled.many .term-pane { grid-column:span 2 }
  .tiled.many .term-pane:last-child:nth-child(3n+1) { grid-column:span 6 }
  .tiled.many:has(> :last-child:nth-child(3n+2)) .term-pane:nth-last-child(-n+2) { grid-column:span 3 }
}
@container stage (max-width:839px) {
  .term-panes.tiled { grid-template-columns:minmax(0,1fr) }
}
@media (max-width:768px) {
  .term-card .term-bar { flex-wrap:wrap; height:auto; gap:5px; padding-block:5px; justify-content:flex-end }
  .term-bar:has(.term-tab) .term-tabs { flex-basis:100%; height:35px }
  .term-tabs .term-tab-wrap { margin:0 }
  .term-bar .term-guarded-badge { padding:2px 5px }
  .term-bar .layout-toggle .rz-i { display:none }
  .foot-left { flex:1 }
  .foot-left .foot-ai { flex:none; padding:0 7px }
  .foot-left .foot-quick { min-width:0; padding-left:4px !important }
  .term-foot .foot-right .foot-batch,.term-bar .layout-toggle { padding:0 7px }
  .term-bar .term-rec { padding:0 4px }
}

.term-empty {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  color: var(--term-dim);
}

.term-empty-title {
  margin: 0;
  font-size: var(--fs-base);
}

.term-empty-hint {
  margin: 0;
  font-size: var(--fs-sm);
  opacity: 0.75;
}

/* 底部工具条：左 AI 助手、右批量输入 */
.term-foot {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 12px;
  background: rgba(255, 255, 255, 0.03);
}

.foot-ai {
  height: 32px;
  padding: 0 14px;
  border: 1px solid var(--accent);
  border-radius: var(--r-sm);
  background: var(--accent);
  color: var(--bg-card);
  font: inherit;
  font-size: var(--fs-sm);
  cursor: pointer;
}

.foot-ai:hover {
  background: var(--accent-hover);
  border-color: var(--accent-hover);
}

.foot-batch {
  height: 32px;
  padding: 0 12px;
  border: 1px solid transparent;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--term-dim);
  font: inherit;
  font-size: var(--fs-sm);
  cursor: pointer;
}

.foot-batch:hover:not(:disabled) {
  color: var(--gray-200);
}

.foot-batch.on {
  border-color: var(--accent);
  color: var(--accent);
}

.foot-batch:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

/* ---- 主机 / 快速命令 / 配置 三个白卡片页 ---- */
.term-panel {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 20px 24px;
  box-sizing: border-box;
  background: var(--bg-input);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
}

/* 与 PanelCard 的竖条标题一致：左侧 4px 主色短竖条 */
.panel-title {
  position: relative;
  margin: 0 0 6px;
  padding-left: 13px;
  font-size: var(--fs-lg);
  font-weight: 500;
  color: var(--text);
}

.panel-title::before {
  content: '';
  position: absolute;
  left: 0;
  top: 50%;
  width: 4px;
  height: 14px;
  margin-top: -7px;
  border-radius: 10px;
  background: var(--accent);
}

.panel-hint {
  margin: 0 0 16px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.host-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-width: 760px;
}

.host-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
}

.host-main {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.host-name {
  color: var(--text);
  font-size: var(--fs-sm);
}

.host-addr {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

/* 断点提示：<PanelStatus> 接管了主机状态标签 */

.panel-actions {
  margin-top: 16px;
}

.quick-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
  gap: 10px;
  max-width: 1100px;
}

.quick-entry { position: relative; min-width: 0; }

.quick-item {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 14px;
  text-align: left;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-app);
  cursor: pointer;
  font: inherit;
  transition: border-color var(--dur-fast) var(--ease-out),
    background var(--dur-fast) var(--ease-out);
}

.quick-item.has-delete { padding-right: 50px; }

.quick-item:hover {
  border-color: var(--accent);
  background: var(--accent-soft);
}

.quick-label {
  font-size: var(--fs-sm);
  color: var(--text);
  font-weight: var(--fw-medium);
}

.quick-cmd {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  color: var(--text-faint);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.quick-del {
  position: absolute;
  top: 50%;
  right: 2px;
  transform: translateY(-50%);
  width: 44px;
  height: 44px;
  border: 0;
  background: transparent;
  cursor: pointer;
  color: var(--text-faint);
  font-size: 18px;
  line-height: 1;
}

.quick-del:hover {
  color: var(--danger);
}

.quick-add {
  display: flex;
  gap: 10px;
  margin-top: 16px;
  max-width: 900px;
}

.quick-input {
  width: 200px;
  height: 32px;
  padding: 0 10px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--bg-input);
  color: var(--text);
  font: inherit;
  font-size: var(--fs-sm);
}

.quick-input.wide {flex:1;min-width:0}
@media(max-width:640px){
  .quick-add { display:grid;grid-template-columns:minmax(0,1fr) auto;gap:8px }
  .quick-add .quick-input { min-width:0;width:100%;box-sizing:border-box;height:38px }
  .quick-add .quick-input:first-child { grid-column:1/-1 }
}

.cfg-row {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 10px 0;
  max-width: 620px;
  border-bottom: 1px solid var(--border);
}

.cfg-label {
  width: 80px;
  flex: none;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.cfg-row input[type='range'] {
  flex: 1;
  accent-color: var(--accent);
}

.cfg-value {
  width: 60px;
  flex: none;
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.cfg-switch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-sm);
  color: var(--text);
  cursor: pointer;
}

/* ==================== v9 · 终端工作台 ==================== */
.term-page { gap: 10px; padding: 20px 24px 18px; }

.term-topbar {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 4px 6px 4px 4px;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
}
.term-topbar .term-pagetabs { border: 0; box-shadow: none; padding: 0; background: transparent; }
.term-summary { display: flex; align-items: center; gap: 8px; padding-right: 6px; }
.sum-chip {
  display: inline-flex; align-items: center; gap: 6px;
  height: 26px; padding: 0 10px;
  border: 1px solid var(--border); border-radius: 999px;
  background: var(--bg-subtle); color: var(--text-muted);
  font-size: 12px; white-space: nowrap;
}
.sum-chip b { color: var(--text); font-family: var(--font-mono); font-weight: 600; }
.sum-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--text-faint); }
.sum-dot.on { background: var(--success); box-shadow: 0 0 0 3px var(--success-soft); }

/* 终端卡片：深色、圆角、卡片式页签 */
.term-card { border-color: #1b2230; box-shadow: 0 6px 22px rgb(15 23 42 / 0.12); }
.term-card.is-full {
  position: fixed; inset: 0; z-index: 3000;
  border-radius: 0; border: 0;
}
.term-bar {
  height: 44px; padding: 0 8px 0 6px; gap: 8px;
  background: #161b22;
  border-bottom: 1px solid #21262d;
}
.term-tabs { gap: 4px; align-items: center; }
.term-tab-wrap {
  height: 32px; align-items: center;
  border-radius: 6px 6px 0 0;
  border: 1px solid transparent;
  border-bottom: 0;
  margin-top: 12px;
  transition: background var(--dur-fast) var(--ease-out);
}
.term-tab-wrap:hover { background: rgba(255, 255, 255, 0.04); }
.term-tab-wrap.on { background: var(--term-bg); border-color: #2b3340; }
.term-tab { height: 100%; padding: 0 6px 0 12px; border-bottom: 0; font-size: 13px; }
.term-tab.on { background: transparent; border-bottom-color: transparent; }
.term-tab .tab-name { font-weight: 500; }
.term-bar .term-tabs { scrollbar-width:thin; scrollbar-color:#536786 transparent }
.term-bar .term-tabs::-webkit-scrollbar { display:block; height:4px }
.term-bar .term-tabs::-webkit-scrollbar-thumb { background:#536786 }
.term-bar .term-tab-wrap { margin-top:0 }
.tab-dot { width: 8px; height: 8px; background: #6e7681; }
.tab-dot.on { background: var(--term-ok); box-shadow: 0 0 0 3px rgb(63 185 80 / 0.18); animation: term-pulse 2.4s ease-in-out infinite; }
@keyframes term-pulse { 0%, 100% { box-shadow: 0 0 0 2px rgb(63 185 80 / 0.25); } 50% { box-shadow: 0 0 0 5px rgb(63 185 80 / 0.06); } }
.term-tab-close { height: 22px; width: 22px; margin-right: 6px; padding: 0; border-radius: 4px; display: grid; place-items: center; font-size: 15px; }
.term-tab-close:hover { background: rgba(248, 81, 73, 0.16); color: #ff7b72; }
.term-rec { display: inline-flex; align-items: center; gap: 6px; padding: 0 10px; height: 24px; border-radius: 999px; background: rgba(248, 81, 73, 0.12); color: #ff7b72; font-size: 12px; white-space: nowrap; }
.term-rec i { width: 7px; height: 7px; border-radius: 50%; background: #ff7b72; animation: term-pulse 1.6s ease-in-out infinite; }
.term-new { height: 30px; padding: 0 14px; border-radius: 6px; font-weight: 500; transition: background var(--dur-fast), transform 120ms; }
.term-new:hover:not(:disabled) { background: var(--accent-hover); border-color: var(--accent-hover); }
.term-new:active:not(:disabled) { transform: scale(0.97); }
.term-icon-btn {
  flex: none; width: 30px; height: 30px; display: grid; place-items: center;
  border: 1px solid #30363d; border-radius: 6px; background: transparent;
  color: #8b949e; cursor: pointer; transition: color var(--dur-fast), border-color var(--dur-fast), background var(--dur-fast);
}
.term-icon-btn:hover { color: #e6edf3; border-color: #484f58; background: rgba(255, 255, 255, 0.05); }

.term-picker { width: min(358px, calc(100vw - 96px)); padding: 10px; border-radius: 10px; }
.term-picker .batch-actions { width:auto; margin:6px 0; padding:12px 6px; background:#172b48; border-radius:8px }
.term-picker .hp-addr { max-width:48%; overflow:hidden; text-overflow:ellipsis; white-space:nowrap }
.term-picker button:disabled { cursor:not-allowed; opacity:.65 }
.host-pick-item { align-items: center; padding: 9px 10px; border-radius: 6px; }
.hp-main { display: inline-flex; align-items: center; gap: 8px; min-width: 0; }
.hp-name { font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.hp-state { flex: none; color: var(--text-muted); font-size: var(--fs-xs); }
.hp-dot { flex: none; width: 7px; height: 7px; border-radius: 50%; background: var(--text-faint); }
.hp-dot.online { background: var(--success); }
.hp-dot.connected { background: var(--accent); box-shadow: 0 0 0 3px var(--accent-soft); }
.hp-dot.offline { background: var(--danger); }

/* 空状态：图标 + 主机快速连接卡片 */
.term-empty { gap: 10px; padding: 24px; text-align: center; }
.term-empty-ico {
  width: 60px; height: 60px; display: grid; place-items: center;
  border-radius: 16px; margin-bottom: 4px;
  background: linear-gradient(145deg, rgba(56, 139, 253, 0.2), rgba(56, 139, 253, 0.06));
  border: 1px solid rgba(56, 139, 253, 0.35);
  color: #58a6ff;
}
.term-empty-title { color: #e6edf3; font-size: 16px; font-weight: 600; }
.term-empty-hint { color: #8b949e; font-size: 13px; opacity: 1; }
.term-empty-hosts {
  display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 10px; width: min(760px, 100%); margin-top: 10px;
}
.empty-host {
  display: flex; align-items: center; gap: 10px; padding: 12px 14px;
  border: 1px solid #30363d; border-radius: 10px;
  background: rgba(255, 255, 255, 0.03); color: #c9d1d9;
  font: inherit; text-align: left; cursor: pointer;
  transition: border-color var(--dur-fast), background var(--dur-fast), transform 180ms cubic-bezier(0.22, 1, 0.36, 1);
}
.empty-host:hover:not(:disabled) { border-color: #388bfd; background: rgba(56, 139, 253, 0.08); transform: translateY(-2px); }
.empty-host:disabled { opacity: 0.55; cursor: progress; }
.eh-text { display: grid; gap: 2px; min-width: 0; flex: 1; }
.eh-text b { font-weight: 600; color: #e6edf3; font-size: 14px; }
.eh-text small { font-family: var(--font-mono); font-size: 12px; color: #8b949e; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.eh-go { flex: none; font-size: 12px; color: #58a6ff; }

/* 底部工具条 */
.term-foot { gap: 12px; padding: 8px 12px; background: #161b22; border-top: 1px solid #21262d; }
.foot-left, .foot-right { display: flex; align-items: center; gap: 10px; min-width: 0; }
.foot-ai { display: inline-flex; align-items: center; gap: 6px; height: 30px; border-radius: 6px; font-weight: 500; }
.term-card .foot-quick {
  height: 30px; width: 220px; max-width: 32vw;
  padding: 0 28px 0 10px !important;
  border: 1px solid #30363d; border-radius: 6px;
  background-color: #0d1117 !important; color: #c9d1d9;
  font: inherit; font-size: 13px;
}
.term-card .foot-quick:disabled { opacity: 0.5; cursor: not-allowed; }
.foot-tip { color: #8b949e; font-size: 12px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.foot-tip.tab-sync { color:#ffd487 }
.foot-tip code { padding: 1px 6px; border-radius: 4px; background: rgba(110, 118, 129, 0.2); color: #c9d1d9; font-family: var(--font-mono); }
.foot-meta { color: #8b949e; font-size: 12px; font-family: var(--font-mono); white-space: nowrap; }
.foot-batch { height: 30px; border-color: #30363d; border-radius: 6px; color: #8b949e; }
.foot-batch.on { background: rgba(56, 139, 253, 0.12); }

/* 白卡片子页 */
.term-panel { padding: 20px 24px; border-color: var(--card-border); }
.panel-head { display: flex; align-items: flex-start; justify-content: space-between; flex-wrap: wrap; gap: 12px; margin-bottom: 16px; }
.panel-head .panel-hint { margin-bottom: 0; }
.host-toolbar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.host-search-ipt {
  width: 220px; height: 32px; padding: 0 10px; box-sizing: border-box;
  border: 1px solid var(--border-strong); border-radius: var(--r-sm);
  background: var(--bg-input); color: var(--text); font: inherit; font-size: 13px;
}
.host-search-ipt:focus { outline: none; border-color: var(--accent); box-shadow: 0 0 0 3px var(--accent-soft); }

.host-table-wrap {
  border: 1px solid var(--border); border-radius: var(--r-md); overflow: auto; background: var(--bg-card);
}
.host-table { width: 100%; border-collapse: collapse; text-align: left; font-size: 13.5px; }
.host-table th {
  height: 42px; padding: 0 16px; background: var(--bg-subtle); color: var(--text-muted);
  font-size: 13px; font-weight: 500; white-space: nowrap; border-bottom: 1px solid var(--border);
}
.host-table td {
  padding: 13px 16px; border-bottom: 1px solid var(--border-faint); vertical-align: middle; color: var(--text);
}
.host-table tbody tr:last-child td { border-bottom: 0; }
.host-table tbody tr { transition: background var(--dur-fast); }
.host-table tbody tr:hover { background: var(--bg-hover); }
.host-table tbody tr.is-live { background: color-mix(in srgb, var(--accent-soft) 45%, var(--bg-card)); }
.ht-name-cell { display: flex; align-items: center; gap: 10px; }
.ht-ico { flex: none; width: 32px; height: 32px; border-radius: 8px; display: grid; place-items: center; background: var(--accent-soft); color: var(--accent); }
.host-name { font-size: 14px; font-weight: 600; color: var(--text); }
.ht-env { padding: 1px 7px; border-radius: 4px; background: var(--bg-subtle); border: 1px solid var(--border); font-family: var(--font-mono); font-size: 11.5px; color: var(--text-muted); }
.ht-addr { font-family: var(--font-mono); font-size: 12.5px; color: var(--text-muted); }
.ht-os, .ht-note { color: var(--text-muted); font-size: 13px; }
.col-ops { width: 170px; text-align: right; white-space: nowrap; }
.ht-ops { display: inline-flex; align-items: center; justify-content: flex-end; gap: 8px; }
.host-empty-box {
  display: flex; flex-direction: column; align-items: center; gap: 10px;
  padding: 44px 20px; border: 1px dashed var(--border-strong); border-radius: var(--r-md);
  color: var(--text-muted); text-align: center;
}
.host-empty-box p { margin: 0; font-size: 13.5px; }

.host-state { display: inline-flex; align-items: center; gap: 5px; font-size: 12.5px; color: var(--text-muted); }
.host-state i { width: 6px; height: 6px; border-radius: 50%; background: var(--text-faint); }
.host-state.online i { background: var(--success); } .host-state.online { color: var(--success); }
.host-state.connected i { background: var(--accent); } .host-state.connected { color: var(--accent); }
.host-state.offline i { background: var(--danger); } .host-state.offline { color: var(--danger-text); }

.cfg-two-col { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1.1fr); gap: 24px; align-items: start; }
.cfg-block { min-width: 0; }
.cfg-guard { padding-left: 24px; border-left: 1px solid var(--border); }
.cfg-guard :deep(.blocklist-section) { margin-top: 0; padding-top: 0; border-top: 0; }
.cfg-preview {
  margin-top: 16px; padding: 14px 16px; border-radius: var(--r-md);
  background: var(--term-bg); border: 1px solid var(--term-border); color: var(--term-text);
  font-family: 'JetBrains Mono', Consolas, monospace; overflow: hidden;
}
.pv-user { color: #3fb950; font-weight: 600; }
.pv-dir { color: #58a6ff; font-weight: 600; }
.pv-dim { color: #8b949e; }
.pv-cursor { display: inline-block; width: 8px; height: 1.1em; vertical-align: text-bottom; background: #c9d1d9; }
.pv-cursor.blink { animation: pv-blink 1s steps(1) infinite; }
@keyframes pv-blink { 50% { opacity: 0; } }

.quick-grid { max-width: none; }
.quick-item { border-radius: 8px; background: var(--bg-card); }
.quick-item:hover { transform: translateY(-1px); }

@media (max-width: 1080px) {
  .cfg-two-col { grid-template-columns: minmax(0, 1fr); }
  .cfg-guard { padding-left: 0; border-left: 0; padding-top: 18px; border-top: 1px solid var(--border); }
}
@media (max-width: 900px) {
  .foot-tip, .foot-meta, .term-summary { display: none; }
}
.term-guarded-badge {
  display: inline-flex; align-items: center; padding: 2px 8px; border-radius: 999px;
  font-size: 12px; font-weight: 600; color: #ffd487;
  background: color-mix(in srgb, var(--warn, #d97706) 14%, transparent);
  border: 1px solid color-mix(in srgb, var(--warn, #d97706) 35%, transparent);
  white-space: nowrap;
}
.term-confirm-bar {
  position: absolute; left: 16px; right: 16px; bottom: 16px; z-index: 12;
  display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px 14px;
  padding: 10px 14px; border-radius: var(--r-md);
  background: var(--bg-card); border: 1px solid color-mix(in srgb, var(--warn, #d97706) 45%, var(--border-strong));
  box-shadow: 0 8px 24px rgb(0 0 0 / 0.24);
}
.term-confirm-text { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; font-size: 13px; color: var(--text); min-width: 0; }
.term-confirm-text code { padding: 2px 6px; border-radius: 4px; background: var(--bg-subtle); font-family: var(--font-mono); }
.term-confirm-acts { display: flex; align-items: center; gap: 8px; flex: none; }
</style>

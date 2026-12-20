<script setup lang="ts">
import { sameTargets } from '@/utils/rowIndex'
import { useContainerFilters, referencesImage } from '@/composables/useContainerFilters'
import { formatContainerStatus, formatComposeStatus, formatDockerAgo } from './containerStatus'
import { useDelayedLoading } from '@/composables/useDelayedLoading'
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
// 表格横向滚动或窗口变窄时，浮层仍应留在可见区域。
const menuPosition = {
  strategy: 'fixed' as const,
  modifiers: [{name:'preventOverflow',options:{rootBoundary:'viewport',tether:false,altAxis:true,padding:12}}],
}
import HostSetupLink from '@/components/HostSetupLink.vue'
import LibraryScopeSelect from '@/components/LibraryScopeSelect.vue' 
import { computed, nextTick, onActivated, onDeactivated, onUnmounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { resourceChat } from '@/utils/resourceChat'
import { toErrorText } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  controlContainer,
  getContainerLogs,
  createComposeTemplate,
  getComposeTemplate,
  createContainer,
  deleteComposeTemplate,
  getContainerRegistry,
  getContainerSetting,
  getContainers,
  listComposeTemplates,
  pruneContainerImages,
  pullContainerImage,
  removeContainerImage,
  renameContainer,
  updateComposeTemplate,
  type ComposeTemplateItem,
  removeContainer,
  type RegistryInfo,
  type ContainerSetting,
  type ContainerItem,
  type ContainerOverview,
  type ImageItem,
} from '@/api/container'
import { useHostSelector } from '@/composables/useHostSelector'
import HostCredentialAlert from '@/components/HostCredentialAlert.vue'
import { isCredentialError } from '@/utils/credentialError'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import type { ModuleTab } from '@/components/panel/moduleTab'
import PanelCard from '@/components/panel/PanelCard.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import ServiceBlockedStage from '@/components/panel/ServiceBlockedStage.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import PanelPager from '@/components/panel/PanelPager.vue'
import ContainerConfigEditor from '@/components/ContainerConfigEditor.vue'
import ContainerDiagnostics from '@/components/container/ContainerDiagnostics.vue'
import ContainerPorts from '@/components/container/ContainerPorts.vue'
import ContainerEngineOverview from '@/components/container/ContainerEngineOverview.vue'
import { statusText } from '@/components/panel/statusText'

type Tab = 'overview' | 'containers' | 'images' | 'compose' | 'networks' | 'volumes' | 'registry' | 'setting' | 'diagnostics' | 'templates'
const tab = ref<Tab>('containers')
const overview = ref<ContainerOverview | null>(null)
const sampledAt = ref('')
const loading = ref(false)
const error = ref('')
/** 错误是不是「主机密码用不了」：这类错误要给可操作的修复入口 */
const credentialBroken = computed(() => isCredentialError(error.value))

const logsOpen = ref(false)
const logsLoading = ref(false)
const delayedLogsLoading = useDelayedLoading(logsLoading)
const logsTitle = ref('')
const logsText = ref('')
const logSearch = ref('')
const logLines = computed(() => {
  const lines = logsText.value.trim() ? logsText.value.replace(/\r?\n$/, '').split(/\r?\n/) : []
  const query = logSearch.value.trim().toLowerCase()
  return query ? lines.filter(line => line.toLowerCase().includes(query)) : lines
})
const logsError = ref('')
const router = useRouter()
function goAppStore() {
  void router.push({ name: 'apps', query: hostId.value ? { hostId: String(hostId.value) } : undefined })
}
const logShareOpen = ref(false)
const logFirst = ref(1)
const logLast = ref(1)
const maxShareLines = 30
const maxShareChars = 6000
const logRangeError = computed(() => {
  const first = logFirst.value, last = logLast.value
  if (!Number.isInteger(first) || !Number.isInteger(last) || first < 1 || last < first || last > logLines.value.length)
    return `请选择 1 到 ${logLines.value.length} 之间的有效行范围`
  if (last - first + 1 > maxShareLines) return `每次最多选择 ${maxShareLines} 行`
  return ''
})
const selectedLog = computed(() => logShareOpen.value && !logRangeError.value
  ? logLines.value.slice(logFirst.value - 1, logLast.value).join('\n') : '')
const logExcerpt = computed(() => selectedLog.value.slice(0, maxShareChars).replace(/[\uD800-\uDBFF]$/, ''))
let logsHostId: number | null = null
let logsRow: ContainerItem | null = null
let logsTrigger: HTMLElement | null = null
let loadVersion = 0
let logsVersion = 0

async function load() {
  if (!hostId.value) return
  const version = ++loadVersion
  const targetId = hostId.value
  loading.value = true
  error.value = ''
  if (overview.value?.hostId !== targetId) overview.value = null
  try {
    const r = await getContainers(targetId)
    if (version !== loadVersion || hostId.value !== targetId) return
    if (r.code !== 0) {
      error.value = r.message || '读取容器信息失败'
      overview.value = null
      return
    }
    if (r.data?.hostId !== targetId) {
      overview.value = null
      error.value = '返回的容器清单与所选主机不一致，请重新读取'
      return
    }
    overview.value = r.data
    sampledAt.value = new Date().toLocaleTimeString('zh-CN', {hour12:false})
  } catch (e) {
    if (version === loadVersion) { overview.value = null; error.value = toErrorText(e, '读取容器信息失败') }
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

const {
  hosts,
  hostId,
  currentHost,
  hostsLoading,
  hostsError,
  reloadHosts,
  selectHost,
} = useHostSelector(load)

const acting = ref(false)
const writeBlocked = computed(() => currentHost.value?.canWriteManaged === false)
let hostEpoch = 0
watch(hostId, () => {
  hostEpoch++
  configNotice.value = ''
  createOpen.value = false
  pullOpen.value = false
}, { flush:'sync' })
const configBusy = ref(false)
const configDirty = ref(false)
const configNotice = ref('')
function configurationApplied() {
  configNotice.value = 'Docker 已重启，配置已应用'
  void loadSetting()
}

async function leaveConfig() {
  if (configBusy.value) return false
  if (!configDirty.value) return true
  try {
    await ElMessageBox.confirm('当前 Docker 配置有未保存的修改。', '离开配置编辑', {
      confirmButtonText: '放弃修改', cancelButtonText: '继续编辑', type: 'warning',
    })
    configDirty.value = false
    return true
  } catch { return false }
}

async function selectContainerHost(id: number) {
  if (id === hostId.value || acting.value || creating.value || pulling.value || !await leaveConfig()) return
  await selectHost(id)
}

const templates = ref<ComposeTemplateItem[]>([])
const tplShareTeam = ref<number | null>(null)
const tplCanShare = ref(true)
const tplPreview = ref<{ id: number; content: string } | null>(null)
const tplLoading = ref(false)
const tplError = ref('')
let tplLoaded = false
const tplOpen = ref(false)
const tplEditingId = ref<number | null>(null)
const tplForm = ref({ name: '', description: '', content: '' })
const tplSaving = ref(false)

async function loadTemplates() {
  if (tplLoading.value) return
  tplLoading.value = true
  tplError.value = ''
  try {
    const r = await listComposeTemplates()
    if (r.code !== 0) throw new Error(r.message || '读取编排模板失败')
    templates.value = r.data ?? []
    tplLoaded = true
  } catch (e) {
    tplError.value = toErrorText(e, '读取编排模板失败')
    tplLoaded = false
  } finally {
    tplLoading.value = false
  }
}

function openTplCreate() {
  tplShareTeam.value = null; tplCanShare.value = true
  tplEditingId.value = null
  tplForm.value = {
    name: '',
    description: '',
    content: 'services:\n  web:\n    image: nginx:alpine\n    ports:\n      - "8080:80"\n',
  }
  tplOpen.value = true
}

async function currentTemplate(id: number) {
  try {
    const response = await getComposeTemplate(id)
    if (response.code !== 0) throw new Error(response.message)
    return response.data
  } catch (e) { ElMessage.error(toErrorText(e, '模板已不可见或读取失败')); return null }
}
async function previewTemplate(row: ComposeTemplateItem, event: Event) {
  const details = event.currentTarget as HTMLDetailsElement
  if (!details.open) return
  tplPreview.value = null
  const current = await currentTemplate(row.id)
  if (current && details.open) tplPreview.value = current
}
async function openTplEdit(selected: ComposeTemplateItem) {
  const row = await currentTemplate(selected.id)
  if (!row?.canEdit) return
  tplShareTeam.value = row.teamId ?? null; tplCanShare.value = !!row.canShare
  tplEditingId.value = row.id
  tplForm.value = { name: row.name, description: row.description ?? '', content: row.content }
  tplOpen.value = true
}

async function saveTpl() {
  if (tplSaving.value) return
  if (!tplForm.value.name.trim() || !tplForm.value.content.trim()) {
    ElMessage.warning('请填写名称和内容')
    return
  }
  tplSaving.value = true
  try {
    const body = { ...tplForm.value, ...(tplCanShare.value ? { visibility: tplShareTeam.value == null ? 'PRIVATE' as const : 'TEAM' as const, teamId: tplShareTeam.value } : {}) }
    const r = tplEditingId.value ? await updateComposeTemplate(tplEditingId.value, body) : await createComposeTemplate(body)
    if (r.code !== 0) throw new Error(r.message || '保存失败')
    ElMessage.success('已保存')
    tplOpen.value = false
    await loadTemplates()
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    tplSaving.value = false
  }
}

async function removeTpl(row: ComposeTemplateItem) {
  try {
    await ElMessageBox.confirm(`删除模板「${row.name}」？`, '确认删除', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    const r = await deleteComposeTemplate(row.id)
    if (r.code !== 0) throw new Error(r.message || '删除失败')
    ElMessage.success('已删除')
    await loadTemplates()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  }
}

async function copyTpl(row: ComposeTemplateItem) {
  try {
    const current = await currentTemplate(row.id)
    if (!current) return
    await navigator.clipboard.writeText(current.content)
    ElMessage.success('内容已复制')
  } catch {
    ElMessage.warning('复制失败，请手动复制')
  }
}

function switchTab(next: Tab) {
  tab.value = next
  if (next === 'templates' && !tplLoaded) void loadTemplates()
  if (next === 'setting' && !settingLoaded) void loadSetting()
  if (next === 'registry') void loadRegistry()
}



/**
 * 换主机：清掉上一台的数据、在途请求作废，并把当前页签按新主机重新读一遍。
 *
 * <p>只清空不重读会让配置 / 仓库 / 诊断页停在「读不到」——用户切了主机却没点页签，
 * 页面上没有任何东西提示要手动刷新。这里复用同一个懒加载入口，不额外造请求路径。
 */
watch(hostId, () => {
  logsVersion++
  logsOpen.value = false
  logsText.value = ''
  logsRow = null
  logsHostId = null
  settingVersion += 1
  registryVersion += 1
  setting.value = null
  settingLoaded = false
  settingError.value = ''
  settingLoading.value = false
  registry.value = null
  registryError.value = ''
  registryLoading.value = false
  reloadCurrentTab()
})

/** 当前页签依赖主机数据的，切主机后立刻重读；概览由 useHostSelector 的 load 负责。 */
function reloadCurrentTab() {
  if (tab.value === 'setting') void loadSetting()
  if (tab.value === 'registry') void loadRegistry()
}

/** 后端未返回时保持 null；模板里统一通过 settingView 访问，避免每处都写 ?. */
const setting = ref<ContainerSetting | null>(null)
const EMPTY_SETTING: ContainerSetting = {
  available: false,
  message: null,
  version: '',
  storageDriver: '',
  dataRoot: '',
  loggingDriver: '',
  cgroupDriver: '',
  ipv6: '',
  defaultRuntime: '',
  mirrors: [],
  disk: [],
  daemonJson: null,
  daemonJsonReason: null,
  iptables: null,
  liveRestore: null,
  socketPath: null,
  socketExists: false,
}
/** 模板里要非空收窄：直接写 setting.x 会让 vue-tsc 认为每个字段都可能为 null。 */
const settingView = computed<ContainerSetting>(() => setting.value ?? EMPTY_SETTING)
const settingAvailable = computed(() => Boolean(setting.value?.available))
const settingLoading = ref(false)
const settingError = ref('')
let settingLoaded = false
let settingVersion = 0

async function loadSetting() {
  if (!hostId.value || settingLoading.value) return
  const targetId = hostId.value
  const version = ++settingVersion
  settingLoading.value = true
  settingError.value = ''
  try {
    const r = await getContainerSetting(targetId)
    if (version !== settingVersion || hostId.value !== targetId) return
    if (r.code !== 0) {
      settingError.value = r.message || '读取守护进程配置失败'
      return
    }
    setting.value = r.data ?? null
    settingLoaded = true
  } catch (e) {
    if (version !== settingVersion || hostId.value !== targetId) return
    settingError.value = toErrorText(e, '读取守护进程配置失败')
  } finally {
    if (version === settingVersion) settingLoading.value = false
  }
}

/** 失败后重试：先清错误与已加载标记，再走同一条加载路径。 */
function reloadSetting() {
  settingError.value = ''
  settingLoaded = false
  void loadSetting()
}

const registry = ref<RegistryInfo | null>(null)
const registryLoading = ref(false)
const registryError = ref('')
let registryVersion = 0

async function loadRegistry() {
  if (!hostId.value || registryLoading.value) return
  const targetId = hostId.value
  const version = ++registryVersion
  registryLoading.value = true
  registryError.value = ''
  try {
    const r = await getContainerRegistry(targetId)
    if (version !== registryVersion || hostId.value !== targetId) return
    if (r.code !== 0) {
      registryError.value = r.message || '读取镜像仓库配置失败'
      return
    }
    registry.value = r.data ?? null
  } catch (e) {
    if (version !== registryVersion || hostId.value !== targetId) return
    registryError.value = toErrorText(e, '读取镜像仓库配置失败')
  } finally {
    if (version === registryVersion) registryLoading.value = false
  }
}

function reloadRegistry() {
  registryError.value = ''
  void loadRegistry()
}

async function control(row: ContainerItem, action: 'start' | 'stop' | 'restart') {
  if (writeBlocked.value) return
  const id = hostId.value, epoch = hostEpoch
  if (!id || acting.value || overview.value?.hostId !== id) return
  const label = action === 'start' ? '启动' : action === 'stop' ? '停止' : '重启'
  if (action !== 'start') {
    try {
      await ElMessageBox.confirm(
        action === 'stop'
          ? `停止后 ${row.name} 提供的服务会立即中断，确认停止？`
          : `重启期间 ${row.name} 会短暂中断，确认重启？`,
        `确认${label}`,
        { confirmButtonText: label, cancelButtonText: '取消', type: 'warning' },
      )
    } catch {
      return
    }
  }
  if (epoch !== hostEpoch || acting.value || !overview.value?.containers.some(c => c.id === row.id)) return
  acting.value = true
  try {
    const r = await controlContainer(id, row.id, action)
    if (r.code !== 0) {
      ElMessage.error(r.message || `${label}失败`)
      return
    }
    ElMessage.success(`已${label} ${row.name}`)
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, `${label}失败`))
  } finally {
    acting.value = false
  }
}

async function removeContainerRow(row: ContainerItem) {
  if (writeBlocked.value) return
  const id = hostId.value, epoch = hostEpoch
  if (!id || acting.value || overview.value?.hostId !== id) return
  try {
    await ElMessageBox.confirm(
      `将强制删除容器 ${row.name}（docker rm -f），容器内的临时数据会一起丢失。`,
      '删除容器',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (epoch !== hostEpoch || acting.value || !overview.value?.containers.some(c => c.id === row.id)) return
  acting.value = true
  try {
    const r = await removeContainer(id, row.id, true)
    if (r.code !== 0) {
      ElMessage.error(r.message || '删除失败')
      return
    }
    ElMessage.success('已删除容器 ' + row.name)
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  } finally {
    acting.value = false
  }
}

async function openLogs(row: ContainerItem) {
  if (!hostId.value || overview.value?.hostId !== hostId.value) return
  logShareOpen.value = false
  logsHostId = hostId.value
  if (!logsOpen.value || logsRow?.id !== row.id) logSearch.value = ''
  logsRow = row
  logsTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : null
  const version = ++logsVersion
  const targetId = hostId.value
  logsTitle.value = `${row.name}（${row.id}）`
  logsText.value = ''
  logsError.value = ''
  logsOpen.value = true
  logsLoading.value = true
  try {
    const r = await getContainerLogs(targetId, row.id, 300)
    if (version !== logsVersion || hostId.value !== targetId) return
    if (r.code !== 0) {
      logsError.value = r.message || '读取日志失败'
      return
    }
    if (typeof r.data?.text !== 'string' || (r.data.containerId && r.data.containerId !== row.id)) {
      logsError.value = '日志响应与所选容器不一致，请刷新后重试'
      return
    }
    logsText.value = r.data.text
  } catch (e) {
    if (version === logsVersion) logsError.value = toErrorText(e, '读取日志失败')
  } finally {
    if (version === logsVersion) logsLoading.value = false
  }
}

function retryLogs() {
  if (logsRow) void openLogs(logsRow)
}

watch([logsOpen, logSearch], () => { logShareOpen.value = false }, { flush: 'sync' })
function previewLogExcerpt() {
  if (logsLoading.value || logsError.value || !logLines.value.length) return
  logLast.value = logLines.value.length
  logFirst.value = Math.max(1, logLast.value - maxShareLines + 1)
  logShareOpen.value = true
}
async function discussLogs() {
  const row = logsRow, id = logsHostId
  if (!logsOpen.value || !row || id == null || id !== hostId.value || logsLoading.value || logsError.value || !logExcerpt.value.trim()) return
  const host = hosts.value.find(h => h.id === id)?.name || `#${id}`
  const prompt = `请解读主机「${host}」上容器「${row.name}」（ID ${row.id}）的日志。区分已出现的证据、可能原因和下一步建议。\n\n`
    + `${logSearch.value.trim() ? '筛选结果' : '已读取日志'}第 ${logFirst.value}–${logLast.value} 行${selectedLog.value.length > maxShareChars ? '（片段已截短）' : ''}：\n${logExcerpt.value}`
  await router.push(resourceChat({hostId:id}, prompt, false, undefined, true))
  logsOpen.value = false
}

// ================= 写操作：创建容器 / 拉取镜像 / 删除镜像 / 重命名 =================
//
// 与启停一样：先确认再执行，失败原样展示后端给的中文原因。
// 「创建容器」的表单只开放白名单字段 —— 界面上不放 --privileged 一类的开关，
// 因为后端根本不接受（放了就是个点了会被拒的假按钮）。

interface CreateFormState {
  name: string
  image: string
  ports: string
  volumes: string
  env: string
  restart: string
  command: string
  note: string
}

function emptyCreateForm(): CreateFormState {
  return {
    name: '',
    image: '',
    ports: '',
    volumes: '',
    env: '',
    restart: 'no',
    command: '',
    note: '',
  }
}

const createOpen = ref(false)
const createForm = ref<CreateFormState>(emptyCreateForm())
const creating = ref(false)
/** 创建成功后的结果（容器 ID 与真正执行的命令），留在对话框里给人核对 */
const createResult = ref('')

interface PortRow { hostPort: string; containerPort: string; protocol: 'tcp' | 'udp' }
interface VolumeRow { source: string; target: string; mode: 'rw' | 'ro' }
interface EnvRow { key: string; value: string }

type CreateConfigTab = 'volumes' | 'env' | 'restart' | 'command'
const createMode = ref<'structured' | 'text'>('structured')
const createTab = ref<CreateConfigTab>('volumes')
const portRows = ref<PortRow[]>([])
const volumeRows = ref<VolumeRow[]>([])
const envRows = ref<EnvRow[]>([])
const QUICK_IMAGES = ['nginx:alpine', 'redis:7-alpine', 'mysql:8', 'postgres:16-alpine']
const RESTART_OPTIONS = [
  { value: 'no', label: '不自动重启', desc: '容器退出后保持停止状态' },
  { value: 'unless-stopped', label: '除非手动停止', desc: '异常退出或宿主机重启后自动拉起（推荐）' },
  { value: 'always', label: '始终自动重启', desc: '任何退出情况下均自动重启' },
  { value: 'on-failure', label: '仅失败时重启', desc: '退出码非 0 时自动尝试重启' },
] as const

const localImageOptions = computed(() => {
  const seen = new Set<string>()
  for (const img of overview.value?.images ?? []) {
    if (img.repository && img.repository !== '<none>') {
      seen.add(img.tag && img.tag !== '<none>' ? `${img.repository}:${img.tag}` : img.repository)
    }
  }
  return [...seen]
})

function serializePorts(): string[] {
  if (createMode.value === 'text') return splitLines(createForm.value.ports)
  const out: string[] = []
  for (const row of portRows.value) {
    const h = row.hostPort.trim()
    const c = row.containerPort.trim()
    if (!h && !c) continue
    const base = h && c ? `${h}:${c}` : (h || c)
    out.push(row.protocol === 'udp' && !base.includes('/') ? `${base}/udp` : base)
  }
  return out
}

function serializeVolumes(): string[] {
  if (createMode.value === 'text') return splitLines(createForm.value.volumes)
  const out: string[] = []
  for (const row of volumeRows.value) {
    const s = row.source.trim()
    const t = row.target.trim()
    if (!s || !t) continue
    out.push(row.mode === 'ro' ? `${s}:${t}:ro` : `${s}:${t}`)
  }
  return out
}

function serializeEnv(): string[] {
  if (createMode.value === 'text') return splitLines(createForm.value.env)
  const out: string[] = []
  for (const row of envRows.value) {
    const k = row.key.trim()
    if (!k) continue
    out.push(`${k}=${row.value}`)
  }
  return out
}

function parseRowsFromText() {
  portRows.value = splitLines(createForm.value.ports).map((line) => {
    const protoMatch = /\/(udp|tcp)$/i.exec(line)
    const protocol: 'tcp' | 'udp' = protoMatch?.[1]?.toLowerCase() === 'udp' ? 'udp' : 'tcp'
    const clean = line.replace(/\/(udp|tcp)$/i, '')
    const idx = clean.lastIndexOf(':')
    return idx >= 0
      ? { hostPort: clean.slice(0, idx), containerPort: clean.slice(idx + 1), protocol }
      : { hostPort: clean, containerPort: clean, protocol }
  })
  volumeRows.value = splitLines(createForm.value.volumes).map((line) => {
    const parts = line.split(':')
    const mode: 'rw' | 'ro' = parts[2]?.trim() === 'ro' ? 'ro' : 'rw'
    return { source: parts[0] || '', target: parts[1] || '', mode }
  })
  envRows.value = splitLines(createForm.value.env).map((line) => {
    const eq = line.indexOf('=')
    return eq >= 0 ? { key: line.slice(0, eq), value: line.slice(eq + 1) } : { key: line, value: '' }
  })
}

function switchCreateMode(next: 'structured' | 'text') {
  if (next === createMode.value) return
  if (next === 'text') {
    createForm.value.ports = serializePorts().join('\n')
    createForm.value.volumes = serializeVolumes().join('\n')
    createForm.value.env = serializeEnv().join('\n')
  } else {
    parseRowsFromText()
  }
  createMode.value = next
}

function addPortRow() { portRows.value.push({ hostPort: '', containerPort: '', protocol: 'tcp' }) }
function removePortRow(index: number) { portRows.value.splice(index, 1) }
function addVolumeRow() { volumeRows.value.push({ source: '', target: '', mode: 'rw' }) }
function removeVolumeRow(index: number) { volumeRows.value.splice(index, 1) }
function addEnvRow() { envRows.value.push({ key: '', value: '' }) }
function removeEnvRow(index: number) { envRows.value.splice(index, 1) }

const dockerRunPreview = computed(() => {
  const parts = ['docker run -d']
  const name = createForm.value.name.trim()
  if (name) parts.push(`--name ${name}`)
  if (createForm.value.restart && createForm.value.restart !== 'no') {
    parts.push(`--restart ${createForm.value.restart}`)
  }
  for (const p of serializePorts()) parts.push(`-p ${p}`)
  for (const v of serializeVolumes()) parts.push(`-v ${v}`)
  for (const e of serializeEnv()) parts.push(`-e ${e}`)
  parts.push(createForm.value.image.trim() || '<镜像名>')
  const cmd = createForm.value.command.trim()
  if (cmd) parts.push(cmd)
  return parts.join(' ')
})

function openCreate() {
  if (!hostId.value) return
  createForm.value = emptyCreateForm()
  createMode.value = 'structured'
  createTab.value = 'volumes'
  portRows.value = []
  volumeRows.value = []
  envRows.value = []
  createResult.value = ''
  createOpen.value = true
}

/** 多行输入按行拆开，去掉空行；后端仍会逐条再校验一遍。 */
function splitLines(text: string): string[] {
  return text
    .split('\n')
    .map((s) => s.trim())
    .filter(Boolean)
}

async function submitCreate() {
  if (writeBlocked.value) return
  if (!createOpen.value || !hostId.value || overview.value?.hostId !== hostId.value || creating.value) return
  const f = { ...createForm.value }
  if (!f.name.trim() || !f.image.trim()) {
    ElMessage.warning('容器名和镜像不能为空')
    return
  }
  const epoch = hostEpoch
  creating.value = true
  createResult.value = ''
  try {
    const r = await createContainer(hostId.value, {
      name: f.name.trim(),
      image: f.image.trim(),
      ports: serializePorts(),
      volumes: serializeVolumes(),
      env: serializeEnv(),
      restart: f.restart,
      command: f.command.trim() || undefined,
      note: f.note.trim() || undefined,
    })
    if (epoch !== hostEpoch) return
    if (r.code !== 0) {
      ElMessage.error(r.message || '创建容器失败')
      return
    }
    const c = r.data
    createResult.value = c
      ? `容器 ${c.name}（${c.containerId || 'ID 未返回'}）已创建。`
        + (c.recorded ? '' : ' 注意：该容器未纳入平台托管记录，请在目标主机核实。')
        + `\n执行命令：${c.command}`
      : '已创建'
    ElMessage.success('已创建 ' + f.name.trim())
    await load()
  } catch (e) {
    if (epoch !== hostEpoch) return
    ElMessage.error(toErrorText(e, '创建容器失败'))
  } finally {
    creating.value = false
  }
}

const pullOpen = ref(false)
const pullForm = ref({ image: '', tag: 'latest' })
const pulling = ref(false)

function openPull() {
  if (!hostId.value) return
  pullForm.value = { image: '', tag: 'latest' }
  pullOpen.value = true
}

async function submitPull() {
  if (writeBlocked.value) return
  if (!pullOpen.value || !hostId.value || overview.value?.hostId !== hostId.value || pulling.value) return
  const image = pullForm.value.image.trim()
  if (!image) {
    ElMessage.warning('镜像名不能为空')
    return
  }
  const epoch = hostEpoch
  pulling.value = true
  try {
    const r = await pullContainerImage(hostId.value, image, pullForm.value.tag.trim())
    if (epoch !== hostEpoch) return
    if (r.code !== 0) {
      ElMessage.error(r.message || '拉取镜像失败')
      return
    }
    ElMessage.success('已拉取 ' + image)
    pullOpen.value = false
    await load()
  } catch (e) {
    if (epoch !== hostEpoch) return
    ElMessage.error(toErrorText(e, '拉取镜像失败'))
  } finally {
    pulling.value = false
  }
}

async function removeImageRow(row: ImageItem) {
  if (writeBlocked.value) return
  const id = hostId.value, epoch = hostEpoch
  if (!id || acting.value || overview.value?.hostId !== id) return
  // 悬空镜像的 repository/tag 都是 <none>，只能用 ID 删
  const ref = row.repository === '<none>' ? row.id : `${row.repository}:${row.tag}`
  try {
    await ElMessageBox.confirm(
      `删除镜像 ${ref}？被容器引用的镜像需要强制删除，强制删除后那些容器将无法再启动。`,
      '删除镜像',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (epoch !== hostEpoch || acting.value || !overview.value?.images.some(i => i.id === row.id && i.repository === row.repository && i.tag === row.tag)) return
  acting.value = true
  try {
    const r = await removeContainerImage(id, ref, true)
    if (r.code !== 0) {
      ElMessage.error(r.message || '删除镜像失败')
      return
    }
    ElMessage.success('已删除镜像')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除镜像失败'))
  } finally {
    acting.value = false
  }
}

async function pruneImages() {
  if (writeBlocked.value) return
  const id = hostId.value, epoch = hostEpoch
  if (!id || acting.value || overview.value?.hostId !== id) return
  try {
    await ElMessageBox.confirm(
      '清理所有悬空镜像（docker image prune -f）？仅清理无标签且未被任何容器引用的镜像层。',
      '清理悬空镜像',
      { confirmButtonText: '清理', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (epoch !== hostEpoch || acting.value) return
  acting.value = true
  try {
    const r = await pruneContainerImages(id)
    if (r.code !== 0) {
      ElMessage.error(r.message || '清理失败')
      return
    }
    ElMessage.success('已清理悬空镜像')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '清理失败'))
  } finally {
    acting.value = false
  }
}

async function renameRow(row: ContainerItem) {
  if (writeBlocked.value) return
  const id = hostId.value, epoch = hostEpoch
  if (!id || acting.value || overview.value?.hostId !== id) return
  let name: string
  try {
    const { value } = await ElMessageBox.prompt('新的容器名', `重命名 ${row.name}`, {
      confirmButtonText: '保存',
      cancelButtonText: '取消',
      inputValue: row.name,
      inputPattern: /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/,
      inputErrorMessage: '只能用字母、数字、点、下划线和短横线，且以字母或数字开头',
    })
    name = String(value || '').trim()
  } catch {
    return
  }
  if (!name || name === row.name || epoch !== hostEpoch || acting.value || !overview.value?.containers.some(c => c.id === row.id)) return
  acting.value = true
  try {
    const r = await renameContainer(id, row.id, name)
    if (r.code !== 0) {
      ElMessage.error(r.message || '重命名失败')
      return
    }
    ElMessage.success(`已重命名为 ${name}`)
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '重命名失败'))
  } finally {
    acting.value = false
  }
}

function restoreLogsFocus() {
  void nextTick(() => logsTrigger?.focus({ preventScroll: true }))
}

const tabs = computed<ModuleTab[]>(() => [
  { key: 'overview', label: '概览' },
  { key: 'containers', label: '容器' },
  { key: 'compose', label: '编排' },
  { key: 'images', label: '镜像' },
  { key: 'networks', label: '网络' },
  { key: 'volumes', label: '存储卷' },
  { key: 'registry', label: '仓库' },
  { key: 'templates', label: '编排模板' },
  { key: 'setting', label: '配置' },
  { key: 'diagnostics', label: '诊断' },
].map(item => ({ ...item, disabled: configBusy.value })))

/** ModuleTabs 只发字符串键，这里转回页签联合类型，切页仍走 switchTab 的懒加载。 */
async function onTab(next: string) {
  if (next === tab.value || !await leaveConfig()) return
  switchTab(next as Tab)
}

/** docker info 给的是 JSON 数组文本（没配置时是字面量 null），拆成一行可读地址。 */
const mirrorsText = computed(() => {
  const raw = (overview.value?.registryMirrors || '').trim()
  if (!raw || raw === 'null' || raw === '[]') return '未配置'
  try {
    const list = JSON.parse(raw)
    if (Array.isArray(list)) return list.length ? list.join('、') : '未配置'
  } catch {
    /* 不是 JSON 就按原文显示，方便排查 */
  }
  return raw
})

// ---------------- 容器筛选（只在已取回的前端数据上过滤，不再发请求） ----------------
const { stateFilter, keywordName, linkedImage, exactImage, imageRefs, nameSort, attentionCount, stateOptions, containerRows, toggleState } = useContainerFilters(overview)

function containerStateText(state: string) {
  return statusText(state === 'running' ? 'started' : state)
}

async function analyzeLogs(row: ContainerItem) {
  const read = openLogs(row)
  const version = logsVersion
  await read
  if (version === logsVersion && logsOpen.value && logsRow?.id === row.id && hostId.value === logsHostId) previewLogExcerpt()
}

/**
 * composeList 每行来自 `docker compose ls --format '{{.Name}}|{{.Status}}|{{.ConfigFiles}}'`，
 * 后端把 `|` 换成了两个空格。这里按两个空格切回三列；切不开的整行当项目名，
 * 宁可少一列也不要把配置文件路径截断成看起来像状态的碎片。
 */
/** 编排项目：后端已按 docker compose ls --format json 解好，这里只做展示层整理。 */
const composeRows = computed(() =>
  (overview.value?.composeList ?? []).map((c) => ({
    name: c.name || '—',
    status: c.status || '—',
    configFile: c.configFiles || '—',
  })),
)

// ---------------- 视图与各页签的本地筛选 ----------------
const savedView = localStorage.getItem('CT-VIEW')
const ctViewMode = ref<'card' | 'table'>(savedView === 'card' || (!savedView && window.matchMedia?.('(max-width: 760px)').matches) ? 'card' : 'table')
watch(ctViewMode, (m) => {
  try {
    localStorage.setItem('CT-VIEW', m)
  } catch {
    /* 隐私模式下写不进去，不影响使用 */
  }
})

/** 各页签的搜索关键字分开存，切页签时互不干扰。 */
const keywordImage = ref('')
const keywordNet = ref('')
const keywordVol = ref('')
const keywordTpl = ref('')
const keywordCompose = ref('')
const networkScope = ref('')
const imageScope = ref('')
const hasCatalogFilter = computed(() => {
  if (tab.value === 'images') return !!(keywordImage.value || imageScope.value)
  if (tab.value === 'networks') return !!(keywordNet.value || networkScope.value)
  return !!(tab.value === 'compose' ? keywordCompose.value : keywordVol.value)
})
function clearCatalogFilter() {
  if (tab.value === 'images') { keywordImage.value = ''; imageScope.value = '' }
  else if (tab.value === 'networks') { keywordNet.value = ''; networkScope.value = '' }
  else if (tab.value === 'compose') keywordCompose.value = ''
  else if (tab.value === 'volumes') keywordVol.value = ''
}

const filteredImages = computed(() => {
  const kw = keywordImage.value.trim().toLowerCase()
  const list = overview.value?.images ?? []
  const scoped = imageScope.value === 'untagged' ? list.filter(i => i.repository === '<none>' || i.tag === '<none>') : list
  if (!kw) return scoped
  return scoped.filter(
    (i) => i.repository.toLowerCase().includes(kw) || i.tag.toLowerCase().includes(kw) || i.id.includes(kw),
  )
})

const filteredNetworks = computed(() => {
  const kw = keywordNet.value.trim().toLowerCase()
  const list = overview.value?.networkList ?? []
  return list.filter(n => (!networkScope.value || (networkScope.value === 'system') === isSystemNetwork(n.name))
    && (!kw || [n.name,n.driver,n.subnet,n.gateway].some(v => (v || '').toLowerCase().includes(kw))))
})

const filteredVolumes = computed(() => {
  const kw = keywordVol.value.trim().toLowerCase()
  const list = overview.value?.volumeList ?? []
  if (!kw) return list
  return list.filter(v => [v.name,v.driver,v.mountpoint].some(s => (s || '').toLowerCase().includes(kw)))
})

const filteredTemplates = computed(() => {
  const kw = keywordTpl.value.trim().toLowerCase()
  if (!kw) return templates.value
  return templates.value.filter((t) => t.name.toLowerCase().includes(kw) || t.description?.toLowerCase().includes(kw))
})

const filteredCompose = computed(() => {
  const kw = keywordCompose.value.trim().toLowerCase()
  return composeRows.value.filter(row => !kw || [row.name,row.status,row.configFile].some(s => s.toLowerCase().includes(kw)))
})

const page = ref(0)
const pageSize = ref(20)
const pageRows = computed(() => {
  switch (tab.value) {
    case 'containers': return containerRows.value
    case 'compose': return filteredCompose.value
    case 'images': return filteredImages.value
    case 'networks': return filteredNetworks.value
    case 'volumes': return filteredVolumes.value
    case 'templates': return filteredTemplates.value
    default: return []
  }
})
function paginate<T>(rows: T[]): T[] {
  return rows.slice(page.value * pageSize.value, (page.value + 1) * pageSize.value)
}
const pagedContainers = computed(() => paginate(containerRows.value))
const pagedImages = computed(() => paginate(filteredImages.value))
const pagedNetworks = computed(() => paginate(filteredNetworks.value))
const pagedVolumes = computed(() => paginate(filteredVolumes.value))
const pagedCompose = computed(() => paginate(filteredCompose.value))
const pagedTemplates = computed(() => paginate(filteredTemplates.value))

const selectedContainers = ref<ContainerItem[]>([])
const selectedContainerIds = computed(() => new Set(selectedContainers.value.map(c => c.id)))
const visibleSelection = computed(() => pagedContainers.value.filter(row => selectedContainerIds.value.has(row.id)))
function toggleCard(row: ContainerItem, checked: boolean) {
  selectedContainers.value = checked ? [...selectedContainers.value.filter(c => c.id !== row.id), row]
    : selectedContainers.value.filter(c => c.id !== row.id)
}
const batchAction = ref('')
watch([tab, hostId, stateFilter, nameSort, keywordName, keywordImage, keywordNet, keywordVol, keywordTpl, keywordCompose, pageSize, exactImage, networkScope, imageScope], () => {
  page.value = 0
})
watch([page, pageRows, ctViewMode], () => {
  selectedContainers.value = []
  batchAction.value = ''
  page.value = Math.min(page.value, Math.max(0, Math.ceil(pageRows.value.length / pageSize.value) - 1))
})
watch(hostId, () => { stateFilter.value = ''; keywordName.value = ''; linkedImage.value = null; exactImage.value = ''; networkScope.value = ''; imageScope.value = ''; logSearch.value = '' })
watch(stateOptions, (options) => {
  if (overview.value && stateFilter.value && !(stateFilter.value === 'attention' && attentionCount.value)
    && !options.some((option) => option.state === stateFilter.value)) stateFilter.value = ''
})

async function runBatch() {
  if (writeBlocked.value) return
  if (!hostId.value || acting.value || tab.value !== 'containers' || !batchAction.value || !visibleSelection.value.length) return
  const targetId = hostId.value
  const epoch = hostEpoch
  const action = batchAction.value
  const rows = [...visibleSelection.value]
  const label = action === 'start' ? '启动' : action === 'stop' ? '停止' : '重启'
  try {
    await ElMessageBox.confirm(
      `${label} ${rows.length} 个容器：${rows.map((row) => row.name).join('、')}？${action === 'start' ? '' : '容器提供的服务会中断。'}`,
      `批量${label}`,
      { confirmButtonText: label, cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (hostEpoch !== epoch || hostId.value !== targetId || tab.value !== 'containers' || acting.value || action !== batchAction.value
    || !sameTargets(rows.map(r => r.id), visibleSelection.value.map(r => r.id))) return
  acting.value = true
  try {
    for (const row of rows) {
      const r = await controlContainer(targetId, row.id, action)
      if (r.code !== 0) throw new Error(`${row.name}：${r.message || `${label}失败`}`)
    }
    ElMessage.success(`已${label} ${rows.length} 个容器`)
  } catch (e) {
    ElMessage.error(toErrorText(e, `批量${label}失败`))
  } finally {
    acting.value = false
    if (hostId.value === targetId) await load()
  }
}

const refreshSeconds = ref(0)
let refreshTimer: ReturnType<typeof setInterval> | undefined
const active = ref(true)
watch([refreshSeconds, active], ([seconds, mounted]) => {
  clearInterval(refreshTimer)
  if (mounted && seconds > 0) {
    refreshTimer = setInterval(() => {
      if (!loading.value && !acting.value && !creating.value && !pulling.value && !document.hidden) void load()
    }, seconds * 1000)
  }
})
onDeactivated(() => { hostEpoch++; active.value = false })
onActivated(() => { active.value = true })
onUnmounted(() => { hostEpoch++; logsVersion++; clearInterval(refreshTimer) })

/** docker 内置网络不可删，列表里打 system 标 */
function isSystemNetwork(name: string) {
  return name === 'bridge' || name === 'none' || name === 'host'
}

function showImageContainers(image: ImageItem) {
  linkedImage.value = image
  exactImage.value = ''
  stateFilter.value = ''
  keywordName.value = ''
  page.value = 0
  switchTab('containers')
}

function openRuntimeFilter(filter: '' | 'running' | 'attention') {
  keywordName.value = ''
  exactImage.value = ''
  linkedImage.value = null
  stateFilter.value = filter
  switchTab('containers')
}

async function copyPath(value: string) {
  try { await navigator.clipboard.writeText(value); ElMessage.success('已复制路径') }
  catch { ElMessage.warning('复制失败，请手动复制') }
}

</script>

<template>
  <div class="sk-page container-page" :aria-busy="loading">
    <RefreshProgress :pending="loading && !!overview" />
    <ResourceHeading title="容器管理">
      <template #badge>
        <span v-if="overview?.available" class="resource-version">
          Docker {{ overview.dockerVersion || '版本未知' }}
        </span>
      </template>
      <template #meta>
        <div v-if="overview?.available" class="ct-runtime-summary">
          <span class="ct-running" :class="{ 'is-live': overview.running > 0 }">
            <i aria-hidden="true" />运行中 <b>{{ overview.running }} / {{ overview.total }}</b>
          </span>
          <span>镜像 <b>{{ overview.images.length }}</b></span>
          <span>更新于 <time>{{ sampledAt }}</time></span>
        </div>
        <span v-else-if="hostsLoading || loading" role="status">正在读取容器环境…</span>
        <span v-else-if="hostsError || error || overview">暂时无法读取 Docker 状态</span>
        <span v-else>选择主机，查看容器、镜像与编排项目</span>
      </template>
      <template #actions>
        <HostSelect
          :model-value="hostId"
          :hosts="hosts"
          :disabled="configBusy || acting || creating || pulling"
          :loading="hostsLoading"
          @change="selectContainerHost"
        />
      </template>
      <template #tabs>
        <ModuleTabs :model-value="tab" :tabs="tabs" aria-label="容器视图" @update:model-value="onTab" />
      </template>
    </ResourceHeading>
    <p v-if="writeBlocked" class="notice" role="status">当前主机的托管写入已关闭或未授权，可继续查看。</p>
    <div class="sk-body">
      <PanelState v-if="hostsLoading" kind="loading" title="正在加载主机列表…" />

      <PanelState
        v-else-if="hostsError"
        kind="error"
        title="主机列表加载失败"
        :message="hostsError"
        @retry="reloadHosts"
      />

      <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，可管理 Docker 容器、镜像与编排项目。" icon="server">
        <HostSetupLink />
      </PanelState>

      <template v-else-if="error">
        <HostCredentialAlert v-if="credentialBroken" :message="error" :host-id="hostId" />
        <PanelState v-else kind="error" :target-host="hostId" title="读取容器信息失败" :message="error" @retry="load" />
      </template>

      <PanelState v-else-if="loading && !overview" kind="loading" title="正在读取容器信息…" />

      <template v-else-if="overview">
        <!-- 读不到 docker 时统一使用 ServiceBlockedStage 引导闭环：提供安装入口、重新读取与权限排查提示 -->
        <ServiceBlockedStage
          v-if="!overview.available && tab !== 'diagnostics' && tab !== 'templates'"
          title="无法获取目标主机的 Docker 服务状态"
          :message="overview.message || '目标主机未安装 Docker，或当前 SSH 账号无访问权限。'"
          action-text="去应用商店安装"
          retry-text="重新读取"
          :loading="loading"
          :tips="[
            '加入 docker 组后要让该账号重新登录才生效：sudo usermod -aG docker <账号>',
            '或者换一个有权限的账号：主机管理 → 编辑该主机 → 重新填写账号',
          ]"
          :columns="['容器名称', '镜像', '运行状态', '运行时长', '端口映射', '操作']"
          primary-ghost-label="创建容器"
          secondary-ghost-label="筛选"
          search-placeholder="搜索容器名称 / 镜像 / 端口"
          @action="goAppStore"
          @retry="load"
        />

        <template v-else>
          <Transition name="ct-tab" mode="out-in">
          <div :key="tab" class="ct-tab-content">
          <ContainerEngineOverview v-if="tab === 'overview'" :snapshot="overview" :attention="attentionCount" :mirrors="mirrorsText" :loading="loading"
            @navigate="switchTab" @filter="openRuntimeFilter" @refresh="load" />

          <!-- ==================== 容器 ==================== -->
          <template v-else-if="tab === 'containers'">
          <PanelCard class="ct-list ct-instances" toolbar flush>
            <div class="ct-scope-row">
              <div class="ct-tags" role="group" aria-label="容器状态筛选">
                <button
                  type="button"
                  class="ct-filter-pill"
                  :class="{ 'is-on': !stateFilter }"
                  :aria-pressed="!stateFilter"
                  @click="stateFilter = ''"
                >全部 <span>{{ overview.total }}</span></button>
                <button
                  v-if="attentionCount"
                  type="button"
                  class="ct-filter-pill is-warn"
                  :class="{ 'is-on': stateFilter === 'attention' }"
                  :aria-pressed="stateFilter === 'attention'"
                  title="正在重启、已失效或健康检查未通过的容器"
                  @click="toggleState('attention')"
                >需关注 <span>{{ attentionCount }}</span></button>
                <button
                  v-for="o in stateOptions"
                  :key="o.state"
                  type="button"
                  class="ct-filter-pill"
                  :class="{ 'is-on': stateFilter === o.state }"
                  :aria-pressed="stateFilter === o.state"
                  @click="toggleState(o.state)"
                >{{ containerStateText(o.state) }} <span>{{ o.count }}</span></button>
                <button v-if="linkedImage" type="button" class="ct-linked-chip" aria-label="清除镜像筛选" @click="linkedImage = null">{{ linkedImage.repository === '<none>' ? linkedImage.id : linkedImage.repository + ':' + linkedImage.tag }} ×</button>
              </div>
              <select v-if="!linkedImage && imageRefs.length > 1" v-model="exactImage" aria-label="按运行镜像筛选" class="ct-select">
                <option value="">全部运行镜像</option><option v-for="image in imageRefs" :key="image" :value="image">{{ image }}</option>
              </select>
            </div>
            <template #leading>
              <el-button type="primary" :disabled="writeBlocked || !hostId || acting" @click="openCreate">创建</el-button>
              <el-button-group class="ct-quick-group">
                <el-button plain :disabled="writeBlocked || acting || !visibleSelection.length" @click="batchAction = 'start'; runBatch()">启动</el-button>
                <el-button plain :disabled="writeBlocked || acting || !visibleSelection.length" @click="batchAction = 'stop'; runBatch()">停止</el-button>
                <el-button plain :disabled="writeBlocked || acting || !visibleSelection.length" @click="batchAction = 'restart'; runBatch()">重启</el-button>
              </el-button-group>
            </template>
            <template #actions>
              <el-radio-group v-model="ctViewMode">
                <el-tooltip content="卡片" placement="top">
                  <el-radio-button value="card" aria-label="卡片视图"><svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.6" aria-hidden="true"><rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/></svg></el-radio-button>
                </el-tooltip>
                <el-tooltip content="表格" placement="top">
                  <el-radio-button value="table" aria-label="列表视图"><svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.6" aria-hidden="true"><rect x="3" y="4" width="18" height="16" rx="1"/><path d="M3 9h18M3 14h18M9 4v16"/></svg></el-radio-button>
                </el-tooltip>
              </el-radio-group>
              <PanelSearch v-model="keywordName" placeholder="搜索名称、镜像、ID 或端口" class="ct-search" />
              <el-tooltip content="刷新" placement="top">
                <el-button class="ct-icon-button" aria-label="刷新容器列表" :disabled="loading || acting" @click="load">
                  <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.5" aria-hidden="true"><path d="M20 7v5h-5M4 17v-5h5"/><path d="M6 7a7 7 0 0 1 12-1l2 3M4 15l2 3a7 7 0 0 0 12-1"/></svg>
                </el-button>
              </el-tooltip>
              <el-select v-model="refreshSeconds" class="ct-refresh-select" aria-label="自动刷新间隔">
                <el-option :value="0" label="手动刷新" />
                <el-option :value="30" label="30 秒" />
                <el-option :value="60" label="1 分钟" />
                <el-option :value="120" label="2 分钟" />
              </el-select>
            </template>

            <div v-if="visibleSelection.length" class="ct-batch" role="group" aria-label="已选容器操作">
              <strong>已选 {{ visibleSelection.length }} 项</strong>
              <el-select v-model="batchAction" class="ct-batch-select" aria-label="批量操作类型" placeholder="选择操作" :disabled="writeBlocked || acting">
                <el-option value="start" label="启动" /><el-option value="stop" label="停止" /><el-option value="restart" label="重启" />
              </el-select>
              <el-button type="primary" :disabled="writeBlocked || acting || !batchAction" @click="runBatch">批量操作</el-button>
            </div>
            <!-- 卡片视图 -->
            <div v-if="containerRows.length && (ctViewMode === 'card')" class="ct-card-grid">
              <el-card v-for="row in pagedContainers" :key="row.id" class="ct-card" shadow="never">
                <div class="ct-card-header">
                  <div class="ct-card-title">
                    <input type="checkbox" :aria-label="'选择容器 ' + row.name" :disabled="writeBlocked || acting"
                      :checked="selectedContainerIds.has(row.id)" @change="toggleCard(row, ($event.target as HTMLInputElement).checked)" />
                    <el-button link type="primary" class="ct-card-name" @click="openLogs(row)">
                      {{ row.name }}
                    </el-button>
                  </div>
                  <el-dropdown placement="bottom" trigger="click" :popper-options="menuPosition" :disabled="writeBlocked || acting">
                    <button type="button" class="ct-status-trigger" :disabled="writeBlocked || acting" :aria-label="`${row.name} 状态操作`">
                      <PanelStatus :status="row.state" :label="containerStateText(row.state)" />
                      <svg class="ct-status-caret" viewBox="0 0 16 16" width="12" height="12" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4.5 6.5 8 10l3.5-3.5" /></svg>
                    </button>
                    <template #dropdown>
                      <el-dropdown-menu>
                        <el-dropdown-item
                          :disabled="row.state === 'running'"
                          @click="control(row, 'start')"
                        >启动</el-dropdown-item>
                        <el-dropdown-item
                          :disabled="row.state !== 'running'"
                          @click="control(row, 'stop')"
                        >停止</el-dropdown-item>
                        <el-dropdown-item @click="control(row, 'restart')">重启</el-dropdown-item>
                      </el-dropdown-menu>
                    </template>
                  </el-dropdown>
                </div>
                <div class="ct-card-sub">{{ row.image }}</div>
                <div class="ct-card-info">
                  <div>
                    <span>容器 ID</span>
                    <strong>{{ row.id }}</strong>
                  </div>
                  <div class="ct-card-ports">
                    <span>端口映射</span>
                    <ContainerPorts :name="row.name" :ports="row.ports" />
                  </div>
                  <div>
                    <span>运行情况</span>
                    <strong :title="row.status">{{ formatContainerStatus(row.status) }}</strong>
                  </div>
                </div>
                <div class="ct-card-actions">
                  <button type="button" class="link-btn" @click="openLogs(row)">日志</button>
                  <button type="button" class="link-btn link-btn-ai" @click="analyzeLogs(row)">AI 解读</button>
                  <div class="ct-card-acts">
                    <el-dropdown trigger="click" :popper-options="menuPosition" :disabled="writeBlocked || acting">
                      <button type="button" class="link-btn ct-more" :disabled="writeBlocked || acting" :aria-label="row.name + ' 更多操作'">更多<svg viewBox="0 0 16 16" width="12" height="12" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="M4 6l4 4 4-4"/></svg></button>
                      <template #dropdown><el-dropdown-menu>
                        <el-dropdown-item @click="renameRow(row)">重命名</el-dropdown-item>
                        <el-dropdown-item divided @click="removeContainerRow(row)">删除</el-dropdown-item>
                      </el-dropdown-menu></template>
                    </el-dropdown>
                  </div>
                </div>
              </el-card>
            </div>

            <!-- 固定状态、时长、端口和操作列，剩余宽度留给容器名称和镜像引用。 -->
            <el-table v-else-if="ctViewMode === 'table' && containerRows.length" :data="pagedContainers" row-key="id" style="width: 100%" @selection-change="selectedContainers = $event" @sort-change="nameSort = $event.order">
              <el-table-column type="selection" width="42" :selectable="() => !acting" />
              <el-table-column prop="name" label="名称" min-width="152" sortable="custom">
                <template #default="{ row }">
                  <div class="ct-identity">
                    <span class="status-dot" :class="row.state === 'running' ? 'running' : row.state === 'restarting' ? 'warn' : 'stopped'" aria-hidden="true" />
                    <el-button link type="primary" class="ct-name" :title="row.name" @click="openLogs(row)">{{ row.name }}</el-button>
                    <code class="ct-short-id" :title="row.id">{{ row.id.slice(0, 12) }}</code>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="镜像" min-width="178" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="ct-image-pill" :title="row.image">{{ row.image }}</span>
                </template>
              </el-table-column>
              <el-table-column label="运行状态" width="104">
                <template #default="{ row }">
                  <el-dropdown trigger="click" :popper-options="menuPosition" :disabled="writeBlocked || acting">
                    <button type="button" class="ct-status-trigger" :disabled="writeBlocked || acting" :aria-label="`${row.name} 状态操作`">
                      <PanelStatus :status="row.state" :label="containerStateText(row.state)" />
                      <svg class="ct-status-caret" viewBox="0 0 16 16" width="12" height="12" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4.5 6.5 8 10l3.5-3.5" /></svg>
                    </button>
                    <template #dropdown><el-dropdown-menu>
                      <el-dropdown-item :disabled="row.state === 'running'" @click="control(row, 'start')">启动</el-dropdown-item>
                      <el-dropdown-item :disabled="row.state !== 'running'" @click="control(row, 'stop')">停止</el-dropdown-item>
                      <el-dropdown-item @click="control(row, 'restart')">重启</el-dropdown-item>
                    </el-dropdown-menu></template>
                  </el-dropdown>
                </template>
              </el-table-column>
              <el-table-column label="运行时长" width="140" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="ct-runtime" :title="row.status">{{ formatContainerStatus(row.status).replace('（', '\n（') }}</span>
                </template>
              </el-table-column>
              <el-table-column label="端口映射" width="242">
                <template #default="{ row }">
                  <ContainerPorts :name="row.name" :ports="row.ports" />
                </template>
              </el-table-column>
              <el-table-column label="操作" width="182">
                <template #default="{ row }">
                  <div class="ct-row-actions" role="group" :aria-label="row.name + ' 操作'">
                    <button type="button" class="link-btn" @click="openLogs(row)">日志</button>
                    <button type="button" class="link-btn link-btn-ai" @click="analyzeLogs(row)">AI 解读</button>
                    <el-dropdown trigger="click" :popper-options="menuPosition" :disabled="writeBlocked || acting">
                      <button type="button" class="link-btn ct-more" :disabled="writeBlocked || acting" :aria-label="row.name + ' 更多操作'">更多<svg viewBox="0 0 16 16" width="12" height="12" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="M4 6l4 4 4-4"/></svg></button>
                      <template #dropdown><el-dropdown-menu>
                        <el-dropdown-item :disabled="row.state === 'running'" @click="control(row, 'start')">启动</el-dropdown-item>
                        <el-dropdown-item :disabled="row.state !== 'running'" @click="control(row, 'stop')">停止</el-dropdown-item>
                        <el-dropdown-item @click="control(row, 'restart')">重启</el-dropdown-item>
                        <el-dropdown-item @click="renameRow(row)">重命名</el-dropdown-item>
                        <el-dropdown-item divided @click="removeContainerRow(row)">删除</el-dropdown-item>
                      </el-dropdown-menu></template>
                    </el-dropdown>
                  </div>
                </template>
              </el-table-column>
            </el-table>

            <PanelState v-else kind="empty" :title="overview.containers.length ? '暂无匹配的容器' : '当前主机暂无容器'">
              <button v-if="overview.containers.length" class="sk-btn" @click="openRuntimeFilter('')">清除筛选</button>
            </PanelState>
            <div class="ct-list-footer">
              <PanelPager v-model:page="page" v-model:page-size="pageSize" :total="containerRows.length" :sizes="[20, 50, 100]" :show-jump="containerRows.length > pageSize" />
            </div>
          </PanelCard>
          </template>

          <section v-else-if="tab === 'compose' || tab === 'images' || tab === 'networks' || tab === 'volumes'" class="ct-catalog">
            <header class="ct-catalog-heading">
              <div class="ct-catalog-title">
                <h2>{{ {compose:'编排项目', images:'本地镜像', networks:'容器网络', volumes:'存储卷目录'}[tab] }}</h2>
                <span>{{ overview.hostName }} · {{ pageRows.length }} {{ tab === 'compose' ? '个项目' : tab === 'networks' ? '个网络' : tab === 'images' ? '个镜像' : '个卷' }}</span>
              </div>
              <div class="ct-catalog-tools">
                <template v-if="tab === 'images'">
                  <select v-model="imageScope" class="ct-select" aria-label="镜像标签筛选"><option value="">全部镜像</option><option value="untagged">无标签镜像</option></select>
                  <PanelSearch v-model="keywordImage" placeholder="仓库、标签或镜像 ID" />
                </template>
                <PanelSearch v-else-if="tab === 'compose'" v-model="keywordCompose" placeholder="项目、状态或配置路径" />
                <template v-else-if="tab === 'networks'">
                  <select v-model="networkScope" class="ct-select" aria-label="网络类型筛选"><option value="">全部网络</option><option value="system">内置网络</option><option value="custom">自定义网络</option></select>
                  <PanelSearch v-model="keywordNet" placeholder="名称、驱动、子网或网关" />
                </template>
                <PanelSearch v-else v-model="keywordVol" placeholder="名称、驱动或挂载点" />
                <div v-if="tab === 'images'" class="ct-catalog-actions">
                  <button class="sk-btn sk-btn-primary" :disabled="writeBlocked || acting" @click="openPull">拉取镜像</button>
                  <button class="sk-btn sk-btn-ghost" :disabled="writeBlocked || acting" @click="pruneImages">清理镜像</button>
                </div>
              </div>
            </header>

            <div v-if="pageRows.length" class="ct-catalog-table" tabindex="0" role="region" :aria-label="{compose:'编排项目清单', images:'镜像清单', networks:'网络清单', volumes:'存储卷清单'}[tab]">
              <table v-if="tab === 'compose'"><thead><tr><th scope="col">项目</th><th scope="col">运行状态</th><th scope="col">配置文件</th></tr></thead>
                <tbody><tr v-for="row in pagedCompose" :key="row.name">
                  <th scope="row">{{ row.name }}</th><td data-label="运行状态" :title="row.status">{{ formatComposeStatus(row.status) }}</td>
                  <td data-label="配置文件"><code>{{ row.configFile }}</code><button v-if="row.configFile !== '—'" class="link-btn ct-copy" @click="copyPath(row.configFile)">复制路径</button></td>
                </tr></tbody>
              </table>
              <table v-else-if="tab === 'images'"><thead><tr><th scope="col">镜像 / ID</th><th scope="col">大小</th><th scope="col">创建时间</th><th scope="col">关联容器</th><th scope="col">操作</th></tr></thead>
                <tbody><tr v-for="row in pagedImages" :key="row.id + ':' + row.repository + ':' + row.tag">
                  <th scope="row"><div class="ct-image-title"><strong>{{ row.repository === '<none>' ? '无仓库名' : row.repository }}</strong><span>{{ row.tag === '<none>' ? '无标签' : row.tag }}</span></div>
                    <small :title="row.id">{{ row.id.replace(/^sha256:/,'').slice(0,12) }}</small></th>
                  <td data-label="大小">{{ row.size || '未知' }}</td><td data-label="创建时间" :title="row.createdSince">{{ formatDockerAgo(row.createdSince) }}</td>
                  <td data-label="关联容器"><button class="link-btn" @click="showImageContainers(row)">{{ overview.containers.filter(c => referencesImage(c, row)).length }} 个匹配</button></td>
                  <td data-label="操作"><button class="link-btn ct-danger" :disabled="writeBlocked || acting" @click="removeImageRow(row)">删除</button></td>
                </tr></tbody>
              </table>
              <table v-else-if="tab === 'networks'"><thead><tr><th scope="col">网络 / 类型</th><th scope="col">驱动</th><th scope="col">子网</th><th scope="col">网关</th></tr></thead>
                <tbody><tr v-for="row in pagedNetworks" :key="row.name"><th scope="row">{{ row.name }}<small>{{ isSystemNetwork(row.name) ? '内置网络' : '自定义网络' }}</small></th>
                  <td data-label="驱动">{{ row.driver || '未知' }}</td><td data-label="子网"><code>{{ row.subnet || '—' }}</code></td><td data-label="网关"><code>{{ row.gateway || '—' }}</code></td>
                </tr></tbody>
              </table>
              <table v-else><thead><tr><th scope="col">存储卷 / 驱动</th><th scope="col">主机挂载点</th></tr></thead>
                <tbody><tr v-for="row in pagedVolumes" :key="row.name"><th scope="row">{{ row.name }}<small>{{ row.driver || '驱动未知' }}</small></th>
                  <td data-label="主机挂载点"><code>{{ row.mountpoint || '未报告挂载点' }}</code><button v-if="row.mountpoint && row.mountpoint !== '—' && row.mountpoint !== '-'" class="link-btn ct-copy" @click="copyPath(row.mountpoint)">复制路径</button></td>
                </tr></tbody>
              </table>
            </div>
            <div v-else class="ct-catalog-empty">
              <strong>{{ hasCatalogFilter ? '暂无匹配的资源' : '暂无' + {compose:'编排项目',images:'本地镜像',networks:'容器网络',volumes:'存储卷'}[tab] }}</strong>
              <button v-if="hasCatalogFilter" class="sk-btn" @click="clearCatalogFilter">清除筛选</button>
              <button v-else class="sk-btn" @click="load">重新读取</button>
            </div>
            <PanelPager v-model:page="page" v-model:page-size="pageSize" :total="pageRows.length" :sizes="[20,50,100]" :show-jump="pageRows.length > pageSize" />
          </section>

          <!-- ==================== 仓库 ==================== -->
          <PanelCard v-else-if="tab === 'registry'" title="仓库">
            <template #actions>
              <el-button :disabled="registryLoading" @click="loadRegistry">重新读取</el-button>
            </template>

            <PanelState v-if="registryLoading" kind="loading" title="正在读取 Docker 配置…" />

            <PanelState
              v-else-if="registryError"
              kind="error" :target-host="hostId"
              title="读取镜像仓库配置失败"
              :message="registryError"
              @retry="reloadRegistry"
            />

            <template v-else-if="registry?.available">
              <div class="ct-registry-grid">
                <section>
                  <header><h3>镜像加速器</h3><span>{{ registry.mirrors.length }} 个</span></header>
                  <ul v-if="registry.mirrors.length"><li v-for="m in registry.mirrors" :key="m"><code>{{ m }}</code></li></ul>
                  <p v-else>未配置镜像加速器</p>
                  <button class="link-btn" @click="onTab('setting')">编辑 Docker 配置</button>
                </section>
                <section>
                  <header><h3>仓库登录记录</h3><span>{{ registry.auths.length }} 个</span></header>
                  <ul v-if="registry.auths.length"><li v-for="a in registry.auths" :key="a"><code>{{ a }}</code></li></ul>
                  <p v-else>当前 SSH 账号暂无仓库登录记录</p>
                </section>
              </div>

            </template>

            <PanelState
              v-else
              kind="blocked"
              title="无法获取 Docker 配置"
              :message="registry?.message || '目标主机未安装 Docker，或当前 SSH 账号无访问权限。'"
            >
              <button class="sk-btn sk-btn-primary" @click="loadRegistry">重新读取</button>
            </PanelState>
          </PanelCard>

          <!-- ==================== 模板 ==================== -->
          <PanelCard v-else-if="tab === 'templates'" title="编排模板库" :hint="templates.length + ' 个模板'">
            <template #actions>
              <PanelSearch v-model="keywordTpl" placeholder="搜索模板名称或描述" class="ct-tpl-search" />
              <button class="sk-btn sk-btn-primary" @click="openTplCreate">创建模板</button>
            </template>
            <PanelState v-if="tplLoading" kind="loading" title="正在读取模板…" />
            <PanelState v-else-if="tplError" kind="error" title="读取编排模板失败" :message="tplError" @retry="loadTemplates" />
            <div v-else-if="filteredTemplates.length" class="ct-template-list">
              <article v-for="t in pagedTemplates" :key="t.id">
                <div class="ct-template-copy">
                  <h3>{{ t.name }}</h3>
                  <p v-if="t.description">{{ t.description }}</p>
                  <small>创建人 {{ t.createdBy || '未知' }} · 更新于 {{ t.updatedAt ? new Date(t.updatedAt).toLocaleString('zh-CN', {hour12:false}) : '未知' }}</small>
                </div>
                <div class="ct-template-acts">
                  <button class="sk-btn" @click="copyTpl(t)">复制</button>
                  <span>{{ t.teamId ? "团队共享" : "私有" }}</span>
                  <button v-if="t.canEdit" class="link-btn" @click="openTplEdit(t)">编辑</button>
                  <button v-if="t.canEdit" class="link-btn ct-danger" @click="removeTpl(t)">删除</button>
                </div>
                <details name="compose-template-preview" @toggle="previewTemplate(t, $event)"><summary>预览 YAML</summary><pre v-if="tplPreview?.id === t.id" tabindex="0">{{ tplPreview.content }}</pre></details>
              </article>
            </div>
            <PanelState v-else kind="empty" :title="keywordTpl ? '暂无匹配的模板' : '暂无编排模板'">
              <button v-if="keywordTpl" class="sk-btn" @click="keywordTpl=''">清除筛选</button>
            </PanelState>
            <PanelPager v-model:page="page" v-model:page-size="pageSize" :total="filteredTemplates.length" :sizes="[20, 50, 100]" :show-jump="filteredTemplates.length > pageSize" />
          </PanelCard>

          <!-- ==================== 设置 ==================== -->
          <PanelCard v-else-if="tab === 'setting'" title="Docker 配置">

            <p v-if="configNotice" role="status">{{ configNotice }}</p>
            <PanelState v-if="settingLoading"  kind="loading" title="正在读取 docker 配置…" />

            <PanelState
              v-else-if="settingError"
              kind="error"
              title="读取守护进程配置失败"
              :message="settingError"
              @retry="reloadSetting"
            />

            <template v-else-if="settingAvailable">
              <ContainerConfigEditor v-if="hostId" :read-only="writeBlocked" :key="hostId" :host-id="hostId" :runtime="settingView"
                @busy="configBusy = $event" @dirty="configDirty = $event" @applied="configurationApplied" />
              <details class="ct-config-storage">
                <summary>Docker 存储占用</summary>
                <dl v-if="settingView.disk.length"><div v-for="d in settingView.disk" :key="d.type"><dt>{{ d.type }}</dt><dd>已占用 {{ d.size }} · 可回收 {{ d.reclaimable }}</dd></div></dl>
                <p v-else>暂无存储占用数据</p>
              </details>
              <button type="button" class="link-btn" @click="onTab('diagnostics')">查看连接诊断</button>
            </template>

            <PanelState
              v-else
              kind="blocked"
              title="无法获取守护进程配置"
              :message="setting?.message || '目标主机未安装 Docker，或当前 SSH 账号无访问权限。'"
            >
              <button class="sk-btn sk-btn-primary" @click="loadSetting">重新读取</button>
            </PanelState>
          </PanelCard>

          <ContainerDiagnostics v-else-if="tab === 'diagnostics' && hostId" :key="hostId" :host-id="hostId" :host-name="overview.hostName" />
          </div>
          </Transition>
        </template>
      </template>

      <PanelState v-else kind="empty" title="暂无容器数据" sub="请选择目标主机以查看容器资源。" />
    </div>

    <!-- ==================== 日志弹窗 ==================== -->
    <el-dialog
      v-model="logsOpen"
      :title="`日志 · ${logsTitle}`"
      width="min(850px, 94vw)"
      @closed="restoreLogsFocus"
     align-center append-to-body>
      <div v-loading="delayedLogsLoading" class="logs-wrap">
        <PanelState
          v-if="logsError"
          kind="error"
          title="读取日志失败"
          :message="logsError"
          @retry="retryLogs"
        />
        <template v-else>
          <div class="ct-log-filter"><input v-model="logSearch" type="search" aria-label="筛选日志行" placeholder="在最近 300 行中查找" />
            <span>{{ logLines.length }} 行</span><button class="link-btn" :disabled="logsLoading" @click="retryLogs">刷新日志</button></div>
          <section v-if="logShareOpen" class="ct-log-share" aria-label="日志片段预览">
            <div class="ct-share-range">
              <b>{{ logSearch.trim() ? '筛选结果' : '已读取日志' }} · 最多 {{ maxShareLines }} 行</b>
              <label for="ct-log-first">起始行</label><input id="ct-log-first" v-model.number="logFirst" type="number" min="1" :max="logLines.length" />
              <label for="ct-log-last">结束行</label><input id="ct-log-last" v-model.number="logLast" type="number" min="1" :max="logLines.length" />
            </div>
            <p v-if="logRangeError" role="alert">{{ logRangeError }}</p>
            <template v-else><h3>将带入对话的片段 <small>{{ selectedLog.length > maxShareChars ? '已截取前 ' + maxShareChars + ' 字' : logExcerpt.length + ' 字' }}</small></h3>
              <pre class="logs" tabindex="0">{{ logExcerpt }}</pre></template>
          </section>
          <pre v-else class="logs" tabindex="0">{{ logLines.length ? logLines.join('\n') : logsLoading ? '正在读取…' : logSearch ? '无匹配的日志行' : '暂无日志输出' }}</pre>
        </template>
      </div>
      <template #footer>
        <template v-if="logShareOpen">
          <button class="sk-btn sk-btn-ghost" @click="logShareOpen = false">返回日志</button>
          <button class="sk-btn sk-btn-ai" :disabled="!logExcerpt.trim()" @click="discussLogs">带入 AI 对话</button>
        </template>
        <button v-else class="sk-btn sk-btn-ai" :disabled="logsLoading || !!logsError || !logLines.length" @click="previewLogExcerpt">AI 解读日志</button>
      </template>
    </el-dialog>

    <!-- ==================== 新建 / 编辑模板 ==================== -->
    <el-dialog v-model="tplOpen" :title="tplEditingId ? '编辑编排模板' : '新建编排模板'" width="min(720px, 94vw)" align-center append-to-body>
      <div class="ct-form">
        <LibraryScopeSelect v-if="tplOpen && tplCanShare" v-model="tplShareTeam" />
        <div class="ct-field">
          <label class="ct-label"><em>*</em> 名称</label>
          <el-input v-model="tplForm.name" maxlength="100" placeholder="例如：Nginx 静态站点" />
        </div>
        <div class="ct-field">
          <label class="ct-label">说明</label>
          <el-input v-model="tplForm.description" maxlength="255" placeholder="可选" />
        </div>
        <div class="ct-field">
          <label class="ct-label"><em>*</em> Compose 编排内容</label>
          <el-input
            v-model="tplForm.content"
            type="textarea"
            :rows="16"
            spellcheck="false"
            class="ct-mono"
          />
        </div>
        <p class="ct-help">模板只用于保存与复制，平台不会自动部署到任何主机。</p>
      </div>
      <template #footer>
        <div class="ct-drawer-footer">
          <el-button @click="tplOpen = false">取消</el-button>
          <el-button type="primary" :disabled="tplSaving" @click="saveTpl">
            {{ tplSaving ? '保存中…' : '确认' }}
          </el-button>
        </div>
      </template>
    </el-dialog>

    <!-- ==================== 创建容器（结构化配置工作台） ==================== -->
    <el-dialog
      v-model="createOpen"
      title="创建容器"
      width="min(960px, 95vw)"
      :close-on-click-modal="!creating"
      :close-on-press-escape="!creating"
      :show-close="!creating"
      align-center
      append-to-body
    >
      <div class="ct-create-form">
        <!-- 顶部目标主机与编辑模式切换 -->
        <div class="ct-create-banner">
          <div class="ct-create-target">
            <span class="ct-create-badge">目标主机</span>
            <strong>{{ hosts.find((host) => host.id === hostId)?.name || '—' }}</strong>
            <span v-if="overview?.dockerVersion" class="ct-create-ver">Docker {{ overview.dockerVersion }}</span>
          </div>
          <div class="ct-mode-switch" role="group" aria-label="创建表单编辑模式">
            <button type="button" :class="{ active: createMode === 'structured' }" :disabled="creating || !!createResult" @click="switchCreateMode('structured')">结构化表单</button>
            <button type="button" :class="{ active: createMode === 'text' }" :disabled="creating || !!createResult" @click="switchCreateMode('text')">批量文本</button>
          </div>
        </div>

        <!-- 基础配置卡片 -->
        <section class="ct-create-card">
          <div class="ct-create-card-head">
            <h3>基础信息</h3>
            <div class="ct-quick-images" aria-label="常用官方镜像快捷填入">
              <span>常用镜像：</span>
              <button v-for="img in QUICK_IMAGES" :key="img" type="button" class="ct-quick-chip" :disabled="creating || !!createResult" @click="createForm.image = img">{{ img }}</button>
            </div>
          </div>
          <div class="ct-create-grid">
            <div class="ct-field">
              <label class="ct-label" for="container-create-name"><em>*</em> 容器名称</label>
              <el-input id="container-create-name" v-model="createForm.name" :disabled="creating || !!createResult" maxlength="64" placeholder="例如：web-nginx（仅字母、数字、短横线）" />
            </div>
            <div class="ct-field">
              <label class="ct-label" for="container-create-image"><em>*</em> 镜像名称</label>
              <div class="ct-image-combo">
                <el-input id="container-create-image" v-model="createForm.image" :disabled="creating || !!createResult" maxlength="200" placeholder="例如：nginx:1.27 或右侧选择本地镜像" />
                <select v-if="localImageOptions.length" class="ct-local-image-select" aria-label="选择本机已有镜像" :disabled="creating || !!createResult" value="" @change="createForm.image = ($event.target as HTMLSelectElement).value">
                  <option value="" disabled>本地镜像…</option>
                  <option v-for="img in localImageOptions" :key="img" :value="img">{{ img }}</option>
                </select>
              </div>
            </div>
          </div>
        </section>

        <!-- 端口映射卡片（结构化表格） -->
        <section class="ct-create-card">
          <div class="ct-create-card-head">
            <h3>端口映射</h3>
            <el-button v-if="createMode === 'structured'" size="small" type="primary" plain :disabled="creating || !!createResult" @click="addPortRow">+ 添加端口</el-button>
          </div>
          <template v-if="createMode === 'structured'">
            <div v-if="portRows.length" class="ct-kv-table">
              <div class="ct-kv-head ct-kv-port"><span>宿主机端口</span><span>容器端口</span><span>协议</span><span>操作</span></div>
              <div v-for="(row, idx) in portRows" :key="idx" class="ct-kv-row ct-kv-port">
                <el-input v-model="row.hostPort" :disabled="creating || !!createResult" placeholder="如 8080 或 127.0.0.1:8080" aria-label="宿主机端口" />
                <el-input v-model="row.containerPort" :disabled="creating || !!createResult" placeholder="如 80" aria-label="容器端口" />
                <div class="ct-proto-pills" role="group" aria-label="端口协议">
                  <button type="button" :class="{ active: row.protocol === 'tcp' }" :disabled="creating || !!createResult" @click="row.protocol = 'tcp'">TCP</button>
                  <button type="button" :class="{ active: row.protocol === 'udp' }" :disabled="creating || !!createResult" @click="row.protocol = 'udp'">UDP</button>
                </div>
                <button type="button" class="link-btn danger" :disabled="creating || !!createResult" @click="removePortRow(idx)">移除</button>
              </div>
            </div>
            <p v-else class="ct-kv-empty">暂未暴露端口，点击右上角「+ 添加端口」配置宿主机到容器的端口转发。</p>
          </template>
          <div v-else class="ct-field">
            <el-input id="container-create-ports" v-model="createForm.ports" :disabled="creating || !!createResult" type="textarea" :rows="3" spellcheck="false" placeholder="每行一条，例如：&#10;8080:80&#10;8443:443" class="ct-mono" />
          </div>
        </section>

        <!-- 分区高级配置标签卡 -->
        <section class="ct-create-tabs-card">
          <div class="ct-create-tabs-bar" role="tablist" aria-label="高级容器配置">
            <button type="button" role="tab" :aria-selected="createTab === 'volumes'" :class="{ active: createTab === 'volumes' }" @click="createTab = 'volumes'">
              目录挂载 <span v-if="serializeVolumes().length" class="ct-tab-num">{{ serializeVolumes().length }}</span>
            </button>
            <button type="button" role="tab" :aria-selected="createTab === 'env'" :class="{ active: createTab === 'env' }" @click="createTab = 'env'">
              环境变量 <span v-if="serializeEnv().length" class="ct-tab-num">{{ serializeEnv().length }}</span>
            </button>
            <button type="button" role="tab" :aria-selected="createTab === 'restart'" :class="{ active: createTab === 'restart' }" @click="createTab = 'restart'">
              重启策略
            </button>
            <button type="button" role="tab" :aria-selected="createTab === 'command'" :class="{ active: createTab === 'command' }" @click="createTab = 'command'">
              启动命令与备注
            </button>
          </div>

          <div class="ct-create-tabs-body">
            <!-- 目录挂载 -->
            <div v-show="createTab === 'volumes'" class="ct-create-pane">
              <div class="ct-pane-bar">
                <span class="ct-safety-tip">禁止挂载系统敏感目录和 Docker socket</span>
                <el-button v-if="createMode === 'structured'" size="small" type="primary" plain :disabled="creating || !!createResult" @click="addVolumeRow">+ 添加挂载</el-button>
              </div>
              <template v-if="createMode === 'structured'">
                <div v-if="volumeRows.length" class="ct-kv-table">
                  <div class="ct-kv-head ct-kv-vol"><span>宿主机目录 / 存储卷</span><span>容器目录</span><span>权限</span><span>操作</span></div>
                  <div v-for="(row, idx) in volumeRows" :key="idx" class="ct-kv-row ct-kv-vol">
                    <el-input v-model="row.source" :disabled="creating || !!createResult" placeholder="如 /srv/web" aria-label="宿主机路径" />
                    <el-input v-model="row.target" :disabled="creating || !!createResult" placeholder="如 /usr/share/nginx/html" aria-label="容器路径" />
                    <div class="ct-proto-pills" role="group" aria-label="挂载权限">
                      <button type="button" :class="{ active: row.mode === 'rw' }" :disabled="creating || !!createResult" @click="row.mode = 'rw'">读写</button>
                      <button type="button" :class="{ active: row.mode === 'ro' }" :disabled="creating || !!createResult" @click="row.mode = 'ro'">只读</button>
                    </div>
                    <button type="button" class="link-btn danger" :disabled="creating || !!createResult" @click="removeVolumeRow(idx)">移除</button>
                  </div>
                </div>
                <p v-else class="ct-kv-empty">暂未配置文件或目录挂载。</p>
              </template>
              <el-input v-else id="container-create-volumes" v-model="createForm.volumes" :disabled="creating || !!createResult" type="textarea" :rows="3" spellcheck="false" placeholder="/srv/web:/usr/share/nginx/html" class="ct-mono" />
            </div>

            <!-- 环境变量 -->
            <div v-show="createTab === 'env'" class="ct-create-pane">
              <div class="ct-pane-bar">
                <span class="ct-pane-hint">以键值对方式注入容器运行环境变量</span>
                <el-button v-if="createMode === 'structured'" size="small" type="primary" plain :disabled="creating || !!createResult" @click="addEnvRow">+ 添加变量</el-button>
              </div>
              <template v-if="createMode === 'structured'">
                <div v-if="envRows.length" class="ct-kv-table">
                  <div class="ct-kv-head ct-kv-env"><span>变量名（KEY）</span><span>变量值（VALUE）</span><span>操作</span></div>
                  <div v-for="(row, idx) in envRows" :key="idx" class="ct-kv-row ct-kv-env">
                    <el-input v-model="row.key" :disabled="creating || !!createResult" placeholder="例如 TZ" aria-label="环境变量名" />
                    <el-input v-model="row.value" :disabled="creating || !!createResult" placeholder="例如 Asia/Shanghai" aria-label="环境变量值" />
                    <button type="button" class="link-btn danger" :disabled="creating || !!createResult" @click="removeEnvRow(idx)">移除</button>
                  </div>
                </div>
                <p v-else class="ct-kv-empty">暂未配置环境变量。</p>
              </template>
              <el-input v-else id="container-create-env" v-model="createForm.env" :disabled="creating || !!createResult" type="textarea" :rows="4" spellcheck="false" placeholder="TZ=Asia/Shanghai&#10;APP_ENV=production" class="ct-mono" />
            </div>

            <!-- 重启策略（4 格卡片式单选） -->
            <div v-show="createTab === 'restart'" class="ct-create-pane">
              <div class="ct-restart-grid" role="radiogroup" aria-label="容器重启策略">
                <button
                  v-for="opt in RESTART_OPTIONS"
                  :key="opt.value"
                  type="button"
                  role="radio"
                  :aria-checked="createForm.restart === opt.value"
                  class="ct-restart-card"
                  :class="{ active: createForm.restart === opt.value }"
                  :disabled="creating || !!createResult"
                  @click="createForm.restart = opt.value"
                >
                  <div class="ct-restart-top">
                    <strong>{{ opt.label }}</strong>
                    <code>{{ opt.value }}</code>
                  </div>
                  <span>{{ opt.desc }}</span>
                </button>
              </div>
            </div>

            <!-- 启动命令与备注 -->
            <div v-show="createTab === 'command'" class="ct-create-pane">
              <div class="ct-field">
                <label class="ct-label" for="container-create-command">启动命令（可选）</label>
                <el-input id="container-create-command" v-model="createForm.command" :disabled="creating || !!createResult" type="textarea" :rows="2" maxlength="512" spellcheck="false" placeholder="留空使用镜像默认入口命令" class="ct-mono" aria-label="启动命令" />
                <p class="ct-command-warning">自定义命令可修改容器及挂载目录，请确认命令安全后再提交</p>
              </div>
              <div class="ct-field">
                <label class="ct-label" for="container-create-note">备注说明（可选）</label>
                <el-input id="container-create-note" v-model="createForm.note" :disabled="creating || !!createResult" maxlength="255" placeholder="记录容器用途或业务归属" />
              </div>
            </div>
          </div>
        </section>

        <!-- 实时命令预览条 -->
        <div class="ct-cmd-preview" aria-label="命令预览">
          <span class="ct-cmd-label">预览命令</span>
          <code>{{ dockerRunPreview }}</code>
        </div>

        <div v-if="createResult" class="ct-result" role="status"><pre>{{ createResult }}</pre></div>
      </div>
      <template #footer>
        <div class="ct-drawer-footer">
          <el-button :disabled="creating" @click="createOpen = false">取消</el-button>
          <el-button type="primary" :disabled="writeBlocked || creating" @click="createResult ? createOpen = false : submitCreate()">
            {{ creating ? '创建中…' : createResult ? '完成' : '创建容器' }}
          </el-button>
        </div>
      </template>
    </el-dialog>

    <!-- ==================== 拉取镜像 ==================== -->
    <el-dialog v-model="pullOpen" title="拉取镜像" width="min(520px, 94vw)" align-center append-to-body>
      <div class="ct-form">
        <div class="ct-field">
          <label class="ct-label"><em>*</em> 镜像</label>
          <el-input v-model="pullForm.image" maxlength="200" placeholder="例如：nginx、halohub/halo" />
        </div>
        <div class="ct-field">
          <label class="ct-label">标签</label>
          <el-input v-model="pullForm.tag" maxlength="128" placeholder="latest" />
        </div>
        <p class="ct-help">私有仓库请先在目标主机完成 docker login 认证，平台不保存仓库凭据。</p>
      </div>
      <template #footer>
        <div class="ct-drawer-footer">
          <el-button @click="pullOpen = false">取消</el-button>
          <el-button type="primary" :disabled="writeBlocked || pulling" @click="submitPull">
            {{ pulling ? '拉取中…' : '确认' }}
          </el-button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped src="./ContainerManageView.css"></style>

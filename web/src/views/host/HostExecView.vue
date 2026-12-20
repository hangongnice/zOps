<script setup lang="ts">
import { firstBy } from '@/utils/rowIndex'
import '@/styles/pages/files.css'
import '@/styles/pages/list-check.css'
import { useDelayedLoading } from '@/composables/useDelayedLoading'
import HostSetupLink from '@/components/HostSetupLink.vue'
import EmptyState from '@/components/EmptyState.vue'
import PageMark from "@/ridge/PageMark.vue"
/**
 * 文件管理：浏览与操作目标主机上的文件。
 *
 * <p>布局照文件管理器的习惯来：上方是导航（后退 / 前进 / 上一级 / 刷新 / 显示隐藏文件）
 * 与地址栏（面包屑，点一下变输入框），下方是工具栏（写操作）与列表。
 * 列表的列是「名称 / 权限 / 用户·用户组 / 大小 / 修改时间 / 操作」——
 * 权限与属主都从目标机真实读出来，不是装饰。
 *
 * <p>几个刻意的取舍：
 * <ul>
 *   <li><b>删除默认进回收站</b>，可选永久删除。手滑删了还能救回来，
 *       比「弹个确认框然后 rm -rf」可靠得多。</li>
 *   <li><b>目录大小按需计算</b>。列目录时为每个子目录递归统计会让一次浏览变成几十秒，
 *       所以文件夹那一格先显示「计算」，点了才真去 du。</li>
 *   <li><b>能不能操作由服务端判定</b>，界面不再按路径拦人：受保护路径会带
 *       {@code restricted} 标记，点下去由后端给出可读原因。</li>
 * </ul>
 */
import { computed, nextTick, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { toErrorText } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { listHosts, type Host } from '@/api/host'
import {
  addFileFavorite,
  compressHostFiles,
  deleteHostPath,
  extractHostArchive,
  getHostDirSize,
  hostDownloadStatus,
  hostDownloadUrl,
  listFileFavorites,
  listFileRemarks,
  listHostFiles,
  listTrash,
  mkdirHostPath,
  moveHostPath,
  prepareHostDownload,
  previewHostFile,
  purgeTrash,
  removeFileFavorite,
  renameHostPath,
  restoreTrash,
  saveFileRemark,
  type FileFavorite,
  type RemoteEntry,
  type TrashEntry,
} from '@/api/fileTransfer'
import { useChunkedUpload } from '@/composables/useChunkedUpload'
import { multiDownload, pickSaveFile, type SaveFileTarget } from '@/utils/multiDownload'
import { getSetting } from '@/api/setting'
import PanelPager from '@/components/panel/PanelPager.vue'
import PanelState from '@/components/panel/PanelState.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import RIcon from '@/ridge/RIcon.vue'

const hosts = ref<Host[]>([])
const route = useRoute()
const hostId = ref<number | null>(null)
const currentHost = computed(() => hosts.value.find(h => h.id === hostId.value))
const sftpEnabled = ref(false)
const capabilityLoading = ref(true)
const capabilityError = ref('')

// ---------------- 当前目录 ----------------
const currentPath = ref('/')
const pathInput = ref('/')
const entries = ref<RemoteEntry[]>([])
const listLoading = ref(false)
const listError = ref('')
const keyword = ref('')
const selectedNames = ref<string[]>([])
const page = ref(0)
const pageSize = ref(100)
const operationBusy = ref(false)
const pathEditing = ref(false)
const pathInputRef = ref<HTMLInputElement | null>(null)
/** 显示隐藏文件（以点开头的）。默认关，与文件管理器一致。 */
const showHidden = ref(false)
interface DirectoryTab { id: number; path: string; history: string[]; index: number }
const directoryTabs = ref<DirectoryTab[]>([{ id: 1, path: '/', history: ['/'], index: 0 }])
const activeTabId = ref(1)
let nextTabId = 1
let listRequest = 0
const activeTab = computed(() => directoryTabs.value.find(t => t.id === activeTabId.value)!)
const history = computed(() => activeTab.value.history)
const historyIndex = computed({ get: () => activeTab.value.index, set: value => { activeTab.value.index = value } })

function tabName(path: string) { return path === '/' ? '根目录' : path.split('/').filter(Boolean).at(-1) || '/' }
function switchTab(id: number) {
  if (id === activeTabId.value) return
  activeTabId.value = id
  keyword.value = ''
  void loadDir(activeTab.value.path, false)
}
function addDirectoryTab(path = currentPath.value) {
  const id = ++nextTabId
  directoryTabs.value.push({ id, path, history: [path], index: 0 })
  activeTabId.value = id
  keyword.value = ''
  void loadDir(path, false)
}
function closeTab(id: number) {
  if (directoryTabs.value.length === 1) return
  const index = directoryTabs.value.findIndex(t => t.id === id)
  directoryTabs.value.splice(index, 1)
  if (activeTabId.value === id) {
    activeTabId.value = directoryTabs.value[Math.min(index, directoryTabs.value.length - 1)].id
    keyword.value = ''
    void loadDir(activeTab.value.path, false)
  }
}
async function editPath() {
  pathInput.value = currentPath.value
  pathEditing.value = true
  await nextTick()
  pathInputRef.value?.focus()
  pathInputRef.value?.select()
}
function cancelPath() { pathEditing.value = false; pathInput.value = currentPath.value }

interface FileContext { hostId: number; path: string }
function captureContext(): FileContext | null {
  return hostId.value ? { hostId: hostId.value, path: currentPath.value } : null
}
async function refreshContext(context: FileContext) {
  if (hostId.value === context.hostId && currentPath.value === context.path) await loadDir(context.path, false)
}

function joinPath(dir: string, name: string): string {
  return dir === '/' ? '/' + name : dir.replace(/\/$/, '') + '/' + name
}

function parentOf(path: string): string {
  if (path === '/' || !path) return '/'
  const parts = path.replace(/\/$/, '').split('/')
  parts.pop()
  return parts.join('/') || '/'
}

const crumbs = computed(() => {
  const path = currentPath.value
  if (path === '/' || !path) return [{ label: '根目录', path: '/' }]
  const parts = path.replace(/\/$/, '').split('/').filter(Boolean)
  const out = [{ label: '根目录', path: '/' }]
  let acc = ''
  for (const p of parts) {
    acc += '/' + p
    out.push({ label: p, path: acc })
  }
  return out
})

type SortKey = 'name' | 'size' | 'mtime'
const sortKey = ref<SortKey>('name')
const ascending = ref(true)
const sortOrder = computed({
  get: () => sortKey.value + (ascending.value ? '-asc' : '-desc'),
  set: (order: string) => {
    const [key, direction] = order.split('-')
    if (key !== 'name' && key !== 'size' && key !== 'mtime') return
    sortKey.value = key
    ascending.value = direction === 'asc'
    page.value = 0
  },
})
function changeSort(key: SortKey) {
  ascending.value = sortKey.value === key ? !ascending.value : key === 'name'
  sortKey.value = key
  page.value = 0
}
function ariaSort(key: SortKey) {
  return sortKey.value === key ? (ascending.value ? 'ascending' : 'descending') : undefined
}
function entrySize(e: RemoteEntry) { return e.dir ? e.dirSize : e.size }
const sorted = computed(() =>
  [...entries.value].sort((a, b) => {
    const direction = ascending.value ? 1 : -1
    if (sortKey.value === 'name') {
      if (a.dir !== b.dir) return a.dir ? -1 : 1
      return direction * a.name.localeCompare(b.name)
    }
    const left = sortKey.value === 'size' ? entrySize(a) : a.mtime
    const right = sortKey.value === 'size' ? entrySize(b) : b.mtime
    if (left == null && right != null) return 1
    if (right == null && left != null) return -1
    if (left != null && right != null && left !== right) return (left - right) * direction
    return a.name.localeCompare(b.name)
  }),
)

const visible = computed(() => {
  let list = sorted.value
  if (!showHidden.value) {
    list = list.filter((e) => !e.name.startsWith('.'))
  }
  const k = keyword.value.trim().toLowerCase()
  if (!k) return list
  return list.filter(e => e.name.toLowerCase().includes(k) || remarkOf(e).toLowerCase().includes(k))
})

const dirCount = computed(() => visible.value.filter((e) => e.dir).length)
const fileCount = computed(() => visible.value.length - dirCount.value)

const entryIndex = computed(() => firstBy(entries.value, e => e.name))
const selectedSet = computed(() => new Set(selectedNames.value))
const selectedEntries = computed(() => {
  const names = selectedNames.value
  if (!names.length) return []
  if (names.length === 1) {
    const row = entries.value.find(e => e.name === names[0])
    return row ? [row] : []
  }
  const index = entryIndex.value
  return names.map(name => index.get(name)).filter((e): e is RemoteEntry => !!e)
})
const selectedEntry = computed(() => selectedEntries.value.length === 1 ? selectedEntries.value[0] : undefined)
const pagedEntries = computed(() => visible.value.slice(page.value * pageSize.value, (page.value + 1) * pageSize.value))
const pageSelected = computed(() => pagedEntries.value.length > 0 && pagedEntries.value.every(e => selectedSet.value.has(e.name)))
const pageIndeterminate = computed(() => !pageSelected.value && pagedEntries.value.some(e => selectedSet.value.has(e.name)))
watch([keyword, showHidden, pageSize], () => { page.value = 0; selectedNames.value = [] })
watch(() => visible.value.length, count => { page.value = Math.min(page.value, Math.max(0, Math.ceil(count / pageSize.value) - 1)) })
function toggleSelection(e: RemoteEntry) {
  selectedNames.value = selectedSet.value.has(e.name) ? selectedNames.value.filter(n => n !== e.name) : [...selectedNames.value, e.name]
}
function togglePage() {
  const names = new Set(pagedEntries.value.map(e => e.name))
  selectedNames.value = pageSelected.value ? selectedNames.value.filter(n => !names.has(n)) : [...new Set([...selectedNames.value, ...names])]
}

async function loadDir(path: string, pushHistory = true) {
  if (!hostId.value) return
  const id = hostId.value
  const tab = activeTab.value
  const request = ++listRequest
  const isCurrent = () => request === listRequest && hostId.value === id && activeTabId.value === tab.id
  listLoading.value = true
  listError.value = ''
  entries.value = []
  selectedNames.value = []
  previewOpen.value = false
  previewRequest++
  currentPath.value = path
  pathInput.value = path
  pathEditing.value = false
  currentDirSize.value = null
  currentDirSizeLoading.value = false
  page.value = 0
  try {
    const r = await listHostFiles(id, path)
    if (!isCurrent()) return
    if (r.code !== 0) throw new Error(r.message || '读取目录失败')
    entries.value = r.data || []
    tab.path = path
    if (pushHistory && tab.history[tab.index] !== path) {
      tab.history = [...tab.history.slice(0, tab.index + 1), path]
      tab.index = tab.history.length - 1
    }
    void loadRemarks()
    ensureFavorites()
  } catch (e) {
    if (isCurrent()) listError.value = toErrorText(e, '读取目录失败')
  } finally {
    if (isCurrent()) listLoading.value = false
  }
}

function openDir(e: RemoteEntry) {
  if (!e.dir) return
  void loadDir(joinPath(currentPath.value, e.name))
}

function goUp() {
  void loadDir(parentOf(currentPath.value))
}

function goBack() {
  if (historyIndex.value <= 0) return
  historyIndex.value -= 1
  const p = history.value[historyIndex.value]
  pathInput.value = p
  void loadDir(p, false)
}

function goForward() {
  if (historyIndex.value >= history.value.length - 1) return
  historyIndex.value += 1
  const p = history.value[historyIndex.value]
  pathInput.value = p
  void loadDir(p, false)
}

function goRoot() {
  void loadDir('/')
}

function goPath() {
  const p = pathInput.value.trim()
  if (!p) return
  void loadDir((p.startsWith('/') ? p : '/' + p).replace(/\/+$/, '') || '/')
}

function refresh() {
  void loadDir(currentPath.value, false)
}

function selectRow(e: RemoteEntry) {
  selectedNames.value = [e.name]
}
// ---------------- 目录大小 ----------------
/**
 * 算一个目录的总大小。
 *
 * <p>结果写回条目本身（{@code dirSize}），翻了页再回来还在 ——
 * 重新扫一遍大目录要几十秒，没必要让用户为同一个答案等两次。
 */
async function computeSize(e: RemoteEntry) {
  const context = captureContext()
  if (!context || !e.dir || e.sizeLoading) return
  const request = listRequest
  e.sizeLoading = true
  try {
    const r = await getHostDirSize(context.hostId, joinPath(context.path, e.name))
    if (request !== listRequest) return
    if (r.code !== 0) {
      ElMessage.error(r.message || '统计失败')
      return
    }
    if (r.data.failed || r.data.bytes < 0) {
      ElMessage.warning(r.data.message || '目录统计未完成，请检查访问权限和目录状态')
      return
    }
    e.dirSize = r.data.bytes
  } catch (err) {
    if (request === listRequest) ElMessage.error(toErrorText(err, '统计失败'))
  } finally {
    e.sizeLoading = false
  }
}

/** 当前目录的总大小（底部统计条用）。 */
const currentDirSize = ref<number | null>(null)
const currentDirSizeLoading = ref(false)
const directorySizeLabel = computed(() => {
  if (currentDirSizeLoading.value) return '统计中…'
  if (currentDirSize.value !== null) return fmtSize(currentDirSize.value)
  return '计算'
})

async function computeCurrentDirSize() {
  const context = captureContext()
  if (!context || currentDirSizeLoading.value) return
  const request = listRequest
  currentDirSizeLoading.value = true
  currentDirSize.value = null
  try {
    const r = await getHostDirSize(context.hostId, context.path)
    if (request !== listRequest) return
    if (r.code !== 0) ElMessage.error(r.message || '目录统计失败')
    else if (!r.data.failed && r.data.bytes >= 0) currentDirSize.value = r.data.bytes
    else ElMessage.warning(r.data.message || '目录统计未完成，请检查访问权限和目录状态')
  } catch (err) {
    if (request === listRequest) ElMessage.error(toErrorText(err, '统计失败'))
  } finally {
    if (request === listRequest) currentDirSizeLoading.value = false
  }
}

// ---------------- 上传 ----------------
const fileInputRef = ref<HTMLInputElement | null>(null)
const uploadFileRef = ref<File | null>(null)
const uploading = ref(false)

function onFilePick(e: Event) {
  const input = e.target as HTMLInputElement
  uploadFileRef.value = input.files?.[0] || null
  // 清空 value，选同一个文件也能再次触发 change
  input.value = ''
  if (uploadFileRef.value) void doUpload()
}

const uploader = useChunkedUpload({ purpose: 'FILE_TRANSFER', maxBytes: 10 * 1024 ** 3 })
const uploadProgress = ref(0)
watch(uploader.progress, (v) => {
  uploadProgress.value = v
})

function pickFile() {
  fileInputRef.value?.click()
}

async function doUpload() {
  if (!hostId.value) {
    ElMessage.warning('请先选择主机')
    return
  }
  if (!uploadFileRef.value) {
    ElMessage.warning('请先选择本地文件')
    return
  }
  const name = uploadFileRef.value.name
  const target = joinPath(currentPath.value, name)
  uploading.value = true
  try {
    // 分片先落应用服务器临时区，complete 时再流式送到目标主机；中断可续传
    const done = await uploader.start(uploadFileRef.value, {
      targetHostId: hostId.value,
      remotePath: target,
    })
    if (done?.path) {
      ElMessage.success(`已上传到 ${done.path}`)
      await loadDir(currentPath.value, false)
    } else {
      ElMessage.error('上传未完成')
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '上传中断，重新选择同一文件可续传'))
  } finally {
    uploading.value = false
    uploadFileRef.value = null
    if (fileInputRef.value) fileInputRef.value.value = ''
  }
}

// ---------------- 新建 / 重命名 ----------------
const NAME_RULE = /^[^/\\]{1,120}$/

async function createFolder() {
  const context = captureContext()
  if (!context || fileBusy.value) return
  operationBusy.value = true
  try {
    const { value } = await ElMessageBox.prompt('请输入新目录名称', '新建文件夹', {
      confirmButtonText: '创建', cancelButtonText: '取消', inputPattern: NAME_RULE,
      inputErrorMessage: '名字不能为空，且不能包含斜杠',
    })
    const name = String(value || '').trim()
    if (!name) return
    const r = await mkdirHostPath(context.hostId, joinPath(context.path, name))
    if (r.code !== 0) throw new Error(r.message || '新建失败')
    ElMessage.success('已创建 ' + name)
    await refreshContext(context)
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(toErrorText(e, '新建失败'))
  } finally { operationBusy.value = false }
}

async function renameEntry(e: RemoteEntry) {
  const context = captureContext()
  if (!context || fileBusy.value) return
  operationBusy.value = true
  try {
    const { value } = await ElMessageBox.prompt('请输入新名称', '重命名', {
      confirmButtonText: '保存', cancelButtonText: '取消', inputValue: e.name,
      inputPattern: NAME_RULE, inputErrorMessage: '名字不能为空，且不能包含斜杠',
    })
    const name = String(value || '').trim()
    if (!name || name === e.name) return
    const r = await renameHostPath(context.hostId, joinPath(context.path, e.name), joinPath(context.path, name))
    if (r.code !== 0) throw new Error(r.message || '重命名失败')
    ElMessage.success('已重命名')
    await refreshContext(context)
  } catch (err) {
    if (err !== 'cancel' && err !== 'close') ElMessage.error(toErrorText(err, '重命名失败'))
  } finally { operationBusy.value = false }
}

// ---------------- 移动 / 复制 ----------------
interface TransferPlan {
  source: FileContext
  items: Pick<RemoteEntry, 'name' | 'dir'>[]
  copy: boolean
  errors: string[]
}
const transfer = ref<TransferPlan | null>(null)
function stageTransfer(items: RemoteEntry | RemoteEntry[], copy: boolean) {
  const source = captureContext()
  const targets = Array.isArray(items) ? items : [items]
  if (!source || !targets.length || fileBusy.value) return
  transfer.value = { source, items: targets.map(({ name, dir }) => ({ name, dir })), copy, errors: [] }
}
const destinationBlock = computed(() => {
  const plan = transfer.value
  if (!plan || plan.source.hostId !== hostId.value) return '请选择原主机上的目标目录'
  const target = currentPath.value
  if (target === plan.source.path) return '请选择另一个目录'
  if (plan.items.some(e => {
    const source = joinPath(plan.source.path, e.name)
    return e.dir && (target === source || target.startsWith(source + '/'))
  })) return '不能放入选中目录自身或其子目录'
  return ''
})
async function pasteHere() {
  const plan = transfer.value
  const target = captureContext()
  if (!plan || !target || fileBusy.value || listError.value || destinationBlock.value) return
  operationBusy.value = true
  const verb = plan.copy ? '复制' : '移动'
  const failed: TransferPlan['items'] = []
  plan.errors = []
  try {
    for (const item of plan.items) {
      if (transfer.value !== plan) return
      try {
        const response = await moveHostPath(target.hostId, joinPath(plan.source.path, item.name), joinPath(target.path, item.name), { copy: plan.copy })
        if (response.code !== 0) throw new Error(response.message || verb + '失败')
      } catch (error) {
        failed.push(item)
        plan.errors.push(item.name + ' · ' + toErrorText(error, verb + '失败'))
      }
    }
    if (transfer.value !== plan) return
    if (failed.length) {
      ElMessage.warning(`已${verb} ${plan.items.length - failed.length} 项，${failed.length} 项失败`)
      plan.items = failed
    } else {
      ElMessage.success(`已${verb} ${plan.items.length} 项到 ${target.path}`)
      transfer.value = null
    }
    if (!plan.copy && currentPath.value === plan.source.path) await refreshContext(plan.source)
    else await refreshContext(target)
  } finally { operationBusy.value = false }
}

// ---------------- 预览 ----------------
const previewOpen = ref(false)
const previewLoading = ref(false)
const previewTitle = ref('')
const previewedEntry = ref<RemoteEntry | null>(null)
const previewPanel = ref<HTMLElement | null>(null)
let previewTrigger: HTMLElement | null = null
const previewText = ref('')
const previewNote = ref('')
let previewRequest = 0

async function previewEntry(e: RemoteEntry) {
  if (!hostId.value) return
  const request = ++previewRequest
  const id = hostId.value
  const path = joinPath(currentPath.value, e.name)
  const current = () => request === previewRequest && id === hostId.value && previewOpen.value
  previewTitle.value = path
  previewedEntry.value = e
  previewTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : null
  previewText.value = ''
  previewNote.value = ''
  previewOpen.value = true
  previewLoading.value = !e.dir
  void nextTick(() => {
    if (!current() || !previewPanel.value) return
    previewPanel.value.focus({ preventScroll: true })
    if (previewPanel.value.getBoundingClientRect().top >= window.innerHeight * 0.7) previewPanel.value.scrollIntoView({ block: 'start' })
  })
  if (e.dir) return
  try {
    const r = await previewHostFile(id, path)
    if (!current()) return
    if (r.code !== 0) {
      previewNote.value = r.message || '读取失败'
      return
    }
    if (r.data.binary) {
      previewNote.value = `这是二进制文件（${fmtSize(r.data.bytes)}），不支持预览，请下载后查看。`
      return
    }
    previewText.value = r.data.text
    if (r.data.truncated) {
      previewNote.value = `文件较大，只显示前 ${fmtSize(r.data.bytes)}。`
    }
  } catch (err) {
    if (current()) previewNote.value = toErrorText(err, '读取失败')
  } finally {
    if (current()) previewLoading.value = false
  }
}

function closePreview() {
  previewOpen.value = false
  previewRequest++
  if (previewTrigger?.isConnected) previewTrigger.focus({ preventScroll: true })
}

// ---------------- 删除 ----------------
async function deleteEntry(items: RemoteEntry | RemoteEntry[], permanent = false) {
  const context = captureContext()
  const targets = Array.isArray(items) ? [...items] : [items]
  if (!context || !targets.length || fileBusy.value) return
  operationBusy.value = true
  try {
    const target = targets.length === 1 ? joinPath(context.path, targets[0].name) : `${targets.length} 个选中项`
    await ElMessageBox.confirm(
      permanent ? `将永久删除 ${target}，不可恢复。` : `将把 ${target} 移入回收站，可以还原。`,
      permanent ? '永久删除' : '删除',
      { confirmButtonText: permanent ? '永久删除' : '移入回收站', cancelButtonText: '取消', type: 'warning' },
    )
    let done = 0
    const failed: string[] = []
    for (const e of targets) {
      try {
        const r = await deleteHostPath(context.hostId, joinPath(context.path, e.name), permanent)
        if (r.code !== 0) throw new Error(r.message || '删除失败')
        done++
      } catch (err) { failed.push(`${e.name}（${toErrorText(err, '删除失败')}）`) }
    }
    if (failed.length) ElMessage.warning(`已处理 ${done} 项；失败：${failed.join('、')}`)
    else ElMessage.success(permanent ? `已永久删除 ${done} 项` : `已将 ${done} 项移入回收站`)
    await refreshContext(context)
  } catch (err) {
    if (err !== 'cancel' && err !== 'close') ElMessage.error(toErrorText(err, '删除失败'))
  } finally { operationBusy.value = false }
}

// ---------------- 下载 ----------------
const downloading = ref(false)
const downloadProgress = ref(0)
let activeDownload: AbortController | null = null

function leaveDownload() {
  activeDownload?.abort()
  activeDownload = null
  downloading.value = false
}

async function doDownload(e: RemoteEntry) {
  if (!hostId.value || e.dir || downloading.value) return
  // 先取句柄：轮询等异步之后浏览器已失去用户激活，再开保存窗口会被拒绝
  const context = { hostId: hostId.value, path: joinPath(currentPath.value, e.name), name: e.name }
  const controller = new AbortController()
  activeDownload = controller
  downloading.value = true
  downloadProgress.value = 0
  try {
    let handle: SaveFileTarget | null
    try {
      handle = await pickSaveFile(context.name)
    } catch (err) {
      // 用户关掉保存窗口 / 取消：不发起准备
      if ((err as { name?: string })?.name !== 'AbortError') ElMessage.error(toErrorText(err, '下载失败'))
      return
    }
    if (controller.signal.aborted) return
    const r = await prepareHostDownload(context.hostId, context.path)
    if (controller.signal.aborted) return
    if (r.code !== 0) {
      ElMessage.error(r.message || '下载失败')
      return
    }
    const id = r.data.downloadId
    let status = r.data.status
    let size = r.data.size
    let error: string | null = null
    // 远端到缓存是后台任务：轮询直到 READY，最长等 1 小时（与后端超时一致）
    for (let i = 0; i < 7200 && status === 'PREPARING'; i++) {
      await new Promise((resolve) => setTimeout(resolve, 500))
      if (controller.signal.aborted) return
      const s = await hostDownloadStatus(id, controller.signal)
      if (controller.signal.aborted) return
      if (s.code !== 0) {
        throw new Error(s.message)
      }
      status = s.data.status
      size = s.data.size
      error = s.data.error
    }
    if (status !== 'READY') {
      ElMessage.error(error || '下载准备失败')
      return
    }
    await multiDownload({
      url: hostDownloadUrl(id),
      fileName: context.name,
      size,
      handle,
      signal: controller.signal,
      onProgress: (done) => {
        if (controller.signal.aborted) return
        downloadProgress.value = size > 0 ? Math.min(99, Math.round((done / size) * 100)) : 0
      },
    })
    if (controller.signal.aborted) return
    downloadProgress.value = 100
    ElMessage.success('已开始下载 ' + context.name)
  } catch (err) {
    if (!controller.signal.aborted) ElMessage.error(toErrorText(err, '下载失败'))
  } finally {
    if (activeDownload === controller) {
      activeDownload = null
      downloading.value = false
    }
  }
}

// ---------------- 压缩 / 解压 ----------------
const compressOpen = ref(false)
const compressFormat = ref<'tar.gz' | 'zip'>('tar.gz')
const compressOutput = ref('')
const compressing = ref(false)

const extractOpen = ref(false)
const extractTarget = ref('')
const extracting = ref(false)

const fileBusy = computed(() => listLoading.value || operationBusy.value || uploading.value || downloading.value || compressing.value || extracting.value)
const compressContext = ref<(FileContext & { sources: string[] }) | null>(null)
const extractContext = ref<(FileContext & { archive: string }) | null>(null)

function openCompress() {
  const context = captureContext()
  if (!context || !selectedEntries.value.length || fileBusy.value) return
  compressContext.value = { ...context, sources: selectedEntries.value.map(e => joinPath(context.path, e.name)) }
  compressOutput.value = joinPath(context.path, 'archive.' + (compressFormat.value === 'zip' ? 'zip' : 'tar.gz'))
  compressOpen.value = true
}

async function doCompress() {
  const context = compressContext.value
  if (!context || compressing.value || operationBusy.value) return
  const out = compressOutput.value.trim()
  if (!out) { ElMessage.warning('请填写压缩包保存路径'); return }
  compressing.value = true
  try {
    const r = await compressHostFiles(context.hostId, compressFormat.value, out, context.sources)
    if (r.code !== 0) throw new Error(r.message || '压缩失败')
    ElMessage.success('已压缩至 ' + r.data.path)
    compressOpen.value = false
    await refreshContext(context)
  } catch (err) { ElMessage.error(toErrorText(err, '压缩失败')) }
  finally { compressing.value = false }
}

const ARCHIVE = /\.(zip|tar|tar\.gz|tgz)$/i
const selectedArchive = computed(() => !!selectedEntry.value && !selectedEntry.value.dir && ARCHIVE.test(selectedEntry.value.name))
function openExtract() {
  const context = captureContext()
  const e = selectedEntry.value
  if (!context || !e || e.dir || fileBusy.value) return
  if (!ARCHIVE.test(e.name)) { ElMessage.warning('只支持 .zip / .tar / .tar.gz / .tgz 格式'); return }
  extractContext.value = { ...context, archive: joinPath(context.path, e.name) }
  extractTarget.value = context.path.endsWith('/') ? context.path : context.path + '/'
  extractOpen.value = true
}
async function doExtract() {
  const context = extractContext.value
  if (!context || extracting.value || operationBusy.value) return
  const target = extractTarget.value.trim()
  if (!target) { ElMessage.warning('请填写解压目标目录'); return }
  extracting.value = true
  try {
    await ElMessageBox.confirm(`将把 ${context.archive} 解压到 ${target}。同名文件会阻止解压，不会被覆盖。`, '确认解压',
      { confirmButtonText: '开始解压', cancelButtonText: '取消', type: 'warning' })
    const r = await extractHostArchive(context.hostId, context.archive, target)
    if (r.code !== 0) throw new Error(r.message || '解压失败')
    ElMessage.success('已解压至 ' + r.data.target)
    extractOpen.value = false
    await refreshContext(context)
  } catch (err) { if (err !== 'cancel' && err !== 'close') ElMessage.error(toErrorText(err, '解压失败')) }
  finally { extracting.value = false }
}

function rowCommand(command: string, e: RemoteEntry) {
  if (command === 'new-tab') addDirectoryTab(joinPath(currentPath.value, e.name))
  else if (command === 'copy') stageTransfer(e, true)
  else if (command === 'move') stageTransfer(e, false)
  else if (command === 'inspect') void previewEntry(e)
  else if (command === 'rename') void renameEntry(e)
  else if (command === 'delete') void deleteEntry(e)
  else if (command === 'download') void doDownload(e)
  else if (command === 'remark') void editRemark(e)
}

// ---------------- 备注 ----------------
/**
 * 备注只存在平台侧，不碰目标机：目录每次加载后整表取一遍（按主机共享），
 * 编辑时只改本地这一份，不用再读目录。
 */
const remarks = ref<Record<string, string>>({})

/** /proc、/sys、/dev、/run 是内核与设备视图，写备注没有意义，后端也会拒。 */
const REMARK_BLOCKED = /^\/(proc|sys|dev|run)(\/|$)/

function remarkPath(e: RemoteEntry): string {
  return joinPath(currentPath.value, e.name)
}

function remarkEditable(e: RemoteEntry): boolean {
  return !REMARK_BLOCKED.test(remarkPath(e))
}

function remarkOf(e: RemoteEntry): string {
  return remarks.value[remarkPath(e)] || ''
}

async function loadRemarks() {
  if (!hostId.value) return
  const id = hostId.value
  try {
    const r = await listFileRemarks(id)
    // 切主机后旧响应不能盖掉新主机的备注
    if (hostId.value !== id) return
    if (r.code === 0) remarks.value = r.data || {}
  } catch {
    // 备注只是辅助标签，读不到不影响浏览
  }
}

const remarkOpen = ref(false)
const remarkTarget = ref('')
const remarkDraft = ref('')
const remarkSaving = ref(false)

function editRemark(e: RemoteEntry) {
  if (!remarkEditable(e)) return
  remarkTarget.value = remarkPath(e)
  remarkDraft.value = remarkOf(e)
  remarkOpen.value = true
}

async function submitRemark() {
  if (!hostId.value || !remarkTarget.value || remarkSaving.value) return
  const path = remarkTarget.value
  const id = hostId.value
  const text = remarkDraft.value.trim().slice(0, 255)
  remarkSaving.value = true
  try {
    const r = await saveFileRemark(id, path, text)
    if (id !== hostId.value) return
    if (r.code !== 0) {
      ElMessage.error(r.message || '保存备注失败')
      return
    }
    const next = { ...remarks.value }
    if (text) next[path] = text
    else delete next[path]
    remarks.value = next
    remarkOpen.value = false
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存备注失败'))
  } finally {
    remarkSaving.value = false
  }
}

// ---------------- 收藏夹 ----------------
const favoriteOpen = ref(false)
const favorites = ref<FileFavorite[]>([])
const favoritesLoading = ref(false)
const delayedFavoritesLoading = useDelayedLoading(favoritesLoading)
const favoritesError = ref('')
/** 已按哪台主机取过收藏；切主机后要重取，星标状态才对 */
const favoritesHostId = ref<number | null>(null)

const currentFavorite = computed(() =>
  favorites.value.find((f) => f.path === currentPath.value),
)

async function loadFavorites() {
  if (!hostId.value) return
  const id = hostId.value
  favoritesLoading.value = true
  favoritesError.value = ''
  try {
    const r = await listFileFavorites(id)
    if (hostId.value !== id) return
    if (r.code === 0) {
      favorites.value = r.data || []
      favoritesHostId.value = id
    } else {
      favoritesError.value = r.message || '读取收藏夹失败'
    }
  } catch (e) {
    if (hostId.value === id) favoritesError.value = toErrorText(e, '读取收藏夹失败')
  } finally {
    if (hostId.value === id) favoritesLoading.value = false
  }
}

/** 每台主机只取一次；弹窗里的「刷新」和收藏/取消后再取。 */
function ensureFavorites() {
  if (hostId.value && favoritesHostId.value !== hostId.value) void loadFavorites()
}

function openFavorites() {
  favoriteOpen.value = true
  void loadFavorites()
}

async function toggleFavorite() {
  if (!hostId.value) return
  const current = currentFavorite.value
  try {
    if (current) {
      const r = await removeFileFavorite(current.id)
      if (r.code !== 0) {
        ElMessage.error(r.message || '取消收藏失败')
        return
      }
      favorites.value = favorites.value.filter((f) => f.id !== current.id)
      ElMessage.success('已取消收藏')
    } else {
      const r = await addFileFavorite(hostId.value, currentPath.value)
      if (r.code !== 0) {
        ElMessage.error(r.message || '收藏失败')
        return
      }
      await loadFavorites()
      ElMessage.success('已收藏')
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '收藏操作失败'))
  }
}

async function openFavorite(f: FileFavorite) {
  favoriteOpen.value = false
  await loadDir(f.path)
}

async function removeFavorite(f: FileFavorite) {
  try {
    const r = await removeFileFavorite(f.id)
    if (r.code !== 0) {
      ElMessage.error(r.message || '取消收藏失败')
      return
    }
    favorites.value = favorites.value.filter((x) => x.id !== f.id)
  } catch (e) {
    ElMessage.error(toErrorText(e, '取消收藏失败'))
  }
}

/** 收藏时间后端给的是 LocalDateTime 字符串（2026-11-13T10:15:30）。 */
function fmtIso(value: string | null): string {
  if (!value) return '—'
  return value.replace('T', ' ').slice(0, 16)
}

// ---------------- 回收站 ----------------
const trashOpen = ref(false)
const trashLoading = ref(false)
const delayedTrashLoading = useDelayedLoading(trashLoading)
const trashItems = ref<TrashEntry[]>([])
const trashError = ref('')

async function openTrash() {
  trashOpen.value = true
  await loadTrash()
}

async function loadTrash() {
  if (!hostId.value) return
  const id = hostId.value
  trashLoading.value = true
  trashError.value = ''
  try {
    const r = await listTrash(id)
    if (hostId.value !== id) return
    if (r.code === 0) {
      trashItems.value = r.data || []
    } else {
      trashError.value = r.message || '读取回收站失败'
    }
  } catch (e) {
    if (hostId.value === id) trashError.value = toErrorText(e, '读取回收站失败')
  } finally {
    if (hostId.value === id) trashLoading.value = false
  }
}

async function doRestore(t: TrashEntry) {
  if (!hostId.value) return
  try {
    const r = await restoreTrash(hostId.value, t.token)
    if (r.code !== 0) {
      ElMessage.error(r.message || '还原失败')
      return
    }
    ElMessage.success('已还原到 ' + r.data.restored)
    await loadTrash()
    await loadDir(currentPath.value, false)
  } catch (e) {
    ElMessage.error(toErrorText(e, '还原失败'))
  }
}

async function doPurge(t: TrashEntry) {
  if (!hostId.value) return
  const id = hostId.value
  try {
    await ElMessageBox.confirm(
      `将永久删除回收站里的 ${t.name}，不可恢复。`,
      '永久删除',
      { confirmButtonText: '永久删除', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  try {
    if (hostId.value !== id) return
    const r = await purgeTrash(id, t.token)
    if (r.code !== 0) {
      ElMessage.error(r.message || '删除失败')
      return
    }
    ElMessage.success('已永久删除')
    await loadTrash()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  }
}

async function clearTrash() {
  if (!hostId.value) return
  const id = hostId.value
  try {
    await ElMessageBox.confirm(
      '将永久删除回收站里的全部内容，不可恢复。',
      '清空回收站',
      { confirmButtonText: '清空', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  try {
    if (hostId.value !== id) return
    const r = await purgeTrash(id)
    if (r.code !== 0) {
      ElMessage.error(r.message || '清空失败')
      return
    }
    ElMessage.success('回收站已清空')
    await loadTrash()
  } catch (e) {
    ElMessage.error(toErrorText(e, '清空失败'))
  }
}

// ---------------- 格式化 ----------------
function fmtSize(n: number): string {
  if (!n) return '0 B'
  if (n < 1024) return `${n} B`
  if (n < 1024 ** 2) return `${(n / 1024).toFixed(1)} KB`
  if (n < 1024 ** 3) return `${(n / 1024 ** 2).toFixed(1)} MB`
  return `${(n / 1024 ** 3).toFixed(1)} GB`
}

function fmtTime(ms: number): string {
  if (!ms) return '—'
  const d = new Date(ms * 1000)
  if (Number.isNaN(d.getTime())) return '—'
  const p = (v: number) => String(v).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

/** 属主那一列：有名字就「名字 (uid) / 组名 (gid)」，没有就退成纯数字。 */
function ownerText(e: RemoteEntry): string {
  const uid = e.uid ?? -1
  const gid = e.gid ?? -1
  const user = e.user || String(uid)
  const group = e.group || String(gid)
  return `${user} (${uid}) / ${group} (${gid})`
}

// ---------------- 初始化 ----------------
async function loadHosts() {
  const resp = await listHosts()
  if (resp.code !== 0) throw new Error(resp.message || '主机列表加载失败')
  hosts.value = resp.data
  if (route?.query.id != null) {
    selectLinkedHost(route.query.id)
  } else if (hosts.value.length > 0 && hostId.value == null) {
    hostId.value = hosts.value[0].id
  }
}

function selectLinkedHost(value: unknown) {
  const id = typeof value === 'string' ? Number(value) : NaN
  hostId.value = hosts.value.find(h => h.id === id)?.id ?? null
  if (hostId.value == null) {
    listRequest++
    listLoading.value = false
    entries.value = []
    selectedNames.value = []
    listError.value = '所选主机不可用，请重新选择主机'
  }
}
watch(() => route?.query.id, value => {
  if (value != null && sftpEnabled.value && !capabilityLoading.value) selectLinkedHost(value)
})

watch(hostId, () => {
  transfer.value = null
  trashOpen.value = false
  trashLoading.value = false
  trashItems.value = []
  remarkOpen.value = false
  favoriteOpen.value = false
  compressOpen.value = false
  extractOpen.value = false
  previewRequest++
  previewOpen.value = false
  remarks.value = {}
  favorites.value = []
  favoritesHostId.value = null
  favoritesError.value = ''
  if (sftpEnabled.value && !capabilityLoading.value) {
    const id = ++nextTabId
    directoryTabs.value = [{ id, path: '/', history: ['/'], index: 0 }]
    activeTabId.value = id
    keyword.value = ''
    void loadDir('/', false)
  }
})

async function initializeFiles() {
  capabilityLoading.value = true
  capabilityError.value = ''
  try {
    const r = await getSetting()
    if (r.code !== 0) throw new Error(r.message || '无法读取文件管理配置')
    sftpEnabled.value = r.data?.fortressSftp === true
    if (sftpEnabled.value) {
      await loadHosts()
      if (hostId.value) await loadDir('/')
    }
  } catch (error) {
    capabilityError.value = toErrorText(error, '文件管理加载失败')
  } finally {
    capabilityLoading.value = false
  }
}
onMounted(() => { void initializeFiles() })
onDeactivated(leaveDownload)
onBeforeUnmount(() => { listRequest++; previewRequest++; leaveDownload() })
</script>

<template>
  <div class="sk-page fm-page">
    <header class="rz-file-top file-heading">
      <div class="file-location">
        <h1 class="rz-section-title"><PageMark/>文件管理</h1>
        <HostSelect v-if="sftpEnabled && hosts.length && !capabilityLoading && !capabilityError"
          v-model="hostId" :hosts="hosts" class="fm-host" placeholder="选择主机" aria-label="选择主机"
          :disabled="uploading || operationBusy" show-host-ip />
      </div>
      <div class="fm-header-actions" v-if="sftpEnabled && hosts.length && !capabilityLoading && !capabilityError">
        <input ref="fileInputRef" type="file" hidden @change="onFilePick" />
        <button class="sk-btn" :disabled="fileBusy || !hostId || !!listError" @click="createFolder">
          <RIcon name="folder-plus" :size="16" />新建文件夹
        </button>
        <button class="sk-btn sk-btn-primary" :disabled="fileBusy || !hostId || !!listError" @click="pickFile">
          <RIcon name="upload" :size="16" />上传文件
        </button>
      </div>
      <div v-else class="rz-actions">
        <RouterLink class="rz-btn" :to="{ name:'versions', query:hostId ? {hostId:String(hostId)} : {} }" >文件版本</RouterLink>
        <RouterLink class="rz-btn" to="/file-share">文件共享</RouterLink>
        <RouterLink class="rz-btn" to="/terminal">终端</RouterLink>
      </div>
    </header>
    <div class="sk-body fm-body">
      <PanelState v-if="capabilityLoading" kind="loading" title="正在加载文件管理…" />

      <PanelState
        v-else-if="capabilityError"
        kind="error"
        title="文件管理加载失败"
        :message="capabilityError"
        @retry="initializeFiles"
      />

      <PanelState
        v-else-if="!sftpEnabled"
        kind="info"
        title="文件管理未开启"
        message="请联系平台管理员开启文件管理。"
      />

      <div v-else-if="!hosts.length" class="fm-empty">
        <EmptyState icon="server" title="暂无可管理的主机" sub="接入主机后，可浏览目录、编辑文件和传输文件。"><HostSetupLink /></EmptyState>
      </div>
      <template v-else>
        <div class="fm-workspace">
          <aside class="fm-places" aria-label="文件位置">
            <div class="fm-host-card"><RIcon name="server" :size="20" /><div><b>{{ currentHost?.name || '选择主机' }}</b>
              <span v-if="currentHost" :title="(currentHost.username ? currentHost.username + '@' : '') + currentHost.host">{{ currentHost.username ? currentHost.username + '@' : '' }}{{ currentHost.host }}</span></div></div>
            <div class="fm-place-group">
              <h2>位置</h2>
              <button :aria-current="currentPath === '/' ? 'location' : undefined" @click="goRoot"><RIcon name="house" :size="16" />根目录</button>
              <button :disabled="!hostId" @click="openTrash"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 10v7m4-7v7"/></svg>回收站</button>
              <RouterLink :to="{ name:'versions', query:hostId ? {hostId:String(hostId)} : {} }" ><RIcon name="history" :size="16" />文件版本</RouterLink>
              <RouterLink to="/file-share"><RIcon name="files" :size="16" />文件共享</RouterLink>
              <RouterLink v-if="hostId" :to="{ name: 'terminal', query: { host: hostId } }"><RIcon name="square-terminal" :size="16" />终端</RouterLink>
            </div>
            <div class="fm-place-group fm-favorite-links">
              <div class="fm-place-title"><h2>收藏目录</h2><button class="link-btn" :disabled="!hostId" @click="openFavorites" aria-label="管理收藏夹">收藏夹</button></div>
              <p v-if="favoritesError" role="alert">{{ favoritesError }} <button class="link-btn" @click="loadFavorites">重试</button></p>
              <p v-else-if="!favorites.length">{{ favoritesLoading ? '读取中…' : '点击路径栏的星标收藏常用目录' }}</p>
              <button v-for="f in favorites" :key="f.id" class="fm-favorite" :title="f.path" :aria-current="currentPath === f.path ? 'location' : undefined" @click="openFavorite(f)">{{ f.path }}</button>
            </div>
          </aside>
          <section class="fm-list-panel" aria-label="文件列表">
          <div class="fm-tabs" role="group" aria-label="目录标签">
            <div v-for="tab in directoryTabs" :key="tab.id" class="fm-tab" :class="{ active: activeTabId === tab.id }">
              <button type="button" :aria-pressed="activeTabId === tab.id" :title="tab.path" @click="switchTab(tab.id)"><RIcon name="folder" :size="15" /><span>{{ tabName(tab.path) }}</span></button>
              <button v-if="directoryTabs.length > 1" class="fm-tab-close" :aria-label="'关闭目录标签 ' + tabName(tab.path)" @click="closeTab(tab.id)">×</button>
            </div>
            <button class="fm-tab-add" aria-label="新建目录标签" title="新建目录标签" @click="addDirectoryTab()"><RIcon name="plus" :size="17" /></button>
          </div>

        <div class="fm-navigation">
          <div class="fm-nav">
            <button class="fm-icon" aria-label="后退" title="后退" :disabled="historyIndex <= 0" @click="goBack"><svg viewBox="0 0 24 24"><path d="m14 7-5 5 5 5M9 12h11" /></svg></button>
            <button class="fm-icon" aria-label="前进" title="前进" :disabled="historyIndex >= history.length - 1" @click="goForward"><svg viewBox="0 0 24 24"><path d="m10 7 5 5-5 5M4 12h11" /></svg></button>
            <button class="fm-icon" aria-label="上一级" title="上一级" :disabled="currentPath === '/'" @click="goUp"><svg viewBox="0 0 24 24"><path d="m7 10 5-5 5 5M12 5v15" /></svg></button>
            <button class="fm-icon" aria-label="刷新" title="刷新" :disabled="listLoading" @click="refresh"><svg viewBox="0 0 24 24"><path d="M20 10a8 8 0 0 0-14-4L3 9m0-5v5h5M4 14a8 8 0 0 0 14 4l3-3m0 5v-5h-5" /></svg></button>
            <button class="fm-icon" :class="{ 'is-on': showHidden }" :aria-label="showHidden ? '不显示隐藏文件' : '显示隐藏文件'" :title="showHidden ? '不显示隐藏文件' : '显示隐藏文件'" :aria-pressed="showHidden" @click="showHidden = !showHidden"><svg viewBox="0 0 24 24"><path d="M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12Z" /><circle cx="12" cy="12" r="3" /></svg></button>
          </div>
          <div class="fm-address" @click="editPath">
            <button class="fm-home" aria-label="根目录" title="根目录" @click.stop="goRoot"><svg viewBox="0 0 24 24" fill="currentColor"><path d="m3 10 9-8 9 8v11h-7v-7h-4v7H3Z" /></svg></button>
            <input v-if="pathEditing" ref="pathInputRef" v-model="pathInput" class="fm-path" aria-label="路径" @click.stop @keydown.enter.stop.prevent="goPath" @keydown.esc.stop="cancelPath" @blur="cancelPath" />
            <div v-else class="fm-crumbs">
              <template v-for="(c, i) in crumbs" :key="c.path">
                <span v-if="i > 1" class="fm-sep">/</span>
                <button class="fm-crumb" :class="{ last: i === crumbs.length - 1 }" @click.stop="loadDir(c.path)">{{ i ? c.label : '/' }}</button>
              </template>
            </div>
            <button v-if="!pathEditing" class="fm-home" aria-label="编辑路径" title="编辑路径" @click.stop="editPath"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5"><path d="m5 16 11-11 3 3-11 11-4 1z"/></svg></button>
            <button class="fm-star" :class="{ 'is-on': !!currentFavorite }" :aria-label="currentFavorite ? '取消收藏当前目录' : '收藏当前目录'" :title="currentFavorite ? '取消收藏当前目录' : '收藏当前目录'" :disabled="!hostId" @click.stop="toggleFavorite"><svg viewBox="0 0 24 24" :fill="currentFavorite ? 'currentColor' : 'none'"><path d="m12 3 2.8 5.7 6.2.9-4.5 4.4 1.1 6.2L12 17.3l-5.6 2.9 1.1-6.2L3 9.6l6.2-.9Z" /></svg></button>
          </div>
          <label class="fm-find">
            <RIcon name="search" :size="16" />
            <input v-model="keyword" type="search" class="fm-search" aria-label="搜索当前目录" placeholder="搜索文件名或备注" />
          </label>
            <select v-model="sortOrder" class="fm-compact-sort" :class="{ inspecting: previewOpen }" aria-label="文件排序">
              <option value="name-asc">名称 A–Z</option><option value="name-desc">名称 Z–A</option>
              <option value="size-desc">从大到小</option><option value="size-asc">从小到大</option>
              <option value="mtime-desc">最近修改</option><option value="mtime-asc">最早修改</option>
            </select>
        </div>

          <div v-if="transfer" class="fm-tray">
            <div><strong>待{{ transfer.copy ? '复制' : '移动' }} · {{ transfer.items.length }} 项</strong>
              <p>{{ joinPath(transfer.source.path, transfer.items[0].name) }}<span v-if="transfer.items.length > 1"> 等</span></p>
              <p v-if="destinationBlock">{{ destinationBlock }}</p><p v-else>目标目录　{{ currentPath }}</p>
            </div>
            <div class="fm-tray-actions">
              <button class="sk-btn sk-btn-primary" :disabled="fileBusy || !!destinationBlock || !!listError" @click="pasteHere">{{ transfer.copy ? '复制到此处' : '移动到此处' }}</button>
              <button class="sk-btn sk-btn-quiet" :disabled="operationBusy" @click="transfer = null">取消</button>
            </div>
            <ul v-if="transfer.errors.length" class="fm-failures" role="alert"><li v-for="message in transfer.errors" :key="message">{{ message }}</li></ul>
          </div>
          <div v-if="uploading || downloading" class="fm-transfer" role="status">
            <span>{{ uploading ? '正在上传 ' + (uploadFileRef?.name || '') : '正在下载' }}</span>
            <el-progress :percentage="uploading ? uploadProgress : downloadProgress" :stroke-width="6" />
          </div>
          <div v-if="selectedEntries.length" class="fm-acts">
            <div class="fm-acts-right">
              <button class="link-btn" title="清除选择" @click="selectedNames = []">已选 {{ selectedEntries.length }} 项 ×</button>
              <button class="sk-btn sk-btn-ghost" :disabled="fileBusy" @click="stageTransfer(selectedEntries, true)">复制</button>
              <button class="sk-btn sk-btn-ghost" :disabled="fileBusy" @click="stageTransfer(selectedEntries, false)">移动</button>
              <button class="sk-btn sk-btn-ghost" :disabled="fileBusy" @click="openCompress">压缩</button>
              <button v-if="selectedArchive" class="sk-btn sk-btn-ghost" :disabled="fileBusy" @click="openExtract">解压</button>
              <button class="sk-btn sk-btn-ghost danger" :disabled="fileBusy" @click="deleteEntry(selectedEntries)">删除</button>
            </div>
          </div>
          <PanelState v-if="listError" kind="error" :target-host="hostId" title="读取目录失败" :message="listError" @retry="refresh" />
          <div v-else class="fm-explorer" :class="{ 'has-preview': previewOpen }">
            <div class="fm-table-region" tabindex="0" role="region" aria-label="当前目录内容" :aria-busy="listLoading">
              <table class="fm-table" aria-label="文件和目录">
                <thead><tr>
                  <th class="fm-check"><input type="checkbox" class="list-check" aria-label="全选当前页" :checked="pageSelected" :indeterminate.prop="pageIndeterminate" :disabled="fileBusy || !pagedEntries.length" @change="togglePage" /></th>
                  <th scope="col" :aria-sort="ariaSort('name')"><button @click="changeSort('name')">名称 <span aria-hidden="true">{{ sortKey === 'name' ? ascending ? '↑' : '↓' : '↕' }}</span></button></th>
                  <th scope="col" class="fm-owner">属主 / 用户组</th>
                  <th scope="col" class="fm-mode">权限</th>
                  <th scope="col" class="fm-size" :aria-sort="ariaSort('size')"><button @click="changeSort('size')">大小 <span aria-hidden="true">{{ sortKey === 'size' ? ascending ? '↑' : '↓' : '↕' }}</span></button></th>
                  <th scope="col" class="fm-time" :aria-sort="ariaSort('mtime')"><button @click="changeSort('mtime')">修改时间 <span aria-hidden="true">{{ sortKey === 'mtime' ? ascending ? '↑' : '↓' : '↕' }}</span></button></th>
                  <th scope="col" class="fm-menu-col">操作</th>
                </tr></thead>
                <tbody>
                  <tr v-for="row in pagedEntries" :key="row.name" :class="{ 'fm-selected': selectedSet.has(row.name), 'fm-inspected': previewOpen && previewedEntry?.name === row.name }" @click="selectRow(row)" @dblclick="row.dir && entries.includes(row) && openDir(row)">
                    <td class="fm-check"><input type="checkbox" class="list-check" :aria-label="'选择 ' + row.name" :checked="selectedSet.has(row.name)" :disabled="fileBusy" @click.stop @change="toggleSelection(row)" /></td>
                    <td><div class="fm-name-cell">
                      <svg v-if="row.dir" class="fm-file-icon folder" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                        <path d="M1.5 6a2 2 0 0 1 2-2H9l2.6 2.5h8.9a2 2 0 0 1 2 2v9.8a2 2 0 0 1-2 2h-17a2 2 0 0 1-2-2z"/>
                        <path fill="white" opacity=".24" d="M1.5 10a1.5 1.5 0 0 1 1.5-1.5h18a1.5 1.5 0 0 1 1.5 1.5v8.3a2 2 0 0 1-2 2h-17a2 2 0 0 1-2-2z"/>
                      </svg>
                      <RIcon v-else class="fm-file-icon" name="file-text" :size="19" />
                      <div class="fm-file-label">
                        <button class="fm-name" :title="row.name" @click.stop="row.dir ? openDir(row) : previewEntry(row)">{{ row.name }}</button>
                        <button v-if="remarkEditable(row) && remarkOf(row)" class="fm-remark" @click.stop="editRemark(row)">{{ remarkOf(row) }}</button>
                        <span v-else-if="remarkOf(row)" class="fm-remark-fixed">{{ remarkOf(row) }}</span>
                      </div>
                    </div></td>
                    <td class="fm-owner">
                      <span>{{ row.user || (row.uid ?? '—') }} / {{ row.group || (row.gid ?? '—') }}</span>
                    </td>
                    <td class="fm-mode">{{ row.mode || row.perms || '—' }}</td>
                    <td class="fm-size">
                      <button v-if="row.dir && row.dirSize === undefined" class="link-btn" :aria-label="'计算目录大小 ' + row.name" :disabled="row.sizeLoading" @click.stop="computeSize(row)">{{ row.sizeLoading ? '统计中…' : '计算' }}</button>
                      <span v-else>{{ fmtSize(entrySize(row) ?? 0) }}</span>
                    </td>
                    <td class="fm-time" :title="fmtTime(row.mtime)">{{ fmtTime(row.mtime) }}</td>
                    <td class="fm-menu-col"><div class="fm-row-acts">
                      <button v-if="!row.dir" class="fm-link fm-download" :disabled="downloading" @click.stop="doDownload(row)">下载</button>
                      <el-dropdown trigger="click" @command="(command: string) => rowCommand(command, row)">
                        <button class="fm-link fm-more" title="更多操作" :aria-label="row.name + ' 的更多操作'" :disabled="fileBusy" @click.stop><RIcon name="ellipsis" :size="18" /></button>
                        <template #dropdown><el-dropdown-menu>
                          <el-dropdown-item command="inspect">{{ row.dir ? '目录属性' : '预览与属性' }}</el-dropdown-item>
                          <el-dropdown-item v-if="row.dir" command="new-tab">新标签打开</el-dropdown-item>
                          <el-dropdown-item v-if="!row.dir" command="download">下载文件</el-dropdown-item>
                          <el-dropdown-item v-if="remarkEditable(row)" command="remark">{{ remarkOf(row) ? '编辑备注' : '添加备注' }}</el-dropdown-item>
                          <el-dropdown-item command="copy" divided>复制</el-dropdown-item>
                          <el-dropdown-item command="move">移动</el-dropdown-item>
                          <el-dropdown-item command="rename">重命名</el-dropdown-item>
                          <el-dropdown-item command="delete" class="fm-menu-danger" divided>移入回收站</el-dropdown-item>
                        </el-dropdown-menu></template>
                      </el-dropdown>
                    </div></td>
                  </tr>
                </tbody>
              </table>
              <p v-if="!pagedEntries.length" class="fm-list-state" role="status">{{ listLoading ? '正在读取目录…' : keyword ? '无匹配的文件或目录' : '该目录为空' }}</p>
            </div>
            <aside v-if="previewOpen && previewedEntry" ref="previewPanel" class="fm-inspector" tabindex="-1" aria-label="文件预览与属性" @keydown.esc.stop="closePreview">
              <header><b>{{ previewedEntry.dir ? '目录属性' : '文件预览' }}</b><button class="fm-close" aria-label="关闭预览" @click="closePreview">×</button></header>
              <h3>{{ previewedEntry.name }}</h3><p class="fm-full-path">{{ previewTitle }}</p>
              <dl>
                <dt>权限</dt><dd>{{ previewedEntry.mode || previewedEntry.perms || '—' }}</dd>
                <dt>属主 / 用户组</dt><dd>{{ ownerText(previewedEntry) }}</dd>
                <dt>修改时间</dt><dd>{{ fmtTime(previewedEntry.mtime) }}</dd>
                <dt>大小</dt><dd><button v-if="previewedEntry.dir && previewedEntry.dirSize == null" class="link-btn" :disabled="previewedEntry.sizeLoading" @click="computeSize(previewedEntry)">{{ previewedEntry.sizeLoading ? '统计中…' : '计算' }}</button>
                  <template v-else>{{ fmtSize(entrySize(previewedEntry) ?? 0) }}</template></dd>
                <template v-if="previewedEntry.restricted"><dt>传输权限</dt><dd>受限</dd></template>
              </dl>
              <template v-if="!previewedEntry.dir">
                <p v-if="previewLoading" class="fm-note" role="status">正在读取…</p>
                <p v-else-if="previewNote" class="fm-note" role="status">{{ previewNote }}</p>
                <pre v-if="previewText" class="fm-preview" tabindex="0" aria-label="文本内容">{{ previewText }}</pre>
                <p v-else-if="!previewNote && !previewLoading" class="fm-note">空文件</p>
              </template>
            </aside>
          </div>
          <footer v-if="hostId && !listError" class="fm-foot">
            <div class="fm-summary"><span>{{ dirCount }} 个目录 · {{ fileCount }} 个文件</span>
              <span v-if="entries.length >= 500">已达到 500 项读取上限，搜索和排序仅覆盖已载入条目</span>
              <span>目录占用</span><button class="link-btn" title="统计当前文件系统上的目录占用" :disabled="currentDirSizeLoading || listLoading" @click="computeCurrentDirSize">{{ directorySizeLabel }}</button>
            </div>
            <PanelPager v-model:page="page" v-model:page-size="pageSize" :total="visible.length" :sizes="[10, 20, 50, 100]" :pager-count="5" :show-jump="visible.length > pageSize" always />
          </footer>
          </section>
        </div>
      </template>
    </div>

    <!-- 压缩参数 -->
    <el-dialog v-model="compressOpen" title="压缩" width="420px" align-center append-to-body>
      <div class="fm-field">
        <label>压缩格式</label>
        <el-select v-model="compressFormat">
          <el-option value="tar.gz" label="tar.gz" />
          <el-option value="zip" label="zip" />
        </el-select>
      </div>
      <div class="fm-field">
        <label>保存到</label>
        <el-input v-model="compressOutput" placeholder="/tmp/archive.tar.gz" />
      </div>
      <p class="fm-note">选中项：{{ compressContext?.sources.join('、') || '（未选中）' }}</p>
      <template #footer>
        <button class="sk-btn sk-btn-ghost" @click="compressOpen = false">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="compressing" @click="doCompress">
          {{ compressing ? '压缩中…' : '开始压缩' }}
        </button>
      </template>
    </el-dialog>

    <!-- 解压参数 -->
    <el-dialog v-model="extractOpen" title="解压" width="420px" align-center append-to-body>
      <div class="fm-field">
        <label>解压到目录</label>
        <el-input v-model="extractTarget" placeholder="/tmp/" />
      </div>
      <p class="fm-note">选中项：{{ extractContext?.archive || '（未选中）' }}</p>
      <template #footer>
        <button class="sk-btn sk-btn-ghost" @click="extractOpen = false">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="extracting" @click="doExtract">
          {{ extracting ? '解压中…' : '开始解压' }}
        </button>
      </template>
    </el-dialog>

    <!-- 备注：留空保存即删除 -->
    <el-dialog v-model="remarkOpen" title="备注" width="420px" align-center append-to-body>
      <p class="fm-remark-path">{{ remarkTarget }}</p>
      <el-input
        v-model="remarkDraft"
        class="fm-remark-input"
        type="textarea"
        :rows="3"
        maxlength="255"
        show-word-limit
        placeholder="留空保存即删除"
      />
      <template #footer>
        <button class="sk-btn sk-btn-ghost" @click="remarkOpen = false">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="remarkSaving" @click="submitRemark">
          {{ remarkSaving ? '保存中…' : '保存' }}
        </button>
      </template>
    </el-dialog>


    <!-- 回收站 -->
    <el-dialog v-model="trashOpen" title="回收站" width="min(860px, 94vw)" append-to-body align-center>
      <div class="trash-head">
        <button class="sk-btn sk-btn-ghost" :disabled="trashLoading" @click="loadTrash">
          {{ trashLoading ? '读取中…' : '刷新' }}
        </button>
        <button
          class="sk-btn sk-btn-ghost danger" :disabled="!trashItems.length"
          @click="clearTrash"
        >
          清空回收站
        </button>
      </div>

      <PanelState
        v-if="trashError"
        kind="error" :target-host="hostId"
        title="读取回收站失败"
        :message="trashError"
        @retry="loadTrash"
      />

      <PanelState
        v-else-if="!trashLoading && !trashItems.length"
        kind="empty"
        title="回收站是空的"
        sub="删除的文件会先放在这里，可以还原。"
      />

      <el-table v-else v-loading="delayedTrashLoading" :data="trashItems" style="width: 100%" empty-text="暂无记录">
        <el-table-column prop="name" label="名称" min-width="180" show-overflow-tooltip />
        <el-table-column label="原路径" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">{{ row.origin || '—' }}</template>
        </el-table-column>
        <el-table-column label="大小" width="110">
          <template #default="{ row }">{{ fmtSize(row.size) }}</template>
        </el-table-column>
        <el-table-column label="删除时间" width="170">
          <template #default="{ row }">{{ fmtTime(row.deletedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="140" fixed="right">
          <template #default="{ row }">
            <button class="link-btn" @click="doRestore(row)">还原</button>
            <button class="link-btn danger" @click="doPurge(row)">删除</button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <!-- 收藏夹 -->
    <el-dialog v-model="favoriteOpen" title="收藏夹" width="min(720px, 94vw)" append-to-body align-center>
      <div class="trash-head">
        <button class="sk-btn sk-btn-ghost" :disabled="favoritesLoading" @click="loadFavorites">
          {{ favoritesLoading ? '读取中…' : '刷新' }}
        </button>
      </div>

      <PanelState
        v-if="favoritesError"
        kind="error"
        title="读取收藏夹失败"
        :message="favoritesError"
        @retry="loadFavorites"
      />

      <PanelState
        v-else-if="!favoritesLoading && !favorites.length"
        kind="empty"
        title="暂无收藏"
      />

      <el-table v-else v-loading="delayedFavoritesLoading" :data="favorites" style="width: 100%" empty-text="暂无收藏">
        <el-table-column prop="name" label="名称" min-width="140" show-overflow-tooltip />
        <el-table-column prop="path" label="路径" min-width="240" show-overflow-tooltip />
        <el-table-column label="收藏时间" width="170">
          <template #default="{ row }">{{ fmtIso(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="120" fixed="right">
          <template #default="{ row }">
            <button class="link-btn" @click="openFavorite(row)">打开</button>
            <button class="link-btn danger" @click="removeFavorite(row)">移除</button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </div>
</template>

<style scoped>
.fm-page { container: file-space / inline-size; }
.fm-body { gap: 10px; }
.fm-header, .fm-list-panel, .fm-places, .fm-empty { background: var(--bg-card); border: 1px solid var(--card-border); border-radius: 6px; box-shadow: var(--shadow-card); min-width: 0; }
.fm-header, .fm-heading, .fm-header-actions, .fm-acts, .fm-acts-right, .fm-navigation, .fm-nav, .fm-crumbs, .fm-tray-actions, .fm-summary, .fm-row-acts, .fm-transfer { display: flex; align-items: center; gap: 8px; }
.fm-host { width: 230px; max-width: 100%; }
.fm-workspace { display: grid; grid-template-columns: minmax(140px,184px) minmax(0,1fr); gap: 12px; align-items: start; }
.fm-places { overflow: hidden; }
.fm-host-card { padding: 20px 14px; display: flex; gap: 10px; align-items: center; background: var(--accent-soft); color: var(--accent); }
.fm-host-card div { display: grid; gap: 5px; min-width: 0; }
.fm-host-card b, .fm-host-card span { overflow-wrap: anywhere; }
.fm-host-card span { color: var(--text-muted); font: 12px/1.4 var(--font-mono); }
.fm-place-group { padding: 14px 8px; }
.fm-place-group + .fm-place-group { border-top: 1px solid var(--border); }
.fm-place-title { display: flex; align-items: baseline; justify-content: space-between; padding-right: 6px; }
.fm-place-group h2 { font-size: var(--fs-sm); margin: 0 6px 10px; }
.fm-place-group > :is(button,a) { display: flex; align-items: center; gap: 10px; width: 100%; box-sizing: border-box; padding: 9px 8px; border: 0; border-radius: var(--r-sm); background: transparent; color: var(--text-muted); font: inherit; text-align: left; cursor: pointer; text-decoration: none; }
.fm-place-group > :is(button,a):hover { color: var(--accent); background: var(--bg-hover); }
.fm-place-group > button[aria-current] { background: var(--accent-soft); color: var(--accent); }
.fm-place-group > button:disabled { opacity: .5; cursor: default; }
.fm-place-group > button svg:not(.nav-icon) { width: 16px; height: 16px; fill: none; stroke: currentColor; stroke-width: 1.6; }
.fm-place-group > .fm-favorite { display: block; font: 12px/1.5 var(--font-mono); overflow-wrap: anywhere; }
.fm-place-group p { margin: 6px; color: var(--text-muted); font-size: var(--fs-sm); }
.fm-list-panel { overflow: hidden; container: file-panel / inline-size; }
.fm-tabs { display: flex; overflow: auto; border-bottom: 1px solid var(--card-border); background: var(--bg-subtle); padding: 0 8px; }
.fm-tab { display: flex; align-items: center; flex: none; border-bottom: 2px solid transparent; }
.fm-tab.active { border-color: var(--accent); color: var(--accent); background: var(--bg-card); }
.fm-tab button, .fm-tab-add, .fm-close { border: 0; background: transparent; color: inherit; font: inherit; cursor: pointer; }
.fm-tab button:first-child { max-width: 180px; padding: 10px 12px; text-overflow: ellipsis; overflow: hidden; white-space: nowrap; }
.fm-tab-close, .fm-tab-add, .fm-close { padding: 4px 8px; font-size: 18px; }
.fm-navigation { padding: 12px 14px 0; flex-wrap: wrap; }
.fm-nav { gap: 2px; }
.fm-icon, .fm-home, .fm-star { width: 28px; height: 30px; display: grid; place-items: center; flex: none; border: 0; border-radius: var(--r-sm); background: transparent; color: var(--text-muted); cursor: pointer; padding: 0; }
.fm-icon svg, .fm-home svg, .fm-star svg { width: 16px; height: 16px; }
.fm-icon svg, .fm-star svg { fill: none; stroke: currentColor; stroke-width: 1.6; stroke-linecap: round; stroke-linejoin: round; }
.fm-icon:hover:not(:disabled), .fm-icon.is-on, .fm-star.is-on, .fm-home:hover { background: var(--accent-soft); color: var(--accent); }
.fm-icon:disabled { opacity: .38; cursor: default; }
.fm-address { display: flex; align-items: center; flex: 1 1 180px; min-width: 0; height: 34px; padding: 0 4px; border: 1px solid var(--border-strong); border-radius: var(--r-sm); background: var(--bg-input); cursor: text; }
.fm-crumbs, .fm-path { flex: 1; min-width: 0; }
.fm-crumbs { gap: 2px; overflow-x: auto; scrollbar-width: thin; }
.fm-crumb { flex: none; border: 0; padding: 4px; background: transparent; font: inherit; color: var(--text-muted); cursor: pointer; }
.fm-crumb.last { color: var(--text); }
.fm-sep { color: var(--text-faint); }
.fm-path { border: 0; background: transparent; color: var(--text); font: inherit; }
.fm-acts { padding: 12px 14px; justify-content: space-between; flex-wrap: wrap; }
.fm-search, .fm-compact-sort { min-width: 0; max-width: 100%; height: 32px; border: 1px solid var(--border-strong); border-radius: var(--r-sm); padding: 0 9px; color: var(--text); background: var(--bg-input); font: inherit; }
.fm-search { width: 230px; }
.fm-compact-sort { display: none; padding-right: 28px; white-space: nowrap; flex: none; }
.fm-compact-sort.inspecting { display: block; }
.fm-acts-right, .fm-header-actions, .fm-tray-actions { flex-wrap: wrap; }
.fm-explorer { display: grid; grid-template-columns: minmax(0,1fr); border-block: 1px solid var(--card-border); }
.fm-explorer.has-preview { grid-template-columns: minmax(0,1.35fr) minmax(240px,1fr); }
.fm-table-region { container: file-list / inline-size; overflow: auto; max-height: min(65vh,720px); min-width: 0; }
.fm-table { width: 100%; border-collapse: separate; border-spacing: 0; table-layout: fixed; font-size: var(--fs-sm); }
.fm-table th, .fm-table td { padding: 10px 8px; border-bottom: 1px solid var(--border); text-align: start; vertical-align: middle; }
.fm-table thead th { position: sticky; top: 0; z-index: 1; background: var(--bg-subtle); color: var(--text-muted); font-weight: 500; }
.fm-table th button { padding: 0; border: 0; background: transparent; color: inherit; font: inherit; cursor: pointer; }
.fm-table th[aria-sort] { color: var(--accent); }
.fm-table tr:last-child td { border: 0; }
.fm-table tbody tr:hover { background: var(--bg-hover); }
.fm-table tbody .fm-selected, .fm-table tbody .fm-inspected { background: var(--accent-soft); }
.fm-check { width: 34px; text-align: center !important; }
.fm-check input { accent-color: var(--accent); cursor: pointer; }
.fm-size { width: 86px; }
.fm-time { width: 172px; font-variant-numeric: tabular-nums; }
.fm-menu-col { width: 90px; }
.fm-name-cell { display: flex; align-items: center; gap: 8px; }
.fm-file-icon { flex: none; width: 20px; height: 20px; color: var(--text-muted); }
.fm-file-icon.folder { color: var(--accent); }
.fm-file-label { display: grid; gap: 2px; min-width: 0; }
.fm-name, .fm-remark, .fm-link { border: 0; padding: 0; background: transparent; font: inherit; text-align: start; cursor: pointer; }
.fm-name, .fm-remark, .fm-remark-fixed { color: var(--text); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.fm-name:hover, .fm-link { color: var(--accent); }
.fm-remark, .fm-remark-fixed { color: var(--text-muted); font-size: 12px; }
.fm-more { padding: 3px 5px; font-family: var(--font-mono); }
.fm-link:disabled { opacity: .5; }
.fm-row-acts { gap: 6px; }
.fm-menu-danger, .fm-failures, .sk-btn.danger { color: var(--danger-text); }
.fm-list-state, .fm-empty { padding: 24px; color: var(--text-muted); margin: 0; }
.fm-empty h2 { font-size: 18px; margin: 0 0 8px; }
.fm-foot, .fm-tray { display: flex; align-items: center; flex-wrap: wrap; justify-content: space-between; gap: 8px 12px; padding: 12px 14px; }
.fm-summary { font-size: 12px; color: var(--text-muted); flex-wrap: wrap; }
.fm-foot :deep(.p-pager) { min-width: 0; max-width: 100%; padding: 0; border: 0; margin: 0; flex-wrap: wrap; }
.fm-transfer { padding: 12px 14px 0; flex-wrap: wrap; }
.fm-transfer :deep(.el-progress) { flex: 1; }
.fm-tray { margin: 12px 14px 0; border: 1px solid var(--accent-border); border-left: 3px solid var(--accent); border-radius: var(--r-sm); background: var(--accent-soft); }
.fm-tray p { margin: 4px 0 0; overflow-wrap: anywhere; color: var(--text-muted); font-size: var(--fs-sm); }
.fm-tray > div { min-width: 0; }
.fm-failures { flex-basis: 100%; margin: 4px 0; padding-left: 18px; overflow-wrap: anywhere; }
.fm-inspector { min-width: 0; border-left: 1px solid var(--card-border); padding: 16px; max-height: min(65vh,720px); overflow: auto; }
.fm-inspector header, .trash-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.fm-inspector h3 { margin: 12px 0 4px; font-size: 18px; overflow-wrap: anywhere; }
.fm-full-path, .fm-remark-path { font: 12px/1.6 var(--font-mono); color: var(--text-muted); margin: 0 0 12px; overflow-wrap: anywhere; }
.fm-inspector dl { display: grid; grid-template-columns: auto minmax(0,1fr); gap: 6px 12px; font-size: var(--fs-sm); }
.fm-inspector dt { color: var(--text-muted); }
.fm-inspector dd { margin: 0; overflow-wrap: anywhere; }
.fm-preview { padding: 12px; margin: 12px 0 0; background: var(--bg-subtle); border-left: 2px solid var(--accent-border); font: 12px/1.65 var(--font-mono); white-space: pre-wrap; overflow-wrap: anywhere; }
.fm-field { display: grid; gap: 6px; margin-bottom: 14px; }
.fm-note, .fm-field label { color: var(--text-muted); font-size: var(--fs-sm); }
.trash-head { justify-content: flex-start; margin-bottom: 12px; }
.fm-page :is(a,button,input,select,[tabindex]):focus-visible { outline: 2px solid var(--accent); outline-offset: -2px; }
@container file-space (max-width: 880px) {
  .fm-workspace { grid-template-columns: minmax(0,1fr); }
  .fm-places { display: flex; align-items: center; flex-wrap: wrap; padding: 4px 8px; }
  .fm-host-card, .fm-places h2, .fm-favorite-links > :not(.fm-place-title) { display: none; }
  .fm-place-group { display: flex; flex-wrap: wrap; padding: 0; }
  .fm-place-group + .fm-place-group { border: 0; }
  .fm-place-group > :is(button,a) { width: auto; padding: 6px 8px; }
  .fm-place-title { padding: 0 8px; }
}
@container file-panel (max-width: 740px) {
  .fm-explorer.has-preview { grid-template-columns: minmax(0,1fr); }
  .fm-inspector { border-left: 0; border-top: 1px solid var(--card-border); max-height: none; }
  .fm-compact-sort { display: block; }
  .fm-search { flex: 1 1 130px; }
}
@container file-list (max-width: 600px) { .fm-time { display: none; } }
@container file-list (max-width: 420px) {
  .fm-menu-col { width: 44px; }
  .fm-download { display: none; }
  .fm-check { width: 26px; }
  .fm-size { width: 54px; }
  .fm-table th, .fm-table td { padding: 8px 3px; }
}
@container file-space (max-width: 400px) {
  .fm-header { padding: 12px; }
  .fm-heading { gap: 8px; }
  .fm-host { width: 100%; }
  .fm-navigation, .fm-acts { padding-inline: 8px; }
  .fm-workspace { gap: 8px; }
}
</style>

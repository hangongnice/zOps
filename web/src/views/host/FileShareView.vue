<script setup lang="ts">
import HostSetupLink from '@/components/HostSetupLink.vue'
import { computed, nextTick, onDeactivated, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { toErrorText } from '@/api/http'
import {
  createShareEntry,
  deleteShareEntry,
  getShareStatus,
  installShareComponent,
  listShareEntries,
  shareEntryService,
  shareService,
  type ShareEntries,
  type ShareEntry,
  type ShareForm,
  type ShareKind,
  type ShareStatus,
} from '@/api/share'
import { useHostSelector } from '@/composables/useHostSelector'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import HostCredentialAlert from '@/components/HostCredentialAlert.vue'
import { isCredentialError } from '@/utils/credentialError'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import type { ModuleTab } from '@/components/panel/moduleTab'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'

/** 当前页签。三种共享的探测互不依赖，但页签切换时按需读列表，少一次 SSH。 */
const tab = ref<ShareKind>('SMB')
const router = useRouter()
const keyword = ref('')
const actionError = ref('')
const formError = ref('')
const copyMessage = ref('')
const installPhase = ref<'' | 'confirm' | 'install'>('')
let installVersion = 0
onDeactivated(() => { if (installPhase.value === 'confirm') { installVersion++; installPhase.value = '' } })
onUnmounted(() => { installVersion++ })
const installInput = ref<HTMLInputElement | null>(null)
let copyTimer: ReturnType<typeof setTimeout> | undefined
onUnmounted(() => clearTimeout(copyTimer))
const smbPending = ref<Record<number, boolean>>({})

const status = ref<ShareStatus | null>(null)
const statusLoading = ref(false)
const statusError = ref('')
const credentialBroken = computed(() => isCredentialError(statusError.value))

const entries = ref<ShareEntries | null>(null)
const entriesLoading = ref(false)
const entriesError = ref('')
const busy = ref(false)

let statusVersion = 0
let entriesVersion = 0

/** 状态数字改成「SMB 2 / WebDAV 1 / FTP 0」这种角标，页签一眼能看出哪类有东西。 */
const tabs = computed<ModuleTab[]>(() => {
  const countOf = (kind: ShareKind) =>
    status.value?.kinds.find((k) => k.kind === kind)?.entryCount ?? 0
  return [
    { key: 'SMB', label: 'SMB / Samba', count: countOf('SMB') },
    { key: 'WEBDAV', label: 'WebDAV', count: countOf('WEBDAV') },
    { key: 'FTP', label: 'FTP / vsftpd', count: countOf('FTP') },
  ].map(item => ({ ...item, disabled: !!installPhase.value || busy.value || serviceBusy.value || dialogOpen.value }))
})

const kindState = computed(
  () => status.value?.kinds.find((k) => k.kind === tab.value) ?? null,
)

/** 当前页签的运作方式：FTP 的名单模式、WebDAV 的单元模型都靠它解释。 */
const modeText = computed(() => entries.value?.mode || '')
const locked = computed(() => !!installPhase.value || busy.value || serviceBusy.value || statusLoading.value || entriesLoading.value)
const filteredEntries = computed(() => {
  const search = keyword.value.trim().toLowerCase()
  return (entries.value?.items ?? []).filter(row =>
    [row.name, row.path, row.account].some(value => value?.toLowerCase().includes(search)),
  )
})

async function copyInstallCommand() {
  const command = kindState.value?.installHint
  if (!command) return
  const kind = tab.value
  const target = hostId.value
  clearTimeout(copyTimer)
  copyMessage.value = ''
  let result = '安装命令已复制'
  try {
    await navigator.clipboard.writeText(command)
  } catch {
    if (kind === tab.value && target === hostId.value) {
      installInput.value?.focus()
      installInput.value?.select()
    }
    result = '浏览器未允许复制，命令已选中，请手动复制'
  }
  await nextTick()
  if (kind !== tab.value || target !== hostId.value) return
  copyMessage.value = result
  copyTimer = setTimeout(() => { copyMessage.value = '' }, 3000)
}

function openTerminal() {
  if (hostId.value) void router.push({ name: 'terminal', query: { host: String(hostId.value) } })
}

async function installComponent() {
  const id = hostId.value, kind = tab.value, target = status.value, component = kindState.value
  if (!id || !target?.packageManager || target.hostId !== id || !component || component.installed || locked.value) return
  const version = ++installVersion
  installPhase.value = 'confirm'
  actionError.value = ''
  try {
    try {
      await ElMessageBox.confirm(`在主机「${target.hostName}」安装 ${component.label}？将使用 ${target.packageManager} 安装系统软件包，发行版可能随安装启动服务。`,
        '确认安装共享组件', { type:'warning', confirmButtonText:'确认安装', cancelButtonText:'取消' })
    } catch { return }
    if (version !== installVersion || hostId.value !== id || tab.value !== kind || status.value !== target) return
    installPhase.value = 'install'
    const response = await installShareComponent(id, kind)
    if (version !== installVersion || hostId.value !== id || tab.value !== kind) return
    if (response.code !== 0 || response.data?.hostId !== id || !response.data.kinds.some(item => item.kind === kind && item.installed))
      throw new Error(response.code !== 0 ? response.message : '未取得目标主机的组件安装回执，请重新探测')
    status.value = response.data
    ElMessage.success(`已在 ${target.hostName} 检测到 ${component.label}`)
    await loadEntries()
  } catch (e) {
    if (version === installVersion) actionError.value = toErrorText(e, '安装结果未确认，请重新探测') + '。请重新探测当前组件状态。'
  } finally { if (version === installVersion) installPhase.value = '' }
}

async function loadStatus() {
  if (!hostId.value) return
  const version = ++statusVersion
  const targetId = hostId.value
  statusLoading.value = true
  statusError.value = ''
  ++entriesVersion
  entries.value = null
  entriesError.value = ''
  entriesLoading.value = false
  status.value = null
  try {
    const r = await getShareStatus(targetId)
    if (version !== statusVersion || hostId.value !== targetId) return
    if (r.code !== 0 || r.data?.hostId !== targetId) {
      statusError.value = r.code !== 0 ? r.message || '读取共享状态失败' : '共享状态与当前主机不一致，请重新读取'
      return
    }
    status.value = r.data ?? null
    statusLoading.value = false
    // 页签的数字来自状态：状态读到了再拉当前页签列表
    if (kindState.value?.installed) await loadEntries()
  } catch (e) {
    if (version === statusVersion) statusError.value = toErrorText(e, '读取共享状态失败')
  } finally {
    if (version === statusVersion) statusLoading.value = false
  }
}

async function loadEntries() {
  const targetId = hostId.value
  if (!targetId) return
  const version = ++entriesVersion
  const kind = tab.value
  entriesLoading.value = true
  entriesError.value = ''
  try {
    const r = await listShareEntries(targetId, kind)
    // 切主机、切页签都可能让旧响应晚到，认版本号，不认先后
    if (version !== entriesVersion || hostId.value !== targetId || tab.value !== kind) return
    if (r.code !== 0) {
      entriesError.value = r.message || '读取共享项失败'
      return
    }
    entries.value = r.data ?? null
  } catch (e) {
    if (version === entriesVersion) entriesError.value = toErrorText(e, '读取共享项失败')
  } finally {
    if (version === entriesVersion) entriesLoading.value = false
  }
}

const { hosts, hostId, selectHost, hostsLoading, hostsError, reloadHosts } =
  useHostSelector(loadStatus)

async function onSelectHost(id: number) {
  if (dialogOpen.value || busy.value || serviceBusy.value || installPhase.value) return
  keyword.value = ''
  actionError.value = ''
  copyMessage.value = ''
  entries.value = null
  entriesError.value = ''
  await selectHost(id)
}

async function switchTab(kind: string) {
  if (dialogOpen.value || busy.value || serviceBusy.value || installPhase.value || kind === tab.value) return
  tab.value = kind as ShareKind
  keyword.value = ''
  copyMessage.value = ''
  actionError.value = ''
  ++entriesVersion
  entriesLoading.value = false
  entries.value = null
  entriesError.value = ''
  if (kindState.value?.installed) await loadEntries()
}

// ==================== 新建 ====================

const dialogOpen = ref(false)
const form = ref<ShareForm>({ name: '', path: '', readonly: true, account: '', port: 8080 })

/** SMB / WebDAV 能建，FTP 不能：按钮在 FTP 页签上直接不出现，而不是禁用。 */
const canCreate = computed(() => tab.value !== 'FTP' && !!kindState.value?.installed)

const dialogTitle = computed(() =>
  tab.value === 'WEBDAV' ? '新建 WebDAV 共享' : '新建 SMB 共享',
)

const dialogNote = computed(() => {
  if (tab.value === 'WEBDAV') {
    return '此共享无需账号认证。启动前请在防火墙中限制访问来源。'
  }
  return '保存后需重启 SMB 服务，客户端才能使用新配置。'
})

function openDialog() {
  if (!canCreate.value || locked.value) return
  form.value = {
    name: '',
    path: '',
    readonly: true,
    account: '',
    port: tab.value === 'WEBDAV' ? 8080 : null,
  }
  formError.value = ''
  dialogOpen.value = true
}

async function submitCreate() {
  if (!hostId.value || busy.value) return
  formError.value = ''
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(form.value.name.trim())) {
    formError.value = '共享名须以字母或数字开头，可包含点、下划线和短横线，最多 64 字符'
    return
  }
  if (!form.value.path.trim().startsWith('/')) {
    formError.value = '请输入共享目录的绝对路径，例如 /srv/share'
    return
  }
  busy.value = true
  try {
    const body: ShareForm = {
      name: form.value.name.trim(),
      path: form.value.path.trim(),
      readonly: form.value.readonly,
      account: tab.value === 'SMB' ? (form.value.account || '').trim() : undefined,
      port: tab.value === 'WEBDAV' ? form.value.port : undefined,
    }
    const targetId = hostId.value, kind = tab.value
    const version = statusVersion
    const r = await createShareEntry(targetId, kind, body)
    if (hostId.value !== targetId || tab.value !== kind || version !== statusVersion) return
    if (r.code !== 0) {
      formError.value = r.message || '新建失败'
      return
    }
    entries.value = r.data ?? null
    if (tab.value === 'SMB') smbPending.value[hostId.value] = true
    dialogOpen.value = false
    ElMessage.success(
      tab.value === 'WEBDAV'
        ? '已创建服务单元，确认配置无误后请在列表中点击「启动」'
        : '已写入托管区块并通过校验，重启 SMB 服务后生效',
    )
    await loadStatus()
  } catch (e) {
    // 校验失败时后端会带 testparm 的真实报错，比「保存失败」有用得多
    formError.value = toErrorText(e, '新建失败')
  } finally {
    busy.value = false
  }
}

// ==================== 删除 ====================

async function removeEntry(row: ShareEntry) {
  if (!hostId.value || busy.value) return
  const targetId = hostId.value
  const kind = tab.value
  try {
    await ElMessageBox.confirm(
      `将从目标机上删除共享「${row.name}」${row.path ? `（${row.path}）` : ''}，`
        + '目录里的文件不会被删，只是不再对外共享。',
      '删除共享',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (hostId.value !== targetId || tab.value !== kind || busy.value || serviceBusy.value) return
  busy.value = true
  actionError.value = ''
  try {
    const version = statusVersion
    const r = await deleteShareEntry(targetId, kind, row.name)
    if (hostId.value !== targetId || tab.value !== kind || version !== statusVersion) return
    if (r.code !== 0) {
      actionError.value = r.message || '删除失败'
      return
    }
    entries.value = r.data ?? null
    if (kind === 'SMB') smbPending.value[targetId] = true
    ElMessage.success('已删除')
    await loadStatus()
  } catch (e) {
    actionError.value = toErrorText(e, '删除失败')
  } finally {
    busy.value = false
  }
}

// ==================== 服务启停 ====================

const serviceBusy = ref(false)

async function runService(action: 'start' | 'stop' | 'restart') {
  if (!hostId.value || locked.value || !kindState.value?.installed) return
  const targetId = hostId.value
  const kind = tab.value
  const label = action === 'start' ? '启动' : action === 'stop' ? '停止' : '重启'
  // 重启会踢断正在传输的用户；停服务会让共享直接消失，都要确认
  if (action !== 'start') {
    try {
      await ElMessageBox.confirm(
        `${label} ${kindState.value?.serviceName || '服务'} 会中断当前所有正在传输的文件。`
          + '本操作会记入审计。',
        `确认${label}服务`,
        { confirmButtonText: label, cancelButtonText: '取消', type: 'warning' },
      )
    } catch {
      return
    }
  }
  if (hostId.value !== targetId || tab.value !== kind || locked.value) return
  serviceBusy.value = true
  actionError.value = ''
  try {
    const version = statusVersion
    const r = await shareService(targetId, kind, action)
    if (hostId.value !== targetId || tab.value !== kind || version !== statusVersion) return
    if (r.code !== 0) {
      actionError.value = r.message || `${label}失败`
      return
    }
    entries.value = r.data ?? null
    if (kind === 'SMB' && action !== 'stop') delete smbPending.value[targetId]
    ElMessage.success(`已${label}`)
    await loadStatus()
  } catch (e) {
    actionError.value = toErrorText(e, `${label}失败`)
  } finally {
    serviceBusy.value = false
  }
}

/** WebDAV 单个共享的启停。 */
async function runEntryService(row: ShareEntry, action: 'start' | 'stop') {
  if (!hostId.value || locked.value) return
  const label = action === 'start' ? '启动' : '停止'
  busy.value = true
  actionError.value = ''
  try {
    const targetId = hostId.value, kind = tab.value
    const version = statusVersion
    const r = await shareEntryService(targetId, row.name, action)
    if (hostId.value !== targetId || tab.value !== kind || version !== statusVersion) return
    if (r.code !== 0) {
      actionError.value = r.message || `${label}失败`
      return
    }
    entries.value = r.data ?? null
    ElMessage.success(`已${label}「${row.name}」`)
  } catch (e) {
    actionError.value = toErrorText(e, `${label}失败`)
  } finally {
    busy.value = false
  }
}

function statusOf(row: ShareEntry) {
  if (row.state) return row.state
  return kindState.value?.running ? 'running' : 'inactive'
}

function readonlyText(v: boolean | null) {
  if (v === null || v === undefined) return '—'
  return v ? '只读' : '可写'
}

/** 将 Samba 宏变量与空路径转为可读中文，避免界面直接暴露 %S 或空白。 */
function formatAccount(account: string | null | undefined) {
  const raw = (account || '').trim()
  if (!raw) return '未限制账号'
  if (raw === '%S' || raw === '%U' || raw === '%u') return '当前登录账号'
  return raw
}

function accountHint(account: string | null | undefined) {
  const raw = (account || '').trim()
  if (raw === '%S' || raw === '%U' || raw === '%u') {
    return `Samba 动态账号变量（${raw}）：仅允许登录用户本人访问`
  }
  return undefined
}

function formatPath(row: ShareEntry) {
  if (row.path) return row.path
  if (tab.value === 'SMB' && row.name.trim().toLowerCase() === 'homes') {
    return '用户主目录（动态映射）'
  }
  return '—'
}

const installedCount = computed(() =>
  status.value ? status.value.kinds.filter((k) => k.installed).length : 0,
)

/** 页签上的说明：例如 FTP 为什么没有新建按钮，要在这里说清楚而不是只留空。 */
const readOnlyHint = computed(() => {
  if (tab.value === 'FTP') {
    return 'FTP 名单由主机上的 vsftpd 配置管理，当前为只读展示。'
  }
  return ''
})
</script>

<template>
  <div class="sk-page file-share-page">
    <div class="sk-body share-body">
      <ResourceHeading title="文件共享">
        <template #meta>
          <span v-if="status">{{ status.hostName }} · 已安装 {{ installedCount }} / {{ status.kinds.length }} 种协议组件</span>
          <span v-else>统一管理主机 SMB / Samba、WebDAV 与 FTP 文件共享服务</span>
        </template>
        <template #actions>
          <HostSelect
            :model-value="hostId"
            :hosts="hosts"
            :disabled="busy || serviceBusy || dialogOpen || !!installPhase"
            :loading="hostsLoading"
            @change="onSelectHost"
          />
          <button class="sk-btn" :disabled="!hostId || locked || dialogOpen" @click="loadStatus">{{ statusLoading ? '探测中…' : '刷新' }}</button>
        </template>
        <template #tabs>
          <ModuleTabs :model-value="tab" :tabs="tabs" aria-label="共享类型" @update:model-value="switchTab" />
        </template>
      </ResourceHeading>

      <PanelState v-if="hostsLoading" kind="loading" title="正在加载主机列表…" />

      <PanelState
        v-else-if="hostsError"
        kind="error"
        title="主机列表加载失败"
        :message="hostsError"
        @retry="reloadHosts"
      />

      <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，可配置共享目录与访问权限。" icon="server">
        <HostSetupLink />
      </PanelState>

      <template v-else-if="statusError">
        <HostCredentialAlert v-if="credentialBroken" :message="statusError" :host-id="hostId" />
        <PanelState v-else kind="error" :target-host="hostId" title="读取共享状态失败" :message="statusError" @retry="loadStatus" />
      </template>

      <template v-else-if="status && kindState">
        <section class="share-service-card">
          <header class="share-service-head">
            <div class="share-service-title">
              <span class="share-accent-bar" aria-hidden="true" />
              <h2>{{ kindState.label }}</h2>
              <PanelStatus
                :status="kindState.installed ? (kindState.running ? 'running' : 'installed') : 'none'"
                :label="kindState.installed ? (kindState.running ? '运行中' : '未运行') : '未安装'"
              />
            </div>
            <div v-if="kindState.installed && tab !== 'WEBDAV'" class="share-service-actions">
              <button v-if="!kindState.running" class="sk-btn sk-btn-primary" :disabled="locked" @click="runService('start')">{{ serviceBusy ? '执行中…' : '启动服务' }}</button>
              <button v-if="kindState.running" class="sk-btn" :disabled="locked" @click="runService('restart')">{{ serviceBusy ? '执行中…' : '重启' }}</button>
              <button v-if="kindState.running" class="sk-btn" :disabled="locked" @click="runService('stop')">停止</button>
            </div>
          </header>

          <div v-if="!kindState.installed" class="share-install">
            <div class="setup-head">
              <div>
                <h3>安装协议组件</h3>
                <p class="share-muted">{{ kindState.note }}</p>
              </div>
              <span v-if="status.packageManager" class="package-chip">{{ status.packageManager }}</span>
            </div>
            <div class="share-install-actions">
              <button v-if="status.packageManager" type="button" class="sk-btn sk-btn-primary" :disabled="locked" @click="installComponent">{{ installPhase === 'install' ? '正在安装…' : '一键安装' }}</button>
              <button type="button" class="sk-btn" :disabled="locked" @click="loadStatus">重新探测</button>
            </div>
            <details class="manual-install">
              <summary>手动安装</summary>
              <label for="share-install-command" class="share-install-label">{{ status.packageManager ? '安装命令' : 'Debian / Ubuntu 安装命令' }}</label>
              <div class="share-command-row">
                <input id="share-install-command" ref="installInput" :value="kindState.installHint" readonly spellcheck="false" @focus="installInput?.select()">
                <button type="button" class="sk-btn" @click="copyInstallCommand">复制命令</button>
              </div>
              <p role="status" class="share-copy-status">{{ copyMessage }}</p>
              <div class="share-install-actions">
                <button type="button" class="sk-btn" @click="openTerminal">打开主机终端</button>
              </div>
            </details>
          </div>

          <div v-else class="share-metrics">
            <div v-if="tab !== 'WEBDAV'" class="share-metric">
              <span class="share-metric-label">系统服务</span>
              <strong class="share-metric-value share-mono">{{ kindState.serviceName || '—' }}</strong>
            </div>
            <div class="share-metric">
              <span class="share-metric-label">共享项数量</span>
              <strong class="share-metric-value is-accent">{{ kindState.entryCount }}<small>项</small></strong>
            </div>
            <div v-if="tab !== 'WEBDAV'" class="share-metric">
              <span class="share-metric-label">开机自启</span>
              <strong class="share-metric-value">{{ kindState.enabled ? '已开启' : '未开启' }}</strong>
            </div>
            <div class="share-metric">
              <span class="share-metric-label">生效方式</span>
              <strong class="share-metric-value share-metric-note">{{ tab === 'SMB' ? '修改共享后需重启服务生效' : tab === 'WEBDAV' ? '单共享独立启停' : '由主机 vsftpd 配置管理' }}</strong>
            </div>
          </div>
        </section>

        <p v-if="actionError" class="share-error" role="alert">{{ actionError }}</p>

        <template v-if="kindState.installed">
          <PanelCard class="share-list-card" toolbar flush>
            <template #leading>
              <button v-if="canCreate" class="sk-btn sk-btn-primary" :disabled="locked" @click="openDialog">新建共享</button>
              <span v-else class="share-mode">{{ modeText }}</span>
            </template>
            <template #actions>
              <PanelSearch v-model="keyword" placeholder="搜索名称、目录或账号" style="width: 240px" />
            </template>

            <template v-if="readOnlyHint" #prompt>
              <div class="share-note">{{ readOnlyHint }}</div>
            </template>

            <PanelState
              v-if="entriesLoading"
              kind="loading"
              title="正在读取共享项…"
            />
            <PanelState
              v-else-if="entriesError"
              kind="error" :target-host="hostId"
              title="读取共享项失败"
              :message="entriesError"
              @retry="loadEntries"
            />
            <PanelState v-else-if="!filteredEntries.length" kind="empty"
              :title="keyword ? '无匹配的共享' : tab === 'FTP' ? '未能读取 FTP 名单' : '暂无共享项'">
              <button v-if="keyword" class="sk-btn" @click="keyword = ''">清空搜索</button>
              <button v-else-if="canCreate" class="sk-btn sk-btn-primary" @click="openDialog">新建共享</button>
            </PanelState>
            <el-table
              v-else
              :data="filteredEntries"
              style="width: 100%"
              :empty-text="tab === 'FTP' ? '未能读取 vsftpd 名单' : '暂无共享项'"
            >
              <el-table-column prop="name" label="名称" min-width="130" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="share-name">{{ row.name }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="path" label="目录" min-width="180" show-overflow-tooltip>
                <template #default="{ row }">
                  <span :class="row.path ? 'share-mono' : 'share-muted'">{{ formatPath(row) }}</span>
                </template>
              </el-table-column>
              <el-table-column label="权限" width="84">
                <template #default="{ row }">
                  <span class="share-perm" :class="{ writable: row.readonly === false }">{{ readonlyText(row.readonly) }}</span>
                </template>
              </el-table-column>
              <el-table-column v-if="tab === 'SMB'" prop="account" label="访问账号" min-width="120" show-overflow-tooltip>
                <template #default="{ row }">
                  <span :title="accountHint(row.account)" :class="row.account ? 'share-account' : 'share-muted'">{{ formatAccount(row.account) }}</span>
                </template>
              </el-table-column>
              <el-table-column label="状态" width="110">
                <template #default="{ row }">
                  <PanelStatus v-if="tab !== 'FTP'" :status="statusOf(row)" :label="tab === 'SMB' ? (kindState.running ? '运行中' : '未运行') : undefined" />
                  <span v-else class="share-muted">只读展示</span>
                </template>
              </el-table-column>
              <el-table-column prop="note" label="归属" min-width="150" show-overflow-tooltip>
                <template #default="{ row }">
                  <span :class="row.managed ? 'share-own' : 'share-muted'">{{ row.note }}</span>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="100" align="center">
                <template #default="{ row }">
                  <div v-if="row.managed" class="share-row-acts">
                    <template v-if="tab === 'WEBDAV'">
                      <button
                        v-if="row.state !== 'active'"
                        class="link-btn"
                        :disabled="locked"
                        @click="runEntryService(row, 'start')"
                      >启动</button>
                      <button
                        v-else
                        class="link-btn"
                        :disabled="locked"
                        @click="runEntryService(row, 'stop')"
                      >停止</button>
                    </template>
                    <button class="link-btn danger" :disabled="locked" @click="removeEntry(row)">
                      删除
                    </button>
                  </div>
                  <span v-else class="share-readonly">只读</span>
                </template>
              </el-table-column>
            </el-table>
          </PanelCard>

          <div v-if="tab === 'SMB' && hostId && smbPending[hostId]" class="share-pending" role="status">
            <span>共享配置已保存，等待 SMB 服务重启</span>
            <button class="sk-btn" :disabled="locked" @click="runService('restart')">重启并生效</button>
          </div>
        </template>
      </template>

      <PanelState v-else-if="!statusLoading" kind="empty" title="暂无共享数据" sub="选择一台主机后读取它的文件共享。" />
      <PanelState v-else kind="loading" title="正在读取文件共享状态…" />
    </div>

    <el-dialog v-model="dialogOpen" :title="dialogTitle" width="min(520px, 94vw)" align-center append-to-body
      :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy">
      <form id="share-create-form" :aria-describedby="formError ? 'share-form-error' : undefined" @submit.prevent="submitCreate">
      <div class="share-field">
        <label for="share-name">共享名</label>
        <el-input id="share-name" v-model="form.name" :disabled="busy" placeholder="例如 team-files" maxlength="64" />
      </div>
      <div class="share-field">
        <label for="share-path">共享目录</label>
        <el-input id="share-path" v-model="form.path" :disabled="busy" placeholder="/srv/share" />
      </div>
      <div v-if="tab === 'SMB'" class="share-field">
        <label for="share-account">允许访问的账号</label>
        <el-input id="share-account" v-model="form.account" :disabled="busy" placeholder="Samba 账号名，留空表示不限制" maxlength="64" />
      </div>
      <div v-if="tab === 'WEBDAV'" class="share-field">
        <label for="share-port">监听端口</label>
        <el-input-number id="share-port" v-model="form.port" :disabled="busy" :min="1" :max="65535" :controls="false" style="width: 100%" />
      </div>
      <div class="share-field">
        <label for="share-readonly">访问权限</label>
        <el-select id="share-readonly" v-model="form.readonly" :disabled="busy" style="width: 100%">
          <el-option :value="true" label="只读（推荐）" />
          <el-option :value="false" label="可写" />
        </el-select>
      </div>
      <p v-if="tab === 'WEBDAV' && form.readonly === false" class="share-error" role="alert">此共享在所有网络接口监听，未启用账号认证。任何可连接该端口的用户都可修改文件。请先限制网络访问，仅主机管理员可创建可写共享。</p>
      <p class="share-dialog-note">{{ dialogNote }}</p>
      <p v-if="formError" id="share-form-error" class="share-error" role="alert">{{ formError }}</p>
      </form>

      <template #footer>
        <button class="sk-btn" :disabled="busy" @click="dialogOpen = false">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="busy" @click="submitCreate">
          {{ busy ? '写入中…' : '保存' }}
        </button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.share-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.share-service-card {
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
  overflow: hidden;
}

.share-service-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 14px 20px;
}

.share-service-title {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.share-accent-bar {
  width: 3px;
  height: 16px;
  border-radius: 2px;
  background: var(--accent);
  flex: none;
}

.share-service-title h2 {
  margin: 0;
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text);
}

.share-service-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.share-metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border-top: 1px solid var(--border);
  background: var(--bg-subtle);
}

.share-metric {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 20px;
  border-left: 1px solid var(--border);
}

.share-metric:first-child {
  border-left: 0;
}

.share-metric-label {
  font-size: var(--fs-2xs);
  color: var(--text-muted);
}

.share-metric-value {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text);
  font-variant-numeric: tabular-nums;
  line-height: 1.4;
}

.share-metric-value.is-accent {
  color: var(--accent);
}

.share-metric-value small {
  margin-left: 3px;
  font-size: var(--fs-2xs);
  font-weight: 400;
  color: var(--text-faint);
}

.share-metric-note {
  font-weight: 400;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.share-install {
  max-width: 680px;
  padding: 16px 20px 20px;
  border-top: 1px solid var(--border);
}

.setup-head {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
}

.setup-head h3 {
  margin: 0;
  font-size: var(--fs-base);
}

.setup-head p {
  margin: 4px 0 0;
}

.package-chip {
  color: var(--accent);
  background: var(--accent-soft);
  padding: 3px 7px;
  border-radius: var(--r-sm);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
}

.manual-install {
  border-top: 1px solid var(--border);
  padding-top: 12px;
  margin-top: 18px;
}

.manual-install summary {
  color: var(--text-muted);
  cursor: pointer;
  font-size: var(--fs-sm);
}

.manual-install[open] summary {
  margin-bottom: 10px;
}

.share-command-row,
.share-install-actions,
.share-pending {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.share-install-label {
  display: block;
  margin-bottom: 8px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.share-command-row input {
  flex: 1 1 240px;
  min-width: 0;
  height: 36px;
  box-sizing: border-box;
  padding: 0 12px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
  color: var(--text);
  font-family: var(--font-mono);
}

.share-command-row input:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

.share-copy-status {
  min-height: 20px;
  margin: 8px 0 12px;
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.share-pending {
  justify-content: space-between;
  padding: 12px 16px;
  border: 1px solid var(--warn-border);
  border-radius: var(--r-md);
  background: var(--warn-soft);
  color: var(--warn-text, var(--warn));
  font-size: var(--fs-xs);
}

.share-error {
  margin: 0;
  color: var(--danger);
  overflow-wrap: anywhere;
  font-size: var(--fs-xs);
}

.share-mode {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.share-note {
  padding: 10px 14px;
  border: 1px solid var(--accent-border);
  border-radius: var(--r-sm);
  background: var(--accent-soft);
  color: var(--text-muted);
  font-size: var(--fs-xs);
  line-height: 1.6;
}

.share-list-card.is-toolbar :deep(.p-card-head) {
  border-bottom: 1px solid var(--border);
  padding: 14px 20px;
}

.share-name {
  font-weight: var(--fw-medium);
  color: var(--text);
}

.share-perm {
  display: inline-block;
  padding: 1px 7px;
  border-radius: var(--r-sm);
  border: 1px solid var(--border);
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-size: var(--fs-2xs);
  line-height: 1.5;
}

.share-perm.writable {
  border-color: var(--warn-border);
  background: var(--warn-soft);
  color: var(--warn-text, var(--warn));
}

.share-account {
  color: var(--text);
  font-size: var(--fs-xs);
}

.share-own {
  color: var(--accent);
  font-size: var(--fs-xs);
}

.share-muted,
.share-readonly {
  color: var(--text-faint);
  font-size: var(--fs-2xs);
}

.share-row-acts {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
}

.share-mono {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  color: var(--text);
}

.share-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 14px;
}

.share-field > label {
  font-size: var(--fs-sm);
  color: var(--text);
}

.share-dialog-note {
  margin: 4px 0 0;
  color: var(--text-faint);
  font-size: var(--fs-xs);
  line-height: 1.7;
}

@media (max-width: 720px) {
  .share-command-row input {
    flex-basis: 100%;
  }
  .share-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .share-metric:nth-child(odd) {
    border-left: 0;
  }
  .share-metric:nth-child(n + 3) {
    border-top: 1px solid var(--border);
  }
}
</style>

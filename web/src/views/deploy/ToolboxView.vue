<script setup lang="ts">
import HostSetupLink from '@/components/HostSetupLink.vue'
import { computed, onBeforeUnmount, onDeactivated, ref } from 'vue'
import { useRouter } from 'vue-router'
import { resourceChat } from '@/utils/resourceChat'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import { toErrorText } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  cleanTarget,
  getCleanup,
  getDevice,
  setDns,
  setHostname,
  setTimeZone,
  setNtp,
  changeSystemPassword,
  getSwap,
  setSwap,
  type SwapInfo,
  syncTime,
  writeHosts,
  getTools,
  operateTool,
  type ToolAction,
  type CleanupItem,
  type ToolItem,
  type DeviceInfo,
} from '@/api/toolbox'
import { useHostSelector } from '@/composables/useHostSelector'
import HostCredentialAlert from '@/components/HostCredentialAlert.vue'
import { isCredentialError } from '@/utils/credentialError'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import NavIcon from '@/components/NavIcon.vue'

type ServiceTab = 'supervisor' | 'clamav-daemon' | 'ftp' | 'fail2ban'
type Tab = 'quick' | 'clean' | ServiceTab
const tab = ref<Tab>('quick')
const router = useRouter()
const sampledAt = ref('')
let scopeVersion = 0

const TABS = [
  { key: 'quick', label: '快速设置' },
  { key: 'clean', label: '缓存清理' },
  { key: 'supervisor', label: '进程守护' },
  { key: 'clamav-daemon', label: '病毒扫描' },
  { key: 'ftp', label: 'FTP' },
  { key: 'fail2ban', label: 'Fail2ban' },
]

const cleanupItems = ref<CleanupItem[]>([])
const cleanupSelection = ref<CleanupItem[]>([])
const cleanupError = ref('')
const tools = ref<ToolItem[]>([])
const toolsError = ref('')
const toolsLoading = ref(false)
const selectedTool = computed(() => tab.value === 'ftp'
  ? tools.value.find(item => item.unit === 'pure-ftpd' && item.installed)
    ?? tools.value.find(item => item.unit === 'vsftpd' && item.installed)
    ?? tools.value.find(item => item.unit === 'pure-ftpd')
    ?? tools.value.find(item => item.unit === 'vsftpd')
  : tools.value.find(item => item.unit === tab.value))
const serviceLabel = computed(() => TABS.find(item => item.key === tab.value)?.label ?? '')
const serviceNames: Record<string, string> = { supervisor: 'Supervisor', 'clamav-daemon': 'ClamAV',
  'pure-ftpd': 'FTP（Pure-FTPd）', vsftpd: 'FTP（vsftpd）', fail2ban: 'Fail2ban' }
const serviceName = computed(() => serviceNames[selectedTool.value?.unit ?? 'supervisor'])
const toolsLoaded = ref(false)
const cleanupLoading = ref(false)
const cleanupLoaded = ref(false)
// 清理与服务检测各一套「主机 + 序号」：切换主机后迟到的旧响应不能再写数据或结束 loading。
let cleanupVersion = 0
let toolsVersion = 0

const info = ref<DeviceInfo | null>(null)
const loading = ref(false)
const error = ref('')
/** 错误是不是「主机密码用不了」：这类错误要给可操作的修复入口 */
const credentialBroken = computed(() => isCredentialError(error.value))
const acting = ref(false)
const syncing = ref(false)
let loadVersion = 0

async function load() {
  if (!hostId.value) return
  const version = ++loadVersion
  const targetId = hostId.value
  loading.value = true
  error.value = ''
  info.value = null
  try {
    const r = await getDevice(targetId)
    if (version !== loadVersion || hostId.value !== targetId) return
    if (r.code !== 0) {
      error.value = r.message || '读取主机配置失败'
      return
    }
    if (!r.data) throw new Error('目标主机未返回配置')
    info.value = r.data
    sampledAt.value = new Date().toLocaleTimeString('zh-CN', { hour12:false })
    return true
  } catch (e) {
    if (version === loadVersion) error.value = toErrorText(e, '读取主机配置失败')
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

const { hosts, hostId, currentHost, hostsLoading, hostsError, reloadHosts, selectHost } =
  useHostSelector(async () => {
    if (tab.value === 'quick') await load()
    else if (tab.value !== 'clean') await loadTools()
  })

const dnsText = computed(() => {
  const list = info.value?.dns ?? []
  return list.length ? list.join(' / ') : '未设置'
})

const swapText = computed(() => {
  const bytes = info.value?.swapBytes ?? 0
  if (!bytes) return '未启用'
  const gb = bytes / 1024 / 1024 / 1024
  return gb >= 1 ? `${gb.toFixed(1)} GB` : `${Math.round(bytes / 1024 / 1024)} MB`
})

const hostsSummary = computed(() => {
  const text = info.value?.hostsFile ?? ''
  const lines = text.split('\n').filter((l) => l.trim() && !l.trim().startsWith('#'))
  return lines.length ? `已配置 ${lines.length} 条` : '未配置'
})

/** 服务检测的状态词交给 PanelStatus 归一；装没装、跑没跑是三件不同的事 */
function toolStatus(t: ToolItem) {
  if (t.running) return 'running'
  // 已安装但没在跑是「需要留意」，不是「坏了」，所以用警告色而不是危险色
  if (t.installed) return 'installed'
  return 'unknown'
}

function toolStatusText(t: ToolItem) {
  if (t.running) return '运行中'
  if (t.installed) return '已停止'
  return '未安装'
}

type SettingField = 'dns' | 'hostname' | 'timeZone' | 'ntp'
const settingOpen = ref(false)
const settingField = ref<SettingField>('dns')
const settingDraft = ref('')
const settingError = ref('')
let settingHostId: number | null = null
const settingLabels = { dns: 'DNS', hostname: '主机名', timeZone: '时区', ntp: 'NTP 服务器' }
const settingLabel = computed(() => settingLabels[settingField.value])
const settingPlaceholder = computed(() => ({
  dns: 'IP 地址，用逗号分隔（最多 3 个）',
  hostname: '字母、数字、点或短横线，最多 63 个字符',
  timeZone: '例如 Asia/Shanghai 或 UTC',
  ntp: '例如 pool.ntp.org 或 192.168.1.1',
})[settingField.value])

function openSetting(field: SettingField) {
  if (!hostId.value || acting.value || !info.value) return
  settingHostId = hostId.value
  settingField.value = field
  settingDraft.value = field === 'dns' ? info.value.dns.join(',') : info.value[field]
  settingError.value = ''
  settingOpen.value = true
}

async function saveSetting() {
  if (writeBlocked.value) return
  if (!settingOpen.value || !settingHostId || settingHostId !== hostId.value || acting.value) return
  const value = settingDraft.value.trim()
  const field = settingField.value
  if (!value) {
    settingError.value = `请填写${settingLabel.value}`
    return
  }
  if (field === 'hostname' && !/^[A-Za-z0-9][A-Za-z0-9.-]{0,62}$/.test(value)) {
    settingError.value = '主机名须以字母或数字开头，仅含字母、数字、点或短横线，最多 63 个字符'
    return
  }
  if (field === 'timeZone' && !/^[A-Za-z][A-Za-z0-9_+/-]{0,63}$/.test(value)) {
    settingError.value = '时区格式不正确，例如 Asia/Shanghai 或 UTC'
    return
  }
  const targetId = settingHostId
  acting.value = true
  try {
    const save = { dns: setDns, hostname: setHostname, timeZone: setTimeZone, ntp: setNtp }[field]
    const r = await save(targetId, value)
    if (r.code !== 0) throw new Error(r.message || '修改失败')
    settingOpen.value = false
    await verifyDevice(targetId, settingLabel.value + '已修改')
  } catch (e) {
    settingError.value = toErrorText(e, '修改失败')
  } finally {
    acting.value = false
  }
}

const writeBlocked = computed(() => currentHost.value?.canWriteManaged === false)
const canManageHost = computed(() => currentHost.value?.canManage !== false)

const passwordOpen = ref(false)
const passwordUser = ref('')
const passwordDraft = ref('')
const passwordRepeat = ref('')
const passwordError = ref('')
let passwordHostId: number | null = null
function openPassword() {
  if (!hostId.value || acting.value || !canManageHost.value) return
  passwordHostId = hostId.value
  passwordUser.value = hosts.value.find(host => host.id === hostId.value)?.username ?? ''
  passwordDraft.value = ''
  passwordRepeat.value = ''
  passwordError.value = ''
  passwordOpen.value = true
}
function clearPassword() {
  passwordDraft.value = ''
  passwordRepeat.value = ''
  passwordError.value = ''
}
async function savePassword() {
  if (writeBlocked.value) return
  if (!passwordOpen.value || !passwordHostId || passwordHostId !== hostId.value || acting.value) return
  if (!passwordUser.value.trim() || passwordDraft.value.length < 8 || passwordDraft.value.length > 128) {
    passwordError.value = '请填写系统用户名和 8~128 个字符的新密码'
    return
  }
  if (passwordDraft.value !== passwordRepeat.value) {
    passwordError.value = '两次输入的密码不一致'
    return
  }
  acting.value = true
  try {
    const r = await changeSystemPassword(passwordHostId, passwordUser.value.trim(), passwordDraft.value)
    if (r.code !== 0) throw new Error(r.message || '修改系统密码失败')
    passwordOpen.value = false
    clearPassword()
    ElMessage.success('系统密码已修改')
  } catch (e) {
    passwordError.value = toErrorText(e, '修改系统密码失败')
  } finally {
    acting.value = false
  }
}

const swapOpen = ref(false)
const swapLoading = ref(false)
const swapInfo = ref<SwapInfo | null>(null)
const swapDraft = ref('0')
const swapError = ref('')
let swapHostId: number | null = null
let swapVersion = 0
function formatBytes(bytes: number) {
  return bytes >= 1024 ** 3 ? `${(bytes / 1024 ** 3).toFixed(1)} GB` : `${Math.round(bytes / 1024 ** 2)} MB`
}
async function openSwap() {
  if (!hostId.value || acting.value) return
  const targetId = hostId.value
  const version = ++swapVersion
  swapHostId = targetId
  swapOpen.value = true
  swapInfo.value = null
  swapError.value = ''
  swapLoading.value = true
  try {
    const r = await getSwap(targetId)
    if (version !== swapVersion || !swapOpen.value) return
    if (r.code !== 0 || !r.data) throw new Error(r.message || '读取 Swap 配置失败')
    swapInfo.value = r.data
    swapDraft.value = String(r.data.managedSizeMb)
  } catch (e) {
    if (version === swapVersion) swapError.value = toErrorText(e, '读取 Swap 配置失败')
  } finally {
    if (version === swapVersion) swapLoading.value = false
  }
}
async function saveSwap() {
  if (writeBlocked.value) return
  if (!swapOpen.value || !swapHostId || swapHostId !== hostId.value || !swapInfo.value || acting.value || swapLoading.value) return
  const size = Number(swapDraft.value)
  if (!/^\d+$/.test(swapDraft.value) || !Number.isInteger(size) || (size !== 0 && (size < 64 || size > 32768))) {
    swapError.value = '容量须为 64~32768 MB 的整数，填 0 关闭平台 Swap'
    return
  }
  const targetId = swapHostId
  acting.value = true
  try {
    const r = await setSwap(targetId, size)
    if (r.code !== 0) throw new Error(r.message || '设置 Swap 失败')
    swapOpen.value = false
    await verifyDevice(targetId, 'Swap 已更新')
  } catch (e) {
    swapError.value = toErrorText(e, '设置 Swap 失败')
  } finally {
    acting.value = false
  }
}

async function doSyncTime() {
  if (writeBlocked.value) return
  if (!hostId.value || acting.value) return
  const targetId = hostId.value
  acting.value = true
  syncing.value = true
  try {
    const r = await syncTime(targetId)
    if (r.code !== 0) throw new Error(r.message || '同步失败')
    await verifyDevice(targetId, '时间同步成功')
  } catch (e) {
    ElMessage.error(toErrorText(e, '同步失败'))
  } finally {
    acting.value = false
    syncing.value = false
  }
}

async function loadCleanup() {
  if (!hostId.value || cleanupLoading.value) return
  cleanupSelection.value = []
  const targetId = hostId.value
  const version = ++cleanupVersion
  cleanupLoading.value = true
  cleanupError.value = ''
  try {
    const r = await getCleanup(targetId)
    if (version !== cleanupVersion || hostId.value !== targetId) return
    if (r.code !== 0) {
      cleanupError.value = r.message || '读取磁盘占用失败'
      return
    }
    cleanupItems.value = r.data ?? []
    cleanupSelection.value = []
    cleanupLoaded.value = true
  } catch (e) {
    if (version === cleanupVersion && hostId.value === targetId) {
      cleanupError.value = toErrorText(e, '读取磁盘占用失败')
    }
  } finally {
    if (version === cleanupVersion) cleanupLoading.value = false
  }
}

function reloadCleanup() {
  cleanupError.value = ''
  cleanupLoaded.value = false
  void loadCleanup()
}

async function loadTools() {
  if (!hostId.value || toolsLoading.value) return
  const targetId = hostId.value
  const version = ++toolsVersion
  toolsLoading.value = true
  toolsError.value = ''
  try {
    const r = await getTools(targetId)
    if (version !== toolsVersion || hostId.value !== targetId) return
    if (r.code !== 0) {
      toolsError.value = r.message || '检测服务失败'
      return
    }
    tools.value = r.data ?? []
    toolsLoaded.value = true
  } catch (e) {
    if (version === toolsVersion && hostId.value === targetId) {
      toolsError.value = toErrorText(e, '检测服务失败')
    }
  } finally {
    if (version === toolsVersion) toolsLoading.value = false
  }
}

function reloadTools() {
  toolsError.value = ''
  toolsLoaded.value = false
  void loadTools()
}

function switchTab(next: Tab) {
  tab.value = next
  if (next === 'quick' && !info.value && !loading.value) void load()
  if (next !== 'quick' && next !== 'clean' && !toolsLoaded.value) void loadTools()
}

function refreshCurrent() {
  if (acting.value) return
  if (tab.value === 'quick') void load()
  else if (tab.value === 'clean') void loadCleanup()
  else void loadTools()
}

/** 页签组件只认字符串，切换时仍要走 switchTab 的懒加载 */
const tabModel = computed({
  get: () => tab.value as string,
  set: (v: string) => switchTab(v as Tab),
})

/** 换主机后，旧主机扫过的数据不能留着冒充新主机；紧接着重扫当前页签 */
async function onSelectHost(id: number) {
  if (acting.value || id === hostId.value || !hosts.value.some(h => h.id === id)) return
  resetDialogs()
  // 先把上一台的加载态与序号作废：否则在途的旧请求会让新主机这一轮被 loading 早退挡住
  cleanupVersion += 1
  toolsVersion += 1
  cleanupLoading.value = false
  toolsLoading.value = false
  cleanupLoaded.value = false
  toolsLoaded.value = false
  cleanupItems.value = []
  cleanupSelection.value = []
  tools.value = []
  cleanupError.value = ''
  toolsError.value = ''
  loadVersion += 1
  loading.value = false
  info.value = null
  error.value = ''
  await selectHost(id)
}

const cleanupConfirmOpen = ref(false)
const cleanupConfirmItems = ref<CleanupItem[]>([])
let cleanupHostId: number | null = null
function confirmCleanup() {
  if (!hostId.value || acting.value || cleanupLoading.value || cleanupError.value || !cleanupSelection.value.length) return
  cleanupHostId = hostId.value
  const names = new Set(cleanupSelection.value.map(item => item.name))
  cleanupConfirmItems.value = cleanupItems.value.filter(row => row.cleanable && names.has(row.name))
  if (!cleanupConfirmItems.value.length) return
  cleanupConfirmOpen.value = true
}

async function doClean() {
  if (writeBlocked.value) return
  if (!cleanupConfirmOpen.value || !cleanupHostId || cleanupHostId !== hostId.value || acting.value) return
  const targetId = cleanupHostId
  const completed: string[] = []
  acting.value = true
  try {
    for (const item of cleanupConfirmItems.value) {
      const r = await cleanTarget(targetId, item.name)
      if (r.code !== 0) throw new Error(r.message || `${item.label}清理失败`)
      completed.push(item.label)
    }
    ElMessage.success('清理完成')
  } catch (e) {
    ElMessage.error((completed.length ? `${completed.join('、')}已清理；` : '') + toErrorText(e, '清理失败'))
  } finally {
    cleanupConfirmOpen.value = false
    if (hostId.value === targetId) await loadCleanup()
    acting.value = false
  }
}

const toolActionLabels: Record<ToolAction, string> = { install: '安装', start: '启动', stop: '停止', restart: '重启' }
const toolConfirmOpen = ref(false)
const toolActionError = ref('')
const pendingTool = ref<{ hostId: number; item: ToolItem; action: ToolAction } | null>(null)
function confirmTool(action: ToolAction) {
  if (!hostId.value || acting.value || !selectedTool.value) return
  pendingTool.value = { hostId: hostId.value, item: selectedTool.value, action }
  toolActionError.value = ''
  toolConfirmOpen.value = true
}

async function executeTool() {
  if (writeBlocked.value) return
  if (!toolConfirmOpen.value || !pendingTool.value || pendingTool.value.hostId !== hostId.value || pendingTool.value.item.unit !== selectedTool.value?.unit || acting.value) return
  const { hostId: targetId, item, action } = pendingTool.value
  acting.value = true
  try {
    const r = await operateTool(targetId, item.unit, action)
    if (r.code !== 0) throw new Error(r.message || `${toolActionLabels[action]}失败`)
    ElMessage.success(`${toolActionLabels[action]}完成`)
    toolConfirmOpen.value = false
  } catch (e) {
    toolActionError.value = toErrorText(e, `${toolActionLabels[action]}失败`)
  } finally {
    if (hostId.value === targetId) await loadTools()
    acting.value = false
  }
}

const hostsOpen = ref(false)
const hostsDraft = ref('')

function openHosts() {
  if (!info.value || acting.value) return
  hostsDraft.value = info.value?.hostsFile ?? ''
  hostsOpen.value = true
}

async function saveHosts() {
  if (writeBlocked.value) return
  const targetId = hostId.value, version = scopeVersion, content = hostsDraft.value
  if (!targetId || !hostsOpen.value || acting.value) return
  try {
    await ElMessageBox.confirm(
      '保存后将覆盖「' + currentHost.value?.name + '」上的 /etc/hosts。确认保存？',
      '确认修改 hosts',
      { confirmButtonText:'保存', cancelButtonText:'取消', type:'warning' },
    )
  } catch { return }
  if (!hostsOpen.value || version !== scopeVersion || targetId !== hostId.value || content !== hostsDraft.value || acting.value) return
  acting.value = true
  try {
    const r = await writeHosts(targetId, content)
    if (r.code !== 0) throw new Error(r.message || '保存失败')
    hostsOpen.value = false
    await verifyDevice(targetId, 'hosts 已保存')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally { acting.value = false }
}

async function verifyDevice(id: number, success: string) {
  if (id !== hostId.value) return
  if (await load()) ElMessage.success(success)
  else if (id === hostId.value && error.value) ElMessage.warning(success + '，回读失败，请刷新后核对')
}

function resetDialogs() {
  scopeVersion++
  swapVersion++
  settingOpen.value = hostsOpen.value = passwordOpen.value = swapOpen.value = false
  toolConfirmOpen.value = cleanupConfirmOpen.value = false
  settingHostId = passwordHostId = swapHostId = cleanupHostId = null
  pendingTool.value = null
  settingDraft.value = hostsDraft.value = ''
  cleanupConfirmItems.value = []
  clearPassword()
}
onDeactivated(resetDialogs)
onBeforeUnmount(resetDialogs)

function askAboutSettings() {
  if (!hostId.value || !info.value || loading.value || acting.value || error.value) return
  const facts = {
    DNS服务器数: info.value.dns.length, Hosts映射行数: info.value.hostsFile.split('\n').filter(s => s.trim() && !s.trim().startsWith('#')).length,
    系统时区: info.value.timeZone || '未读到', 配置了校时源: Boolean(info.value.ntp), Swap字节数: info.value.swapBytes,
  }
  void router.push(resourceChat({hostId:hostId.value}, '请根据以下主机设置摘要解释可核对的配置项，给出只读检查建议。\n'+JSON.stringify(facts)))
}
</script>

<template>
  <div class="sk-page toolbox-page">
    <ResourceHeading title="工具箱">
      <template #meta><span v-if="currentHost">{{ currentHost.name }}<template v-if="currentHost.username"> · {{ currentHost.username }}</template></span></template>
      <template #actions>
        <HostSelect
          :model-value="hostId"
          :hosts="hosts"
          :disabled="hostsLoading || acting"
          :loading="hostsLoading"
          @change="onSelectHost"
        />
        <button class="sk-btn" :disabled="!hostId || acting || loading || cleanupLoading || toolsLoading" @click="refreshCurrent">刷新</button>
      </template>
      <template #tabs>
        <ModuleTabs v-model="tabModel" :tabs="TABS" aria-label="工具箱功能" />
      </template>
    </ResourceHeading>
    <p v-if="writeBlocked" class="notice" role="status">当前主机的托管写入已关闭或未授权，可继续查看。</p>
    <div class="sk-body tb-body">
      <PanelState v-if="hostsLoading" kind="loading" title="正在加载主机列表…" />

      <PanelState
        v-else-if="hostsError"
        kind="error"
        title="主机列表加载失败"
        :message="hostsError"
        @retry="reloadHosts"
      />

      <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，可管理网络、时间和系统服务。" icon="server">
        <HostSetupLink />
      </PanelState>

      <template v-else-if="error && tab === 'quick'">
        <HostCredentialAlert v-if="credentialBroken" :message="error" :host-id="hostId" />
        <PanelState v-else kind="error" :target-host="hostId" title="读取主机配置失败" :message="error" @retry="load" />
      </template>

      <PanelState v-else-if="loading && tab === 'quick'" kind="loading" title="正在读取主机配置…" />

      <template v-else-if="info && tab === 'quick'">
        <section class="tb-settings">
          <header class="tb-workhead">
            <div><h2>主机基础配置</h2><small>读取于 {{ sampledAt }}</small></div>
            <button class="sk-btn sk-btn-ai" :disabled="acting" @click="askAboutSettings">AI 核对系统设置</button>
          </header>
          <div class="tb-form">
            <section class="tb-group"><h3><NavIcon name="host" :size="16" />网络与名称</h3>
              <dl>
                <div><dt>主机名</dt><dd>{{ info.hostname || '未读到' }}</dd><button class="link-btn" aria-label="设置主机名" :disabled="writeBlocked || acting" @click="openSetting('hostname')">编辑</button></div>
                <div><dt>DNS</dt><dd>{{ dnsText }}</dd><button class="link-btn" aria-label="设置 DNS" :disabled="writeBlocked || acting" @click="openSetting('dns')">编辑</button></div>
                <div><dt>Hosts</dt><dd>{{ hostsSummary }}</dd><button class="link-btn" aria-label="编辑 Hosts" :disabled="writeBlocked || acting" @click="openHosts">编辑</button></div>
              </dl>
            </section>
            <section class="tb-group"><h3><NavIcon name="config" :size="16" />时间设置</h3>
              <dl>
                <div><dt>系统时区</dt><dd>{{ info.timeZone || '未读到' }}</dd><button class="link-btn" aria-label="设置系统时区" :disabled="writeBlocked || acting" @click="openSetting('timeZone')">编辑</button></div>
                <div><dt>NTP 服务器</dt><dd>{{ info.ntp || '未配置' }}</dd><button class="link-btn" aria-label="设置 NTP 服务器" :disabled="writeBlocked || acting" @click="openSetting('ntp')">编辑</button></div>
                <div><dt>服务器时间</dt><dd>{{ info.localTime || '未读到' }}</dd><button class="link-btn" :disabled="writeBlocked || acting" @click="doSyncTime">{{ syncing ? '同步中…' : '同步' }}</button></div>
              </dl>
            </section>
            <section class="tb-group"><h3><NavIcon name="toolbox" :size="16" />系统维护</h3><p class="muted">软件安装使用 apt，服务管理需要 systemd。请先确认目标主机支持相应命令。</p>
              <dl>
                <div><dt>交换空间</dt><dd>{{ swapText }}</dd><button class="link-btn" aria-label="设置 Swap" :disabled="writeBlocked || acting" @click="openSwap">管理 Swap</button></div>
                <div><dt>系统密码</dt><dd>{{ currentHost?.username || '目标账号' }}</dd><button v-if="canManageHost" class="link-btn" aria-label="设置系统密码" :disabled="writeBlocked || acting" @click="openPassword">修改密码</button><span v-else class="tb-readonly-hint">仅团队管理员可修改</span></div>
              </dl>
            </section>
          </div>
        </section>
      </template>

      <PanelCard
        v-else-if="tab === 'clean'"
        toolbar
        flush
      >
        <template #leading><h2 class="tb-title">磁盘占用扫描</h2></template>
        <template #actions>
          <button class="sk-btn" :class="{'sk-btn-primary':!cleanupLoaded}" :disabled="acting || !hostId || cleanupLoading" @click="loadCleanup">{{ cleanupLoading ? '扫描中…' : cleanupLoaded ? '重新扫描' : '开始扫描' }}</button>
          <button v-if="cleanupSelection.length && !cleanupError" class="sk-btn sk-btn-primary" :disabled="writeBlocked || acting || cleanupLoading" @click="confirmCleanup">清理所选</button>
        </template>
        <PanelState v-if="cleanupError" kind="error" :target-host="hostId" title="读取磁盘占用失败" :message="cleanupError" @retry="reloadCleanup" />
        <p v-else-if="cleanupLoading" role="status" class="tb-empty">正在读取当前主机的占用…</p>
        <div v-else-if="!cleanupLoaded" class="tb-clean-start">
          <dl><div><dt>可清理</dt><dd>软件包缓存 · 过期系统日志</dd></div><div><dt>仅查看</dt><dd>日志目录 · 临时目录 · Docker 占用</dd></div></dl>
        </div>
        <div v-else-if="cleanupItems.length" class="tb-scan">
          <div v-for="row in cleanupItems" :key="row.name" class="tb-scan-row">
            <label><input v-model="cleanupSelection" type="checkbox" :value="row" :disabled="!row.cleanable || acting" />{{ row.label }}</label>
            <strong>{{ row.size || '未读到' }}</strong><small>{{ row.cleanable ? '可清理' : '仅查看' }}</small>
          </div>
        </div><p v-else class="tb-empty">未读到磁盘占用</p>
      </PanelCard>

      <PanelCard v-else :title="serviceLabel" class="tb-service-card">
        <template #actions><button class="sk-btn" :disabled="acting || toolsLoading || !hostId" @click="loadTools">{{ toolsLoading ? '检测中…' : '重新检测' }}</button></template>
        <PanelState v-if="toolsError" kind="error" :target-host="hostId" title="检测服务失败" :message="toolsError" @retry="reloadTools" />
        <PanelState v-else-if="toolsLoading" kind="loading" title="正在读取服务状态…" />
        <div v-else-if="selectedTool" class="tb-service" :class="{'tb-service-empty':!selectedTool.installed}">
          <div class="tb-service-status">
            <strong>{{ serviceName }}</strong><PanelStatus :status="toolStatus(selectedTool)" :label="toolStatusText(selectedTool)" />
            <small>{{ selectedTool.unit }}.service</small>
          </div>
          <div class="tb-service-actions">
            <button v-if="!selectedTool.installed" class="sk-btn sk-btn-primary" :disabled="writeBlocked || acting" @click="confirmTool('install')">安装</button>
            <template v-else>
              <button v-if="!selectedTool.running" class="sk-btn sk-btn-primary" :disabled="writeBlocked || acting" @click="confirmTool('start')">启动</button>
              <button v-else class="sk-btn" :disabled="writeBlocked || acting" @click="confirmTool('stop')">停止</button>
              <button class="sk-btn" :disabled="writeBlocked || acting" @click="confirmTool('restart')">重启</button>
            </template>
          </div>
        </div>
        <PanelState v-else kind="error" title="未读取到该服务的状态" @retry="reloadTools" />
      </PanelCard>
    </div>

    <el-dialog v-model="passwordOpen" title="修改系统密码" width="min(520px,94vw)" align-center append-to-body :close-on-click-modal="!acting" :close-on-press-escape="!acting" :show-close="!acting" @closed="clearPassword">
      <p class="tb-target">目标主机 · {{ currentHost?.name }}</p>
      <form id="toolbox-password-form" class="tb-dialog-form" @submit.prevent="savePassword">
        <p class="tb-confirm-message">修改 SSH 登录账号的密码时，平台会同步更新连接凭据</p>
        <el-input v-model="passwordUser" aria-label="系统用户名" placeholder="系统用户名" :disabled="acting" autocomplete="off" />
        <el-input v-model="passwordDraft" aria-label="新系统密码" placeholder="新密码（8~128 个字符）" type="password" show-password :disabled="acting" autocomplete="new-password" />
        <el-input v-model="passwordRepeat" aria-label="确认新系统密码" placeholder="再次输入新密码" type="password" show-password :disabled="acting" autocomplete="new-password" />
        <el-alert v-if="passwordError" :title="passwordError" type="error" :closable="false" />
      </form>
      <template #footer>
        <el-button :disabled="acting" @click="passwordOpen = false">取消</el-button>
        <el-button type="primary" native-type="submit" form="toolbox-password-form" :loading="acting">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="swapOpen" title="Swap 设置" width="min(720px,94vw)" align-center append-to-body :close-on-click-modal="!acting" :close-on-press-escape="!acting" :show-close="!acting">
      <p class="tb-target">目标主机 · {{ currentHost?.name }}</p>
      <PanelState v-if="swapLoading" kind="loading" title="正在读取 Swap 配置…" />
      <template v-if="swapInfo && !swapLoading">
        <div class="tb-swap-stats">
          <div><span>总量</span><strong>{{ formatBytes(swapInfo.totalBytes) }}</strong></div>
          <div><span>已用</span><strong>{{ formatBytes(swapInfo.usedBytes) }}</strong></div>
          <div><span>可用</span><strong>{{ formatBytes(swapInfo.freeBytes) }}</strong></div>
        </div>
        <el-table :data="swapInfo.items" max-height="240">
          <el-table-column prop="path" label="现有交换空间" min-width="200" />
          <el-table-column label="容量" width="110"><template #default="{ row }">{{ formatBytes(row.sizeBytes) }}</template></el-table-column>
          <el-table-column label="归属" width="100"><template #default="{ row }">{{ row.managed ? '平台创建' : '系统现有' }}</template></el-table-column>
        </el-table>
        <form id="toolbox-swap-form" class="tb-dialog-form tb-swap-form" @submit.prevent="saveSwap">
          <p class="tb-confirm-message">仅调整平台创建的 Swap 文件；填 0 关闭，系统现有交换空间保留</p>
          <el-input :model-value="swapInfo.managedPath" aria-label="平台 Swap 路径" readonly />
          <el-input v-model="swapDraft" aria-label="平台 Swap 容量" placeholder="容量（MB），0 表示关闭" inputmode="numeric" :disabled="acting"><template #append>MB</template></el-input>
          <span class="tb-hold">磁盘可用空间 {{ formatBytes(swapInfo.availableBytes) }}</span>
        </form>
      </template>
      <el-alert v-if="swapError" :title="swapError" type="error" :closable="false" />
      <template #footer>
        <el-button :disabled="acting" @click="swapOpen = false">取消</el-button>
        <el-button type="primary" native-type="submit" form="toolbox-swap-form" :loading="acting" :disabled="swapLoading || !swapInfo">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="toolConfirmOpen" :title="pendingTool ? `${toolActionLabels[pendingTool.action]}${pendingTool.item.label}` : ''" width="min(520px,94vw)" align-center append-to-body :close-on-click-modal="!acting" :close-on-press-escape="!acting" :show-close="!acting">
      <p class="tb-target">目标主机 · {{ currentHost?.name }}</p>
      <p v-if="pendingTool" class="tb-confirm-message">
        {{ pendingTool.action === 'install' ? '将通过 apt 安装该软件及依赖，安装过程可能启动服务。' : pendingTool.action === 'stop' ? '停止后，由该服务提供的功能将暂时不可用。' : pendingTool.action === 'restart' ? '服务将短暂中断，随后重新启动。' : '将在所选主机上启动该服务。' }}
      </p>
      <el-alert v-if="toolActionError" :title="toolActionError" type="error" :closable="false" />
      <template #footer>
        <el-button :disabled="acting" @click="toolConfirmOpen = false">取消</el-button>
        <el-button type="primary" :loading="acting" :disabled="writeBlocked" @click="executeTool">{{ acting ? '执行中…' : pendingTool ? toolActionLabels[pendingTool.action] : '确认' }}</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="cleanupConfirmOpen" title="清理所选项目" width="min(520px,94vw)" align-center append-to-body :close-on-click-modal="!acting" :close-on-press-escape="!acting" :show-close="!acting">
      <p class="tb-target">目标主机 · {{ currentHost?.name }}</p>
      <p v-for="item in cleanupConfirmItems" :key="item.name" class="tb-confirm-message">{{ item.name === 'journal' ? '系统日志：保留最近 7 天，更早的日志将被删除。' : '软件包缓存：清空 apt 下载缓存，不影响已安装的软件。' }}</p>
      <template #footer>
        <el-button :disabled="acting" @click="cleanupConfirmOpen = false">取消</el-button>
        <el-button type="primary" :loading="acting" :disabled="writeBlocked" @click="doClean">清理</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="settingOpen" :title="`修改${settingLabel}`" width="min(520px,94vw)" align-center append-to-body
      :close-on-click-modal="!acting" :close-on-press-escape="!acting" :show-close="!acting"
    >
      <p class="tb-target">目标主机 · {{ currentHost?.name }}</p>
      <form id="toolbox-setting-form" @submit.prevent="saveSetting">
        <p v-if="settingField === 'dns'" class="tb-setting-note">保存将覆盖 /etc/resolv.conf 中的 DNS 配置</p>
        <p v-if="settingField === 'ntp'" class="tb-setting-note">用于此主机下一次单次时间同步</p>
        <el-form-item :error="settingError" class="tb-setting-field">
          <el-input v-model="settingDraft" :aria-label="settingLabel" :placeholder="settingPlaceholder" :aria-invalid="!!settingError" :disabled="acting" :spellcheck="false" @input="settingError = ''" />
        </el-form-item>
      </form>
      <template #footer>
        <el-button :disabled="acting" @click="settingOpen = false">取消</el-button>
        <el-button type="primary" native-type="submit" form="toolbox-setting-form" :loading="acting">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="hostsOpen" title="编辑 /etc/hosts" width="min(720px, 92vw)" align-center append-to-body :close-on-click-modal="!acting" :close-on-press-escape="!acting" :show-close="!acting">
      <p class="tb-target">目标主机 · {{ currentHost?.name }}</p>
      <p class="tb-note">整体覆盖目标机的 /etc/hosts，请确认内容后再保存。</p>
      <el-input v-model="hostsDraft" aria-label="Hosts 文件内容" type="textarea" :rows="16" spellcheck="false" />
      <template #footer>
        <el-button :disabled="acting" @click="hostsOpen = false">取消</el-button>
        <el-button type="primary" :loading="acting" :disabled="writeBlocked" @click="saveHosts">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.toolbox-page { container: toolbox / inline-size; display:grid; grid-auto-rows:max-content; align-content:start; min-width:0; overflow-y:auto; gap:10px; }
.tb-body { min-width:0; }
.toolbox-page :deep(.resource-actions select) { max-width:100%; min-height:32px; width:200px; padding:4px 9px; border:1px solid var(--border-strong); background:var(--bg-input); border-radius:var(--r-sm); font:inherit; color:var(--text); }
.tb-settings { min-width:0; background:var(--bg-card); border:1px solid var(--card-border); border-radius:var(--r-md); }
.tb-workhead,.tb-service { display:flex; justify-content:space-between; flex-wrap:wrap; align-items:center; gap:8px 14px; padding:14px 18px; }
.tb-workhead { border-bottom:1px solid var(--border); }
.tb-workhead > div,.tb-group h3,.tb-service-status,.tb-service-actions { display:flex; flex-wrap:wrap; align-items:center; gap:7px 10px; }
.tb-workhead h2,.tb-title,.tb-group h3 { margin:0; font-size:var(--fs-base); }
.tb-workhead small,.tb-service small,.tb-scan-row small,.tb-target,.tb-hold,.tb-note { color:var(--text-muted); font-size:var(--fs-sm); }
.tb-form { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:14px; padding:16px; }
.tb-group { min-width:0; border:1px solid var(--card-border); border-radius:var(--r-sm); }
.tb-group:last-child { grid-column:1/-1; }
.tb-group:last-child dl { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); column-gap:20px; }
.tb-group h3 { background:var(--bg-subtle); padding:10px 14px; }
.tb-group h3 :deep(svg) { color:var(--accent); }
.tb-form dl,.tb-clean-start dl { margin:0; }
.tb-form dl > div { display:grid; grid-template-columns:minmax(76px,.62fr) minmax(0,1fr) auto; align-items:center; gap:8px; padding:6px 14px; min-height:42px; border-top:1px solid var(--border); }
.tb-form dt,.tb-clean-start dt { color:var(--text-muted); }
.tb-form dd,.tb-clean-start dd { margin:0; overflow-wrap:anywhere; }
.tb-form dd { font:var(--fs-sm) var(--font-mono); }
.tb-form .link-btn { min-height:28px; white-space:nowrap; }
.tb-readonly-hint { font-size:var(--fs-xs, 12px); color:var(--text-muted); white-space:nowrap; }
.tb-clean-start dl,.tb-scan-row { padding:10px 16px; }
.tb-clean-start dl > div { display:flex; flex-wrap:wrap; gap:8px 18px; padding:7px 0; }
.tb-scan-row { display:grid; grid-template-columns:minmax(120px,1fr) minmax(80px,1.2fr) auto; align-items:baseline; gap:10px; border-top:1px solid var(--border); }
.tb-scan-row label { display:inline-flex; gap:10px; align-items:center; }.tb-scan-row input { accent-color:var(--accent); flex:none; }
.tb-scan-row strong { overflow-wrap:anywhere; font-variant-numeric:tabular-nums; }
.tb-empty { margin:0; padding:14px 18px; color:var(--text-muted); }
.tb-service { padding:10px 0; }.tb-service-status small { flex-basis:100%; }.tb-service-status strong { font-size:var(--fs-lg); }
.tb-dialog-form { display:grid; gap:12px; }.tb-confirm-message,.tb-setting-note { margin:0 0 12px; color:var(--text); }.tb-target { margin:0 0 12px; }
.tb-swap-stats { display:flex; flex-wrap:wrap; gap:12px 24px; margin-bottom:12px; }.tb-swap-stats > div { display:grid; gap:4px; }.tb-swap-stats span { color:var(--text-muted); }.tb-swap-form { margin:15px 0; }
@container toolbox (max-width:760px) { .tb-form { grid-template-columns:minmax(0,1fr); padding:10px; gap:10px; }.tb-group:last-child dl { display:block; } }
@container toolbox (max-width:400px) { .tb-workhead { padding:10px; }.tb-form dl > div { grid-template-columns:minmax(0,1fr) auto; gap:3px 8px; padding:8px; }.tb-form dt { grid-column:1/-1; }.tb-scan-row { grid-template-columns:minmax(0,1fr) auto; }.tb-scan-row label { grid-column:1/-1; }.tb-service { gap:10px; } }
@media(pointer:coarse) { .tb-form .link-btn,.tb-scan-row label { min-height:44px; } }
</style>

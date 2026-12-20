<script setup lang="ts">
import HostSetupLink from '@/components/HostSetupLink.vue'
import { computed, onScopeDispose, ref, watch } from 'vue'
import { toErrorText, type ApiResult } from '@/api/http'
import { useHostSelector } from '@/composables/useHostSelector'
import { getHostLogsParsed, type HostLogLine } from '@/api/hostlog'
import {
  getSshManagementState, operateSshService, updateSshSetting, getSshConfig, saveSshConfig,
  listSshKeys, createSshKey, deleteSshKey, getSshPrivateKey, getSshAuthorizedKeys,
  saveSshAuthorizedKeys, listSshSessions, disconnectSshSession,
  type SshManagementState, type SshServiceOperation, type SshFile, type SshKey, type SshKeys, type SshSession,
} from '@/api/sshd'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import { useRouter } from 'vue-router'
import { resourceChat } from '@/utils/resourceChat'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import HostCredentialAlert from '@/components/HostCredentialAlert.vue'
import { isCredentialError } from '@/utils/credentialError'

const router = useRouter()
const panel = ref('config')
const mode = ref('base')
const state = ref<SshManagementState | null>(null)
const loading = ref(false)
const error = ref('')
const busy = ref(false)
const needsReload = ref(false)
const submitted = ref('')
const sectionLoading = ref(false)
const sectionError = ref('')
const keyword = ref('')
const configFile = ref<SshFile | null>(null)
const sessions = ref<SshSession[]>([])
const logs = ref<HostLogLine[]>([])
let epoch = 0
let stateRequest = 0
let sectionRequest = 0
let dialogRequest = 0
let refreshTimer: ReturnType<typeof setTimeout> | undefined

function unwrap<T>(result: ApiResult<T>): T {
  if (result.code !== 0 || result.data == null) throw new Error(result.message || 'SSH 操作失败')
  return result.data
}
function clearTarget() {
  loading.value = sectionLoading.value = dialogLoading.value = false
  ++epoch
  clearTimeout(refreshTimer)
  panel.value = 'config'
  mode.value = 'base'
  state.value = null
  needsReload.value = false
  submitted.value = ''
  busy.value = false
  settingOpen.value = keysOpen.value = authorizedOpen.value = createOpen.value = false
  configFile.value = null
  sessions.value = []
  logs.value = []
  keys.value = authorized.value = null
}
const { hosts, hostId, currentHost, selectHost, hostsLoading, hostsError, reloadHosts } = useHostSelector(load, { page: 'ssh-management' })
watch(hostId, clearTarget, {flush:'sync'})
const canManageHost = computed(() => currentHost.value?.canManage !== false)
onScopeDispose(() => { ++epoch; clearTimeout(refreshTimer) })

async function load() {
  const id = hostId.value, version = epoch, request = ++stateRequest
  if (!id) return
  loading.value = true
  error.value = ''
  try {
    const data = unwrap(await getSshManagementState(id))
    if (version === epoch && request === stateRequest) {
      state.value = data && typeof data === 'object' && !Array.isArray(data)
        ? { ...data, config: Array.isArray(data.config) ? data.config : [] }
        : null
      submitted.value = ''
    }
  } catch (e) {
    if (version === epoch && request === stateRequest) { state.value = null; error.value = toErrorText(e, '读取 SSH 状态失败') }
  } finally {
    if (version === epoch && request === stateRequest) loading.value = false
  }
}
function cfg(key: string) {
  return state.value?.config?.filter(row => row.key === key).map(row => row.value).join(', ') || '—'
}
const rootText = computed(() => ({ yes: '允许 SSH 登录', no: '禁止 SSH 登录',
  'prohibit-password': '仅允许密钥登录', 'forced-commands-only': '仅允许指定命令' })[cfg('permitrootlogin')] || cfg('permitrootlogin'))
const running = computed(() => state.value?.active === 'active')
const filteredSessions = computed(() => sessions.value.filter(row =>
  [row.user, row.address, row.terminal].some(text => text.includes(keyword.value.trim()))))
const filteredLogs = computed(() => logs.value.filter(row =>
  [row.time, row.message].some(text => text.includes(keyword.value.trim()))))

async function loadSection() {
  const id = hostId.value, version = epoch, request = ++sectionRequest
  if (!id) return
  sectionLoading.value = true
  sectionError.value = ''
  try {
    if (panel.value === 'config' && mode.value === 'all') {
      const data = unwrap(await getSshConfig(id))
      if (version === epoch && request === sectionRequest) configFile.value = data
    } else if (panel.value === 'sessions') {
      const data = unwrap(await listSshSessions(id))
      if (version === epoch && request === sectionRequest) sessions.value = data.items
    } else if (panel.value === 'logs') {
      const data = unwrap(await getHostLogsParsed(id, { type: 'ssh', lines: 200 }))
      if (version === epoch && request === sectionRequest) logs.value = data.items
    }
  } catch (e) {
    if (version === epoch && request === sectionRequest) sectionError.value = toErrorText(e, '读取失败')
  } finally {
    if (version === epoch && request === sectionRequest) sectionLoading.value = false
  }
}
watch([panel, mode], () => { keyword.value = ''; void loadSection() })

async function confirmWrite<T>(title: string, message: string, action: (id: number) => Promise<ApiResult<T>>,
                                done: (data: T) => Promise<void> | void) {
  const id = hostId.value, version = epoch
  if (!id || busy.value || !canManageHost.value) return
  busy.value = true
  try {
    try { await ElMessageBox.confirm('目标主机：' + (hosts.value.find(h => h.id === id)?.name ?? id) + '。' + message, title, { type: 'warning', confirmButtonText: '确认', cancelButtonText: '取消' }) }
    catch { return }
    if (version !== epoch) return
    const data = unwrap(await action(id))
    if (version === epoch) await done(data)
  } catch (e) {
    if (version === epoch) ElMessage.error(toErrorText(e, `${title}失败`))
  } finally {
    if (version === epoch) busy.value = false
  }
}
async function service(operation: SshServiceOperation) {
  const names = { start: '开启', stop: '关闭', restart: '重启', enable: '启用开机自启', disable: '关闭开机自启', reload: '重载' }
  const name = names[operation]
  const message = operation === 'stop'
    ? '关闭 SSH 后平台可能无法再次连接该主机，需要通过主机控制台重新开启。确认关闭？'
    : operation === 'restart' || operation === 'reload'
      ? '将应用当前 SSH 配置。请保留当前会话；若修改了端口或认证方式，需要同步主机连接信息并验证新连接。'
      : `即将${name} SSH 服务，确认继续？`
  await confirmWrite(`${name} SSH`, message, id => operateSshService(id, operation), async result => {
    if (result.scheduled) {
      submitted.value = `已提交${name}`
      ElMessage.success(`已提交${name}，3 秒后执行`)
      const version = epoch
      clearTimeout(refreshTimer)
      refreshTimer = setTimeout(() => { if (version === epoch) void load() }, 4500)
    } else {
      if (operation === 'reload') needsReload.value = false
      ElMessage.success(`${name}成功`)
      await load()
    }
  })
  return false
}

const settingOpen = ref(false)
const settingKey = ref('port')
const settingValue = ref('')
const settingNames: Record<string, string> = { port: '连接端口', listenaddress: '监听地址', permitrootlogin: 'root 用户' }
function editSetting(key: string) {
  settingKey.value = key
  settingValue.value = key === 'listenaddress'
    ? cfg(key).split(', ').map(value => value.replace(/:\d+$/, '').replace(/^\[|\]$/g, '')).join(', ')
    : cfg(key)
  settingOpen.value = true
}
async function saveSetting(key = settingKey.value, value = settingValue.value) {
  const message = key === 'passwordauthentication' && value === 'no'
    ? '关闭密码认证后，使用口令连接的平台将无法再次登录该主机。请先准备主机控制台或独立密钥会话。保存后需重载才生效。'
    : key === 'permitrootlogin' && state.value?.user === 'root' && value !== 'yes'
      ? '限制 root 登录后，当前以 root 口令连接的平台可能无法再次登录。请先准备其它登录方式或主机控制台。保存后需重载才生效。'
      : key === 'port' || key === 'listenaddress'
        ? '将修改 SSH 监听配置。请先放行新端口，并在重载后同步主机管理中的连接端口；错误的监听地址会使平台无法再连接。保存后需重载才生效。'
        : key === 'pubkeyauthentication' && value === 'no'
          ? '关闭密钥认证后，依赖公钥的用户将无法建立新连接。请保留当前会话。保存后需重载才生效。'
          : '将写入平台托管配置并校验，保存后需重载 SSH 才会应用。'
  await confirmWrite('保存 SSH 配置', message,
    id => updateSshSetting(id, key, value), async () => {
      settingOpen.value = false
      needsReload.value = true
      ElMessage.success('配置已保存，请重载 SSH 生效')
      await load()
    })
  return false
}
async function saveAll() {
  const file = configFile.value && { ...configFile.value }
  if (!file) return
  await confirmWrite('保存全部配置', '将更新目标机的 sshd_config。语法校验失败会自动回滚；成功后需单独重载 SSH。',
    id => saveSshConfig(id, file), async () => {
      needsReload.value = true
      ElMessage.success('配置已保存，请重载 SSH 生效')
      await loadSection()
      await load()
    })
}

const keysOpen = ref(false)
const keys = ref<SshKeys | null>(null)
const authorizedOpen = ref(false)
const authorized = ref<SshFile | null>(null)
const dialogLoading = ref(false)
const dialogError = ref('')
const createOpen = ref(false)
const keyForm = ref({ name: '', algorithm: 'ed25519', passphrase: '' })
async function openKeys(kind: 'keys' | 'authorized') {
  const id = hostId.value, version = epoch, request = ++dialogRequest
  if (!id) return
  keysOpen.value = kind === 'keys'
  authorizedOpen.value = kind === 'authorized'
  dialogLoading.value = true
  dialogError.value = ''
  keys.value = null
  authorized.value = null
  try {
    if (kind === 'keys') {
      const data = unwrap(await listSshKeys(id))
      if (version === epoch && request === dialogRequest) keys.value = data
    } else {
      const data = unwrap(await getSshAuthorizedKeys(id))
      if (version === epoch && request === dialogRequest) authorized.value = data
    }
  } catch (e) { if (version === epoch && request === dialogRequest) dialogError.value = toErrorText(e, '读取密钥失败') }
  finally { if (version === epoch && request === dialogRequest) dialogLoading.value = false }
}
function newKey() { keyForm.value = { name: '', algorithm: 'ed25519', passphrase: '' }; createOpen.value = true }
async function saveKey() {
  const form = { ...keyForm.value }
  await confirmWrite('创建 SSH 密钥', '将在当前 SSH 登录用户的 .ssh 目录生成密钥，不会自动加入授权密钥。',
    id => createSshKey(id, form), result => {
      keys.value = result
      createOpen.value = false
      keyForm.value.passphrase = ''
      ElMessage.success('密钥已创建')
    })
}
async function removeKey(key: SshKey) {
  await confirmWrite('删除密钥', `将删除 ${key.name} 的公钥和私钥文件。请先确认无连接依赖该密钥对。`,
    id => deleteSshKey(id, key.name.replace(/^aiops-/, '')), result => { keys.value = result; ElMessage.success('密钥已删除') })
}
async function saveAuthorized() {
  const file = authorized.value && { ...authorized.value }
  if (!file) return
  await confirmWrite('保存授权密钥', '将替换当前 SSH 用户的 authorized_keys。移除仍在使用的公钥会导致对应用户下次无法登录，请保留当前会话。',
    id => saveSshAuthorizedKeys(id, file), () => { authorizedOpen.value = false; ElMessage.success('授权密钥已保存') })
}
function download(name: string, content: string) {
  const url = URL.createObjectURL(new Blob([content], { type: 'text/plain;charset=utf-8' }))
  const link = document.createElement('a')
  link.href = url; link.download = name; link.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
async function downloadPrivate(key: SshKey) {
  await confirmWrite('下载私钥', '私钥可用于登录拥有其公钥授权的主机，请妥善保存，不要发送给他人。',
    id => getSshPrivateKey(id, key.name.replace(/^aiops-/, '')), result => download(key.name, result.content))
}
async function disconnect(row: SshSession) {
  await confirmWrite('断开 SSH 会话', `将断开 ${row.user} 从 ${row.address} 登录的 ${row.terminal} 会话。该会话正在执行的任务可能中断。`,
    id => disconnectSshSession(id, row), async () => { ElMessage.success('已提交断开会话'); await loadSection() })
}
function discussConfig() {
  if (!state.value || !hostId.value || loading.value || busy.value) return
  const summary = { 服务状态:state.value.active, 开机自启:state.value.enabled, 端口:cfg('port'),
    root登录:rootText.value, 密码认证:cfg('passwordauthentication'), 密钥认证:cfg('pubkeyauthentication'), 反向解析:cfg('usedns') }
  void router.push(resourceChat({hostId:hostId.value}, '请核对这些 SSH 配置项，解释它们对连接方式的影响，给出只读验证建议。\n'+JSON.stringify(summary)))
}
</script>

<template>
  <div class="sk-page ssh-page">
    <ResourceHeading title="SSH 管理">
      <template #meta><span v-if="hostId">{{ hosts.find(h => h.id === hostId)?.name }}<template v-if="state?.user"> · 连接用户 {{ state.user }}</template></span></template>
      <template #actions>
        <HostSelect :model-value="hostId" :hosts="hosts" :disabled="busy" :loading="hostsLoading" @change="selectHost" />
        <button type="button" class="sk-btn" :disabled="!hostId || busy || loading" @click="load">刷新</button>
      </template>
      <template #tabs>
        <ModuleTabs v-model="panel" :tabs="[{key:'config',label:'配置'},{key:'sessions',label:'会话'},{key:'logs',label:'登录日志'}]" aria-label="SSH 管理视图" />
      </template>
    </ResourceHeading>
    <div class="sk-body">
      <div v-if="state && !canManageHost" class="ssh-readonly-banner" role="status">
        当前主机为团队共享资产，仅团队管理员可修改 SSH 配置、管理密钥或导出私钥；普通成员当前为只读排查模式。
      </div>
      <section v-if="state" class="ssh-service" aria-label="SSH 服务状态">
        <div class="service-state"><h2>服务状态</h2><PanelStatus :status="submitted ? 'pending' : state.active" :label="submitted || (running ? '运行中' : state.active === 'inactive' ? '已停止' : undefined)" /></div>
        <div v-if="canManageHost" class="ssh-service-operations">
          <label>开机自启 <el-switch :model-value="state.enabled === 'enabled'" :disabled="busy || loading || !['enabled','disabled'].includes(state.enabled)" :before-change="() => service(state?.enabled === 'enabled' ? 'disable' : 'enable')" aria-label="开机自启" /></label>
          <span v-if="!['enabled','disabled'].includes(state.enabled)">{{ state.enabled || '未读取' }}</span>
          <el-button v-if="needsReload" type="primary" :disabled="busy" @click="service('reload')">重载</el-button>
          <el-button size="small" :disabled="busy || loading" @click="service(running ? 'stop' : 'start')">{{ running ? '关闭' : '开启' }}</el-button>
          <el-button size="small" :disabled="busy || loading" @click="service('restart')">重启</el-button>
        </div>
        <span v-else class="panel-service-meta">开机自启：{{ state.enabled === 'enabled' ? '已启用' : state.enabled === 'disabled' ? '已关闭' : (state.enabled || '未读取') }}</span>
      </section>
      <PanelState v-if="hostsLoading || loading" kind="loading" title="正在读取 SSH 状态…" />
      <PanelState v-else-if="hostsError" kind="error" title="主机列表读取失败" :message="hostsError" @retry="reloadHosts" />
      <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，可管理 SSH 服务、会话和登录记录。" icon="server">
        <HostSetupLink />
      </PanelState>
      <template v-else-if="error">
        <HostCredentialAlert v-if="isCredentialError(error)" :message="error" :host-id="hostId" />
        <PanelState v-else kind="error" :target-host="hostId" title="读取 SSH 状态失败" :message="error" @retry="load" />
      </template>
      <template v-else-if="state">
        <PanelCard v-if="panel === 'config'" class="ssh-panel" toolbar>
          <template #leading>
            <el-button-group>
              <el-button :type="mode === 'base' ? 'primary' : 'default'" @click="mode='base'">基础配置</el-button>
              <el-button :type="mode === 'all' ? 'primary' : 'default'" @click="mode='all'">全部配置</el-button>
            </el-button-group>
            <el-button :disabled="busy" @click="openKeys('keys')">密钥信息</el-button>
            <el-button :disabled="busy" @click="openKeys('authorized')">授权密钥</el-button>
          </template>
          <template #actions><button v-if="mode === 'base'" class="sk-btn sk-btn-ai" :disabled="busy || loading" @click="discussConfig">AI 核对配置</button></template>
          <div v-if="mode === 'base'" class="ssh-base-form">
            <section class="config-group"><h2>连接设置</h2><dl>
              <div v-for="field in [{key:'port',label:'连接端口'},{key:'listenaddress',label:'监听地址'}]" :key="field.key" class="ssh-setting-row">
                <dt>{{ field.label }}</dt><dd><code>{{ cfg(field.key) }}</code><button v-if="canManageHost" class="link-btn" :aria-label="'设置' + field.label" :disabled="busy" @click="editSetting(field.key)">设置</button></dd>
              </div>
              <div class="ssh-setting-row"><dt>反向解析</dt><dd><span>{{ cfg('usedns') === 'yes' ? '开启' : cfg('usedns') === 'no' ? '关闭' : '未读取' }}</span>
                <el-switch v-if="canManageHost" :model-value="cfg('usedns') === 'yes'" :disabled="busy || !['yes','no'].includes(cfg('usedns'))" aria-label="反向解析" :before-change="() => saveSetting('usedns', cfg('usedns') === 'yes' ? 'no' : 'yes')" /></dd></div>
            </dl></section>
            <section class="config-group"><h2>身份认证</h2><dl>
              <div class="ssh-setting-row"><dt>root 登录</dt><dd><span>{{ rootText }}</span><button v-if="canManageHost" class="link-btn" aria-label="设置 root 登录" :disabled="busy" @click="editSetting('permitrootlogin')">设置</button></dd></div>
              <div v-for="field in [{key:'passwordauthentication',label:'密码认证'},{key:'pubkeyauthentication',label:'密钥认证'}]" :key="field.key" class="ssh-setting-row">
                <dt>{{ field.label }}</dt><dd><span>{{ cfg(field.key) === 'yes' ? '允许' : cfg(field.key) === 'no' ? '关闭' : '未读取' }}</span>
                  <el-switch v-if="canManageHost" :model-value="cfg(field.key) === 'yes'" :disabled="busy || !['yes','no'].includes(cfg(field.key))" :aria-label="field.label" :before-change="() => saveSetting(field.key, cfg(field.key) === 'yes' ? 'no' : 'yes')" /></dd>
              </div>
            </dl></section>
          </div>
          <template v-else>
            <PanelState v-if="sectionLoading" kind="loading" title="正在读取全部配置…" />
            <PanelState v-else-if="sectionError" kind="error" :message="sectionError" @retry="loadSection" />
            <template v-else-if="configFile">
              <el-input v-model="configFile.content" type="textarea" :rows="18" :readonly="!canManageHost" class="ssh-editor" aria-label="sshd_config 全部配置" />
              <div class="ssh-editor-actions"><el-button v-if="canManageHost" type="primary" :disabled="busy" @click="saveAll">保存</el-button><el-button :disabled="busy" @click="loadSection">重新读取</el-button></div>
            </template>
          </template>
        </PanelCard>
        <PanelCard v-else class="ssh-panel ssh-list" toolbar flush>
          <template #actions><PanelSearch v-model="keyword" :placeholder="panel === 'sessions' ? '用户 / 登录 IP' : '搜索登录日志'" /><el-button :disabled="sectionLoading || busy" @click="loadSection">刷新</el-button></template>
          <PanelState v-if="sectionLoading" kind="loading" title="正在读取…" />
          <PanelState v-else-if="sectionError" kind="error" :message="sectionError" @retry="loadSection" />
          <el-table v-else-if="panel === 'sessions'" :data="filteredSessions" :empty-text="keyword ? '无匹配的会话' : '暂无 SSH 会话'">
            <el-table-column prop="user" label="用户" min-width="140" /><el-table-column prop="terminal" label="TTY" min-width="120" /><el-table-column prop="address" label="登录 IP" min-width="180" /><el-table-column prop="loginTime" label="登录时间" min-width="180" />
            <el-table-column v-if="canManageHost" label="操作" width="100" fixed="right"><template #default="{row}"><el-button type="primary" link :disabled="busy" @click="disconnect(row)">断开</el-button></template></el-table-column>
          </el-table>
          <el-table v-else :data="filteredLogs" :empty-text="keyword ? '无匹配的登录记录' : '暂无 SSH 登录日志'">
            <el-table-column prop="time" label="时间" min-width="200" /><el-table-column prop="service" label="服务" width="130" /><el-table-column prop="message" label="登录记录" min-width="420" show-overflow-tooltip />
          </el-table>
        </PanelCard>
      </template>
    </div>

    <el-dialog v-model="settingOpen" :title="settingNames[settingKey]" width="min(520px,94vw)" align-center append-to-body>
      <el-select v-if="settingKey === 'permitrootlogin'" v-model="settingValue" style="width:100%" aria-label="root 登录方式"><el-option label="允许 SSH 登录" value="yes" /><el-option label="禁止 SSH 登录" value="no" /><el-option label="仅允许密钥登录" value="prohibit-password" /><el-option label="仅允许指定命令" value="forced-commands-only" /></el-select>
      <el-input v-else v-model="settingValue" :aria-label="settingNames[settingKey]" :placeholder="settingKey === 'port' ? '1~65535' : 'IPv4 或 IPv6，多个地址用逗号分隔'" />
      <template #footer><el-button :disabled="busy" @click="settingOpen=false">取消</el-button><el-button type="primary" :disabled="busy" @click="saveSetting()">保存</el-button></template>
    </el-dialog>
    <el-dialog v-model="keysOpen" title="密钥信息" width="min(900px,94vw)" align-center append-to-body>
      <div class="ssh-key-tools"><el-button v-if="canManageHost" type="primary" plain :disabled="busy || dialogLoading" @click="newKey">创建</el-button><el-button :disabled="busy || dialogLoading" @click="openKeys('keys')">同步</el-button><span v-if="keys" class="panel-service-meta">{{ keys.user }}</span></div>
      <PanelState v-if="dialogLoading" kind="loading" title="正在读取密钥…" />
      <PanelState v-else-if="dialogError" kind="error" :message="dialogError" @retry="openKeys('keys')" />
      <el-table v-else :data="keys?.items || []" empty-text="暂无 SSH 密钥">
        <el-table-column prop="name" label="名称" min-width="150" /><el-table-column prop="algorithm" label="加密方式" width="130" /><el-table-column prop="fingerprint" label="指纹" min-width="200" show-overflow-tooltip />
        <el-table-column label="操作" width="250"><template #default="{row}"><el-button type="primary" link @click="download(row.name+'.pub',row.publicKey)">公钥</el-button><el-button v-if="row.managed && canManageHost" type="primary" link :disabled="busy" @click="downloadPrivate(row)">私钥</el-button><el-button v-if="row.managed && canManageHost" type="danger" link :disabled="busy" @click="removeKey(row)">删除</el-button><span v-else-if="!row.managed" class="panel-service-meta">系统密钥</span></template></el-table-column>
      </el-table>
    </el-dialog>
    <el-dialog v-model="createOpen" title="创建密钥" width="min(520px,94vw)" align-center append-to-body>
      <el-form label-width="80px"><el-form-item label="名称"><el-input v-model="keyForm.name" maxlength="64" placeholder="字母、数字、点、下划线、短横线" /></el-form-item><el-form-item label="加密方式"><el-select v-model="keyForm.algorithm"><el-option label="ed25519" value="ed25519" /><el-option label="RSA 4096" value="rsa" /></el-select></el-form-item><el-form-item label="密码"><el-input v-model="keyForm.passphrase" type="password" show-password maxlength="256" placeholder="可留空" /></el-form-item></el-form>
      <template #footer><el-button :disabled="busy" @click="createOpen=false">取消</el-button><el-button type="primary" :disabled="busy" @click="saveKey">创建</el-button></template>
    </el-dialog>
    <el-dialog v-model="authorizedOpen" title="授权密钥" width="min(900px,94vw)" align-center append-to-body>
      <PanelState v-if="dialogLoading" kind="loading" title="正在读取授权密钥…" /><PanelState v-else-if="dialogError" kind="error" :message="dialogError" @retry="openKeys('authorized')" />
      <template v-else-if="authorized"><p class="panel-service-meta">{{ authorized.user }} · ~/.ssh/authorized_keys</p><el-input v-model="authorized.content" type="textarea" :rows="16" :readonly="!canManageHost" class="ssh-editor" aria-label="授权密钥内容" /></template>
      <template #footer><el-button :disabled="busy" @click="authorizedOpen=false">{{ canManageHost ? '取消' : '关闭' }}</el-button><el-button v-if="canManageHost" type="primary" :disabled="busy || dialogLoading || !authorized || !!dialogError" @click="saveAuthorized">保存</el-button></template>
    </el-dialog>
  </div>
</template>

<style scoped>
.ssh-page { container:ssh / inline-size; }
.ssh-page :deep(.resource-actions) { min-width:min(270px,100%); }
.ssh-page > .sk-body { margin-top:10px; display:grid; gap:10px; }
.ssh-service { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:12px; padding:12px 18px; background:var(--bg-card); border:1px solid var(--card-border); border-radius:var(--r-sm); }
.ssh-service h2,.config-group h2 { font-size:var(--fs-base); margin:0; }
.service-state,.ssh-service-operations,.ssh-service-operations label { display:flex; flex-wrap:wrap; align-items:center; gap:8px; }
.ssh-service-operations label { margin-inline-end:10px; }.ssh-service-operations :deep(.el-button+.el-button) { margin-left:0; }
.ssh-panel.is-toolbar :deep(.p-card-head) { padding:14px 18px; }.ssh-panel :deep(.p-card-leading) { flex-wrap:wrap; gap:6px; }.ssh-panel :deep(.p-card-leading > .el-button) { margin-left:0; }
.ssh-base-form { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:12px; }
.config-group { border:1px solid var(--card-border); border-radius:var(--r-sm); overflow:hidden; }
.config-group h2 { padding:10px 14px; background:var(--bg-subtle); }
.config-group dl { margin:0; }
.ssh-setting-row { display:grid; grid-template-columns:minmax(70px,.55fr) minmax(0,1fr); align-items:center; gap:8px; min-height:45px; padding:5px 14px; border-top:1px solid var(--border); }
.ssh-setting-row dt { color:var(--text-muted); }.ssh-setting-row dd { margin:0; display:flex; justify-content:space-between; flex-wrap:wrap; align-items:center; gap:6px; min-width:0; overflow-wrap:anywhere; }
.ssh-setting-row .link-btn { min-height:28px; }
@container ssh (max-width:760px) { .ssh-base-form { grid-template-columns:minmax(0,1fr); } .ssh-panel :deep(.p-card-body) { padding:10px; } .ssh-page .ssh-panel :deep(.p-card-actions) { margin-left:0; } }
@container ssh (max-width:300px) { .ssh-setting-row { grid-template-columns:minmax(0,1fr); gap:2px; padding:7px 9px; } }
.ssh-editor :deep(textarea) { font-family:var(--font-mono); font-size:13px; line-height:1.7; }
.ssh-editor-actions,.ssh-key-tools { display:flex; align-items:center; gap:8px; margin:16px 0; }
.ssh-key-tools { margin-top:0; }
.ssh-editor-actions :deep(.el-button + .el-button),.ssh-key-tools :deep(.el-button + .el-button) { margin-left:0; }
.ssh-readonly-banner { padding:10px 14px; border-radius:var(--r-sm); border:1px solid color-mix(in srgb, var(--warn, #d97706) 35%, transparent); background:color-mix(in srgb, var(--warn, #d97706) 10%, var(--bg-card)); color:var(--text-main); font-size:var(--fs-sm); }
</style>

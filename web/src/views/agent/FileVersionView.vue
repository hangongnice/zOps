<script setup lang="ts">
import { useDelayedLoading } from '@/composables/useDelayedLoading'
import RIcon from '@/ridge/RIcon.vue'
import HostSetupLink from '@/components/HostSetupLink.vue'
import { computed, h, nextTick, ref, watch } from 'vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import PanelState from '@/components/panel/PanelState.vue'
import { resourceChat } from '@/utils/resourceChat'
import { useRoute, useRouter } from 'vue-router'
import { useHostSelector } from '@/composables/useHostSelector'
import { toErrorText } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { getFileVersions, setFileVersionPolicy, createFileVersion, restoreFileVersion, retryFileRestoreAudit, acknowledgeFileRestore, deleteFileVersion, type FileVersion, type FileVersionState } from '@/api/fileVersion'
import { listHostFiles, type RemoteEntry } from '@/api/fileTransfer'
import { requestDownload, saveDownload } from '@/utils/apiDownload'

const state = ref<FileVersionState | null>(null)
const error = ref('')
const loading = ref(false)
const delayedLoading = useDelayedLoading(loading)
const operation = ref('')
const busy = computed(() => Boolean(operation.value))
const configureOpen = ref(false)
const backupOpen = ref(false)
const formError = ref('')
const enabled = ref(false)
const pathMode = ref<'browse' | 'manual'>('browse')
let route: ReturnType<typeof useRoute> | null = null
try { route = useRoute() } catch { route = null }
const router = useRouter()
const paths = ref('')
const note = ref('')
const browserPath = ref('')
const browserEntries = ref<RemoteEntry[]>([])
const browserLoading = ref(false)
const browserError = ref('')
let sequence = 0
let browseSequence = 0
const { hosts, hostId, currentHost, hostsLoading, hostsError, selectHost, reloadHosts } = useHostSelector(load, { page: 'versions' })
const sources: Record<string, string> = { MANUAL: '手动备份', AI: 'AI 写入前', BEFORE_RESTORE: '恢复前备份', BASELINE: '自动备份基线' }
const statusLabels: Record<string, string> = { INVALID_RECORD: '版本记录损坏', ORPHAN_ARCHIVE: '仅有归档', MISSING_ARCHIVE: '归档缺失', DAMAGED_ARCHIVE: '归档校验失败', AUDIT_PENDING: '审计待补记' }
function status(item: FileVersion) { return state.value?.versionStatuses?.[item.id] ?? 'OK' }
function usable(item: FileVersion) { return ['OK', 'AUDIT_PENDING'].includes(status(item)) }
const policyPaths = computed(() => paths.value.split(/\r?\n/).map(path => path.trim()).filter(Boolean))
const normalizedPaths = computed(() => policyPaths.value.map(path => '/' + path.split('/').filter(part => part && part !== '.').join('/')))
const pathsChanged = computed(() => JSON.stringify(normalizedPaths.value) !== JSON.stringify(state.value?.policy?.paths ?? []))
const createsBaseline = computed(() => enabled.value && (!state.value?.policy?.enabled || pathsChanged.value))
const canOperate = computed(() => Boolean(state.value?.canWrite && !loading.value && !busy.value))

const protectedHost = computed(() => Boolean(state.value?.policy.enabled && state.value.policy.paths.length))
const filter = ref('')
const history = computed(() => {
  const q = filter.value.trim().toLowerCase()
  return (state.value?.versions ?? []).filter(v => !q ||
    [v.operator, v.note, sources[v.source], ...v.paths].join(' ').toLowerCase().includes(q))
})

async function load() {
  const target = hostId.value
  if (!target) return
  const seq = ++sequence
  error.value = ''
  loading.value = true
  try {
    const response = await getFileVersions(target)
    if (sequence !== seq || hostId.value !== target) return
    if (response.code !== 0) throw new Error(response.message)
    const raw = response.data
    state.value = raw && typeof raw === 'object' && !Array.isArray(raw)
      ? {
          ...raw,
          policy: { enabled: Boolean(raw.policy?.enabled), paths: Array.isArray(raw.policy?.paths) ? raw.policy.paths : [] },
          versions: Array.isArray(raw.versions) ? raw.versions : [],
        }
      : null
    if (!state.value) throw new Error('文件版本数据异常，请刷新重试')
  } catch (e) {
    if (sequence === seq) {
      state.value = null
      error.value = toErrorText(e, '读取文件版本失败')
    }
  }
  finally { if (sequence === seq) loading.value = false }
}

watch(hostId, () => {
  sequence++
  browseSequence++
  state.value = null
  filter.value = ''
  configureOpen.value = false
  backupOpen.value = false
  paths.value = note.value = browserPath.value = ''
  browserEntries.value = []
}, { flush: 'sync' })

function openConfigure(auto = state.value?.policy.enabled ?? false) {
  enabled.value = auto
  paths.value = state.value?.policy?.paths?.join('\n') ?? ''
  formError.value = ''
  browserPath.value = ''
  browseSequence++
  configureOpen.value = true
  pathMode.value = 'browse'
  void browse('/')
}

function openBackup() {
  formError.value = ''
  note.value = ''
  backupOpen.value = true
}

async function browse(path: string) {
  const target = hostId.value
  if (!target) return
  const seq = ++browseSequence
  browserPath.value = path
  browserEntries.value = []
  browserError.value = ''
  browserLoading.value = true
  try {
    const response = await listHostFiles(target, path, true)
    if (seq !== browseSequence || hostId.value !== target || !configureOpen.value) return
    if (response.code !== 0) throw new Error(response.message)
    browserEntries.value = (response.data ?? []).filter(entry => entry.name !== '.' && entry.name !== '..')
      .sort((a, b) => Number(b.dir) - Number(a.dir) || a.name.localeCompare(b.name))
  } catch (e) { if (seq === browseSequence) browserError.value = toErrorText(e, '无法读取目录，可以手动填写路径') }
  finally { if (seq === browseSequence) browserLoading.value = false }
}

function childPath(name: string) { return browserPath.value.replace(/\/$/, '') + '/' + name }
function removePath(index: number) {
  paths.value = policyPaths.value.filter((_,i) => i !== index).join('\n')
  formError.value = ''
}
function askAboutBackup() {
  if (!hostId.value) return
  const message = `请只读核对主机「${currentHost.value?.name ?? hostId.value}」的备份范围。已配置路径：${state.value?.policy?.paths?.join('、') || '尚未配置'}。检查路径是否存在、有无普通文件及访问权限，说明证据和下一步。不要创建、删除或恢复备份。`
  void router.push(resourceChat({hostId:hostId.value}, message))
}
function addPath(path: string) {
  if (normalizedPaths.value.includes(path) || policyPaths.value.length >= 8) return
  if (path !== path.trim() || /[\u0000-\u001f]/.test(path)) {
    formError.value = '此路径含控制字符或末尾空格，无法添加'
    return
  }
  paths.value = [...policyPaths.value, path].join('\n')
  formError.value = ''
}

function validatePolicy() {
  if (!policyPaths.value.length && enabled.value) return '请先添加至少一个备份路径'
  if (policyPaths.value.length > 8) return '每台主机最多配置 8 个备份路径'
  const invalid = policyPaths.value.findIndex(path => !path.startsWith('/') || path.length > 512 || /[\u0000-\u001f]/.test(path) || path.split('/').includes('..'))
  if (invalid !== -1) return `第 ${invalid + 1} 个路径须以 / 开头，最长 512 个字符，且不能包含 .. 或控制字符`
  const overlap = normalizedPaths.value.find((path, index, list) =>
    list.slice(0, index).some(other => path === other || path.startsWith(other + '/') || other.startsWith(path + '/')))
  return overlap ? `路径重复或已包含在其他目录中：${overlap}` : ''
}

async function action(
  kind: string,
  target: number,
  work: () => Promise<{ code: number; message: string }>,
  success: string,
) {
  if (!canOperate.value || hostId.value !== target) return false
  operation.value = kind
  error.value = ''
  formError.value = ''
  try {
    const result = await work()
    if (result.code !== 0) throw Object.assign(new Error(result.message), { code: result.code })
    ElMessage.success(kind === 'restore' && result.message && result.message !== 'ok' ? result.message : success)
    if (kind !== 'policy' && hostId.value === target) await load()
    return true
  } catch (e) {
    if (kind === 'restore' && hostId.value === target) await load()
    if (hostId.value !== target) return false
    const message = toErrorText(e, '文件版本操作失败')
    const code = e && typeof e === 'object' && 'code' in e ? Number(e.code) : undefined
    const uncertain = code === 0 || (code != null && code >= 500) || /超时|网络|连接|服务端出错/.test(message)
    if (kind === 'policy' || kind === 'backup') formError.value =
      code === 409 && message.includes('无可备份的文件')
        ? (kind === 'policy' ? '设置未保存。' : '未创建新备份。') + '所选范围内无可备份的普通文件，请核对主机和路径，或改选具体文件。'
        : message
    else error.value = kind === 'restore' && uncertain
      ? '恢复结果未确认，部分文件可能已改变。请先核查主机文件和恢复前备份。'
      : message
    return false
  } finally { operation.value = '' }
}
async function savePolicy() {
  const target = hostId.value
  if (!target || !canOperate.value) return
  formError.value = validatePolicy()
  if (formError.value) {
    pathMode.value = 'manual'
    await nextTick()
    document.getElementById('file-version-paths')?.focus()
    return
  }
  const baseline = createsBaseline.value
  const ok = await action('policy', target, async () => {
    const response = await setFileVersionPolicy(target, { enabled: enabled.value, paths: normalizedPaths.value })
    if (response.code === 0) state.value = response.data
    return response
  }, baseline ? '设置已保存，已创建备份' : '备份设置已保存')
  if (ok) configureOpen.value = false
}
async function saveVersion() {
  const target = hostId.value
  if (!target || !state.value?.policy.paths.length) return
  const ok = await action('backup', target, () => createFileVersion(target, note.value.trim()), '文件已备份')
  if (ok) backupOpen.value = false
}
async function restore(item: FileVersion) {
  const target = hostId.value
  if (!target || !canOperate.value || !item.files || !usable(item)) return
  try {
    await ElMessageBox.confirm(h('div', [
      h('p', `目标主机：${currentHost.value?.name ?? target} · 备份时间：${time(item.createdAt)}`),
      h('ul', item.paths.map(path => h('li', { style: { overflowWrap: 'anywhere' } }, h('code', path)))),
      h('p', '先备份这些路径的当前状态，再从旧版本恢复。同名文件会被覆盖，后来新增的文件会保留。服务需按需手动重载。'),
      ...(state.value?.versions.some(version => version.source === 'BEFORE_RESTORE')
        ? [h('p', '现有的恢复前备份会被新备份替换。')] : []),
    ]), '恢复文件版本', { type: 'warning', confirmButtonText: '恢复文件', cancelButtonText: '取消' })
  } catch { return }
  await action('restore', target, () => restoreFileVersion(target, item.id), '文件已恢复，请按需重载服务')
}
async function acknowledgeRestore() {
  const target = hostId.value
  const id = state.value?.unconfirmedRestoreId
  if (!target || !id) return
  try {
    await ElMessageBox.confirm('请先核对主机文件与恢复前备份。确认后将记录本次人工核对。', '核对中断的恢复', { confirmButtonText: '已核对', cancelButtonText: '取消' })
  } catch { return }
  await action('audit', target, () => acknowledgeFileRestore(target, id), '已记录人工核对')
}
async function retryAudit() {
  const target = hostId.value
  const id = state.value?.pendingRestoreAuditId
  if (target && id) await action('audit', target, () => retryFileRestoreAudit(target, id), '恢复审计已补记')
}
async function remove(item: FileVersion) {
  const target = hostId.value
  if (!target || !canOperate.value) return
  try { await ElMessageBox.confirm(`永久删除 ${item.source === 'DAMAGED' ? item.id : time(item.createdAt)} 的备份。主机上的文件会保留。`, '删除备份', { type: 'warning', confirmButtonText: '删除备份', cancelButtonText: '取消' }) }
  catch { return }
  await action('delete', target, () => deleteFileVersion(target, item.id), '备份已删除')
}
async function exportVersion(item: FileVersion) {
  const target = hostId.value
  if (!target || !canOperate.value || !usable(item)) return
  operation.value = 'export'
  error.value = ''
  try {
    saveDownload(await requestDownload(`/hosts/${target}/file-versions/${item.id}/export`))
    if (hostId.value === target) await load()
  } catch (e) { error.value = toErrorText(e, '导出文件版本失败') }
  finally { operation.value = '' }
}
function time(value: string) { return new Date(value).toLocaleString('zh-CN', { hour12: false }) }
function size(bytes: number) { return bytes < 1048576 ? `${(bytes / 1024).toFixed(1)} KiB` : `${(bytes / 1048576).toFixed(1)} MiB` }
</script>

<template>
  <div class="sk-page versions-page">
    <ResourceHeading title="文件版本">
      <template #meta>{{ currentHost?.name || '选择主机' }}<template v-if="state"> · {{ state.policy.paths.length }} 个备份路径 · {{ state.versions.length }} 个版本</template></template>
      <template #actions>
        <HostSelect
          :model-value="hostId"
          :hosts="hosts"
          aria-label="选择主机"
          placeholder="选择主机"
          :loading="hostsLoading"
          :disabled="busy"
          class="version-host"
          @change="selectHost"
        />
        <button type="button" class="sk-btn" :disabled="busy || loading || !hostId" @click="load">刷新</button>
      </template>
    </ResourceHeading>
    <div v-loading="delayedLoading" class="sk-body">
      <el-alert v-if="hostsError" :title="hostsError" type="error" show-icon :closable="false"><el-button link @click="reloadHosts">重试</el-button></el-alert>
      <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
      <el-alert v-if="state?.unconfirmedRestoreId" title="上次恢复结果未确认，请核对主机文件与恢复前备份" type="warning" :closable="false">
        <el-button link :disabled="!canOperate" @click="acknowledgeRestore">记录核对结果</el-button>
      </el-alert>
      <el-alert v-if="state?.pendingRestoreAuditId" title="文件已恢复，恢复审计待补记" type="warning" :closable="false">
        <el-button link :disabled="!canOperate" @click="retryAudit">补记审计</el-button>
      </el-alert>
      <section v-if="state" class="sk-card protection-card">
        <div class="protection-head">
          <div class="shield" :class="{ active: protectedHost }"><RIcon :name="protectedHost ? 'shield-check' : 'shield'" :size="24" /></div>
          <div class="policy-copy">
            <h2>AI 写入前自动备份</h2>
            <el-tag class="policy-state" :class="{ enabled: protectedHost }" :type="protectedHost ? 'success' : 'info'">{{ protectedHost ? '已开启' : '未开启' }}</el-tag>
            <p class="muted">{{ protectedHost ? 'AI 写入前会备份以下路径，备份失败将拦截写入。仅所选路径内的文件可恢复。' : '全自动完全放行需要先开启自动备份。手动备份只保存当次版本。' }}</p>
          </div>
          <el-button v-if="!protectedHost" type="primary" :disabled="!canOperate" @click="openConfigure(true)">开启自动备份</el-button>
          <el-button v-else :disabled="!canOperate" @click="openConfigure()">编辑备份设置</el-button>
        </div>
        <div class="range-head">
          <strong>备份范围 · {{ state.policy.paths.length }} / 8</strong>
          <button v-if="state.policy.paths.length" class="link-btn" :disabled="busy" @click="askAboutBackup">AI 核对范围</button>
          <el-button v-if="!protectedHost" link type="primary" :disabled="!canOperate" @click="openConfigure(false)">{{ state.policy.paths.length ? '编辑备份设置' : '添加备份路径' }}</el-button>
        </div>
        <ul v-if="state.policy.paths.length" class="path-list" aria-label="当前备份路径">
          <li v-for="path in state.policy.paths" :key="path"><code>{{ path }}</code></li>
        </ul>
        <p v-else class="muted">选择要保护的配置文件或目录。开启时会创建首份备份，成功后设置才生效。</p>
        <RouterLink v-if="route?.query.from === 'approval'" class="back-link" :to="{name:'model-settings',query:{tab:'approval'}}">返回审批模式</RouterLink>
      </section>
      <section v-if="state" class="version-list" aria-labelledby="file-versions-heading">
        <div class="list-head">
          <h2 id="file-versions-heading">备份历史</h2>
          <span class="muted" role="status">{{ history.length }} 个版本</span>
          <input v-if="state.versions.length" v-model="filter" class="history-search" type="search" placeholder="搜索路径、备注或操作人" aria-label="搜索备份历史" />
          <el-button v-if="state.policy.paths.length" :type="protectedHost ? 'primary' : 'default'" :disabled="!canOperate" @click="openBackup">立即备份</el-button>
        </div>
        <div v-if="!history.length" class="sk-card version-empty">
          <RIcon name="history" :size="24" />
          <strong>{{ state.versions.length ? '没有匹配的版本' : '暂无备份版本' }}</strong>
          <button v-if="state.versions.length" class="link-btn" @click="filter=''">清除搜索</button>
          <p v-else>备份后可在这里核对文件范围、导出副本或恢复文件。</p>
        </div>
        <article v-for="item in history" :key="item.id" class="sk-card version-card">
          <div class="version-info">
            <div class="version-title">
              <strong>{{ item.source === 'MANUAL' && item.note !== '手动保存' ? item.note : sources[item.source] || item.note }}</strong>
              <el-tag v-if="status(item) !== 'OK'" class="version-warning" size="small" type="warning">{{ statusLabels[status(item)] || '状态未知' }}</el-tag>
            </div>
            <div v-if="item.source !== 'DAMAGED'" class="version-meta">
              <time :datetime="item.createdAt">{{ time(item.createdAt) }}</time>
              <span>{{ item.files }} 个文件 · {{ size(item.bytes) }}</span>
              <span>{{ item.operator }}</span>
              <RouterLink v-if="item.sessionId" :to="{ name: 'diagnose', query: { session: item.sessionId } }">AI 会话</RouterLink>
            </div>
            <code v-else>{{ item.id }}</code>
            <ul v-if="item.paths.length" class="path-list" aria-label="此版本的备份路径">
              <li v-for="path in item.paths" :key="path"><code>{{ path }}</code></li>
            </ul>
            <p v-if="item.missing.length" class="missing-paths">备份时不存在：{{ item.missing.join('、') }}</p>
          </div>
          <div class="version-actions">
            <el-button :disabled="!canOperate || !!state.pendingRestoreAuditId || !!state.unconfirmedRestoreId || !item.files || !usable(item)" @click="restore(item)">恢复文件</el-button>
            <el-button :disabled="!canOperate || !usable(item)" @click="exportVersion(item)">导出</el-button>
            <el-button text type="danger" :disabled="!canOperate" @click="remove(item)">删除</el-button>
          </div>
        </article>
      </section>
      <PanelState v-if="!hostsLoading && !hostsError && !hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，可设置备份策略并管理文件版本。" icon="server">
        <HostSetupLink />
      </PanelState>
    </div>
    <el-dialog v-model="configureOpen" :title="'备份设置 · ' + (currentHost?.name || '当前主机')" width="min(840px, 94vw)" align-center append-to-body :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy">
      <form id="file-version-policy-form" aria-label="备份设置" @submit.prevent="savePolicy">
        <div class="backup-picker">
          <section class="picker-source">
            <div class="picker-tabs" role="group" aria-label="选择路径方式">
              <button type="button" :aria-pressed="pathMode === 'browse'" @click="pathMode='browse'">浏览主机</button>
              <button type="button" :aria-pressed="pathMode === 'manual'" @click="pathMode='manual'">手动输入</button>
            </div>
            <template v-if="pathMode === 'manual'">
              <label class="manual-label" for="file-version-paths">备份路径 · 每行一个绝对路径</label>
              <textarea id="file-version-paths" v-model="paths" :disabled="busy" rows="6" spellcheck="false"
                :placeholder="'/etc/nginx\n/opt/my-app/config'" :aria-invalid="Boolean(formError)" @input="formError = ''" />
            </template>
            <div v-else aria-label="主机目录" :aria-busy="browserLoading">
              <div class="browser-toolbar"><button type="button" class="sk-btn sk-btn-ghost" aria-label="上一级" :disabled="busy || browserPath === '/'" @click="browse(browserPath.slice(0,browserPath.lastIndexOf('/')) || '/')">↑</button>
                <code>{{ browserPath }}</code>
              </div>
              <p v-if="browserLoading" class="muted" role="status">正在读取目录…</p>
              <p v-else-if="browserError" class="form-error" role="alert">{{ browserError }} <button class="link-btn" type="button" @click="browse(browserPath)">重试</button></p>
              <p v-else-if="!browserEntries.length" class="muted">此目录为空</p>
              <ul v-else class="browser-list">
                <li v-for="entry in browserEntries" :key="entry.name">
                  <button v-if="entry.dir" type="button" class="dir-name" :disabled="busy" @click="browse(childPath(entry.name))">{{ entry.name }}/</button>
                  <code v-else>{{ entry.name }}</code>
                  <button type="button" class="pick-path" :aria-label="'选择' + (entry.dir ? '目录 ' : '文件 ') + entry.name"
                    :title="entry.backupIssue" :disabled="busy || !!entry.backupIssue || policyPaths.length >= 8 || normalizedPaths.includes(childPath(entry.name))" @click="addPath(childPath(entry.name))">
                    {{ normalizedPaths.includes(childPath(entry.name)) ? '已选' : entry.backupIssue ? (entry.dir ? '仅浏览' : '不可选') : '选择' }}
                  </button>
                </li>
              </ul>
            </div>
          </section>
          <section class="picked"><h3>已选备份范围 <small>{{ policyPaths.length }} / 8</small></h3>
            <p v-if="!policyPaths.length" class="muted">选择主机上的文件或目录</p>
            <ul v-else><li v-for="(path,index) in policyPaths" :key="index"><code>{{ path }}</code>
              <button type="button" class="link-btn" :aria-label="'移除 ' + path" :disabled="busy" @click="removePath(index)">移除</button></li></ul>
          </section>
        </div>
        <div class="auto-setting">
          <label for="file-version-auto">AI 写入前自动备份</label>
          <el-switch id="file-version-auto" v-model="enabled" :disabled="busy" aria-label="AI 写入前自动备份" @change="formError = ''" />
        </div>
        <p class="muted auto-hint">{{ enabled ? '保存时先备份所选路径。此后每次 AI 写入前都会备份，失败时拦截写入。' : '仅手动备份。关闭后，这台主机将拦截全自动模式下的写入，已有版本保留。' }}</p>
        <details class="backup-limits">
          <summary>备份限制</summary>
          <p>每个版本最多 64 MiB、10,000 项。每台主机可保存 49 个普通版本，另外为恢复前备份预留空间。</p>
        </details>
        <p v-if="formError" id="file-version-policy-error" class="form-error" role="alert">{{ formError }}</p>
      </form>
      <template #footer>
        <el-button :disabled="busy" @click="configureOpen = false">取消</el-button>
        <el-button type="primary" native-type="submit" form="file-version-policy-form" :loading="busy">{{ createsBaseline ? '保存设置并备份' : '保存设置' }}</el-button>
      </template>
    </el-dialog>
    <el-dialog v-model="backupOpen" title="立即备份" width="min(480px, 94vw)" :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy">
      <form id="file-version-backup-form" aria-label="立即备份" @submit.prevent="saveVersion">
        <ul class="path-list" aria-label="本次备份路径">
          <li v-for="path in state?.policy.paths" :key="path"><code>{{ path }}</code></li>
        </ul>
        <el-input v-model="note" aria-label="备份备注（选填）" placeholder="备份备注（选填）" maxlength="120" :disabled="busy" @input="formError = ''" />
        <p v-if="formError" class="form-error" role="alert">{{ formError }}</p>
      </form>
      <template #footer>
        <el-button :disabled="busy" @click="backupOpen = false">取消</el-button>
        <el-button type="primary" native-type="submit" form="file-version-backup-form" :loading="busy">创建备份</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.versions-page { overflow-y: auto; }
.versions-page > .sk-body { margin-top: 12px; }
.backup-picker { display: grid; grid-template-columns: minmax(0,1.2fr) minmax(0,.9fr); gap: 12px; }
.picker-source, .picked { min-width:0; padding:12px; border:1px solid var(--card-border); border-radius:var(--r-sm); }
.picked { background:var(--bg-subtle); border-inline-start:3px solid var(--accent); }
.picked h3 { margin:0 0 10px; display:flex; align-items:baseline; justify-content:space-between; font-size:15px; }
.picked small { color:var(--text-muted); font:12px var(--font-mono); }
.picked ul { margin:0; padding:0; list-style:none; }
.picked li { display:flex; align-items:baseline; gap:8px; justify-content:space-between; padding:8px 0; border-bottom:1px solid var(--border); }
.picked li button { flex:none; }
.picker-tabs { display:flex; gap:4px; margin-bottom:10px; }
.picker-tabs button, .pick-path, .dir-name { border:0; font:inherit; cursor:pointer; background:transparent; color:var(--text-muted); }
.picker-tabs button { padding:6px 10px; border-radius:var(--r-sm); }
.picker-tabs button[aria-pressed=true] { background:var(--accent-soft); color:var(--accent); }
.pick-path { color:var(--accent); flex:none; }.pick-path:disabled { color:var(--text-muted); }
.dir-name { text-align:start; overflow-wrap:anywhere; color:var(--accent); }
.manual-label { font-size:var(--fs-sm); color:var(--text-muted); }
#file-version-paths { display:block; width:100%; box-sizing:border-box; margin-top:6px; padding:9px; resize:vertical; border:1px solid var(--border-strong); border-radius:var(--r-sm); background:var(--bg-input); color:var(--text); font-family:var(--font-mono); }
.version-empty p { margin:6px 0 0; }
@media(max-width:660px){ .backup-picker {grid-template-columns:minmax(0,1fr);} .version-card {flex-wrap:wrap;} #file-version-policy-form {max-height:63dvh;overflow:auto;} }
.version-host { width: 220px; max-width: 100%; }
.versions-page h2 { position: relative; padding-left: 12px; margin: 0; font-size: 16px; font-weight: 500; color: var(--text); }
.versions-page h2::before { content: ''; position: absolute; left: 0; top: 50%; width: 4px; height: 14px; margin-top: -7px; border-radius: 10px; background: var(--accent); }
.protection-card { padding: 20px; }
.shield { display:grid; place-items:center; width:44px; height:44px; border-radius:12px; background:var(--bg-subtle); color:var(--text-muted); }
.shield.active { background:var(--success-soft); color:var(--success); }
.policy-copy { flex:1 1 260px; }
.policy-copy h2 { display:inline; padding:0; margin-right:10px; font-weight:600; }
.policy-copy h2::before { display:none; }
.policy-copy p { margin:6px 0 0; line-height:1.6; }
.range-head { display:flex; align-items:center; gap:14px; flex-wrap:wrap; padding-top:16px; margin-top:18px; border-top:1px solid var(--border); font-size:14px; }
.back-link { display:inline-block; margin-top:14px; color:var(--accent); }
.history-search { margin-left:auto; width:min(100%,260px); color:var(--text); background:var(--bg-input); padding:8px 12px; border:1px solid var(--border-strong); border-radius:var(--r-sm); }
.list-head .history-search + .el-button { margin-left:0; }
.version-empty { display:grid; justify-items:center; gap:6px; }
.version-empty strong { color:var(--text); }
.version-meta { font-variant-numeric:tabular-nums; }
@media(max-width:660px){ .history-search {order:3; width:100%} .shield {display:none} .version-info {flex-basis:100%} }
.protection-head, .list-head, .version-title { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 12px; }
.protection-head .el-button, .list-head .el-button { margin-left: auto; }
.muted { color: var(--text-muted); font-size: var(--fs-sm); }
.protection-card > p { margin: 12px 0 0; }
.path-list, .browser-list { list-style: none; padding: 0; }
.path-list { display: flex; flex-wrap: wrap; gap: 6px; margin: 12px 0 0; }
.path-list li { padding: 3px 8px; border: 1px solid var(--border); border-radius: 4px; background: var(--bg-subtle); min-width: 0; }
code { overflow-wrap: anywhere; }
.version-list { display: flex; flex-direction: column; gap: 8px; margin-top: 12px; }
.version-empty { padding: 28px; text-align: center; color: var(--text-muted); }
.version-card { display: flex; align-items: center; gap: 20px; padding: 18px 20px; }
.version-info { flex: 1 1 260px; min-width: 0; }
.version-info strong { overflow-wrap: anywhere; }
.version-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 12px; margin-top: 5px; font-size: var(--fs-sm); color: var(--text-muted); }
.el-tag.policy-state { --el-tag-text-color: var(--text-muted); --el-tag-bg-color: var(--bg-subtle); --el-tag-border-color: var(--border-strong); }
.el-tag.policy-state.enabled { --el-tag-text-color: var(--success); --el-tag-bg-color: var(--success-soft); --el-tag-border-color: var(--success-border); }
.el-tag.version-warning { --el-tag-text-color: var(--warn); --el-tag-bg-color: var(--warn-soft); --el-tag-border-color: var(--warn-border); }
.missing-paths { color: var(--warn); overflow-wrap: anywhere; font-size: var(--fs-sm); margin: 6px 0 0; }
.version-actions { flex: none; display: flex; flex-wrap: wrap; gap: 8px; }
.version-actions .el-button + .el-button { margin-left: 0; }
.path-heading, .auto-setting, .browser-toolbar, .browser-list li { display: flex; align-items: center; gap: 8px; }
.path-heading { flex-wrap: wrap; margin-bottom: 6px; }
.path-heading .el-button, .auto-setting .el-switch, .browser-toolbar > :last-child, .browser-list li > :nth-child(2) { margin-left: auto; }
.path-browser { margin-top: 8px; padding: 10px 12px; border: 1px solid var(--border); border-radius: 6px; }
.browser-toolbar { flex-wrap: wrap; }
.browser-list { max-height: min(32vh, 260px); overflow: auto; margin: 8px 0 0; }
.browser-list li { min-height: 32px; border-top: 1px solid var(--border); }
.browser-list .el-button { max-width: 100%; white-space: normal; overflow-wrap: anywhere; text-align: left; }
.auto-setting { margin-top: 14px; padding-top: 12px; border-top: 1px solid var(--border); }
.auto-hint { margin: 4px 0 0; }
.backup-limits { margin-top: 12px; color: var(--text-muted); font-size: var(--fs-sm); }
.backup-limits summary { cursor: pointer; }
.backup-limits p { margin: 6px 0 0; }
.form-error { margin: 10px 0 0; padding:8px 10px; background:var(--danger-soft); border-inline-start:2px solid var(--danger); color: var(--danger-text); overflow-wrap: anywhere; }
#file-version-backup-form .path-list { margin: 0 0 12px; }
</style>

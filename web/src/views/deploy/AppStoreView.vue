<script setup lang="ts">
import '@/styles/pages/catalog.css'
import '@/styles/pages/directory.css'
import HostSetupLink from '@/components/HostSetupLink.vue'
/**
 * 应用商店。
 *
 * <p>页面结构：页签（全部 / 已安装）→ 分类行 → 工具栏 →
 * 卡片网格。每张卡片是「图标 + 名称 + 描述 + 分类标签 + 操作按钮」。
 *
 * <p>装的是 docker compose 项目：每个应用一个目录 `/opt/aiops-apps/<key>`，
 * 默认卸载保留应用数据。平台不做「任意镜像部署」—— 镜像仓库名由后端目录决定，
 * 这里只让用户选版本、端口与目录里声明过的环境变量。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { workspaceKey } from '@/utils/workspace'
import { resourceChat } from '@/utils/resourceChat'
import { toErrorText } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  controlApp,
  getApps,
  installApp,
  installProgress,
  uninstallApp,
  type AppItem,
  type AppStoreState,
} from '@/api/appstore'
import RIcon from '@/ridge/RIcon.vue'
import { appIconColor, appIconUrl } from '@/components/panel/appIcons'
import { useHostSelector } from '@/composables/useHostSelector'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import HostCredentialAlert from '@/components/HostCredentialAlert.vue'
import { isCredentialError } from '@/utils/credentialError'
import PanelState from '@/components/panel/PanelState.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'

const state = ref<AppStoreState | null>(null)
const loading = ref(false)
const error = ref('')
const credentialBroken = computed(() => isCredentialError(error.value))
const acting = ref(false)
let loadVersion = 0
let disposed = false
const router = useRouter()

/** 顶部页签：全部 / 已安装 */
const view = ref<'all' | 'installed' | 'deployments'>('all')
/** 分类过滤；'all' 表示不限 */
const category = ref('all')
const keyword = ref('')

async function load() {
  if (disposed) return
  if (!hostId.value) return
  const version = ++loadVersion
  const targetId = hostId.value
  loading.value = true
  error.value = ''
  try {
    const r = await getApps(targetId)
    if (version !== loadVersion || hostId.value !== targetId) return
    if (r.code !== 0) {
      error.value = r.message || '读取应用列表失败'
      return
    }
    dismissed.value = readDismissed(targetId)
    state.value = r.data ?? null
  } catch (e) {
    if (version === loadVersion) error.value = toErrorText(e, '读取应用列表失败')
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

const { hosts, hostId, currentHost, hostsLoading, hostsError, reloadHosts, selectHost } =
  useHostSelector(load, {page:'apps'})
let hostEpoch = 0
watch(hostId, () => {
  hostEpoch++
  loadVersion++
  loading.value = false
  stopPolling()
  if (installOpen.value && installHostId.value !== hostId.value) installOpen.value = false
  state.value = null
  category.value = 'all'
  keyword.value = ''
}, { flush:'sync' })

/** 分类列表：从真实数据里取，避免摆一个点进去是空的页签。 */
const compact = ref(false)
const categories = computed(() => {
  const seen = new Map<string, {key:string; label:string; count:number}>()
  const total = { key:'all', label:'全部', count:0 }
  for (const a of matchedApps.value) {
    const entry = seen.get(a.category) ?? {key:a.category, label:a.categoryLabel, count:0}
    entry.count++
    seen.set(a.category, entry)
    total.count++
  }
  return [total, ...seen.values()]
})

const allApps = computed(() => state.value?.apps ?? [])
const installedCount = computed(() => allApps.value.filter((a) => a.installed).length)
function hasReceipt(app: AppItem) {
  return ['running','done','failed','unknown'].includes(app.installState ?? '')
}
// 记录与安装状态共用同一个主机回执。仅从当前账号的列表移除已结束的那次部署。
const dismissed = ref<Record<string, string>>({})
const clearing = ref(false)
function dismissalKey(id: number) {
  const user = localStorage.getItem(workspaceKey('aiops.username'))
  return user ? workspaceKey(`aiops.apps.dismissed.${id}.${user}`) : null
}
function readDismissed(id: number): Record<string, string> {
  try {
    const key = dismissalKey(id)
    const data = key && JSON.parse(localStorage.getItem(key) || '{}')
    if (data && typeof data === 'object' && !Array.isArray(data)) return data
  } catch { /* 无法读取偏好时显示所有记录。 */ }
  return {}
}
function finished(app: AppItem) {
  return app.installState === 'done' || app.installState === 'failed'
}
function receiptId(app: AppItem) {
  return app.runId || `legacy:${app.installState}:${app.installedTag || ''}`
}
function visibleReceipt(app: AppItem) {
  return hasReceipt(app) && (!finished(app) || dismissed.value[app.key] !== receiptId(app))
}
const receipts = computed(() => allApps.value.filter(visibleReceipt))
const clearable = computed(() => receipts.value.filter(finished))
async function clearReceipts() {
  const id = hostId.value
  const epoch = hostEpoch
  if (!id || clearing.value || loading.value || !clearable.value.length) return
  const snapshot = clearable.value.map(app => [app.key, receiptId(app)] as const)
  clearing.value = true
  try {
    const key = dismissalKey(id)
    if (!key) throw new Error('未能确认当前账号，请刷新后重试')
    try {
      await ElMessageBox.confirm(
        `清空「${currentHost.value?.name || id}」的 ${snapshot.length} 条已结束部署记录？${keyword.value.trim() ? '包含搜索结果以外的记录。' : ''}仅影响当前浏览器中的本账号。部署中和待核对的记录会保留，应用和原始日志不受影响。`,
        '清空部署记录', { type: 'warning', confirmButtonText: '确认清空', cancelButtonText: '取消' },
      )
    } catch { return }
    if (disposed || epoch !== hostEpoch || id !== hostId.value || key !== dismissalKey(id)) return
    const next = { ...readDismissed(id), ...Object.fromEntries(snapshot) }
    localStorage.setItem(key, JSON.stringify(next))
    dismissed.value = next
    keyword.value = ''
    ElMessage.success('已清空已结束的部署记录')
  } catch {
    ElMessage.error('未能保存清空结果，请检查登录状态和浏览器存储权限')
  } finally { clearing.value = false }
}
watch(view, () => { category.value = 'all'; keyword.value = '' })
function phaseLabel(app: AppItem) {
  if (app.installState === 'running') return '部署中'
  if (app.installState === 'failed') return '部署失败'
  if (app.installState === 'unknown') return '结果待核对'
  if (!state.value?.dockerAvailable) return '环境未就绪'
  if (app.installed) return app.running ? '运行中' : '已停止'
  return '可安装'
}
function phaseTone(app: AppItem) {
  if (app.installState === 'failed') return 'failed'
  if (app.installState === 'running' || app.installState === 'unknown') return 'warning'
  return app.installed && app.running && state.value?.dockerAvailable ? 'running' : 'neutral'
}

const matchedApps = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return allApps.value.filter((a) => {
    if (view.value === 'installed' && !a.installed) return false
    if (view.value === 'deployments' && !visibleReceipt(a)) return false
    if (!kw) return true
    return (
      a.name.toLowerCase().includes(kw) ||
      a.summary.toLowerCase().includes(kw) ||
      String(a.defaultPort).includes(kw) || a.versions.some(v => v.tag.toLowerCase().includes(kw)) || a.key.includes(kw) || a.categoryLabel.toLowerCase().includes(kw)
    )
  })
})

const shownApps = computed(() => matchedApps.value.filter(a => category.value === 'all' || a.category === category.value))
watch(categories, list => {
  if (!list.some(item => item.key === category.value)) category.value = 'all'
})

// ---------------- 安装 ----------------
const installOpen = ref(false)
const installTarget = ref<AppItem | null>(null)
/** 安装目标主机：打开弹窗时跟随页面选择，也可以在弹窗里改到另一台。 */
const installHostId = ref<number | null>(null)

/** 弹窗的两个阶段：填参数 / 看部署日志。 */
const installStage = ref<'form' | 'running' | 'done' | 'failed' | 'unknown'>('form')
const installLog = ref<string[]>([])
const installFollow = ref(true)
const installFailReason = ref('')
const consoleBox = ref<HTMLElement | null>(null)
let pollTimer: number | null = null
let pollBusy = false
let activeRunId: string | undefined
const destinationName = computed(() => hosts.value.find(h => h.id === installHostId.value)?.name ?? '未知主机')

const verifiedCheck = ref('')
const installHeadline = computed(() => {
  const name = installTarget.value?.name ?? '应用'
  if (installStage.value === 'done') return `${name} · ${verifiedCheck.value}`
  if (installStage.value === 'failed') return `${name} 部署失败`
  if (installStage.value === 'unknown') return `${name} 的部署结果待核对`
  return `正在部署 ${name}…`
})

watch(installLog, async () => {
  if (!installFollow.value) return
  await nextTick()
  const box = consoleBox.value
  if (box) box.scrollTop = box.scrollHeight
})

watch(installOpen, (open) => {
  if (!open) {
    stopPolling()
    installForm.value.env = {}
    if (installStage.value !== 'form' && !disposed) void load()
  }
}, {flush:'sync'})

function stopPolling() {
  pollGeneration++
  pollBusy = false
  if (pollTimer !== null) {
    window.clearInterval(pollTimer)
    pollTimer = null
  }
}

let pollGeneration = 0
function startPolling(host: number, key: string, runId?: string) {
  if (disposed) return
  stopPolling()
  const generation = pollGeneration
  activeRunId = runId
  installStage.value = 'running'
  installLog.value = []
  installFollow.value = true
  installFailReason.value = ''
  const startedAt = Date.now()
  const tick = async () => {
    if (pollBusy) return
    pollBusy = true
    try {
      const r = await installProgress(host, key, runId)
      if (generation !== pollGeneration) return
      if (r.code !== 0 || !r.data) throw new Error(r.message || '读取部署进度失败')
      installFailReason.value = ''
      const p = r.data
      if (p) {
        installLog.value = p.log ?? []
        if (p.done) {
          stopPolling()
          const checks: Record<string, string> = { http: 'HTTP 已响应', tcp: '端口可连接', query: '数据库查询通过', process: '容器进程运行稳定' }
          verifiedCheck.value = p.check ? checks[p.check] || '就绪回执未识别' : '旧记录仅确认安装命令结束'
          if (p.success && !p.running) verifiedCheck.value += '，容器当前未运行'
          installStage.value = p.unknown ? 'unknown' : p.success ? 'done' : 'failed'
          if (p.unknown) installFailReason.value = '未获取到有效的退出结果，请核对主机状态。'
          return
        }
      }
    } catch (e) {
      if (generation === pollGeneration) installFailReason.value = toErrorText(e, '读取部署进度失败')
    } finally {
      if (generation === pollGeneration) {
        pollBusy = false
        if (Date.now() - startedAt >= 34 * 60 * 1000) {
          stopPolling()
          installStage.value = 'unknown'
          installFailReason.value = '等待进度已超时。可重新读取这次部署的结果。'
        }
      }
    }
  }
  void tick()
  pollTimer = window.setInterval(tick, 1200)
}

function downloadLog() {
  const name = installTarget.value?.key ?? 'install'
  const url = URL.createObjectURL(
    new Blob([installLog.value.join('\n')], { type: 'text/plain;charset=utf-8' }),
  )
  const a = document.createElement('a')
  a.href = url
  a.download = `${name}-install.log`
  a.click()
  URL.revokeObjectURL(url)
}
/** 后端允许的 CPU 核数上限；与 AppAdvanced.MAX_CPU 保持一致 */
const maxCpu = 64
interface AdvancedState {
  containerName: string
  allowPort: boolean
  restartPolicy: string
  cpuLimit: number
  memoryLimit: number
  memoryUnit: string
}
const installForm = ref({
  hostPort: 0,
  tag: '',
  env: {} as Record<string, string>,
  advanced: {
    containerName: '',
    // 默认不对外暴露：避免装完就把服务暴露到公网。
    allowPort: false,
    restartPolicy: 'unless-stopped',
    cpuLimit: 0,
    memoryLimit: 0,
    memoryUnit: 'M',
  } as AdvancedState,
})
const installing = ref(false)

/** 兼容尚未返回 envFields 的旧版服务端。 */
const ENV_SPECS: Record<
  string,
  Array<{ key: string; label: string; required: boolean; secret: boolean; placeholder: string; defaultVal?: string }>
> = {
  mysql: [{ key: 'MYSQL_ROOT_PASSWORD', label: 'root 口令', required: true, secret: true, placeholder: '至少 8 位' }],
  redis: [{ key: 'REDIS_PASSWORD', label: '访问口令', required: false, secret: true, placeholder: '留空表示不设口令' }],
  wordpress: [
    { key: 'WORDPRESS_DB_HOST', label: '数据库地址', required: true, secret: false, placeholder: 'mysql:3306', defaultVal: 'mysql:3306' },
    { key: 'WORDPRESS_DB_USER', label: '数据库账号', required: true, secret: false, placeholder: 'wordpress', defaultVal: 'wordpress' },
    { key: 'WORDPRESS_DB_PASSWORD', label: '数据库口令', required: true, secret: true, placeholder: '' },
    { key: 'WORDPRESS_DB_NAME', label: '数据库名', required: true, secret: false, placeholder: 'wordpress', defaultVal: 'wordpress' },
  ],
  jumpserver: [
    { key: 'SECRET_KEY', label: '会话密钥', required: true, secret: true, placeholder: '至少 50 位随机字符' },
    { key: 'BOOTSTRAP_TOKEN', label: '组件通信令牌', required: true, secret: true, placeholder: '至少 16 位' },
  ],
  'zabbix-proxy': [{ key: 'ZBX_SERVER_HOST', label: 'Zabbix Server 地址', required: true, secret: false, placeholder: '10.0.0.10' }],
  'deepseek-harness': [{ key: 'DEEPSEEK_API_KEY', label: 'API Key', required: false, secret: true, placeholder: '留空可先进界面配置' }],
  'hermes-agent': [{ key: 'OPENAI_API_KEY', label: '模型 API Key', required: false, secret: true, placeholder: '支持任意 OpenAI 兼容端点' }],
  frps: [{ key: 'FRP_TOKEN', label: '认证令牌', required: false, secret: true, placeholder: '客户端须填写相同的值' }],
  frpc: [
    { key: 'FRP_SERVER_ADDR', label: '服务端地址', required: true, secret: false, placeholder: 'frp.example.com' },
    { key: 'FRP_SERVER_PORT', label: '服务端端口', required: true, secret: false, placeholder: '7000', defaultVal: '7000' },
    { key: 'FRP_TOKEN', label: '认证令牌', required: false, secret: true, placeholder: '与服务端一致' },
  ],
}

const envFields = computed(() => (installTarget.value ? installTarget.value.envFields ?? ENV_SPECS[installTarget.value.key] ?? [] : []))

function openInstall(app: AppItem) {
  if (!state.value?.dockerAvailable || app.installState === 'running' || installing.value) return
  installTarget.value = app
  installHostId.value = hostId.value
  stopPolling()
  installStage.value = 'form'
  installLog.value = []
  installFailReason.value = ''
  installForm.value = {
    hostPort: app.defaultPort || Number(app.containerPort),
    tag: app.versions[0]?.tag ?? '',
    env: {},
    advanced: {
      containerName: '',
      allowPort: false,
      restartPolicy: 'unless-stopped',
      cpuLimit: 0,
      memoryLimit: 0,
      memoryUnit: 'M',
    },
  }
  for (const f of envFields.value) {
    installForm.value.env[f.key] = f.defaultVal ?? ''
  }
  installOpen.value = true
}

function openProgress(app: AppItem) {
  if (!hostId.value || !hasReceipt(app)) return
  installTarget.value = app
  installHostId.value = hostId.value
  installOpen.value = true
  startPolling(hostId.value, app.key, app.runId ?? undefined)
}

async function selectInstallHost(id: number) {
  if (installing.value || !hosts.value.some(h => h.id === id)) return
  installHostId.value = id
  await selectHost(id)
}
function diagnoseInstall() {
  const app = installTarget.value, id = installHostId.value
  if (!app || !id || !installOpen.value || hostId.value !== id || !['failed','unknown'].includes(installStage.value)) return
  const outcome = installStage.value === 'failed' ? '部署失败' : '部署结果待核对'
  const prompt = `请协助排查当前主机的 ${app.name}（${app.key}）。应用商店显示：${outcome}。请先只读核对 Docker 和该应用的部署状态，给出证据和下一步建议。`
  void router.push(resourceChat({hostId:id}, prompt))
}

/** 容器名与 Docker 的规则一致：字母数字开头，只含字母数字下划线短横线。 */
const CONTAINER_NAME = /^[a-zA-Z0-9][a-zA-Z0-9_-]{0,62}$/

async function submitInstall() {
  const app = installTarget.value
  const targetHostId = installHostId.value
  if (!installOpen.value || installStage.value !== 'form' || loading.value || !state.value?.dockerAvailable || !targetHostId || !app ||
    targetHostId !== hostId.value || installing.value || !state.value.apps.some(a => a.key === app.key && a.installState !== 'running')) return
  const port = Number(installForm.value.hostPort)
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    ElMessage.warning('端口须为 1~65535 之间的整数')
    return
  }
  if (!installForm.value.tag) {
    ElMessage.warning('请选择版本')
    return
  }
  for (const f of envFields.value) {
    if (f.key === 'MEILI_MASTER_KEY' && (installForm.value.env[f.key] || '').trim().length < 16) {
      ElMessage.warning('Meilisearch 主密钥至少需要 16 个字符')
      return
    }
    if (f.required && !String(installForm.value.env[f.key] ?? '').trim()) {
      ElMessage.warning(`「${f.label}」不能为空`)
      return
    }
  }
  const adv = installForm.value.advanced
  const name = (adv.containerName || '').trim()
  if (name && !CONTAINER_NAME.test(name)) {
    ElMessage.warning('容器名只能包含字母、数字、下划线与短横线，且不能以符号开头')
    return
  }
  const cpu = Number(adv.cpuLimit) || 0
  if (cpu < 0 || cpu > maxCpu) {
    ElMessage.warning(`CPU 限制必须在 0~${maxCpu} 核之间`)
    return
  }
  const mem = Number(adv.memoryLimit) || 0
  const memMb = adv.memoryUnit === 'G' ? mem * 1024 : mem
  if (mem < 0 || memMb > 262144) {
    ElMessage.warning('内存限制不能超过 256 GB')
    return
  }
  installing.value = true
  try {
    const r = await installApp(targetHostId, app.key, {
      hostPort: port,
      tag: installForm.value.tag,
      env: Object.entries(installForm.value.env).map(([key, value]) => ({ key, value: String(value) })),
      advanced: {
        containerName: name || undefined,
        allowPort: adv.allowPort,
        restartPolicy: adv.restartPolicy,
        cpuLimit: cpu,
        memoryLimit: mem,
        memoryUnit: adv.memoryUnit,
      },
    })
    if (disposed) return
    if (r.code !== 0) throw new Error(r.message || '部署失败')
    // 先把日志窗口打开，再切主机 —— 切换会顺带刷新列表，不该让用户干等
    installForm.value.env = {}
    if (installOpen.value && targetHostId === hostId.value && installTarget.value?.key === app.key) {
      startPolling(targetHostId, app.key, r.data.runId)
    } else if (targetHostId === hostId.value) await load()
  } catch (e) {
    if (!disposed) ElMessage.error(toErrorText(e, '部署失败'))
  } finally {
    installing.value = false
  }
}

// ---------------- 启停 / 卸载 ----------------
async function control(app: AppItem, action: 'start' | 'stop' | 'restart') {
  const id = hostId.value, epoch = hostEpoch
  if (!id || acting.value || !state.value?.dockerAvailable) return
  const label = action === 'start' ? '启动' : action === 'stop' ? '停止' : '重启'
  if (action !== 'start') {
    try {
      await ElMessageBox.confirm(
        action === 'stop'
          ? `停止后 ${app.name} 提供的服务会立即中断，确认停止？`
          : `重启期间 ${app.name} 会短暂中断，确认重启？`,
        `确认${label}`,
        { confirmButtonText: label, cancelButtonText: '取消', type: 'warning' },
      )
    } catch {
      return
    }
  }
  acting.value = true
  try {
    if (epoch !== hostEpoch || disposed || !state.value?.apps.some(a => a.key === app.key && a.installed)) return
    const r = await controlApp(id, app.key, action)
    if (r.code !== 0) throw new Error(r.message || `${label}失败`)
    ElMessage.success(`已${label} ${app.name}`)
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, `${label}失败`))
  } finally {
    acting.value = false
  }
}

async function removeApp(app: AppItem) {
  const id = hostId.value, epoch = hostEpoch
  if (!id || acting.value || !state.value?.dockerAvailable) return
  try {
    await ElMessageBox.confirm(
      `卸载 ${app.name}？容器会停止并移除。默认保留数据目录与命名卷，需要一并删除请在下一步选择。`,
      `确认卸载 ${app.name}`,
      { confirmButtonText: '下一步', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  let purge = false
  if (epoch !== hostEpoch || disposed) return
  try {
    await ElMessageBox.confirm(
      '是否同时删除数据？删除后该应用的全部数据不可恢复。',
      '删除数据',
      {
        confirmButtonText: '同时删除数据',
        cancelButtonText: '保留数据',
        distinguishCancelAndClose: true,
        type: 'warning',
      },
    )
    purge = true
  } catch (action) {
    if (action !== 'cancel') return
  }
  acting.value = true
  try {
    if (epoch !== hostEpoch || disposed || !state.value?.apps.some(a => a.key === app.key && a.installed)) return
    const r = await uninstallApp(id, app.key, purge)
    if (r.code !== 0) throw new Error(r.message || '卸载失败')
    ElMessage.success(`${app.name} 已卸载`)
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '卸载失败'))
  } finally {
    acting.value = false
  }
}

onMounted(() => {
  if (hostId.value) void load()
})
onBeforeUnmount(() => {
  disposed = true
  loadVersion++
  stopPolling()
})
</script>

<template>
  <div class="sk-page app-store-page">
    <ResourceHeading title="应用商店">
      <template #meta><span v-if="state && currentHost">{{ currentHost.name }} · {{ allApps.length }} 个应用<template v-if="state.dockerAvailable"> · 已安装 {{ installedCount }} 个</template></span></template>
      <template #actions>
        <HostSelect
          :model-value="hostId"
          :hosts="hosts"
          placeholder="选择目标主机"
          class="as-host-picker"
          :disabled="installing || acting"
          :loading="hostsLoading"
          @change="selectHost"
        />
        <button type="button" class="sk-btn" :disabled="!hostId || loading" @click="load">刷新</button>
      </template>
      <template v-if="state && !hostsLoading && !hostsError && hosts.length && !error" #tabs>
        <ModuleTabs v-model="view" :tabs="[
          {key:'all',label:'应用目录',count:allApps.length},
          {key:'installed',label:'已安装',count:installedCount},
          {key:'deployments',label:'部署记录',count:receipts.length},
        ]" aria-label="应用视图" />
      </template>
    </ResourceHeading>

    <div class="sk-body">
      <PanelState v-if="hostsLoading" kind="loading" title="正在读取主机列表…" />
      <PanelState v-else-if="hostsError" kind="error" title="主机列表加载失败" :message="hostsError" @retry="reloadHosts" />
      <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，即可浏览应用目录、安装应用并查看部署记录。" icon="server">
        <HostSetupLink />
      </PanelState>
      <template v-else-if="error">
        <HostCredentialAlert v-if="credentialBroken" :message="error" :host-id="hostId" />
        <PanelState v-else kind="error" title="读取应用列表失败" :message="error" @retry="load" />
      </template>
      <PanelState v-else-if="loading && !state" kind="loading" title="正在读取应用目录…" />
      <template v-else-if="state">
        <div v-if="!state.dockerAvailable" class="as-blocked" role="status">
          <strong>Docker 环境未就绪</strong><span>{{ state.message || '无法读取 Docker 服务，请核对服务状态及主机账号权限。' }}</span>
          <button type="button" class="link-btn" @click="load">重新读取</button>
        </div>
        <section class="as-browser" :class="{ 'as-split': view !== 'deployments' }">
          <div v-if="view !== 'deployments'" class="as-cats" role="group" aria-label="应用分类">
            <button v-for="c in categories" :key="c.key" type="button" class="as-cat" :aria-pressed="category === c.key"
              @click="category = c.key">{{ c.label }} <span>{{ c.count }}</span></button>
          </div>
          <div class="as-results">
          <header class="as-tools">
            <h2>{{ view === 'deployments' ? '最近部署' : category !== 'all' ? categories.find(c => c.key === category)?.label : view === 'installed' ? '本机应用' : '全部应用' }} <small role="status">{{ shownApps.length }}</small></h2>
            <label class="as-query"><RIcon name="search" :size="16" /><input v-model="keyword" type="search" aria-label="搜索应用" placeholder="搜索名称、用途、端口或版本" /></label>
            <button v-if="view === 'deployments'" type="button" class="sk-btn as-clear"
              :disabled="!clearable.length || loading || clearing"
              :title="clearable.length ? '清空当前主机所有已结束的部署记录' : '没有可清空的已结束记录'"
              @click="clearReceipts"><RIcon name="trash-2" :size="15" />清空记录</button>
            <div v-else class="as-layout" role="group" aria-label="显示方式">
              <button type="button" aria-label="卡片视图" :aria-pressed="!compact" @click="compact=false"><RIcon name="layout-grid" /></button>
              <button type="button" aria-label="列表视图" :aria-pressed="compact" @click="compact=true"><RIcon name="list" /></button>
            </div>
          </header>
          <ul v-if="shownApps.length && view === 'deployments'" class="as-runs">
            <li v-for="a in shownApps" :key="a.key">
              <div><strong>{{ a.name }}</strong><small>{{ a.categoryLabel }}</small></div>
              <span class="as-state" :class="'is-' + phaseTone(a)">{{ phaseLabel(a) }}</span>
              <button type="button" class="sk-btn" @click="openProgress(a)">{{ a.installState === 'running' ? '查看进度' : '查看日志' }}</button>
            </li>
          </ul>
          <div v-else-if="shownApps.length" class="as-grid" :class="{ compact }">
            <article v-for="a in shownApps" :key="a.key" class="as-card" :class="{ 'is-installed': a.installed }" :aria-label="a.name">
              <header>
                <div class="as-icon-box">
                  <img v-if="appIconUrl(a.key)" class="as-icon" :src="appIconUrl(a.key)!" alt="" loading="lazy" />
                  <span v-else class="as-icon as-fallback" aria-hidden="true" :style="{background:appIconColor(a.key)}">{{ a.name.slice(0,1) }}</span>
                </div>
                <div class="as-title-col">
                  <div class="as-title-row">
                    <h3>{{ a.name }}</h3>

                  </div>
                  <div class="as-card-meta">
                    <span v-if="a.installed || hasReceipt(a)" class="as-state" :class="'is-' + phaseTone(a)">{{ phaseLabel(a) }}</span>
                    <code v-if="a.installedTag || !a.installed">{{ a.installedTag || a.versions[0]?.tag }}</code>
                    <small v-if="!a.installed">默认端口 {{ a.defaultPort }}</small>
                  </div>
                </div>
              </header>
              <p>{{ a.summary }}</p>
              <footer>
                <span class="as-cat-pill">{{ a.categoryLabel }}</span>
                <div class="as-card-btns">
                  <button v-if="hasReceipt(a)" type="button" class="sk-btn as-pill-btn" @click="openProgress(a)">{{ a.installState === 'running' ? '查看进度' : '查看日志' }}</button>
                  <template v-if="a.installed">
                    <el-dropdown placement="bottom-end" trigger="click" :disabled="acting || !state.dockerAvailable">
                      <button type="button" class="sk-btn as-pill-btn as-manage-btn" :aria-label="'管理 ' + a.name" :disabled="acting || !state.dockerAvailable">管理 ▾</button>
                      <template #dropdown><el-dropdown-menu>
                        <el-dropdown-item :disabled="a.running" @click="control(a,'start')">启动</el-dropdown-item>
                        <el-dropdown-item :disabled="!a.running" @click="control(a,'stop')">停止</el-dropdown-item>
                        <el-dropdown-item @click="control(a,'restart')">重启</el-dropdown-item>
                        <el-dropdown-item divided @click="openInstall(a)">重新部署</el-dropdown-item>
                        <el-dropdown-item @click="removeApp(a)">卸载</el-dropdown-item>
                      </el-dropdown-menu></template>
                    </el-dropdown>
                  </template>
                  <button v-else-if="a.installState !== 'running'" type="button" class="sk-btn as-pill-btn as-install"
                    :disabled="acting || installing || !state.dockerAvailable" @click="openInstall(a)">{{ a.installState === 'failed' ? '重新安装' : '安装' }}</button>
                </div>
              </footer>
            </article>
          </div>
          <PanelState v-else kind="empty" :title="keyword || category !== 'all' ? '无匹配的应用' : view === 'installed' ? '该主机暂无已安装应用' : view === 'deployments' ? '该主机暂无部署记录' : '应用目录为空'">
            <button v-if="keyword || category !== 'all'" type="button" class="sk-btn" @click="category='all'; keyword=''">清除筛选</button>
          </PanelState>
          </div>
        </section>
      </template>
    </div>

    <!-- ==================== 安装弹窗 ==================== -->
    <el-dialog
      v-model="installOpen"
      :title="installStage === 'form' ? (installTarget ? '部署 ' + installTarget.name : '安装应用') : '部署记录 · ' + destinationName"
      width="min(720px, 94vw)"
      class="as-drawer"
      :close-on-click-modal="!installing" :close-on-press-escape="!installing" :show-close="!installing" align-center append-to-body>
      <div v-if="installTarget && installStage === 'form'" class="as-form">
        <!-- 基本信息分组 -->
        <section class="as-section">
          <h3 class="as-section-title">基本信息</h3>
          <p class="as-intro">{{ installTarget.summary }}</p>
          <p v-if="installTarget.note" class="as-note-box">{{ installTarget.note }}</p>

          <div class="as-field">
            <label class="as-label"><em>*</em> 主机</label>
            <el-select :model-value="installHostId" aria-label="安装目标主机" :disabled="installing" style="width: 100%" @change="selectInstallHost">
              <el-option v-for="h in hosts" :key="h.id" :label="h.name" :value="h.id" />
            </el-select>
          </div>

          <div class="as-field">
            <label class="as-label"><em>*</em> 名称</label>
            <el-input :model-value="installTarget.key" readonly />
          </div>

          <div class="as-field">
            <label class="as-label"><em>*</em> 版本</label>
            <el-select v-model="installForm.tag" aria-label="安装版本" style="width: 100%">
              <el-option
                v-for="v in installTarget.versions"
                :key="v.tag"
                :label="v.label"
                :value="v.tag"
              >
                <span class="as-opt">
                  <span>{{ v.label }}</span>
                  <span v-if="v.note" class="as-opt-note">{{ v.note }}</span>
                </span>
              </el-option>
            </el-select>
          </div>

          <!-- 应用要求的环境变量（口令类等），放在版本之后、端口之前 -->
          <div v-for="f in envFields" :key="f.key" class="as-field">
            <label class="as-label">
              <em v-if="f.required">*</em> {{ f.label }}
            </label>
            <el-input
              v-model="installForm.env[f.key]"
              :aria-label="f.label"
              :type="f.secret ? 'password' : 'text'"
              :show-password="f.secret"
              :placeholder="f.placeholder ?? undefined"
            />
          </div>

          <div class="as-field">
            <label class="as-label"><em>*</em> 端口</label>
            <el-input v-model.number="installForm.hostPort" aria-label="宿主机端口" placeholder="宿主机端口" />
            <p class="as-help">
              映射到容器 {{ installTarget.containerPort }} 端口。宿主机端口被占用时请更换。
            </p>
          </div>
        </section>

        <!-- 高级设置：用原生 details，可折叠，默认收起 -->
        <details class="as-advanced">
          <summary class="as-advanced-head">高级设置</summary>

          <div class="as-advanced-body">
            <div class="as-field">
              <label class="as-label">容器名称</label>
              <el-input
                v-model="installForm.advanced.containerName"
                placeholder="可以为空，为空自动生成"
              />
            </div>

            <div class="as-field">
              <el-checkbox v-model="installForm.advanced.allowPort">
                端口外部访问
              </el-checkbox>
              <p class="as-help">
                不勾选时端口只绑 127.0.0.1，只有主机本机能访问；勾选后对外开放。
              </p>
            </div>

            <div class="as-field">
              <label class="as-label">重启规则</label>
              <el-select v-model="installForm.advanced.restartPolicy" aria-label="重启规则" style="width: min(300px,100%)">
                <el-option label="不重启" value="no" />
                <el-option label="一直重启" value="always" />
                <el-option label="失败后重启（默认重启 5 次）" value="on-failure" />
                <el-option label="未手动停止则重启" value="unless-stopped" />
              </el-select>
            </div>

            <div class="as-field">
              <label class="as-label">CPU 限制</label>
              <el-input v-model.number="installForm.advanced.cpuLimit" type="number" class="as-num">
                <template #append>核心数</template>
              </el-input>
              <p class="as-help">限制为 0 则关闭限制，最大可用为 {{ maxCpu }} 核。</p>
            </div>

            <div class="as-field">
              <label class="as-label">内存限制</label>
              <el-input v-model.number="installForm.advanced.memoryLimit" type="number" class="as-num">
                <template #append>
                  <el-select v-model="installForm.advanced.memoryUnit" class="as-unit">
                    <el-option label="MB" value="M" />
                    <el-option label="GB" value="G" />
                  </el-select>
                </template>
              </el-input>
              <p class="as-help">
                限制为 0 则关闭限制，最大可用为
                {{ installForm.advanced.memoryUnit === 'G' ? 256 : 262144 }}{{ installForm.advanced.memoryUnit }}B。
              </p>
            </div>
          </div>
        </details>

        <p v-if="loading || !state?.dockerAvailable || state?.apps.find(a => a.key === installTarget?.key)?.installState === 'running'" class="as-note-box">
          {{ loading ? '正在核对目标主机的部署状态…' : !state?.dockerAvailable ? '目标主机的 Docker 环境未就绪' : '目标主机正在部署此应用' }}
        </p>
        <p v-else-if="state.apps.some(a => a.key === installTarget?.key && a.installed)" class="as-note-box">将重新部署 {{ destinationName }} 上已安装的 {{ installTarget.name }}。</p>

        <div class="as-preview">
          <div class="as-preview-title">将部署到</div>
          <code class="mono">/opt/aiops-apps/{{ installTarget.key }}/docker-compose.yml</code>
        </div>
      </div>

      <!-- 部署日志：实时展示后台 compose 输出 -->
      <div v-else-if="installTarget" class="as-progress">
        <div class="as-progress-head">
          <span
            class="as-spinner"
            :class="{ 'is-done': installStage === 'done', 'is-failed': installStage === 'failed', 'is-unknown': installStage === 'unknown' }"
          />
          <span class="as-progress-title">{{ installHeadline }}</span>
        </div>
        <pre ref="consoleBox" class="as-console" tabindex="0" aria-label="部署日志">{{ installLog.join('\n') || '尚未收到输出' }}</pre>
        <p v-if="installFailReason" class="as-progress-error">{{ installFailReason }}</p>
      </div>
      <template #footer>
        <div class="as-footer">
          <template v-if="installStage === 'form'">
            <el-button :disabled="installing" @click="installOpen = false">取消</el-button>
            <el-button type="primary" :disabled="installing || loading || !state?.dockerAvailable || state?.apps.find(a => a.key === installTarget?.key)?.installState === 'running'" @click="submitInstall">
              {{ installing ? '正在提交…' : '确认部署' }}
            </el-button>
          </template>
          <template v-else>
            <el-checkbox v-model="installFollow" class="as-follow">跟随日志</el-checkbox>
            <el-button v-if="installStage === 'unknown' && installHostId && installTarget" @click="startPolling(installHostId, installTarget.key, activeRunId)">重新读取进度</el-button>
            <el-button v-if="installStage === 'failed' || installStage === 'unknown'" class="sk-btn-ai" @click="diagnoseInstall">AI 排查</el-button>
            <el-button :disabled="!installLog.length" @click="downloadLog">下载日志</el-button>
            <el-button type="primary" @click="installOpen = false">
              {{ installStage === 'running' ? '后台运行' : '完成' }}
            </el-button>
          </template>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.app-store-page { container: app-store / inline-size; }
.as-host-picker { width:210px; max-width:100%; }
.app-store-page .sk-body { display:grid; gap:10px; margin-top:10px; min-width:0; }
.mono { font-family:var(--font-mono); }
.as-browser { min-width:0; background:var(--bg-card); border:1px solid var(--card-border); border-radius:var(--r-md); box-shadow:var(--shadow-card); padding:18px 20px; }
.as-tools,.as-blocked { display:flex; align-items:center; flex-wrap:wrap; justify-content:space-between; gap:8px 16px; }
.as-blocked { padding:12px 16px; justify-content:flex-start; border-inline-start:3px solid var(--warn); background:var(--warn-soft); overflow-wrap:anywhere; }
.as-tools h2 { position:relative; padding-left:12px; font-size:16px; font-weight:600; margin:0; }
.as-tools h2::before { content:''; position:absolute; left:0; top:50%; width:4px; height:14px; margin-top:-7px; border-radius:10px; background:var(--accent); }
.as-split { display:grid; grid-template-columns:164px minmax(0,1fr); gap:22px; align-items:start; }
.as-results { min-width:0; container-type:inline-size; }
.as-tools h2 small { margin-left:6px; color:var(--text-muted); font-weight:400; }
.as-query { display:flex; align-items:center; padding:0 10px; gap:8px; color:var(--text-muted); margin-left:auto; border:1px solid var(--border-strong); border-radius:var(--r-sm); background:var(--bg-input); width:min(100%,320px); }
.as-intro { margin:0; color:var(--text-secondary); line-height:1.65; }
.as-clear { display:inline-flex; align-items:center; gap:6px; }
.as-clear:not(:disabled) { color:var(--danger); }
.as-query input { min-width:0; width:100%; height:34px; padding:0; border:0; color:var(--text); background:transparent; font:inherit; }
.as-layout { display:flex; gap:2px; padding:3px; background:var(--bg-subtle); border-radius:var(--r-sm); }
.as-layout button { display:grid; place-items:center; width:34px; height:30px; border:0; border-radius:5px; background:transparent; color:var(--text-muted); cursor:pointer; }
.as-layout button[aria-pressed=true] { color:var(--accent); background:var(--bg-card); box-shadow:var(--shadow-card); }
.as-cats { display:grid; gap:4px; padding-right:14px; border-right:1px solid var(--border); }
.as-cat { display:flex; align-items:center; justify-content:space-between; gap:10px; cursor:pointer; padding:10px; border:1px solid transparent; border-radius:var(--r-sm); font:inherit; font-size:13px; color:var(--text-muted); background:transparent; }
.as-cat span { font-size:12px; font-variant-numeric:tabular-nums; }
.as-grid.compact { grid-template-columns:minmax(0,1fr); gap:0; }
.as-grid.compact .as-card { padding:14px 4px; border:0; border-bottom:1px solid var(--border); border-radius:0; box-shadow:none; }
@container (min-width:760px) {
  .compact .as-card { display:grid; grid-template-columns:minmax(235px,1fr) minmax(140px,1.2fr) minmax(170px,auto); align-items:center; gap:20px; }
  .compact .as-card footer { padding:0; border:0; }
}
@media(max-width:1050px) {
  .as-split { grid-template-columns:minmax(0,1fr); gap:10px; }
  .as-cats { display:flex; overflow:auto; padding:0 0 6px; border:0; }
  .as-cat { white-space:nowrap; padding:7px 10px; }
}
@media(max-width:640px) { .as-query { order:3; width:100%; } }
.as-cat:hover { background:var(--bg-hover); color:var(--accent); }
.as-cat[aria-pressed=true] { border-color:var(--accent-border); color:var(--accent); background:var(--accent-soft); font-weight:500; }
.as-grid { display:grid; grid-template-columns:repeat(auto-fill,minmax(min(100%,280px),1fr)); gap:12px; margin-top:12px; }
.as-card { display:flex; flex-direction:column; gap:12px; padding:16px 18px; min-width:0; border:1px solid var(--card-border); border-radius:8px; background:var(--bg-card); box-shadow:0 1px 2px rgb(15 23 42 / 0.03); }
.as-card.is-installed { border-color:color-mix(in srgb, var(--success-border) 70%, var(--card-border)); }
.as-card header,.as-card footer,.as-card-meta,.as-title-row,.as-card-btns { display:flex; align-items:center; flex-wrap:wrap; gap:8px; }
.as-card header { flex-wrap:nowrap; gap:14px; align-items:center; }
.as-icon-box { width:52px; height:52px; flex:none; display:grid; place-items:center; border-radius:12px; background:var(--bg-subtle); border:1px solid var(--border); padding:8px; box-sizing:border-box; }
.as-title-col { flex:1; min-width:0; display:flex; flex-direction:column; gap:4px; }
.as-card h3 { margin:0; font-size:15.5px; font-weight:600; color:var(--text); overflow-wrap:anywhere; }
.as-installed-pill { padding:1px 8px; border-radius:999px; background:var(--success-soft); border:1px solid var(--success-border); color:var(--success-text,var(--success)); font-size:11.5px; font-weight:500; line-height:1.5; }
.as-icon-box:has(img) { background:#f8faff; }
.as-icon { flex:none; width:34px; height:34px; object-fit:contain; }
.as-fallback { display:grid; place-items:center; width:34px; height:34px; color:white; border-radius:8px; font-weight:600; font-size:15px; }
.as-card p { flex:1; margin:0; color:var(--text-muted); line-height:1.55; font-size:13px; overflow-wrap:anywhere; text-wrap:pretty; }
.as-card small,.as-card code,.as-runs small { color:var(--text-muted); font-size:12px; overflow-wrap:anywhere; }
.as-card code { padding:1px 6px; border-radius:4px; background:var(--bg-subtle); border:1px solid var(--border); }
.as-card footer { padding-top:10px; border-top:1px solid var(--border-faint); justify-content:space-between; }
.as-cat-pill { padding:2px 8px; border-radius:4px; background:var(--bg-subtle); color:var(--text-muted); font-size:12px; }
.as-pill-btn { height:32px !important; min-height:32px !important; padding:0 13px !important; border-radius:var(--r-sm) !important; font-size:12.5px !important; }
.as-install { color:var(--accent) !important; background:var(--accent-soft) !important; border-color:var(--accent-border) !important; font-weight:500; }
.as-install:hover:not(:disabled) { background:var(--accent) !important; border-color:var(--accent) !important; color:var(--bg-card) !important; }
.as-manage-btn { background:var(--bg-subtle); }
.as-state { display:inline-flex; align-items:center; gap:5px; color:var(--text-muted); font-size:var(--fs-xs); }
.as-state::before { content:''; width:6px; height:6px; border-radius:50%; background:currentColor; }
.as-state.is-failed { color:var(--danger-text,var(--danger)); }
.as-state.is-running { color:var(--success-text,var(--success)); }
.as-state.is-warning { color:var(--warn-text,var(--warn)); }
.as-runs { padding:0; list-style:none; margin:12px 0 0; }
.as-runs li { display:flex; align-items:center; flex-wrap:wrap; gap:8px 16px; padding:12px 0; border-top:1px solid var(--border); }
.as-runs li > div { flex:1; min-width:min(100%,140px); }
.as-runs small { display:block; margin-top:3px; }
.as-cats :focus-visible,.as-tools :focus-visible,.as-card :focus-visible { outline:2px solid var(--accent); outline-offset:-2px; }
@container app-store (max-width: 490px) {
  .as-browser { padding:12px 10px; }
  .as-card { padding:12px; gap:8px; }
  .as-tools input { width:100%; }
}

/* ==================== 安装弹窗 ==================== */
/* 表单项间距 18px */
.as-form {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

/* 表单分组：左侧一条竖线把「基本信息」与「高级设置」分开 */
.as-section {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.as-section-title {
  margin: 0;
  color: var(--text);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.4;
}

/* 字段：标签在输入框上方，标签与控件间隔 8px */
.as-field {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.as-label {
  color: var(--text-muted);
  font-size: 14px;
  font-weight: 400;
  line-height: 22px;
}

.as-label em {
  margin-right: 4px;
  color: var(--danger);
  font-style: normal;
}

/* 说明文字：12px，与控件之间靠自身行高形成留白 */
.as-help {
  margin: 0;
  color: var(--text-faint);
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-line;
  overflow-wrap: anywhere;
}

.as-help code {
  padding: 0 4px;
  border-radius: 3px;
  background: var(--bg-inset);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
}

/* 高级设置：原生 details，标题前自动带三角 */
.as-advanced {
  border-top: 1px solid var(--border);
  padding-top: 16px;
}

.as-advanced-head {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--text);
  font-size: 15px;
  font-weight: 600;
  line-height: 1.5;
  cursor: pointer;
  user-select: none;
  list-style: none;
}

.as-advanced-head::-webkit-details-marker {
  display: none;
}

/* 自绘三角：收起时朝右，展开时朝下 */
.as-advanced-head::before {
  content: '';
  width: 6px;
  height: 6px;
  border-right: 1.5px solid var(--text-muted);
  border-bottom: 1.5px solid var(--text-muted);
  transform: rotate(-45deg);
  transition: transform var(--dur-fast) var(--ease-out);
}

.as-advanced[open] .as-advanced-head::before {
  transform: rotate(45deg);
}

.as-advanced-body {
  display: flex;
  flex-direction: column;
  gap: 18px;
  padding-top: 18px;
}

/* CPU / 内存输入框占 40% 宽，右侧带单位后缀 */
.as-num {
  width: 40%;
}

/* 内存单位的窄选择器：贴在输入框右侧当后缀 */
.as-unit {
  width: 100px;
}

.as-form-head {
  display: flex;
  align-items: center;
  gap: 12px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--border);
}

.as-form-head .as-icon {
  flex: none;
  margin-top: 0;
}

.as-form-title {
  min-width: 0;
}

.as-form-name {
  color: var(--text);
  font-size: 16px;
  font-weight: 600;
}

.as-form-summary {
  margin-top: 4px;
  color: var(--text-muted);
  font-size: 13px;
}

.as-opt {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.as-opt-note {
  color: var(--text-faint);
  font-size: 12px;
}

.as-note-box {
  margin: 0;
  padding: 10px 12px;
  border: 1px solid var(--warn-border);
  border-radius: var(--r-sm);
  background: var(--warn-soft);
  color: var(--text-muted);
  font-size: 12.5px;
  line-height: 1.7;
}

.as-preview {
  padding: 10px 12px;
  border: 1px solid var(--card-border);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
}

.as-preview-title {
  margin-bottom: 6px;
  color: var(--text-faint);
  font-size: 12px;
}

.as-preview code {
  color: var(--text);
  font-size: 12px;
  overflow-wrap: anywhere;
}

.as-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
}

.as-footer { flex-wrap:wrap; }
.as-spinner.is-unknown { animation:none; background:var(--warn); }

/* ==================== 部署日志 ==================== */
.as-progress {
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: 100%;
  min-height: 0;
}

.as-progress-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.as-progress-title {
  color: var(--text);
  font-size: 14px;
  font-weight: 700;
}

.as-spinner {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: var(--accent);
  animation: as-pulse 1.2s ease-in-out infinite;
}

.as-spinner.is-done {
  background: var(--success);
  animation: none;
}

.as-spinner.is-failed {
  background: var(--danger);
  animation: none;
}

@keyframes as-pulse {
  0%,
  100% {
    opacity: 1;
    transform: scale(1);
  }
  50% {
    opacity: 0.35;
    transform: scale(0.75);
  }
}

/* 控制台：深底等宽部署日志窗口 */
.as-console {
  flex: 1;
  min-height: 320px;
  max-height: calc(100vh - 220px);
  margin: 0;
  padding: 12px 14px;
  overflow: auto;
  border-radius: var(--r-sm);
  background: var(--term-bg);
  color: var(--term-text);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  line-height: 1.7;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.as-progress-error {
  margin: 0;
  color: var(--danger);
  font-size: var(--fs-xs);
}

.as-follow {
  margin-right: auto;
}
</style>

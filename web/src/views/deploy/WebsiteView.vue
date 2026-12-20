<script setup lang="ts">
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import HostSetupLink from '@/components/HostSetupLink.vue'
/**
 * 网站（nginx）。对应后端 Website 域。
 *
 * <p>平台只管理自己建的站点：`/etc/nginx/conf.d/aiops-{name}.conf`。
 * 主机上既有的站点配置一律只读、不出现在列表里 —— 那边的文件平台看不懂归属，
 * 也不该替人改。所有写操作写完都做 `nginx -t`，不通过自动回滚并显示 nginx 原文；
 * 校验通过也不自动 reload，「重载 nginx」是单独一个按钮。
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { toErrorText, type ApiResult } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  createWebsite,
  deleteWebsite,
  disableWebsite,
  enableWebsite,
  getWebsite,
  getWebsiteLogs,
  issueWebsiteCertificate,
  getWebsiteCertificate,
  importWebsiteCertificate,
  type WebsiteCertificateInfo,
  listWebsites,
  reloadNginx,
  updateWebsite,
  type WebsiteDetail,
  type WebsiteForm,
  type WebsiteSite,
  type WebsiteState,
} from '@/api/website'
import { useHostSelector } from '@/composables/useHostSelector'
import HostCredentialAlert from '@/components/HostCredentialAlert.vue'
import { isCredentialError } from '@/utils/credentialError'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import ServiceBlockedStage from '@/components/panel/ServiceBlockedStage.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import StatRow from '@/components/layout/StatRow.vue'
import MetricCard from '@/components/layout/MetricCard.vue'
import { useRoute, useRouter } from 'vue-router'
import { resourceChat } from '@/utils/resourceChat'
import { takeWebsiteDraft } from '@/utils/websiteDraft'

type Tab = 'sites' | 'overview' | 'certs'
const props = withDefaults(defineProps<{ section?: Tab }>(), { section: 'sites' })

const router = useRouter()
const route = useRoute()

/** 没装 nginx 时跳到应用商店，并把当前主机带过去：装到别的主机上等于白装。 */
function goAppStore() {
  router?.push({ name: 'apps', query: hostId.value ? { hostId: String(hostId.value) } : {} })
}

const data = ref<WebsiteState | null>(null)
const loading = ref(false)
const error = ref('')
const credentialBroken = computed(() => isCredentialError(error.value))
const tab = ref<Tab>(props.section)
watch(() => props.section, section => { tab.value = section })
const keyword = ref('')
const typeFilter = ref<'' | 'static' | 'proxy' | 'enabled' | 'ssl'>('')
const viewMode = ref<'table' | 'card'>('table')
const busy = ref(false)
const reloading = ref(false)
let loadVersion = 0
let hostVersion = 0

async function load() {
  if (!hostId.value) return
  const version = ++loadVersion
  const targetId = hostId.value
  loading.value = true
  error.value = ''
  try {
    const r = await listWebsites(targetId)
    if (version !== loadVersion || hostId.value !== targetId) return
    if (r.code !== 0) {
      error.value = r.message || '读取网站列表失败'
      return
    }
    if (r.data?.hostId !== targetId) throw new Error('站点列表与所选主机不一致')
    data.value = r.data
  } catch (e) {
    if (version === loadVersion) error.value = toErrorText(e, '读取网站列表失败')
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

const { hosts, hostId, currentHost, selectHost, hostsLoading, hostsError, reloadHosts } = useHostSelector(load, {page:['websites','website-certificates']})
const previewHtml = ref('')
const previewOpen = ref(false)

function designWebsite(kind: 'config' | 'html') {
  if (!hostId.value) return
  const prompt = kind === 'config'
    ? '请起草 Nginx 建站参数。先确认不明确的需求，再用 json 代码块给出 name、domains（逗号分隔）、type（static 或 proxy）、port、rootPath 和 upstream。\n\n建站需求：'
    : '请设计单文件静态网页，用 html 代码块给出完整文档，CSS 内嵌，图片使用内嵌数据，不依赖脚本或外部资源。\n\n页面用途、内容和风格：'
  void router.push(resourceChat({hostId:hostId.value}, prompt, false, {kind:'website',hostId:hostId.value}))
}

function discussSite(site: WebsiteSite) {
  if (!hostId.value || !data.value?.sites.includes(site)) return
  const prompt = `请只读排查 Nginx 站点「${site.name}」。它是${site.type === 'static' ? '静态站点' : '反向代理'}，监听 ${site.port}，当前${site.enabled ? '启用' : '停用'}。先核对运行状态，再说明可能原因和验证办法。\n\n遇到的问题：`
  void router.push(resourceChat({hostId:hostId.value}, prompt))
}

watch([() => route?.query.draft, hosts], async ([key, visible]) => {
  if (!key || !visible.length || route?.name !== 'websites') return
  const item = takeWebsiteDraft(key)
  if (!item) return
  if (!visible.some(h => h.id === item.hostId)) { ElMessage.error('草稿对应的主机已不可用'); return }
  if (hostId.value !== item.hostId) await selectHost(item.hostId)
  if (hostId.value !== item.hostId || route.name !== 'websites' || route.query.draft !== key) return
  if ('html' in item.draft) {
    previewHtml.value = item.draft.html
    previewOpen.value = true
  } else {
    editingName.value = ''
    form.value = item.draft.form
    dialogOpen.value = true
  }
})

function downloadPreview() {
  const url = URL.createObjectURL(new Blob([previewHtml.value], {type:'text/html;charset=utf-8'}))
  const link = document.createElement('a')
  link.href = url
  link.download = 'index.html'
  link.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}

const TYPE_TEXT: Record<string, string> = {
  static: '静态站点',
  proxy: '反向代理',
}

const sites = computed(() => {
  let list = data.value?.sites ?? []
  if (typeFilter.value === 'static') list = list.filter((s) => s.type === 'static')
  else if (typeFilter.value === 'proxy') list = list.filter((s) => s.type === 'proxy')
  else if (typeFilter.value === 'enabled') list = list.filter((s) => s.enabled)
  else if (typeFilter.value === 'ssl') list = list.filter((s) => s.ssl)
  const k = keyword.value.trim().toLowerCase()
  if (!k) return list
  return list.filter((s) =>
    [s.name, s.rootPath, s.upstream, ...s.domains].some((v) => (v || '').toLowerCase().includes(k)),
  )
})

const enabledCount = computed(() => (data.value?.sites ?? []).filter((s) => s.enabled).length)
const proxyCount = computed(() => (data.value?.sites ?? []).filter((s) => s.type === 'proxy').length)
const sslCount = computed(() => (data.value?.sites ?? []).filter((s) => s.ssl).length)

interface SitePreset {
  key: string
  title: string
  form: Partial<WebsiteForm>
}
const SITE_PRESETS: SitePreset[] = [
  {
    key: 'static',
    title: '静态网站托管',
    form: { name: 'web-site', domains: 'example.com', type: 'static', rootPath: '/var/www/site', upstream: '', port: 80 },
  },
  {
    key: 'proxy-app',
    title: '容器 / 本地服务反代',
    form: { name: 'app-proxy', domains: 'app.example.com', type: 'proxy', rootPath: '', upstream: '127.0.0.1:8080', port: 80 },
  },
  {
    key: 'proxy-api',
    title: 'API 网关反代',
    form: { name: 'api-gateway', domains: 'api.example.com', type: 'proxy', rootPath: '', upstream: '127.0.0.1:3000', port: 8080 },
  },
]


const configPreview = computed(() => {
  const f = form.value
  const name = f.name.trim() || 'demo'
  const domains = f.domains.split(',').map((d) => d.trim()).filter(Boolean).join(' ') || 'example.com'
  const port = f.port || 80
  const body = f.type === 'proxy'
    ? `    location / {\n        proxy_pass http://${f.upstream.trim() || '127.0.0.1:8080'};\n        proxy_set_header Host $host;\n        proxy_set_header X-Real-IP $remote_addr;\n    }`
    : `    root ${f.rootPath.trim() || '/var/www/' + name};\n    index index.html index.htm;\n    location / {\n        try_files $uri $uri/ /index.html;\n    }`
  return `# /etc/nginx/conf.d/aiops-${name}.conf\nserver {\n    listen ${port};\n    server_name ${domains};\n${body}\n}`
})

async function copyConfig(text?: string) {
  if (!text) return
  try {
    await navigator.clipboard.writeText(text)
    ElMessage.success('配置已复制到剪贴板')
  } catch {
    ElMessage.error('复制失败，请手动复制')
  }
}

/** nginx 都没有时整页写到底是哪一步缺，而不是只把按钮置灰。 */
const blockedReason = computed(() => {
  const d = data.value
  if (!d) return ''
  if (!d.nginxInstalled) return '目标主机未检测到 Nginx 服务，网站管理功能不可用。'
  if (!d.configDirPresent) return '目标主机不存在 /etc/nginx/conf.d 目录，无法托管站点配置。'
  return ''
})
const canWrite = computed(() => currentHost.value?.canWriteManaged !== false && !!data.value && data.value.hostId === hostId.value && !error.value && !blockedReason.value && !reloading.value)

function fmtDomains(s: WebsiteSite) {
  return s.domains.length ? s.domains.join(', ') : '—'
}

// ---------------- 重载 ----------------
async function doReload() {
  const target = hostId.value, version = hostVersion
  if (!target || !canWrite.value || busy.value) return
  try {
    await ElMessageBox.confirm(
      '重载将使 Nginx 重新读取配置，已建立的连接不会中断；若配置无效，Nginx 将继续使用原配置。',
      '确认重载 Nginx',
      { confirmButtonText: '重载', cancelButtonText: '取消', type: 'info' },
    )
  } catch {
    return
  }
  if (version !== hostVersion || !canWrite.value || busy.value) return
  reloading.value = true
  try {
    const r = await reloadNginx(target)
    if (version !== hostVersion) return
    if (r.code !== 0) {
      ElMessage.error(r.message || '重载失败')
      return
    }
    ElMessage.success('Nginx 已重载')
    await load()
  } catch (e) {
    if (version === hostVersion) ElMessage.error(toErrorText(e, '重载 Nginx 失败'))
  } finally {
    if (version === hostVersion) reloading.value = false
  }
}

// ---------------- 建站 / 改站 ----------------
const dialogOpen = ref(false)
const editingName = ref('')
const form = ref<WebsiteForm>(blankForm())

function blankForm(): WebsiteForm {
  return { name: '', domains: '', type: 'static', rootPath: '', upstream: '', port: 80 }
}

function openCreate() {
  if (!canWrite.value || busy.value) return
  editingName.value = ''
  form.value = blankForm()
  dialogOpen.value = true
}

function openEdit(row: WebsiteSite) {
  if (!canWrite.value || busy.value || !data.value?.sites.includes(row)) return
  editingName.value = row.name
  form.value = {
    name: row.name,
    domains: row.domains.join(', '),
    type: row.type,
    rootPath: row.rootPath,
    upstream: row.upstream,
    port: row.port,
  }
  dialogOpen.value = true
}

function validateForm(): string {
  const f = form.value
  if (!editingName.value && !/^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$/.test(f.name.trim())) {
    return '站点名只能用字母、数字、点、下划线和短横线，且以字母或数字开头'
  }
  if (!f.domains.trim()) return '至少填一个域名'
  if (!Number.isInteger(f.port) || f.port < 1 || f.port > 65535) return '端口须为 1~65535 之间的整数'
  if (f.type === 'static' && !f.rootPath.trim()) return '静态站点须填写根目录，例如 /var/www/blog'
  if (f.type === 'proxy') {
    const v = f.upstream.trim()
    if (!v) return '反向代理须填写上游地址，例如 127.0.0.1:8080'
    const port = Number(v.split(':')[1])
    if (port < 1 || port > 65535) return '上游端口须为 1~65535 之间的整数'
    if (!/^[^:/\s]+:\d{1,5}$/.test(v)) return '上游地址格式是 host:port，例如 127.0.0.1:8080'
  }
  return ''
}

async function submit() {
  if (!dialogOpen.value || !canWrite.value || busy.value) return
  const bad = validateForm()
  if (bad) {
    ElMessage.warning(bad)
    return
  }
  const name = editingName.value
  const body: WebsiteForm = {
    ...form.value,
    name: form.value.name.trim(),
    domains: form.value.domains.trim(),
    rootPath: form.value.rootPath.trim(),
    upstream: form.value.upstream.trim(),
  }
  if (await changeState(id => name ? updateWebsite(id, name, body) : createWebsite(id, body), '保存站点失败')) {
    dialogOpen.value = false
    ElMessage.success(name ? '站点已保存' : '站点已创建')
    // 建站后不会自动 reload，提示一句，避免用户以为「建了就能访问」
    if (!name) {
      ElMessage.info('配置已写入。要让新站点生效，请点击右上角「重载 Nginx」。')
    }
  }
}

async function changeState(request: (id: number) => Promise<ApiResult<WebsiteState>>, failure: string) {
  const id = hostId.value, version = hostVersion
  if (!id || !canWrite.value || busy.value) return false
  busy.value = true
  try {
    const result = await request(id)
    if (version !== hostVersion) return false
    if (result.code !== 0) throw new Error(result.message || failure)
    if (result.data?.hostId !== id) throw new Error('站点操作结果与所选主机不一致，请刷新核对')
    loadVersion++
    loading.value = false
    error.value = ''
    data.value = result.data
    return true
  } catch (e) {
    if (version === hostVersion) ElMessage.error(toErrorText(e, failure))
    return false
  } finally {
    if (version === hostVersion) busy.value = false
  }
}

// ---------------- 启停 / 删除 ----------------
async function toggle(row: WebsiteSite) {
  const version = hostVersion
  if (!data.value?.sites.includes(row)) return
  const action = row.enabled ? '停用' : '启用'
  try {
    await ElMessageBox.confirm(
      `${action}「${row.name}」只是把配置文件在 .conf 与 .conf.disabled 之间改名，配置内容不会丢。` +
        `修改后将执行 nginx -t 校验，重载 Nginx 后生效。`,
      `确认${action}`,
      { confirmButtonText: action, cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (version !== hostVersion || !data.value?.sites.includes(row)) return
  if (await changeState(id => row.enabled ? disableWebsite(id, row.name) : enableWebsite(id, row.name), `${action}失败`)) {
    ElMessage.success(`已${action}`)
  }
}

async function remove(row: WebsiteSite) {
  const version = hostVersion
  if (!data.value?.sites.includes(row)) return
  try {
    await ElMessageBox.confirm(
      `将删除站点「${row.name}」的配置文件 /etc/nginx/conf.d/aiops-${row.name}.conf。` +
        `网站目录里的文件不会删除。删除时同样执行 nginx -t 校验，未通过将自动恢复。`,
      '确认删除站点',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (version !== hostVersion || !data.value?.sites.includes(row)) return
  if (await changeState(id => deleteWebsite(id, row.name), '删除站点失败')) {
    if (detail.value?.site.name === row.name) detailOpen.value = false
    ElMessage.success('站点已删除')
  }
}

// ---------------- 自签证书 ----------------
async function issueCert(row: WebsiteSite) {
  const version = hostVersion
  if (!data.value?.sites.includes(row)) return
  try {
    await ElMessageBox.confirm(
      `平台会在主机上生成一张自签证书（有效期 365 天），给站点加上 HTTPS。` +
        `监听端口保持 ${row.port} 不变。自签证书浏览器会提示「不安全」，只适合内网或演示。` +
        `已经签过会覆盖旧证书。`,
      '签发自签证书',
      { confirmButtonText: '签发', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (version !== hostVersion || !data.value?.sites.includes(row)) return
  if (await changeState(id => issueWebsiteCertificate(id, row.name), '签发证书失败')) {
    ElMessage.success('已签发自签名证书，重载 Nginx 后生效')
  }
}

// ---------------- 详情弹窗 ----------------
const certOpen = ref(false), certLoading = ref(false), certError = ref('')
const certMode = ref<'detail' | 'import'>('detail'), certName = ref('')
const certInfo = ref<WebsiteCertificateInfo | null>(null)
const certForm = ref({ certificate: '', privateKey: '' })
let certVersion = 0
watch(certOpen, open => { if (!open) { certVersion++; certForm.value = { certificate: '', privateKey: '' }; certInfo.value = null } }, { flush: 'sync' })
async function openCertificate(row: WebsiteSite, mode: 'detail' | 'import') {
  if (!hostId.value || !data.value?.sites.includes(row)) return
  certMode.value = mode; certName.value = row.name; certInfo.value = null; certError.value = ''
  certForm.value = { certificate: '', privateKey: '' }; certOpen.value = true
  if (mode === 'detail') await loadCertificate()
}
async function loadCertificate() {
  if (!hostId.value) return
  const token = ++certVersion
  certLoading.value = true; certError.value = ''
  try {
    const r = await getWebsiteCertificate(hostId.value, certName.value)
    if (token !== certVersion) return
    if (r.code !== 0) throw new Error(r.message || '读取证书失败')
    certInfo.value = r.data
  } catch (e) { if (token === certVersion) certError.value = toErrorText(e, '读取证书失败') }
  finally { if (token === certVersion) certLoading.value = false }
}
async function saveCertificate() {
  if (!certForm.value.certificate.trim() || !certForm.value.privateKey.trim()) { ElMessage.error('请填写 PEM 证书和私钥'); return }
  const token = hostVersion, name = certName.value
  try { await ElMessageBox.confirm(`将替换「${name}」的证书并启用 HTTPS，监听端口保持不变。校验通过后需手动重载 Nginx。`, '导入证书', { type: 'warning', confirmButtonText: '导入', cancelButtonText: '取消' }) } catch { return }
  if (token !== hostVersion || !certOpen.value) return
  const body = { ...certForm.value }
  if (await changeState(id => importWebsiteCertificate(id, name, body), '导入证书失败')) {
    certOpen.value = false; ElMessage.success('证书已导入，重载 Nginx 后生效')
  }
  body.privateKey = ''
}
const detailOpen = ref(false)
const detail = ref<WebsiteDetail | null>(null)
const detailName = ref('')
const detailLoading = ref(false)
const detailError = ref('')
const detailTab = ref<'config' | 'access' | 'error'>('config')
let detailVersion = 0
let logsVersion = 0

watch(detailOpen, open => {
  if (!open) { detailVersion++; logsVersion++ }
}, { flush: 'sync' })

watch(hostId, () => {
  hostVersion++
  loadVersion++
  data.value = null
  detailOpen.value = false
  dialogOpen.value = false
  previewOpen.value = false
  certOpen.value = false
  certVersion++
  busy.value = false
  reloading.value = false
}, { flush: 'sync' })
onBeforeUnmount(() => { hostVersion++; loadVersion++; detailVersion++; logsVersion++; certVersion++; certForm.value.privateKey = '' })

async function openDetail(row: WebsiteSite) {
  if (!data.value?.sites.includes(row)) return
  detailName.value = row.name
  if (!hostId.value) return
  detailOpen.value = true
  detailTab.value = 'config'
  detail.value = null
  detailError.value = ''
  await loadDetail(row.name)
}

async function loadDetail(name: string) {
  if (!hostId.value || !detailOpen.value || detailName.value !== name) return
  const version = ++detailVersion
  logsVersion++
  detailLoading.value = true
  detailError.value = ''
  try {
    const r = await getWebsite(hostId.value, name)
    if (version !== detailVersion) return
    if (r.code !== 0) {
      detailError.value = r.message || '读取站点详情失败'
      return
    }
    if (r.data?.site.name !== name) throw new Error('站点详情与所选站点不一致')
    detail.value = r.data
  } catch (e) {
    if (version === detailVersion) detailError.value = toErrorText(e, '读取站点详情失败')
  } finally {
    if (version === detailVersion) detailLoading.value = false
  }
}

async function refreshLogs() {
  const s = detail.value?.site
  if (!hostId.value || !s || !detailOpen.value) return
  const version = ++logsVersion
  try {
    const r = await getWebsiteLogs(hostId.value, s.name, 100)
    if (version !== logsVersion) return
    if (r.code !== 0) {
      ElMessage.error(r.message || '读取日志失败')
      return
    }
    if (r.data && detail.value) {
      detail.value = { ...detail.value, accessLog: r.data.access, errorLog: r.data.error }
    }
  } catch (e) {
    if (version === logsVersion) ElMessage.error(toErrorText(e, '读取日志失败'))
  }
}
function cleanNginxVersion(raw: string | null | undefined): string {
  const s = (raw || '').trim()
  if (!s) return '已就绪'
  const m = /nginx\/([^\s]+)/i.exec(s)
  return m?.[1] || s.replace(/^nginx\s+version:\s*/i, '').replace(/^nginx\//i, '')
}
</script>

<template>
  <div class="sk-page website-workspace" :aria-busy="loading">
    <RefreshProgress :pending="loading && !!data" />
    <div class="sk-body ws-body">
      <ResourceHeading :title="props.section === 'certs' ? '证书' : 'Nginx'">
        <template #meta>
          <span v-if="data && !blockedReason">Nginx {{ cleanNginxVersion(data.nginxVersion) }} · 共 {{ data.sites.length }} 个站点（已启用 {{ enabledCount }} 个）</span>
          <span v-else>统一管理主机 Nginx 静态站点、反向代理与 HTTPS 证书</span>
        </template>
        <template #actions>
          <RouterLink class="sk-btn sk-btn-ghost" :to="{name:props.section === 'certs' ? 'websites' : 'website-certificates', query: hostId ? {hostId:String(hostId)} : {}}">{{ props.section === 'certs' ? 'Nginx' : '证书' }}</RouterLink>
          <RouterLink class="sk-btn sk-btn-ghost" :to="{ name: 'website-clusters' }">网站集群</RouterLink>
          <HostSelect
            :model-value="hostId"
            :hosts="hosts"
            :disabled="hostsLoading"
            :loading="hostsLoading"
            class="ws-host-picker"
            @change="selectHost"
          />
          <button class="sk-btn" :disabled="!canWrite || busy" @click="doReload">
            {{ reloading ? '重载中…' : '重载 Nginx' }}
          </button>
          <button class="sk-btn" :disabled="!hostId || loading" @click="load">刷新</button>
        </template>
        <template v-if="props.section !== 'certs'" #tabs>
          <ModuleTabs
            v-model="tab"
            :tabs="[
              { key: 'sites', label: '站点', count: data?.sites.length },
              { key: 'overview', label: '概览' },
            ]"
            aria-label="网站视图"
          />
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

      <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，可配置站点、反向代理与 HTTPS 证书。" icon="server">
        <HostSetupLink />
      </PanelState>

      <template v-else-if="error">
        <HostCredentialAlert v-if="credentialBroken" :message="error" :host-id="hostId" />
        <PanelState v-else kind="error" :target-host="hostId" title="读取网站列表失败" :message="error" @retry="load" />
      </template>

      <PanelState v-else-if="loading && !data" kind="loading" title="正在读取 Nginx 状态…" />

      <template v-else-if="data">
        <p v-if="!blockedReason && currentHost?.canWriteManaged === false" role="status">当前主机为只读，无法修改站点或证书。</p>
        <el-alert v-if="data.note && !blockedReason" :title="data.note" type="warning" :closable="false" show-icon />

        <!-- ============ 站点 ============ -->
        <ServiceBlockedStage
            v-if="blockedReason"
            :title="
              !data.nginxInstalled
                ? '未检测到 Nginx，请进入应用商店点击安装！'
                : '未检测到 /etc/nginx/conf.d 配置目录，无法托管站点配置！'
            "
            :action-text="!data.nginxInstalled ? '去应用商店安装' : ''"
            :manual-hint="!data.nginxInstalled ? '或手动安装：apt install nginx / dnf install nginx' : ''"
            :loading="loading"
            :columns="['站点名', '域名', '类型', '监听', '根目录 / 上游', '状态', '操作']"
            primary-ghost-label="创建"
            secondary-ghost-label="筛选"
            search-placeholder="搜索站点名 / 域名 / 上游"
            @action="goAppStore"
            @retry="load"
          />

        <template v-else-if="tab === 'sites'">
            <!-- 4 格网站汇总卡（可点击直达筛选） -->
            <div class="ws-kpi-strip" role="group" aria-label="站点分类统计">
              <button type="button" class="ws-kpi" :class="{ on: typeFilter === '' }" @click="typeFilter = ''">
                <span>站点总数</span><strong>{{ data.sites.length }}</strong><small>Nginx 托管站点</small>
              </button>
              <button type="button" class="ws-kpi" :class="{ on: typeFilter === 'enabled' }" @click="typeFilter = typeFilter === 'enabled' ? '' : 'enabled'">
                <span>运行中</span><strong>{{ enabledCount }}</strong><small>已启用加载</small>
              </button>
              <button type="button" class="ws-kpi" :class="{ on: typeFilter === 'proxy' }" @click="typeFilter = typeFilter === 'proxy' ? '' : 'proxy'">
                <span>反向代理</span><strong>{{ proxyCount }}</strong><small>转发至本地 / 容器</small>
              </button>
              <button type="button" class="ws-kpi" :class="{ on: typeFilter === 'ssl' }" @click="typeFilter = typeFilter === 'ssl' ? '' : 'ssl'">
                <span>HTTPS 证书</span><strong>{{ sslCount }}</strong><small>已签发 TLS</small>
              </button>
            </div>

            <PanelCard toolbar flush class="ws-sites-panel">
              <template #leading>
                <button class="sk-btn sk-btn-primary" :disabled="busy || !canWrite" @click="openCreate">
                  创建网站
                </button>
                <button class="sk-btn sk-btn-ai" @click="designWebsite('config')">AI 建站</button>
                <button class="sk-btn sk-btn-ai" @click="designWebsite('html')">AI 设计网页</button>
                <div class="ws-filter-pills" role="group" aria-label="按站点类型筛选">
                  <button type="button" :aria-pressed="typeFilter === ''" @click="typeFilter = ''">全部</button>
                  <button type="button" :aria-pressed="typeFilter === 'static'" @click="typeFilter = 'static'">静态站点</button>
                  <button type="button" :aria-pressed="typeFilter === 'proxy'" @click="typeFilter = 'proxy'">反向代理</button>
                  <button type="button" :aria-pressed="typeFilter === 'ssl'" @click="typeFilter = 'ssl'">HTTPS</button>
                </div>
              </template>

              <template #actions>
                <div class="ws-view-switch" role="group" aria-label="视图切换">
                  <button type="button" :aria-pressed="viewMode === 'table'" title="表格视图" @click="viewMode = 'table'">表格</button>
                  <button type="button" :aria-pressed="viewMode === 'card'" title="卡片视图" @click="viewMode = 'card'">卡片</button>
                </div>
                <PanelSearch v-model="keyword" placeholder="搜索站点名 / 域名 / 上游" class="ws-search" />
              </template>

              <template v-if="viewMode === 'table'">
                <el-table
                  :data="sites"
                  class="ws-site-table"
                  style="width: 100%"
                >
                  <template #empty>
                    <div class="ws-empty">
                      <template v-if="keyword || typeFilter">
                        <p class="ws-empty-title">无匹配的站点</p>
                        <p class="ws-empty-sub">请调整筛选条件或清空关键词。</p>
                        <button class="sk-btn" @click="keyword = ''; typeFilter = ''">清除筛选</button>
                      </template>
                      <p v-else class="ws-empty-title">暂无站点</p>
                    </div>
                  </template>
                  <el-table-column prop="name" label="站点名" min-width="130" show-overflow-tooltip />
                  <el-table-column label="域名" min-width="180" show-overflow-tooltip>
                    <template #default="{ row }"><span class="ws-mono">{{ fmtDomains(row) }}</span></template>
                  </el-table-column>
                  <el-table-column label="类型" width="108">
                    <template #default="{ row }">
                      <span class="ws-type-pill" :class="'is-' + row.type">{{ TYPE_TEXT[row.type] || row.type }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="监听" width="106">
                    <template #default="{ row }">
                      <span class="ws-mono">{{ row.port }}</span><span v-if="row.ssl" class="ws-ssl-pill">HTTPS</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="根目录 / 上游" min-width="180" show-overflow-tooltip>
                    <template #default="{ row }">
                      <span class="ws-mono">{{ row.type === 'proxy' ? row.upstream : row.rootPath }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column label="状态" width="96" align="center">
                    <template #default="{ row }">
                      <PanelStatus :status="row.enabled ? 'enabled' : 'disabled'" />
                    </template>
                  </el-table-column>
                  <el-table-column label="操作" width="230">
                    <template #default="{ row }">
                      <div class="row-acts">
                        <button class="link-btn" @click="openDetail(row)">详情</button>
                        <button class="link-btn link-btn-ai" @click="discussSite(row)">AI 排查</button>
                        <button class="link-btn" :disabled="busy || !canWrite" @click="openEdit(row)">编辑</button>
                        <button class="link-btn" :disabled="busy || !canWrite" @click="toggle(row)">
                          {{ row.enabled ? '停用' : '启用' }}
                        </button>
                        <button
                          v-if="!row.ssl"
                          class="link-btn"
                          :disabled="busy || !canWrite"
                          @click="issueCert(row)"
                        >
                          签发证书
                        </button>
                        <button class="link-btn danger" :disabled="busy || !canWrite" @click="remove(row)">删除</button>
                      </div>
                    </template>
                  </el-table-column>
                </el-table>
              </template>

              <div v-else class="ws-card-view">
                <div v-if="sites.length" class="ws-card-grid">
                  <article v-for="row in sites" :key="row.name" class="ws-site-card">
                    <div class="wsc-head">
                      <div>
                        <strong>{{ row.name }}</strong>
                        <span class="ws-type-pill" :class="'is-' + row.type">{{ TYPE_TEXT[row.type] || row.type }}</span>
                      </div>
                      <PanelStatus :status="row.enabled ? 'enabled' : 'disabled'" />
                    </div>
                    <dl class="wsc-meta">
                      <div><dt>域名</dt><dd class="ws-mono">{{ fmtDomains(row) }}</dd></div>
                      <div><dt>监听端口</dt><dd class="ws-mono">{{ row.port }} <span v-if="row.ssl" class="ws-ssl-pill">HTTPS</span></dd></div>
                      <div class="full"><dt>{{ row.type === 'proxy' ? '上游地址' : '根目录' }}</dt><dd class="ws-mono">{{ row.type === 'proxy' ? row.upstream : row.rootPath }}</dd></div>
                    </dl>
                    <div class="wsc-foot">
                      <button class="link-btn" @click="openDetail(row)">配置与日志</button>
                      <button class="link-btn link-btn-ai" @click="discussSite(row)">AI 排查</button>
                      <button class="link-btn" :disabled="busy || !canWrite" @click="openEdit(row)">编辑</button>
                      <button class="link-btn" :disabled="busy || !canWrite" @click="toggle(row)">{{ row.enabled ? '停用' : '启用' }}</button>
                      <button v-if="!row.ssl" class="link-btn" :disabled="busy || !canWrite" @click="issueCert(row)">签发证书</button>
                      <button class="link-btn danger" :disabled="busy || !canWrite" @click="remove(row)">删除</button>
                    </div>
                  </article>
                </div>
                <div v-else class="ws-empty">
                  <p class="ws-empty-title">暂无匹配的站点</p>
                  <button v-if="keyword || typeFilter" class="sk-btn" @click="keyword = ''; typeFilter = ''">清除筛选</button>
                  <button v-else-if="canWrite" class="sk-btn sk-btn-primary" @click="openCreate">创建网站</button>
                </div>
              </div>

              <div class="ws-list-foot">
                <span>共 {{ data.sites.length }} 个站点<span v-if="keyword || typeFilter"> · 匹配 {{ sites.length }} 个</span></span>
                <span>启用 {{ enabledCount }} 个 · HTTPS {{ sslCount }} 个</span>
              </div>
            </PanelCard>
        </template>

        <!-- ============ 概览 ============ -->
        <template v-else-if="tab === 'overview'">
          <StatRow :columns="4">
            <MetricCard label="站点总数" :value="data.sites.length" hint="平台创建" />
            <MetricCard
              label="已启用"
              :value="enabledCount"
              :tone="enabledCount ? 'success' : 'default'"
              hint="Nginx 将加载"
            />
            <MetricCard label="反向代理" :value="proxyCount" hint="转发到内网服务" />
            <MetricCard label="HTTPS" :value="sslCount" hint="自签证书" />
          </StatRow>

          <PanelCard title="Nginx 状态" hint="以下状态从目标主机实时读取" tight>
            <dl class="ws-settings">
              <div>
                <dt>是否安装</dt>
                <dd>{{ data.nginxInstalled ? '已安装' : '未检测到' }}</dd>
              </div>
              <div>
                <dt>运行状态</dt>
                <dd>
                  <PanelStatus
                    :status="data.nginxRunning ? 'running' : (data.nginxInstalled ? 'stopped' : 'none')"
                  />
                </dd>
              </div>
              <div>
                <dt>版本</dt>
                <dd>{{ data.nginxVersion || '—' }}</dd>
              </div>
              <div>
                <dt>配置目录</dt>
                <dd>{{ data.configDirPresent ? '/etc/nginx/conf.d 可写' : '不存在' }}</dd>
              </div>
            </dl>
          </PanelCard>
        </template>

        <!-- ============ SSL 证书 ============ -->
        <template v-else>
          <PanelCard title="SSL / TLS 证书管理" :hint="`已配置 HTTPS 站点 ${sslCount} / ${data.sites.length} 个`" flush>
            <el-table :data="data.sites" class="ws-site-table" style="width: 100%">
              <template #empty>
                <div class="ws-empty">
                  <p class="ws-empty-title">暂无托管站点</p>
                  <p class="ws-empty-sub">在「站点」页签创建站点后，可在此一键签发 365 天自签 HTTPS 证书。</p>
                  <RouterLink class="sk-btn sk-btn-primary" :to="{ name: 'websites' }">前往站点列表</RouterLink>
                </div>
              </template>
              <el-table-column prop="name" label="站点名" min-width="140" />
              <el-table-column label="绑定域名" min-width="200" show-overflow-tooltip>
                <template #default="{ row }"><span class="ws-mono">{{ fmtDomains(row) }}</span></template>
              </el-table-column>
              <el-table-column label="监听端口" width="110">
                <template #default="{ row }"><span class="ws-mono">{{ row.port }}</span></template>
              </el-table-column>
              <el-table-column label="证书状态" width="160">
                <template #default="{ row }">
                  <span class="ws-cert-badge" :class="{ ok: row.ssl }">
                    <i aria-hidden="true" />{{ row.ssl ? '已配置 HTTPS' : '未配置 HTTPS' }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="操作" min-width="290">
                <template #default="{ row }">
                  <div class="row-acts">
                    <button class="link-btn" :disabled="busy || !canWrite" @click="issueCert(row)">
                      自签证书
                    </button>
                    <button class="link-btn" :disabled="busy || !canWrite" @click="openCertificate(row, 'import')">导入证书</button>
                    <button v-if="row.ssl" class="link-btn" :disabled="busy" @click="openCertificate(row, 'detail')">证书详情</button>
                    <button class="link-btn" @click="openDetail(row)">查看配置</button>
                  </div>
                </template>
              </el-table-column>
            </el-table>
          </PanelCard>
        </template>
      </template>
    </div>

    <el-dialog v-model="certOpen" :title="`${certMode === 'import' ? '导入证书' : '证书详情'} · ${certName}`" width="min(760px, 94vw)" :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" append-to-body destroy-on-close>
      <template v-if="certMode === 'import'">
        <el-form label-position="top" :disabled="busy">
          <el-form-item label="PEM 证书 / 完整证书链" required><el-input v-model="certForm.certificate" type="textarea" :rows="8" maxlength="131072" placeholder="-----BEGIN CERTIFICATE-----" /></el-form-item>
          <el-form-item label="未加密的 PEM 私钥" required><el-input v-model="certForm.privateKey" type="textarea" :rows="7" maxlength="65536" autocomplete="off" spellcheck="false" placeholder="-----BEGIN PRIVATE KEY-----" /></el-form-item>
        </el-form>
        <p>导入前校验证书有效期、站点域名和公私钥匹配。证书与配置一起备份，Nginx 校验失败时恢复。</p>
      </template>
      <PanelState v-else-if="certLoading" kind="loading" title="正在读取证书…" />
      <PanelState v-else-if="certError" kind="error" :target-host="hostId" title="证书读取失败" :message="certError" @retry="loadCertificate" />
      <dl v-else-if="certInfo" class="ws-cert-detail">
        <dt>签发方式</dt><dd>{{ certInfo.selfSigned ? '自签证书' : '外部签发证书' }}</dd>
        <dt>有效期</dt><dd>{{ new Date(certInfo.notBefore).toLocaleString() }} 至 {{ new Date(certInfo.notAfter).toLocaleString() }}<strong v-if="Date.parse(certInfo.notAfter) < Date.now()">（已过期）</strong><strong v-else-if="Date.parse(certInfo.notBefore) > Date.now()">（尚未生效）</strong></dd>
        <dt>域名</dt><dd>{{ certInfo.domains.join(', ') || '—' }}</dd>
        <dt>签发者</dt><dd>{{ certInfo.issuer }}</dd>
        <dt>主体</dt><dd>{{ certInfo.subject }}</dd>
        <dt>SHA-256 指纹</dt><dd>{{ certInfo.fingerprint }}</dd>
      </dl>
      <template #footer><el-button :disabled="busy" @click="certOpen = false">关闭</el-button><el-button v-if="certMode === 'import'" type="primary" :loading="busy" :disabled="!canWrite" @click="saveCertificate">导入</el-button></template>
    </el-dialog>
    <!-- 建站 / 改站 -->
    <el-dialog
      v-model="dialogOpen"
      :title="editingName ? `编辑站点 ${editingName}` : '创建网站'"
      width="min(680px, 94vw)"
      :close-on-click-modal="false"
      :close-on-press-escape="!busy"
      :show-close="!busy"
      align-center append-to-body>
      <div v-if="!editingName" class="ws-dialog-presets">
        <span>快捷填充：</span>
        <button v-for="p in SITE_PRESETS" :key="p.key" type="button" class="ws-mini-chip" @click="form = { ...blankForm(), ...p.form }">
          {{ p.title }}
        </button>
      </div>
      <el-form label-width="96px" label-position="right" :disabled="busy">
        <el-form-item label="站点名" required>
          <el-input
            v-model="form.name"
            :disabled="!!editingName"
            maxlength="64"
            placeholder="例如 blog（配置文件 aiops-blog.conf）"
          />
        </el-form-item>
        <el-form-item label="域名" required>
          <el-input
            v-model="form.domains"
            maxlength="255"
            placeholder="多个用逗号分隔，例如 example.com, www.example.com"
          />
        </el-form-item>
        <el-form-item label="类型" required>
          <el-select v-model="form.type" style="width: 100%">
            <el-option label="静态站点" value="static" />
            <el-option label="反向代理" value="proxy" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="form.type === 'static'" label="根目录" required>
          <el-input v-model="form.rootPath" placeholder="例如 /var/www/blog（请勿使用 /etc 等系统目录）" />
        </el-form-item>
        <el-form-item v-else label="上游地址" required>
          <el-input v-model="form.upstream" placeholder="host:port，例如 127.0.0.1:8080" />
          <p class="ws-form-hint">
            只允许内网或本机地址（127.x / 10.x / 172.16-31.x / 192.168.x，或 localhost 这类内网名字）。
          </p>
        </el-form-item>
        <el-form-item label="监听端口" required>
          <el-input-number v-model="form.port" :min="1" :max="65535" style="width: 180px" />
        </el-form-item>
      </el-form>
      <div class="ws-preview-box">
        <div class="ws-preview-head">
          <span>Nginx 配置预览</span>
          <small>提交时自动执行 nginx -t 校验</small>
        </div>
        <pre>{{ configPreview }}</pre>
      </div>
      <template #footer>
        <el-button :disabled="busy" @click="dialogOpen = false">取消</el-button>
        <el-button type="primary" :loading="busy" :disabled="!canWrite" @click="submit">保存</el-button>
      </template>
    </el-dialog>

    <!-- 详情 -->
    <el-dialog v-model="previewOpen" title="网页预览" width="min(1000px, 94vw)" align-center append-to-body destroy-on-close>
      <iframe v-if="previewOpen" class="ws-html-preview" title="静态网页预览" sandbox="" referrerpolicy="no-referrer" :srcdoc="previewHtml" />
      <template #footer><button class="sk-btn" @click="downloadPreview">下载 HTML</button></template>
    </el-dialog>
    <el-dialog v-model="detailOpen" :title="detail?.site.name ? `站点 ${detail.site.name}` : '站点详情'" width="min(1000px, 94vw)" align-center append-to-body>
      <PanelState v-if="detailLoading" kind="loading" title="正在读取站点详情…" />
      <PanelState
        v-else-if="detailError"
        kind="error"
        title="读取失败"
        :message="detailError"
        @retry="loadDetail(detailName)"
      />

      <template v-else-if="detail">
        <ModuleTabs
          v-model="detailTab"
          :tabs="[
            { key: 'config', label: '配置文件' },
            { key: 'access', label: '访问日志' },
            { key: 'error', label: '错误日志' },
          ]"
          aria-label="站点详情"
        />

        <PanelCard v-if="detailTab === 'config'" title="配置原文" :hint="`/etc/nginx/conf.d/aiops-${detail.site.name}.conf`" tight>
          <template #actions>
            <button class="sk-btn" @click="copyConfig(detail.config)">复制配置</button>
            <button class="sk-btn" @click="refreshLogs">刷新日志</button>
          </template>
          <pre class="ws-pre ws-pre-dark">{{ detail.config || '配置文件为空或暂无读取权限' }}</pre>
        </PanelCard>

        <PanelCard v-else-if="detailTab === 'access'" title="访问日志" hint="最后 100 行" tight>
          <template #actions>
            <button class="sk-btn" @click="refreshLogs">刷新</button>
          </template>
          <pre class="ws-pre">{{ detail.accessLog.length ? detail.accessLog.join('\n') : '暂无访问日志' }}</pre>
        </PanelCard>

        <PanelCard v-else title="错误日志" hint="最后 100 行" tight>
          <template #actions>
            <button class="sk-btn" @click="refreshLogs">刷新</button>
          </template>
          <pre class="ws-pre">{{ detail.errorLog.length ? detail.errorLog.join('\n') : '（暂无错误日志）' }}</pre>
        </PanelCard>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.ws-cert-detail { display: grid; grid-template-columns: 100px minmax(0, 1fr); gap: 14px; }
.ws-cert-detail dt { color: var(--text-secondary); }
.ws-cert-detail dd { margin: 0; overflow-wrap: anywhere; }
.ws-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ws-host-picker {
  width: 200px;
}

.ws-search {
  width: 240px;
}

.ws-sites-panel.is-toolbar :deep(.p-card-head) {
  border-bottom: 1px solid var(--border);
  padding: 14px 20px;
}

.ws-html-preview { display: block; width: 100%; height: 60vh; border: 1px solid var(--border); background: white; }
.ws-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 40px 20px;
  text-align: center;
}


.ws-empty-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--text);
}

.ws-empty-sub {
  margin: 0 0 8px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.ws-mono {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  font-variant-numeric: tabular-nums;
}

.ws-site-table {
  --el-table-header-bg-color: var(--bg-subtle);
  --el-table-row-hover-bg-color: var(--bg-hover);
}

.ws-site-table :deep(th.el-table__cell) {
  height: 44px;
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-size: var(--fs-base);
  font-weight: 500;
}

.ws-site-table :deep(.el-table__cell:not(.is-center)) {
  text-align: left;
}

.ws-site-table :deep(.el-table__empty-block) {
  position: static;
  transform: none;
  min-height: 160px;
}

.ws-site-table :deep(.el-table__empty-text) {
  width: 100%;
  line-height: normal;
}

.ws-list-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 20px;
  border-top: 1px solid var(--border);
  color: var(--text-muted);
  font-size: var(--fs-2xs);
  font-variant-numeric: tabular-nums;
}

.ws-ssl {
  color: var(--accent);
  font-size: var(--fs-2xs);
}

.row-acts {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.ws-settings {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: 12px 20px;
  margin: 0;
}

.ws-settings dt {
  font-size: var(--fs-2xs);
  color: var(--text-faint);
}

.ws-settings dd {
  margin: 4px 0 0;
  font-size: var(--fs-base);
  color: var(--text);
  overflow-wrap: anywhere;
}

.ws-form-hint {
  margin: 6px 0 0;
  font-size: var(--fs-2xs);
  line-height: 1.6;
  color: var(--text-faint);
}

.ws-pre {
  margin: 0;
  max-height: 60vh;
  overflow: auto;
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-inset);
  color: var(--text);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 1.6;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
/* 网站汇总 KPI 卡与快捷模板 */
.ws-kpi-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}
.ws-kpi {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 14px 18px;
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
  text-align: left;
  font: inherit;
  cursor: pointer;
  transition: border-color var(--dur-fast), transform 180ms cubic-bezier(0.22, 1, 0.36, 1), box-shadow 180ms ease;
}
.ws-kpi:hover {
  border-color: var(--accent-border);
  transform: translateY(-2px);
  box-shadow: 0 6px 16px rgb(0 94 235 / 0.08);
}
.ws-kpi.on {
  border-color: var(--accent);
  background: color-mix(in srgb, var(--accent-soft) 55%, var(--bg-card));
}
.ws-kpi span { font-size: 12.5px; color: var(--text-muted); font-weight: 500; }
.ws-kpi strong { font: 700 24px/1.15 var(--font-mono); color: var(--text); font-variant-numeric: tabular-nums; }
.ws-kpi small { font-size: 11.5px; color: var(--text-faint); }

.ws-filter-pills, .ws-view-switch {
  display: inline-flex;
  align-items: center;
  padding: 2px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: var(--bg-subtle);
  gap: 2px;
}
.ws-filter-pills button, .ws-view-switch button {
  height: 26px;
  padding: 0 10px;
  border: 1px solid transparent;
  border-radius: 5px;
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: 12.5px;
  cursor: pointer;
  transition: background var(--dur-fast), color var(--dur-fast);
}
.ws-filter-pills button[aria-pressed='true'], .ws-view-switch button[aria-pressed='true'] {
  background: var(--bg-card);
  border-color: var(--accent-border);
  color: var(--accent);
  font-weight: 600;
}

.ws-type-pill { display: inline-flex; padding: 1px 8px; border-radius: 4px; font-size: 12px; background: var(--bg-subtle); border: 1px solid var(--border); color: var(--text-muted); }
.ws-type-pill.is-proxy { background: var(--accent-soft); border-color: var(--accent-border); color: var(--accent); }
.ws-ssl-pill { display: inline-flex; margin-left: 6px; padding: 0 6px; border-radius: 4px; background: var(--success-soft); color: var(--success); font-size: 11px; font-weight: 600; }
.ws-cert-badge { display: inline-flex; align-items: center; gap: 6px; font-size: 12.5px; color: var(--text-muted); }
.ws-cert-badge i { width: 7px; height: 7px; border-radius: 50%; background: var(--text-faint); }
.ws-cert-badge.ok { color: var(--success); font-weight: 500; }
.ws-cert-badge.ok i { background: var(--success); }

.ws-card-view { padding: 16px 20px; }
.ws-card-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(320px, 1fr)); gap: 12px; }
.ws-site-card { display: flex; flex-direction: column; gap: 12px; padding: 16px; border: 1px solid var(--card-border); border-radius: 10px; background: var(--bg-card); }
.wsc-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.wsc-head > div { display: flex; align-items: center; gap: 8px; }
.wsc-meta { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px 12px; margin: 0; }
.wsc-meta .full { grid-column: 1 / -1; }
.wsc-meta dt { font-size: 11.5px; color: var(--text-faint); }
.wsc-meta dd { margin: 2px 0 0; overflow-wrap: anywhere; }
.wsc-foot { display: flex; align-items: center; justify-content: flex-end; gap: 4px; flex-wrap: wrap; padding-top: 10px; border-top: 1px solid var(--border); }

.ws-dialog-presets { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 14px; padding: 10px 12px; border-radius: 8px; background: var(--bg-subtle); border: 1px solid var(--border); font-size: 12.5px; color: var(--text-muted); }
.ws-mini-chip { padding: 3px 10px; border: 1px solid var(--border-strong); border-radius: 999px; background: var(--bg-card); color: var(--text); font: inherit; font-size: 12px; cursor: pointer; }
.ws-mini-chip:hover { border-color: var(--accent); color: var(--accent); background: var(--accent-soft); }
.ws-preview-box { margin-top: 10px; border: 1px solid var(--term-border); border-radius: 8px; background: var(--term-bg); overflow: hidden; }
.ws-preview-head { display: flex; align-items: center; justify-content: space-between; padding: 7px 12px; background: #161b22; border-bottom: 1px solid #21262d; font-size: 12px; color: #c9d1d9; }
.ws-preview-head small { color: #8b949e; }
.ws-preview-box pre { margin: 0; padding: 10px 12px; color: #e6edf3; font-family: var(--font-mono); font-size: 12px; line-height: 1.55; overflow-x: auto; }
.ws-pre-dark { background: var(--term-bg); border-color: var(--term-border); color: var(--term-text); }

@media (max-width: 960px) {
  .ws-kpi-strip { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>

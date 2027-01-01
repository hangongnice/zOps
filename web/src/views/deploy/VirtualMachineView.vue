<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { useVmSummary } from '@/composables/useVmSummary'
import { ISO_TYPES, isoTypeLabel, isoStatus, sizeText, timeText } from './vmImage'
import RIcon from '@/ridge/RIcon.vue'
import HostSetupLink from '@/components/HostSetupLink.vue'
import { computed, onBeforeUnmount, ref, shallowRef, watch, type Component, type Ref } from 'vue'
import { toErrorText } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  createVmIso,
  deleteVmIso,
  failVmIso,
  finishVmIso,
  getVmDetail,
  getVmResources,
  getVms,
  listVmIsos,
  operateVm,
  removeVm,
  renameVm,
  updateVmIso,
  type VmDetail,
  type VmIso,
  type IsoSource,
  type VmItem,
  type VmOverview,
  type VmResources,
  type VmSnapshot,
  createVm,
  deleteVmNetwork,
  setVmNetworkAutostart,
  setVmNetworkDescription,
  deleteVmTemplate,
  deleteVmVolume,
  resizeVmDisk,
  updateVmConfig,
  listVmTemplates,
  listSnapshots,
  saveVmTemplate,
  type VmTemplateItem,
  type CreateVmRequest,
  type VmNetwork,
  createSnapshot,
  revertSnapshot,
  deleteSnapshot,
} from '@/api/vm'
import { useChunkedUpload } from '@/composables/useChunkedUpload'
import { useHostSelector } from '@/composables/useHostSelector'
import { useRouter } from 'vue-router'
import HostSelect from '@/components/panel/HostSelect.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import NavIcon from '@/components/NavIcon.vue'
import { resourceChat } from '@/utils/resourceChat'
import HostCredentialAlert from '@/components/HostCredentialAlert.vue'
import VmCreateDialog from '@/components/VmCreateDialog.vue'
import VmResourceDialog from '@/components/VmResourceDialog.vue'
import VmQuotaRequestDialog from '@/components/VmQuotaRequestDialog.vue'
import VmTeamGovernancePanel from '@/components/VmTeamGovernancePanel.vue'
import { isCredentialError } from '@/utils/credentialError'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import type { ModuleTab } from '@/components/panel/moduleTab'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import { statusText } from '@/components/panel/statusText'
import { useEdition } from '@/composables/useEdition'
import { useActiveTeam } from '@/composables/useActiveTeam'
import {
  assignVmOwner,
  formatQuotaMem,
  getVmGovernanceOverview,
  listVmQuotaRequests,
  type VmAllocationItem,
  type VmGovernanceOverview,
  type VmQuotaRequest,
} from '@/api/vmQuota'


type Tab = 'overview' | 'vms' | 'iso' | 'templates' | 'networks' | 'storages' | 'team'
const tab = ref<Tab>('vms')
const router = useRouter()
const { personal } = useEdition()
const { activeTeamId } = useActiveTeam()

const overview = ref<VmOverview | null>(null)
const resources = ref<VmResources | null>(null)
const resourcesError = ref('')
const loading = ref(false)
const error = ref('')
const actionError = ref('')
/** 错误是不是「主机密码用不了」：这类错误要给可操作的修复入口，不是只显示一句话 */
const credentialBroken = computed(() => isCredentialError(error.value))
const acting = ref(false)

const detailOpen = ref(false)
const detailLoading = ref(false)
const detail = ref<VmDetail | null>(null)
const detailName = ref('')

const consoleOpen = ref(false)
const consoleName = ref('')
/**
 * noVNC 与它的样式有几百 KB，只在真正有人打开控制台时才需要。
 *
 * <p>两条缺一不可：组件异步加载（`import()` 单独成 chunk）+ 模板里按需渲染。
 * 只把静态 import 换成 async 组件而不加条件，组件一挂载就会立刻拉 chunk，等于没优化。
 * 票据、断连、重连这些生命周期仍然全部在 VmConsole 内部，这里只管"何时加载"。
 */
const consoleComp = shallowRef<Component | null>(null) as Ref<Component | null>
const consoleLoading = ref(false)
const consoleLoadError = ref('')
let consoleTrigger: HTMLElement | null = null

async function loadConsoleComponent() {
  if (consoleComp.value || consoleLoading.value) return
  consoleLoading.value = true
  consoleLoadError.value = ''
  try {
    const mod = await import('@/components/VmConsole.vue')
    consoleComp.value = mod.default
  } catch (e) {
    consoleLoadError.value = toErrorText(e, '控制台组件加载失败，请重试')
  } finally {
    consoleLoading.value = false
  }
}

function openConsole(row: VmItem, event?: MouseEvent) {
  if (!isRunning(row) || !hasVmAccess(row.name)) return
  tab.value = 'vms'
  consoleTrigger = event?.currentTarget instanceof HTMLElement ? event.currentTarget : null
  consoleName.value = row.name
  consoleOpen.value = true
  void loadConsoleComponent()
}

function restoreConsoleFocus() {
  if (consoleTrigger?.isConnected) consoleTrigger.focus({ preventScroll: true })
  consoleTrigger = null
}

// ---- 模板 ----
const templates = ref<VmTemplateItem[]>([])
const templatesLoading = ref(false)
/** 模板读取失败与「还没有模板」是两回事：失败要能重试，不能静默显示空列表。 */
const templatesError = ref('')
let templatesLoaded = false
const tplOpen = ref(false)
const tplForm = ref({ vmName: '', name: '', description: '' })
const tplSaving = ref(false)

async function loadTemplates() {
  if (templatesLoading.value) return
  templatesLoading.value = true
  templatesError.value = ''
  try {
    const r = await listVmTemplates()
    if (r.code !== 0) {
      templatesError.value = r.message || '读取模板失败'
      return
    }
    templates.value = r.data ?? []
    templatesLoaded = true
  } catch (e) {
    templatesError.value = toErrorText(e, '读取模板失败')
  } finally {
    templatesLoading.value = false
  }
}

function reloadTemplates() {
  templatesLoaded = false
  void loadTemplates()
}

function openTplSave() {
  tplForm.value = { vmName: items.value[0]?.name ?? '', name: '', description: '' }
  tplOpen.value = true
}

async function saveTpl() {
  if (!hostId.value || tplSaving.value) return
  if (!tplForm.value.vmName || !tplForm.value.name.trim()) {
    ElMessage.warning('请选择虚拟机并填写模板名称')
    return
  }
  tplSaving.value = true
  try {
    const r = await saveVmTemplate({
      hostId: hostId.value,
      vmName: tplForm.value.vmName,
      name: tplForm.value.name.trim(),
      description: tplForm.value.description.trim(),
    })
    if (r.code !== 0) throw new Error(r.message || '保存失败')
    ElMessage.success('模板已保存')
    tplOpen.value = false
    await loadTemplates()
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存模板失败'))
  } finally {
    tplSaving.value = false
  }
}

async function removeTpl(row: VmTemplateItem) {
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
    const r = await deleteVmTemplate(row.id)
    if (r.code !== 0) throw new Error(r.message || '删除失败')
    ElMessage.success('已删除')
    await loadTemplates()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  }
}

function switchTab(next: Tab) {
  tab.value = next
  if (next === 'templates' && !templatesLoaded) void loadTemplates()
  if (next === 'team' && governanceTeamId.value != null) void loadGovernance()
}

/** ModuleTabs 只发字符串键，这里转回页签联合类型，保留切「模板」时的懒加载。 */
function onTab(next: string) {
  switchTab(next as Tab)
}

/** 页签角标用各列表的真实条数；0 不显示（ModuleTabs 的约定）。 */
const tabs = computed<ModuleTab[]>(() => [
  { key: 'overview', label: '概览' },
  { key: 'vms', label: '虚拟机', count: items.value.length },
  { key: 'iso', label: '镜像', count: isos.value.length },
  { key: 'templates', label: '模板', count: templates.value.length },
  { key: 'networks', label: '网络', count: resources.value?.networks.length ?? 0 },
  { key: 'storages', label: '存储池', count: resources.value?.storages.length ?? 0 },
  ...(governanceTeamId.value != null
    ? [{ key: 'team', label: '团队分配', count: vmGovOverview.value?.actionablePendingCount || undefined }]
    : []),
])

// ---- 调整配置 / 磁盘扩容 / 删除卷 ----
const cfgOpen = ref(false)
const cfgForm = ref({ vcpus: 1, memoryMb: 1024 })
const cfgSaving = ref(false)

function openConfig() {
  if (!detail.value || detail.value.item.state !== 'shut off' || !canOperateVm(detailName.value)) return
  cfgForm.value = { vcpus: detail.value.item.vcpus || 1, memoryMb: Math.round((detail.value.item.memoryKb || 1048576) / 1024) }
  cfgOpen.value = true
}

async function saveConfig() {
  if (writeBlocked.value) return
  if (!hostId.value || !detail.value || detail.value.item.state !== 'shut off'
    || !canOperateVm(detailName.value) || cfgSaving.value) return
  const { vcpus, memoryMb } = cfgForm.value
  if (!Number.isInteger(vcpus) || vcpus < 1 || vcpus > 64
    || !Number.isInteger(memoryMb) || memoryMb < 128 || memoryMb > 262144) {
    ElMessage.warning('CPU 须为 1–64 核，内存须为 128–262144 MiB，且均为整数')
    return
  }
  cfgSaving.value = true
  try {
    const r = await updateVmConfig(hostId.value, detailName.value, vcpus, memoryMb)
    if (r.code !== 0) throw new Error(r.message || '保存失败')
    ElMessage.success('配置已写入，下次开机生效')
    cfgOpen.value = false
    await load()
    await openDetail({ name: detailName.value } as VmItem)
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    cfgSaving.value = false
  }
}

async function resizeDisk(d: { target: string }) {
  if (writeBlocked.value) return
  const revision = vmContextEpoch
  if (!hostId.value || !detailName.value || acting.value) return
  let gb = 0
  try {
    const r = await ElMessageBox.prompt(
      '填入扩容后的总容量（不是本次增加量）。只能扩容不能缩容，扩容后还需在虚拟机内部扩展文件系统。',
      `扩容 ${d.target}`,
      {
        confirmButtonText: '扩容',
        cancelButtonText: '取消',
        inputValue: '20',
        // 上限必须真的拦住：4097~9999 以前能过校验，后端会截成 4096，用户填的值与结果不符
        inputPattern: /^(?:[1-9]\d{0,2}|[1-3]\d{3}|40[0-8]\d|409[0-6])$/,
        inputErrorMessage: '请输入 1~4096 之间的整数（GB，扩容后的总容量）',
      },
    )
    gb = Number(r.value)
  } catch {
    return
  }
  if (!Number.isInteger(gb) || gb < 1 || gb > 4096) {
    ElMessage.warning('扩容后的总容量须为 1~4096 GB')
    return
  }
  if (revision !== vmContextEpoch || acting.value) return
  acting.value = true
  try {
    const r = await resizeVmDisk(hostId.value, detailName.value, d.target, gb)
    if (r.code !== 0) throw new Error(r.message || '扩容失败')
    ElMessage.success(`磁盘已扩容到 ${gb} GB`)
    await openDetail({ name: detailName.value } as VmItem)
  } catch (e) {
    ElMessage.error(toErrorText(e, '扩容失败'))
  } finally {
    acting.value = false
  }
}

async function removeVolume(v: { pool: string; name: string }) {
  if (writeBlocked.value || !currentHost.value?.canManage) return
  const revision = vmContextEpoch
  if (!hostId.value || acting.value) return
  try {
    await ElMessageBox.confirm(`删除存储卷 ${v.name}？文件会被真正删掉。`, '确认删除', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    })
  } catch {
    return
  }
  if (revision !== vmContextEpoch || acting.value) return
  acting.value = true
  try {
    const r = await deleteVmVolume(hostId.value, v.pool, v.name)
    if (r.code !== 0) throw new Error(r.message || '删除失败')
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  } finally {
    acting.value = false
  }
}

// ---- 新建虚拟机 ----
const createOpen = ref(false)
const createBusy = ref(false)
const createError = ref('')
const createHost = ref<{ id: number; name: string } | null>(null)
const newVm = () => ({
  name: '', vcpus: 2, memory: 2, memoryUnit: 1024, diskGb: 20, isoPaths: [] as string[],
  osType: 'linux' as NonNullable<CreateVmRequest['osType']>,
  diskBus: 'virtio' as NonNullable<CreateVmRequest['diskBus']>,
  network: 'default', pool: 'default', start: true, autostart: false, description: '',
  ownerUserId: null as number | null,
})
const createForm = ref(newVm())
const useTemplate = ref(false)
const templateId = ref<number>()
const vmPools = computed(() => (resources.value?.storages ?? []).filter(p => p.state === 'active' && p.type === 'dir'))
const resourceOpen = ref(false)
const resourceKind = ref<'network' | 'pool'>('network')
const resourceHost = ref<number | null>(null)

function openResource(kind: 'network' | 'pool') {
  resourceKind.value = kind
  resourceHost.value = createOpen.value ? (createHost.value?.id ?? null) : hostId.value
  resourceOpen.value = true
}

async function onResourceCreated(kind: 'network' | 'pool', name: string, target: number) {
  if (createOpen.value && createHost.value?.id === target) createForm.value[kind] = name
  if (hostId.value === target) await load()
}

function openCreate() {
  if (!hostId.value || !overview.value?.env.available || isTeamReadonly.value) return
  const networks = resources.value?.networks ?? []
  createForm.value = {
    ...newVm(),
    network: (networks.find(n => n.name === 'default') ?? networks.find(n => n.state === 'active') ?? networks[0])?.name ?? '',
    pool: (vmPools.value.find(p => p.name === 'default') ?? vmPools.value[0])?.name ?? '',
    ownerUserId: hostTeamId.value != null ? (vmGovOverview.value?.myUserId ?? null) : null,
  }
  createHost.value = { id: hostId.value, name: hosts.value.find(h => h.id === hostId.value)?.name ?? String(hostId.value) }
  useTemplate.value = false
  templateId.value = undefined
  createError.value = ''
  createOpen.value = true
}

function applyTemplate(id: number) {
  const template = templates.value.find(t => t.id === id)
  if (!template) return
  const domain = new DOMParser().parseFromString(template.xml, 'application/xml').documentElement
  if (domain.localName !== 'domain') {
    createError.value = '模板缺少有效的虚拟机配置'
    return
  }
  const f = createForm.value
  const vcpus = Number(domain.querySelector('vcpu')?.textContent)
  if (vcpus >= 1 && vcpus <= 64) f.vcpus = vcpus
  const memory = domain.querySelector('memory')
  const unit = (memory?.getAttribute('unit') ?? 'KiB').toLowerCase()
  const multiplier: Record<string, number> = { b: 1 / 1048576, bytes: 1 / 1048576, kib: 1 / 1024, mib: 1, gib: 1024 }
  const memoryMb = Math.round(Number(memory?.textContent) * (multiplier[unit] ?? NaN))
  if (memoryMb >= 128 && memoryMb <= 262144) {
    f.memory = memoryMb
    f.memoryUnit = 1
  }
  const bus = domain.querySelector('disk[device="disk"] > target')?.getAttribute('bus')
  if (bus === 'virtio' || bus === 'sata') f.diskBus = bus
  const savedOs = domain.getElementsByTagNameNS('urn:opsmind:vm', 'guest')[0]?.getAttribute('type')
  if (savedOs === 'windows' || savedOs === 'linux') f.osType = savedOs
  const network = domain.querySelector('interface[type="network"] > source')?.getAttribute('network')
  if (network && resources.value?.networks.some(n => n.name === network)) f.network = network
  const pool = domain.querySelector('disk[device="disk"] > source')?.getAttribute('pool')
  if (pool && vmPools.value.some(p => p.name === pool)) f.pool = pool
  createError.value = ''
}

async function doCreate() {
  if (writeBlocked.value) return
  if (!createHost.value || createBusy.value) return
  const f = createForm.value
  f.name = f.name.trim()
  const memoryMb = f.memory * f.memoryUnit
  createError.value = ''
  if (isTeamReadonly.value || createQuotaWarning.value) return
  if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(f.name)) {
    createError.value = '名称须以字母或数字开头，限 64 字符，可包含点、下划线和短横线'
  } else if (useTemplate.value && !templateId.value) {
    createError.value = '请选择模板'
  } else if (!f.network || !f.pool) {
    createError.value = '请选择虚拟网络和可用的存储池'
  } else if (!Number.isInteger(f.vcpus) || f.vcpus < 1 || f.vcpus > 64) {
    createError.value = 'CPU 核数须为 1–64 的整数'
  } else if (!Number.isInteger(memoryMb) || memoryMb < 128 || memoryMb > 262144) {
    createError.value = '内存须为 128–262144 MiB 的整数'
  } else if (!Number.isInteger(f.diskGb) || f.diskGb < 1 || f.diskGb > 1024) {
    createError.value = '磁盘容量须为 1–1024 GiB 的整数'
  }
  if (createError.value) return
  const targetId = createHost.value.id
  createBusy.value = true
  try {
    const payload: CreateVmRequest = {
      name: f.name, vcpus: f.vcpus, memoryMb, diskGb: f.diskGb, isoPaths: f.isoPaths,
      osType: f.osType, diskBus: f.diskBus, network: f.network, pool: f.pool, start: f.start,
      autostart: f.autostart, description: f.description,
    }
    if (hostTeamId.value != null && isTeamAdmin.value) {
      payload.ownerUserId = f.ownerUserId == null ? 0 : f.ownerUserId
    }
    const r = await createVm(targetId, payload)
    if (r.code !== 0) throw new Error(r.message || '创建失败')
    if (r.data) ElMessage.warning(r.data)
    else ElMessage.success(`虚拟机 ${f.name} 已创建`)
    createOpen.value = false
    const beforeRefresh = govVersion
    if (hostId.value === targetId) await load()
    if (governanceTeamId.value != null && govVersion === beforeRefresh) void loadGovernance()
  } catch (e) {
    createError.value = toErrorText(e, '创建失败')
  } finally {
    createBusy.value = false
  }
}

// ---- 快照 ----
const snapshots = ref<VmSnapshot[]>([])
const snapLoading = ref(false)
const snapError = ref('')
// 快照属于某一台虚拟机：详情弹窗关掉再打开另一台时，旧响应不能写进来
let snapVersion = 0

async function loadSnapshots(vmName: string) {
  if (!hostId.value) return
  const targetId = hostId.value
  const version = ++snapVersion
  snapLoading.value = true
  snapError.value = ''
  try {
    const r = await listSnapshots(targetId, vmName)
    if (version !== snapVersion) return
    if (r.code !== 0) {
      snapError.value = r.message || '读取快照失败'
      snapshots.value = []
      return
    }
    snapshots.value = r.data ?? []
  } catch (e) {
    if (version === snapVersion) {
      snapError.value = toErrorText(e, '读取快照失败')
      snapshots.value = []
    }
  } finally {
    if (version === snapVersion) snapLoading.value = false
  }
}

function reloadSnapshots() {
  if (detailName.value) void loadSnapshots(detailName.value)
}

async function createSnap() {
  if (writeBlocked.value) return
  const revision = vmContextEpoch
  if (!hostId.value || !detailName.value || acting.value) return
  const stamp = new Date().toISOString().replace(/[-:T]/g, '').slice(0, 14)
  let name = ''
  try {
    const r = await ElMessageBox.prompt(
      '快照会保存当前磁盘与内存状态，可随时回滚。名称只能包含字母、数字、点、下划线和短横线。',
      '新建快照',
      {
        confirmButtonText: '创建',
        cancelButtonText: '取消',
        inputValue: `snap-${stamp}`,
        inputPattern: /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/,
        inputErrorMessage: '名称不合法',
      },
    )
    name = (r.value || '').trim()
  } catch {
    return
  }
  if (!name) return
  if (revision !== vmContextEpoch || acting.value) return
  acting.value = true
  try {
    const r = await createSnapshot(hostId.value, detailName.value, name)
    if (r.code !== 0) throw new Error(r.message || '创建失败')
    ElMessage.success('快照已创建')
    await loadSnapshots(detailName.value)
  } catch (e) {
    ElMessage.error(toErrorText(e, '创建快照失败'))
  } finally {
    acting.value = false
  }
}

async function revertSnap(s: VmSnapshot) {
  if (writeBlocked.value) return
  const revision = vmContextEpoch
  if (!hostId.value || !detailName.value || acting.value) return
  try {
    await ElMessageBox.confirm(
      `回滚到 ${s.name} 会丢弃该快照之后的所有改动，确认？`,
      '确认回滚',
      { confirmButtonText: '回滚', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (revision !== vmContextEpoch || acting.value) return
  acting.value = true
  try {
    const r = await revertSnapshot(hostId.value, detailName.value, s.name)
    if (r.code !== 0) throw new Error(r.message || '回滚失败')
    ElMessage.success('已回滚')
    await load()
    await loadSnapshots(detailName.value)
  } catch (e) {
    ElMessage.error(toErrorText(e, '回滚失败'))
  } finally {
    acting.value = false
  }
}

async function removeSnap(s: VmSnapshot) {
  if (writeBlocked.value) return
  const revision = vmContextEpoch
  if (!hostId.value || !detailName.value || acting.value) return
  try {
    await ElMessageBox.confirm(`删除快照 ${s.name}？删除后不能再回滚到它。`, '确认删除快照', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  if (revision !== vmContextEpoch || acting.value) return
  acting.value = true
  try {
    const r = await deleteSnapshot(hostId.value, detailName.value, s.name)
    if (r.code !== 0) throw new Error(r.message || '删除失败')
    ElMessage.success('快照已删除')
    await loadSnapshots(detailName.value)
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除快照失败'))
  } finally {
    acting.value = false
  }
}
let loadVersion = 0

async function load() {
  if (!hostId.value) return
  actionError.value = ''
  const version = ++loadVersion
  const targetId = hostId.value
  loading.value = true
  error.value = ''
  overview.value = null
  resources.value = null
  resourcesError.value = ''
  try {
    const [o, res] = await Promise.all([getVms(targetId), Promise.resolve().then(() => getVmResources(targetId)).catch(e => ({
      code: -1, message: toErrorText(e, '读取虚拟机资源失败'), data: null,
    }))])
    if (version !== loadVersion || hostId.value !== targetId) return
    if (o.code !== 0 || !o.data?.env) {
      error.value = o.message || '读取虚拟机信息失败'
      return
    }
    overview.value = o.data
    if (res.code === 0) resources.value = res.data ?? null
    else resourcesError.value = res.message || '读取虚拟机资源失败'
    await loadIsos(targetId, version)
    if (version === loadVersion && hostId.value === targetId && governanceTeamId.value != null) void loadGovernance()
  } catch (e) {
    if (version === loadVersion) error.value = toErrorText(e, '读取虚拟机信息失败')
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

const { hosts, hostId, currentHost, hostsLoading, hostsError, reloadHosts, selectHost } = useHostSelector(load, 'vms')

const writeBlocked = computed(() => currentHost.value?.canWriteManaged === false)
// ---- 团队版：虚拟机分配与额度审批 ----
const hostTeamId = computed<number | null>(() => (personal.value ? null : (currentHost.value?.teamId ?? null)))
const governanceTeamId = computed<EntityId | null>(() =>
  personal.value ? null : (currentHost.value?.teamId ?? activeTeamId.value ?? null),
)
const vmGovOverview = ref<VmGovernanceOverview | null>(null)
const vmGovRequests = ref<VmQuotaRequest[]>([])
const vmGovLoading = ref(false)
const vmGovError = ref('')
let govVersion = 0

const governanceReady = computed(() => !!vmGovOverview.value && !vmGovLoading.value && !vmGovError.value)
const isTeamAdmin = computed(() => governanceReady.value && vmGovOverview.value?.myRole === 'ADMIN')
const isTeamReadonly = computed(() => hostTeamId.value != null && (!governanceReady.value || vmGovOverview.value?.myRole === 'READONLY'))
const assignableTeamMembers = computed(() =>
  (vmGovOverview.value?.members ?? []).filter((m) => m.role === 'ADMIN' || m.role === 'OPERATOR'),
)
const hostAllocationsByName = computed(() => {
  const map = new Map<string, VmAllocationItem>()
  if (hostId.value == null || !vmGovOverview.value) return map
  for (const a of vmGovOverview.value.allocations) {
    if (a.hostId === hostId.value) map.set(a.vmName, a)
  }
  return map
})

function vmOwnerLabel(vmName: string): string {
  const a = hostAllocationsByName.value.get(vmName)
  return a?.ownerUsername || '未分配'
}

function canOperateVm(vmName: string): boolean {
  return !writeBlocked.value && hasVmAccess(vmName)
}

function hasVmAccess(vmName: string): boolean {
  if (hostTeamId.value == null) return true
  if (!governanceReady.value || !vmGovOverview.value) return false
  if (vmGovOverview.value.myRole === 'ADMIN') return true
  if (vmGovOverview.value.myRole === 'READONLY') return false
  const a = hostAllocationsByName.value.get(vmName)
  return !!a && a.ownerUserId === vmGovOverview.value.myUserId
}

const createQuotaWarning = computed(() => {
  if (hostTeamId.value == null || !vmGovOverview.value) return ''
  const targetOwnerId = isTeamAdmin.value
    ? (createForm.value.ownerUserId == null ? 0 : createForm.value.ownerUserId)
    : vmGovOverview.value.myUserId
  if (targetOwnerId === 0) return ''
  const member = vmGovOverview.value.members.find((m) => m.userId === targetOwnerId) ?? vmGovOverview.value.myQuota
  if (!member || member.unlimited) return ''
  if (!member.quotaConfigured && member.maxVms === 0 && member.maxVcpus === 0) {
    return member.userId === vmGovOverview.value.myUserId
      ? '当前团队尚未为您分配虚拟机额度，请先申请额度或联系管理员配置。'
      : `成员「${member.username}」尚未分配虚拟机额度，请先在「团队分配」为其配置额度。`
  }
  const reqMemMb = createForm.value.memory * createForm.value.memoryUnit
  const exceeded: string[] = []
  if (member.usedVms + 1 > member.maxVms) exceeded.push(`台数 ${member.usedVms + 1}/${member.maxVms}`)
  if (member.usedVcpus + createForm.value.vcpus > member.maxVcpus) {
    exceeded.push(`vCPU ${member.usedVcpus + createForm.value.vcpus}/${member.maxVcpus} 核`)
  }
  if (member.usedMemoryMb + reqMemMb > member.maxMemoryMb) {
    exceeded.push(`内存 ${formatQuotaMem(member.usedMemoryMb + reqMemMb)}/${formatQuotaMem(member.maxMemoryMb)}`)
  }
  if (member.usedDiskGb + createForm.value.diskGb > member.maxDiskGb) {
    exceeded.push(`磁盘 ${member.usedDiskGb + createForm.value.diskGb}/${member.maxDiskGb} GiB`)
  }
  if (!exceeded.length) return ''
  const nextStep = isTeamAdmin.value ? '请调整规格或在「团队分配」修改额度。' : '请调整规格或申请额度。'
  return `超出已分配额度（${exceeded.join('、')}），${nextStep}`
})

const quotaExhausted = computed(() => {
  const quota = vmGovOverview.value?.myQuota
  if (hostTeamId.value == null || !quota || quota.unlimited || isTeamReadonly.value) return ''
  if (!quota.quotaConfigured) return '当前团队尚未为您分配虚拟机额度。'
  const exhausted: string[] = []
  if (quota.usedVms >= quota.maxVms) exhausted.push('台数')
  if (quota.usedVcpus >= quota.maxVcpus) exhausted.push('vCPU')
  if (quota.maxMemoryMb - quota.usedMemoryMb < 128) exhausted.push('内存')
  if (quota.usedDiskGb >= quota.maxDiskGb) exhausted.push('磁盘')
  return exhausted.length ? `虚拟机额度已用尽（${exhausted.join('、')}）。请申请额度后再创建。` : ''
})

async function loadGovernance() {
  const tid = governanceTeamId.value
  if (tid == null) {
    vmGovOverview.value = null
    vmGovRequests.value = []
    vmGovError.value = ''
    return
  }
  const version = ++govVersion
  vmGovLoading.value = true
  vmGovError.value = ''
  try {
    const [ov, reqs] = await Promise.all([
      getVmGovernanceOverview(tid),
      listVmQuotaRequests(tid),
    ])
    if (version !== govVersion) return
    if (ov.code !== 0) {
      vmGovError.value = ov.message || '读取团队虚拟机分配失败'
      return
    }
    vmGovOverview.value = ov.data ?? null
    vmGovRequests.value = reqs.code === 0 ? (reqs.data ?? []) : []
  } catch (e) {
    if (version === govVersion) vmGovError.value = toErrorText(e, '读取团队虚拟机分配失败')
  } finally {
    if (version === govVersion) vmGovLoading.value = false
  }
}

watch(governanceTeamId, (tid) => {
  govVersion++
  vmGovLoading.value = false
  vmGovOverview.value = null
  vmGovRequests.value = []
  vmGovError.value = ''
  if (tid == null) {
    if (tab.value === 'team') tab.value = 'vms'
    return
  }
  void loadGovernance()
}, { immediate: true })

// 快捷申请额度弹窗 & 快捷分配弹窗
const quotaReqOpen = ref(false)
const quickAssignOpen = ref(false)
const quickAssignSaving = ref(false)
const quickAssignVm = ref<VmItem | null>(null)
const quickAssignOwnerId = ref<number | null>(null)

function openQuickAssign(row: VmItem) {
  if (hostTeamId.value == null || !isTeamAdmin.value) return
  quickAssignVm.value = row
  quickAssignOwnerId.value = hostAllocationsByName.value.get(row.name)?.ownerUserId ?? null
  quickAssignOpen.value = true
}

async function saveQuickAssign() {
  if (hostTeamId.value == null || hostId.value == null || !quickAssignVm.value || quickAssignSaving.value) return
  quickAssignSaving.value = true
  try {
    const vm = quickAssignVm.value
    const r = await assignVmOwner(hostTeamId.value, {
      hostId: hostId.value,
      vmName: vm.name,
      ownerUserId: quickAssignOwnerId.value,
      vcpus: vm.vcpus || 1,
      memoryMb: Math.max(128, Math.round((vm.memoryKb || 524288) / 1024)),
      diskGb: hostAllocationsByName.value.get(vm.name)?.diskGb ?? 0,
    })
    if (r.code !== 0) throw new Error(r.message || '分配失败')
    ElMessage.success(quickAssignOwnerId.value == null ? `已收回 ${vm.name}` : `已更新 ${vm.name} 的归属成员`)
    quickAssignOpen.value = false
    await loadGovernance()
  } catch (e) {
    ElMessage.error(toErrorText(e, '分配失败'))
  } finally {
    quickAssignSaving.value = false
  }
}

let vmContextEpoch = 0
let detailRequest = 0
let shutdownRefresh: number | undefined
watch([hostId, detailName, detailOpen], () => { vmContextEpoch++ }, { flush: 'sync' })
watch(hostId, () => {
  window.clearTimeout(shutdownRefresh)
  detailRequest++
  snapVersion++
  detailOpen.value = false
  detailName.value = ''
  detail.value = null
  snapshots.value = []
  cfgOpen.value = false
  consoleOpen.value = false
}, { flush: 'sync' })
onBeforeUnmount(() => {
  window.clearTimeout(shutdownRefresh)
  vmContextEpoch++
  detailRequest++
  snapVersion++
  loadVersion++
})


async function changeNetwork(row: VmNetwork, action: 'autostart' | 'description' | 'delete', enabled = false) {
  if (writeBlocked.value) return
  const target = hostId.value
  if (!target || acting.value) return
  let description = ''
  try {
    if (action === 'delete') {
      await ElMessageBox.confirm(`删除网络「${row.name}」？`, '删除虚拟网络', {
        confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
      })
    } else if (action === 'description') {
      const answer = await ElMessageBox.prompt('描述', `编辑 ${row.name}`, {
        inputValue: row.description ?? '', inputType: 'textarea', inputValidator: v => !v || v.length <= 500 || '描述最多 500 字',
      })
      description = answer.value ?? ''
    }
  } catch {
    return
  }
  if (hostId.value !== target || acting.value) return
  acting.value = true
  actionError.value = ''
  try {
    const r = action === 'autostart' ? await setVmNetworkAutostart(target, row.name, enabled)
      : action === 'description' ? await setVmNetworkDescription(target, row.name, description)
        : await deleteVmNetwork(target, row.name)
    if (r.code !== 0) throw new Error(r.message || '操作失败')
    await load()
  } catch (e) {
    actionError.value = `${row.name}：${toErrorText(e, '网络操作失败')}`
  } finally {
    acting.value = false
  }
}

function memText(kb: number) {
  if (!kb) return '—'
  if (kb >= 1024 * 1024) return `${(kb / 1024 / 1024).toFixed(1)} GiB`
  return `${Math.round(kb / 1024)} MiB`
}

function isRunning(row: VmItem) {
  return row.state === 'running'
}

function isActive(row: VmItem) {
  return ['running', 'paused', 'in shutdown', 'pmsuspended'].includes(row.state)
}

const { items, runningCount, stoppedCount, pausedCount, abnormalCount, abnormalState, totalVcpu, totalMemKb, isoVolumes, statusCards, risks, pct } = useVmSummary(overview, resources)

/** 把当前主机的虚拟机情况交给 AI 排查：不预设结论，只把事实带过去。 */
function askAi(vm?: VmItem) {
  const id = hostId.value
  if (!id || loading.value) return
  const host = hosts.value.find(h => h.id === id)?.name ?? String(id)
  const prompt = vm
    ? `请只读检查宿主机「${host}」上的虚拟机「${vm.name}」。UUID：${vm.uuid || '未读取'}。页面状态：${statusText(vm.state)}；vCPU：${vm.vcpus || '未知'}；分配内存：${memText(vm.memoryKb)}。先核对实例身份，再检查状态与近期异常，并引用实际证据。`
    : `请只读检查宿主机「${host}」的 KVM/libvirt 环境、网络与存储池。页面已列出 ${items.value.length} 台虚拟机。请区分未安装、权限不足、没有实例和已确认的故障。`
  detailOpen.value = false
  void router.push(resourceChat({ hostId: id }, prompt))
}

const ACTIONS: Record<string, { label: string; confirm?: string }> = {
  start: { label: '开机' },
  shutdown: { label: '关机', confirm: '正常关机需要虚拟机内部配合（安装并运行 acpid），确认发送关机信号？' },
  reboot: { label: '重启', confirm: '重启期间虚拟机会短暂中断，确认重启？' },
  destroy: { label: '强制关机', confirm: '强制关机会立即切断虚拟机电源，未保存的数据可能丢失。确认继续？' },
  suspend: { label: '暂停' },
  resume: { label: '恢复' },
}

function canPower(row: VmItem, action: string) {
  if (acting.value || !canOperateVm(row.name)) return false
  if (action === 'start') return row.state === 'shut off'
  if (action === 'resume') return row.state === 'paused'
  if (action === 'destroy') return isActive(row)
  return isRunning(row)
}

async function operate(row: VmItem, action: string) {
  const revision = vmContextEpoch
  const target = hostId.value
  if (!target || !canPower(row, action)) return
  const meta = ACTIONS[action]
  if (!meta) return
  if (meta.confirm) {
    try {
      await ElMessageBox.confirm(meta.confirm, `${row.name} · 确认${meta.label}`, {
        confirmButtonText: meta.label,
        cancelButtonText: '取消',
        type: 'warning',
      })
    } catch {
      return
    }
  }
  if (revision !== vmContextEpoch || !canPower(row, action)) return
  acting.value = true
  actionError.value = ''
  try {
    const r = await operateVm(target, row.name, action)
    if (r.code !== 0) throw new Error(r.message || `${meta.label}失败`)
    if (action === 'shutdown') {
      // shutdown 只是发 ACPI 信号，虚拟机内没有 acpid/systemd 时不会应答
      ElMessage.info('已发送关机信号；虚拟机内需运行 acpid 才会响应，若长时间无变化请用「强制断电」')
      window.clearTimeout(shutdownRefresh)
      shutdownRefresh = window.setTimeout(() => { if (hostId.value === target) void load() }, 4000)
      return
    }
    ElMessage.success(`${row.name}：${meta.label}成功`)
    await load()
  } catch (e) {
    const reason = e instanceof Error && e.message.trim() ? e.message : toErrorText(e, '操作失败')
    actionError.value = `${row.name} ${meta.label}失败：${reason}`
  } finally {
    acting.value = false
  }
}

async function remove(row: VmItem) {
  if (writeBlocked.value) return
  const revision = vmContextEpoch
  if (!hostId.value || acting.value) return
  let removeStorage = false
  try {
    await ElMessageBox.confirm(
      `删除 ${row.name} 的虚拟机定义。磁盘镜像默认保留，需要一起删请在下一步选择。`,
      '确认删除虚拟机',
      { confirmButtonText: '下一步', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  try {
    await ElMessageBox.confirm('是否同时删除磁盘镜像？删除后不可恢复。', '删除磁盘', {
      confirmButtonText: '同时删除磁盘',
      cancelButtonText: '保留磁盘',
      distinguishCancelAndClose: true,
      type: 'warning',
    })
    removeStorage = true
  } catch (action) {
    if (action !== 'cancel') return
  }
  if (revision !== vmContextEpoch || acting.value) return
  acting.value = true
  actionError.value = ''
  try {
    const r = await removeVm(hostId.value, row.name, removeStorage)
    if (r.code !== 0) throw new Error(r.message || '删除失败')
    ElMessage.success(`${row.name} 已删除`)
    await load()
  } catch (e) {
    if (revision !== vmContextEpoch) return
    const reason = toErrorText(e, '删除失败')
    actionError.value = row.name + ' · ' + reason
    ElMessage.error(reason)
  } finally {
    acting.value = false
  }
}

async function rename(row: VmItem) {
  if (writeBlocked.value) return
  const revision = vmContextEpoch
  if (!hostId.value || acting.value || row.state !== 'shut off' || !canOperateVm(row.name)) return
  let next = ''
  try {
    const r = await ElMessageBox.prompt(
      '虚拟机需要先关机才能改名。新名称只能包含字母、数字、点、下划线和短横线。',
      `重命名 ${row.name}`,
      {
        confirmButtonText: '改名',
        cancelButtonText: '取消',
        inputValue: row.name,
        inputPattern: /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/,
        inputErrorMessage: '名称不合法',
      },
    )
    next = (r.value || '').trim()
  } catch {
    return
  }
  if (!next || next === row.name) return
  if (revision !== vmContextEpoch || acting.value || !canOperateVm(row.name)) return
  acting.value = true
  try {
    const r = await renameVm(hostId.value, row.name, next)
    if (r.code !== 0) throw new Error(r.message || '改名失败')
    ElMessage.success(`已改名为 ${next}`)
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '改名失败'))
  } finally {
    acting.value = false
  }
}

async function openDetail(row: VmItem) {
  const target = hostId.value
  if (!target) return
  const request = ++detailRequest
  detailName.value = row.name
  detail.value = null
  snapshots.value = []
  snapError.value = ''
  detailOpen.value = true
  detailLoading.value = true
  const current = () => request === detailRequest && hostId.value === target && detailOpen.value && detailName.value === row.name
  void loadSnapshots(row.name)
  try {
    const r = await getVmDetail(target, row.name)
    if (!current()) return
    if (r.code !== 0) throw new Error(r.message || '读取详情失败')
    detail.value = r.data ?? null
  } catch (e) {
    if (current()) ElMessage.error(toErrorText(e, '读取详情失败'))
  } finally {
    if (request === detailRequest) detailLoading.value = false
  }
}

// ---- 列表视图：卡片 / 表格双形态，选择记在本地 ----
const viewMode = ref<'card' | 'table'>(
  localStorage.getItem('VM-VIEW') === 'card' || (!localStorage.getItem('VM-VIEW') && window.matchMedia?.('(max-width: 760px)').matches) ? 'card' : 'table',
)
watch(viewMode, (m) => {
  try {
    localStorage.setItem('VM-VIEW', m)
  } catch {
    /* 隐私模式下写不进去，不影响使用 */
  }
})

/** 当前页签的关键字过滤；只在已取回的数据上过滤，不再发请求。 */
const keyword = ref('')
const stateFilter = ref('all')
const stateFilters = computed(() => [
  { key: 'all', label: '全部', count: items.value.length },
  { key: 'running', label: '运行中', count: runningCount.value },
  { key: 'shut off', label: '已关闭', count: stoppedCount.value },
  { key: 'paused', label: '已暂停', count: pausedCount.value },
  { key: 'abnormal', label: '异常', count: abnormalCount.value },
])
watch([tab, hostId], () => { stateFilter.value = 'all' }, { flush:'sync' })
function showInstances(key: string) {
  switchTab('vms')
  keyword.value = ''
  stateFilter.value = key === 'stopped' ? 'shut off' : key
}
const allocations = computed(() => {
  const running = items.value.filter(v => v.state === 'running')
  const cpu = running.reduce((sum,v) => sum + (v.vcpus || 0), 0)
  const ram = running.reduce((sum,v) => sum + (v.memoryKb || 0), 0)
  return [
    { label:'vCPU', value:cpu + ' 核', total:totalVcpu.value + ' 核', percent:pct(cpu,totalVcpu.value) },
    { label:'内存', value:memText(ram), total:memText(totalMemKb.value), percent:pct(ram,totalMemKb.value) },
  ]
})
function quotaMeter(used: number, max: number) {
  const ratio = max > 0 ? used / max : used > 0 ? 1 : 0
  return { width: `${Math.min(100, Math.max(0, ratio * 100))}%`, background: ratio >= 1 ? 'var(--danger)' : ratio >= 0.8 ? 'var(--warn)' : 'var(--accent)' }
}
const filteredVms = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return items.value.filter((v) => (stateFilter.value === 'all' || (stateFilter.value === 'abnormal' ? abnormalState(v.state) : v.state === stateFilter.value)) && (!kw || v.name.toLowerCase().includes(kw) || v.osType?.toLowerCase().includes(kw)))
})
const filteredIsos = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return isos.value
  return isos.value.filter((v) => v.name.toLowerCase().includes(kw) || v.path.toLowerCase().includes(kw))
})
const filteredTemplates = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return templates.value
  return templates.value.filter((v) => v.name.toLowerCase().includes(kw))
})
const filteredNetworks = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const list = resources.value?.networks ?? []
  if (!kw) return list
  return list.filter((v) => v.name.toLowerCase().includes(kw))
})
const filteredStorages = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const list = resources.value?.storages ?? []
  if (!kw) return list
  return list.filter((v) => v.name.toLowerCase().includes(kw))
})

/** 切换页签时清掉上一页的关键字，避免在新页签里看到"空"却不知道是搜出来的。 */
watch(tab, () => {
  if (tab.value !== 'vms') consoleOpen.value = false
  keyword.value = ''
})

// ==================== 镜像库 ====================

const isos = ref<VmIso[]>([])
const isosLoading = ref(false)
const isosError = ref('')

async function loadIsos(targetId: number, version: number) {
  isosLoading.value = true
  isosError.value = ''
  isos.value = []
  try {
    const r = await listVmIsos(targetId)
    if (version !== loadVersion) return
    if (r.code !== 0 || !r.data) throw new Error(r.message || '读取镜像失败')
    isos.value = r.data
  } catch (e) {
    if (version === loadVersion) isosError.value = toErrorText(e, '读取镜像失败')
  } finally {
    if (version === loadVersion) isosLoading.value = false
  }
}

/** 镜像的来源文案：三种来源在卡片上要能一眼区分。 */
const SOURCE_TEXT: Record<IsoSource, string> = {
  server: '服务器选择',
  upload: '本地上传',
  download: '远程下载',
}

const createIsoOptions = computed(() => {
  if (isosError.value || isosLoading.value) return []
  const registeredPaths = new Set(isos.value.map(iso => iso.path))
  return [
    ...isos.value.filter(iso => isoStatus(iso).status === 'ready').map(({ name, path }) => ({ name, path })),
    ...isoVolumes.value.filter(volume => !registeredPaths.has(volume.path)),
  ]
})

// ---- 镜像创建 / 编辑弹窗 ----
const isoOpen = ref(false)
const isoEditing = ref<VmIso | null>(null)
const isoSaving = ref(false)
const isoForm = ref({
  source: 'server' as IsoSource,
  name: '',
  type: '',
  path: '',
  url: '',
  description: '',
})
/** 本地上传选中的文件；只有 upload 来源用得到。 */
const isoFile = ref<File | null>(null)
const isoFileInput = ref<HTMLInputElement | null>(null)
function pickIsoFile() {
  const input = isoFileInput.value
  if (!input || isoSaving.value) return
  input.value = ''
  input.click()
}
const isoUploader = useChunkedUpload({ purpose: 'FILE_TRANSFER', maxBytes: 10 * 1024 ** 3 })
const isoProgress = ref(0)
const isoStage = ref('')
watch(isoUploader.progress, (v) => { isoProgress.value = v })

/** 目标目录默认落在默认存储池的 vm-iso 子目录；取不到就给一个合理默认值。 */
function defaultIsoDir() {
  const pool = resources.value?.storages.find((s) => s.name === 'default') || resources.value?.storages[0]
  const base = pool?.path || '/var/lib/libvirt/images'
  return `${base.replace(/\/+$/, '')}/vm-iso`
}

function openIsoCreate() {
  // 上一次提交还在跑：不允许重开表单，否则第二次提交会被 isoSaving 静默挡掉。
  if (isoSaving.value) return
  isoEditing.value = null
  isoForm.value = { source: 'server', name: '', type: '', path: '', url: '', description: '' }
  isoFile.value = null
  isoProgress.value = 0
  isoStage.value = ''
  isoOpen.value = true
}

function openIsoEdit(row: VmIso) {
  isoEditing.value = row
  isoForm.value = {
    source: row.source,
    name: row.name,
    type: row.type,
    path: row.path,
    url: '',
    description: row.description || '',
  }
  isoFile.value = null
  isoOpen.value = true
}

/** 切换来源时清掉另一条分支才用的字段，避免提交时带上残留值。 */
function onIsoSourceChange() {
  isoForm.value.path = ''
  isoForm.value.url = ''
  isoForm.value.name = ''
  isoFile.value = null
  isoProgress.value = 0
  isoStage.value = ''
}

function onIsoFilePick(e: Event) {
  const input = e.target as HTMLInputElement
  const f = input.files?.[0] || null
  isoFile.value = f
  if (f) {
    if (!isoForm.value.name.trim()) isoForm.value.name = f.name.replace(/\.iso$/i, '')
    isoForm.value.path = `${defaultIsoDir().replace(/\/+$/, '')}/${f.name}`
  }
}

/** 远程下载：地址末段做文件名，回填名称与目标路径。 */
function onIsoUrlInput() {
  const url = isoForm.value.url.trim()
  try {
    const seg = new URL(url).pathname.split('/').filter(Boolean).pop() || ''
    const file = decodeURIComponent(seg)
    if (file && !isoForm.value.name.trim()) isoForm.value.name = file.replace(/\.iso$/i, '')
    if (file) isoForm.value.path = `${defaultIsoDir().replace(/\/+$/, '')}/${file}`
  } catch {
    /* 地址还没写完，不打断输入 */
  }
}

/** 提交进行中不允许从右上角 / 遮罩 / Esc 关闭：关掉后仍在上传，用户看不到进度。 */
function onIsoDrawerClose(done: () => void) {
  if (isoSaving.value) return
  done()
}

/**
 * 只有「已就绪」且目标机确认文件存在，才算这次登记成功。
 * 旧后端没有 probeStatus 时按 exists 推断，避免把老数据一律判成失败。
 */
function assertIsoConfirmed(data: VmIso | null | undefined, fallback: string) {
  const probe = data?.probeStatus ?? (data?.exists ? 'EXISTS' : 'MISSING')
  if (data?.status === 'ready' && probe === 'EXISTS') return
  throw new Error(data?.error || fallback)
}

/** 传输已结束、但目标机当前探测是 UNKNOWN：记录留着等确认，不能改写成 failed。 */
function isAwaitingConfirm(data: VmIso | null | undefined) {
  return data?.status === 'unverified' || data?.probeStatus === 'UNKNOWN'
}

async function saveIso() {
  // 整个提交过程用进入函数时的快照：弹窗开着时用户仍可能切换主机或改表单，
  // 后续的上传、登记、回填必须落在同一台主机、同一份数据上。
  const targetHostId = hostId.value
  if (!targetHostId || isoSaving.value) return
  const form = { ...isoForm.value }
  const file = isoFile.value
  const editingId = isoEditing.value?.id ?? null
  if (!form.name.trim()) {
    ElMessage.warning('请填写镜像名称')
    return
  }
  if (editingId != null) {
    isoSaving.value = true
    try {
      const r = await updateVmIso(targetHostId, editingId, {
        name: form.name.trim(),
        type: form.type,
        description: form.description,
      })
      if (r.code !== 0) throw new Error(r.message || '保存失败')
      ElMessage.success('已保存')
      isoOpen.value = false
      await load()
    } catch (e) {
      ElMessage.error(toErrorText(e, '保存失败'))
    } finally {
      isoSaving.value = false
    }
    return
  }

  if (!form.path.trim()) {
    ElMessage.warning(form.source === 'server' ? '请填写镜像文件的绝对路径' : '请先选择文件或填写下载地址')
    return
  }
  if (form.source === 'upload' && !file) {
    ElMessage.warning('请选择要上传的 ISO 文件')
    return
  }
  if (form.source === 'download' && !/^https?:\/\//i.test(form.url.trim())) {
    ElMessage.warning('下载地址必须以 http:// 或 https:// 开头')
    return
  }

  isoSaving.value = true
  let recordId = 0
  // 后端回执是「待确认」时，记录本身就是正确状态，catch 里不能再补一条失败。
  let awaitingConfirm = false
  try {
    const r = await createVmIso(targetHostId, {
      source: form.source,
      name: form.name.trim(),
      type: form.type,
      path: form.path.trim(),
      url: form.source === 'download' ? form.url.trim() : undefined,
      description: form.description,
    })
    if (r.code !== 0) throw new Error(r.message || '创建失败')
    recordId = r.data?.id ?? 0
    // 没有有效记录就没有登记对象：先拒绝，别把文件传上去才发现在列表里找不到它。
    if (!recordId) throw new Error('服务端未返回镜像记录，请在镜像列表中确认后再试')

    if (form.source === 'upload' && file) {
      isoStage.value = '正在上传到目标主机…'
      const done = await isoUploader.start(file, {
        targetHostId,
        remotePath: form.path.trim(),
      })
      if (!done?.path) throw new Error('上传未完成')
      const fr = await finishVmIso(targetHostId, recordId)
      if (fr.code !== 0) throw new Error(fr.message || '镜像登记失败')
      // 上传成功不等于镜像可用：后端还要在目标机上确认文件探测结果是 EXISTS。
      awaitingConfirm = isAwaitingConfirm(fr.data)
      assertIsoConfirmed(fr.data, '文件已上传，但未能在目标主机上确认镜像可用')
      isoStage.value = ''
      ElMessage.success('镜像已上传并登记')
    } else if (form.source === 'download') {
      // 远程下载由目标机执行，创建返回时结果可能已经是 failed 或待确认。
      awaitingConfirm = isAwaitingConfirm(r.data)
      assertIsoConfirmed(r.data, '目标机镜像未确认可用')
      ElMessage.success('镜像已下载并登记')
    } else {
      awaitingConfirm = isAwaitingConfirm(r.data)
      assertIsoConfirmed(r.data, '目标机镜像未确认可用')
      ElMessage.success('镜像已登记')
    }
    isoOpen.value = false
    await load()
  } catch (e) {
    const text = toErrorText(e, '创建镜像失败')
    if (recordId && !awaitingConfirm) {
      // 回填失败不改写用户看到的原始错误，只补一句列表状态可能没跟上。
      let why = ''
      try {
        const fr = await failVmIso(targetHostId, recordId, text)
        if (fr.code !== 0) why = fr.message || '状态回填失败'
      } catch (err) {
        why = toErrorText(err, '状态回填请求失败')
      }
      if (why) ElMessage.warning(`镜像记录未标记为失败（${why}），列表里可能仍显示处理中`)
    }
    ElMessage.error(text)
    isoStage.value = ''
    if (hostId.value === targetHostId) {
      await load()
      if (recordId || isos.value.some(iso => iso.path === form.path.trim())) isoOpen.value = false
      actionError.value = text
    }
  } finally {
    isoSaving.value = false
  }
}

async function removeIso(row: VmIso) {
  const revision = vmContextEpoch
  if (!hostId.value || acting.value) return
  let deleteFile = false
  try {
    await ElMessageBox.confirm(
      `删除镜像记录「${row.name}」？目标机上的文件默认保留，需要一起删请在下一步选择。`,
      '确认删除镜像',
      { confirmButtonText: '下一步', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  try {
    await ElMessageBox.confirm('是否同时删除目标机上的 ISO 文件？删除后不可恢复。', '删除源文件', {
      confirmButtonText: '同时删除文件',
      cancelButtonText: '只删记录',
      distinguishCancelAndClose: true,
      type: 'warning',
    })
    deleteFile = true
  } catch (action) {
    if (action !== 'cancel') return
  }
  if (revision !== vmContextEpoch || acting.value) return
  acting.value = true
  try {
    const r = await deleteVmIso(hostId.value, row.id, deleteFile)
    if (r.code !== 0) throw new Error(r.message || '删除失败')
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  } finally {
    acting.value = false
  }
}

// ---- 依赖详情弹窗：环境不可用时给出可执行的排查步骤 ----
const depOpen = ref(false)
</script>

<template>
  <div class="sk-page virtual-machine-page">
    <div class="sk-body vm-body">
      <ResourceHeading title="虚拟机">
        <template #badge>
          <span v-if="overview?.env.available" class="resource-version">libvirt {{ overview.env.version || '版本未知' }}</span>
        </template>
        <template #meta>
          <div v-if="overview?.env.available" class="vm-header-meta">
            <span class="vm-env-status"><i aria-hidden="true" />运行环境正常</span>
            <span class="vm-meta-sep" aria-hidden="true" />
            <el-button type="primary" link class="vm-dep-link" @click="depOpen = true">查看依赖</el-button>
          </div>
          <span v-else>管理 KVM / libvirt 虚拟机实例、存储池、网络与系统镜像</span>
        </template>
        <template #actions>
          <HostSelect
            :model-value="hostId"
            :hosts="hosts"
            :loading="hostsLoading"
            :disabled="createOpen || resourceOpen || acting"
            @change="selectHost"
          />
          <button class="sk-btn sk-btn-ghost" aria-label="刷新" :disabled="!hostId || loading" @click="load">刷新</button>
        </template>
        <template #tabs>
          <ModuleTabs :model-value="tab" :tabs="tabs" aria-label="虚拟机视图" @update:model-value="onTab" />
        </template>
      </ResourceHeading>
    <p v-if="writeBlocked" class="notice" role="status">当前主机的托管写入已关闭或未授权，可继续查看。</p>

      <div v-if="hostTeamId != null && vmGovOverview && tab !== 'team'" class="vm-quota-bar">
        <div class="vm-quota-bar-info">
          <span class="vm-quota-pill">团队配额 · {{ vmGovOverview.teamName }}</span>
          <template v-if="vmGovOverview.myQuota.unlimited">
            <span>管理员不限额 · 已用 {{ vmGovOverview.myQuota.usedVms }} 台 / {{ vmGovOverview.myQuota.usedVcpus }} 核 / {{ formatQuotaMem(vmGovOverview.myQuota.usedMemoryMb) }} / {{ vmGovOverview.myQuota.usedDiskGb }} GiB</span>
          </template>
          <template v-else>
            <span class="vm-quota-metric">台数 <b>{{ vmGovOverview.myQuota.usedVms }}/{{ vmGovOverview.myQuota.maxVms }}</b><span class="vm-mini-track" aria-hidden="true"><i :style="quotaMeter(vmGovOverview.myQuota.usedVms, vmGovOverview.myQuota.maxVms)" /></span></span>
            <span class="vm-quota-metric">vCPU <b>{{ vmGovOverview.myQuota.usedVcpus }}/{{ vmGovOverview.myQuota.maxVcpus }} 核</b><span class="vm-mini-track" aria-hidden="true"><i :style="quotaMeter(vmGovOverview.myQuota.usedVcpus, vmGovOverview.myQuota.maxVcpus)" /></span></span>
            <span class="vm-quota-metric">内存 <b>{{ formatQuotaMem(vmGovOverview.myQuota.usedMemoryMb) }}/{{ formatQuotaMem(vmGovOverview.myQuota.maxMemoryMb) }}</b><span class="vm-mini-track" aria-hidden="true"><i :style="quotaMeter(vmGovOverview.myQuota.usedMemoryMb, vmGovOverview.myQuota.maxMemoryMb)" /></span></span>
            <span class="vm-quota-metric">磁盘 <b>{{ vmGovOverview.myQuota.usedDiskGb }}/{{ vmGovOverview.myQuota.maxDiskGb }} GiB</b><span class="vm-mini-track" aria-hidden="true"><i :style="quotaMeter(vmGovOverview.myQuota.usedDiskGb, vmGovOverview.myQuota.maxDiskGb)" /></span></span>
          </template>
        </div>
        <div class="vm-quota-bar-ops">
          <button v-if="!isTeamReadonly && (!quotaExhausted || tab !== 'vms')" type="button" class="sk-btn sk-btn-ghost" @click="quotaReqOpen = true">申请额度</button>
          <button type="button" class="sk-btn sk-btn-ghost" @click="onTab('team')">
            团队分配<template v-if="vmGovOverview.actionablePendingCount">（{{ vmGovOverview.actionablePendingCount }} 待审）</template>
          </button>
        </div>
      </div>
      <div v-if="tab === 'vms' && quotaExhausted" class="vm-create-quota-warn">
        <span role="status">{{ quotaExhausted }}</span>
        <button type="button" class="sk-btn sk-btn-ghost" @click="quotaReqOpen = true">申请额度</button>
      </div>

      <VmTeamGovernancePanel
        v-if="tab === 'team' && governanceTeamId != null"
        :team-id="governanceTeamId"
        :overview="vmGovOverview"
        :requests="vmGovRequests"
        :loading="vmGovLoading"
        :error="vmGovError"
        @refresh="loadGovernance"
        @request-quota="quotaReqOpen = true"
      />

      <PanelState v-else-if="hostsLoading" kind="loading" title="正在加载主机列表…" />

      <PanelState
        v-else-if="hostsError"
        kind="error"
        title="主机列表加载失败"
        :message="hostsError"
        @retry="reloadHosts"
      />

      <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入支持 KVM 的主机后，可创建虚拟机并管理资源。" icon="server">
        <HostSetupLink />
      </PanelState>

      <template v-else-if="error">
        <template v-if="credentialBroken">
          <HostCredentialAlert :message="error" :host-id="hostId" />
          <div><button type="button" class="sk-btn sk-btn-ghost" @click="load">重试</button></div>
        </template>
        <PanelState v-else kind="error" :target-host="hostId" title="读取虚拟机信息失败" :message="error" @retry="load" />
      </template>

      <PanelState v-else-if="loading" kind="loading" title="正在读取虚拟机信息…" />

      <template v-else-if="overview">
        <!-- 虚拟化环境读不到时，下面每个页签都是空的：单开一块说明与修复步骤 -->
        <PanelState
          v-if="!overview.env.available && tab !== 'iso' && tab !== 'templates'"
          kind="blocked"
          class="vm-env-blocked"
          role="alert"
          title="当前主机虚拟化环境不可用"
          :message="overview.env.message || '目标主机未检测到可用的 libvirt 服务信息'"
          :tips="[
            '确认目标主机已安装 libvirt 与 KVM：virsh --version',
            '确认 libvirtd 正在运行：systemctl status libvirtd',
          ]"
        >
          <button class="sk-btn sk-btn-primary" @click="load">重新读取</button>
          <button class="sk-btn sk-btn-ai" :disabled="!hostId" @click="askAi()">AI 检查宿主机环境</button>
        </PanelState>

        <template v-else>
          <el-alert v-if="actionError" class="vm-action-error" :title="actionError" type="error" :closable="false" show-icon role="alert" />

          <!-- ==================== 概览 ==================== -->
          <template v-if="tab === 'overview'">
            <section class="vm-hero">
              <div class="vm-health">
                <div class="vm-health-top">
                  <div class="vm-health-copy">
                    <h2 class="vm-health-title">宿主机资源概览</h2>
                    <div class="vm-health-meta">
                      <span>运行环境 <strong :class="{ danger: !overview.env.available }">{{ overview.env.available ? '正常' : '异常' }}</strong></span>
                      <span>虚拟机 <strong>{{ items.length }}</strong></span>
                      <span>存储池 <strong>{{ resources?.storages.length ?? 0 }}</strong></span>
                      <span>风险提醒 <strong :class="{ danger: risks.length > 0 }">{{ risks.length }}</strong></span>
                    </div>
                  </div>
                  <el-button class="sk-btn-ai" :disabled="!hostId || loading" @click="askAi()">
                    AI 检查宿主机
                  </el-button>
                </div>

                <div class="vm-stat-grid">
                  <button type="button" @click="showInstances(c.key)" :aria-label="'查看' + c.label + '虚拟机，' + c.value + ' 台'" v-for="c in statusCards" :key="c.key" class="vm-stat-card" :class="['is-' + c.key, { 'is-zero': !c.value }]">
                    <div class="vm-stat-label"><i class="vm-stat-dot" aria-hidden="true" />{{ c.label }}</div>
                    <div class="vm-stat-row">
                      <div class="vm-stat-value">{{ c.value }}</div>
                      <div class="vm-stat-extra">{{ c.extra }} →</div>
                    </div>
                  </button>
                </div>
              </div>
            </section>

            <section class="vm-overview-grid">
              <PanelCard title="运行中实例的资源分配">
                <div class="vm-resource-list">
                  <div v-for="metric in allocations" :key="metric.label" class="vm-resource-row">
                    <div class="vm-resource-head">
                      <span>{{ metric.label }}</span>
                      <strong>{{ metric.value }} / {{ metric.total }}</strong>
                    </div>
                    <div class="vm-allocation-track" role="img" :aria-label="metric.label + ' 分配占比 ' + metric.percent + '%'">
                      <i :style="{width:metric.percent + '%'}" />
                    </div>
                  </div>
                  <div class="vm-muted">分母为所有实例的配置总量，实际负载请查看监控。</div>
                </div>
              </PanelCard>
              <PanelCard title="风险提醒" class="vm-risk-card">
                <div v-if="risks.length" class="vm-risk-list">
                  <div v-for="r in risks" :key="r.key" class="vm-risk-item" :class="r.tone">
                    <span class="vm-risk-dot" aria-hidden="true" />
                    <div>
                      <strong>{{ r.title }}</strong>
                      <span>{{ r.message }}</span>
                    </div>
                  </div>
                </div>
                <PanelState v-else-if="resourcesError || !resources" kind="error" title="无法核对存储池" :message="resourcesError || '未取得存储信息'" @retry="load" />
                <PanelState v-else kind="empty" title="暂无风险" message="未发现异常实例或未激活的存储池。" />
              </PanelCard>
            </section>

            <section class="vm-infra-grid">
              <PanelCard title="存储池概况" flush>
                <template #actions>
                  <el-button link type="primary" @click="onTab('storages')">存储池</el-button>
                </template>
                <div v-if="resources" class="vm-volume-summary">存储卷 {{ resources.volumes.length }} 个 · 其中 ISO 镜像 {{ isoVolumes.length }} 个</div>
                <div v-if="resources?.storages.length" class="vm-storage-list">
                  <div v-for="s in resources.storages" :key="s.name" class="vm-storage-item">
                    <div class="vm-storage-main">
                      <strong>{{ s.name }}</strong>
                      <span>{{ s.path || '—' }}</span>
                    </div>
                    <div class="vm-storage-aside">
                      <span class="vm-storage-info">类型 {{ s.type || '—' }} · 自动启动 {{ s.autostart ? '是' : '否' }}</span>
                      <PanelStatus :status="s.state" />
                    </div>
                  </div>
                </div>
                <PanelState v-else kind="empty" title="暂无存储池" message="当前主机暂未定义存储池。" />
              </PanelCard>
              <PanelCard title="虚拟网络概况" flush>
                <template #actions><el-button link type="primary" @click="onTab('networks')">网络</el-button></template>
                <div v-if="resources?.networks.length" class="vm-storage-list">
                  <article v-for="n in resources.networks" :key="n.name" class="vm-storage-item">
                    <div class="vm-storage-main">
                      <strong>{{ n.name }}</strong>
                      <span>{{ n.cidr || n.device || '—' }}</span>
                    </div>
                    <div class="vm-storage-aside">
                      <span class="vm-storage-info">类型 {{ n.type || '—' }} · 自动启动 {{ n.autostart ? '是' : '否' }}</span>
                      <PanelStatus :status="n.state" />
                    </div>
                  </article>
                </div>
                <PanelState v-else kind="empty" title="暂无虚拟网络" />
              </PanelCard>
            </section>
          </template>

          <!-- ==================== 虚拟机 ==================== -->
          <PanelCard v-else-if="tab === 'vms'" toolbar flush>
            <template #leading>
              <el-button type="primary" :disabled="writeBlocked || !hostId || acting || isTeamReadonly" @click="openCreate">创建</el-button>

              <div class="vm-state-filters" role="group" aria-label="虚拟机状态筛选">
                <button v-for="filter in stateFilters" :key="filter.key" type="button" :aria-pressed="stateFilter === filter.key"
                  :class="{ 'is-on': stateFilter === filter.key }" @click="stateFilter = filter.key">{{ filter.label }} <span>{{ filter.count }}</span></button>
              </div>
            </template>
            <template #actions>
              <el-radio-group v-model="viewMode" aria-label="虚拟机展示方式">
                <el-tooltip content="卡片" placement="top">
                  <el-radio-button value="card"><span class="sr-only">卡片视图</span><svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.6" aria-hidden="true"><rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/></svg></el-radio-button>
                </el-tooltip>
                <el-tooltip content="表格" placement="top">
                  <el-radio-button value="table"><span class="sr-only">列表视图</span><svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.6" aria-hidden="true"><rect x="3" y="4" width="18" height="16" rx="1"/><path d="M3 9h18M3 14h18M9 4v16"/></svg></el-radio-button>
                </el-tooltip>
              </el-radio-group>
              <PanelSearch v-model="keyword" placeholder="搜索名称或系统" style="width: 200px" />
            </template>

            <!-- 卡片视图 -->
            <div v-if="filteredVms.length && (viewMode === 'card')" class="vm-card-grid vm-list-cards">
              <article v-for="row in filteredVms" :key="row.name" class="vm-card" :class="{ 'is-running': row.state === 'running', 'is-paused': row.state === 'paused' }">
                <div class="vm-card-header">
                  <div class="vm-device"><RIcon name="monitor" :size="21" /></div>
                  <div class="vm-card-title">
                    <el-button link type="primary" class="vm-card-name" @click="openDetail(row)">
                      {{ row.name }}
                    </el-button>
                    <span class="vm-os-chip">{{ row.osType || 'KVM' }}</span>
                  </div>
                  <div class="vm-card-status">
                    <el-dropdown placement="bottom" :disabled="acting || !canOperateVm(row.name)">
                      <button type="button" class="vm-status-trigger" :aria-label="`${row.name} 电源操作 · ${statusText(row.state)}`" :disabled="acting || !canOperateVm(row.name)">
                        <PanelStatus :status="row.state" />
                        <span class="vm-status-caret" aria-hidden="true">⌄</span>
                      </button>
                      <template #dropdown>
                        <el-dropdown-menu>
                          <el-dropdown-item :disabled="!canPower(row, 'start')" @click="operate(row, 'start')">
                            开机
                          </el-dropdown-item>
                          <el-dropdown-item :disabled="!canPower(row, 'shutdown')" @click="operate(row, 'shutdown')">
                            关机
                          </el-dropdown-item>
                          <el-dropdown-item :disabled="!canPower(row, 'reboot')" @click="operate(row, 'reboot')">
                            重启
                          </el-dropdown-item>
                          <el-dropdown-item :disabled="!canPower(row, 'suspend')" @click="operate(row, 'suspend')">
                            暂停
                          </el-dropdown-item>
                          <el-dropdown-item :disabled="!canPower(row, 'resume')" @click="operate(row, 'resume')">
                            恢复
                          </el-dropdown-item>
                          <el-dropdown-item :disabled="!canPower(row, 'destroy')" @click="operate(row, 'destroy')">
                            强制断电
                          </el-dropdown-item>
                        </el-dropdown-menu>
                      </template>
                    </el-dropdown>
                  </div>
                </div>

                <div class="vm-card-resource">
                  <div class="vm-card-res-item">
                    <span>vCPU</span>
                    <strong>{{ row.vcpus || '—' }} 核</strong>
                  </div>
                  <div class="vm-card-res-item">
                    <span>内存</span>
                    <strong>{{ memText(row.memoryKb) }}</strong>
                  </div>
                  <div class="vm-card-res-item">
                    <span>自启</span>
                    <strong>{{ row.autostart ? '是' : '否' }}</strong>
                  </div>
                  <div v-if="hostTeamId != null" class="vm-card-res-item">
                    <span>归属成员</span>
                    <strong>{{ vmOwnerLabel(row.name) }}</strong>
                  </div>

                </div>
                <footer class="vm-instance-actions">
                  <el-button plain size="small" type="primary" :aria-label="`VNC控制台 · ${row.name}`" :disabled="acting || !isRunning(row) || !hasVmAccess(row.name)" @click="openConsole(row, $event)">VNC控制台</el-button>
                  <button type="button" class="link-btn" :disabled="acting || row.state !== 'shut off' || !canOperateVm(row.name)" @click="rename(row)">重命名</button>
                  <button type="button" class="link-btn vm-delete" :disabled="acting || !canOperateVm(row.name)" @click="remove(row)">删除</button>
                  <el-dropdown trigger="click">
                    <button type="button" class="link-btn" :aria-label="`${row.name} 更多操作`">更多</button>
                    <template #dropdown><el-dropdown-menu>
                      <el-dropdown-item @click="askAi(row)">AI 检查此虚拟机</el-dropdown-item>
                      <el-dropdown-item v-if="hostTeamId != null && isTeamAdmin" :disabled="acting" @click="openQuickAssign(row)">分配成员</el-dropdown-item>
                    </el-dropdown-menu></template>
                  </el-dropdown>
                </footer>
              </article>
            </div>

            <!-- 表格视图 -->
            <el-table
              v-else-if="filteredVms.length"
              class="vm-list-table"
              role="region"
              aria-label="虚拟机列表"
              :data="filteredVms"
              :scrollbar-tabindex="0"
              style="width: 100%"
              empty-text="当前主机暂无虚拟机"
            >
              <el-table-column label="虚拟机" prop="name" sortable min-width="210" show-overflow-tooltip>
                <template #default="{ row }">
                  <div class="vm-identity">
                    <span class="vm-glyph" aria-hidden="true"><NavIcon name="monitor" :size="16" /></span>
                    <button type="button" class="vm-name" :title="row.name" @click="openDetail(row)">{{ row.name }}</button>
                    <small v-if="row.osType">{{ row.osType }}</small>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="电源状态" width="150">
                <template #default="{ row }">
                  <el-dropdown placement="bottom" :disabled="acting || !canOperateVm(row.name)">
                    <button type="button" class="vm-status-trigger" :aria-label="`${row.name} 电源操作 · ${statusText(row.state)}`" :disabled="acting || !canOperateVm(row.name)">
                      <PanelStatus :status="row.state" />
                      <span class="vm-status-caret" aria-hidden="true">⌄</span>
                    </button>
                    <template #dropdown>
                      <el-dropdown-menu>
                        <el-dropdown-item :disabled="!canPower(row, 'start')" @click="operate(row, 'start')">开机</el-dropdown-item>
                        <el-dropdown-item :disabled="!canPower(row, 'shutdown')" @click="operate(row, 'shutdown')">关机</el-dropdown-item>
                        <el-dropdown-item :disabled="!canPower(row, 'reboot')" @click="operate(row, 'reboot')">重启</el-dropdown-item>
                        <el-dropdown-item :disabled="!canPower(row, 'suspend')" @click="operate(row, 'suspend')">暂停</el-dropdown-item>
                        <el-dropdown-item :disabled="!canPower(row, 'resume')" @click="operate(row, 'resume')">恢复</el-dropdown-item>
                        <el-dropdown-item :disabled="!canPower(row, 'destroy')" @click="operate(row, 'destroy')">强制断电</el-dropdown-item>
                      </el-dropdown-menu>
                    </template>
                  </el-dropdown>
                </template>
              </el-table-column>
              
              <el-table-column label="资源配置" width="190">
                <template #default="{ row }">
                  <span class="vm-spec-cell">{{ row.vcpus || '—' }} 核 · {{ memText(row.memoryKb) }}</span>
                </template>
              </el-table-column>
              <el-table-column label="随宿主机启动" width="130">
                <template #default="{ row }">{{ row.autostart ? '已开启' : '关闭' }}</template>
              </el-table-column>
              <el-table-column v-if="hostTeamId != null" label="归属成员" width="120" show-overflow-tooltip>
                <template #default="{ row }">
                  <PanelStatus :status="vmOwnerLabel(row.name) === '未分配' ? 'none' : 'active'" :label="vmOwnerLabel(row.name)" />
                </template>
              </el-table-column>
              <el-table-column label="操作" width="224" fixed="right">
                <template #default="{ row }">
                  <div class="row-acts">
                    <el-button
                      v-if="row.state === 'shut off'"
                      link
                      type="primary"
                      :disabled="acting || !canOperateVm(row.name)"
                      @click="operate(row, 'start')"
                    >开机</el-button>
                    <el-button
                      v-else-if="isRunning(row)"
                      link
                      :disabled="acting || !canOperateVm(row.name)"
                      @click="operate(row, 'shutdown')"
                    >关机</el-button>
                    <el-button v-else-if="row.state === 'paused'" link type="primary" :disabled="!canPower(row, 'resume')" @click="operate(row, 'resume')">恢复</el-button>
                    
                    <el-button
                      v-if="isRunning(row)"
                      plain
                      size="small"
                      type="primary"
                      :disabled="acting || !hasVmAccess(row.name)"
                      :aria-label="`VNC控制台 · ${row.name}`"
                      @click="openConsole(row, $event)"
                    >VNC控制台</el-button>
                    <el-dropdown trigger="click">
                      <el-button link class="vm-more-btn" :aria-label="row.name + ' 更多操作'">更多 <span aria-hidden="true">▾</span></el-button>
                      <template #dropdown><el-dropdown-menu>
                        <el-dropdown-item v-if="isRunning(row)" :disabled="!canPower(row, 'reboot')" @click="operate(row, 'reboot')">重启</el-dropdown-item>
                        <el-dropdown-item :disabled="acting" @click="askAi(row)">AI 排查</el-dropdown-item>
                        <el-dropdown-item v-if="hostTeamId != null && isTeamAdmin" :disabled="acting" @click="openQuickAssign(row)">分配</el-dropdown-item>
                        <el-dropdown-item :disabled="acting || row.state !== 'shut off' || !canOperateVm(row.name)" @click="rename(row)">改名</el-dropdown-item>
                        <el-dropdown-item v-if="isActive(row)" :disabled="!canPower(row, 'destroy')" @click="operate(row, 'destroy')">强制关机</el-dropdown-item>
                        <el-dropdown-item :disabled="acting || !canOperateVm(row.name)" @click="remove(row)">删除</el-dropdown-item>
                      </el-dropdown-menu></template>
                    </el-dropdown>
                    
                  </div>
                </template>
              </el-table-column>
            </el-table>

            <PanelState v-else kind="empty" :title="keyword || stateFilter !== 'all' ? '无匹配的虚拟机' : '暂无虚拟机'">
              <button v-if="keyword || stateFilter !== 'all'" class="sk-btn" @click="showInstances('all')">清除筛选</button>
              <button v-else-if="hostId" class="sk-btn sk-btn-ai" @click="askAi()">AI 检查宿主机环境</button>
            </PanelState>
            <component
              :is="consoleComp"
              v-if="consoleComp && consoleOpen"
              inline
              v-model="consoleOpen"
              :host-id="hostId"
              :vm-name="consoleName"
              @closed="restoreConsoleFocus"
            />
            <section v-else-if="consoleOpen" class="console-pending" aria-label="VNC 控制台">
              <PanelState :kind="consoleLoadError ? 'error' : 'loading'" :title="consoleLoadError || '正在加载控制台组件…'" @retry="loadConsoleComponent" />
              <button type="button" class="sk-btn" @click="consoleOpen = false; restoreConsoleFocus()">关闭</button>
            </section>
          </PanelCard>

          <!-- ==================== 镜像 ==================== -->
          <PanelCard v-else-if="tab === 'iso'" toolbar flush>
            <template #leading>
              <el-button type="primary" :disabled="!hostId || acting" @click="openIsoCreate">创建</el-button>
            </template>
            <template #actions>
              <PanelSearch v-model="keyword" placeholder="名称 / 路径" style="width: 200px" />
            </template>

            <PanelState v-if="isosError" kind="error" title="读取镜像失败" :message="isosError" @retry="load" />
        <div v-else-if="filteredIsos.length" class="vm-iso-grid">
              <article v-for="v in filteredIsos" :key="v.id" class="vm-iso-card">
                <div class="vm-iso-header">
                  <div class="vm-iso-title">
                    <span class="vm-iso-name" :title="v.name">{{ v.name }}</span>
                    <el-tag round size="small" effect="plain">{{ SOURCE_TEXT[v.source] }}</el-tag>
                  </div>
                  <PanelStatus :status="isoStatus(v).status" :label="isoStatus(v).label" />
                </div>
                <div class="vm-iso-sub" :title="v.path">{{ v.path || '—' }}</div>
                <div class="vm-iso-detail vm-iso-detail--last">
                  <div class="vm-iso-detail-item">
                    <span>类型</span>
                    <strong :title="v.type">{{ isoTypeLabel(v.type) }}</strong>
                  </div>
                  <div class="vm-iso-detail-item">
                    <span>大小</span>
                    <strong>{{ sizeText(v.sizeBytes) }}</strong>
                  </div>
                  <div class="vm-iso-detail-item">
                    <span>创建时间</span>
                    <strong>{{ timeText(v.createdAt) }}</strong>
                  </div>
                  <div class="vm-iso-detail-item">
                    <span>描述</span>
                    <strong :title="v.description || ''">{{ v.description || '—' }}</strong>
                  </div>
                </div>
                <div v-if="v.error" class="vm-iso-error" :title="v.error">{{ v.error }}</div>
                <div class="vm-iso-actions">
                  <button class="link-btn" :disabled="acting || v.status === 'transferring'" @click="openIsoEdit(v)">编辑</button>
                  <button class="link-btn" :disabled="acting" @click="removeIso(v)">删除</button>
                </div>
              </article>
            </div>
            <PanelState
              v-else
              kind="empty"
              :title="isosLoading ? '正在读取镜像…' : (keyword ? '无匹配的镜像' : '暂无已登记镜像')"
              :message="keyword ? '' : '可以登记目标机上已有的 ISO，也可以上传或让目标机自行下载。'"
            />
          </PanelCard>

          <!-- ==================== 模板 ==================== -->
          <PanelCard v-else-if="tab === 'templates'" toolbar flush>
            <template #leading>
              <el-button type="primary" :disabled="!items.length" @click="openTplSave">从虚拟机保存</el-button>
            </template>
            <template #actions>
              <PanelSearch v-model="keyword" placeholder="名称" style="width: 200px" />
            </template>

            <div v-if="filteredTemplates.length" class="vm-card-grid">
              <article v-for="t in filteredTemplates" :key="t.id" class="vm-card">
                <div class="vm-card-header">
                  <div class="vm-card-title">
                    <span class="vm-tpl-name" :title="t.name">{{ t.name }}</span>
                  </div>
                  <PanelStatus status="available" />
                </div>
                <div class="vm-card-info">
                  <div>
                    <span>说明</span>
                    <strong :title="t.description || ''">{{ t.description || '—' }}</strong>
                  </div>
                  <div>
                    <span>创建于</span>
                    <strong>{{ t.createdAt ? new Date(t.createdAt).toLocaleString('zh-CN', { hour12: false }) : '—' }}</strong>
                  </div>
                  <div>
                    <span>创建人</span>
                    <strong>{{ t.createdBy || '—' }}</strong>
                  </div>
                </div>
                <div class="vm-card-actions">
                  <span class="vm-muted">保存的是 domain XML，不含磁盘数据</span>
                  <div class="vm-card-acts">
                    <button class="link-btn" @click="removeTpl(t)">删除</button>
                  </div>
                </div>
              </article>
            </div>
            <PanelState
              v-else-if="templatesError"
              kind="error"
              title="读取模板失败"
              :message="templatesError"
              @retry="reloadTemplates"
            />
            <PanelState
              v-else
              kind="empty"
              :title="templatesLoading ? '正在读取模板…' : (keyword ? '无匹配的模板' : '暂无模板')"
              :message="keyword ? '' : '把一台虚拟机的配置存成模板，日后照着它新建。'"
            />
          </PanelCard>

          <!-- ==================== 网络 ==================== -->
          <PanelCard v-else-if="tab === 'networks'" toolbar flush>
            <template #leading>
              <el-button type="primary" :disabled="writeBlocked || acting || !!resourcesError" @click="openResource('network')">创建</el-button>
            </template>
            <template #actions>
              <PanelSearch v-model="keyword" style="width: 200px" />
              <el-button class="vm-refresh" aria-label="刷新网络" title="刷新" :disabled="loading || acting" @click="load">
                <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="M20 10a8 8 0 0 0-14-4L3 9m0-5v5h5M4 14a8 8 0 0 0 14 4l3-3m0 5v-5h-5"/></svg>
              </el-button>
            </template>

            <PanelState v-if="resourcesError" kind="error" title="读取网络失败" :message="resourcesError" @retry="load" />
            <div v-else-if="filteredNetworks.length" class="vm-card-grid vm-resource-grid">
              <article v-for="n in filteredNetworks" :key="n.name" class="vm-net-card">
                <div class="vm-net-header">
                  <div class="vm-net-title">
                    <span class="vm-net-name" :title="n.name">{{ n.name }}</span>
                    <el-tag v-if="n.type" size="small" effect="plain">{{ n.type }}</el-tag>
                  </div>
                  <PanelStatus :status="n.state" :label="n.state === 'inactive' ? '未启动' : undefined" />
                </div>
                <div v-if="n.cidr || n.device" class="vm-store-sub">{{ n.cidr || n.device }}</div>
                <div class="vm-net-meta">
                  <div class="vm-net-meta-item">
                    <span class="vm-muted">开机自启</span>
                    <el-switch size="small" :model-value="n.autostart" :disabled="writeBlocked || acting || !n.persistent"
                      :aria-label="`${n.name} 开机自启`" @update:model-value="changeNetwork(n, 'autostart', $event === true)" />
                  </div>
                  <div class="vm-net-meta-item">
                    <span class="vm-muted">关联虚拟机</span>
                    <span class="vm-net-meta-value">{{ n.attachedVms ?? '—' }}</span>
                  </div>
                  <div class="vm-net-meta-item">
                    <span class="vm-muted" title="libvirt DHCP 颁发的当前 IPv4 租约">已用 IP</span>
                    <span class="vm-net-meta-value">{{ n.dhcpStart ? (n.state === 'inactive' ? 0 : n.usedIps ?? '—') : '—' }}</span>
                  </div>
                </div>
                <dl class="vm-network-details">
                  <div v-if="n.cidr"><dt>网关</dt><dd>{{ n.gateway || '—' }}</dd></div>
                  <div v-if="n.cidr"><dt>DHCP</dt><dd>{{ n.dhcpStart && n.dhcpEnd ? `${n.dhcpStart} – ${n.dhcpEnd}` : '—' }}</dd></div>
                  <div><dt>描述</dt><dd>{{ n.description || '—' }}
                    <el-button v-if="n.persistent" link type="primary" :disabled="writeBlocked || acting" :aria-label="`编辑 ${n.name} 的描述`"
                      @click="changeNetwork(n, 'description')">编辑</el-button>
                  </dd></div>
                </dl>
                <footer v-if="n.persistent" class="vm-network-actions">
                  <el-button link type="danger" :disabled="writeBlocked || acting || n.attachedVms !== 0" @click="changeNetwork(n, 'delete')">删除</el-button>
                </footer>
              </article>
            </div>
            <PanelState v-else kind="empty" :title="keyword ? '无匹配的网络' : '暂无虚拟网络'" />
          </PanelCard>

          <!-- ==================== 存储池 ==================== -->
          <template v-else>
            <PanelCard toolbar flush>
              <template #leading>
                <el-button type="primary" :disabled="writeBlocked || acting || !!resourcesError" @click="openResource('pool')">创建</el-button>
              </template>
              <template #actions>
                <PanelSearch v-model="keyword" style="width: 200px" />
                <el-button class="vm-refresh" aria-label="刷新存储池" title="刷新" :disabled="loading || acting" @click="load">
                  <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="M20 10a8 8 0 0 0-14-4L3 9m0-5v5h5M4 14a8 8 0 0 0 14 4l3-3m0 5v-5h-5"/></svg>
                </el-button>
              </template>

              <PanelState v-if="resourcesError" kind="error" title="读取存储池失败" :message="resourcesError" @retry="load" />
              <div v-else-if="filteredStorages.length" class="vm-card-grid vm-resource-grid">
                <article v-for="s in filteredStorages" :key="s.name" class="vm-store-card">
                  <div class="vm-store-header">
                    <div class="vm-store-title">
                      <span class="vm-store-name" :title="s.name">{{ s.name }}</span>
                      <el-tag v-if="s.type" size="small" effect="plain">{{ s.type === 'dir' ? '本地目录' : s.type }}</el-tag>
                    </div>
                    <PanelStatus :status="s.state" />
                  </div>
                  <div class="vm-store-sub" :title="s.path">{{ s.path || '—' }}</div>
                  <div class="vm-store-meta">
                    <div class="vm-store-meta-item">
                      <span class="vm-muted">自动启动</span>
                      <span class="vm-store-meta-value">{{ s.autostart ? '是' : '否' }}</span>
                    </div>
                    <div v-if="s.description" class="vm-store-meta-item">
                      <span class="vm-muted">描述</span>
                      <span class="vm-store-meta-value">{{ s.description }}</span>
                    </div>
                  </div>
                </article>
              </div>
              <PanelState v-else kind="empty" :title="keyword ? '无匹配的存储池' : '暂无存储池'" />
            </PanelCard>

            <PanelCard v-if="!resourcesError" title="存储卷" :hint="`共 ${resources?.volumes.length ?? 0} 个`" flush>
              <el-table role="region" aria-label="数据卷列表" :data="resources?.volumes ?? []"
                :scrollbar-tabindex="0" style="width: 100%" empty-text="暂无数据卷">
                <el-table-column prop="name" label="名称" min-width="220" show-overflow-tooltip />
                <el-table-column prop="pool" label="存储池" width="160" />
                <el-table-column prop="type" label="格式" width="120" />
                <el-table-column prop="path" label="路径" min-width="280" show-overflow-tooltip />
                <el-table-column label="操作" width="100" fixed="right">
                  <template #default="{ row }">
                    <button class="link-btn danger" :disabled="writeBlocked || !currentHost?.canManage || acting" @click="removeVolume(row)">删除</button>
                  </template>
                </el-table-column>
              </el-table>
            </PanelCard>
          </template>
        </template>
      </template>

      <PanelState
        v-else
        kind="empty"
        title="暂无虚拟机数据"
        message="选择一台主机后读取它上面的虚拟机。"
      />
    </div>

    <!-- ==================== 详情弹窗 ==================== -->
    <el-dialog v-model="detailOpen" class="vm-dialog" :title="detailName" width="min(680px, 94vw)" append-to-body align-center>
      <div class="vm-detail-body">
        <PanelState v-if="detailLoading" kind="loading" title="正在读取详情…" />

        <template v-else-if="detail">
          <PanelCard title="基本信息" tight>
            <template #leading><div class="vm-detail-summary"><PanelStatus :status="detail.item.state" /><span>{{ detail.arch || '—' }} / {{ detail.machine || '—' }}</span></div></template>
            <template #actions>
              <button class="sk-btn sk-btn-ai" @click="askAi(detail.item)">AI 检查此虚拟机</button>
              <el-button
                :disabled="acting || detail.item.state !== 'shut off' || !canOperateVm(detailName)"
                :title="!canOperateVm(detailName) ? '仅归属成员或团队管理员可操作' : (detail.item.state !== 'shut off' ? '请先关机再调整配置' : '')"
                @click="openConfig"
              >调整 CPU / 内存</el-button>
            </template>
            <dl class="vm-kv">
              <div>
                <dt>vCPU</dt>
                <dd>{{ detail.item.vcpus || '—' }}</dd>
              </div>
              <div>
                <dt>最大内存</dt>
                <dd>{{ memText(detail.item.memoryKb) }}<small>已用 {{ memText(detail.memoryUsedKb) }}</small></dd>
              </div>
              <div>
                <dt>UUID</dt>
                <dd class="mono">{{ detail.item.uuid || '—' }}</dd>
              </div>
              <div>
                <dt>自动启动</dt>
                <dd>{{ detail.item.autostart ? '是' : '否' }}</dd>
              </div>
            </dl>
          </PanelCard>

          <PanelCard title="磁盘" :hint="`${detail.disks.length} 块`" flush>
            <el-table role="region" aria-label="磁盘列表" :data="detail.disks"
              :scrollbar-tabindex="0" style="width: 100%" empty-text="暂无磁盘">
              <el-table-column prop="target" label="盘符" width="90" />
              <el-table-column prop="device" label="设备" width="100" />
              <el-table-column prop="type" label="格式" width="100" />
              <el-table-column prop="source" label="镜像" min-width="220" show-overflow-tooltip><template #default="{ row }"><span class="mono">{{ row.source }}</span></template></el-table-column>
              <el-table-column label="操作" width="100" fixed="right">
                <template #default="{ row }">
                  <el-button
                    v-if="row.device === 'disk'"
                    link
                    type="primary"
                    :disabled="acting || !canOperateVm(detailName)"
                    @click="resizeDisk(row)"
                  >扩容</el-button>
                </template>
              </el-table-column>
            </el-table>
          </PanelCard>

          <PanelCard title="网卡" :hint="`${detail.nics.length} 块`" flush>
            <el-table role="region" aria-label="网卡列表" :data="detail.nics"
              :scrollbar-tabindex="0" style="width: 100%" empty-text="暂无网卡">
              <el-table-column prop="iface" label="接口" width="110" />
              <el-table-column prop="type" label="类型" width="110" />
              <el-table-column prop="source" label="来源" min-width="140" show-overflow-tooltip />
              <el-table-column prop="model" label="型号" width="110" />
              <el-table-column prop="mac" label="MAC" min-width="180" show-overflow-tooltip />
            </el-table>
          </PanelCard>

          <PanelCard title="快照" :hint="`${snapshots.length} 个`" flush>
            <template #actions>
              <el-button :disabled="acting || !canOperateVm(detailName)" @click="createSnap">新建快照</el-button>
            </template>
            <PanelState
              v-if="snapError"
              kind="error"
              title="读取快照失败"
              :message="snapError"
              @retry="reloadSnapshots"
            />
            <el-table
              v-else
              role="region"
              aria-label="快照列表"
              :data="snapshots"
              :scrollbar-tabindex="0"
              style="width: 100%"
              :empty-text="snapLoading ? '正在读取快照…' : '暂无快照'"
            >
              <el-table-column prop="name" label="名称" min-width="160" show-overflow-tooltip />
              <el-table-column prop="created" label="创建时间" min-width="200" show-overflow-tooltip />
              <el-table-column label="状态" width="120">
                <template #default="{ row }">
                  <PanelStatus :status="row.state" />
                </template>
              </el-table-column>
              <el-table-column label="操作" width="140" fixed="right">
                <template #default="{ row }">
                  <div class="row-acts">
                    <el-button link type="primary" :disabled="acting || !canOperateVm(detailName)" @click="revertSnap(row)">回滚</el-button>
                    <el-button link type="primary" :disabled="acting || !canOperateVm(detailName)" @click="removeSnap(row)">删除</el-button>
                  </div>
                </template>
              </el-table-column>
            </el-table>
          </PanelCard>
        </template>

        <PanelState
          v-else
          kind="empty"
          title="未能读取该虚拟机详情"
          message="请关闭窗口后重试，或刷新列表确认虚拟机是否仍存在。"
        />
      </div>
    </el-dialog>

    <!-- ==================== 创建虚拟机 ==================== -->
    <VmCreateDialog v-model="createOpen" :title="`创建虚拟机 · ${createHost?.name ?? ''}`" :busy="createBusy"
      :submit-disabled="writeBlocked || !!createQuotaWarning || isTeamReadonly" form-id="vm-create-form" width="min(680px, 94vw)">
      <form id="vm-create-form" class="vm-create-form" @submit.prevent="doCreate">
        <div class="vm-create-field">
          <label for="vm-create-name">名称</label>
          <el-input id="vm-create-name" v-model="createForm.name" :maxlength="64" :disabled="createBusy" />
        </div>
        <div v-if="hostTeamId != null && isTeamAdmin && assignableTeamMembers.length" class="vm-create-field">
          <label for="vm-create-owner">归属成员（团队分配）</label>
          <el-select id="vm-create-owner" v-model="createForm.ownerUserId" clearable :disabled="createBusy" placeholder="未分配（团队公共池）">
            <el-option v-for="m in assignableTeamMembers" :key="m.userId"
              :label="`${m.username}（已用 ${m.usedVms} 台${m.unlimited ? ' · 不限' : ` / 上限 ${m.maxVms} 台`}）`"
              :value="m.userId" />
          </el-select>
        </div>
        <div v-if="createQuotaWarning" class="vm-create-quota-warn">
          <span role="status">{{ createQuotaWarning }}</span>
          <el-button v-if="!isTeamAdmin && !isTeamReadonly" @click="quotaReqOpen = true">申请额度</el-button>
        </div>
        <el-checkbox v-model="useTemplate" :disabled="createBusy" @change="useTemplate && loadTemplates()">使用模板配置</el-checkbox>
        <div v-if="useTemplate" class="vm-create-field">
          <label for="vm-create-template">模板</label>
          <el-select id="vm-create-template" v-model="templateId" :loading="templatesLoading" :disabled="createBusy"
            placeholder="选择模板" @change="applyTemplate">
            <el-option v-for="template in templates" :key="template.id" :label="template.name" :value="template.id" />
          </el-select>
          <p v-if="templatesError" class="vm-create-error" role="alert">{{ templatesError }}</p>
        </div>

        <div class="vm-create-field">
          <div class="vm-field-title">
            <label for="vm-create-iso">镜像</label>
            <el-button link type="primary" :disabled="createBusy" @click="openIsoCreate">创建镜像</el-button>
          </div>
          <el-select id="vm-create-iso" v-model="createForm.isoPaths" multiple :multiple-limit="4" clearable
            :disabled="createBusy || loading" placeholder="选择安装镜像，可再挂载驱动 ISO">
            <el-option v-for="v in createIsoOptions" :key="v.path" :label="v.name" :value="v.path" />
          </el-select>
        </div>

        <div class="vm-create-field">
          <label for="vm-create-os">操作系统类型</label>
          <el-select id="vm-create-os" v-model="createForm.osType" :disabled="createBusy">
            <el-option label="Linux" value="linux" />
            <el-option label="Windows" value="windows" />
          </el-select>
        </div>
        <div class="vm-create-field">
          <label for="vm-create-bus">磁盘总线</label>
          <el-select id="vm-create-bus" v-model="createForm.diskBus" :disabled="createBusy">
            <el-option label="VirtIO" value="virtio" />
            <el-option label="SATA" value="sata" />
          </el-select>
        </div>

        <div class="vm-create-field">
          <div class="vm-field-title">
            <label for="vm-create-network">网络</label>
            <el-button link type="primary" :disabled="writeBlocked || createBusy || loading" @click="openResource('network')">创建网络</el-button>
          </div>
          <el-select id="vm-create-network" v-model="createForm.network" :disabled="createBusy || loading" placeholder="选择网络">
            <el-option v-for="n in resources?.networks" :key="n.name" :value="n.name"
              :label="n.dhcpStart && n.dhcpEnd ? `${n.name}（${n.dhcpStart} – ${n.dhcpEnd}）` : n.name" />
          </el-select>
        </div>

        <div class="vm-create-field">
          <div class="vm-field-title">
            <label for="vm-create-pool">存储池</label>
            <el-button link type="primary" :disabled="writeBlocked || createBusy || loading" @click="openResource('pool')">创建存储池</el-button>
          </div>
          <el-select id="vm-create-pool" v-model="createForm.pool" :disabled="createBusy || loading" placeholder="选择已启动的本地目录存储池">
            <el-option v-for="p in vmPools" :key="p.name" :label="p.name" :value="p.name" />
          </el-select>
        </div>

        <div class="vm-create-field vm-quantity">
          <label for="vm-create-cpu">CPU 核数（核）</label>
          <el-input-number id="vm-create-cpu" v-model="createForm.vcpus" :min="1" :max="64" :precision="0"
            :disabled="createBusy" controls-position="right" />
          <small v-if="overview?.hostCpuCount" class="vm-muted">宿主机 {{ overview.hostCpuCount }} 个逻辑核心</small>
        </div>
        <div class="vm-create-field vm-quantity">
          <label for="vm-create-memory">内存（{{ createForm.memoryUnit === 1 ? 'MiB' : 'GiB' }}）</label>
          <div class="vm-unit-row">
            <el-input-number id="vm-create-memory" v-model="createForm.memory" :min="128 / createForm.memoryUnit"
              :max="262144 / createForm.memoryUnit" :step="128 / createForm.memoryUnit" :disabled="createBusy" controls-position="right" />
            <el-select v-model="createForm.memoryUnit" aria-label="内存单位" :disabled="createBusy"
              @change="createForm.memory = $event === 1 ? createForm.memory * 1024 : createForm.memory / 1024">
              <el-option label="GiB" :value="1024" />
              <el-option label="MiB" :value="1" />
            </el-select>
          </div>
          <small v-if="overview?.hostAvailableMemoryKb != null" class="vm-muted">
            宿主机可用内存 {{ overview.hostAvailableMemoryKb ? memText(overview.hostAvailableMemoryKb) : '0 MiB' }}
          </small>
        </div>
        <div class="vm-create-field vm-quantity">
          <label for="vm-create-disk">磁盘容量（GiB）</label>
          <el-input-number id="vm-create-disk" v-model="createForm.diskGb" :min="1" :max="1024" :precision="0"
            :disabled="createBusy" controls-position="right" />
        </div>
        <div class="vm-create-checks">
          <el-checkbox v-model="createForm.start" :disabled="createBusy">创建后启动</el-checkbox>
          <el-checkbox v-model="createForm.autostart" :disabled="createBusy">开机自启</el-checkbox>
        </div>
        <div class="vm-create-field">
          <label for="vm-create-description">描述</label>
          <el-input id="vm-create-description" v-model="createForm.description" type="textarea" :rows="3" maxlength="500" :disabled="createBusy" />
        </div>
        <p v-if="createError || resourcesError" class="vm-create-error" role="alert">{{ createError || resourcesError }}</p>
      </form>
    </VmCreateDialog>

    <VmResourceDialog v-model="resourceOpen" :kind="resourceKind" :host-id="resourceHost" @created="onResourceCreated" />

    <!-- ==================== 镜像创建 / 编辑 ==================== -->
    <el-dialog
      v-model="isoOpen"
      class="vm-dialog"
      :title="isoEditing ? '编辑镜像' : '创建'"
      width="min(560px, 94vw)"
      append-to-body
      :close-on-click-modal="!isoSaving"
      :close-on-press-escape="!isoSaving"
      :before-close="onIsoDrawerClose"
      align-center
    >
      <div class="vm-form">
        <div class="vm-field">
          <label class="vm-label" for="vm-iso-name"><em aria-hidden="true">*</em> 名称</label>
          <el-input id="vm-iso-name" v-model="isoForm.name" placeholder="例如 debian-13-netinst" :disabled="isoSaving" />
        </div>
        <div class="vm-field">
          <label class="vm-label" for="vm-iso-type">类型</label>
          <el-select id="vm-iso-type" v-model="isoForm.type" clearable filterable allow-create placeholder="选择发行版" style="width: 100%" :disabled="isoSaving">
            <el-option v-for="t in ISO_TYPES" :key="t.value" :label="t.label" :value="t.value" />
          </el-select>
        </div>

        <!-- 来源只在创建时可选；编辑只改名称与描述，路径不动 -->
        <div v-if="!isoEditing" class="vm-field">
          <span class="vm-label">镜像来源</span>
          <el-radio-group v-model="isoForm.source" aria-label="镜像来源" :disabled="isoSaving" @change="onIsoSourceChange">
            <el-radio-button value="server">服务器选择</el-radio-button>
            <el-radio-button value="upload">本地上传</el-radio-button>
            <el-radio-button value="download">远程下载</el-radio-button>
          </el-radio-group>
        </div>

        <!-- 服务器选择 / 编辑：直接填目标机上的绝对路径 -->
        <template v-if="isoEditing || isoForm.source === 'server'">
          <div class="vm-field">
            <label class="vm-label" for="vm-iso-path"><em aria-hidden="true">*</em> 镜像路径</label>
            <el-input id="vm-iso-path" v-model="isoForm.path" placeholder="/var/lib/libvirt/images/debian-13.iso" :disabled="!!isoEditing || isoSaving" />
            <p class="vm-help">目标机上的绝对路径，必须以 .iso 结尾。</p>
          </div>
        </template>

        <!-- 本地上传：选文件后自动回填名称与目标路径 -->
        <template v-if="!isoEditing && isoForm.source === 'upload'">
          <div class="vm-field">
            <span class="vm-label"><em aria-hidden="true">*</em> ISO 文件</span>
            <div class="vm-file-control">
              <input ref="isoFileInput" type="file" accept=".iso" :disabled="isoSaving" hidden @change="onIsoFilePick" />
              <button type="button" class="sk-btn" aria-label="选择文件（ISO）" :disabled="isoSaving" @click="pickIsoFile">选择文件</button>
              <span class="vm-file-name" :title="isoFile?.name" aria-live="polite">{{ isoFile?.name || '未选择文件' }}</span>
            </div>
            <p class="vm-help">最大 10GB</p>
          </div>
          <div class="vm-field">
            <label class="vm-label" for="vm-iso-target"><em aria-hidden="true">*</em> 目标路径</label>
            <el-input id="vm-iso-target" v-model="isoForm.path" placeholder="/var/lib/libvirt/images/vm-iso/debian-13.iso" :disabled="isoSaving" />
            <p class="vm-help">目标机上的绝对路径，不能落在 /etc、/usr 等系统目录。</p>
          </div>
          <div v-if="isoSaving && isoStage" class="vm-upload">
            <span>{{ isoStage }}</span>
            <el-progress :percentage="isoProgress" :stroke-width="10" />
          </div>
        </template>

        <!-- 远程下载：由目标机自己拉到目标路径 -->
        <template v-if="!isoEditing && isoForm.source === 'download'">
          <div class="vm-field">
            <label class="vm-label" for="vm-iso-url"><em aria-hidden="true">*</em> 下载地址</label>
            <el-input id="vm-iso-url" v-model="isoForm.url" placeholder="https://example.com/debian-13.iso" :disabled="isoSaving" @input="onIsoUrlInput" />
            <p class="vm-help">只支持 http / https。下载在目标机上执行，由 curl 完成。</p>
          </div>
          <div class="vm-field">
            <label class="vm-label" for="vm-iso-target"><em aria-hidden="true">*</em> 目标路径</label>
            <el-input id="vm-iso-target" v-model="isoForm.path" placeholder="/var/lib/libvirt/images/vm-iso/debian-13.iso" :disabled="isoSaving" />
            <p class="vm-help">{{ isoSaving ? '正在目标机上下载，请勿关闭；完成后自动登记。' : '文件已存在时会拒绝，不会覆盖。' }}</p>
          </div>
        </template>

        <div class="vm-field">
          <label class="vm-label" for="vm-iso-description">描述</label>
          <el-input id="vm-iso-description" v-model="isoForm.description" type="textarea" :rows="3" placeholder="可选" :disabled="isoSaving" />
        </div>
      </div>
      <template #footer>
        <div class="vm-dialog-footer">
          <el-button :disabled="isoSaving" @click="isoOpen = false">取消</el-button>
          <el-button type="primary" :disabled="isoSaving" @click="saveIso">
            {{ isoSaving ? '处理中…' : '确认' }}
          </el-button>
        </div>
      </template>
    </el-dialog>

    <!-- ==================== 保存模板 ==================== -->
    <el-dialog v-model="tplOpen" class="vm-dialog" title="从虚拟机保存模板" width="min(560px, 94vw)" append-to-body align-center>
      <div class="vm-form">
        <div class="vm-field">
          <label class="vm-label" for="vm-template-source"><em aria-hidden="true">*</em> 虚拟机</label>
          <el-select id="vm-template-source" v-model="tplForm.vmName" style="width: 100%">
            <el-option v-for="v in items" :key="v.name" :label="v.name" :value="v.name" />
          </el-select>
        </div>
        <div class="vm-field">
          <label class="vm-label" for="vm-template-name"><em aria-hidden="true">*</em> 模板名</label>
          <el-input id="vm-template-name" v-model="tplForm.name" placeholder="例如：web-标准配置" />
        </div>
        <div class="vm-field">
          <label class="vm-label" for="vm-template-description">说明</label>
          <el-input id="vm-template-description" v-model="tplForm.description" placeholder="可选" />
        </div>
        <p class="vm-help">保存的是 domain XML 配置，不包含磁盘数据。</p>
      </div>
      <template #footer>
        <div class="vm-dialog-footer">
          <el-button @click="tplOpen = false">取消</el-button>
          <el-button type="primary" :disabled="tplSaving" @click="saveTpl">
            {{ tplSaving ? '保存中…' : '确认' }}
          </el-button>
        </div>
      </template>
    </el-dialog>

    <!-- ==================== 调整 CPU / 内存 ==================== -->
    <el-dialog v-model="cfgOpen" class="vm-dialog" title="调整 CPU / 内存" width="min(520px, 94vw)" append-to-body align-center>
      <div class="vm-form">
        <div class="vm-field">
          <label class="vm-label" for="vm-config-cpu">vCPU（核）</label>
          <el-input-number id="vm-config-cpu" v-model="cfgForm.vcpus" :min="1" :max="64" :precision="0" controls-position="right" style="width: 100%" />
        </div>
        <div class="vm-field">
          <label class="vm-label" for="vm-config-memory">内存（MiB）</label>
          <el-input-number id="vm-config-memory" v-model="cfgForm.memoryMb" :min="128" :max="262144" :precision="0" controls-position="right" style="width: 100%" />
        </div>
        <p class="vm-help">关机后可调整规格。保存的配置在下次开机时生效。</p>
      </div>
      <template #footer>
        <div class="vm-dialog-footer">
          <el-button @click="cfgOpen = false">取消</el-button>
          <el-button type="primary" :disabled="cfgSaving" @click="saveConfig">
            {{ cfgSaving ? '保存中…' : '确认' }}
          </el-button>
        </div>
      </template>
    </el-dialog>

    <!-- ==================== 依赖详情 ==================== -->
    <el-dialog v-model="depOpen" class="vm-dialog" title="依赖" width="min(520px, 94vw)" append-to-body align-center>
      <div class="vm-form">
        <el-alert
          v-if="overview"
          :title="overview.env.available ? '虚拟化环境正常' : '虚拟化环境不可用'"
          :type="overview.env.available ? 'success' : 'warning'"
          :closable="false"
          show-icon
        >
          <template #default>
            <div class="vm-dep-detail">
              <div><span>状态</span><strong>{{ overview.env.available ? '运行中' : '不可用' }}</strong></div>
              <div><span>libvirt</span><strong>{{ overview.env.version || '—' }}</strong></div>
              <div><span>服务</span><strong>{{ overview.env.service || '—' }}</strong></div>
              <div v-if="overview.env.message"><span>原因</span><strong>{{ overview.env.message }}</strong></div>
            </div>
          </template>
        </el-alert>
        <p class="vm-help">
          平台通过 SSH 调用目标机上的 virsh 读取虚拟机，不在宿主机上安装任何常驻进程。
          环境不可用时，先确认 libvirt 已安装且 libvirtd 正在运行。
        </p>
      </div>
    </el-dialog>

    <!-- 打开控制台后才加载 noVNC；失败可重试，不用刷新整页 -->
    <VmQuotaRequestDialog
      v-model="quotaReqOpen"
      :team-id="governanceTeamId"
      :current-quota="vmGovOverview?.myQuota ?? null"
      @submitted="loadGovernance"
    />

    <el-dialog v-model="quickAssignOpen" class="vm-dialog" :title="`分配虚拟机 · ${quickAssignVm?.name ?? ''}`" width="min(460px, 94vw)" align-center append-to-body>
      <div class="vm-form">
        <div class="vm-field">
          <label class="vm-label" for="vm-assign-owner">归属成员</label>
          <el-select id="vm-assign-owner" v-model="quickAssignOwnerId" clearable placeholder="未分配（团队公共池）" style="width: 100%">
            <el-option v-for="m in assignableTeamMembers" :key="m.userId"
              :label="`${m.username}（已用 ${m.usedVms} 台${m.unlimited ? ' · 不限' : ` / 上限 ${m.maxVms} 台`}）`"
              :value="m.userId" />
          </el-select>
          <p class="vm-help">清空表示收回至团队未分配池；归属成员可对该虚拟机执行开关机、VNC、快照与调配。</p>
        </div>
      </div>
      <template #footer>
        <div class="vm-dialog-footer">
          <el-button :disabled="quickAssignSaving" @click="quickAssignOpen = false">取消</el-button>
          <el-button type="primary" :loading="quickAssignSaving" @click="saveQuickAssign">保存分配</el-button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped src="./VirtualMachineView.css"></style>

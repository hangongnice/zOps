<script setup lang="ts">
import { firstBy } from '@/utils/rowIndex'
import TeamScopeTabs from '@/components/TeamScopeTabs.vue'
import { useResourceScope } from '@/composables/useResourceScope'
import '@/styles/pages/host.css'
import RIcon from '@/ridge/RIcon.vue'
import EmptyState from '@/components/EmptyState.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostManagementTabs from '@/components/panel/HostManagementTabs.vue'
import { toErrorText } from '@/api/http'
import { useDraftGuard } from '@/composables/useDraftGuard'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { readScheduleDraft, returnToSchedule } from '@/utils/scheduleDraft'
import { computed, nextTick, onBeforeUnmount, onDeactivated, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  testHost,
  type Host,
  type HostForm,
  type TestResult,
} from '@/api/host'
import { useHostStore } from '@/stores/host'
import { listHostGroups, type HostGroup } from '@/api/hostGroup'
import { resourceChat } from '@/utils/resourceChat'
import { getMe } from '@/api/user'
import { getMyTeams, getDefaultTeam, getTeamDetail, type Team, type TeamMember } from '@/api/team'
import { useResourceLocks } from '@/composables/useResourceLock'
import { useEdition } from '@/composables/useEdition'
import ResourceLockBadge from '@/components/ResourceLockBadge.vue'
import HostFingerprintDialog from '@/components/HostFingerprintDialog.vue'
import HostAuthFields from '@/components/HostAuthFields.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import NavIcon from '@/components/NavIcon.vue'

import Fleet from '@/ridge/Fleet.vue'
import { getMonitorSummary, type HostSummary } from '@/api/monitor'
const props=defineProps<{ridge?:boolean}>()
const router = useRouter()
const metricsRows=ref<HostSummary[]>([])
const metricError=ref('')
const metricReady=ref(false)
const showTable=ref(!!props.ridge && !router.currentRoute?.value?.query?.action)
let meterRequest=0, pollId:number|undefined
async function readMetrics(){
  if(!props.ridge||!showTable.value||document.hidden)return
  const v=++meterRequest
  try{
    const r=await getMonitorSummary()
    if(v!==meterRequest)return
    if(r.code!==0)throw new Error(r.message)
    metricsRows.value=r.data.hosts
    metricError.value=''
  }catch(e){if(v===meterRequest){metricError.value=toErrorText(e,'读取监控失败');metricsRows.value=[]}}
  finally{if(v===meterRequest)metricReady.value=true}
}
function canEditInTable(id:number){
  const host = hostIndex.value.get(id)
  return !!host && host.canManage !== false && canManage(host)
}
function editInTable(id:number) {
  const host=hostIndex.value.get(id)
  if (!host || !canEditInTable(id) || dialogVisible.value || submitting.value) return
  openEdit(host)
}
function useInTable(id:number){const host=hostIndex.value.get(id);return !!host&&canUse(host)}
watch(showTable,()=>{void readMetrics()})
onMounted(()=>{if(props.ridge)pollId=window.setInterval(()=>{if(router.currentRoute.value.name==='hosts')void readMetrics()},30000)})
onBeforeUnmount(()=>{meterRequest++;clearInterval(pollId)})
const { activeTeamId } = useActiveTeam()
const scheduleDraftId = ref<string | null>(null)
const contextLoaded = ref(false)
const testButton = ref<HTMLButtonElement | null>(null)
const hostStore = useHostStore()
const { personal } = useEdition()
let alive = true

// 与侧栏共用同一份主机列表
const { scope, scopeKey, within, selectScope } = useResourceScope()
const hosts = computed(() => hostStore.hosts.filter(within))
const hostIndex = computed(() => firstBy(hosts.value, h => h.id))
const ownerLabels = computed(() => new Map(hosts.value.map(h => [h.id,
  (h.teamId == null ? '个人' : teamName(h.teamId)) + ' · ' + (h.owner || '未指定负责人')])))
function ownerLabel(id: number) { return ownerLabels.value.get(id) || '归属待确认' }
const scopedMetrics = computed(() => scope.value === 'all' ? metricsRows.value : metricsRows.value.filter(h => hostIndex.value.has(h.hostId)))
const scopedGroups = computed(() => scope.value === 'all' ? groups.value :
  groups.value.filter(g => g.hostIds.length && g.hostIds.every(id => hostIndex.value.has(id))))
watch(hosts,()=>{void readMetrics()},{immediate:true})
const loading = computed(() => hostStore.loading)

const keyword = ref('')
const envFilter = ref('')
const groupFilter = ref<number | null>(null)
const groups = ref<HostGroup[]>([])
const groupError = ref('')
let groupRequest = 0
const selectedGroup = computed(() => scopedGroups.value.find(g => g.id === groupFilter.value))
const envOptions = computed(() => Array.from(new Set(hosts.value.flatMap(h => h.env ? [h.env] : []))).sort())
const stateOptions = [{key:'', label:'全部'}, {key:'online', label:'在线'}, {key:'offline', label:'离线'}, {key:'unknown', label:'未探测'}] as const
const stateFilter = ref<typeof stateOptions[number]['key']>('')
function hostState(h: Host) {
  if (!h.hostKeyFp) return 'unknown'
  return h.status === 'online' || h.status === 'offline' ? h.status : 'unknown'
}
const groupMembers = computed(() => groupFilter.value == null ? null : new Set(selectedGroup.value?.hostIds ?? []))
const inScope = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const members = groupMembers.value
  return hosts.value.filter(h =>
    (!members || members.has(h.id)) && (!envFilter.value || h.env === envFilter.value) &&
    (!kw || [h.name, h.host, h.note, h.osDesc, h.username, h.env, h.room, h.owner, h.tags]
      .some(v => v?.toLowerCase().includes(kw))))
})
const counts = computed(() => {
  const result = {'': inScope.value.length, online:0, offline:0, unknown:0}
  for (const h of inScope.value) result[hostState(h)]++
  return result
})
const filteredHosts = computed(() => inScope.value.filter(h => !stateFilter.value || hostState(h) === stateFilter.value))
const directory = ref<HTMLElement | null>(null)
const virtualHosts = computed(() => filteredHosts.value.length > 60)
const hostScrollTop = ref(0)
const hostViewport = ref(480)
const hostRowHeight = ref(64)
const hostWindowStart = computed(() => virtualHosts.value ? Math.max(0, Math.floor(hostScrollTop.value / hostRowHeight.value) - 4) : 0)
const hostWindowEnd = computed(() => virtualHosts.value ? Math.min(filteredHosts.value.length, hostWindowStart.value + Math.ceil(hostViewport.value / hostRowHeight.value) + 8) : filteredHosts.value.length)
const visibleHosts = computed(() => virtualHosts.value ? filteredHosts.value.slice(hostWindowStart.value, hostWindowEnd.value) : filteredHosts.value)
let hostScrollFrame: number | null = null
function onHostScroll() {
  if (!virtualHosts.value || hostScrollFrame !== null) return
  const update = () => {
    hostScrollFrame = null
    hostScrollTop.value = directory.value?.scrollTop ?? 0
  }
  if (typeof requestAnimationFrame === 'function') hostScrollFrame = requestAnimationFrame(update)
  else update()
}
watch([keyword, envFilter, stateFilter, groupFilter, scopeKey], () => {
  hostScrollTop.value = 0
  if (directory.value) directory.value.scrollTop = 0
}, { flush: 'sync' })
// 刷新前后用首个可见主机定位，保留行内滚动偏移。
watch(filteredHosts, async (rows, previous) => {
  const el = directory.value
  if (!el?.scrollTop || !rows.length) return
  const top = el.scrollTop
  const height = el.querySelector<HTMLElement>('.directory-entry')?.offsetHeight || hostRowHeight.value
  const index = Math.floor(top / height)
  const anchor = previous[index]?.id
  if (rows[index]?.id === anchor) return
  const next = rows.findIndex(row => row.id === anchor)
  const target = next < 0 ? Math.min(index, rows.length - 1) : next
  await nextTick()
  if (directory.value !== el || filteredHosts.value !== rows) return
  el.scrollTop = target * height + top % height
  hostScrollTop.value = el.scrollTop
})
watch([directory, virtualHosts], ([el, enabled], _, onCleanup) => {
  if (!el || !enabled) return
  const workspace = el.closest('.host-workspace') as HTMLElement
  const measure = () => {
    hostViewport.value = el.clientHeight || 480
    hostRowHeight.value = Number.parseFloat(getComputedStyle(el).getPropertyValue('--host-row-height')) || 64
    hostScrollTop.value = el.scrollTop
  }
  measure()
  if (typeof ResizeObserver !== 'undefined') {
    const observer = new ResizeObserver(measure)
    observer.observe(workspace)
    observer.observe(el)
    onCleanup(() => observer.disconnect())
  }
}, { flush: 'post' })
async function onHostKeydown(event: KeyboardEvent, host: Host) {
  if (!virtualHosts.value) return
  const offset = visibleHosts.value.indexOf(host)
  if (offset < 0) return
  const index = hostWindowStart.value + offset
  let target: number
  if (event.key === 'ArrowDown') target = Math.min(index + 1, filteredHosts.value.length - 1)
  else if (event.key === 'ArrowUp') target = Math.max(index - 1, 0)
  else if (event.key === 'Home') target = 0
  else if (event.key === 'End') target = filteredHosts.value.length - 1
  else if (event.key === 'Tab' && !event.shiftKey && index === hostWindowEnd.value - 1 && index < filteredHosts.value.length - 1) target = index + 1
  else if (event.key === 'Tab' && event.shiftKey && index === hostWindowStart.value && index > 0) target = index - 1
  else return
  event.preventDefault()
  const el = directory.value
  if (!el) return
  if (target < hostWindowStart.value || target >= hostWindowEnd.value) {
    el.scrollTop = target * hostRowHeight.value
    hostScrollTop.value = el.scrollTop
  }
  await nextTick()
  const row = filteredHosts.value[target]
  if (row) el.querySelector<HTMLButtonElement>(`[data-host-id="${row.id}"]`)?.focus()
}
const selectedId = ref<number | null>(null)
const selected = computed(() => filteredHosts.value.find(h => h.id === selectedId.value) ?? filteredHosts.value[0] ?? null)
function clearFilters() {
  keyword.value = ''
  envFilter.value = ''
  groupFilter.value = null
  stateFilter.value = ''
}
function statusLabel(h: Host) {
  if (!h.hostKeyFp) return '待确认指纹'
  return stateOptions.find(s => s.key === hostState(h))!.label
}
function formatLocalTime(iso?: string | null): string {
  if (!iso) return '尚无记录'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso.replace('T', ' ').slice(0, 19)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}
const completeGroup = computed(() => {
  const ids = groupMembers.value
  return !!ids?.size && !groupError.value && selectedGroup.value?.hostIds.length === filteredHosts.value.length &&
    filteredHosts.value.every(h => ids.has(h.id) && canUse(h))
})
function diagnoseHost(h: Host) {
  if (!canUse(h) || selected.value?.id !== h.id) return
  const observation = h.lastCheckAt ? '上次探测于 ' + h.lastCheckAt + '。' : ''
  const prompt = '请只读排查主机「' + h.name + '」的连通性和资源使用情况。当前登记状态为' + statusLabel(h) + '。' + observation + '请区分已验证的异常与尚待核实的项目。'
  return router.push(resourceChat({hostId:h.id}, prompt))
}
function diagnoseGroup() {
  const g = selectedGroup.value
  if (!g || !completeGroup.value) return
  const scope = filteredHosts.value.map(h => h.name).join('、')
  return router.push(resourceChat({groupId:g.id, hostIds:[...g.hostIds]},
    '请对资源组「' + g.name + '」的 ' + g.hostIds.length + ' 台主机执行只读联查。主机：' + scope + '。请逐台汇总连通性、资源使用及失败原因。'))
}
async function loadGroups() {
  const generation = ++groupRequest
  try {
    const response = await listHostGroups()
    if (!alive || generation !== groupRequest) return
    if (response.code !== 0) throw new Error(response.message || '资源组读取失败')
    groups.value = response.data ?? []
    groupError.value = ''
  } catch (e) {
    if (!alive || generation !== groupRequest) return
    groupError.value = toErrorText(e, '资源组读取失败')
    groups.value = []
  }
}
// 企业版：资源占用状态（谁正在诊断这台主机），每 20 秒刷新一次
const { locks, getLockInfo } = useResourceLocks('HOST', () => personal.value ? [] : hosts.value.map(h => h.id))
const testingId = ref<number | null>(null)
// 首次确认主机指纹的对话框（没有指纹时 openSession 会拒绝发送密码）
const fingerprintOpen = ref(false)
const fingerprintHost = ref<Host | null>(null)

function openFingerprint(h: Host) {
  if (h.canManage === false || !canManage(h)) {
    ElMessage.warning('请联系主机管理员确认 SSH 指纹')
    return
  }
  fingerprintHost.value = h
  fingerprintOpen.value = true
}

function setFingerprintOpen(open: boolean) {
  fingerprintOpen.value = open
  if (!open && scheduleDraftId.value && router.currentRoute.value.name === 'hosts') {
    void finishScheduleReturn(fingerprintHost.value?.id)
  }
}

function confirmInTable(id: number) {
  const h = hostIndex.value.get(id)
  if (h && canEditInTable(id)) openFingerprint(h)
}
// 当前登录人：用于按「谁添加的谁才能改」隐藏编辑/删除按钮（后端仍是硬校验）
const myUsername = ref('')

// 团队版：我加入的团队；只读团队不能往里共享主机
const teams = ref<Team[]>([])
const teamIndex = computed(() => firstBy(teams.value, t => t.id))
/** 设置里的默认团队：仅作为新增主机的预选值。 */
const defaultTeamId = ref<number | null>(null)
const shareableTeams = computed(() => teams.value.filter(t => t.myRole === 'ADMIN' || t.myRole === 'OPERATOR'))
/** 我是管理员的团队，可以管理这些团队的共享主机。 */
const adminTeamIds = computed(
  () => new Set(teams.value.filter((t) => t.myRole === 'ADMIN').map((t) => t.id))
)

function teamName(id: number | null): string {
  if (id == null) return ''
  return teamIndex.value.get(id)?.name || `团队 #${id}`
}

const dialogVisible = ref(false)
const editingId = ref<number | null>(null)
const editingHost = ref<Host>()
const submitting = ref(false)
/** 表单实例与规则：required 星号必须配真校验，否则「点了才知道错」。 */
const formRef = ref()
const formRules = {
  name: [{ required: true, message: '请填写名称', trigger: 'blur' }],
  host: [{ required: true, message: '请填写 IP 或域名', trigger: 'blur' }],
  username: [{ required: true, message: '请填写用户名', trigger: 'blur' }],
}

const form = reactive<HostForm>({
  name: '',
  host: '',
  port: 22,
  username: '',
  password: '', authType: 'PASSWORD', privateKey: '', passphrase: '', clearPassphrase: false,
  hostKeyFp: '',
  note: '',
  env: '',
  room: '',
  tags: '',
  owner: '',
  specCpu: null,
  specMemMb: null,
  specDiskGb: null,
  expireAt: '',
  teamId: null,
})
function clearCredentials() {
  Object.assign(form, { password: '', privateKey: '', passphrase: '', clearPassphrase: false })
}
watch(() => form.authType, clearCredentials, { flush: 'sync' })
const { dirty: formDirty, markSaved } = useDraftGuard({ host: () => ({ ...form }) }, () => dialogVisible.value)

const lastTest = ref<TestResult | null>(null)
let testRequest = 0
watch(() => selected.value?.id, () => {
  testRequest++
  lastTest.value = null
  testingId.value = null
}, {flush: 'sync'})

async function load() {
  try {
    await hostStore.reload()
  } catch {
    // 读取错误由列表内状态展示，可单独重试。
  }
}

function openCreate() {
  editingId.value = null
  editingHost.value = undefined
  Object.assign(form, {
    name: '',
    host: '',
    port: 22,
    username: '',
    password: '', authType: 'PASSWORD', privateKey: '', passphrase: '', clearPassphrase: false,
    hostKeyFp: '',
    note: '',
    env: '',
    room: '',
    tags: '',
    owner: '',
    specCpu: null,
    specMemMb: null,
    specDiskGb: null,
    expireAt: '',
    teamId:
      scope.value === 'private' ? null :
      scope.value === 'team' ? (shareableTeams.value.some(t => t.id === activeTeamId.value) ? activeTeamId.value : null) :
      defaultTeamId.value != null &&
      shareableTeams.value.some((t) => t.id === defaultTeamId.value)
        ? defaultTeamId.value
        : null,
  })
  lastTest.value = null
  markSaved('host')
  dialogVisible.value = true
}

function openEdit(h: Host) {
  editingId.value = h.id
  editingHost.value = h
  Object.assign(form, {
    name: h.name,
    host: h.host,
    port: h.port,
    username: h.username,
    password: '', authType: h.authType ?? 'PASSWORD', privateKey: '', passphrase: '', clearPassphrase: false,
    hostKeyFp: h.hostKeyFp || '',
    note: h.note === null ? '' : h.note,
    env: h.env || '',
    room: h.room || '',
    tags: h.tags || '',
    owner: h.owner || '',
    specCpu: h.specCpu,
    specMemMb: h.specMemMb,
    specDiskGb: h.specDiskGb,
    expireAt: h.expireAt || '',
    teamId: h.teamId ?? null,
  })
  lastTest.value = null
  markSaved('host')
  dialogVisible.value = true
}

async function closeEditor(done?: () => void) {
  if (submitting.value) return
  if (formDirty.value) {
    try {
      await ElMessageBox.confirm('当前主机信息尚未保存，关闭后将丢失。', '未保存的修改', {
        type: 'warning', confirmButtonText: '放弃修改', cancelButtonText: '继续编辑',
      })
    } catch { return }
  }
  clearCredentials()
  if (done) done()
  else dialogVisible.value = false
  markSaved('host')
  await finishScheduleReturn()
}

async function finishScheduleReturn(hostId?: number) {
  const id = scheduleDraftId.value
  scheduleDraftId.value = null
  if (!id || !returnToSchedule(id, hostId)) return
  await router.replace({ name: 'schedules', query: { draft: id } })
}

function pendingScheduleEntry() {
  const route = router.currentRoute?.value
  if (route?.name !== 'hosts' || route.query.action !== 'add' || typeof route.query.draft !== 'string') return null
  const d = readScheduleDraft(route.query.draft)
  return d?.stage === 'host' ? d.id : null
}

async function cancelPendingEntry() {
  scheduleDraftId.value = pendingScheduleEntry()
  await finishScheduleReturn()
}

async function applyEntryAction() {
  const route = router.currentRoute?.value
  if (route?.name !== 'hosts' || !contextLoaded.value || loading.value || hostStore.loadError || dialogVisible.value || fingerprintOpen.value) return
  const { action, draft, ...query } = route.query
  if (action !== 'add' && action !== 'test') return
  if(action==='test')showTable.value=false
  if (draft !== undefined) {
    const d = readScheduleDraft(draft)
    if (action === 'add' && d?.stage === 'host') {
      scheduleDraftId.value = d.id
      if (!personal.value && activeTeamId.value && !shareableTeams.value.some(t => t.id === activeTeamId.value)) {
        ElMessage.warning('当前团队没有添加主机的权限，请联系团队管理员。')
        await finishScheduleReturn()
        return
      }
      openCreate()
      if (!personal.value && activeTeamId.value) {
        form.teamId = activeTeamId.value
        markSaved('host')
      }
      return
    }
  } else if (action === 'add') {
    // 从团队引导进入时，不能在组别失效或权限读取失败后静默创建个人主机。
    if (scope.value === 'team' && !shareableTeams.value.some(t => t.id === activeTeamId.value)) {
      ElMessage.warning('未确认当前团队的添加权限，请核对所属团队和角色后重试。')
    } else {
      openCreate()
    }
  } else {
    clearFilters()
    const h = (selected.value && canUse(selected.value)) ? selected.value : hosts.value.find(canUse)
    if (h) {
      selectedId.value = h.id
      await nextTick()
      testButton.value?.focus()
    } else {
      ElMessage.warning(hosts.value.length ? '当前账号没有可测试的主机，请联系团队管理员。' : '请先添加主机，再测试连通。')
    }
  }
  await router.replace({ name: 'hosts', query })
}

onDeactivated(() => {
  scheduleDraftId.value = null
  fingerprintOpen.value = false
  clearCredentials()
  dialogVisible.value = false
  markSaved('host')
})

watch([contextLoaded, loading, () => router.currentRoute?.value.fullPath], () => { void applyEntryAction() })
watch(activeTeamId, () => {
  if (scheduleDraftId.value && !readScheduleDraft(scheduleDraftId.value)) {
    scheduleDraftId.value = null
    clearCredentials()
    markSaved('host')
    dialogVisible.value = false
  }
})

async function submit() {
  if (submitting.value) return
  if (scheduleDraftId.value && readScheduleDraft(scheduleDraftId.value)?.stage !== 'host') {
    ElMessage.warning('账号或团队已切换，请重新打开主机表单。')
    return
  }
  submitting.value = true
  try {
    try {
      await formRef.value?.validate()
    } catch {
      return
    }
    const payload: HostForm = { ...form }

    for (const field of ['password', 'privateKey', 'passphrase'] as const) {
      if (!payload[field]) delete payload[field]
    }
    if (!payload.clearPassphrase) delete payload.clearPassphrase
    // 空字符串会被后端当成日期解析，直接不传（表示"不设到期日"）
    if (!payload.expireAt) {
      delete payload.expireAt
    }
    const resp =
      editingId.value === null ? await hostStore.create(payload) : await hostStore.update(editingId.value, payload)
    if (!alive) return
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    if (resp.refreshFailed) ElMessage.warning('已保存，但主机列表刷新失败，请重试刷新')
    else ElMessage.success(editingId.value === null ? '已添加主机' : '已保存')
    dialogVisible.value = false
    clearCredentials()
    markSaved('host')
    if (resp.data?.id && !resp.data.hostKeyFp) {
      openFingerprint(resp.data)
      if (fingerprintOpen.value) return
    }
    if (scheduleDraftId.value && router.currentRoute?.value.name === 'hosts') {
      const newId = resp.data?.id
      if (!Number.isSafeInteger(newId) || newId <= 0) {
        ElMessage.warning('主机已保存，请返回草稿选择目标主机。')
        await finishScheduleReturn()
      } else await finishScheduleReturn(newId)
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    submitting.value = false
  }
}

async function onTest(h: Host) {
  if (!canUse(h) || selected.value?.id !== h.id || testingId.value === h.id) return
  if (!h.hostKeyFp) return openFingerprint(h)
  const version = ++testRequest
  testingId.value = h.id
  lastTest.value = null
  try {
    const resp = await testHost(h.id)
    if (!alive || version !== testRequest) return
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    lastTest.value = resp.data
    if (resp.data.connected) {
      ElMessage.success(`连接成功（${resp.data.durationMs}ms）`)
      await load()
    } else {
      ElMessage.warning(h.name + ' 连接失败')
      // 失败也刷新：后端会把这次失败写回主机状态与原因，
      // 列表上的「离线」和鼠标悬停的原因才和下面的详情一致。
      await load()
    }
  } catch (e) {
    if (alive && version === testRequest) ElMessage.error(toErrorText(e, h.name + ' 测试失败'))
  } finally {
    if (version === testRequest) testingId.value = null
  }
}

async function onDelete(h: Host) {
  try {
    await ElMessageBox.confirm(
      `确定删除主机「${h.name}」（${h.host}:${h.port}）吗？\n历史命令审计记录会保留。`,
      '删除主机',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    const resp = await hostStore.remove(h.id)
    if (!alive) return
    if (resp.code !== 0) ElMessage.error(resp.message)
    else if (resp.refreshFailed) ElMessage.warning('已删除，但主机列表刷新失败，请重试刷新')
    else ElMessage.success('已删除')
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  }
}

function canManage(h: Host): boolean {
  if (!personal.value && h.teamId != null) return adminTeamIds.value.has(h.teamId)
  return !!h.createdBy && h.createdBy === myUsername.value
}

/** 当前用户在该主机所属团队中的角色；个人主机返回 null。 */
function teamRoleOf(h: Host): 'ADMIN' | 'OPERATOR' | 'READONLY' | null {
  if (h.teamId == null) return null
  return teamIndex.value.get(h.teamId)?.myRole ?? null
}

/** 是否可以使用主机（执行命令、测试连通、文件管理）。只读成员只能看详情。 */
function canUse(h: Host): boolean {
  if (personal.value) return true
  if (h.teamId == null) return !!h.createdBy && h.createdBy === myUsername.value
  const role = teamRoleOf(h)
  return role === 'ADMIN' || role === 'OPERATOR'
}

function goDetail(h: Host) {
  router.push({ name: 'host-detail', params: { id: String(h.id) } })
}

/** 到期提醒：只剩 30 天内才显示，已过期单独标红。 */
function expireHint(d: string | null): string {
  if (!d) return ''
  const left = Math.ceil((new Date(`${d}T00:00:00`).getTime() - Date.now()) / 86400000)
  if (left < 0) return '已过期'
  if (left <= 30) return `${left} 天后到期`
  return ''
}

function goExec(h: Host) {
  router.push({ name: 'host-exec', query: { id: String(h.id) } })
}

onMounted(async () => {
  load()
  void loadGroups()
  try {
    const me = await getMe()
    if (!alive) return
    if (me.code === 0) {
      myUsername.value = me.data.username
    }
  } catch {
    /* 拿不到身份就都按普通用户处理 */
  }
  if (!alive) return
  if (!personal.value) {
    try {
      const [t, d] = await Promise.all([getMyTeams(), getDefaultTeam()])
      if (!alive) return
      if (t.code === 0) teams.value = t.data || []
      if (d.code === 0) defaultTeamId.value = d.data.teamId
    } catch {
      /* 团队功能不可用时按个人主机处理 */
    }
  }
  contextLoaded.value = true
})
onBeforeUnmount(() => {
  alive = false
  clearCredentials()
  if (hostScrollFrame !== null && typeof cancelAnimationFrame === 'function') cancelAnimationFrame(hostScrollFrame)
})
const ownerOptions = ref<TeamMember[]>([])
watch(() => dialogVisible.value && !personal.value ? form.teamId : null, async (team, _, onCleanup) => {
  ownerOptions.value = []
  if (!team || !shareableTeams.value.some(t => t.id === team)) return
  let active = true
  onCleanup(() => { active = false })
  try {
    const response = await getTeamDetail(team)
    if (active && response.code === 0) ownerOptions.value = response.data.members
  } catch { /* 负责人仍可手动填写 */ }
})
watch(scopeKey, () => {
  groupFilter.value = null
  selectedId.value = null
  if (dialogVisible.value) {
    dialogVisible.value = false
    clearCredentials()
  }
}, { flush: 'sync' })
</script>

<template>
  <div class="sk-page host-workspace" :data-host-view="showTable ? 'monitor' : 'assets'">
    <ResourceHeading title="主机管理">
      <template #actions>
        <div v-if="props.ridge" class="host-views" role="group" aria-label="主机视图">
          <button type="button" :aria-pressed="showTable" @click="showTable=true"><RIcon name="activity" :size="16"/>监控列表</button>
          <button type="button" :aria-pressed="!showTable" :data-guide-action="showTable && hosts.length ? 'assets' : undefined" @click="showTable=false"><RIcon name="server" :size="16"/>资产管理</button>
        </div>
        <RouterLink class="sk-btn wall-link" title="主机监控大屏" aria-label="主机监控大屏" :to="{ name: 'monitor-wall' }"><RIcon name="monitor" :size="16"/><span>主机监控大屏</span></RouterLink>
        <button type="button" class="sk-btn host-reload" title="刷新" aria-label="刷新" :disabled="loading" @click="load(); loadGroups()"><RIcon name="refresh-cw" :size="16"/></button>
        <button v-if="!props.ridge || hosts.length || hostStore.loadError" type="button" class="sk-btn sk-btn-primary" :disabled="loading || !!hostStore.loadError" data-guide-action="add" @click="openCreate"><RIcon name="plus" :size="16"/>添加主机</button>
      </template>
      <template #tabs>
        <div class="host-context">
          <HostManagementTabs />
          <TeamScopeTabs :scope="scope" :count="hosts.length" @change="selectScope"/>
          <select v-if="!personal" class="compact-scope" aria-label="按资源归属筛选" :value="scope"
            @change="selectScope(($event.target as HTMLSelectElement).value as typeof scope)">
            <option value="all">全部可见</option>
            <option value="team" :disabled="activeTeamId == null">{{ activeTeamId == null ? '请先选择团队' : '当前团队' }}</option>
            <option value="private">个人资源</option>
          </select>
        </div>
      </template>
    </ResourceHeading>
    <p v-if="scope==='team'" class="scope-hint">负责人用于分工，操作权限由团队角色决定</p>
    <p v-if="groupError" class="group-error" role="alert">{{ groupError }} <button type="button" class="link-btn" @click="loadGroups">重试资源组</button></p>
    <template v-if="showTable && !hostStore.loadError">
      <p v-if="metricError" class="rz-warning" role="alert">{{metricError}} <button class="rz-link" @click="readMetrics">重试</button></p>
      <p v-else-if="!metricReady || (loading && !hosts.length)" class="host-notice" role="status">正在加载监控数据…</p>
      <Fleet v-else :key="scopeKey" :rows="scopedMetrics" :ownership="personal ? undefined : ownerLabel" :assets="hosts" :groups="scopedGroups" :can-use="useInTable" :can-edit="canEditInTable" @fingerprint="confirmInTable" @edit="editInTable" @create="openCreate"/>
    </template>
    <p v-else-if="hostStore.loadError" class="host-notice" role="alert">
      {{ hostStore.loadError }} <button type="button" class="link-btn" @click="load">重试</button>
      <button v-if="pendingScheduleEntry()" type="button" class="link-btn" @click="cancelPendingEntry">返回巡检草稿</button>
    </p>
    <p v-else-if="loading && !hosts.length" class="host-notice" role="status">正在读取主机清单…</p>
    <section v-else-if="!hosts.length" class="host-empty panel">
      <EmptyState title="暂无可管理的主机" sub="添加 Linux 主机后，可管理连接信息和身份凭据。"><button type="button" class="sk-btn sk-btn-primary" data-guide-action="add" @click="openCreate"><RIcon name="plus" :size="16"/>添加主机</button></EmptyState>
    </section>
    <template v-else>
      <div class="asset-workspace">
        <!-- 主机目录 -->
        <section class="inventory-list panel" aria-label="主机目录">
          <div class="inventory-bar" aria-label="主机筛选">
            <div class="inventory-bar-left">
              <div class="filter-states" role="group" aria-label="按连接状态筛选">
                <button v-for="item in stateOptions" :key="item.key" type="button" :aria-pressed="stateFilter === item.key" @click="stateFilter = item.key">
                  <i v-if="item.key" :class="item.key" aria-hidden="true"></i>{{ item.label }} <b>{{ counts[item.key] }}</b>
                </button>
              </div>
              <button v-if="completeGroup" type="button" class="sk-btn sk-btn-sm sk-btn-ai group-action" aria-label="AI 联查此组" @click="diagnoseGroup">AI 联查此组</button>
            </div>
            <div class="filter-tools">
              <input v-model="keyword" type="search" aria-label="搜索主机" placeholder="名称、地址、负责人或标签" title="按名称、地址、负责人或标签搜索" />
              <select v-if="envOptions.length || envFilter" v-model="envFilter" aria-label="筛选环境">
                <option value="">全部环境</option><option v-for="env in envOptions" :key="env" :value="env">{{ env }}</option>
                <option v-if="envFilter && !envOptions.includes(envFilter)" :value="envFilter">{{ envFilter }}</option>
              </select>
              <select v-if="scopedGroups.length || groupFilter != null" v-model="groupFilter" aria-label="筛选资源组">
                <option :value="null">全部资源组</option><option v-for="g in scopedGroups" :key="g.id" :value="g.id">{{ g.name }}</option>
                <option v-if="groupFilter != null && !selectedGroup" :value="groupFilter">原资源组不可用</option>
              </select>
            </div>
            <div v-if="selected && (keyword.trim() || envFilter || stateFilter || groupFilter !== null)" class="asset-match">
              <span role="status">匹配 {{ filteredHosts.length }} / {{ hosts.length }} 台</span>
              <button type="button" class="link-btn" @click="clearFilters">清除筛选</button>
            </div>
          </div>

          <template v-if="selected">
            <div class="dir-head" aria-hidden="true">
              <div class="dir-fields"><span>主机 / SSH 地址</span><span>连接状态</span></div>
              <span>操作</span>
            </div>
            <div ref="directory" class="directory" :class="{ 'is-virtual': virtualHosts }"
              role="group" aria-label="选择主机" @scroll.passive="onHostScroll">
              <div v-if="virtualHosts" aria-hidden="true" :style="{ height: `${hostWindowStart * hostRowHeight}px` }" />
              <div v-for="h in visibleHosts" :key="h.id" class="directory-entry">
                <button type="button" class="machine-row"
                  :data-host-id="h.id" :aria-pressed="selected.id === h.id" @click="selectedId = h.id" @keydown="onHostKeydown($event, h)">
                  <span class="machine-primary">
                    <span class="machine-ico" aria-hidden="true"><NavIcon name="host" :size="15" /></span>
                    <strong class="machine-name" :title="h.name">{{ h.name }}</strong>
                    <span v-if="h.env" class="environment" :title="h.env">{{ h.env }}</span>
                  </span>
                  <code class="machine-addr" :title="h.username + '@' + h.host + ':' + h.port"><span>{{ h.username }}@{{ h.host }}</span><span>:{{ h.port }}</span></code>
                  <span class="machine-state"><i :class="hostState(h)" aria-hidden="true"></i>{{ statusLabel(h) }}</span>
                </button>
                <div class="row-shortcuts">
                  <template v-if="canUse(h)">
                    <RouterLink class="link-btn row-act" :aria-label="h.name + ' 终端'" :to="{ name: 'terminal', query: { host: String(h.id) } }">终端</RouterLink>
                    <button type="button" class="link-btn link-btn-ai row-act is-ai" :aria-label="h.name + ' AI 诊断'" title="AI 诊断" @click="selectedId = h.id; diagnoseHost(h)">AI<span> 诊断</span></button>
                  </template>
                  <button v-else type="button" class="link-btn row-act" :aria-label="h.name + ' 查看详情'" @click="goDetail(h)">详情</button>
                </div>
              </div>
              <div v-if="virtualHosts" aria-hidden="true" :style="{ height: `${(filteredHosts.length - hostWindowEnd) * hostRowHeight}px` }" />
            </div>
          </template>
          <div v-else class="host-empty-inline">
            <h2>无匹配的主机</h2>
            <button type="button" class="sk-btn" @click="clearFilters">清除筛选</button>
          </div>
        </section>

        <!-- 选中主机详情 -->
        <section v-if="selected" class="asset-detail panel" aria-label="选中主机">
          <header class="asset-head">
            <div class="asset-title-row">
              <h2><RouterLink class="host-detail-link" :to="{ name:'host-detail', params:{id:String(selected.id)} }" :title="'查看详情 · ' + selected.name">{{ selected.name }}</RouterLink></h2>
              <PanelStatus :status="hostState(selected)" :label="statusLabel(selected)" dot />
              <span v-if="selected.env" class="environment">{{ selected.env }}</span>
              <span v-if="!personal && selected.teamId" class="asset-pill">{{ teamName(selected.teamId) }}</span>
            </div>
            <div v-if="canManage(selected)" class="asset-management">
              <button type="button" class="sk-btn sk-btn-sm" @click="openEdit(selected)">编辑</button>
              <button type="button" class="sk-btn sk-btn-sm danger-outline" @click="onDelete(selected)">删除</button>
            </div>
            <p class="asset-address"><code>{{ selected.username }}@{{ selected.host }}:{{ selected.port }}</code><span>{{ selected.osDesc || '未探测' }}</span></p>
            <div class="asset-actions">
              <template v-if="canUse(selected)">
                <button type="button" class="sk-btn sk-btn-ai" @click="diagnoseHost(selected)">AI 诊断</button>
                <button type="button" class="sk-btn" @click="router.push({ name: 'terminal', query: { host: String(selected.id) } })">终端</button>
                <button type="button" class="sk-btn" @click="goExec(selected)">文件管理</button>
                <button ref="testButton" data-guide="测试连通" type="button" class="sk-btn" :disabled="testingId === selected.id" @click="onTest(selected)">{{ testingId === selected.id ? '测试中…' : '测试连通' }}</button>
              </template>
              <button v-else type="button" class="sk-btn" @click="goDetail(selected)">查看详情</button>
            </div>
          </header>

          <div class="asset-sections">
            <div class="asset-section ssh-section">
              <div class="section-head">
                <h3>SSH 安全与指纹</h3>
              </div>
              <dl class="facts">
                <div class="fact-tile full" data-guide="主机指纹"><dt>主机指纹</dt><dd class="fp-val">
                  <template v-if="selected.hostKeyFp"><span class="fp-badge">{{ selected.hostKeyType || '已锁定' }}</span> <code>{{ selected.hostKeyFp }}</code></template>
                  <button v-else-if="canManage(selected)" type="button" class="link-btn warn" @click="openFingerprint(selected)">获取并确认指纹</button>
                  <span v-else>待确认指纹</span>
                </dd></div>
                <div data-guide="最近探测" class="fact-tile last-probe"><dt>最近探测</dt><dd class="mono-val">{{ formatLocalTime(selected.lastCheckAt) }}</dd></div>
                <div v-if="hostState(selected) === 'offline' && selected.lastCheckError" class="fact-tile full"><dt>上次失败</dt><dd class="failed">{{ selected.lastCheckError }}</dd></div>
              </dl>
              <div v-if="lastTest" class="test-result" role="status">
                <strong>{{ lastTest.connected ? '连接成功' : '连接失败' }} · {{ lastTest.durationMs }} ms</strong>
                <p v-if="!lastTest.connected">{{ lastTest.errorMessage }}</p>
                <template v-else><p>{{ lastTest.osDesc || '系统未知' }} · {{ lastTest.serverVersion }}</p>
                  <code>{{ lastTest.hostKeyType }} {{ lastTest.hostKeyFp }}</code>
                  <p>{{ lastTest.pinningActive ? '指纹已锁定' : '请核对并保存主机指纹' }}</p></template>
              </div>
            </div>

            <div class="asset-section">
              <div class="section-head">
                <h3>资产档案</h3>
              </div>
              <dl class="facts">
                <div class="fact-tile"><dt>负责人</dt><dd>{{ selected.owner || '未指定' }}</dd></div>
                <div class="fact-tile"><dt>环境 / 机房</dt><dd>{{ [selected.env, selected.room].filter(Boolean).join(' · ') || '未登记' }}</dd></div>
                <div class="fact-tile"><dt>到期日</dt><dd><template v-if="selected.expireAt">{{ selected.expireAt }} <span class="warn">{{ expireHint(selected.expireAt) }}</span></template><template v-else>长期有效</template></dd></div>
                <div v-if="!personal && locks.has(selected.id)" class="fact-tile"><dt>当前协作锁</dt><dd><ResourceLockBadge :lock="getLockInfo(selected.id)" size="small" /></dd></div>
                <div class="fact-tile"><dt>添加人</dt><dd>{{ selected.createdBy || '历史数据' }}</dd></div>
                <div v-if="selected.specCpu || selected.specMemMb || selected.specDiskGb" class="fact-tile full"><dt>登记规格</dt><dd class="specs">
                  <span v-if="selected.specCpu">{{ selected.specCpu }} 核</span><span v-if="selected.specMemMb">{{ selected.specMemMb }} MB 内存</span><span v-if="selected.specDiskGb">{{ selected.specDiskGb }} GB 磁盘</span>
                </dd></div>
                <div v-if="selected.tags" class="fact-tile full"><dt>标签</dt><dd>{{ selected.tags }}</dd></div>
                <div v-if="selected.note" class="fact-tile full"><dt>备注</dt><dd>{{ selected.note }}</dd></div>
              </dl>
            </div>
          </div>
        </section>
      </div>
    </template>

    <el-dialog
      class="host-editor rz-editor"
      v-model="dialogVisible"
      :title="editingId === null ? '添加主机' : '编辑主机'"
      width="min(630px, 94vw)"
      :before-close="closeEditor"
      append-to-body
     align-center>
      <el-form ref="formRef" class="host-editor-form" :model="form" :rules="formRules" label-position="top">
        <div class="rz-form-title">连接信息</div>
        <div class="rz-form-line">
        <el-form-item label="主机名称" prop="name" required>
          <el-input v-model="form.name" placeholder="例如：测试环境主机" />
          <div v-if="editingId!==null" class="field-hint">仅修改平台显示名称，不会更改 Linux 系统主机名。</div>
        </el-form-item>
        </div>
        <div class="rz-form-line address">
        <el-form-item label="IP 或域名" prop="host" required>
          <el-input v-model="form.host" placeholder="例如 203.0.113.10 或 host.example.com" />
          <div class="field-hint">
            填写平台可访问的地址。
          </div>
        </el-form-item>
        <el-form-item label="端口">
          <el-input-number
            v-model="form.port"
            :min="1"
            :max="65535"
            :value-on-clear="22"
            style="width: 140px"
          />
        </el-form-item>
        </div>
        <div class="rz-form-title">SSH 身份验证</div>
        <el-form-item label="用户名" prop="username" required>
          <el-input v-model="form.username" placeholder="例如 opsuser" />
          <div class="field-hint">建议使用仅具备所需权限的独立账号。</div>
        </el-form-item>
        <HostAuthFields :form="form" :host="editingHost" />
        <el-form-item label="主机指纹">
          <el-input v-model="form.hostKeyFp" placeholder="SHA256:…" />
          <div class="field-hint">可留空，保存后获取指纹并核对。更换地址或端口后需重新确认。</div>
        </el-form-item>
        <el-form-item v-if="!personal && shareableTeams.length > 0" label="所属团队">
          <el-select v-model="form.teamId" clearable placeholder="个人主机（不共享）" style="width: 100%">
            <el-option v-for="t in shareableTeams" :key="t.id" :label="t.name" :value="t.id" />
          </el-select>
        </el-form-item>
        <details class="host-assets">
          <summary>资产信息（可选）</summary>
        <el-form-item label="环境">
          <el-input v-model="form.env" placeholder="prod / staging / dev" />
        </el-form-item>
        <el-form-item label="机房">
          <el-input v-model="form.room" placeholder="例如：北京-A 区" />
        </el-form-item>
        <el-form-item label="负责人">
          <el-input v-model="form.owner" :list="ownerOptions.length ? 'team-owners' : undefined" placeholder="目标主机的业务负责人" />
          <datalist v-if="ownerOptions.length" id="team-owners">
            <option v-for="m in ownerOptions" :key="m.userId" :value="m.username">{{ m.nickname || m.username }}</option>
          </datalist>
          <small v-if="!personal && form.teamId" class="owner-hint">负责人仅用于标记分工，访问权限仍按所属团队和角色判断。</small>
        </el-form-item>
        <el-form-item label="标签">
          <el-input v-model="form.tags" placeholder="逗号分隔，例如：核心,数据库" />
        </el-form-item>
        <el-form-item label="规格">
          <div class="spec-row">
            <span class="spec-field"><el-input-number
              v-model="form.specCpu"
              aria-label="CPU 核数"
              :min="0"
              :max="1024"
              :controls="false"
              placeholder="CPU"
            />
            <span class="spec-unit">核</span></span>
            <span class="spec-field"><el-input-number
              v-model="form.specMemMb"
              aria-label="内存容量（MB）"
              :min="0"
              :max="8388608"
              :controls="false"
              placeholder="内存"
            />
            <span class="spec-unit">MB</span></span>
            <span class="spec-field"><el-input-number
              v-model="form.specDiskGb"
              aria-label="磁盘容量（GB）"
              :min="0"
              :max="1000000"
              :controls="false"
              placeholder="磁盘"
            />
            <span class="spec-unit">GB</span></span>
          </div>
        </el-form-item>
        <el-form-item label="到期日">
          <el-date-picker
            v-model="form.expireAt"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="留空表示长期使用"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.note" type="textarea" :rows="2" />
        </el-form-item>
        </details>
      </el-form>
      <template #footer>
        <el-button :disabled="submitting" @click="closeEditor()">{{ scheduleDraftId ? '取消并返回' : '取消' }}</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">{{ scheduleDraftId ? '保存并返回巡检' : '保存' }}</el-button>
      </template>
    </el-dialog>

    <HostFingerprintDialog
      :open="fingerprintOpen"
      @update:open="setFingerprintOpen"
      :host="fingerprintHost"
      @saved="load"
    />
  </div>
</template>

<style scoped>
.host-workspace { container: host-list / inline-size; display:grid; grid-template-columns:minmax(0,1fr); grid-auto-rows:max-content; align-content:start; gap:12px; min-width:0; overflow-y:auto; font-variant-numeric:tabular-nums; }
.host-workspace :deep(.resource-heading.has-tabs) { gap:6px; }
.host-workspace :deep(.resource-actions .sk-btn) { display:inline-flex; gap:6px; align-items:center; }
.host-workspace :deep(.resource-actions .host-reload) { width:36px; padding-inline:0; justify-content:center; }
.host-context,.host-views,.host-views button,.asset-match { display:flex; align-items:center; }
.host-context { justify-content:space-between; border-bottom:1px solid var(--border); gap:6px 16px; flex-wrap:wrap; }
.host-context :deep(.p-tabs) { flex:1; min-width:0; }
.host-workspace .host-context :deep(.p-tabs) { border-bottom:0; }
.host-context :deep(.resource-scope) { gap:2px; padding-block:4px; }
.host-context :deep(.resource-scope button) { padding-inline:10px; }
.host-context :deep(.resource-scope span) { margin:0 0 0 7px; }
.compact-scope { display:none; }
.host-views { background:var(--bg-inset); border-radius:10px; padding:3px; gap:2px; margin-right:5px; }
.host-views button { justify-content:center; cursor:pointer; border:0; background:none; border-radius:8px; padding:0 11px; height:31px; gap:6px; font-size:13px; white-space:nowrap; color:var(--text-muted); }
.host-views button[aria-pressed=true] { color:var(--accent); font-weight:600; background:var(--bg-card); box-shadow:0 1px 3px #13244618; }
.scope-hint,.asset-match { color:var(--text-muted);font-size:13px; }
.asset-match { width:100%;justify-content:space-between;gap:8px; }
.asset-match button { min-height:30px; }
.host-workspace .group-error { padding:10px 14px; border-radius:10px; background:var(--danger-soft); overflow-wrap:anywhere; }
.host-workspace .group-error button { margin-left:10px; }
.panel { min-width:0; background:var(--bg-card); border:1px solid var(--card-border); border-radius:var(--r-md); box-shadow:var(--shadow-card); overflow:hidden; }
.section-head,.asset-actions,.filter-tools,.inventory-bar,.inventory-bar-left,.asset-title-row { display:flex; align-items:center; gap:8px; flex-wrap:wrap; }
h1,h2,h3,p,dl,dd { margin:0; }
h2,h3 { font-size:16px; font-weight:600; color:var(--text); }
button,input,select { font:inherit; }
button:focus-visible,input:focus-visible,select:focus-visible { outline:2px solid var(--accent); outline-offset:-2px; }

.asset-workspace { display:grid; grid-template-columns:minmax(0,3fr) minmax(0,2fr); align-items:start; gap:16px; }
.asset-detail { position:sticky; top:0; min-height:min(620px,calc(100dvh - 150px)); }
.inventory-list:only-child { grid-column:1 / -1; }
.inventory-bar { justify-content:space-between; gap:10px 16px; padding:14px 16px; border-bottom:1px solid var(--border); }
.inventory-bar-left { min-width:0; width:100%; justify-content:space-between; }
.inventory-bar-left { gap:10px; }
.asset-section .section-head h3 { position:relative; padding-left:12px; }
.asset-section .section-head h3::before { content:''; position:absolute; left:0; top:50%; width:4px; height:14px; margin-top:-7px; border-radius:10px; background:var(--accent); }
.filter-states { display:flex; gap:4px; max-width:100%; overflow-x:auto; padding:2px; border-radius:6px; background:var(--bg-subtle); border:1px solid var(--border); }
.filter-states button { flex:none; display:inline-flex; align-items:center; gap:5px; padding:4px 10px; border:1px solid transparent; border-radius:5px; background:transparent; color:var(--text-muted); font-size:12.5px; cursor:pointer; transition:background var(--dur-fast), color var(--dur-fast); }
.filter-states button[aria-pressed=true] { border-color:var(--accent-border); background:var(--bg-card); color:var(--accent); font-weight:600; box-shadow:0 1px 3px rgb(0 94 235 / 0.08); }
.filter-states b,.machine-state { font-variant-numeric:tabular-nums; }
.machine-state i,.filter-states i { flex:none; display:inline-block; width:6px; height:6px; border-radius:50%; background:var(--text-faint); }
i.online { background:var(--success); } i.offline { background:var(--danger); }
.filter-tools { min-width:0; max-width:100%; }
.filter-tools input,.filter-tools select { height:32px; max-width:100%; min-width:0; padding:0 10px; border:1px solid var(--border-strong); color:var(--text); background:var(--bg-input); border-radius:var(--r-sm); font-size:13px; }
.filter-tools { width:100%; }
.filter-tools input { flex:1 1 155px; }
.filter-tools select { flex:1 1 100px; max-width:175px; text-overflow:ellipsis; }
.filter-tools input,.filter-tools select { height:36px; font-size:13px; border-radius:8px; }
.group-error { flex-basis:100%; color:var(--danger-text); font-size:12.5px; }
.host-notice,.host-empty { padding:22px 18px; }
.host-empty,.host-empty-inline { display:grid; justify-items:center; gap:12px; padding:36px 20px; text-align:center; }

/* 表头和行使用相同的两级网格，行内快捷操作与主机选择各自独立。 */
.dir-head,.directory-entry { display:grid; grid-template-columns:minmax(0,1fr) 152px; align-items:center; }
.dir-fields,.machine-row { box-sizing:border-box; display:grid; grid-template-columns:minmax(0,1fr) 88px; align-items:center; gap:3px 12px; padding:0 12px 0 14px; border-inline-start:3px solid transparent; }
.dir-head { height:38px; background:var(--bg-subtle); border-bottom:1px solid var(--border); color:var(--text-muted); font-size:var(--fs-2xs); font-weight:var(--fw-strong); }
.dir-head > span { text-align:right; padding-inline-end:18px; }
.directory { --host-row-height:60px; max-height:min(62vh,640px); overflow:auto; overflow-anchor:none; }
.directory-entry { box-sizing:border-box; min-height:var(--host-row-height); border-bottom:1px solid var(--border-faint); transition:background-color var(--dur-fast) var(--ease-out); }
.directory-entry:last-child { border-bottom-color:transparent; }
.directory.is-virtual .directory-entry { height:var(--host-row-height); }
.machine-row { width:100%; min-width:0; height:100%; align-content:center; text-align:left; color:var(--text); cursor:pointer; background:transparent; border-block:0; border-inline-end:0; }
@media (hover:hover) { .directory-entry:hover { background:var(--bg-hover); } }
.directory-entry:has(.machine-row[aria-pressed=true]) { background:var(--accent-soft); }
.machine-row[aria-pressed=true] { border-inline-start-color:var(--accent); }
.machine-row[aria-pressed=true] .machine-name { color:var(--accent); }
.row-shortcuts,.asset-management { display:flex; align-items:center; gap:6px; }
.row-shortcuts { justify-content:flex-end; padding-inline:4px 12px; }
.row-shortcuts .link-btn { box-sizing:border-box; height:28px; display:inline-flex; align-items:center; justify-content:center; padding:0 9px; border:1px solid transparent; border-radius:var(--r-sm); background:transparent; color:var(--text-muted); font-size:var(--fs-xs); font-weight:var(--fw-medium); white-space:nowrap; text-decoration:none; cursor:pointer; transition:background-color var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out); }
.row-shortcuts .link-btn:hover { background:var(--bg-card); border-color:var(--border-strong); color:var(--text); }
.row-shortcuts .link-btn.is-ai { color:var(--accent); background:var(--accent-soft); border-color:var(--accent-border); }
.directory-entry:has(.machine-row[aria-pressed=true]) .row-shortcuts .link-btn.is-ai { background:var(--bg-card); border-color:var(--accent-border); }
.row-shortcuts .link-btn.is-ai:hover { background:var(--accent); border-color:var(--accent); color:var(--inverse-fg); }
.row-shortcuts .link-btn:focus-visible { outline:2px solid var(--accent); outline-offset:2px; }
.machine-primary { display:flex; align-items:center; gap:9px; min-width:0; }
.machine-ico { flex:none; width:20px; height:20px; display:grid; place-items:center; color:var(--text-muted); }
.machine-primary .environment { flex:none; max-width:34%; text-overflow:ellipsis; white-space:nowrap; overflow:hidden; line-height:1.4; }
.machine-name { font-weight:600; font-size:14px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.machine-addr { grid-column:1; grid-row:2; padding-left:29px; display:flex; min-width:0; white-space:nowrap; font:12px/1.45 var(--font-mono); color:var(--text-muted); }
.machine-addr span:first-child { min-width:0; overflow:hidden; text-overflow:ellipsis; }
.machine-addr span:last-child { flex:none; }
.machine-state { grid-row:1/3; grid-column:2; display:flex; align-items:center; gap:5px; font-size:12.5px; color:var(--text-muted); white-space:nowrap; }
.machine-state:has(i.online) { color:var(--success); }
.machine-state:has(i.offline) { color:var(--danger); }
code { font-family:var(--font-mono); }

/* 选中主机的操作、SSH 信息和档案。 */
.asset-head { display:grid; grid-template-columns:minmax(0,1fr) auto; align-items:start; gap:8px 10px; padding:14px 16px; border-bottom:1px solid var(--border); background:linear-gradient(135deg, color-mix(in srgb, var(--accent-soft) 50%, var(--bg-card)) 0%, var(--bg-card) 58%); }
.asset-title-row { min-width:0; gap:6px; }
.host-detail-link { color:inherit; text-decoration:none; overflow-wrap:anywhere; }
.host-detail-link:hover,.host-detail-link:focus-visible { color:var(--accent); text-decoration:underline; }
.asset-head h2 { font-size:20px; font-weight:700; line-height:1.25; }
.asset-address { grid-column:1/-1; display:flex; flex-wrap:wrap; gap:3px 12px; font-size:13px; color:var(--text-muted); overflow-wrap:anywhere; }
.asset-address code,.asset-title-row>* { max-width:100%; overflow-wrap:anywhere; }
.asset-title-row :is(.environment,.asset-pill) { white-space:normal; }
.asset-pill { padding:2px 8px; border-radius:999px; background:var(--bg-subtle); border:1px solid var(--border); font-size:12px; color:var(--text-muted); }
.environment { font-family:var(--font-mono); background:var(--bg-subtle); border:1px solid var(--border); padding:1px 7px; border-radius:4px; font-size:11.5px; color:var(--text-muted); }
.asset-actions { grid-column:1/-1; gap:6px; }
.asset-actions .sk-btn { padding-inline:9px; }

.asset-sections { padding:16px; display:grid; gap:18px; }
.asset-section { min-width:0; }
.section-head { justify-content:space-between; gap:8px 12px; margin-bottom:10px; }
.facts { display:grid; grid-template-columns:repeat(2, minmax(0, 1fr)); gap:12px 20px; padding:12px 14px; border-radius:var(--r-sm); background:var(--bg-subtle); border:1px solid var(--border); }
.ssh-section .facts { grid-template-columns:minmax(0,1fr); gap:10px; }
.facts > .full { grid-column:1 / -1; }
.fact-tile { padding:0; border:0; background:transparent; min-width:0; }
.asset-section:not(.ssh-section) .fact-tile.full { padding-top:10px; border-top:1px solid var(--border); }
.ssh-section .fact-tile + .fact-tile { padding-top:10px; border-top:1px solid var(--border); }
.last-probe { display:flex; align-items:baseline; flex-wrap:wrap; gap:4px 10px; }
.last-probe dt { margin-bottom:0; }
.facts dt { font-size:var(--fs-2xs); color:var(--text-muted); margin-bottom:4px; }
.facts dd { min-width:0; font-size:var(--fs-sm); color:var(--text); font-weight:var(--fw-medium); overflow-wrap:anywhere; }
.mono-val { font-family:var(--font-mono); font-size:var(--fs-xs); }
.fp-val { display:flex; align-items:center; flex-wrap:wrap; gap:6px 8px; }
.fp-badge { padding:1px 7px; border-radius:var(--r-sm); background:var(--success-soft); color:var(--success-text, var(--success)); font-size:var(--fs-3xs); font-weight:var(--fw-strong); font-family:var(--font-mono); }
.facts dd code { color:var(--text-muted); font-size:var(--fs-xs); font-weight:var(--fw-body); }
.specs { display:flex; flex-wrap:wrap; gap:6px 12px; }
.danger-outline { color:var(--danger-text, var(--danger)); border-color:color-mix(in srgb, var(--danger) 35%, var(--border-strong)); }
.danger-outline:hover:not(:disabled) { background:var(--danger-soft); border-color:var(--danger); }
.warn { color:var(--warn-text, var(--warn)); } .failed,.danger { color:var(--danger-text, var(--danger)); }
.test-result { margin-top:12px; padding:10px 14px; border-radius:6px; border-inline-start:3px solid var(--accent); background:var(--bg-subtle); font-size:var(--fs-sm); overflow-wrap:anywhere; }
.test-result p { margin-top:3px; }
.field-hint { margin-top:4px; font-size:var(--fs-xs); line-height:1.5; color:var(--text-muted); }
.host-assets { border-top:1px solid var(--border); padding-top:12px; }
.host-assets summary { cursor:pointer; font-weight:600; margin-bottom:14px; }
.spec-row { display:flex; align-items:center; gap:6px; flex-wrap:wrap; }
.spec-field { display:inline-flex; align-items:center; gap:6px; white-space:nowrap; }
.spec-row :deep(.el-input-number) { width:92px; }
.spec-unit { color:var(--text-muted); margin-right:4px; }

@container host-list (max-width: 1040px) {
  .machine-ico { display:none; }
  .machine-addr { padding-left:0; }
  .machine-primary { gap:5px; }
  .dir-head,.directory-entry { grid-template-columns:minmax(0,1fr) 136px; }
  .dir-fields,.machine-row { gap:3px 8px; padding:0 8px 0 10px; }
  .dir-head > span { padding-inline-end:12px; }
  .row-shortcuts { gap:4px; padding-inline:2px 10px; }
  .row-shortcuts .link-btn { padding:0 7px; }
}
@container host-list (max-width: 900px) {
  .asset-workspace { grid-template-columns:minmax(0,1fr); }
  .asset-detail { position:static; min-height:0; }
  .directory { max-height:320px; }
  .wall-link span { display:none; }
  .host-workspace :deep(.resource-actions .wall-link) { width:36px; padding-inline:0; justify-content:center; }
}
@container host-list (max-width: 680px) {
  .host-context { gap:6px; }
  .host-context :deep(.resource-scope) { display:none; }
  .compact-scope {
    display:block; max-width:106px; min-height:36px; font-size:13px; padding-inline:8px 24px;
    background-color:var(--bg-card); border:1px solid var(--border); border-radius:8px; color:var(--text);
  }
  .host-workspace :deep(.resource-heading .resource-head-row) { display:grid; grid-template-columns:minmax(0,1fr) auto; gap:9px; }
  .host-workspace :deep(.resource-heading .resource-head-row .resource-actions) { display:contents; }
  .host-workspace :deep(.resource-identity) { grid-area:1/1; }
  .host-workspace :deep(.resource-actions .sk-btn.sk-btn-primary) { grid-area:1/2; min-height:42px; width:auto; padding:0 12px; }
  .host-views { grid-column:1/3;grid-row:2; margin:0 98px 0 0; }
  .host-views button { flex:1; min-width:0; height:37px; padding:0 4px; }
  .host-workspace :deep(.resource-heading .resource-actions .sk-btn:not(.sk-btn-primary)) { grid-area:2/2; width:42px;min-height:42px;padding:0;justify-self:end; }
  .wall-link { margin-right:49px; }
  .row-shortcuts .link-btn { min-height:40px; }
}
@container host-list (max-width: 500px) {
  .inventory-bar,.asset-head,.asset-sections { padding:12px; }
  .asset-head {grid-template-columns:minmax(0,1fr);}
  .filter-states { width:100%; justify-content:space-between; gap:1px; }
  .filter-states button { font-size:12px; gap:3px; padding:0 4px; min-height:36px; }
  .filter-states i {display:none}
  .asset-actions .sk-btn { min-height:40px; }
  .inventory-bar .filter-tools input {flex:1 0 100%;font-size:16px;height:42px}
  .inventory-bar .filter-tools select {height:40px; max-width:none}
  .dir-head { display:none; }
  .directory { --host-row-height:70px; }
  .directory-entry { grid-template-columns:minmax(0,1fr) 91px; }
  .machine-row { grid-template-columns:minmax(0,1fr) auto; grid-template-rows:auto auto; align-content:center; gap:3px 6px; padding:0 6px 0 10px; }
  .machine-addr { grid-column:1/-1; grid-row:2; }
  .machine-state { grid-column:2; grid-row:1; }
  .machine-primary .environment { display:none; }
  .row-shortcuts { gap:2px; padding-inline:0 6px; }
  .row-shortcuts .link-btn { width:40px; padding:0; font-size:12px; }
  .row-shortcuts .link-btn.is-ai { width:42px; }
  .row-shortcuts .link-btn.is-ai span {display:none}
  .filter-tools { width:100%; }
  .filter-tools input,.filter-tools select { flex:1 1 130px; width:100%; max-width:100%; }
  .asset-management { flex-wrap:wrap; }
}
@container host-list (max-width: 334px) {
  .host-views button .rz-i {display:none}
  .host-context :deep(.resource-scope button) {padding-inline:6px}
  .host-context :deep(.resource-scope span) {font-size:11px}
  .filter-states button {padding-inline:2px}
}

</style>

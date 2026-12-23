<script setup lang="ts">
import { firstBy } from '@/utils/rowIndex'
import type { EntityId } from '@/utils/entityId'
import { resourceChat, teamKnowledgeDraft, teamContributionDraft } from '@/utils/resourceChat'
import TeamScopeTabs from '@/components/TeamScopeTabs.vue'
import { useResourceScope } from '@/composables/useResourceScope'
import '@/styles/pages/schedule.css'
/**
 * 计划任务。
 *
 * <p>版式：卡片首行是工具行（左动作 / 右筛选），下面是表格或卡片，右下分页。
 * 任务本身是「在指定主机上按时跑一条只读命令」，没有备份类任务，
 * 所以「保留份数」「备份账号」两列恒为空值占位。
 */
import { computed, nextTick, onActivated, onDeactivated, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { automationTabs as tabs, automationRoutes as routeMap } from './automation'
import { newRequestId } from '@/utils/requestId'
import { useRouter } from 'vue-router'
import { clearScheduleDraft, draftCommand, readScheduleDraft, returnToSchedule, visitHostEditor, writeScheduleDraft } from '@/utils/scheduleDraft'
import { getMyTeams, type Team } from '@/api/team'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { toErrorText } from '@/api/http'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelPager from '@/components/panel/PanelPager.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import LoadNotice from '@/components/LoadNotice.vue'
import ResourceLockBadge from '@/components/ResourceLockBadge.vue'
import { useDiagnoseLock } from '@/composables/useDiagnoseLock'
import { useResourceLocks } from '@/composables/useResourceLock'
import { useEdition } from '@/composables/useEdition'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { listHosts, type Host } from '@/api/host'
import { listScripts, type ScriptItem } from '@/api/script'
import { enhancePrompt } from '@/api/agent'
import { createPolicy, deletePolicy, listPolicies, listLatestRuns, listRuns, runPolicyNow, updatePolicy, type InspectionPolicy, type InspectionRun } from '@/api/inspection'
import {
  createSchedule,
  deleteSchedule,
  importSchedules,
  listSchedules,
  listScheduleRuns,
  type ScheduleRun,
  runScheduleNow,
  updateSchedule,
  type ScheduledTask,
} from '@/api/schedule'

const props = defineProps<{ inspectionOnly?: boolean }>()
const tasks = ref<ScheduledTask[]>([])
const policies = ref<InspectionPolicy[]>([])
const policyError = ref('')
const hasPolicySnapshot = ref(false)
type PlanRow = ScheduledTask & { policy?: InspectionPolicy }
const allRows = computed<PlanRow[]>(() => [
  ...tasks.value,
  ...policies.value.map((policy) => ({
    id: policy.id, name: policy.name, cronExpr: policy.cronExpr,
    nextPlannedAt: policy.nextPlannedAt,
    enabled: policy.enabled, createdBy: policy.createdBy, lastRunAt: policy.lastRunAt,
    hostId: Number(policy.hostIds.split(',')[0]), command: policy.focus, groupName: null,
    lastSuccess: null, lastResult: null, policy,
  })),
])
const planKey = (row: PlanRow) => `${row.policy ? 'ai' : 'script'}:${row.id}`
const hosts = ref<Host[]>([])
const hostIndex = computed(() => firstBy(hosts.value, h => h.id))
const router = useRouter()
const { activeTeamId } = useActiveTeam()
const { scope, scopeKey, within, selectScope } = useResourceScope()
const targetHosts = computed(() => hosts.value.filter(within))
const targetIndex = computed(() => firstBy(targetHosts.value, h => h.id))
const planRows = computed(() => {
  if (scope.value === 'all') return allRows.value
  const ids = targetIndex.value
  return allRows.value.filter(t => {
    const targets = t.policy ? t.policy.hostIds.split(',').map(Number) : [t.hostId]
    return targets.length > 0 && targets.every(id => ids.has(id))
  })
})
const teams = ref<Team[]>([])
const draftId = ref<string | null>(null)
const draftNotice = ref('')
const hostTarget = ref<{ focus(): void } | null>(null)
const teamAccessError = ref(false)
let pendingHostCheck = false
const scripts = ref<ScriptItem[]>([])
const loading = ref(false)
/** 加载失败与「没有数据」是两回事：后端没起时不能显示成「还没有定时任务」。 */
const loadError = ref('')
const hasSnapshot = ref(false)
const updatedAt = ref('')
const runningIds = ref(new Set<string>())
const tracking = ref(new Map<string, {
  task: PlanRow; since: number; afterRunId?: number; hosts: number[]; finished: number; lastProgress: number
}>())
let active = true
let refreshPending = false
let loadEpoch = 0
let poll: number | undefined
const selected = ref<PlanRow[]>([])
const selectedKeys = computed(() => new Set(selected.value.map(planKey)))
const batchActing = ref(false)

// 企业版：计划任务的占用标记（同一时间只提示一个人在执行）
const opLock = useDiagnoseLock()
const { personal } = useEdition()
const writableTeams = computed(() => new Set<EntityId>(teams.value
  .filter(t => t.myRole === 'ADMIN' || t.myRole === 'OPERATOR').map(t => t.id)))
const canAddDraftHost = computed(() => personal.value || !activeTeamId.value ||
  writableTeams.value.has(activeTeamId.value))
function usableHost(h: Host) {
  if (!within(h)) return false
  return personal.value || h.teamId == null || writableTeams.value.has(h.teamId)
}
const { getLockInfo } = useResourceLocks('SCHEDULE', () => tasks.value.map((t) => t.id))
const { getLockInfo: getPolicyLock } = useResourceLocks('INSPECTION', () => policies.value.map((p) => p.id))

const keyword = ref('')
const groupFilter = ref('')
const kindFilter = ref('')
const enabledFilter = ref<'all' | 'enabled' | 'disabled'>('all')
const enabledCount = computed(() => planRows.value.filter(row => row.enabled === 1).length)
const upcoming = computed(() => planRows.value.filter(row => row.enabled === 1 && row.nextPlannedAt && Number.isFinite(Date.parse(row.nextPlannedAt)))
  .sort((a, b) => Date.parse(a.nextPlannedAt!) - Date.parse(b.nextPlannedAt!) || a.name.localeCompare(b.name)).slice(0, 3))
const page = ref(0)
const pageSize = ref(20)
const pageSizes = [20, 50, 100]

// ---------------- 视图与排序 ----------------
const VIEW_KEY = 'schedule-view-mode'
const savedView = localStorage.getItem(VIEW_KEY)
const viewMode = ref<'table' | 'card'>(savedView === 'card' || (!savedView && window.matchMedia?.('(max-width: 760px)').matches) ? 'card' : 'table')
const moreTools = ref(false)
watch(viewMode, (mode) => {
  localStorage.setItem(VIEW_KEY, mode)
  if (mode === 'table') void retainBatchSelection(selectedKeys.value)
})

const tableRef = ref<{ clearSelection: () => void; toggleRowSelection: (row: ScheduledTask, v: boolean) => void } | null>(null)
const sortProp = ref('')
const sortOrder = ref('')

function onSortChange({ prop, order }: { prop: string; order: string | null }) {
  sortProp.value = order ? prop : ''
  sortOrder.value = order ?? ''
  page.value = 0
}

const groupOptions = computed(() => {
  const names = new Set<string>()
  for (const t of planRows.value) {
    if (t.groupName) names.add(t.groupName)
  }
  return [...names].sort((a, b) => a.localeCompare(b, 'zh-CN'))
})

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  const rows = planRows.value.filter((t) => {
    if (enabledFilter.value !== 'all' && (t.enabled === 1) !== (enabledFilter.value === 'enabled')) return false
    if (kindFilter.value && Boolean(t.policy) !== (kindFilter.value === 'ai')) return false
    if (groupFilter.value && t.groupName !== groupFilter.value) return false
    if (!kw) return true
    return (
      t.name.toLowerCase().includes(kw) ||
      t.command.toLowerCase().includes(kw) ||
      (t.groupName ?? '').toLowerCase().includes(kw)
    )
  })
  if (sortProp.value && sortOrder.value) {
    const dir = sortOrder.value === 'ascending' ? 1 : -1
    rows.sort((a, b) => {
      if (sortProp.value === 'name') return a.name.localeCompare(b.name, 'zh-CN') * dir
      if (sortProp.value === 'enabled') return (a.enabled - b.enabled) * dir
      return 0
    })
  }
  return rows
})

const paged = computed(() =>
  filtered.value.slice(page.value * pageSize.value, (page.value + 1) * pageSize.value),
)

function onKeyword(v: string) {
  keyword.value = v
  page.value = 0
}

function selectGroup() {
  page.value = 0
}
watch([enabledFilter, kindFilter, groupFilter, keyword], () => {
  page.value = 0
  selected.value = []
  tableRef.value?.clearSelection()
})
watch(() => filtered.value.length, total => { page.value = Math.min(page.value, Math.max(0, Math.ceil(total / pageSize.value) - 1)) })

function onSelectionChange(rows: PlanRow[]) {
  selected.value = rows
}

function isSelected(t: PlanRow) {
  return selectedKeys.value.has(planKey(t))
}

function toggleCard(t: PlanRow) {
  if (isSelected(t)) selected.value = selected.value.filter(s => planKey(s) !== planKey(t))
  else selected.value = [...selected.value, t]
}

// ---------------- 刷新频率 ----------------
const REFRESH_KEY = 'schedule-refresh-rate'
const REFRESH_RATES = [0, 5, 10, 30, 60, 120, 300]
const refreshRate = ref(Number(localStorage.getItem(REFRESH_KEY)) || 0)
let refreshTimer = 0

function stopRefreshTimer() {
  if (refreshTimer) {
    window.clearInterval(refreshTimer)
    refreshTimer = 0
  }
}

function startRefreshTimer() {
  stopRefreshTimer()
  if (active && !document.hidden && refreshRate.value > 0) {
    refreshTimer = window.setInterval(() => load(), refreshRate.value * 1000)
  }
}

function changeRefresh(rate: number) {
  refreshRate.value = rate
  localStorage.setItem(REFRESH_KEY, String(rate))
  startRefreshTimer()
}

const CRON_HINTS = [
  ['每天 09:00', '0 9 * * *'],
  ['每小时', '0 * * * *'],
  ['每 10 分钟', '*/10 * * * *'],
  ['每周一 09:00', '0 9 * * 1'],
]

interface QuickScheduleTemplate {
  key: string
  label: string
  groupName: string
  cronExpr: string
  command: string
}

const QUICK_TEMPLATES: QuickScheduleTemplate[] = [
  {
    key: 'disk',
    label: '磁盘容量巡检',
    groupName: '日常巡检',
    cronExpr: '0 9 * * *',
    command: 'df -h && lsblk -o NAME,SIZE,FSTYPE,MOUNTPOINT',
  },
  {
    key: 'mem',
    label: '内存与负载监控',
    groupName: '性能监测',
    cronExpr: '0 * * * *',
    command: 'uptime && free -h && ps aux --sort=-%mem | head -n 10',
  },
  {
    key: 'svc',
    label: '异常服务与端口检查',
    groupName: '服务健康',
    cronExpr: '30 8 * * *',
    command: 'systemctl --failed --no-pager; ss -tlnp | head -n 30',
  },
  {
    key: 'docker',
    label: '容器存活状态巡检',
    groupName: '容器运维',
    cronExpr: '*/10 * * * *',
    command: 'docker ps -a --format "table {{.Names}}\t{{.Status}}\t{{.Image}}"',
  },
]

function commandPreview(text?: string | null): string {
  const s = (text || '').replace(/\s+/g, ' ').trim()
  return s.length > 96 ? s.slice(0, 96) + '…' : s
}

/** 把 6 段（秒 分 时 日 月 周）存储值还原成界面上的 5 段写法。 */
function cronExprView(expr: string) {
  const parts = expr.trim().split(/\s+/)
  if (parts.length === 6 && parts[0] === '0') return parts.slice(1).join(' ')
  return expr
}

/** cron 翻译成人话；不认识的表达式就只显示原表达式。 */
function cronText(expr: string) {
  const known: Record<string, string> = {
    '0 9 * * *': '每天 09:00',
    '0 * * * *': '每小时',
    '*/10 * * * *': '每 10 分钟',
    '0 9 * * 1': '每周一 09:00',
  }
  const view = cronExprView(expr)
  const daily = /^(\d{1,2}) (\d{1,2}) \* \* \*$/.exec(view)
  if (daily && Number(daily[1]) < 60 && Number(daily[2]) < 24) return '每天 ' + daily[2].padStart(2, '0') + ':' + daily[1].padStart(2, '0')
  return known[view] ?? view
}

function hostName(id: number) {
  return hostIndex.value.get(id)?.name || `#${id}`
}

function planHosts(row: PlanRow) {
  return row.policy?.hostIds.split(',').map((id) => hostName(Number(id))).join('、') ?? hostName(row.hostId)
}

function fmt(iso?: string | null) {
  return iso ? new Date(iso).toLocaleString('zh-CN') : '尚未执行'
}

async function load() {
  if (!active || batchActing.value) return
  if (loading.value) { refreshPending = true; return }
  const version = loadEpoch
  refreshPending = false
  loading.value = true
  const fetchPolicies = listPolicies().then((response) => {
    if (version !== loadEpoch) return
    if (response.code !== 0) throw new Error(response.message || 'AI 任务加载失败')
    policies.value = response.data || []
    hasPolicySnapshot.value = true
    policyError.value = ''
  }).catch((e) => { if (version === loadEpoch) policyError.value = toErrorText(e, 'AI 任务加载失败，请重试') })
  try {
    const [t, h] = await Promise.all([
      props.inspectionOnly ? { code: 0, data: [], message: '' } : listSchedules(),
      listHosts(),
    ])
    if (version !== loadEpoch) return
    for (const response of [t, h]) {
      if (response.code !== 0) throw new Error(response.message || '任务数据加载失败')
    }
    tasks.value = t.data || []
    hasSnapshot.value = true
    updatedAt.value = new Date().toLocaleTimeString('zh-CN')
    loadError.value = ''
    if (h.code === 0) {
      hosts.value = h.data || []
      teamAccessError.value = false
      if (!personal.value && (activeTeamId.value || hosts.value.some(h => h.teamId != null))) {
        try {
          const response = await getMyTeams()
          if (version !== loadEpoch) return
          if (response.code !== 0) throw new Error()
          teams.value = response.data ?? []
        } catch { if (version !== loadEpoch) return; teams.value = []; teamAccessError.value = true }
      }
      if (pendingHostCheck && draftId.value && !teamAccessError.value) checkRestoredHost()
      if (!draftId.value && form.value.hostId == null) {
        form.value.hostId = hosts.value.find(usableHost)?.id ?? null
      }
    }
  } catch (e) {
    if (version === loadEpoch) loadError.value = toErrorText(e, '任务数据加载失败，请稍后重试')
  } finally {
    await fetchPolicies
    loading.value = false
    if (refreshPending && active) void load()
  }
}

async function loadScripts() {
  try {
    const r = await listScripts()
    if (r.code === 0) scripts.value = r.data ?? []
  } catch {
    // 脚本库拉不到只影响「从脚本库选择」，不影响任务本身
  }
}

// ---------------- 新建 / 编辑 ----------------
const dialogOpen = ref(false)
const saving = ref(false)
const form = ref({
  id: null as number | null,
  name: '',
  groupName: '',
  cronExpr: '0 9 * * *',
  hostId: null as number | null,
  command: '',
  enabled: 1,
  policy: null as { id: number | null } | null,
  hostIds: [] as number[],
  mailNotify: 1,
})
const polishingForm = shallowRef<typeof form.value | null>(null)
const polishing = computed(() => polishingForm.value === form.value)

const usableIds = computed(() => new Set(hosts.value.filter(usableHost).map(h => h.id)))
const validTargets = computed(() => form.value.policy
  ? form.value.hostIds.length > 0 && form.value.hostIds.every(id => usableIds.value.has(id))
  : form.value.hostId != null && usableIds.value.has(form.value.hostId))
const pendingFingerprint = computed(() => validTargets.value && (form.value.policy
  ? form.value.hostIds : [form.value.hostId!]).some(id => !hostIndex.value.get(id)?.hostKeyFp))
const canSubmit = computed(
  () => !polishing.value && form.value.name.trim() && form.value.cronExpr.trim() && form.value.command.trim()
    && validTargets.value && (!form.value.enabled || !pendingFingerprint.value),
)

const inspectionTemplates = [
  { label: '主机健康', focus: '检查 CPU、内存、负载和异常进程，标出持续异常的指标并给出排查建议。' },
  { label: '磁盘空间', focus: '检查各挂载点的空间与 inode 使用率，列出超过 85% 的分区和占用较多的目录。' },
  { label: '服务可用性', focus: '检查失败的系统服务、异常退出的容器和近期报错日志，给出故障依据。' },
]
let creationKey = ''
let pendingPolicy = ''
function openInspection(preset?: typeof inspectionTemplates[number]) {
  draftId.value = null
  draftNotice.value = ''
  pendingPolicy = ''
  form.value = {
    id: null, policy: {id:null}, name: preset?.label ?? '', command: preset?.focus ?? '',
    groupName: '', cronExpr: '0 9 * * *', hostIds: [], hostId: null, mailNotify: 0, enabled: 1,
  }
  dialogOpen.value = true
}

function openCreate(preset?: QuickScheduleTemplate) {
  pendingHostCheck = false
  form.value = {
    id: null,
    name: preset?.label ?? '',
    groupName: preset?.groupName ?? groupFilter.value,
    cronExpr: preset?.cronExpr ?? '0 9 * * *',
    hostId: hosts.value.find(usableHost)?.id ?? null,
    command: preset?.command ?? '',
    enabled: 1,
    policy: null,
    hostIds: [],
    mailNotify: 1,
  }
  draftNotice.value = ''
  draftId.value = null
  dialogOpen.value = true
  storeCurrentDraft()
  void loadScripts()
}

function storeCurrentDraft() {
  const f = form.value
  if (!dialogOpen.value || f.id !== null || f.policy) return null
  const template = QUICK_TEMPLATES.find(t => t.command === f.command)
  const d = writeScheduleDraft({
    name: f.name, groupName: f.groupName, cronExpr: f.cronExpr, hostId: f.hostId, enabled: f.enabled,
    templateKey: template?.key ?? null, customCommand: !!f.command && !template,
  }, f.command, draftId.value ?? undefined)
  if (d) draftId.value = d.id
  return d
}

function restoreDraft() {
  const route = router?.currentRoute?.value
  if (route?.name !== 'schedules' || dialogOpen.value) return
  let d = readScheduleDraft(route.query.draft)
  if (!d) return
  if (d.stage === 'host') d = returnToSchedule(d.id)
  if (!d) return
  const command = draftCommand(d.id) ?? QUICK_TEMPLATES.find(t => t.key === d.templateKey)?.command ?? ''
  draftId.value = d.id
  form.value = { ...form.value, id: null, name: d.name, groupName: d.groupName, cronExpr: d.cronExpr,
    hostId: d.hostId, enabled: d.enabled, command, policy: null, hostIds: [], mailNotify: 1 }
  draftNotice.value = '已返回巡检草稿，原填写内容已保留。'
  pendingHostCheck = !!(loadError.value || teamAccessError.value)
  if (!pendingHostCheck) checkRestoredHost()
  if (!command && d.customCommand) draftNotice.value += '请重新填写自定义命令。'
  dialogOpen.value = true
  void loadScripts()
  void nextTick(() => hostTarget.value?.focus?.())
}

function checkRestoredHost() {
  pendingHostCheck = false
  const d = draftId.value && readScheduleDraft(draftId.value)
  if (!d || !d.hostId) return
  if (!usableIds.value.has(d.hostId)) {
    form.value.hostId = null
    draftNotice.value = '原主机已移除或当前账号无执行权限，请重新选择。'
  } else if (d.returned === 'added') {
    draftNotice.value = '已选中新主机，任务名和周期已保留。'
  }
}

async function addHostForDraft() {
  if (saving.value || !canAddDraftHost.value) return
  const d = storeCurrentDraft()
  if (!d || !visitHostEditor(d.id)) {
    ElMessage.warning('草稿未能保存在当前会话，请检查浏览器存储设置后重试。')
    return
  }
  draftId.value = null
  dialogOpen.value = false
  try {
    const failure = await router.push({ name: 'hosts', query: { action: 'add', draft: d.id } })
    if (!failure) return
  } catch { /* restore the form if navigation fails */ }
  returnToSchedule(d.id)
  restoreDraft()
}

watch(form, () => { if (draftId.value && dialogOpen.value) storeCurrentDraft() }, { deep: true, flush: 'sync' })
watch(dialogOpen, open => {
  if (open || !draftId.value) return
  if (readScheduleDraft(draftId.value)) clearScheduleDraft()
  draftId.value = null
  const route = router?.currentRoute?.value
  if (route?.name === 'schedules' && route.query.draft) {
    const { draft, ...query } = route.query
    void router.replace({ name: 'schedules', query })
  }
}, { flush: 'sync' })

watch(activeTeamId, () => {
  loadEpoch++
  tracking.value.clear()
  policies.value = []; tasks.value = []; hosts.value = []; teams.value = []
  hasSnapshot.value = hasPolicySnapshot.value = false
  if (draftId.value && !readScheduleDraft(draftId.value)) dialogOpen.value = false
  if (active) void load()
})

function edit(t: PlanRow) {
  form.value = {
    id: t.id,
    name: t.name,
    groupName: t.groupName ?? '',
    cronExpr: cronExprView(t.cronExpr),
    hostId: t.hostId,
    command: t.command,
    enabled: t.enabled,
    policy: t.policy ?? null,
    hostIds: t.policy?.hostIds.split(',').map(Number).filter((id) => id > 0) ?? [],
    mailNotify: t.policy?.mailNotify ?? 1,
  }
  dialogOpen.value = true
  if (!t.policy) void loadScripts()
}

async function polishFocus() {
  const draft = form.value
  const original = draft.command
  if (!draft.policy || !original.trim() || polishing.value || saving.value) return
  polishingForm.value = draft
  try {
    const response = await enhancePrompt(original.trim(), 'inspection')
    if (!dialogOpen.value || form.value !== draft || draft.command !== original) return
    if (response.code !== 0 || !response.data?.text?.trim()) {
      throw new Error(response.message || 'AI 未返回润色内容，请重试')
    }
    draft.command = response.data.text.trim()
  } catch (e) {
    if (dialogOpen.value && form.value === draft) ElMessage.error(toErrorText(e, 'AI 润色失败，请重试'))
  } finally {
    if (polishingForm.value === draft) polishingForm.value = null
  }
}

/** 从脚本库选一条脚本，填进命令框（保存时仍按任务走护栏）。 */
function pickScript(id: number | null) {
  if (id == null) return
  const s = scripts.value.find((x) => x.id === id)
  if (s) form.value.command = s.script
}

async function save() {
  if (saving.value) return
  const currentDraft = draftId.value
  if (currentDraft && !readScheduleDraft(currentDraft)) {
    dialogOpen.value = false
    ElMessage.warning('账号或团队已切换，请在当前工作区重新创建任务。')
    return
  }
  if (!canSubmit.value) {
    ElMessage.warning(form.value.policy ? '请填写任务名、目标主机和检查范围' : '请填写任务名、目标主机和执行命令')
    return
  }
  saving.value = true
  try {
    const body: Partial<ScheduledTask> = {
      name: form.value.name.trim(),
      groupName: form.value.groupName.trim(),
      cronExpr: form.value.cronExpr.trim(),
      hostId: form.value.hostId ?? undefined,
      command: form.value.command.trim(),
      enabled: form.value.enabled,
    }
    const policy = form.value.policy
    const inspection = {
      name: body.name, enabled: body.enabled, cronExpr: body.cronExpr,
      focus: body.command, hostIds: form.value.hostIds.join(','), mailNotify: form.value.mailNotify,
    }
    if (policy && !policy.id && pendingPolicy !== JSON.stringify(inspection)) {
      creationKey = newRequestId()
      pendingPolicy = JSON.stringify(inspection)
    }
    const result = policy
      ? policy.id ? await updatePolicy(policy.id, inspection) : await createPolicy(inspection, creationKey)
      : form.value.id ? await updateSchedule(form.value.id, body) : await createSchedule(body)
    if (result.code !== 0) throw new Error(result.message || '保存任务失败')
    if (currentDraft && !readScheduleDraft(currentDraft)) return
    const created = !form.value.id && !policy && result.data && 'command' in result.data ? result.data : null
    ElMessage.success(form.value.id ? '已保存' : '已创建')
    dialogOpen.value = false
    await load()
    if (created && router?.currentRoute?.value?.name === 'schedules') showResult(created)
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存任务失败，请稍后重试'))
  } finally {
    saving.value = false
  }
}

// ---------------- 执行 / 状态 / 删除 ----------------
async function runNow(t: PlanRow) {
  const resource = t.policy ? 'INSPECTION' : 'SCHEDULE'
  const key = planKey(t)
  if (runningIds.value.has(key) || tracking.value.has(key)) return
  const origin = scopeKey.value
  runningIds.value.add(key)
  let locked = false
  try {
    if (!personal.value) {
      locked = await opLock.tryLockResource(resource, t.id, '正在执行')
      if (!locked || origin !== scopeKey.value || !active) return
    }
    if (t.policy) {
      const r = await runPolicyNow(t.id)
      if (r.code !== 0) throw new Error(r.message || 'AI 任务启动失败')
      if (origin !== scopeKey.value) return
      if (r.data?.acceptedAt) {
        tracking.value.set(key, {
          task: t, since: r.data.acceptedAt, afterRunId: r.data.afterRunId,
          hosts: r.data.hostIds ?? t.policy.hostIds.split(',').map(Number), finished: 0, lastProgress: Date.now(),
        })
        scheduleTracking()
      }
      if (!active) return
      ElMessage.success('巡检已受理，请查看各主机执行记录')
      showResult(t)
      return
    }
    const r = await runScheduleNow(t.id)
    if (origin !== scopeKey.value || !active) return
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    if (r.data.success) ElMessage.success('执行成功')
    else if (r.data.uncertain) ElMessage.warning('执行结果未知，请核对主机后再决定是否重试')
    else ElMessage.error('执行失败，请查看运行结果')
    if (r.data.success) await load()
    else {
      await load()
      const fresh = tasks.value.find((x) => x.id === t.id)
      if (fresh) showResult(fresh)
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '执行失败'))
  } finally {
    try { if (locked) await opLock.unlockResource(resource, t.id) }
    finally { runningIds.value.delete(key) }
  }
}

async function toggleStatus(t: PlanRow) {
  const next = t.enabled === 1 ? 0 : 1
  try {
    await ElMessageBox.confirm(
      next ? `确定启用「${t.name}」？` : `确定停用「${t.name}」？`,
      '变更状态',
      { confirmButtonText: '确定', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    const r = t.policy
      ? await updatePolicy(t.id, { ...t.policy, enabled: next })
      : await updateSchedule(t.id, { ...t, enabled: next })
    if (r.code !== 0) throw new Error(r.message || '变更状态失败')
    ElMessage.success('操作成功')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '变更状态失败'))
  }
}

async function remove(t: PlanRow) {
  try {
    await ElMessageBox.confirm(`确定删除「${t.name}」？`, '删除任务', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  try {
    const r = t.policy ? await deletePolicy(t.id) : await deleteSchedule(t.id)
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败，请稍后再试'))
  }
}

// ---------------- 批量 ----------------
/**
 * 批量操作的结果汇总。
 *
 * <p>以前是「循环里一抛错就整体跳出」：前面几项已经改成功，用户却只看到一句
 * 「批量操作失败」，而且不再刷新，界面上的状态和数据库对不上。现在逐项记录
 * 成功 / 失败 / 未执行，最后统一刷新并保留失败项可重试。
 *
 * <p>权限或连接类错误（401/403/网络断）会让后续每一项都失败，继续跑只会刷屏，
 * 所以遇到就停止剩余项，并明说「其余未执行」。
 */
type BatchOutcome = { ok: number; failed: string[]; skipped: number }

function isStopBatch(code: number): boolean {
  return code === 401 || code === 403
}

function reportBatch(outcome: BatchOutcome, verb: string) {
  if (!outcome.failed.length && !outcome.skipped) {
    ElMessage.success(verb)
    return
  }
  const parts = [`成功 ${outcome.ok} 项`, `失败 ${outcome.failed.length} 项`]
  if (outcome.skipped) parts.push(`未执行 ${outcome.skipped} 项`)
  ElMessage.warning(`${parts.join('，')}：${outcome.failed.join('、')}`)
}

async function retainBatchSelection(keys: Set<string>) {
  const remaining = planRows.value.filter(task => keys.has(planKey(task)))
  selected.value = remaining
  await nextTick()
  const table = tableRef.value
  if (table) {
    table.clearSelection()
    for (const task of paged.value) {
      if (keys.has(planKey(task))) table.toggleRowSelection(task, true)
    }
    // 表格选择事件只包含当前页，保留其他页尚未执行的任务。
    selected.value = remaining
  }
}

async function batchSet(enabled: number) {
  // 选择在点击的瞬间定格：循环过程中表格刷新、勾选变化都不能改变这一批的目标
  const rows = selected.value.map(task => ({ ...task, policy: task.policy && { ...task.policy } }))
  if (!rows.length || batchActing.value || loading.value) return
  batchActing.value = true
  const outcome: BatchOutcome = { ok: 0, failed: [], skipped: 0 }
  const retryIds = new Set<string>()
  let stop = false
  try {
    for (let i = 0; i < rows.length; i++) {
      const t = rows[i]!
      if (stop) {
        outcome.skipped += 1
        retryIds.add(planKey(t))
        continue
      }
      try {
        const r = t.policy
          ? await updatePolicy(t.id, { ...t.policy, enabled })
          : await updateSchedule(t.id, {
              name: t.name,
              groupName: t.groupName ?? '',
              cronExpr: t.cronExpr,
              hostId: t.hostId,
              command: t.command,
              enabled,
            })
        if (r.code !== 0) {
          outcome.failed.push(`${t.name}（${r.message || '失败'}）`)
          retryIds.add(planKey(t))
          if (isStopBatch(r.code)) stop = true
          continue
        }
        outcome.ok += 1
      } catch (e) {
        outcome.failed.push(`${t.name}（${toErrorText(e, '请求失败')}）`)
        retryIds.add(planKey(t))
        // 网络异常后继续逐项只会连续失败，直接停掉剩余项
        stop = true
      }
    }
    reportBatch(outcome, enabled === 1 ? '已启用' : '已停用')
  } finally {
    batchActing.value = false
    // 无论成败都刷新：部分成功时界面必须反映真实状态
    await load()
    await retainBatchSelection(retryIds)
  }
}

async function batchGroup() {
  if (!selected.value.length || selected.value.some(t => t.policy) || batchActing.value || loading.value) return
  const rows = selected.value.map((task) => ({ ...task }))
  let group = ''
  try {
    const r = await ElMessageBox.prompt('输入分组名（留空表示不分组）', '设置分组', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      inputValue: rows[0]?.groupName ?? '',
      inputPlaceholder: '例如：日常巡检',
    })
    group = (r.value ?? '').trim()
  } catch {
    return
  }
  if (batchActing.value || loading.value) return
  batchActing.value = true
  const outcome: BatchOutcome = { ok: 0, failed: [], skipped: 0 }
  const retryIds = new Set<string>()
  let stop = false
  try {
    for (const t of rows) {
      if (stop) {
        outcome.skipped += 1
        retryIds.add(planKey(t))
        continue
      }
      try {
        const r = await updateSchedule(t.id, {
          name: t.name,
          groupName: group,
          cronExpr: t.cronExpr,
          hostId: t.hostId,
          command: t.command,
          enabled: t.enabled,
        })
        if (r.code !== 0) {
          outcome.failed.push(`${t.name}（${r.message || '失败'}）`)
          retryIds.add(planKey(t))
          if (isStopBatch(r.code)) stop = true
          continue
        }
        outcome.ok += 1
      } catch (e) {
        outcome.failed.push(`${t.name}（${toErrorText(e, '请求失败')}）`)
        retryIds.add(planKey(t))
        stop = true
      }
    }
    reportBatch(outcome, '已设置分组')
  } finally {
    batchActing.value = false
    await load()
    await retainBatchSelection(retryIds)
  }
}

async function batchRemove() {
  const rows = [...selected.value]
  if (!rows.length || batchActing.value) return
  try {
    await ElMessageBox.confirm(
      `确定删除选中的 ${rows.length} 个任务？删除后不可恢复。`,
      '删除任务',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  batchActing.value = true
  const failed = new Set<string>()
  for (const t of rows) {
    try {
      const r = t.policy ? await deletePolicy(t.id) : await deleteSchedule(t.id)
      if (r.code !== 0) failed.add(planKey(t))
    } catch {
      failed.add(planKey(t))
    }
  }
  batchActing.value = false
  if (failed.size) ElMessage.warning(`有 ${failed.size} 个任务删除失败`)
  else ElMessage.success('已删除')
  await load()
  await retainBatchSelection(failed)
}

// ---------------- 导入 / 导出 ----------------
const fileInput = ref<HTMLInputElement | null>(null)

function pickFile() {
  fileInput.value?.click()
}

async function onFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  try {
    const raw = JSON.parse(await file.text())
    const list = Array.isArray(raw) ? raw : Array.isArray(raw?.tasks) ? raw.tasks : null
    if (!list) throw new Error('文件中未找到任务数组')
    const body = (list as Array<Record<string, unknown>>)
      .map((x) => ({
        name: String(x.name ?? '').trim(),
        groupName: String(x.groupName ?? ''),
        cronExpr: String(x.cronExpr ?? ''),
        hostId: Number(x.hostId),
        command: String(x.command ?? ''),
        enabled: Number(x.enabled ?? 1),
      }))
      .filter((x) => x.name && x.cronExpr && x.command && Number.isFinite(x.hostId))
    if (!body.length) throw new Error('无可导入的任务')
    const r = await importSchedules(body)
    if (r.code !== 0) throw new Error(r.message || '导入失败')
    ElMessage.success(`已导入 ${r.data?.imported ?? 0} 个任务`)
    const skipped = r.data?.skipped ?? []
    if (skipped.length) {
      await ElMessageBox.alert(skipped.join('、'), `有 ${skipped.length} 条被跳过`, {
        confirmButtonText: '知道了',
      })
    }
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '导入失败，请确认是 JSON 文件且主机存在'))
  }
}

function exportTasks() {
  const rows = (selected.value.length ? selected.value : filtered.value).filter(row => !row.policy)
  if (!rows.length) {
    ElMessage.warning('暂无可导出的任务')
    return
  }
  const body = rows.map((t) => ({
    name: t.name,
    groupName: t.groupName ?? '',
    cronExpr: cronExprView(t.cronExpr),
    hostId: t.hostId,
    command: t.command,
    enabled: t.enabled,
  }))
  const url = URL.createObjectURL(
    new Blob([JSON.stringify(body, null, 2)], { type: 'application/json' }),
  )
  const a = document.createElement('a')
  a.href = url
  a.download = 'schedules.json'
  a.click()
  URL.revokeObjectURL(url)
}

// ---------------- 上次执行结果 ----------------
const resultOpen = ref(false)
const resultTask = ref<PlanRow | null>(null)
const policyRuns = ref<InspectionRun[]>([])
const historyLoading = ref(false)
const historyError = ref('')
let historyRequest = 0
const runLabels: Record<InspectionRun['status'], string> = {
  RUNNING: '执行中', NORMAL: '正常', ABNORMAL: '异常', FAILED: '执行失败', UNKNOWN: '未判定',
}

function showResult(t: PlanRow) {
  resultTask.value = t
  policyRuns.value = []
  historyError.value = ''
  resultOpen.value = true
  commandRuns.value = []
  void loadRunHistory()
}

const commandRuns = ref<ScheduleRun[]>([])
const commandState = { RUNNING: '执行中', SUCCESS: '成功', FAILED: '失败', UNKNOWN: '结果未知', NOT_RUN: '未执行' }
async function loadRunHistory() {
  const policy = resultTask.value?.policy
  const task = resultTask.value
  if (!task || !resultOpen.value) return
  const request = ++historyRequest
  historyLoading.value = true
  historyError.value = ''
  try {
    if (policy) {
      const response = await listRuns({ policyId: policy.id })
      if (request !== historyRequest) return
      if (response.code !== 0) throw new Error(response.message || '执行记录加载失败')
      policyRuns.value = (response.data || []).filter(run => scope.value === 'all' || targetIndex.value.has(run.hostId))
    } else {
      const response = await listScheduleRuns(task.id)
      if (request !== historyRequest) return
      if (response.code !== 0) throw new Error(response.message || '执行记录加载失败')
      commandRuns.value = response.data || []
    }
  } catch (e) {
    if (request === historyRequest) historyError.value = toErrorText(e, '执行记录加载失败')
  } finally {
    if (request === historyRequest) historyLoading.value = false
  }
}

watch(resultOpen, (open) => {
  if (!open) {
    historyRequest++
    historyLoading.value = false
  }
}, { flush: 'sync' })

let checking = false
function scheduleTracking() {
  window.clearTimeout(poll)
  if (!checking && active && !document.hidden && tracking.value.size) poll = window.setTimeout(checkRuns, 5000)
}
async function checkRuns() {
  if (checking || !active || document.hidden) return
  checking = true
  try {
    const batch = [...tracking.value]
    // 最新终态不受历史记录 30 条分页限制，同一轮轮询只读取一次。
    const response = await listLatestRuns().catch(() => null)
    if (!active || document.hidden) return
    let refresh = false
    for (const [key, pending] of batch) {
      if (tracking.value.get(key) !== pending) continue
      const { task, since, afterRunId, hosts } = pending
      if (resultOpen.value && resultTask.value?.policy?.id === task.id) void loadRunHistory()
      if (response?.code === 0) {
        const finished = new Set(response.data.filter(row => row.policyId === task.id && row.status !== 'RUNNING' &&
          (afterRunId != null ? row.id > afterRunId : Date.parse(row.startedAt) >= Math.floor(since / 1000) * 1000)
        ).map(row => row.hostId))
        const count = hosts.filter(id => finished.has(id)).length
        if (count === hosts.length) {
          tracking.value.delete(key)
          refresh = true
          continue
        }
        if (count > pending.finished) {
          pending.finished = count
          pending.lastProgress = Date.now()
        }
      }
      // 每台主机串行诊断，按最后一次进展计时，避免大批次被提前中断。
      if (Date.now() - pending.lastProgress >= 35 * 60_000) {
        tracking.value.delete(key)
        ElMessage.warning(`「${task.name}」进度查询超时，任务可能仍在运行，请先核对执行记录。`)
      }
    }
    if (refresh) void load()
  } finally { checking = false; scheduleTracking() }
}
function syncVisibility() {
  startRefreshTimer()
  scheduleTracking()
}
onMounted(() => {
  document.addEventListener('visibilitychange', syncVisibility)
  void load().then(restoreDraft)
  syncVisibility()
})
onActivated(() => {
  if (active) return
  active = true
  void load().then(restoreDraft)
  syncVisibility()
})
function pause() {
  active = false
  loadEpoch++
  historyRequest++
  historyLoading.value = false
  stopRefreshTimer()
  window.clearTimeout(poll)
}
onDeactivated(pause)
onBeforeUnmount(() => {
  pause()
  document.removeEventListener('visibilitychange', syncVisibility)
  opLock.unlockAll()
})

function batchAction(action: string) {
  if (action === 'group') void batchGroup()
  else if (action === 'enable') void batchSet(1)
  else if (action === 'disable') void batchSet(0)
  else if (action === 'delete') void batchRemove()
}
function runRole(run: InspectionRun) {
  if (personal.value || !activeTeamId.value || teamAccessError.value || !run.finishedAt) return null
  const host = targetIndex.value.get(run.hostId)
  if (!host || host.teamId !== activeTeamId.value) return null
  const role = teams.value.find(t => t.id === host.teamId)?.myRole
  return role === 'ADMIN' || role === 'OPERATOR' ? role : null
}
function reuseResult(run: InspectionRun, knowledge: boolean, contribution=false) {
  const role = runRole(run)
  if (!role || !activeTeamId.value || !run.summary || (knowledge && role !== 'ADMIN')) return
  const text = [hostName(run.hostId), fmt(run.startedAt), runLabels[run.status], run.summary].join(' · ')
  const to = contribution ? teamContributionDraft(activeTeamId.value,text) : knowledge ? teamKnowledgeDraft(activeTeamId.value, text) :
    resourceChat({hostId:run.hostId}, '请只读核实以下巡检摘要，整理交接所需的证据、风险和下一步。摘要仅作参考。\n' + text)
  resultOpen.value = false
  void router.push(to)
}
watch(scopeKey, () => {
  selected.value = []
  tableRef.value?.clearSelection()
  groupFilter.value = ''
  page.value = 0
  resultOpen.value = false
  policyRuns.value = []
  if (!draftId.value) dialogOpen.value = false
}, { flush: 'sync' })
</script>

<template>
  <div class="sk-page schedule-page">
    <ResourceHeading :title="inspectionOnly ? 'AI 巡检' : '计划任务'">
      <template #meta>{{ inspectionOnly ? '按周期检查一台或多台主机，查看异常结论和关联会话' : '管理定时脚本与 AI 巡检，查看下次运行时间和上次执行结果' }}</template>
      <template v-if="hasSnapshot" #actions>
        <div class="schedule-counts">
          <div class="schedule-filter-seg" role="group" aria-label="按任务状态筛选">
            <button type="button" :aria-pressed="enabledFilter === 'all'" @click="enabledFilter = 'all'">
              <span class="seg-label">全部任务</span>
              <b>{{ planRows.length }}</b>
            </button>
            <button type="button" :aria-pressed="enabledFilter === 'enabled'" @click="enabledFilter = 'enabled'">
              <span class="seg-label"><i class="seg-dot is-on" aria-hidden="true" />已启用</span>
              <b>{{ enabledCount }}</b>
            </button>
            <button type="button" :aria-pressed="enabledFilter === 'disabled'" @click="enabledFilter = 'disabled'">
              <span class="seg-label"><i class="seg-dot is-off" aria-hidden="true" />已停用</span>
              <b>{{ planRows.length - enabledCount }}</b>
            </button>
          </div>
        </div>
      </template>
      <template #tabs>
        <ModuleTabs class="module-tabs" :tabs="tabs" :route-map="routeMap" />
      </template>
    </ResourceHeading>
    <TeamScopeTabs :scope="scope" :count="planRows.length" targets @change="selectScope" />

    <div v-if="hasSnapshot && upcoming.length" class="schedule-next">
      <h2>即将运行</h2>
      <ol><li v-for="task in upcoming" :key="planKey(task)"><time :datetime="task.nextPlannedAt!">{{ new Date(task.nextPlannedAt!).toLocaleString('zh-CN', {month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false}) }}</time>
        <button @click="edit(task)">{{ task.name }}</button><span>{{ planHosts(task) }}</span></li></ol>
    </div>

    <PanelState
      v-if="loadError && !hasSnapshot"
      kind="error"
      title="任务数据加载失败"
      :message="loadError"
      @retry="load"
    />

    <LoadNotice
      v-else-if="loadError"
      :error="loadError"
      stale
      :updated-at="updatedAt"
      :loading="loading"
      @retry="load"
    />

    <PanelState
      v-if="loading && !hasSnapshot && !loadError"
      kind="loading"
      title="正在加载任务…"
    />

    <LoadNotice v-if="policyError" :error="policyError" :stale="hasPolicySnapshot" :loading="loading" @retry="load" />
    <PanelCard v-if="hasSnapshot" class="list-card" :class="{'tools-expanded': moreTools}" toolbar flush>
      <template #leading>
        <el-button v-if="inspectionOnly" type="primary" @click="openInspection()">创建巡检</el-button>
        <el-button v-else type="primary" @click="openCreate()">创建任务</el-button>
        <RouterLink class="sk-btn ai-create-btn"
          :to="{ name: 'diagnose', query: { new: '1', q: '帮我创建一个 AI 定时任务：' } }">
          <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 3l1.8 4.6L18 9l-4.2 1.4L12 15l-1.8-4.6L6 9l4.2-1.4z"/></svg>
          AI 创建
        </RouterLink>
        <button class="sk-btn sk-btn-ghost task-tools-toggle" :aria-expanded="moreTools" @click="moreTools = !moreTools">更多工具</button>
        <el-dropdown v-if="selected.length" :disabled="batchActing" @command="batchAction">
          <el-button :disabled="batchActing" :loading="batchActing">批量操作（{{ selected.length }}）</el-button>
          <template #dropdown><el-dropdown-menu>
            <el-dropdown-item v-if="!inspectionOnly" command="group" :disabled="selected.some(row => row.policy)">调整脚本分组</el-dropdown-item>
            <el-dropdown-item command="enable">启用</el-dropdown-item>
            <el-dropdown-item command="disable">停用</el-dropdown-item>
            <el-dropdown-item command="delete" divided>删除</el-dropdown-item>
          </el-dropdown-menu></template>
        </el-dropdown>
        <el-button-group v-if="!inspectionOnly" class="task-secondary">
          <el-button @click="pickFile">导入</el-button>
          <el-button @click="exportTasks">导出</el-button>
        </el-button-group>
      </template>

      <template #actions>
        <select v-if="!inspectionOnly" v-model="kindFilter" class="task-kind" aria-label="按任务类型筛选"><option value="">全部类型</option><option value="script">脚本任务</option><option value="ai">AI 任务</option></select>
        <el-radio-group v-model="viewMode" class="task-secondary">
          <el-tooltip content="卡片" placement="top">
            <el-radio-button value="card" aria-label="卡片">
              <svg viewBox="0 0 24 24" width="14" height="14" fill="currentColor" aria-hidden="true">
                <rect x="3" y="3" width="7.5" height="7.5" rx="1" />
                <rect x="13.5" y="3" width="7.5" height="7.5" rx="1" />
                <rect x="3" y="13.5" width="7.5" height="7.5" rx="1" />
                <rect x="13.5" y="13.5" width="7.5" height="7.5" rx="1" />
              </svg>
            </el-radio-button>
          </el-tooltip>
          <el-tooltip content="表格" placement="top">
            <el-radio-button value="table" aria-label="表格">
              <svg viewBox="0 0 24 24" width="14" height="14" fill="currentColor" aria-hidden="true">
                <rect x="3" y="4" width="18" height="3" rx="1" />
                <rect x="3" y="10.5" width="18" height="3" rx="1" />
                <rect x="3" y="17" width="18" height="3" rx="1" />
              </svg>
            </el-radio-button>
          </el-tooltip>
        </el-radio-group>

        <el-select
          v-if="!inspectionOnly" v-model="groupFilter"
          class="task-secondary"
          placeholder="请选择"
          clearable
          style="width: 200px"
          @change="selectGroup"
        >
          <template #prefix>分组</template>
          <el-option v-for="g in groupOptions" :key="g" :label="g" :value="g" />
        </el-select>

        <PanelSearch
          :model-value="keyword"
          placeholder="搜索任务或命令"
          style="width: 200px"
          @update:model-value="onKeyword"
        />

        <el-button aria-label="刷新" :disabled="loading" @click="load">
          <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor"
            stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M20 11a8 8 0 1 0-2.34 5.66" />
            <path d="M20 4v7h-7" />
          </svg>
        </el-button>

        <el-dropdown class="task-secondary" @command="changeRefresh">
          <el-button>{{ refreshRate > 0 ? `${refreshRate}s` : '不刷新' }}</el-button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item v-for="rate in REFRESH_RATES" :key="rate" :command="rate">
                {{ rate > 0 ? `${rate}s` : '不刷新' }}
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </template>

      <div v-if="inspectionOnly" class="schedule-quick-strip" aria-label="巡检模板">
        <span class="qs-label">巡检模板</span>
        <div class="qs-chips">
          <button v-for="tpl in inspectionTemplates" :key="tpl.label" type="button" class="qs-chip"
            :title="tpl.focus" @click="openInspection(tpl)"><strong>{{ tpl.label }}</strong></button>
        </div>
      </div>
      <div v-else class="schedule-quick-strip" aria-label="快捷定时场景">
        <span class="qs-label">快捷场景</span>
        <div class="qs-chips">
          <button
            v-for="tpl in QUICK_TEMPLATES"
            :key="tpl.key"
            type="button"
            class="qs-chip"
            :title="tpl.command"
            @click="openCreate(tpl)"
          >
            <strong>{{ tpl.label }}</strong>
          </button>
        </div>
      </div>

      <el-table
        v-if="viewMode === 'table'"
        ref="tableRef"
        :data="paged"
        :row-key="planKey"
        class="task-table table-fill"
        :fit="false"
        :empty-text="planRows.length ? '无符合筛选条件的任务' : '尚未创建任务'"
        @selection-change="onSelectionChange"
        @sort-change="onSortChange"
      >
        <el-table-column type="selection" width="44" />
        <el-table-column label="任务" min-width="230" prop="name" sortable="custom">
          <template #default="{ row }">
            <div class="task-title-row">
              <button class="task-name-btn" @click="showResult(row)">{{ row.name }}</button>
              <span class="task-kind-pill" :class="{ 'is-ai': !!row.policy }">{{ row.policy ? 'AI 巡检' : '脚本任务' }}</span>
              <span v-if="row.groupName" class="task-group-pill">{{ row.groupName }}</span>
            </div>
            <details v-if="row.command" class="task-command">
              <summary :class="{ 'is-script': !row.policy }">
                <span>{{ commandPreview(row.command) }}</span>
              </summary>
              <pre>{{ row.command }}</pre>
            </details>
          </template>
        </el-table-column>
        <el-table-column label="主机" min-width="120" show-overflow-tooltip>
          <template #default="{ row }">{{ planHosts(row) }}</template>
        </el-table-column>
        <el-table-column label="状态" min-width="90" prop="enabled" sortable="custom">
          <template #default="{ row }">
            <PanelStatus
              :status="row.enabled === 1 ? 'enabled' : 'disabled'"
              clickable
              @click="toggleStatus(row)"
            />
          </template>
        </el-table-column>
        <el-table-column v-if="!personal" label="占用" width="104">
          <template #default="{ row }">
            <ResourceLockBadge :lock="row.policy ? getPolicyLock(row.id) : getLockInfo(row.id)" size="small" />
          </template>
        </el-table-column>
        <el-table-column label="执行周期" min-width="132">
          <template #default="{ row }">
            <div class="cron-cell">
              <span>{{ cronText(row.cronExpr) }}</span>
              <code v-if="cronText(row.cronExpr) !== cronExprView(row.cronExpr)" class="mono">{{ cronExprView(row.cronExpr) }}</code>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="上次执行情况" min-width="150">
          <template #default="{ row }">
            <span class="time">{{ fmt(row.lastRunAt) }}</span>
            <span v-if="row.lastSuccess === 1" class="ok-text"> · 成功</span>
            <span v-else-if="row.lastSuccess === 0" class="bad-text"> · 失败</span>
            <button v-else-if="row.policy && row.lastRunAt" class="link-btn" @click="showResult(row)">查看结果</button>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="220" align="center">
          <template #default="{ row }">
            <div class="task-actions">
              <button class="link-btn" :disabled="runningIds.has(planKey(row)) || tracking.has(planKey(row))" @click="runNow(row)">
                {{ runningIds.has(planKey(row)) || tracking.has(planKey(row)) ? '执行中…' : '执行' }}
              </button>
              <button class="link-btn" @click="showResult(row)">记录</button>
              <button class="link-btn" @click="edit(row)">编辑</button>
              <button class="link-btn danger" @click="remove(row)">删除</button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <p v-else-if="!paged.length" class="schedule-empty">{{ planRows.length ? '无符合筛选条件的任务' : '尚未创建任务' }}</p>
      <div v-else class="task-card-grid">
        <el-card v-for="row in paged" :key="planKey(row)" class="task-card" shadow="never">
          <div class="task-card-head">
            <el-checkbox :aria-label="`选择 ${row.name}`" :model-value="isSelected(row)" @change="toggleCard(row)" />
            <el-tag v-if="row.policy" size="small" type="info">AI</el-tag>
            <div class="task-card-name">{{ row.name }}</div>
            <div class="task-card-status">
              <PanelStatus
                :status="row.enabled === 1 ? 'enabled' : 'disabled'"
                clickable
                @click="toggleStatus(row)"
              />
            </div>
          </div>

          <div class="task-card-content">
            <div class="task-card-item">
              <span class="task-card-label">分组</span>
              <strong class="task-card-value">{{ row.groupName || '—' }}</strong>
            </div>
            <div class="task-card-item">
              <span class="task-card-label">主机</span>
              <strong class="task-card-value">{{ planHosts(row) }}</strong>
            </div>
          </div>

          <div class="task-card-desc">
            <div><span>执行周期</span><strong>{{ cronText(row.cronExpr) }}</strong></div>
            <div><span>上次执行情况</span><strong>{{ fmt(row.lastRunAt) }}</strong></div>
            <div><span>下次计划</span><strong>{{ row.nextPlannedAt && row.enabled ? fmt(row.nextPlannedAt) : '—' }}</strong></div>
          </div>

          <div class="task-card-buttons">
            <button class="link-btn" :disabled="runningIds.has(planKey(row)) || tracking.has(planKey(row))" @click="runNow(row)">
              {{ runningIds.has(planKey(row)) || tracking.has(planKey(row)) ? '执行中…' : '执行' }}
            </button>
            <button class="link-btn" @click="showResult(row)">记录</button>
            <button class="link-btn" @click="edit(row)">编辑</button>
            <button class="link-btn danger" @click="remove(row)">删除</button>
          </div>
        </el-card>
      </div>

      <PanelPager
        v-model:page="page"
        v-model:page-size="pageSize"
        :total="filtered.length"
        :sizes="pageSizes"
        :show-jump="filtered.length > pageSize"
      />
    </PanelCard>

    <input ref="fileInput" type="file" accept=".json,application/json" hidden @change="onFileChange" />

    <!-- 新建 / 编辑 -->
    <el-dialog v-model="dialogOpen" :title="form.policy ? (form.id ? '编辑巡检' : '创建巡检') : form.id ? '编辑任务' : '新建任务'" :before-close="(done: () => void) => { if (!saving) done() }" width="min(640px, 92vw)" align-center append-to-body>
      <div class="task-form">
        <label>
          <span>任务名</span>
          <input v-model="form.name" placeholder="例如：每天早上检查磁盘" maxlength="120" />
        </label>
        <label v-if="!form.policy">
          <span>分组</span>
          <input
            v-model="form.groupName"
            list="task-groups"
            maxlength="64"
            placeholder="可选，输入或选择已有分组"
          />
          <datalist id="task-groups">
            <option v-for="g in groupOptions" :key="g" :value="g" />
          </datalist>
        </label>
        <div class="task-host-field">
          <label>
          <span>目标主机</span>
          <el-select
            ref="hostTarget"
            aria-label="目标主机"
            :model-value="form.policy ? form.hostIds : form.hostId"
            :multiple="!!form.policy"
            placeholder="选择主机"
            style="width: 100%"
            @update:model-value="(value: number | number[] | null) => {
              if (Array.isArray(value)) form.hostIds = value
              else form.hostId = value
            }"
          >
            <el-option
              v-for="h in targetHosts"
              :key="h.id"
              :label="`${h.name}（${h.host}）${h.hostKeyFp ? '' : ' · 待确认指纹'}`"
              :value="h.id"
              :disabled="!usableHost(h)"
            />
          </el-select>
          </label>
          <button v-if="!form.policy && !form.id && canAddDraftHost" type="button" class="link-btn draft-host-link" :disabled="saving" @click="addHostForDraft">添加主机并返回</button>
        </div>
        <label>
          <span>Cron 表达式</span>
          <input v-model="form.cronExpr" placeholder="0 9 * * *" />
        </label>
        <div class="cron-hints">
          <span class="hint-label">常用：</span>
          <button
            v-for="[label, expr] in CRON_HINTS"
            :key="expr"
            type="button"
            class="hint-chip"
            @click="form.cronExpr = expr"
          >
            {{ label }}
          </button>
        </div>
        <label class="wide">
          <span>{{ form.policy ? '检查范围' : '要执行的只读命令' }}</span>
          <textarea v-model="form.command" rows="6" spellcheck="false" :placeholder="form.policy ? '例如：检查磁盘和内存使用率，列出需要关注的项目' : '例如：df -h'" />
        </label>
        <div v-if="form.policy" class="script-pick">
          <el-button class="sk-btn-ai" :disabled="polishing || saving || !form.command.trim()" @click="polishFocus">
            {{ polishing ? '润色中…' : 'AI 润色' }}
          </el-button>
        </div>
        <div v-else class="script-pick">
          <span class="hint-label">从脚本库选择：</span>
          <el-select
            placeholder="选一条脚本填入命令"
            clearable
            style="width: 260px"
            @update:model-value="pickScript"
          >
            <el-option
              v-for="s in scripts.filter(item => item.isSystem || within(item))"
              :key="s.id"
              :label="s.groupName ? `${s.groupName} / ${s.name}` : s.name"
              :value="s.id"
            />
          </el-select>
        </div>
        <label class="inline">
          <span>启用</span>
          <el-switch v-model="form.enabled" :active-value="1" :inactive-value="0" />
        </label>
        <label v-if="form.policy" class="inline">
          <span>异常邮件</span>
          <el-switch v-model="form.mailNotify" :active-value="1" :inactive-value="0" />
        </label>
      </div>
      <template #footer>
        <p v-if="pendingFingerprint" class="draft-status" role="status">目标主机尚未确认 SSH 指纹，请先在主机页核对，或关闭启用后保存。</p>
        <p v-else-if="!form.id && (draftNotice || !validTargets)" class="draft-status" role="status">{{ draftNotice || (canAddDraftHost ? '请先选择目标主机，或添加一台主机后继续。' : '请选择有执行权限的主机，或联系团队管理员添加主机。') }}</p>
        <p v-if="!form.id && (loadError || teamAccessError)" class="draft-status" role="alert">
          {{ loadError || '团队权限读取失败，暂时无法确认共享主机。' }}
          <button type="button" class="link-btn" :disabled="loading" @click="load">重新读取</button>
        </p>
        <el-button :disabled="saving" @click="dialogOpen = false">取消</el-button>
        <el-button type="primary" :disabled="!canSubmit || saving" @click="save">
          {{ saving ? '保存中…' : form.id ? '保存修改' : '创建任务' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 上次执行结果 -->
    <el-dialog v-model="resultOpen" :title="resultTask?.name ?? '执行结果'" width="min(720px, 94vw)" align-center append-to-body>
      <div v-if="resultTask" class="result-wrap">
        <div class="result-meta">
          <PanelStatus :status="resultTask.enabled === 1 ? 'enabled' : 'disabled'" />
          <span class="muted">上次执行：{{ fmt(resultTask.lastRunAt) }}</span>
          <span v-if="resultTask.lastSuccess === 1" class="ok-text">成功</span>
          <span v-else-if="resultTask.lastSuccess === 0" class="bad-text">失败</span>
        </div>
        <p v-if="historyError" role="alert">{{ historyError }}</p>
        <p v-else-if="historyLoading" role="status">正在加载执行记录…</p>
        <template v-if="resultTask.policy">
          <p v-if="!historyError && !historyLoading && !policyRuns.length" class="muted">暂无执行记录</p>
          <ul v-if="policyRuns.length" class="plan-history">
            <li v-for="run in policyRuns" :key="run.id">
              <div class="result-meta">
                <time :datetime="run.startedAt">{{ fmt(run.startedAt) }}</time>
                <span>{{ hostName(run.hostId) }}</span>
                <strong>{{ runLabels[run.status] }}</strong>
                <button v-if="runRole(run) && run.summary" class="link-btn" @click="reuseResult(run, false)">排查并交接</button>
                <button v-if="runRole(run) && run.summary" class="link-btn" @click="reuseResult(run,false,true)">投稿团队经验</button>
                <button v-if="runRole(run) === 'ADMIN' && run.summary" class="link-btn" @click="reuseResult(run, true)">整理为团队经验</button>
                <RouterLink v-if="run.sessionId"  :to="{ name: 'diagnose', query: { session: String(run.sessionId) } }">查看会话</RouterLink>
              </div>
              <p v-if="run.summary">{{ run.summary }}</p>
              <small v-if="runRole(run) && run.summary" class="muted">排查会先生成草稿，得到诊断报告后可选择证据和接手人。</small>
            </li>
          </ul>
        </template>
        <ul v-else-if="commandRuns.length" class="plan-history">
          <li v-for="run in commandRuns" :key="run.id">
            <div class="result-meta"><time :datetime="run.startedAt">{{ fmt(run.startedAt) }}</time>
              <span>{{ run.trigger === 'MANUAL' ? '手动' : '定时' }}</span><strong>{{ commandState[run.state] }}</strong></div>
            <pre v-if="run.result" class="console">{{ run.result }}</pre>
          </li>
        </ul>
        <pre v-else-if="resultTask.lastResult || (!historyError && !historyLoading)" class="console">{{ resultTask.lastResult || '暂无执行记录。首次运行后，可在这里查看结果。' }}</pre>
      </div>
      <template #footer>
        <el-button :disabled="historyLoading" @click="loadRunHistory">刷新记录</el-button>
        <el-button @click="resultOpen = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.schedule-page { container: schedule-space / inline-size; display: flex; flex-direction: column; gap: 10px; }
.schedule-counts,.schedule-filter-seg,.schedule-next,.schedule-next li { display:flex; align-items:center; flex-wrap:wrap; gap:6px; }
.schedule-filter-seg { padding:0; border:0; background:transparent; gap:6px; }
.schedule-counts button { display:inline-flex; align-items:center; gap:6px; height:32px; padding:0 11px; border:1px solid var(--border-strong); color:var(--text-muted); background:var(--bg-card); border-radius:var(--r-sm); font:inherit; font-size:var(--fs-xs); cursor:pointer; white-space:nowrap; transition:border-color var(--dur-fast), background var(--dur-fast), color var(--dur-fast); }
.schedule-counts button:hover { border-color:var(--accent-border); color:var(--text); }
.schedule-counts button[aria-pressed=true] { border-color:var(--accent); background:var(--accent-soft); color:var(--accent); }
.seg-label { display:inline-flex; align-items:center; gap:5px; font-size:var(--fs-xs); }
.seg-dot { width:6px; height:6px; border-radius:50%; }
.seg-dot.is-on { background:var(--success); }
.seg-dot.is-off { background:var(--text-faint); }
.schedule-counts b { font:600 13px/1 var(--font-mono); color:var(--text); font-variant-numeric:tabular-nums; }
.schedule-counts button[aria-pressed=true] b { color:var(--accent); }
.ai-create-btn { display:inline-flex; align-items:center; gap:6px; text-decoration:none !important; border-color:var(--accent-border); background:var(--accent-soft); color:var(--accent); font-weight:500; }
.ai-create-btn:hover { background:var(--accent); border-color:var(--accent); color:var(--bg-card); }
.schedule-quick-strip { display:flex; align-items:center; flex-wrap:wrap; gap:10px 12px; padding:12px 20px; border-bottom:1px solid var(--border); }
.qs-label { flex:none; font-size:13px; font-weight:600; color:var(--text-muted); }
.qs-chips { display:flex; align-items:center; gap:8px; flex-wrap:wrap; }
.qs-chip { display:inline-flex; align-items:center; gap:8px; padding:5px 12px; border:1px solid var(--border); border-radius:999px; background:var(--bg-card); color:var(--text); font:inherit; font-size:13px; cursor:pointer; white-space:nowrap; transition:border-color var(--dur-fast), background var(--dur-fast), transform var(--dur-fast); }
.qs-chip strong { font-weight:500; color:var(--text); }
.qs-chip:hover { border-color:var(--accent); background:var(--accent-soft); transform:translateY(-1px); }
.qs-chip:hover strong { color:var(--accent); }
.schedule-next { align-items:center; gap:8px 16px; border:1px solid var(--card-border); border-radius:var(--r-md); padding:9px 20px; background:var(--bg-card); box-shadow:var(--shadow-card); }
.schedule-next h2 { font-size:var(--fs-2xs); font-weight:600; color:var(--text-muted); margin:0; flex:none; }
.schedule-next ol { list-style:none; padding:0; margin:0; display:flex; flex-wrap:wrap; gap:6px 18px; }
.schedule-next li { font-size:var(--fs-xs); }
.schedule-next time { font-family:var(--font-mono); font-variant-numeric:tabular-nums; color:var(--text-muted); }
.schedule-next button { color:var(--accent); border:0; background:none; cursor:pointer; font:inherit; font-weight:500; overflow-wrap:anywhere; padding:0; }
.schedule-next button:hover { text-decoration:underline; }
.schedule-next li span,.schedule-empty,.task-meta { color:var(--text-muted); font-size:var(--fs-xs); }
.schedule-empty { margin:0; padding:16px 20px; }
.task-title-row { display:flex; align-items:center; flex-wrap:wrap; gap:6px 8px; }
.task-kind-pill { display:inline-flex; align-items:center; padding:1px 7px; border-radius:var(--r-sm); border:1px solid var(--border); background:var(--bg-subtle); color:var(--text-muted); font-size:var(--fs-2xs); line-height:1.5; white-space:nowrap; }
.task-kind-pill.is-ai { border-color:var(--accent-border); background:var(--accent-soft); color:var(--accent); }
.task-group-pill { display:inline-flex; align-items:center; padding:1px 6px; border-radius:var(--r-sm); background:var(--bg-subtle); color:var(--text-faint); font-size:var(--fs-2xs); line-height:1.5; }
.task-command { margin-top:4px; }
.task-command summary { display:flex; align-items:center; gap:8px; min-height:24px; list-style:none; color:var(--text-muted); cursor:pointer; font-size:0.8125rem; }
.task-command summary span { min-width:0; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.task-command summary.is-script span { font-family:var(--font-mono); }
.task-command summary::-webkit-details-marker { display:none; }
.task-command summary::before { content:''; flex:none; width:5px; height:5px; border-right:1.5px solid currentColor; border-bottom:1.5px solid currentColor; transform:rotate(-45deg); transition:transform 160ms ease; margin-top:-1px; }
.task-command[open] summary::before { transform:rotate(45deg); margin-top:-2px; }
.task-command summary:hover { color:var(--accent); }
.task-command pre { max-height:160px; overflow:auto; white-space:pre-wrap; word-break:break-word; margin:6px 0 2px; padding:8px 10px; border:1px solid var(--border); border-radius:var(--r-sm); background:var(--bg-subtle); font:0.8125rem/1.55 var(--font-mono); }
.task-kind { height: 32px; max-width: 100%; border: 1px solid var(--border-strong); border-radius: var(--r-sm); background: var(--bg-input); color: var(--text); padding: 0 28px 0 10px; font: inherit; font-size: var(--fs-xs); }
.task-tools-toggle { display:inline-flex; }
.list-card:not(.tools-expanded) :deep(.task-secondary) { display:none; }
@container schedule-space (max-width: 620px) {
  .list-card .task-tools-toggle { display: inline-flex; }
  .list-card:not(.tools-expanded) :deep(.task-secondary) { display: none; }
  .schedule-page .list-card :deep(.task-card-grid) { grid-template-columns: minmax(0,1fr); padding: 8px; }
  .list-card :deep(.p-card-head) { padding: 12px; }
  .list-card :deep(.p-card-actions) { justify-content: flex-start; margin: 0; }
  .list-card :deep(.p-search) { min-width: 0; max-width: 100%; }
  .schedule-counts > div button { padding-inline: 8px; }
}
@container schedule-space (max-width: 720px) {
  .schedule-board { grid-template-columns: minmax(0,1fr); }
  .list-card :deep(.p-card-actions) { max-width: 100%; flex-wrap: wrap; }
}
.plan-history { list-style: none; margin: 0; padding: 0; }
.plan-history li { padding: 10px 0; border-top: 1px solid var(--border); }
.plan-history p { margin: 6px 0 0; white-space: pre-wrap; overflow-wrap: anywhere; }
.module-tabs { margin-bottom: 0; }

.sk-page :deep(.p-card.is-toolbar .p-card-head) {
  padding: 14px 20px;
  border-bottom: 1px solid var(--border);
  flex-wrap: wrap;
  row-gap: 12px;
}

.list-card :deep(.p-card-leading) {
  gap: 8px;
}

/* Element 默认给相邻按钮 12px 外边距，工具行已用 flex gap 控距 */
.list-card :deep(.p-card-leading .el-button + .el-button) {
  margin-left: 0;
}

.list-card :deep(.p-card-leading .el-button-group > .el-button + .el-button) {
  margin-left: -1px;
}

.list-card :deep(.p-card-actions) {
  gap: 12px;
}

.task-table,
.task-card-grid {
  margin-top: 0;
}

/* 表格底部留一条分隔线，把分页条隔在外面 */
.list-card :deep(.el-table) {
  border-bottom: 1px solid var(--border);
  font-size: 0.875rem;
}

.list-card :deep(.el-table th.el-table__cell) {
  padding-block: 10px;
  font-size: 0.875rem;
  color: var(--text-muted);
}

.list-card {
  border-radius: var(--r-md);
}

.list-card :deep(.p-pager) {
  padding: 12px 20px;
  border-top: 0;
}

.muted {
  color: var(--text-faint);
}

.task-name-btn {
  display: block;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--text);
  font: inherit;
  font-size: 0.9375rem;
  font-weight: var(--fw-strong);
  overflow-wrap: anywhere;
  text-align: left;
  cursor: pointer;
}

.task-name-btn:hover {
  color: var(--accent);
}

.task-cmd {
  display: block;
  margin-top: 3px;
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  color: var(--text-faint);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 420px;
}

.cron-cell {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.mono {
  font-family: var(--font-mono);
  font-size: 0.8125rem;
  color: var(--text-muted);
}

.time { color: var(--text-muted); }

.ok-text { color: var(--success); }
.bad-text { color: var(--danger); }

/* 行内操作：纯文字链接，不是按钮 */
.task-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  white-space: nowrap;
}

.task-actions .link-btn { min-height: 30px; font-size: 13px; padding: 4px 2px; }

/* ---------------- 卡片视图 ---------------- */
.task-card-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.task-card {
  --el-card-padding: 16px;
  border-color: var(--card-border);
}

.task-card :deep(.el-card__body) {
  display: flex;
  flex-direction: column;
  min-height: 248px;
  padding: 16px;
}

.task-card-head {
  display: flex;
  align-items: center;
  gap: 12px;
  min-height: 24px;
}

.task-card-name {
  min-width: 0;
  font-size: 15px;
  font-weight: 600;
  line-height: 22px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.task-card-status {
  margin-left: auto;
  flex-shrink: 0;
}

.task-card-content {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin-top: 14px;
}

.task-card-item {
  min-width: 0;
  padding: 10px;
  border-radius: 6px;
  background: var(--bg-inset);
}

.task-card-label {
  display: block;
  margin-bottom: 4px;
  color: var(--text-muted);
  font-size: 12px;
}

.task-card-value {
  display: block;
  overflow: hidden;
  color: var(--text);
  font-size: 13px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.task-card-desc {
  display: grid;
  gap: 8px;
  margin: 14px 0;
}

.task-card-desc > div {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-width: 0;
}

.task-card-desc > div > span {
  flex: none;
  color: var(--text-muted);
  font-size: 12px;
}

.task-card-desc > div > strong {
  min-width: 0;
  overflow: hidden;
  color: var(--text);
  font-size: 13px;
  font-weight: 500;
  text-align: right;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.task-card-buttons {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin-top: auto;
  padding-top: 14px;
  border-top: 1px solid var(--border);
}

@media (max-width: 1200px) {
  .task-card-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

/* ---------------- 弹窗表单 ---------------- */
.task-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
.task-host-field { position: relative; min-width: 0; }
.draft-host-link { position: absolute; right: 0; top: 0; padding: 0; font-size: .75rem; }
.draft-status { margin: 0 0 12px; color: var(--text-muted); text-align: left; font-size: .8125rem; }

.task-form label {
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: var(--fs-2xs);
  color: var(--text-muted);
}

.task-form label.wide {
  grid-column: 1 / -1;
}

.task-form label.inline {
  flex-direction: row;
  align-items: center;
  gap: 10px;
}

.task-form input,
.task-form textarea {
  width: 100%;
  box-sizing: border-box;
  padding: 9px 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-input);
  color: var(--text);
  font-family: inherit;
  font-size: 13px;
}

.task-form textarea {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 1.6;
  resize: vertical;
}

.task-form input:focus,
.task-form textarea:focus {
  outline: none;
  border-color: var(--accent);
}

.cron-hints {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: -4px;
}

.script-pick {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  gap: 8px;
}

.hint-label {
  font-size: var(--fs-2xs);
  color: var(--text-muted);
}

.hint-chip {
  padding: 3px 10px;
  border: 1px solid var(--border);
  border-radius: 999px;
  background: transparent;
  color: var(--text-muted);
  font-family: inherit;
  font-size: var(--fs-2xs);
  cursor: pointer;
}

.hint-chip:hover {
  border-color: var(--accent);
  color: var(--accent);
}

/* ---------------- 结果弹窗 ---------------- */
.result-wrap {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.result-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: var(--fs-sm);
}

.console {
  margin: 0;
  padding: 12px 14px;
  border-radius: var(--r-sm);
  background: var(--term-bg);
  color: var(--term-text);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  line-height: 1.7;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-height: 65vh;
  overflow: auto;
}
</style>

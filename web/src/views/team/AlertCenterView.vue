<script setup lang="ts">
import { firstBy } from '@/utils/rowIndex'
import '@/styles/pages/alerts.css'
import { positiveInt, useListQuery } from '@/composables/useListQuery'
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import PanelState from '@/components/panel/PanelState.vue'
import RIcon from '@/ridge/RIcon.vue'
import EmptyState from '@/components/EmptyState.vue'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter, type Router } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  ackAlert,
  alertStats,
  createAlertRule,
  deleteAlertRule,
  diagnoseAlert,
  draftAlertRuleWithAi,
  listAlertRules,
  listAlerts,
  resolveAlert,
  updateAlertRule,
  type AlertItem,
  type AlertRule,
  type AlertRuleForm,
  type AlertStats,
} from '@/api/alert'
import { resourceChat } from '@/utils/resourceChat'
import PanelPager from '@/components/panel/PanelPager.vue'
import TeamAlertClaim from '@/components/team/TeamAlertClaim.vue'
import AlertCase from '@/components/AlertCase.vue'
import AlertPushSettings from '@/components/AlertPushSettings.vue'
import { PRIORITIES, priorityOf, priorityText } from '@/utils/alertPriority'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import type { ModuleTab } from '@/components/panel/moduleTab'
import { getMe } from '@/api/user'
import { useEdition } from '@/composables/useEdition'
import { listHosts, type Host } from '@/api/host'

const tab = ref<'alerts' | 'rules' | 'push'>('alerts')
let router: Router | undefined
try {
  router = useRouter()
} catch {
  router = undefined
}
const isAdmin = ref(false)
const { platformPersonal: personal } = useEdition()
const canManageRules = computed(() => personal.value || isAdmin.value)
const hosts = ref<Host[]>([])
const hostIndex = computed(() => firstBy(hosts.value, h => h.id))
const hostsError = ref('')
async function loadHosts() {
  hostsError.value = ''
  try {
    const result = await listHosts()
    if (result.code !== 0) throw new Error(result.message || '读取主机失败')
    hosts.value = result.data || []
  } catch (error) { hostsError.value = toErrorText(error, '读取主机失败') }
}

/** 个人规则按账号隔离；团队全局规则保留平台管理权限。 */
const tabs = computed<ModuleTab[]>(() => [
  { key: 'alerts', label: '告警列表' },
  ...(canManageRules.value ? [{ key: 'rules', label: '告警规则' }] : []),
  { key:'push', label:'告警推送' },
])
const loading = ref(true)
const stats = ref<AlertStats | null>(null)
const alerts = ref<AlertItem[]>([])
const selectedId = ref<number | null>(null)
const selected = computed(() => alerts.value.find(row => row.id === selectedId.value) ?? alerts.value[0])
const caseRegion = ref<HTMLElement | null>(null)
const queueRegion = ref<HTMLElement | null>(null)
const workspace = ref<HTMLElement | null>(null)
const readingCase = ref(false)
let previousScroll = 0
const hostGroups = computed(() => {
  const groups = new Map<number, AlertItem[]>()
  for (const row of alerts.value) {
    const group = groups.get(row.hostId)
    if (group) group.push(row)
    else groups.set(row.hostId, [row])
  }
  return Array.from(groups, ([id, rows]) => ({ id, name: rows[0].hostName || `主机 #${id}`, rows }))
})
async function selectAlert(id: number) {
  previousScroll = workspace.value?.scrollTop ?? 0
  selectedId.value = id
  readingCase.value = true
  await nextTick()
  const detail = caseRegion.value
  if (!detail) return
  detail.focus({ preventScroll: true })
  const top = detail.getBoundingClientRect().top
  if (queueRegion.value?.offsetHeight === 0 || top < (workspace.value?.getBoundingClientRect().top ?? 0) || top >= window.innerHeight * 0.7) {
    detail.scrollIntoView?.({ block: 'start' })
  }
}
async function returnToQueue() {
  const mobile = queueRegion.value?.offsetHeight === 0
  readingCase.value = false
  await nextTick()
  if (!queueRegion.value) {
    workspace.value?.querySelector<HTMLSelectElement>('.queue-filters select')?.focus()
    return
  }
  if (mobile && workspace.value) workspace.value.scrollTop = previousScroll
  queueRegion.value.querySelector<HTMLButtonElement>('[aria-pressed="true"]')?.focus()
}
watch(tab, () => { readingCase.value = false })
watch(alerts, (rows, previous) => {
  if (!readingCase.value) return
  if (selectedId.value === null) {
    readingCase.value = false
    return
  }
  if (rows.some(row => row.id === selectedId.value)) return
  const index = previous.findIndex(row => row.id === selectedId.value)
  selectedId.value = rows[Math.min(index, rows.length - 1)]?.id ?? null
  void returnToQueue()
})
const rules = ref<AlertRule[]>([])
const statusFilter = ref('open')
const levelFilter = ref('')
const levelSelect = ref<HTMLSelectElement | null>(null)
const showP0Filter = computed(() =>
  (!statusFilter.value || statusFilter.value === 'open') &&
  (!levelFilter.value || levelFilter.value === 'critical') &&
  alerts.value.some(row => row.status === 'open' && priorityOf(row) === 'P0'),
)
const alertPage = ref(0)
const ALERT_PAGE_SIZE = 50
useListQuery(router, () => ({
  status: statusFilter.value === 'open' ? undefined : statusFilter.value || 'all',
  level: levelFilter.value || undefined,
  page: alertPage.value ? String(alertPage.value + 1) : undefined,
}), (values, initial) => {
  const status = values.status
  statusFilter.value = status === 'all' ? '' : status === 'ack' || status === 'resolved' ? status : 'open'
  const level = values.level
  levelFilter.value = level && (level === 'critical' || Object.hasOwn(PRIORITIES, level)) ? level : ''
  alertPage.value = Math.min(positiveInt(values.page), 1_000_000) - 1
  if (!initial) {
    stats.value = null
    goAlertPage(alertPage.value)
    void loadStats()
  }
})
const statsError = ref('')
const alertsError = ref('')
const rulesError = ref('')
let statsVersion = 0
let alertsVersion = 0
const alertsPending = ref(false)
const rulesPending = ref(false)
let rulesVersion = 0

const startingDiagnoses = reactive(new Set<number>())
const updatingAlerts = reactive(new Map<number, 'ack' | 'resolve'>())

const METRIC_LABELS: Record<string, string> = {
  cpu: 'CPU 使用率',
  mem: '内存使用率',
  disk: '磁盘使用率',
  load1: '1 分钟负载',
  ssh_failures: 'SSH 连续探测失败次数',
}

const OP_LABELS: Record<string, string> = {
  gt: '>',
  ge: '≥',
  lt: '<',
  le: '≤',
}

async function loadStats() {
  const version = ++statsVersion
  statsError.value = ''
  try {
    const resp = await alertStats({ status: statusFilter.value || undefined, level: levelFilter.value || undefined })
    if (version !== statsVersion) return
    if (resp.code !== 0) {
      statsError.value = resp.message || '读取告警统计失败'
      stats.value = null
      return
    }
    stats.value = resp.data ?? null
    if (stats.value && Number.isFinite(stats.value.matched)) {
      const last = Math.max(0, Math.ceil(stats.value.matched / ALERT_PAGE_SIZE) - 1)
      if (alertPage.value > last) { alertPage.value = last; void loadAlerts() }
    }
  } catch (e) {
    if (version === statsVersion) {
      statsError.value = toErrorText(e, '读取告警统计失败')
      stats.value = null
    }
  }
}

async function loadAlerts(background = false) {
  const version = ++alertsVersion
  alertsPending.value = true
  if (!background) alertsError.value = ''
  try {
    const resp = await listAlerts({
      status: statusFilter.value || undefined,
      level: levelFilter.value || undefined,
      limit: ALERT_PAGE_SIZE,
      page: alertPage.value,
    })
    if (version !== alertsVersion) return
    if (resp.code !== 0) {
      if (background) return
      alertsError.value = resp.message || '读取告警列表失败'
      alerts.value = []
      return
    }
    alerts.value = resp.data ?? []
  } catch (e) {
    if (!background && version === alertsVersion) {
      alertsError.value = toErrorText(e, '读取告警列表失败')
      alerts.value = []
    }
  } finally {
    if (version === alertsVersion) alertsPending.value = false
  }
}

watch(() => tab.value === 'alerts' && alerts.value.some(row => row.diagnosis?.status === 'RUNNING'),
  (running, _, onCleanup) => {
    if (!running) return
    const timer = window.setInterval(() => {
      if (!alertsPending.value && document.visibilityState !== 'hidden') void loadAlerts(true)
    }, 3000)
    onCleanup(() => window.clearInterval(timer))
  })

async function loadRules() {
  if (!canManageRules.value) return
  const version = ++rulesVersion
  rulesPending.value = true
  rulesError.value = ''
  try {
    const resp = await listAlertRules()
    if (version !== rulesVersion) return
    if (resp.code !== 0) {
      rulesError.value = resp.message || '读取告警规则失败'
      rules.value = []
      return
    }
    rules.value = resp.data ?? []
  } catch (e) {
    if (version === rulesVersion) {
      rulesError.value = toErrorText(e, '读取告警规则失败')
      rules.value = []
    }
  } finally {
    if (version === rulesVersion) rulesPending.value = false
  }
}

async function loadAll() {
  loading.value = true
  try {
    await Promise.all([loadStats(), loadAlerts(), loadRules()])
  } finally {
    loading.value = false
  }
}

/** 筛选条件变了就先清掉旧列表，避免失败时把上一筛选的结果当成本次结果。 */
function onFilterChange() {
  alerts.value = []
  selectedId.value = null
  stats.value = null
  alertPage.value = 0
  void loadAlerts()
  void loadStats()
}

function quickFilter(status: string, level: string) {
  if (statusFilter.value === status && levelFilter.value === level && !alertPage.value) {
    if (readingCase.value) void returnToQueue()
    return
  }
  statusFilter.value = status
  levelFilter.value = level
  onFilterChange()
}

async function filterOpenP0() {
  quickFilter('open', 'P0')
  await nextTick()
  levelSelect.value?.focus({ preventScroll: true })
}

function goAlertPage(page: number) {
  alertPage.value = page
  alerts.value = []
  selectedId.value = null
  void loadAlerts()
}

async function refresh() {
  if (!loading.value) await loadAll()
}

async function updateStatus(a: AlertItem, action: 'ack' | 'resolve') {
  if (!a.canOperate || a.status === 'resolved' || updatingAlerts.has(a.id)) return
  updatingAlerts.set(a.id, action)
  try {
    if (action === 'resolve') {
      const host = a.hostName || `主机 #${a.hostId}`
      const rule = a.ruleName || METRIC_LABELS[a.metric] || a.metric
      const decision = await ElMessageBox.confirm(
        `将 ${host} 的「${rule}」标记为已恢复？此操作仅更新告警状态，不会修复主机或验证故障是否消除。`,
        `标记恢复 · 告警 #${a.id}`,
        { type: 'warning', confirmButtonText: '确认标记恢复', cancelButtonText: '取消' },
      )
      if (decision !== 'confirm') return
      const current = selected.value
      if (!workspace.value?.isConnected || tab.value !== 'alerts' || current?.id !== a.id || !current.canOperate || current.status === 'resolved') {
        ElMessage.warning('告警或操作权限已变化，请重新核对')
        return
      }
    }
    const resp = action === 'ack' ? await ackAlert(a.id) : await resolveAlert(a.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message || '更新告警状态失败')
      return
    }
    ElMessage.success(action === 'ack' ? '已确认' : `告警 #${a.id} 已标记恢复，可在「已恢复」中查看`)
    await Promise.all([loadStats(), loadAlerts()])
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(toErrorText(e, '操作失败'))
  } finally { updatingAlerts.delete(a.id) }
}

async function onDiagnose(a: AlertItem) {
  if (isAdmin.value || !a.canOperate || startingDiagnoses.has(a.id)) return
  startingDiagnoses.add(a.id)
  try {
    const resp = await diagnoseAlert(a.id)
    if (resp.code !== 0 || !resp.data) throw new Error(resp.message || '发起诊断失败')
    const current = alerts.value.find(row => row.id === a.id)
    if (current) current.diagnosis = resp.data
    await loadAlerts(true)
  } catch (e) {
    ElMessage.error(toErrorText(e, '发起诊断失败'))
  } finally {
    startingDiagnoses.delete(a.id)
  }
}

// ==================== 规则编辑 & AI 联动 ====================
const ruleDialog = ref(false)
const editingRuleId = ref<number | null>(null)
const submitting = ref(false)
let ruleTrigger: HTMLElement | null = null

const aiPrompt = ref('')
const aiDrafting = ref(false)
const aiReason = ref('')
const aiAnalyzedHosts = ref(0)
const aiDraftError = ref('')
let draftRequest: AbortController | undefined

function cancelRuleDraft() {
  draftRequest?.abort()
  draftRequest = undefined
  aiDrafting.value = false
  aiDraftError.value = ''
}
watch(ruleDialog, open => { if (!open) cancelRuleDraft() }, {flush: 'sync'})
onBeforeUnmount(cancelRuleDraft)

const AI_RULE_PRESETS = [
  { label: '按主机基线推荐', metric: undefined, prompt: '' },
  { label: '内存高水位预警', metric: 'mem', prompt: '结合当前主机真实内存占用基线，配一条防抖的内存高水位 P1/P2 告警规则' },
  { label: '磁盘容量告急', metric: 'disk', prompt: '结合当前主机磁盘使用率，配一条提前预留清理窗口的磁盘容量 P1 严重告警规则' },
  { label: '高负载持续告警', metric: 'load1', prompt: '结合主机 CPU 核心数与近期 1 分钟负载峰值，配一条防抖的系统高负载告警规则' },
] as const

const ruleForm = reactive<AlertRuleForm>({
  name: '',
  metric: 'cpu',
  comparator: 'gt',
  threshold: 85,
  durationCount: 3,
  level: 'warning', priority: 'P2',
  scope: 'all',
  targetIds: '',
  enabled: 1,
})

const selectedHosts = computed({
  get: () => (ruleForm.targetIds || '').split(',').filter(Boolean).map(Number),
  set: (ids: number[]) => { ruleForm.targetIds = ids.join(',') },
})

function scopeText(rule: AlertRule) {
  if (rule.scope === 'all') return personal.value ? '我的全部主机' : '全部主机'
  return (rule.targetIds || '').split(',').map(id => hostIndex.value.get(Number(id))?.name || `#${id}`).join('、')
}

function ruleCondition(rule: AlertRuleForm) {
  const unit = String(rule.metric) === 'ssh_failures' ? ' 次' : rule.metric === 'load1' ? '' : '%'
  return `${METRIC_LABELS[rule.metric] || rule.metric} ${OP_LABELS[rule.comparator]} ${rule.threshold ?? '—'}${unit}，连续 ${rule.durationCount ?? '—'} 次采样`
}

function openCreateRule() {
  ruleTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : null
  editingRuleId.value = null
  aiPrompt.value = ''
  aiReason.value = ''
  aiAnalyzedHosts.value = 0
  Object.assign(ruleForm, {
    name: '',
    metric: 'cpu',
    comparator: 'gt',
    threshold: 85,
    durationCount: 3,
    level: 'warning', priority: 'P2',
    scope: 'all',
    targetIds: '',
    enabled: 1,
  })
  void loadHosts()
  ruleDialog.value = true
}

function openEditRule(r: AlertRule) {
  ruleTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : null
  editingRuleId.value = r.id
  aiPrompt.value = ''
  aiReason.value = ''
  aiAnalyzedHosts.value = 0
  Object.assign(ruleForm, {
    name: r.name,
    metric: r.metric,
    comparator: r.comparator,
    threshold: r.threshold,
    durationCount: r.durationCount,
    level: r.level, priority: priorityOf(r),
    scope: r.scope,
    targetIds: r.targetIds || '',
    enabled: r.enabled,
  })
  void loadHosts()
  ruleDialog.value = true
}

async function generateRuleWithAi(presetPrompt?: string) {
  if (aiDrafting.value) return
  if (presetPrompt !== undefined) aiPrompt.value = presetPrompt
  const presetMetric = AI_RULE_PRESETS.find(p => p.prompt === aiPrompt.value.trim())?.metric
  const request = new AbortController()
  draftRequest = request
  aiReason.value = ''
  aiAnalyzedHosts.value = 0
  aiDraftError.value = ''
  aiDrafting.value = true
  try {
    const resp = await draftAlertRuleWithAi({
      prompt: aiPrompt.value.trim() || undefined,
      metric: presetMetric ?? ruleForm.metric,
      hostIds: ruleForm.scope === 'hosts' && selectedHosts.value.length ? selectedHosts.value : undefined,
    }, request.signal)
    if (request.signal.aborted) return
    if (resp.code !== 0 || !resp.data) {
      throw new Error(resp.message || 'AI 生成告警规则失败')
    }
    const d = resp.data
    if (presetMetric && d.metric !== presetMetric) throw new Error('模型返回的指标与所选预设不一致')
    Object.assign(ruleForm, {
      name: d.name,
      metric: d.metric,
      comparator: d.comparator,
      threshold: d.threshold,
      durationCount: d.durationCount,
      priority: d.priority,
      level: d.level,
      scope: d.scope,
      targetIds: d.targetIds || '',
      enabled: d.enabled ?? 1,
    })
    aiReason.value = d.reason || ''
    aiAnalyzedHosts.value = d.analyzedHosts || 0
    ElMessage.success('已生成规则草稿，确认后点击保存生效')
  } catch (e) {
    if (!request.signal.aborted) aiDraftError.value = toErrorText(e, 'AI 生成告警规则失败') + '。表单保留了生成前的值。'
  } finally {
    if (draftRequest === request) {
      draftRequest = undefined
      aiDrafting.value = false
    }
  }
}

function parseRuleHostIds(raw?: string | null): number[] {
  return (raw || '')
    .split(',')
    .map(s => Number(s.trim()))
    .filter(n => Number.isSafeInteger(n) && n > 0)
}

function askAiEvaluateRule(rule: AlertRuleForm) {
  if (!router) return
  const ids = rule.scope === 'hosts' ? parseRuleHostIds(rule.targetIds) : []
  const target = ids.length === 1
    ? { hostId: ids[0] }
    : { allHosts: true as const }
  const label = rule.name?.trim() ? `「${rule.name.trim()}」` : '当前告警规则草稿'
  const prompt = [
    `请帮我评估告警规则 ${label} 的阈值与连续采样配置是否合理（仅做只读核查）：`,
    `- 触发条件：${ruleCondition(rule)}`,
    `- 事故等级：${rule.priority || 'P2'}`,
    `- 作用范围：${ids.length ? `指定主机 #${ids.join(', #')}` : '全部主机'}`,
    '请查看目标主机当前及近期负载/资源占用情况，判断该阈值是否存在误报或漏报风险，并给出优化建议。',
  ].join('\n')
  ruleDialog.value = false
  void router.push(resourceChat(target, prompt, true))
}

function askAiReviewRules() {
  if (!router) return
  const summary = rules.value.length
    ? rules.value.map(r => `- ${r.name} [${priorityOf(r)}]：${ruleCondition(r)}（${scopeText(r)}，${r.enabled ? '启用' : '停用'}）`).join('\n')
    : '- 尚未配置任何告警规则'
  const prompt = [
    '请结合当前全部受管主机的真实资源负载与服务角色，帮我做一次只读巡检并评估现有告警规则覆盖度：',
    summary,
    '请指出可能存在的监控盲区、过于敏感或过于宽松的阈值，并给出具体的规则补充建议。',
  ].join('\n')
  void router.push(resourceChat({ allHosts: true }, prompt, true))
}

async function submitRule() {
  if (submitting.value) return
  submitting.value = true
  try {
    const payload: AlertRuleForm = {
      ...ruleForm,
      level: ruleForm.priority === 'P0' || ruleForm.priority === 'P1' ? 'critical' : 'warning',
      targetIds: ruleForm.scope === 'hosts' ? ruleForm.targetIds : null,
    }
    const resp =
      editingRuleId.value === null
        ? await createAlertRule(payload)
        : await updateAlertRule(editingRuleId.value, payload)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success(editingRuleId.value === null ? '已新增规则' : '已保存')
    ruleDialog.value = false
    await loadRules()
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    submitting.value = false
  }
}

async function onDeleteRule(r: AlertRule) {
  try {
    await ElMessageBox.confirm(
      `删除规则「${r.name}」？已产生的告警记录会保留。`,
      '删除规则',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    const resp = await deleteAlertRule(r.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success('已删除')
    await loadRules()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  }
}

function restoreRuleFocus() {
  void nextTick(() => ruleTrigger?.focus({ preventScroll: true }))
}

function timeText(iso: string | null | undefined): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return '—'
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function statusText(s: string): string {
  if (s === 'ack') return '已确认'
  if (s === 'resolved') return '已恢复'
  return '待处理'
}


onMounted(async () => {
  try {
    const me = await getMe()
    if (me.code === 0) isAdmin.value = me.data.admin
  } catch {
    /* 拿不到身份就按普通用户；规则标签页本就不显示 */
  }
  if (personal.value) await loadHosts()
  await loadAll()
})
</script>

<template>
  <div ref="workspace" class="sk-page alert-workspace alert-center" :aria-busy="loading">
    <RefreshProgress :pending="loading && (alerts.length > 0 || tab !== 'alerts')" />
    <ResourceHeading title="告警中心">
      <template #badge>
        <span v-if="tab === 'alerts' && stats && !levelFilter" class="unresolved" title="待处理和已确认的告警均计入未恢复告警">未恢复 {{ stats.open + stats.ack }}</span>
      </template>
      <template #actions>
        <button v-if="tab !== 'push'" class="sk-btn alert-refresh" :disabled="loading" @click="refresh"><RIcon name="refresh-cw" :size="15" />刷新</button>
      </template>
      <template #tabs>
        <ModuleTabs v-model="tab" :tabs="tabs" aria-label="告警视图" />
      </template>
    </ResourceHeading>

    <div class="sk-body">
      <template v-if="tab === 'alerts'">
        <div v-if="statsError" class="state state--error" role="alert">
          {{ statsError }} <button class="sk-btn" @click="loadStats">重试</button>
        </div>
        <section v-else class="alert-totals" aria-label="告警中心概览">
          <button class="summary-item tone-primary" :aria-pressed="statusFilter === 'open' && levelFilter !== 'critical'" @click="quickFilter('open', levelFilter === 'critical' ? '' : levelFilter)">
            <i class="alert-symbol"><RIcon name="bell-ring" :size="19"/></i><span>待处理</span>
            <span v-if="levelFilter === 'critical'" class="scope-link">全部等级</span>
            <strong v-else>{{ stats?.open ?? '—' }}</strong>
          </button>
          <button class="summary-item tone-danger" :aria-pressed="statusFilter === 'open' && levelFilter === 'critical'" title="查看全部待处理的 P0 和 P1 告警" @click="quickFilter('open', 'critical')">
            <i class="alert-symbol"><RIcon name="triangle-alert" :size="19"/></i><span>高优先级<small v-if="!levelFilter || levelFilter === 'critical'"> P0 / P1</small></span>
            <span v-if="levelFilter && levelFilter !== 'critical'" class="scope-link">P0 / P1</span>
            <strong v-else>{{ stats?.critical ?? '—' }}</strong>
          </button>
          <button class="summary-item tone-ack" :aria-pressed="statusFilter === 'ack'" @click="quickFilter('ack', levelFilter)">
            <i class="alert-symbol"><RIcon name="circle-check" :size="19"/></i><span>已确认</span><strong>{{ stats?.ack ?? '—' }}</strong>
          </button>
          <div class="summary-item tone-success"><i class="alert-symbol"><RIcon name="activity" :size="19"/></i><span>24h 恢复</span><strong>{{ stats?.resolvedToday ?? '—' }}</strong></div>
        </section>

        <section class="queue-panel alert-inbox" :class="{ 'reading-case': readingCase && selected }" aria-label="告警队列">
          <header class="queue-header">
            <h2>告警队列 <span v-if="stats && !alertsError" class="match-count" role="status">{{ stats.matched }} 条</span></h2>
            <button v-if="showP0Filter" type="button" class="p0-filter"
              aria-label="查看 P0，本页有紧急告警，筛选所有待处理的 P0 告警"
              title="本页有紧急告警，查看全部待处理的 P0 告警"
              @click="filterOpenP0">
              查看 P0<RIcon name="chevron-right" :size="14"/>
            </button>
            <div class="queue-filters">
              <select v-model="statusFilter" aria-label="按状态筛选告警" @change="onFilterChange">
                <option value="open">待处理</option><option value="ack">已确认</option>
                <option value="resolved">已恢复</option><option value="">全部状态</option>
              </select>
              <select ref="levelSelect" v-model="levelFilter" aria-label="按级别筛选告警" @change="onFilterChange">
                <option value="">全部等级</option><option value="critical">P0 / P1</option><option v-for="(name,key) in PRIORITIES" :key="key" :value="key">{{ key }} · {{ name }}</option>
              </select>
              <button v-if="levelFilter || statusFilter !== 'open'" class="reset-query" type="button" title="恢复待处理、全部等级" @click="quickFilter('open', '')"><RIcon name="rotate-ccw" :size="14"/>重置</button>
            </div>
          </header>
          <div v-if="alertsError" class="state state--error" role="alert">{{ alertsError }} <button class="sk-btn" @click="loadAlerts()">重试</button></div>
          <div v-else-if="alerts.length" class="triage-body">
            <nav ref="queueRegion" class="host-queue" :aria-label="'第 ' + (alertPage + 1) + ' 页，按主机分组'">
              <section v-for="group in hostGroups" :key="group.id" class="host-group">
                <h3><RIcon name="server" :size="15" /><span>{{ group.name }}</span><small>{{ group.rows.length }} 条</small></h3>
                <button v-for="row in group.rows" :key="row.id" class="queue-row"
                  :aria-pressed="selected?.id === row.id" aria-controls="alert-case" @click="selectAlert(row.id)">
                  <span class="level" :class="priorityOf(row)">{{ priorityText(row) }}</span>
                  <span class="row-title">{{ row.ruleName || METRIC_LABELS[row.metric] || row.metric }}</span>
                  <b class="row-value" v-if="row.value != null">{{ String(row.metric)==='ssh_failures' ? Math.round(row.value)+' 次' : row.value.toFixed(1)+(row.metric==='load1'?'':'%') }}</b>
                  <span class="row-meta"><time :datetime="row.lastAt">{{ timeText(row.lastAt) }}</time> · {{ row.fireCount }} 次触发<template v-if="!statusFilter"> · {{ statusText(row.status) }}</template></span>
                  <RIcon class="row-arrow" name="chevron-right" :size="16"/>
                </button>
              </section>
            </nav>
            <div v-if="selected" id="alert-case" ref="caseRegion" class="case-panel" role="region" aria-label="告警详情" tabindex="-1" @keydown.esc="returnToQueue">
              <button type="button" class="queue-back" @click="returnToQueue"><RIcon name="chevron-left" :size="16"/>返回告警队列</button>
              <AlertCase :alert="selected" :metric="METRIC_LABELS[selected.metric] || selected.metric" :status="statusText(selected.status)"
                :admin="isAdmin" :diagnosing="startingDiagnoses.has(selected.id)" :updating="updatingAlerts.get(selected.id)"
                @update="updateStatus" @diagnose="onDiagnose">
                <TeamAlertClaim v-if="!personal && selected.teamId" :key="selected.id" :alert="selected" />
              </AlertCase>
            </div>
          </div>
          <PanelState v-else-if="alertsPending || loading" kind="loading" title="正在读取告警…" />
          <EmptyState v-else icon="bell" class="alerts-blank"
            :title="!levelFilter && statusFilter === 'open' ? '暂无待处理告警' : statusFilter||levelFilter?'当前筛选条件下暂无告警':'暂无告警记录'"
            :sub="statusFilter||levelFilter?'查看全部告警，了解已确认或已恢复的记录。':'触发告警规则后，可在这里查看和处理告警。'">
            <button v-if="statusFilter || levelFilter" class="sk-btn sk-btn-primary" @click="quickFilter('', '')">查看全部告警<RIcon name="arrow-right" :size="16"/></button>
            <button v-else-if="canManageRules" class="sk-btn sk-btn-primary" @click="tab = 'rules'">查看告警规则<RIcon name="arrow-right" :size="16"/></button>
          </EmptyState>
          <PanelPager v-if="stats && !alertsError" :page="alertPage" :page-size="ALERT_PAGE_SIZE" :total="stats.matched" :pager-count="5" @update:page="goAlertPage" />
        </section>
      </template>

      <AlertPushSettings v-else-if="tab === 'push'" />
      <section v-else class="queue-panel rule-list" aria-label="告警规则">
        <header class="queue-header">
          <h2>规则清单 <span v-if="!loading && !rulesPending && !rulesError" class="match-count">{{ rules.length }} 条</span></h2>
          <div class="rule-head-actions">
            <button type="button" class="sk-btn sk-btn-ai" @click="askAiReviewRules">AI 评估规则覆盖</button>
            <button class="sk-btn sk-btn-primary" @click="openCreateRule">新增规则</button>
          </div>
        </header>
        <div v-if="rulesError" class="state state--error" role="alert">{{ rulesError }} <button class="sk-btn" @click="loadRules">重试</button></div>
        <ul v-else-if="rules.length">
          <li v-for="rule in rules" :key="rule.id">
            <div class="rule-name"><b>{{ rule.name }}</b><span class="level" :class="priorityOf(rule)">{{ priorityText(rule) }}</span></div>
            <div class="rule-expression">{{ ruleCondition(rule) }}</div>
            <span class="rule-scope"><span class="rule-status" :class="{ enabled: rule.enabled }">{{ rule.enabled ? '已启用' : '已停用' }}</span>{{ scopeText(rule) }}</span>
            <div class="rule-actions">
              <button type="button" class="link-btn link-btn-ai" @click="askAiEvaluateRule(rule)">AI 评估</button>
              <template v-if="rule.editable !== false"><button class="link-btn" @click="openEditRule(rule)">编辑</button><button class="link-btn danger" @click="onDeleteRule(rule)">删除</button></template>
              <span v-else>只读</span>
            </div>
          </li>
        </ul>
        <PanelState v-else-if="loading || rulesPending" kind="loading" title="正在读取告警规则…" />
        <p v-else class="queue-empty">尚未配置告警规则</p>
      </section>
    </div>

    <el-dialog
      v-model="ruleDialog"
      :title="editingRuleId === null ? '新增告警规则' : '编辑告警规则'"
      width="min(580px, 94vw)"
      append-to-body
      @closed="restoreRuleFocus"
     align-center>
      <section class="ai-rule-box" aria-label="AI 辅助生成规则">
        <div class="ai-rule-head">
          <span class="ai-rule-title">
            <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M12 3l1.9 4.9L19 10l-5.1 2.1L12 17l-1.9-4.9L5 10l5.1-2.1L12 3z" />
            </svg>
            AI 智能生成规则
          </span>
          <span class="ai-rule-hint">自动读取主机近 60 次采样基线与已有规则</span>
        </div>
        <div class="ai-rule-row">
          <el-input
            v-model="aiPrompt"
            maxlength="600"
            clearable
            placeholder="描述监控诉求，如：Debian 12-2 内存持续超 80% 发 P1 告警（留空按基线推荐）"
            @keyup.enter="generateRuleWithAi()"
          />
          <el-button class="sk-btn-ai" :loading="aiDrafting" @click="generateRuleWithAi()">
            {{ aiDrafting ? '生成中…' : 'AI 生成' }}
          </el-button>
        </div>
        <div class="ai-rule-presets">
          <button
            v-for="preset in AI_RULE_PRESETS"
            :key="preset.label"
            type="button"
            class="ai-preset-chip"
            :disabled="aiDrafting"
            @click="generateRuleWithAi(preset.prompt)"
          >{{ preset.label }}</button>
        </div>
        <p v-if="aiDraftError" role="alert">{{ aiDraftError }}</p>
        <div v-if="aiReason" class="ai-rule-reason" role="status">
          <strong>AI 建议依据</strong>
          <span>{{ aiReason }}</span>
          <small v-if="aiAnalyzedHosts > 0">已结合 {{ aiAnalyzedHosts }} 台主机监控基线</small>
        </div>
      </section>

      <el-form :model="ruleForm" label-width="84px" class="alert-rule-form">
        <p class="rule-preview"><strong>触发条件</strong> {{ ruleCondition(ruleForm) }}</p>
        <el-form-item label="名称" required>
          <el-input v-model="ruleForm.name" maxlength="64" placeholder="例如：CPU 持续偏高" />
        </el-form-item>
        <el-form-item label="指标">
          <el-select v-model="ruleForm.metric" style="width: 100%">
            <el-option label="CPU 使用率" value="cpu" />
            <el-option label="内存使用率" value="mem" />
            <el-option label="磁盘使用率" value="disk" />
            <el-option label="1 分钟负载" value="load1" />
          </el-select>
        </el-form-item>
        <el-form-item label="条件">
          <div class="rule-condition">
            <div class="rule-comparison">
            <el-select v-model="ruleForm.comparator" aria-label="比较条件" style="width: 82px">
              <el-option label=">" value="gt" />
              <el-option label="≥" value="ge" />
              <el-option label="<" value="lt" />
              <el-option label="≤" value="le" />
            </el-select>
            <el-input-number
              v-model="ruleForm.threshold"
              aria-label="告警阈值"
              :min="0"
              :max="ruleForm.metric === 'load1' ? 100000 : 100"
              :controls="false"
              style="width: 96px"
            />
            <span v-if="['cpu', 'mem', 'disk'].includes(ruleForm.metric)" class="rule-unit">%</span>
            </div>
            <div class="rule-duration">
            <span class="rule-unit">连续</span>
            <el-input-number
              v-model="ruleForm.durationCount"
              aria-label="连续采样次数"
              :min="1"
              :max="60"
              :controls="false"
              style="width: 72px"
            />
            <span class="rule-unit">次采样</span>
            </div>
          </div>
        </el-form-item>
        <el-form-item label="级别">
          <el-select v-model="ruleForm.priority" style="width: 100%" aria-label="事故等级">
            <el-option v-for="(name,key) in PRIORITIES" :key="key" :label="key + ' · ' + name" :value="key" />
          </el-select>
        </el-form-item>
        <el-form-item label="作用范围">
          <el-select v-model="ruleForm.scope" style="width: 100%">
            <el-option :label="personal ? '我的全部主机' : '全部主机'" value="all" />
            <el-option label="指定主机" value="hosts" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="ruleForm.scope === 'hosts'" label="主机">
          <template v-if="hosts.length || personal">
            <el-select v-model="selectedHosts" multiple filterable placeholder="选择主机" style="width: 100%">
              <el-option v-for="host in hosts" :key="host.id" :label="host.name" :value="host.id" />
            </el-select>
            <div v-if="hostsError" role="alert">{{ hostsError }} <button type="button" class="sk-btn" @click="loadHosts">重试</button></div>
          </template>
          <el-input v-else v-model="ruleForm.targetIds" placeholder="主机 ID，逗号分隔" />
        </el-form-item>
        <el-form-item label="启用">
          <el-select v-model="ruleForm.enabled" style="width: 100%">
            <el-option label="启用" :value="1" />
            <el-option label="停用" :value="0" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <div class="rule-dialog-foot">
          <button type="button" class="link-btn link-btn-ai rule-ai-eval" @click="askAiEvaluateRule(ruleForm)">交由 AI 评估阈值 ↗</button>
          <div class="rule-dialog-foot-right">
            <el-button @click="ruleDialog = false">取消</el-button>
            <el-button type="primary" :loading="submitting" :disabled="aiDrafting" @click="submitRule">保存</el-button>
          </div>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>

.alert-workspace.alert-center {container:alert-space / inline-size;display:block;font-variant-numeric:tabular-nums}
.alert-workspace.alert-center > .sk-body {gap:14px;margin-top:14px}
.alert-center .unresolved,.match-count {
  display:inline-flex;align-items:center;background:var(--accent-soft);color:var(--accent);
  font:550 12.5px/1.65 var(--font-sans);padding:1px 8px;border-radius:7px;white-space:nowrap;
}
.alert-center .alert-refresh,.alert-center .reset-query,.alert-center .queue-back {
  display:inline-flex;align-items:center;justify-content:center;gap:6px;
}
.alert-center .alert-refresh {min-width:80px}
.alert-center .reset-query,.alert-center .queue-back {
  border:0;padding:0 5px;min-height:36px;color:var(--accent);
  background:transparent;cursor:pointer;font:500 13px var(--font-sans);white-space:nowrap;
}
.alert-center .queue-back {display:none}
.alert-center .alert-totals,.alert-center .queue-panel {
  min-width:0;border:1px solid var(--border);border-radius:var(--shell-radius,16px);
  background:var(--bg-card);box-shadow:var(--shadow-card);overflow:hidden;
}
.alert-totals {display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:4px;padding:6px}
.alert-center .alert-totals .summary-item {
  --tone:var(--accent);
  display:flex;align-items:center;gap:10px;min-width:0;padding:10px 16px;min-height:59px;
  border:1px solid transparent;border-radius:10px;color:var(--text);font:inherit;background:transparent;
}
.alert-center .alert-totals .tone-danger {--tone:var(--danger)}
.alert-center .alert-totals .tone-ack {--tone:var(--disk-tone)}
.alert-center .alert-totals .tone-success {--tone:var(--success)}
.alert-center .alert-totals button {cursor:pointer}
.alert-center .alert-totals button[aria-pressed=true] {
  background:color-mix(in srgb,var(--tone) 8%,var(--bg-card));
  border-color:color-mix(in srgb,var(--tone) 37%,var(--bg-card));
}
.alert-totals .alert-symbol {flex:none;display:grid;place-items:center;width:34px;height:34px;border-radius:10px;color:var(--tone);background:color-mix(in srgb,var(--tone) 9%,var(--bg-card))}
.alert-totals .summary-item span {font:550 14px/1.5 var(--font-sans);color:var(--text-muted);white-space:nowrap}
.alert-totals .summary-item small {font-size:12px}
.alert-center .alert-totals .summary-item strong {margin-left:auto;font:640 25px/1.2 var(--font-sans);letter-spacing:0;color:var(--text);overflow-wrap:anywhere}
.alert-center .alert-totals .tone-danger strong {color:var(--danger)}
.alert-center .summary-item .scope-link {margin-left:auto;color:var(--tone);font-weight:600}
.alert-center .queue-panel .queue-header {
  display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:10px;padding:12px 18px;border-bottom:1px solid var(--border);
}
.queue-panel .queue-header h2 {display:flex;align-items:center;gap:9px;margin:0;font-size:16px;font-weight:630;color:var(--text)}
.queue-header .match-count {background:var(--bg-inset);color:var(--text-muted)}
.p0-filter {
  display:inline-flex;align-items:center;gap:3px;margin-inline-end:auto;min-height:36px;padding:0 7px 0 10px;
  border:0;border-radius:8px;background:var(--danger-soft);color:var(--danger-text);
  font:600 13px var(--font-sans);white-space:nowrap;cursor:pointer;
}
.p0-filter:active {box-shadow:inset 0 0 0 1px currentColor}
.queue-filters,.rule-actions,.rule-name {display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.queue-filters select {
  min-width:116px;height:36px;padding:0 10px;
  border:1px solid var(--border-strong);border-radius:9px;background:var(--bg-input);
  color:var(--text);font:500 13px var(--font-sans);cursor:pointer;
}
.triage-body {display:grid;grid-template-columns:minmax(336px, .8fr) minmax(0,1.2fr)}
.alert-center .triage-body .host-queue {
  min-width:0;max-height:clamp(448px,calc(100dvh - 365px),760px);
  overflow:auto;overscroll-behavior:contain;scrollbar-width:thin;scroll-padding:12px;
  background:var(--bg-subtle);padding:0 12px 12px;border-inline-end:1px solid var(--border);
}
.alert-center .host-group h3 {
  display:flex;align-items:center;gap:7px;
  padding:10px 6px 6px;margin:0;line-height:1.45;font-size:13px;
}
.host-group h3 .rz-i {color:var(--text-muted)}
.host-group h3 span {min-width:0;overflow-wrap:anywhere}
.host-group h3 small {margin-left:auto;white-space:nowrap;font:500 12px var(--font-sans);color:var(--text-muted)}
.alert-center .host-queue .host-group .queue-row {
  width:100%;display:grid;grid-template-columns:auto minmax(0,1fr) auto 15px;
  align-items:center;gap:4px 9px;margin:0 0 5px;padding:9px 10px;min-height:60px;
  border:1px solid var(--border);border-radius:10px;cursor:pointer;
  text-align:left;background:var(--bg-card);color:var(--text);font:inherit;
}
.alert-center .host-queue .host-group .queue-row[aria-pressed=true] {background:var(--accent-soft);border-color:var(--accent)}
.alert-center .host-queue .queue-row .row-title {font:600 14px/1.45 var(--font-sans);overflow-wrap:anywhere;min-width:0}
.alert-center .queue-row .row-meta {grid-column:2/4;color:var(--text-muted);font-size:12px;line-height:1.5;overflow-wrap:anywhere}
.row-value {grid-area:1/3;font-weight:620;text-align:right;max-width:10ch;overflow-wrap:anywhere}
.row-arrow {grid-area:1/4/3/5;color:var(--text-muted)}
.queue-row[aria-pressed=true] .row-arrow {color:var(--accent)}
.alert-center .level {
  white-space:nowrap;font:600 12px/1.6 var(--font-sans);padding:2px 7px;
  border-radius:6px;color:var(--warn-text);background:var(--warn-soft);
}
.alert-center .level.P0 {color:var(--bg-card);background:var(--danger)}
.alert-center .level.P1 {color:var(--danger);background:var(--danger-soft)}
.alert-center .level.P3 {color:var(--text-muted);background:var(--bg-inset)}
.alert-center .case-panel {min-width:0;scroll-margin:12px}
.alert-center .case-panel:focus-visible {outline:2px solid var(--accent);outline-offset:-2px}
.alert-center .case-panel :deep(.claim-box) {
  background:var(--bg-subtle);border-color:var(--border);color:var(--text-muted);
  margin:14px 0 0;padding:9px 12px;gap:6px 10px;line-height:1.5;
}
.alert-center .case-panel :deep(.claim-box .sk-btn) {
  min-height:32px;font-size:13px;background:var(--bg-card);color:var(--accent);
  border:1px solid var(--accent-border);box-shadow:none;
}
.alert-center button:focus-visible,.alert-center select:focus-visible {outline:2px solid var(--accent);outline-offset:-2px}
.alert-center .rule-name,.rule-scope,.rule-expression {min-width:0;overflow-wrap:anywhere}
.alert-center .rule-name b {font-weight:600;line-height:1.5}
.rule-scope {display:flex;align-items:center;flex-wrap:wrap;gap:6px 9px;color:var(--text-muted);font-size:13px}
.rule-status {font:550 12px/1.55 var(--font-sans);padding:2px 7px;border-radius:6px;background:var(--bg-inset)}
.rule-status.enabled {background:var(--success-soft);color:var(--success)}
.rule-actions span {color:var(--text-muted);font-size:13px}
.alert-center :deep(.push-settings) {align-items:start;gap:15px}
.alert-center :deep(.push-settings > section) {border-radius:var(--shell-radius,14px)}
.alert-center :deep(.push-settings nav) {display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
.alert-center :deep(.push-settings nav button) {border-radius:9px;text-align:left;min-height:42px;line-height:1.5}
.alert-center :deep(.push-settings nav button small) {display:inline-block}
.alert-center :deep(.push-settings .recipients label) {min-height:33px}
.alert-center :deep(.push-settings .receipt-panel article) {grid-template-columns:minmax(0,1fr) minmax(0,1fr);gap:6px 14px}
.alert-center :deep(.receipt-panel article div:last-of-type) {text-align:right}
.alert-center :deep(.push-settings input[type=checkbox]) {height:16px;width:16px}
@container alert-space (min-width:960px) {
  .alert-center :deep(.push-settings) {grid-template-columns:minmax(0,1.4fr) minmax(370px,1fr)}
  .alert-center :deep(.push-settings > :only-child) {grid-column:1/-1}
}
@media(hover:hover){
  .p0-filter:hover {box-shadow:inset 0 0 0 1px currentColor}
  .alert-center .alert-totals button:enabled:hover,.alert-center .host-queue .host-group .queue-row:hover {border-color:var(--accent);background:var(--bg-hover)}
}
@container alert-space (max-width:1030px) {
  .alert-center .alert-totals .summary-item {padding:8px 11px;gap:7px}
  .alert-totals .summary-item small {display:none}
  .alert-center .alert-totals .summary-item strong {font-size:22px}
}
@container alert-space (max-width:760px) {
  .alert-workspace.alert-center :deep(.resource-heading .resource-head-row) {display:grid;grid-template-columns:minmax(0,1fr) auto;gap:5px}
  .alert-workspace.alert-center :deep(.resource-actions) {width:auto;justify-self:end}
  .alert-workspace.alert-center .alert-refresh {min-height:40px;min-width:70px;padding-inline:9px}
  .alert-center .alert-totals {gap:1px;padding:4px}
  .alert-center .alert-totals .summary-item {padding:7px 2px;flex-direction:column;gap:3px;justify-content:center;min-height:64px}
  .alert-totals .summary-item span {font-size:12px}
  .alert-totals .alert-symbol {display:none}
  .alert-center .alert-totals .summary-item strong {margin:0;font-size:21px}
  .alert-center .summary-item .scope-link {margin:0;line-height:25px}
  .alert-center .queue-panel .queue-header {padding:11px 13px;gap:7px 10px}
  .alert-center .triage-body {grid-template-columns:minmax(0,1fr)}
  .alert-center .triage-body .host-queue {max-height:none;overflow:visible;border-inline-end:0;padding:0 9px 10px}
  .alert-inbox:not(.reading-case) .case-panel,.alert-center .queue-panel.reading-case .queue-header,
  .reading-case .host-queue,.reading-case :deep(.p-pager) {display:none}
  .alert-center .queue-back {display:inline-flex;margin:3px 9px;min-height:40px}
  .queue-filters {gap:6px}
  .queue-filters select {height:40px;padding-inline:7px;min-width:0}
  .alert-center .queue-panel :deep(.p-pager) {flex-wrap:wrap}
  .alert-center .rule-list li {display:flex;flex-direction:column;align-items:stretch;gap:8px;padding:14px}
  .rule-list .rule-name {display:grid;grid-template-columns:minmax(0,1fr) auto}
  .rule-list .rule-actions button {min-height:37px}
  .rule-list .rule-scope {font-size:12px}
  .alert-center .rule-head-actions {gap:6px}
  .alert-center .rule-head-actions .sk-btn {min-height:40px;padding-inline:9px}
}
@container alert-space (max-width:500px) {
  .alert-center .alert-inbox .queue-filters {width:100%;flex-wrap:nowrap}
  .queue-filters select {flex:1;max-width:100%;font-size:14px}
  .alert-center .host-queue .host-group .queue-row {gap:4px 6px;padding:9px;grid-template-columns:auto minmax(0,1fr) auto 14px}
  .alert-center :deep(.push-settings .receipt-panel article) {grid-template-columns:minmax(0,1fr)}
  .alert-center :deep(.receipt-panel article div:last-of-type) {display:flex;align-items:center;flex-wrap:wrap;gap:4px 12px;text-align:left}
  .alert-center :deep(.push-settings nav button) {font-size:13px}
}
@container alert-space (max-width:345px) {
  .alert-center .unresolved {display:none}
  .alert-center .host-queue .host-group .queue-row {grid-template-columns:auto minmax(0,1fr) auto}
  .queue-row .row-arrow {display:none}
  .queue-row .row-meta {grid-column:1/-1}
  .alert-center .queue-row .level {padding-inline:5px}
}

.queue-empty { display: grid; justify-items: center; text-align: center; gap: 8px; margin: 0; padding: 48px 24px; color: var(--text-muted); }
.queue-empty-ico { width: 48px; height: 48px; border-radius: 12px; background: var(--accent-soft); border: 1px solid var(--accent-border); color: var(--accent); display: grid; place-items: center; margin-bottom: 4px; }
.queue-empty strong { color: var(--text); font-size: 15px; font-weight: 600; }
.queue-empty-sub { margin: 0 0 6px; max-width: 420px; font-size: var(--fs-xs); color: var(--text-muted); line-height: 1.5; }
.state { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; padding: 16px; background: var(--bg-card); }
.state--error { color: var(--danger-text); }
.rule-list ul { padding: 0; margin: 0; list-style: none; }
.rule-list li { display: grid; grid-template-columns: minmax(0,1.1fr) minmax(0,1.25fr) minmax(0,.95fr) 180px; gap: 8px 18px; align-items: center; padding: 16px 20px; overflow-wrap: anywhere; }
.rule-list .rule-actions { justify-content:flex-end; }
.rule-list li + li { border-top: 1px solid var(--border); }
.rule-head-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
 .rule-condition, .rule-comparison, .rule-duration { display:flex;align-items:center;gap:6px;min-width:0 }
.rule-condition { flex-wrap:wrap;gap:8px 12px }
.rule-comparison, .rule-duration { max-width:100% }
@media(max-width:560px){
  .alert-rule-form :deep(.el-form-item){display:block;margin-bottom:14px}
  .alert-rule-form :deep(.el-form-item__label){display:block;float:none;text-align:left;width:auto!important;height:auto;line-height:1.5;margin:0 0 6px}
  .alert-rule-form :deep(.el-form-item__content){margin-left:0!important}
  .rule-condition{width:100%;align-items:flex-start;flex-direction:column}
  .rule-duration .rule-unit:first-child{min-width:82px}
  .rule-dialog-foot .rule-ai-eval{white-space:normal}
}
.rule-preview { background: var(--bg-subtle); border: 1px solid var(--border); border-radius: 9px; margin: 0 0 14px; padding: 10px 12px; font-size: 13px; overflow-wrap: anywhere; }
.rule-preview strong { margin-right: 6px; }
.rule-unit { font-size: 13px; color: var(--text-muted); white-space: nowrap; }

.ai-rule-box {
  margin-bottom: 14px;
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--accent-border);
  background: linear-gradient(135deg, color-mix(in srgb, var(--accent) 5%, var(--bg-card)) 0%, var(--bg-subtle) 100%);
  display: flex;
  flex-direction: column;
  gap: 9px;
}
.ai-rule-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px 10px;
}
.ai-rule-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--accent);
}
.ai-rule-hint {
  font-size: 11.5px;
  color: var(--text-faint);
}
.ai-rule-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.ai-rule-row :deep(.el-input) { flex: 1; min-width: 0; }
.ai-rule-presets {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.ai-preset-chip {
  height: 24px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px solid var(--border-strong);
  background: var(--bg-card);
  color: var(--text-muted);
  font: inherit;
  font-size: 11.5px;
  cursor: pointer;
  transition: color var(--dur-fast), background-color var(--dur-fast), border-color var(--dur-fast), transform var(--dur-fast);
}
.ai-preset-chip:hover:not(:disabled) {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}
.ai-preset-chip:disabled { opacity: 0.55; cursor: not-allowed; }
.ai-rule-reason {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--bg-card);
  border: 1px solid var(--border);
  font-size: 12.5px;
  line-height: 1.55;
  color: var(--text);
}
.ai-rule-reason strong { font-size: 11.5px; color: var(--accent); font-weight: 600; }
.ai-rule-reason small { font-size: 11px; color: var(--text-faint); }

.rule-dialog-foot {
  width:100%;min-width:0;flex-wrap:wrap;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.rule-dialog-foot-right {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}
.rule-ai-eval {
  font-size: 13px;
  padding-inline: 6px;
}
</style>

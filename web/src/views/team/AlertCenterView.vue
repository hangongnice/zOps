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
import { PRIORITIES, priorityOf, priorityText, type AlertPriority } from '@/utils/alertPriority'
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
  selectedId.value = id
  await nextTick()
  caseRegion.value?.focus({ preventScroll: true })
  if (caseRegion.value && caseRegion.value.getBoundingClientRect().top >= window.innerHeight * 0.7) {
    caseRegion.value.scrollIntoView({ block: 'start' })
  }
}
const rules = ref<AlertRule[]>([])
const statusFilter = ref('open')
const levelFilter = ref('')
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
let rulesVersion = 0

const startingDiagnoses = reactive(new Set<number>())
const updatingAlerts = reactive(new Set<number>())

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
  if (statusFilter.value === status && levelFilter.value === level) return
  statusFilter.value = status
  levelFilter.value = level
  onFilterChange()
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
  if (!a.canOperate || updatingAlerts.has(a.id)) return
  updatingAlerts.add(a.id)
  try {
    const resp = action === 'ack' ? await ackAlert(a.id) : await resolveAlert(a.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success(action === 'ack' ? '已确认' : '已标记恢复')
    await Promise.all([loadStats(), loadAlerts()])
  } catch (e) {
    ElMessage.error(toErrorText(e, '操作失败'))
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
  <div class="sk-page alert-workspace" :aria-busy="loading">
    <RefreshProgress :pending="loading && (alerts.length > 0 || tab !== 'alerts')" />
    <ResourceHeading title="告警中心">
      <template #meta>{{ tab === 'alerts' ? '待处理和已确认的告警均计入未恢复告警' : tab === 'rules' ? '设置触发条件、告警等级和适用主机' : '设置推送渠道并查看发送记录' }}</template>
      <template #actions>
        <button v-if="tab !== 'push'" class="sk-btn" @click="refresh">刷新</button>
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
        <section v-else class="triage-summary" aria-label="告警中心概览">
          <div class="summary-title">
            <h2>告警态势</h2>
            <span>{{ levelFilter === 'critical' ? 'P0 / P1' : levelFilter ? levelFilter + ' · ' + PRIORITIES[levelFilter as AlertPriority] : '全部等级' }}</span>
          </div>
          <button class="summary-item tone-primary" :class="{ 'is-active': statusFilter === 'open' && !levelFilter }" @click="quickFilter('open', levelFilter)">
            <i class="alert-symbol"><RIcon name="bell-ring" :size="19"/></i><span>待处理</span><strong>{{ stats?.open ?? '—' }}</strong>
          </button>
          <button class="summary-item tone-danger" :class="{ urgent: stats && stats.critical > 0, 'is-active': statusFilter === 'open' && levelFilter === 'critical' }" :disabled="['P2','P3'].includes(levelFilter)" @click="quickFilter('open', ['P0','P1'].includes(levelFilter) ? levelFilter : 'critical')">
            <i class="alert-symbol"><RIcon name="triangle-alert" :size="19"/></i><span>高优先级 · P0 / P1</span><strong>{{ stats?.critical ?? '—' }}</strong>
          </button>
          <button class="summary-item tone-ack" :class="{ 'is-active': statusFilter === 'ack' }" @click="quickFilter('ack', levelFilter)">
            <i class="alert-symbol"><RIcon name="circle-check" :size="19"/></i><span>已确认</span><strong>{{ stats?.ack ?? '—' }}</strong>
          </button>
          <div class="summary-item tone-success"><i class="alert-symbol"><RIcon name="activity" :size="19"/></i><span>近 24 小时恢复</span><strong>{{ stats?.resolvedToday ?? '—' }}</strong></div>
        </section>

        <section class="queue-panel" aria-label="告警队列">
          <header class="queue-header">
            <h2>告警队列</h2>
            <div class="queue-filters">
              <select v-model="statusFilter" aria-label="按状态筛选告警" @change="onFilterChange">
                <option value="open">待处理</option><option value="ack">已确认</option>
                <option value="resolved">已恢复</option><option value="">全部状态</option>
              </select>
              <select v-model="levelFilter" aria-label="按级别筛选告警" @change="onFilterChange">
                <option value="">全部等级</option><option value="critical">P0 / P1</option><option v-for="(name,key) in PRIORITIES" :key="key" :value="key">{{ key }} · {{ name }}</option>
              </select>
            </div>
          </header>
          <div v-if="alertsError" class="state state--error" role="alert">{{ alertsError }} <button class="sk-btn" @click="loadAlerts()">重试</button></div>
          <div v-else-if="alerts.length" class="triage-body">
            <nav class="host-queue" :aria-label="'第 ' + (alertPage + 1) + ' 页，按主机分组'">
              <section v-for="group in hostGroups" :key="group.id" class="host-group">
                <h3>{{ group.name }} <small>{{ group.rows.length }} 条</small></h3>
                <button v-for="row in group.rows" :key="row.id" class="queue-row"
                  :aria-pressed="selected?.id === row.id" @click="selectAlert(row.id)">
                  <span class="row-title">{{ row.ruleName || METRIC_LABELS[row.metric] || row.metric }}</span>
                  <span class="level" :class="priorityOf(row)">{{ priorityText(row) }}</span>
                  <span class="row-meta"><b class="rz-event-value" v-if="row.value != null">{{String(row.metric)==='ssh_failures'?Math.round(row.value)+' 次':row.value.toFixed(1)+(row.metric==='load1'?'':'%')}}　</b>{{ timeText(row.lastAt) }} · {{ row.fireCount }} 次触发<template v-if="!statusFilter"> · {{ statusText(row.status) }}</template></span>
                </button>
              </section>
            </nav>
            <div v-if="selected" ref="caseRegion" class="case-panel" role="region" aria-label="告警详情" tabindex="-1">
              <TeamAlertClaim v-if="!personal && selected.teamId" :key="selected.id" :alert="selected" />
              <AlertCase :alert="selected" :metric="METRIC_LABELS[selected.metric] || selected.metric" :status="statusText(selected.status)"
                :admin="isAdmin" :diagnosing="startingDiagnoses.has(selected.id)" :updating="updatingAlerts.has(selected.id)"
                @update="updateStatus" @diagnose="onDiagnose" />
            </div>
          </div>
          <PanelState v-else-if="alertsPending || loading" kind="loading" title="正在读取告警…" />
          <EmptyState v-else icon="bell" class="alerts-blank"
            :title="!levelFilter && statusFilter === 'open' ? '暂无待处理告警' : statusFilter||levelFilter?'当前筛选条件下暂无告警':'暂无告警记录'"
            :sub="statusFilter||levelFilter?'查看全部告警，了解已确认或已恢复的记录。':'触发告警规则后，可在这里查看和处理告警。'">
            <button v-if="statusFilter || levelFilter" class="sk-btn sk-btn-primary" @click="quickFilter('', '')">查看全部告警<RIcon name="arrow-right" :size="16"/></button>
            <button v-else-if="canManageRules" class="sk-btn sk-btn-primary" @click="tab = 'rules'">查看告警规则<RIcon name="arrow-right" :size="16"/></button>
          </EmptyState>
          <PanelPager v-if="stats && !alertsError" :page="alertPage" :page-size="ALERT_PAGE_SIZE" :total="stats.matched" @update:page="goAlertPage" />
        </section>
      </template>

      <AlertPushSettings v-else-if="tab === 'push'" />
      <section v-else class="queue-panel rule-list" aria-label="告警规则">
        <header class="queue-header">
          <h2>规则清单</h2>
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
            <span class="rule-scope">{{ scopeText(rule) }} · {{ rule.enabled ? '已启用' : '已停用' }}</span>
            <div class="rule-actions">
              <button type="button" class="link-btn link-btn-ai" @click="askAiEvaluateRule(rule)">AI 评估</button>
              <template v-if="rule.editable !== false"><button class="link-btn" @click="openEditRule(rule)">编辑</button><button class="link-btn danger" @click="onDeleteRule(rule)">删除</button></template>
              <span v-else>只读</span>
            </div>
          </li>
        </ul>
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
.alert-workspace { container: alert-space / inline-size; display: block; }
.alert-workspace > * + * { margin-top: 10px; }
.alert-workspace > .sk-body { gap: 10px; }
.triage-summary, .queue-panel { border: 1px solid var(--card-border); border-radius: var(--r-md); background: var(--bg-card); box-shadow: var(--shadow-card); overflow: hidden; }
.triage-summary { display: grid; grid-template-columns: minmax(120px, 1.1fr) repeat(4, minmax(0,1fr)); align-items: stretch; }
.summary-title, .summary-item { align-content: center; display: grid; gap: 6px; padding: 16px 20px; }
.summary-title { border-inline-start: 3px solid var(--accent); background: var(--bg-subtle); }
.summary-title h2 { margin: 0; font-size: 16px; font-weight: 600; color: var(--text); }
.summary-title span, .summary-item span, .row-meta, .rule-scope, .rule-actions span { color: var(--text-muted); font-size: var(--fs-sm); }
.summary-item { position: relative; color: var(--text); font: inherit; text-align: start; background: transparent; border: 0; border-left: 1px solid var(--border); transition: background-color 150ms ease, box-shadow 150ms ease; }
.summary-item > span { display: inline-flex; align-items: center; gap: 6px; }
.sum-dot { width: 7px; height: 7px; border-radius: 50%; flex: none; background: var(--accent); }
.summary-item.tone-danger .sum-dot { background: var(--danger); }
.summary-item.tone-ack .sum-dot { background: var(--text-muted); }
.summary-item.tone-success .sum-dot { background: var(--success); }
.summary-item.is-active { background: var(--accent-soft); box-shadow: inset 0 -2px 0 var(--accent); }
button.summary-item { cursor: pointer; }
button.summary-item:hover:not(:disabled) { background: var(--bg-hover); }
button.summary-item:disabled { cursor: default; }
.summary-item strong { font: 600 26px/1.15 var(--font-mono); font-variant-numeric: tabular-nums; }
.urgent strong { color: var(--danger-text); }
.queue-header { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 10px; padding: 14px 20px; border-bottom: 1px solid var(--border); }
.queue-header h2 { position: relative; padding-left: 12px; font-size: 16px; font-weight: 500; margin: 0; color: var(--text); }
.queue-header h2::before { content: ''; position: absolute; left: 0; top: 50%; width: 4px; height: 14px; margin-top: -7px; border-radius: 10px; background: var(--accent); }
.queue-filters, .rule-actions, .rule-name { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.queue-filters select { min-width: 96px; height: 32px; border: 1px solid var(--border-strong); border-radius: var(--r-sm); background: var(--bg-input); color: var(--text); font: inherit; padding-inline: 8px; }
.triage-body { display: grid; grid-template-columns: minmax(220px, .82fr) minmax(0, 1.4fr); }
.host-queue { max-height: min(68vh, 720px); overflow: auto; padding: 4px 12px 12px; border-inline-end: 1px solid var(--card-border); }
.host-group h3 { display: flex; align-items: baseline; gap: 8px; margin: 16px 8px 6px; font-size: var(--fs-sm); overflow-wrap: anywhere; }
.host-group small { font-size: 12px; font-weight: 400; color: var(--text-muted); }
.queue-row { width: 100%; display: grid; grid-template-columns: minmax(0,1fr) auto; gap: 6px 8px; align-items: baseline; padding: 11px 12px; border: 1px solid transparent; border-radius: var(--r-sm); font: inherit; background: transparent; color: var(--text); cursor: pointer; text-align: start; }
.queue-row:hover { background: var(--bg-hover); }
.queue-row[aria-pressed=true] { background: var(--accent-soft); border-color: var(--accent-border); }
.row-title { font-weight: 550; overflow-wrap: anywhere; }
.row-meta { grid-column: 1 / -1; }
.level { white-space: nowrap; font-size: 12px; color: var(--warn-text); }
.level::before { content: ''; display: inline-block; vertical-align: middle; width: 6px; height: 6px; margin-right: 5px; border-radius: 50%; background: var(--warn); }
.level.P3 { color:var(--text-muted); } .level.P3::before { background:var(--text-muted); }
.level.P0,.level.P1 { color: var(--danger-text); } .level.P0::before,.level.P1::before { background: var(--danger); }
.case-panel { min-width: 0; scroll-margin-top: 12px; }
.case-panel:focus-visible { outline: 2px solid var(--accent); outline-offset: -2px; }
.queue-empty { display: grid; justify-items: center; text-align: center; gap: 8px; margin: 0; padding: 48px 24px; color: var(--text-muted); }
.queue-empty-ico { width: 48px; height: 48px; border-radius: 12px; background: var(--accent-soft); border: 1px solid var(--accent-border); color: var(--accent); display: grid; place-items: center; margin-bottom: 4px; }
.queue-empty strong { color: var(--text); font-size: 15px; font-weight: 600; }
.queue-empty-sub { margin: 0 0 6px; max-width: 420px; font-size: var(--fs-xs); color: var(--text-muted); line-height: 1.5; }
.state { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; padding: 16px; background: var(--bg-card); }
.state--error { color: var(--danger-text); }
.rule-list ul { padding: 0; margin: 0; list-style: none; }
.rule-list li { display: grid; grid-template-columns: minmax(120px,1fr) minmax(140px,1.3fr) minmax(120px,1fr) auto; gap: 8px 18px; align-items: center; padding: 16px 20px; overflow-wrap: anywhere; }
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
.rule-preview { background: var(--bg-subtle); border-left: 3px solid var(--accent); border-radius: 0 6px 6px 0; margin: 0 0 14px; padding: 10px 12px; font-size: 13px; overflow-wrap: anywhere; }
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
@container alert-space (max-width: 720px) {
  .triage-summary { grid-template-columns: repeat(4,minmax(0,1fr)); }
  .summary-title { grid-column: 1 / -1; display: flex; align-items: baseline; gap: 8px; padding: 10px 14px; border-bottom: 1px solid var(--border); }
  .summary-title h1 { font-size: 16px; }
  .summary-item { padding: 12px; }
  .triage-body { grid-template-columns: minmax(0,1fr); }
  .host-queue { max-height: 240px; border-inline-end: 0; border-bottom: 1px solid var(--card-border); }
  .rule-list li { grid-template-columns: minmax(0,1fr) auto; }
  .rule-expression, .rule-scope { grid-column: 1 / -1; }
  .rule-actions { grid-column: 2; grid-row: 1; }
}
@container alert-space (max-width: 420px) {
  .triage-summary { grid-template-columns: repeat(2,minmax(0,1fr)); }
  .summary-item { border-bottom: 1px solid var(--border); }
  .queue-header { padding: 12px; }
  .queue-filters select { min-width: 0; max-width: 100%; }
  .queue-panel :deep(.p-pager) { flex-wrap: wrap; }
}
</style>

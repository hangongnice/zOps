<script setup lang="ts">
import { firstBy, sameTargets } from '@/utils/rowIndex'
import '@/styles/pages/assistant.css'
import { useChatScroll } from '@/composables/useChatScroll'
import RIcon from '@/ridge/RIcon.vue'
import AssistantRail from "@/ridge/AssistantRail.vue"
import { workspaceKey } from '@/utils/workspace'
import { useDiagnosePreferences, THINK_OPTIONS } from '@/composables/useDiagnosePreferences'
import { toErrorText } from '@/api/http'
import DiagnoseContext from '@/components/diagnose/DiagnoseContext.vue'
import HostTargetPicker from '@/components/HostTargetPicker.vue'
import { computed, nextTick, onActivated, onBeforeUnmount, onDeactivated, onMounted, provide, reactive, ref, watch } from 'vue'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { releaseDraftFor, takeFaultReviewDraft, takeResourceChat, type MaterialSource } from '@/utils/resourceChat'
import { getCase } from '@/api/k8s'
import { onAuthRevoked } from '@/stores/auth'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { listHosts, type Host } from '@/api/host'
import { markUnconfirmed, sameTool, type MsgPayload, type StoredEvent } from '@/utils/sessionHistory'
import { routeId, type EntityId } from '@/utils/entityId'
import DiagnoseTopBar from '@/components/diagnose/DiagnoseTopBar.vue'
import { useDiagnoseLock } from '@/composables/useDiagnoseLock'
import { useEdition } from '@/composables/useEdition'
import DiagnoseTabBar from '@/components/diagnose/DiagnoseTabBar.vue'
import DiagnoseHeroIntro from '@/components/diagnose/DiagnoseHeroIntro.vue'
import DiagnoseToolCard from '@/components/diagnose/DiagnoseToolCard.vue'
import DiagnoseAvatar from '@/components/diagnose/DiagnoseAvatar.vue'
import DiagnoseComposer from '@/components/diagnose/DiagnoseComposer.vue'
import ThinkingOrb from '@/components/leibox/thinking-orb/ThinkingOrb.vue'
import { useDiagnoseActivity } from '@/composables/useDiagnoseActivity'
import { DIAGNOSE_CTX, type DiagnoseContext as DiagnoseCtx } from '@/composables/diagnoseContext'
import { useDiagnoseStream } from '@/composables/useDiagnoseStream'
import { DEFAULT_EXPERT_COLOR, useDiagnoseSession } from '@/composables/useDiagnoseSession'
import { useDiagnoseApproval } from '@/composables/useDiagnoseApproval'
import { useDiagnoseRemediation } from '@/composables/useDiagnoseRemediation'
import {
  applyExpertStarted, applyExpertOpinion, applyToolCall, applyToolResult,
  applySubagent, applySubagentStep, applyReport, applyReview,
  applyUsage, applyFinal, applyFailed, applyCancelled,
  type DiagnoseEventCtx,
} from '@/composables/diagnoseEvents'
import type { Msg, ExecutorInfo, SubagentView, ToolMsg } from '@/composables/diagnoseTypes'
import { useAttachments, MAX_MESSAGE_CHARS } from '@/composables/useAttachments'
import { useSessionTabs } from '@/composables/useSessionTabs'
import { useAutoChoose } from '@/composables/useAutoChoose'
import { listHostGroups, type HostGroup } from '@/api/hostGroup'
import {
  cancelFullAutoAccessRequest,
  checkFileProtection,
  getMySetting,
  submitFullAutoAccessRequest,
  updateMyApprovalMode,
  type ApprovalModeOption,
  type FullAutoAccessSummary,
} from '@/api/setting'
import { getFileVersions } from '@/api/fileVersion'
import { getMyLlmConfig, updateMyLlmConfig, setMyWebSearch } from '@/api/llm'
import { listPanelRoles, type PanelRole } from '@/api/panel'
import { orderedExperts, expertTags } from '@/config/expertCatalog'
import ApprovalDialog from '@/components/ApprovalDialog.vue'
import AttachmentManager from '@/components/AttachmentManager.vue'
import ConclusionCard from '@/components/ConclusionCard.vue'
import HandoffCreateDialog from '@/components/HandoffCreateDialog.vue'
import ExpertBadge from '@/components/ExpertBadge.vue'
import MdContent from '@/components/MdContent.vue'
import TurnUsagePill from '@/components/TurnUsagePill.vue'
import { shouldSendOnEnter } from '@/utils/composerKey'
import { isEmptyCommand } from '@/utils/report'
import { computeCoverage } from '@/utils/evidence'
import { buildFullMarkdown, buildSummaryMarkdown, downloadReport } from '@/utils/exportReport'
import { formatDuration } from '@/utils/tokens'
import { cancelChat, chat, enhancePrompt, type UsageStat } from '@/api/agent'

const route = useRoute()
const router = useRouter()
const viewActive = ref(true)
let authRevoked = false

const hosts = ref<Host[]>([])
const hostIndex = computed(() => firstBy(hosts.value, h => h.id))
const groups = ref<HostGroup[]>([])

const loadError = ref('')
const hostsLoading = ref(true)
const targetPicker = ref<InstanceType<typeof HostTargetPicker> | null>(null)
const hostId = ref<number | null>(null)
const groupId = ref<number | null>(null)
let groupDraft: { id: number; members: number[] } | null = null
const current = computed(() => hostId.value == null ? null : hostIndex.value.get(hostId.value) ?? null)

const currentGroup = computed(() => {
  const hit = groups.value.find((g) => g.id === groupId.value)
  return hit || null
})

const allHosts = ref(false)
const materialSource = ref<MaterialSource | null>(null)
const scriptChat = computed(() => materialSource.value?.kind === 'script')
const k8sSource = computed(() => materialSource.value?.kind === 'k8s' ? materialSource.value : null)
const caseNotice = ref('')
const hostIndependent = computed(() => scriptChat.value || !!k8sSource.value)

/** 当前会话的任务定位。部署模式需要管理员授权。 */
const taskMode = ref<'DIAGNOSE' | 'DEPLOY'>('DIAGNOSE')

/** 当前工作区：只影响「新会话归到哪个分组」，不影响主机与权限范围。 */
const workspaceId = ref<number | null>(null)
try {
  const saved = Number(localStorage.getItem(workspaceKey('aiops.workspace')))
  if (Number.isFinite(saved) && saved > 0) workspaceId.value = saved
} catch {
  // localStorage 不可用时保持未分组
}

// ==================== 团队版：资源锁管理（个人版不启用） ====================
const { personal } = useEdition()
const diagnoseLock = useDiagnoseLock()
const { tryLockResource, unlockResource, unlockAll, isLockedByMe } = diagnoseLock
// ==================== 企业版资源锁结束 ====================

watch(workspaceId, (v) => {
  try {
    if (v == null) localStorage.removeItem(workspaceKey('aiops.workspace'))
    else localStorage.setItem(workspaceKey('aiops.workspace'), String(v))
  } catch {
    // 忽略
  }
})

/** 协作方式：SOLO 单人 / PANEL 专家团（部署专家被点名时亲自执行，诊断专家只做会诊）。 */
const collabMode = ref<'SOLO' | 'PANEL'>('SOLO')
const collaborationChanging = ref(false)

/** 输入框左侧「+」菜单。 */
const showPlusMenu = ref(false)
/** 当前展开的子菜单。 */
const menuSection = ref<'expert' | null>(null)

/** 可召唤的专家名片。 */
const panelRoles = ref<PanelRole[]>([])
const expertQuery = ref('')
/** 已召唤的专家名，显示在输入框左侧。 */
const summonedExpert = ref('')

/**
 * 名片是异步加载的：切回历史会话时可能先拿到专家 key、后拿到名片，
 * 这时界面上会短暂显示裸 key（例如 container）。名片到位后补上中文名。
 */
watch(panelRoles, (roles) => {
  const key = summonedKeys.value[0]
  if (!key || !roles.length) return
  const role = roles.find((r) => r.key === key)
  if (role && summonedKeys.value.length === 1 && (!summonedExpert.value || summonedExpert.value === key)) {
    summonedExpert.value = role.name
  }
})
/** 已选择专家的 key：真正传给后端用于点将（名字只是给人看的）。 */
const summonedKeys = ref<string[]>([])

const currentExecutor = ref<ExecutorInfo | null>(null)

const expertResults = computed(() => {
  const k = expertQuery.value.trim().toLowerCase()
  const ordered = orderedExperts(panelRoles.value, k.length > 0)
  const list = k
    ? ordered.filter(
        (r) => `${r.name} ${r.description} ${expertTags(r).join(' ')}`.toLowerCase().includes(k),
      )
    : ordered
  return list.slice(0, 12)
})

async function summonExpert(role: PanelRole) {
  if (session.loading.value) return
  // 部署专家只有在部署任务里才会被后端认可为执行者。诊断台已合并为单入口：
  // 选中部署专家时自动切到部署模式，用户不需要自己先找开关。
  const modeNeedsSwitch = role.taskMode === 'DEPLOY' && taskMode.value !== 'DEPLOY'
  if (modeNeedsSwitch) {
    taskMode.value = 'DEPLOY'
  }

  summonedExpert.value = role.name
  summonedKeys.value = [role.key]
  showPlusMenu.value = false
  menuSection.value = null

  const collabNeedsSwitch = collabMode.value !== 'PANEL'
  if (collabNeedsSwitch) {
    collabMode.value = 'PANEL'
  }
  // 任务模式与协作方式都是会话级属性：已有会话（哪怕还是空的）都必须重建，
  // 否则后台会话按旧的诊断模式 / SOLO 模式创建，这次点将会被当成诊断专家。
  if ((modeNeedsSwitch || collabNeedsSwitch)
    && (msgs.value.length || running.value || sessionId.value)) {
    await startNewSession()
  }
  ElMessage.success(`已选择专家「${role.name}」`)
}

function clearSummon() {
  summonedExpert.value = ''
  summonedKeys.value = []
  if (collabMode.value === 'PANEL') {
    togglePanelRole()
  }
}

/**
 * 首页已合并为单入口：不再显示「诊断 / 部署」切换。
 * 场景由用户选中的专家或具体操作自动决定。
 */
const currentScene = computed<'DIAGNOSE' | 'DEPLOY'>(() => taskMode.value)

function pickScene(s: 'DIAGNOSE' | 'DEPLOY') {
  if (taskMode.value !== s) {
    switchTaskMode(s)
  }
}

// ==================== 多会话标签 ====================

const hasTarget = computed(
  () => k8sSource.value ? (sessionId.value != null || !caseNotice.value) : scriptChat.value || groupId.value != null || allHosts.value || hostId.value != null
)

const targetLabel = computed(() => {
  if (k8sSource.value) return k8sSource.value.namespace + ' / ' + k8sSource.value.name
  if (scriptChat.value) return '脚本库'
  if (groupId.value != null) {
    return currentGroup.value ? currentGroup.value.name : '已选资源对象'
  }
  if (allHosts.value) return '全部主机'
  const host = current.value
  if (host && host.name) return host.name
  return '未选择主机'
})

function resetSessionForTarget() {
  session.invalidate()
  if (groupDraft) { input.value = ''; groupDraft = null }
  materialSource.value = null
  // 倒计时挂在旧会话的结论卡上：清空会话就必须一起停，
  // 否则归零后会往刚建的新会话里凭空发一条自动选择的消息。
  cancelAutoChoose()
  replaceMessages([])
  resetSubagents()
  sessionId.value = null
  sessionModel.value = ''
  running.value = false
  currentExecutor.value = null
  liveUsage.value = null
  approval.reset()
  closeStream()
}

async function pickTarget(id: number | null) {
  if (running.value) {
    ElMessage.warning('会话进行中，请等待当前任务结束后再切换目标')
    return
  }
  if (groupId.value === null && (id === null ? allHosts.value : !allHosts.value && hostId.value === id)) return
  groupId.value = null
  if (id === null) {
    allHosts.value = true
    hostId.value = null
  } else {
    allHosts.value = false
    hostId.value = id
  }
  resetSessionForTarget()
}

async function pickGroup(id: number) {
  if (running.value) {
    ElMessage.warning('会话进行中，请等待当前任务结束后再切换目标')
    return
  }
  groupId.value = id
  allHosts.value = false
  hostId.value = null
  resetSessionForTarget()
}

/**
 * 一条消息。
 *
 * <p>每条都带一个稳定的 `id`，模板用它当 key。
 * 以前用数组下标当 key，切到另一个会话后 Vue 会复用上一个会话的组件实例 ——
 * 结论卡里"已选中的方案"还留在界面上，点任何方案都没反应（被 `if (chosen) return` 拦下），
 * 选项卡也显示"已提交"且锁死。
 */

/** 消息 id 自增。切换会话时不清零也没关系 —— 它只需要在同一批消息里唯一。 */
let msgSeq = 0
function nextMsgId(): string {
  msgSeq += 1
  return 'm' + msgSeq
}

const msgs = ref<Msg[]>([])
const historyExpanded = ref(false)
const historyStart = computed(() => historyExpanded.value ? 0 : Math.max(0, msgs.value.length - 50))
const visibleMessages = computed(() => msgs.value.slice(historyStart.value).map((m, offset) => ({ m, i: historyStart.value + offset })))
const input = ref('')

// 场景只填入草稿，服务部署和项目上线直接进入部署模式。
const moreScenarios = ref(false)
const choosingScenario = ref(false)
const opsShortcuts: Array<{
  label: string; detail: string; prompt: string; paths: string[]; deploy?: boolean
}> = [
  {
    label: '故障排查', detail: '异常定位与证据核对',
    prompt: '请协助定位故障。\n故障现象：\n发生时间：\n影响范围：',
    paths: ['M3 12h4l2-6 4 12 2-6h6'],
  },
  {
    label: '服务部署', detail: '运行环境与服务配置', deploy: true,
    prompt: '请协助部署服务，先核对运行环境、依赖和端口，再给出执行计划。\n服务与版本：\n验收条件：',
    paths: ['M3 4h18v7H3zM3 14h18v6H3z', 'M7 7.5h.01M7 17h.01'],
  },
  {
    label: '项目上线', detail: '版本发布与上线验证', deploy: true,
    prompt: '请协助完成项目上线，先检查发布条件，列出发布步骤、验证方法和回滚方案。\n项目与目标版本：\n发布环境：',
    paths: ['m12 4 5.5 5.5L12 15l-5.5-5.5z', 'M12 21v-6M5 19l3-3m11 3-3-3'],
  },
  {
    label: '主机巡检', detail: '系统健康与资源用量',
    prompt: '请执行一次主机健康巡检，核对 CPU、内存、磁盘与关键服务状态，并列出异常项及对应证据。',
    paths: ['M12 3l7 3v5c0 5-3 8-7 10-4-2-7-5-7-10V6z', 'M9 12l2 2 4-4'],
  },
  {
    label: '性能排查',
    detail: 'CPU、内存与系统负载',
    prompt: '请检查系统整体性能，确认 CPU、内存和负载是否正常',
    paths: ['M3 12h4l2-5 4 10 2-5h6'],
  },
  {
    label: '进程分析',
    detail: '资源占用与异常进程',
    prompt: '请分析当前占用 CPU 和内存最多的进程，判断是否存在异常',
    paths: ['M4 19V9M10 19V5M16 19v-7M22 19h-2'],
  },
  {
    label: '磁盘空间',
    detail: '分区用量与大目录',
    prompt: '请检查磁盘空间使用情况，找出占用空间最大的目录',
    paths: ['M4 6h16v5H4z', 'M4 13h16v5H4z', 'M7 8.5h.01M7 15.5h.01'],
  },
  {
    label: '网络连接',
    detail: '连接状态与监听端口',
    prompt: '请检查系统网络连接、端口监听和常见网络故障',
    paths: [
      'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z',
      'M3 12h18',
      'M12 3c3 3 3 15 0 18',
      'M12 3c-3 3-3 15 0 18',
    ],
  },
  {
    label: '状态复查',
    detail: '复核当前指标与异常',
    prompt: '请复查当前主机状态，列出仍需关注的异常指标及对应证据',
    paths: [
      'M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z',
      'M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6z',
    ],
  },
  {
    label: '服务状态',
    detail: '系统服务与启动状态',
    prompt: '请检查系统服务的运行状态和监听端口是否正常',
    paths: ['M9 3v4M15 3v4', 'M6 7h12v3a6 6 0 0 1-12 0z', 'M12 16v5'],
  },
  {
    label: '资源配置',
    detail: '配置现状与优化建议',
    prompt: '请分析系统资源配置是否合理，并给出优化建议',
    paths: ['M4 7h16M4 17h16', 'M9 4v6M15 14v6'],
  },
]

const running = ref(false)
const stopping = ref(false)
const {
  chatBox, autoFollow, showJump, hasNewMessages, onChatScroll, beforeAppend, scrollToBottom,
} = useChatScroll()

const sessionId = ref<number | null>(null)
const materialTitles = { sql:'SQL 查询草稿', logs:'容器日志解读', disk:'磁盘用量解读', script:'脚本对话', website:'网站设计与配置', k8s:'K8s 故障排查' }
const materialTitle = computed(() => materialSource.value ? materialTitles[materialSource.value.kind] : '')
const handoffOpen = ref(false)
const handoffTarget = ref<{ sessionId: number; reportId: number } | null>(null)
function openHandoff(reportId?: number) {
  if (sessionId.value == null || reportId == null) return
  handoffTarget.value = { sessionId: sessionId.value, reportId }
  handoffOpen.value = true
}
watch(sessionId, () => { handoffOpen.value = false })
watch(running, value => { if (!value) stopping.value = false })
watch(sessionId, (_, old) => {
  stopping.value = false
  if (old && !sending.value) void unlockAll()
})

const {
  openTabs,
  runningMap,
  openOrFocusTab,
  switchTab,
  closeTab,
  startPolling: startTabPolling,
  stopPolling: stopTabPolling,
} = useSessionTabs({
  sessionId,
  switchTo: (id) => router.push({ name: 'diagnose', query: { session: String(id) } }),
  newSession: () => newChat(),
})

const currentModel = ref('')
// 当前选择的模型可能已改变；历史报告必须使用会话实际记录的模型。
const sessionModel = ref('')
// 默认 true，等配置拉回来再判断：避免加载完成前闪一下「未配置模型」
const llmHasKey = ref(true)
const modelIssue = ref('')

const liveUsage = ref<UsageStat | null>(null)

function recordUsage(usage?: UsageStat | null) {
  if (!usage) return
  liveUsage.value = usage
  if (usage.model?.trim()) sessionModel.value = usage.model.trim()
}

const { displayMode, setDisplayMode, showProcess, isDetailed, thinkingIndex, thinkingValue, thinkingLabel, setThinkingIndex, onThinkingHotkey: handleThinkingHotkey } = useDiagnosePreferences()
const approvalMode = ref<string>('default')

const subagents = ref<SubagentView[]>([])
/** 诊断专家详情弹窗（列表本身在顶栏的下拉里） */
const subagentDrawer = ref(false)
const activeSubagentKey = ref('')
const activeSubagent = computed(
  () => subagents.value.find((s) => s.key === activeSubagentKey.value) || null,
)

function resetSubagents() {
  subagents.value = []
  subagentDrawer.value = false
  activeSubagentKey.value = ''
}

function openSubagent(key: string) {
  activeSubagentKey.value = key
  subagentDrawer.value = true
}


function upsertSubagent(p: {
  id: string
  role: string
  task: string
  status: string
  summary: string | null
  error: string | null
  durationMs: number
}) {
  const hit = subagents.value.find((s) => s.key === p.id)
  if (hit) {
    hit.status = p.status
    hit.summary = p.summary || ''
    hit.error = p.error || ''
    hit.durationMs = p.durationMs
    return
  }
  subagents.value.push({
    key: p.id,
    role: p.role,
    task: p.task,
    status: p.status,
    summary: p.summary || '',
    error: p.error || '',
    durationMs: p.durationMs,
    tokens: 0,
    steps: [],
  })
}

const permissionModes = ref<ApprovalModeOption[]>([])
const fullAutoAccess = ref<FullAutoAccessSummary | null>(null)


const modelList = ref<string[]>([])
const modelListLoading = ref(false)
const modelLoadError = ref('')
const speechEnabled = ref(false)
const searchChoice = ref(false)
const searchEnabled = computed(() => searchChoice.value && searchMaster.value && !!searchAvailable.value)
const searchSaving = ref(false)
const searchAvailable = ref<boolean | null>(null)
const platformSearch = ref(false)
const { activeTeamId: workTeamId } = useActiveTeam()
const searchTeams = ref<import('@/api/llm').LlmConfig['webSearchTeams']>()
const searchMaster = computed(() => {
  const rules = searchTeams.value
  if (personal.value || !rules) return platformSearch.value
  const permits = (host: Host) => host.teamId == null ? platformSearch.value : rules[host.teamId]?.allowed === true
  if (groupId.value != null) {
    const ids = currentGroup.value?.hostIds ?? []
    return ids.length > 0 && ids.every(id => {
      const host = hostIndex.value.get(id)
      return !!host && permits(host)
    })
  }
  if (allHosts.value || !current.value) return platformSearch.value && Object.values(rules).every(r => r.allowed)
  return permits(current.value)
})
function updateSearchStatus(data: import('@/api/llm').LlmConfig) {
  platformSearch.value = data.webSearchMasterEnabled === true
  searchTeams.value = data.webSearchTeams
  searchAvailable.value = data.webSearchSupported === true
  searchChoice.value = data.webSearchPreference ?? data.webSearchEnabled === true
}
const searchBlockedReason = computed(() => {
  if (searchAvailable.value === null) return modelListLoading.value ? '正在读取搜索设置' : '暂时无法读取搜索设置'
  if (!searchAvailable.value) return '请先在模型设置中保存个人 DeepSeek API Key，才能启用智能搜索。'
  if (!searchMaster.value) return groupId.value || allHosts.value
    ? '当前范围未全部开放联网检索，请选择已获许可的团队主机。'
    : '请联系当前主机所属团队的组长或平台管理员开放联网检索。'
  return ''
})

async function toggleSearch() {
  if (searchSaving.value || modelListLoading.value || searchBlockedReason.value) return
  searchSaving.value = true
  try {
    const result = await setMyWebSearch(!searchEnabled.value)
    if (result.code !== 0) throw new Error(result.message)
    if (result.data.webSearchSupported === undefined) {
      searchChoice.value = result.data.webSearchPreference ?? result.data.webSearchEnabled === true
    } else updateSearchStatus(result.data)
  } catch (error) {
    ElMessage.error(toErrorText(error, '智能搜索设置保存失败'))
  } finally {
    searchSaving.value = false
  }
}
const speechScope = computed(() => [sessionId.value, hostId.value, groupId.value, allHosts.value, currentScene.value].join('|'))

async function loadApprovalMode() {
  // 全量系统设置仅管理员可读；普通用户从 /settings/my 取模式列表与自动选择配置。
  try {
    const my = await getMySetting()
    if (my.code === 0) {
      permissionModes.value = my.data.approvalModes || []
      fullAutoAccess.value = my.data.fullAutoAccess ?? null
      approvalMode.value = my.data.approvalMode || 'default'
      autoChooseEnabled.value = my.data.autoChooseEnabled === true
      autoChooseSeconds.value = Number(my.data.autoChooseSeconds || 60) || 60
    }
  } catch {
  }
}

async function loadModelSettings() {
  if (modelListLoading.value || searchSaving.value) return
  modelListLoading.value = true
  modelLoadError.value = ''
  try {
    const { code, data, message } = await getMyLlmConfig()
    if (code !== 0) throw new Error(message || '模型配置读取失败')
    const model = data.model?.trim() || ''
    currentModel.value = model
    modelList.value = model ? [model] : []
    speechEnabled.value = data.speechEnabled === true
    updateSearchStatus(data)
    llmHasKey.value = data.hasKey === true || data.freeModel?.usingFree === true
    const provider = data.provider
    modelIssue.value = data.savedByUser?.saved[provider]?.keyUnreadable
      ? '当前服务商的 API Key 无法解密，请在「模型设置 → 模型连接」重新保存密钥'
      : !llmHasKey.value ? '请在「模型设置 → 模型连接」配置当前服务商的 API Key'
      : !model ? '请在「模型设置 → 模型连接」选择或填写模型 ID' : ''
  } catch (error) {
    searchAvailable.value = null
    modelLoadError.value = toErrorText(error, '模型配置读取失败，请重试')
    // 设置暂时不可读时仍可发送，由服务端校验实际配置。
  } finally {
    modelListLoading.value = false
  }
}

async function pickModel(next: string) {
  if (!next || next === currentModel.value) return
  try {
    const r = await updateMyLlmConfig({ model: next })
    if (r.code === 0) {
      currentModel.value = r.data.model || next
      ElMessage.success(`已切换到 ${currentModel.value}`)
    } else {
      ElMessage.error(r.message)
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '切换失败'))
  }
}

async function pickPermissionMode(next: string) {
  if (next === approvalMode.value) {
    return
  }

  // 「全自动完全放行」：
  // 1) 团队版成员未获批时，弹出权限申请 / 撤回审批弹窗；
  // 2) 单机切换时强制校验目标主机已开启「文件版本」自动保护，未开启则阻断并引导跳转；
  // 3) 强警示二次确认，且即使平台管理员也走个人接口（绝不设为全员默认）。
  if (next === 'fullAuto') {
    const access = fullAutoAccess.value
    if (access && !access.personalMode && !access.allowed) {
      if (access.pendingRequest) {
        try {
          await ElMessageBox.confirm(
            `你的「全自动完全放行」权限申请正在等待平台管理员审批。\n申请理由：${access.pendingRequest.reason}`,
            '权限审批中',
            { type: 'info', confirmButtonText: '撤回申请', cancelButtonText: '知道了' },
          )
          const canceled = await cancelFullAutoAccessRequest(access.pendingRequest.id)
          if (canceled.code === 0) {
            ElMessage.success('已撤回申请')
            await loadApprovalMode()
          } else {
            ElMessage.error(canceled.message || '撤回失败')
          }
        } catch {
          // 关闭提示框
        }
        return
      }
      try {
        const { value } = await ElMessageBox.prompt(
          '团队版「全自动完全放行」需要平台管理员审批通过后才对当前账号开放。请填写申请理由与使用场景：',
          '申请「全自动完全放行」权限',
          {
            inputPlaceholder: '例如：负责测试环境日常部署与故障自愈，已开启文件版本保护',
            confirmButtonText: '提交申请',
            cancelButtonText: '取消',
          },
        )
        const reason = (value || '').trim()
        if (!reason) {
          ElMessage.warning('请填写申请理由')
          return
        }
        const submitted = await submitFullAutoAccessRequest(reason)
        if (submitted.code === 0) {
          ElMessage.success('申请已提交，请等待平台管理员在「用户权限」审批')
          await loadApprovalMode()
        } else {
          ElMessage.error(submitted.message || '提交申请失败')
        }
      } catch {
        // 用户取消
      }
      return
    }

    let protectedSummary = ''
    if (hostId.value != null) {
      try {
        const fv = await getFileVersions(hostId.value)
        const policy = fv.code === 0 ? fv.data?.policy : null
        if (!policy?.enabled || !policy.paths?.length) {
          try {
            await ElMessageBox.confirm(
              '「全自动完全放行」要求目标主机必须先开启「文件版本」自动保护，以便 AI 删错或改错文件时可一键回滚。当前主机尚未开启自动保护，是否前往「文件版本」页配置保护路径并开启？',
              '需先开启文件版本管理',
              { type: 'warning', confirmButtonText: '前往开启文件版本', cancelButtonText: '取消' },
            )
            void router.push({ name: 'versions', query: { hostId: String(hostId.value) } })
          } catch {
            // 用户取消
          }
          return
        }
        protectedSummary = `\n当前主机已开启文件版本保护（保护路径：${policy.paths.join('、')}，仅保护路径内文件支持回滚）。`
      } catch (e) {
        ElMessage.error(toErrorText(e, '无法确认目标主机的文件版本保护状态，暂不可切换到全自动完全放行'))
        return
      }
    } else {
      protectedSummary = '\n当前选择了多主机范围：每次变更前后端仍会逐台校验目标主机是否已开启「文件版本」自动保护，未开启的主机将被拦截。'
    }

    try {
      const check = await checkFileProtection()
      if (check.code !== 0 || typeof check.data?.ready !== 'boolean') throw new Error(check.message || '读取保护状态失败')
      if (!check.data.ready) {
        const missingHost = check.data.hostId
        if (!missingHost) {
          ElMessage.error(check.data.message)
          return
        }
        try {
          await ElMessageBox.confirm('此模式对账号下所有可变更主机生效。' + check.data.message,
            '需先开启文件版本管理', { type: 'warning', confirmButtonText: '前往配置', cancelButtonText: '取消' })
          void router.push({ name: 'versions', query: { hostId: String(missingHost) } })
        } catch { /* 保持原模式 */ }
        return
      }
    } catch (e) {
      ElMessage.error(toErrorText(e, '无法确认账号下主机的自动备份状态'))
      return
    }

    const isPersonal = access ? access.personalMode : personal.value
    const warningCopy = isPersonal
      ? '切换后，部署模式下的常规与危险操作（含删除文件、删容器、未知脚本、命令替换与整机重启等）将跳过 AI 自审与弹窗直接执行；仅保留自定义「永不执行」规则与最极端毁盘拦截。'
        + protectedSummary
      : '切换后，部署模式下的常规与危险操作（含删除文件、删容器与未知脚本等）将跳过 AI 自审与弹窗直接执行，高危操作会自动审计并通知平台管理员（仍保留团队版硬禁区与「永不执行」规则）。'
        + protectedSummary

    try {
      await ElMessageBox.confirm(warningCopy, '启用「全自动完全放行」', {
        type: 'warning',
        confirmButtonText: '确认启用',
        cancelButtonText: '取消',
      })
    } catch {
      return
    }

    try {
      const r = await updateMyApprovalMode(next)
      if (r.code === 0) {
        approvalMode.value = r.data.approvalMode || next
        if (r.data.approvalModes?.length) permissionModes.value = r.data.approvalModes
        if (r.data.fullAutoAccess) fullAutoAccess.value = r.data.fullAutoAccess
        ElMessage.success('已切换至 全自动完全放行')
      } else {
        ElMessage.error(r.message)
      }
    } catch (e) {
      ElMessage.error(toErrorText(e, '切换失败'))
    }
    return
  }

  // 「自动 + AI 自审」是常规档里最宽松的一档：写操作先由 AI 分级，
  // 低风险直接执行。切进去之前确认一次。
  if (next === 'auto') {
    try {
      await ElMessageBox.confirm(
        '切换后，写操作会先由 AI 分级：低风险直接执行，中风险需您在本轮明确授权后放行，' +
          '高风险直接拒绝。删除文件、格式化、关机等不可逆操作仍需您弹窗确认。',
        '启用「自动 + AI 自审」',
        { type: 'warning', confirmButtonText: '确认启用', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
  }

  try {
    // 诊断栏只改当前账号，平台范围的变更留在明确的管理入口。
    const r = await updateMyApprovalMode(next)
    if (r.code === 0) {
      approvalMode.value = r.data?.approvalMode || next
      const hit = permissionModes.value.find((m) => m.value === approvalMode.value)
      const label = hit && hit.label ? hit.label : next
      ElMessage.success('当前账号已切换至 ' + label)
    } else {
      ElMessage.error(r.message)
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '切换失败'))
  }
}

function push(m: MsgPayload) {
  const near = beforeAppend()
  msgs.value.push({ ...m, id: nextMsgId(), liveArrival: true } as Msg)
  scrollToBottom(false, near)
}

function pushFromStream(m: MsgPayload) {
  if (stream.isReplaying()) return
  push(m)
}

/**
 * 流式文本分片的落点：连续的同类分片并进同一个气泡，而不是每片新起一个。
 *
 * 补发（replaying）期间不渲染 —— 那批内容由 REST 拉的历史消息负责，
 * 重复追加会导致「点开历史会话内容多显示一份」。
 */
function appendStreamText(kind: 'ai' | 'think', text: string) {
  const near = beforeAppend()
  if (textSlot && textSlot.kind === kind) {
    textSlot.text += text
  } else {
    // 记住手上这个气泡，下一片直接往它身上追加
    const fresh: Extract<Msg, { kind: 'ai' | 'think' }> = kind === 'think'
      ? { id: nextMsgId(), kind: 'think', text, expanded: isDetailed.value }
      : { id: nextMsgId(), kind: 'ai', text, liveArrival: true }
    msgs.value.push(fresh)
    // push 之后必须把**代理对象**取回来：直接改裸对象不会触发 Vue 的响应式
    textSlot = msgs.value[msgs.value.length - 1] as Extract<Msg, { kind: 'ai' | 'think' }>
  }
  scrollToBottom(false, near)
}

// Only the queued strings are non-reactive; each frame updates the message proxies once.
let pendingText: { kind: 'ai' | 'think'; text: string }[] = []
let textFrame: number | null = null
function flushStreamText() {
  if (textFrame !== null) {
    if (typeof cancelAnimationFrame === 'function') cancelAnimationFrame(textFrame)
    textFrame = null
  }
  const chunks = pendingText
  pendingText = []
  for (const chunk of chunks) appendStreamText(chunk.kind, chunk.text)
}
function pushStreamText(kind: 'ai' | 'think', text: string) {
  if (!text || stream.isReplaying()) return
  const last = pendingText[pendingText.length - 1]
  if (last?.kind === kind) last.text += text
  else pendingText.push({ kind, text })
  if (typeof requestAnimationFrame !== 'function') flushStreamText()
  else if (textFrame === null) textFrame = requestAnimationFrame(() => {
    textFrame = null
    flushStreamText()
  })
}

const storedToolEvents = new Set<EntityId>()
const legacyCompleted = new Set<string>()
let legacyReplayHinted = false

/**
 * 整体替换消息列表（切会话、清空重来都走这里）。
 *
 * <p>替换前先同步落下旧会话的流式文字并取消待执行帧；
 * 避免下一帧把旧内容推进新会话。
 */
function replaceMessages(next: Msg[], events: StoredEvent[] = []) {
  storedToolEvents.clear()
  legacyCompleted.clear()
  legacyReplayHinted = false
  for (const event of events) {
    if (event.type !== 'ToolCall' && event.type !== 'ToolResult') continue
    const id = routeId(event.id)
    if (id != null) storedToolEvents.add(id)
  }
  for (const msg of next) {
    if (msg.kind === 'tool' && msg.done) legacyCompleted.add(msg.callId)
  }
  flushStreamText()
  historyExpanded.value = false
  moreScenarios.value = false
  slashOpen.value = false
  // 清掉「当前气泡」的合并游标，否则下一片文本会继续追加到旧会话的响应式代理对象上。
  textSlot = null
  msgs.value = next
}

function findTool(callId: string) {
  for (let i = msgs.value.length - 1; i >= 0; i--) {
    const m = msgs.value[i]
    if (m.kind === 'me' && !m.queued) break
    if (m.kind === 'tool' && m.callId === callId) return m
  }
  return null
}

const executionSteps = computed(() => msgs.value.filter((m): m is ToolMsg => m.kind === 'tool'))
// 模型的调用编号可跨轮重复，页面内定位用消息实例 ID。
const toolRefs = computed(() => executionSteps.value.map(m => ({ callId: m.id, command: m.command, hostId: m.hostId })))

/** 倒计时只挂在最新一张结论卡上，历史结论不跟着闪。 */
const lastReportIndex = computed(() => {
  for (let i = msgs.value.length - 1; i >= 0; i--) {
    if (msgs.value[i].kind === 'report') return i
  }
  return -1
})

const coverage = computed(() =>
  computeCoverage(executionSteps.value, 1),
)

const hasReport = computed(() => lastReportIndex.value >= 0)
const flashMessageId = ref<string | null>(null)

async function locateReport() {
  if (latestReportAnchorIndex.value < historyStart.value) historyExpanded.value = true
  await nextTick()
  const report = chatBox.value?.querySelector<HTMLElement>('#latest-diagnosis-report')
  if (!report) return
  report.focus({ preventScroll: true })
  report.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

/** 从结论证据点回原始命令：滚动到工具卡并短暂高亮。 */
async function locateTool(messageId: string) {
  const index = msgs.value.findIndex(m => m.kind === 'tool' && m.id === messageId)
  if (index >= 0 && index < historyStart.value) historyExpanded.value = true
  if (!showProcess.value) {
    setDisplayMode('standard')
  }
  await nextTick()
  const el = chatBox.value?.querySelector<HTMLElement>(`[data-step-id="${CSS.escape(messageId)}"]`)
  if (!el) {
    ElMessage.info('该命令在当前展示级别下未展开')
    return
  }
  const output = el.querySelector('details')
  if (output) output.open = true
  el.focus({ preventScroll: true })
  el.scrollIntoView({ behavior: 'smooth', block: 'center' })
  flashMessageId.value = messageId
  setTimeout(() => {
    if (flashMessageId.value === messageId) {
      flashMessageId.value = null
    }
  }, 1600)
}

const stream = useDiagnoseStream({
  running,
  push,
  cancelAutoChoose: () => cancelAutoChoose(),
  onSwitched: () => { liveUsage.value = null },
  sessionId: () => sessionId.value,
  onAccessDenied: (sid, message): boolean => session.clearInaccessibleCase(sid, message),
})

// 流式分片的合并状态：一句话被切成几十片时要并进同一个气泡
/** 当前正在流入的那个气泡（下一个同类分片直接追加到它身上） */
let textSlot: Extract<Msg, { kind: 'ai' | 'think' }> | null = null


const elapsed = ref(0)
const { activity, finish: finishActivity } = useDiagnoseActivity(msgs, sessionId, running, stopping, viewActive, taskMode)
let tickTimer: number | null = null

watch([running, viewActive], ([r, active], [wasRunning]) => {
  if (r && active) {
    if (!wasRunning) elapsed.value = 0
    if (tickTimer != null) clearInterval(tickTimer)
    tickTimer = window.setInterval(() => elapsed.value++, 1000)
  } else if (tickTimer != null) {
    clearInterval(tickTimer)
    tickTimer = null
  }
})

function closeStream() {
  stream.dispose()
}

const session = useDiagnoseSession({
  materialSource,
  onCaseDenied: message => { caseNotice.value = message },
  router,
  openOrFocusTab,
  replaceMessages,
  resetSubagents,
  scrollToBottom,
  subscribe: (id, expectReplay, replayMayRender) => subscribe(id, expectReplay, replayMayRender),
  closeStream,
  nextMsgId,
  sessionId,
  sessionModel,
  running,
  groupId,
  hostId,
  allHosts,
  taskMode,
  collabMode,
  workspaceId,
  currentExecutor,
  summonedKeys,
  summonedExpert,
  panelRoles,
  liveUsage,
  input,
  hasTarget,
  onResetApproval: () => approval.reset(),
  // 箭头包一层：cancelAutoChoose 的定义在后面，直接取值会踩 TDZ。
  cancelAutoChoose: () => cancelAutoChoose(),
})

async function ensureSession(): Promise<number | null> {
  return session.ensure()
}

function startNewSession(keepDraftScope = false) {
  if (!keepDraftScope) groupDraft = null
  session.reset()
}

const sending = ref(false)
const sessionLoading = session.loading
const sendBusy = computed(() => sending.value || sessionLoading.value)

// 中文输入法组词时按 Enter 是选词，不是发送。判断放在这里，两处输入框共用。
function onComposerKeydown(e: KeyboardEvent) {
  if (!shouldSendOnEnter(e)) return
  e.preventDefault()
  send()
}

async function send(text?: string, accepted?: () => void) {
  if (!viewActive.value || sendBusy.value || stopping.value) return
  // 用户一动手就取消倒计时，避免自动选择和他的操作抢
  cancelAutoChoose()
  const draft = input.value
  const raw = text === undefined ? draft : text
  // 附件正文不再拼进消息：文档由 AI 用附件工具按需读取
  const q = raw.trim()
  const scope = groupDraft
  const sentAttachments = [...attachments.value]
  const images = sentAttachments
    .map((a) => a.image)
    .filter((v): v is string => !!v)
  const attachmentIds = sentAttachments
    .map((a) => a.attachmentId)
    .filter((v): v is number => typeof v === 'number')
  if (!q || modelListLoading.value) return
  if (modelIssue.value) {
    ElMessage.warning(modelIssue.value)
    return
  }
  if (attachments.value.some((a) => a.uploading)) {
    ElMessage.warning('附件上传中，请在上传完成后发送')
    return
  }
  if (attachments.value.some(a => a.parseStatus === 'PARSING' || a.parseStatus === 'STAGING')) {
    ElMessage.warning('附件正在解析，请稍后发送；也可在顶部「附件」中查看状态')
    return
  }
  if (attachments.value.some((a) => a.kind === 'document' && !a.attachmentId)) {
    ElMessage.warning('有附件上传失败，请移除后重新添加')
    return
  }
  // 先校验长度再清输入框：超限时把原文留在框里，用户还能自己删减。
  // 原来没有这一步，超限会等后端 400，而那时输入框已经空了。
  if (q.length > MAX_MESSAGE_CHARS) {
    ElMessage.warning(
      `内容太长：${q.length} 字，上限 ${MAX_MESSAGE_CHARS} 字。请删减后再发送。`,
    )
    return
  }
  if (!hasTarget.value) {
    ElMessage.warning('请先选择目标：一台主机，或「全部主机」')
    return
  }

  const sendingHost = hostId.value
  const sendingGroup = groupId.value
  const sendingAllHosts = allHosts.value
  const material = materialSource.value
  const collaboration = collabMode.value
  const experts = summonedKeys.value
  const thinking = thinkingValue.value
  const deployExpert = panelRoles.value.some(r => experts.includes(r.key) && r.taskMode === 'DEPLOY')
  let mode = taskMode.value
  let generation = session.generation()
  const isCurrent = () => viewActive.value && generation === session.generation()
    && hostId.value === sendingHost && groupId.value === sendingGroup && allHosts.value === sendingAllHosts
    && taskMode.value === mode && materialSource.value === material
    && collabMode.value === collaboration && summonedKeys.value === experts && groupDraft === scope
  let acquiredHost: number | null = null
  let dispatched = false
  sending.value = true
  try {
    if (!material && !personal.value && sendingHost !== null && !sendingAllHosts && !isLockedByMe('HOST', sendingHost)) {
      if (!await tryLockResource('HOST', sendingHost, '正在诊断')) return
      acquiredHost = sendingHost
    }
    if (!isCurrent()) return

    if (deployExpert && mode !== 'DEPLOY') {
      mode = taskMode.value = 'DEPLOY'
      if (sessionId.value) {
        const currentDraft = input.value
        startNewSession(true)
        input.value = currentDraft
        generation = session.generation()
        ElMessage.info('已按所选专家切换到部署任务，并新建会话')
      }
    }
    const sid = await ensureSession()
    if (!sid || sid !== sessionId.value || !isCurrent()) return

    if (input.value === draft) {
      input.value = ''
      slashOpen.value = false
    }
    attachments.value = attachments.value.filter(a => !sentAttachments.includes(a))
    if (!stream.isConnected()) subscribe(sid)
    const inserted = running.value
    if (inserted) {
      flushStreamText()
      textSlot = null
    }
    push({ kind: 'me', text: q, queued: inserted })
    scrollToBottom(true)
    if (!inserted) running.value = true

    try {
      const resp = await chat(
        sid, q,
        sendingGroup != null || sendingAllHosts ? undefined : sendingHost ?? undefined,
        sendingGroup, images, experts, thinking, attachmentIds,
        scope && scope.id === sendingGroup ? scope.members : undefined,
      )
      if (!isCurrent() || sid !== sessionId.value) return
      if (resp.code !== 0) {
        if (material?.kind === 'k8s' && [403, 404, 409].includes(resp.code)) {
          // A busy session can also return 409. Confirm access before discarding its transcript.
          await session.load(sid)
          if (sessionId.value !== sid) return
        }
        push({ kind: 'error', text: resp.message })
        if (!inserted) running.value = false
      } else {
        dispatched = true
        accepted?.()
        if (material && route.name === 'diagnose' && route.query.resource) {
          void router.replace({ name: 'diagnose', query: { session: String(sid) } })
        }
        if (groupDraft === scope) groupDraft = null
      }
    } catch (e) {
      if (!isCurrent() || sid !== sessionId.value) return
      push({ kind: 'error', text: toErrorText(e, '发送失败') })
      if (!inserted) running.value = false
    }
  } finally {
    if (!dispatched && acquiredHost !== null) await unlockResource('HOST', acquiredHost)
    sending.value = false
  }
}

// 审批事件没有风险字段，只展示同一调用已收到的 AI 判定。
const reviewRisks = reactive(new Map<string, string>())
// 审批状态与弹窗动作
const approval = useDiagnoseApproval({
  sessionId: () => viewActive.value && !sessionLoading.value ? sessionId.value : null,
  push,
  scrollToBottom,
  isReplaying: () => stream.isReplaying(),
})
const {
  approvalOpen,
  approvalCallId,
  approvalTitle,
  approvalTarget,
  approvalTool,
  approvalCommand,
  approvalReason,
  approvalWarning,
  pendingApprovalCallId,
  approving,
  present: presentApproval,
  reopen: reopenApproval,
  onApprove,
  onReject,
} = approval
const approvalRisk = computed(() => reviewRisks.get(approvalCallId.value) || '')
watch(sessionId, () => reviewRisks.clear())

const eventCtx: DiagnoseEventCtx = {
  msgs,
  findTool,
  admitTool(p, result) {
    // SSE 序号与数据库主键无关，不能用历史最大 ID 截断在途事件。
    const id = routeId(p.storedEventId)
    if (id != null) {
      if (storedToolEvents.has(id)) return false
      storedToolEvents.add(id)
      return true
    }
    if (stream.isReplaying()) return false
    if (!stream.isCatchUp() || !legacyCompleted.has(p.callId)) return true
    // 旧服务端的同号补发可能指向已结束的调用，不能把旧结果写进等待中的卡。
    if (!result) {
      return !executionSteps.value.some(tool => tool.callId === p.callId && tool.done
        && sameTool(tool, p.toolName, p.command || '', p.hostId))
    }
    const tool = findTool(p.callId)
    if (tool && !tool.done && tool.name === p.toolName) markUnconfirmed(tool)
    else if (!legacyReplayHinted && !tool?.unconfirmed) {
      legacyReplayHinted = true
      push({ kind: 'sys', text: '补发记录缺少事件编号，无法区分同号调用。历史结果已保留，请核对远端状态。' })
    }
    return false
  },
  push,
  pushFromStream,
  scrollToBottom,
  currentExecutor,
  subagents,
  upsertSubagent,
  approval,
  recordUsage,
  startAutoChoose: (r) => {
    // 补发阶段收到的结论卡是历史内容：用户只是打开会话看一眼，
    // 不该在 60 秒后凭空发出一条自动选择的消息（还会产生一次模型调用）。
    // 注意不能用 isReplaying —— 运行中的会话 replaying 为 false，但它补发的
    // 结论卡同样是旧的。
    if (!viewActive.value || sessionLoading.value || stream.isCatchUp()) return
    startAutoChoose(r)
  },
  taskMode,
  running,
}

function subscribe(id: number, expectReplay = false, replayMayRender = false) {
  if (!viewActive.value) return
  stream.subscribe(id, expectReplay, replayMayRender, wireStream)
}

const incomplete = new Set<number>()
function wireStream(source: EventSource, id: number) {
  source.addEventListener('ReplayGap', () => {
    if (!stream.isCurrent(source, id) || incomplete.has(id)) return
    incomplete.add(id)
    ElMessage.warning('实时记录有缺口，正在重新加载会话')
    closeStream()
    void refreshCurrentSession(id)
  })

  const on = <T,>(name: string, fn: (p: T) => void) => {
    source.addEventListener(name, (e) => {
      if (!stream.isCurrent(source, id)) return
      // 任何非文本事件都是一段文本的边界：工具卡、结论卡、一轮结束、用量统计……
      // 没有这一句，上一轮的结尾会和下一轮的开头黏进同一个气泡。
      if (name !== 'Reasoning' && name !== 'AssistantText') {
        flushStreamText()
        textSlot = null
      }
      // admit 同时干两件事：去重（旧事件丢弃）+ 补发期间暂存判定；游标在里面推进
      const raw = stream.admit(name, e)
      if (raw === null) return
      if (name === 'Final' || name === 'Failed' || name === 'Cancelled') {
        stream.noteTerminal()
        incomplete.delete(id)
        void unlockAll()
      }
      let payload: T
      try {
        payload = JSON.parse(raw)
      } catch (err) {
        console.error('SSE 解析失败', name, err)
        return
      }
      fn(payload)
    })
  }

  on<{ text: string }>('Reasoning', (p) => {
    pushStreamText('think', p.text)
  })

  on<{ text: string }>('AssistantText', (p) => {
    pushStreamText('ai', p.text)
  })

  // 本轮注入了多少条记忆：让用户能明确看到「它这次看了记忆」，
  // 而不是只能靠模型表现猜。
  on<{ count: number }>('MemoryUsed', (p) => {
    if (p.count > 0) {
      pushFromStream({ kind: 'memory-used', count: p.count })
    }
  })
  on<{ memories: Array<{ id: number; title: string; revision: number }> }>('MemoryReferenced', (p) => {
    if (Array.isArray(p.memories)) pushFromStream({ kind: 'memory-referenced', memories: p.memories })
  })

  // 无人值守巡检查时模型停下来提问，后端已按推荐项自动回答并继续。
  // 这里留一行系统说明，否则用户回看会话会以为 AI 卡住了。
  on<{ text: string }>('AutoChoice', (p) => {
    pushFromStream({ kind: 'sys', text: `无人值守巡检：${p.text || '已自动决定继续'}` })
  })

  on<{ roleKey?: string; role: string; color: string }>('ExpertStarted', (p) => {
    applyExpertStarted(eventCtx, p)
  })

  on<{ roleKey?: string; role: string; color: string; text: string; ok: boolean }>(
    'ExpertOpinion',
    (p) => applyExpertOpinion(eventCtx, p),
  )

  on<{ key: string; name: string; color: string }>('Executor', (p) => {
    currentExecutor.value = {
      key: p.key || '',
      name: p.name || '专家',
      color: p.color || DEFAULT_EXPERT_COLOR,
    }
  })

  source.addEventListener('ReplayEnd', () => {
    if (!stream.isCurrent(source, id)) return
    flushStreamText()
    textSlot = null
    legacyCompleted.clear()
    stream.endReplay()
    if (running.value) void approval.recover()
  })

  on<{
    callId: string
    storedEventId?: EntityId
    toolName: string
    command: string
    purpose: string
    hostId: number | null
    readOnly: boolean
    pending?: boolean
  }>('ToolCall', (p) => applyToolCall(eventCtx, p))

  on<{
    callId: string
    storedEventId?: EntityId
    withoutCall?: boolean
    toolName: string
    exitCode: number | null
    ok: boolean
    durationMs: number
    stdout: string
    stderr: string
    errorMessage: string | null
  }>('ToolResult', (p) => applyToolResult(eventCtx, p))

  on<{
    id: string
    role: string
    task: string
    status: string
    summary: string | null
    error: string | null
    durationMs: number
  }>('Subagent', (p) => applySubagent(eventCtx, p))

  on<{
    subagentId: string
    kind: string
    command: string | null
    purpose: string | null
    text: string | null
    ok: boolean | null
    exitCode: number | null
    durationMs: number
    hostId: number | null
  }>('SubagentStep', (p) => applySubagentStep(eventCtx, p))

  on<{
    callId: string
    toolName: string
    hostId: number | null
    hostName: string
    command: string
    reason: string
    purpose: string
  }>('ApprovalNeeded', (p) => presentApproval(p))

  on<{
    severity: 'high' | 'medium' | 'low' | 'none' | 'unknown'
    rootCause: string
    evidence: string
    fixCommand: string
    verify: string
    verifyExpected?: string
    fixExecuted: boolean
    reportId?: number
    options: string[]
    recommend: string
  }>('Report', (p) => applyReport(eventCtx, p))

  on<{ callId: string; command: string; risk: string; allow: boolean; reason: string }>(
    'Review',
    (p) => {
      if (['LOW', 'MEDIUM', 'HIGH'].includes(p.risk)) reviewRisks.set(p.callId, p.risk)
      applyReview(eventCtx, p)
    },
  )

  on<{ usage: UsageStat; round: number }>('Usage', (p) => applyUsage(eventCtx, p))

  on<{ text: string; rounds: number; totalMs: number; usage: UsageStat }>(
    'Final',
    (p) => {
      finishActivity('done', stream.isCatchUp())
      applyFinal(eventCtx, p)
    },
  )

  on<{ message: string }>('Failed', (p) => {
    finishActivity('error', stream.isCatchUp())
    applyFailed(eventCtx, p)
  })
  on<{ message: string }>('Cancelled', (p) => applyCancelled(eventCtx, p))
}

async function stopRun() {
  if (sessionLoading.value || !sessionId.value || !running.value || stopping.value) return
  const targetId = sessionId.value
  stopping.value = true
  cancelAutoChoose()
  try {
    const r = await cancelChat(targetId)
    if (sessionId.value !== targetId || !running.value) return
    if (r.code !== 0) {
      stopping.value = false
      ElMessage.warning(r.message)
    }
  } catch (e) {
    if (sessionId.value !== targetId || !running.value) return
    stopping.value = false
    ElMessage.error(toErrorText(e, '停止失败'))
  }
}

// ==================== 结论超时自动选择 ====================

const {
  enabled: autoChooseEnabled,
  seconds: autoChooseSeconds,
  remaining: autoChooseRemaining,
  start: startAutoChoose,
  cancel: cancelAutoChoose,
} = useAutoChoose({ send: (text) => send(text) })

function deploymentDraft(request: string, message?: Extract<Msg, { kind: 'report' }>) {
  const source = message ?? [...msgs.value].reverse().find(m => m.kind === 'report')
  if (!source || source.kind !== 'report') return request
  const report = source.report
  const original = msgs.value.find(m => m.kind === 'me')
  return [
    `目标：${targetLabel.value}`,
    sessionId.value ? `原排查会话：${sessionId.value}` : '',
    original?.kind === 'me' ? `原始需求：${original.text}` : '',
    `原诊断结论（待复核）：${report.rootCause}`,
    report.fixCommand ? `拟修复命令：\n${report.fixCommand}` : '',
    report.verify ? `复查方式：\n${report.verify}` : '',
    report.verifyExpected ? `预期结果：${report.verifyExpected}` : '',
    request.trim(),
    '请先复核当前状态，按部署权限和审批流程执行，并报告实际验收结果。',
  ].filter(Boolean).join('\n\n')
}

async function onChooseOption(option: string, message?: Extract<Msg, { kind: 'report' }>, accepted?: () => void) {
  if (sessionLoading.value || running.value) return
  cancelAutoChoose()
  if (taskMode.value === 'DIAGNOSE'
    && /^(?:切(?:换)?(?:到|为)?|转(?:到|为)|进入)部署(?:模式|任务)/.test(option.replace(/\s/g, ''))) {
    await switchTaskMode('DEPLOY', deploymentDraft(option, message))
    return
  }
  await send(option, accepted)
}

const { remediating, onRemediate, onApprovePlan } = useDiagnoseRemediation({
  hostId: () => hostId.value,
  running: () => running.value,
  sessionId: () => viewActive.value && !sessionLoading.value ? sessionId.value : null,
})

/** AI 在回答里放的可点击选项卡（```genui 围栏）：点一下就当作回复发回去。 */
function onGenUiChoose(text: string) {
  const t = (text || '').trim()
  if (!t) return
  void onChooseOption(t)
}

function toggleThink(m: { expanded: boolean }) {
  m.expanded = !m.expanded
}

/** 诊断专家卡片的状态文案。 */
function subagentStatusText(status: string): string {
  if (status === 'CANCELLED') return '已停止'
  if (status === 'STARTED') return '诊断中…'
  if (status === 'FAILED') return '失败'
  return '完成'
}

// 首次使用引导：主路径上直接给出下一步，而不是让用户自己找侧栏。
function goAddHost() {
  router.push('/hosts')
}

function goSettings() {
  router.push({ name: 'model-settings' })
}

function exportFilename(suffix: string): string {
  const d = new Date()
  const pad = (n: number) => String(n).padStart(2, '0')
  const stamp = `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}`
    + `-${pad(d.getHours())}${pad(d.getMinutes())}`
  const safeHost = targetLabel.value.replace(/[\\/:*?"<>|]/g, '_')
  return `诊断报告-${safeHost}-${stamp}${suffix}.md`
}

function exportReport(kind: 'summary' | 'full') {
  const input = {
    hostLabel: targetLabel.value,
    model: sessionModel.value,
    msgs: msgs.value,
    running: running.value,
  }
  const content = kind === 'summary'
    ? buildSummaryMarkdown(input)
    : buildFullMarkdown(input)

  if (content.includes('暂无可导出')) {
    ElMessage.warning(content.split('\n').filter((l) => l && !l.startsWith('#')).join(' ').trim())
    return
  }

  downloadReport(exportFilename(kind === 'summary' ? '-摘要' : '-记录预览'), content)
}

async function switchTaskMode(mode: 'DIAGNOSE' | 'DEPLOY', draftOverride?: string) {
  if (sessionLoading.value || mode === taskMode.value) return
  const draft = draftOverride ?? (mode === 'DEPLOY' ? deploymentDraft(input.value) : input.value)
  const hadMessages = msgs.value.length > 0
  taskMode.value = mode
  if (mode === 'DIAGNOSE' && summonedKeys.value.length) {
    // 否则发送只读任务时，原来的部署专家会再次切换会话模式。
    summonedExpert.value = ''
    summonedKeys.value = []
    collabMode.value = 'SOLO'
  }
  // 任务模式是会话级属性：必须新建会话，否则旧会话（可能是空会话）
  // 仍按原来的模式跑，AI 会继续自称"诊断模式"
  await startNewSession(true)
  input.value = draft
  const kept = hadMessages ? '，原对话已保留在历史会话中' : ''
  ElMessage.success(mode === 'DEPLOY'
    ? `已切换到部署模式${kept}，变更按当前审批设置执行`
    : `已切换到诊断模式${kept}`)
}

function goExperts() {
  showPlusMenu.value = false
  router.push({ name: 'experts' })
}

/** 输入框里输入 "/" 时弹出的快捷指令面板。 */
const slashOpen = ref(false)
const slashQuery = ref('')
const inputRef = ref<HTMLTextAreaElement | null>(null)

const slashItems = computed(() => {
  const q = slashQuery.value.trim().toLowerCase()
  return opsShortcuts.filter((s) =>
    (!msgs.value.length || !!s.deploy === (taskMode.value === 'DEPLOY'))
    && (!q || s.label.toLowerCase().includes(q) || s.prompt.toLowerCase().includes(q)),
  )
})

function onComposerInput() {
  const m = input.value.match(/(?:^|\s)\/([^\s]*)$/)
  if (m) {
    slashOpen.value = true
    slashQuery.value = m[1]
  } else {
    slashOpen.value = false
  }
}

async function pickSlash(item: { prompt: string; deploy?: boolean }) {
  if (choosingScenario.value) return
  const shortcut = slashOpen.value && /^\/\S*$/.test(input.value.trim()) && slashItems.value.some(s => s.prompt === item.prompt)
  slashOpen.value = false
  const mode = item.deploy ? 'DEPLOY' : 'DIAGNOSE'
  if (mode !== taskMode.value && (msgs.value.length || running.value)) return
  choosingScenario.value = true
  try {
    const draft = input.value
    if (draft.trim() && !shortcut && !opsShortcuts.some(s => s.prompt === draft)) {
      const session = sessionId.value
      const host = hostId.value
      const group = groupId.value
      try {
        await ElMessageBox.confirm('将用任务模板替换已输入的文字，不会自动发送。', '替换当前草稿？', {
          confirmButtonText: '替换', cancelButtonText: '保留草稿', type: 'warning',
        })
      } catch { return }
      if (!viewActive.value || input.value !== draft || sessionId.value !== session ||
        hostId.value !== host || groupId.value !== group) return
    }
    if (mode !== taskMode.value) {
      if (msgs.value.length || running.value) return
      await switchTaskMode(mode)
      if (mode !== taskMode.value) return
    }
    input.value = item.prompt
    await nextTick()
    inputRef.value?.focus()
  } finally {
    choosingScenario.value = false
  }
}

const { attachments, fileInput, addFiles, onFilePicked, removeAttachment } = useAttachments()

/** 拖拽上传状态：计数防子元素 dragleave 闪烁，支持将日志/配置/图片直接拖入对话区。 */
const pageDragDepth = ref(0)
const pageDropActive = computed(() => !materialSource.value && hasTarget.value && pageDragDepth.value > 0)

function isFileDrag(e: DragEvent): boolean {
  const types = e.dataTransfer?.types
  return !!types && Array.from(types).includes('Files')
}

function onPageDragEnter(e: DragEvent) {
  if (materialSource.value || !hasTarget.value || !isFileDrag(e)) return
  e.preventDefault()
  pageDragDepth.value += 1
}

function onPageDragOver(e: DragEvent) {
  if (materialSource.value || !hasTarget.value || !isFileDrag(e)) return
  e.preventDefault()
  if (e.dataTransfer) e.dataTransfer.dropEffect = 'copy'
}

function onPageDragLeave(e: DragEvent) {
  if (pageDragDepth.value <= 0) return
  e.preventDefault()
  pageDragDepth.value = Math.max(0, pageDragDepth.value - 1)
}

function onPageDrop(e: DragEvent) {
  pageDragDepth.value = 0
  if (materialSource.value || !hasTarget.value) return
  const files = e.dataTransfer?.files
  if (!files?.length) return
  e.preventDefault()
  void addFiles(files)
}

function resetPageDrag() {
  pageDragDepth.value = 0
}

/** 当前运行轮次中最后一个仍在流式输出的 AI 文本消息下标，工具或结论已开始后立即停止光标反馈。 */
const lastStreamingAiIndex = computed(() => {
  if (!running.value || pendingApprovalCallId.value) return -1
  for (let i = msgs.value.length - 1; i >= 0; i -= 1) {
    const m = msgs.value[i]
    if (m.kind === 'ai' && m.text.trim()) return i
    if (m.kind === 'me' || m.kind === 'tool' || m.kind === 'report' || m.kind === 'subagent' || m.kind === 'think' || m.kind === 'stats' || m.kind === 'error') {
      return -1
    }
  }
  return -1
})

/**
 * 识别「步骤过渡短句」（例如调工具前的单行进度说明），
 * 用轻量时间线样式呈现，避免连续堆叠多个大白卡片。
 * 运行中的单行短句直接以轻量时间线流式出现，工具启动后形态不变，彻底避免先弹大卡再缩回的突兀跳动。
 */
function isProgressNote(index: number): boolean {
  const m = msgs.value[index]
  if (!m || m.kind !== 'ai' || materialSource.value) return false
  const trimmed = m.text.trim()
  if (!trimmed || trimmed.length > 130 || /[\n`#|]/.test(trimmed)) return false
  let hasLaterUser = false
  for (let j = index + 1; j < msgs.value.length; j += 1) {
    const next = msgs.value[j]
    if (next.kind === 'me') {
      hasLaterUser = true
      break
    }
    if (next.kind === 'ai' || next.kind === 'tool' || next.kind === 'report' || next.kind === 'think' || next.kind === 'subagent') {
      return true
    }
  }
  return !hasLaterUser && running.value && !pendingApprovalCallId.value
}

/** 折叠同一轮中连续重复的「已载入记忆」提示。 */
function isDuplicateMemoryUsed(index: number): boolean {
  const m = msgs.value[index]
  if (!m || m.kind !== 'memory-used') return false
  for (let j = index - 1; j >= 0; j -= 1) {
    const prev = msgs.value[j]
    if (prev.kind === 'me') return false
    if (prev.kind === 'memory-used' && prev.count === m.count) return true
  }
  return false
}

const CONCLUSION_HEADING_RE = /(?:^|\n)\s*(?:#{1,4}\s*|\*\*)?(?:诊断)?(?:结论|总结|排查结果)(?:[\s:：*]|$)/m
const STRUCTURED_MD_RE = /\n\s*(?:#{1,4}\s|[-*•]\s|\d+[.、]\s|\|)/
const GENUI_FENCE_RE = /```(?:genui|dsh-ui)[\s\S]*?```/gi

const REPORT_SEVERITY_META = {
  high: { label: '高危', cls: 'sev-danger' },
  medium: { label: '中危', cls: 'sev-warn' },
  low: { label: '低危', cls: 'sev-info' },
  none: { label: '无异常', cls: 'sev-ok' },
  unknown: { label: '', cls: '' },
} as const

/**
 * 判断结论卡与同轮助手正文的关系：
 * - attached：同轮前序存在非进度短句的助手回复卡片；
 * - hideSummary：前序正文已包含完整结论段落；
 * - hidden：正文已完整给出结论且无修复命令、无交互选项、无修复状态、无故障团队交接时，
 *   不再额外堆叠底部结论卡，仅在正文卡片头部保留简洁的严重度胶囊。
 */
function reportContext(index: number): { attached: boolean; hideSummary: boolean; hidden: boolean; proseIndex: number } {
  const m = msgs.value[index]
  if (!m || m.kind !== 'report') return { attached: false, hideSummary: false, hidden: false, proseIndex: -1 }
  for (let j = index - 1; j >= 0; j -= 1) {
    const prev = msgs.value[j]
    if (prev.kind === 'me' || prev.kind === 'report' || prev.kind === 'tool') break
    if (prev.kind === 'ai' && prev.text.trim() && !isProgressNote(j)) {
      const prose = prev.text.replace(GENUI_FENCE_RE, '').trim()
      const normProse = prose.replace(/\s+/g, '')
      const normCause = (m.report.rootCause || '').replace(/\s+/g, '')
      const hideSummary = Boolean(
        prose && (
          CONCLUSION_HEADING_RE.test(prose)
          || (prose.length >= 140 && STRUCTURED_MD_RE.test(prose))
          || (normCause.length >= 10 && normProse.includes(normCause))
        ),
      )
      const canHandoffReport = !personal.value && !!current.value?.teamId && !groupId.value && !allHosts.value && taskMode.value === 'DIAGNOSE'
      const hasActionable = !isEmptyCommand(m.report.fixCommand)
        || (m.report.options?.length ?? 0) > 0
        || Boolean(m.fixExecuted)
        || Boolean(m.fixOutcome)
        || (canHandoffReport && Boolean(m.reportId) && m.report.severity !== 'none')
      return { attached: true, hideSummary, hidden: hideSummary && !hasActionable, proseIndex: j }
    }
  }
  return { attached: false, hideSummary: false, hidden: false, proseIndex: -1 }
}

/** 紧随当前 AI 正文的已隐藏结论卡：将严重度状态收进正文卡片标题栏，避免重复堆叠整张卡片。 */
function inlineReportBadge(aiIndex: number): { label: string; cls: string } | null {
  for (let j = aiIndex + 1; j < msgs.value.length; j += 1) {
    const next = msgs.value[j]
    if (next.kind === 'me' || next.kind === 'ai' || next.kind === 'tool') break
    if (next.kind === 'report') {
      if (!reportContext(j).hidden) return null
      const meta = REPORT_SEVERITY_META[next.report.severity] || REPORT_SEVERITY_META.unknown
      return meta.label ? meta : null
    }
  }
  return null
}

/** 「最新结论 ↓」锚点：结论卡被合并隐藏时直接定位到承载该结论的助手卡片。 */
const latestReportAnchorIndex = computed(() => {
  const idx = lastReportIndex.value
  if (idx < 0) return -1
  const ctx = reportContext(idx)
  return ctx.hidden && ctx.proseIndex >= 0 ? ctx.proseIndex : idx
})

/** 长回复一键折叠状态（按消息 id 记录，便于回看长会话时保持视野清爽）。 */
const collapsedTurns = reactive(new Set<string>())
function isLongAnswer(text: string, index: number): boolean {
  if (index === lastStreamingAiIndex.value) return false
  const prose = text.replace(GENUI_FENCE_RE, '').trim()
  return prose.length >= 420 || prose.split('\n').length >= 11
}
function toggleTurnCollapse(id: string) {
  if (collapsedTurns.has(id)) collapsedTurns.delete(id)
  else collapsedTurns.add(id)
}

/** 附件库弹窗由页面持有：入口在顶部栏，输入框里不再重复放一份。 */
const attachmentLibraryOpen = ref(false)
function onDeletedAttachment(id: number) {
  const index = attachments.value.findIndex(item => item.attachmentId === id)
  if (index >= 0) removeAttachment(index)
}

function pickFile() {
  showPlusMenu.value = false
  fileInput.value?.click()
}

/** 点击专家菜单以外的任何地方都关闭专家面板。 */
function onDocumentClick(e: MouseEvent) {
  if (!showPlusMenu.value) {
    return
  }
  const el = e.target as HTMLElement | null
  if (el && el.closest('.expert-wrap')) {
    return
  }
  showPlusMenu.value = false
  menuSection.value = null
}

/** 提示词增强。 */
const enhancing = ref(false)
/** 增强前的原文与增强后的文本：用于「撤销增强」，用户手动改过输入框就作废。 */
const enhancedOriginal = ref<string | null>(null)
const enhancedText = ref<string | null>(null)

// 用户手动改过输入框 → 撤销不再有意义（否则会丢掉用户自己写的字）
watch(input, (v) => {
  if (enhancedText.value != null && v !== enhancedText.value) {
    enhancedOriginal.value = null
    enhancedText.value = null
  }
})

async function enhance() {
  const text = input.value.trim()
  if (!text) {
    ElMessage.warning('请先输入要增强的内容')
    return
  }
  enhancing.value = true
  try {
    const r = await enhancePrompt(text)
    if (r.code !== 0 || !r.data?.text) {
      ElMessage.error(r.message || '增强失败，请稍后再试')
      return
    }
    // 记下原文：模型改写不一定更贴合用户意思，留一条撤销的路
    enhancedOriginal.value = text
    enhancedText.value = r.data.text
    input.value = r.data.text
    ElMessage.success('已增强提示词')
  } catch (e: any) {
    ElMessage.error(enhanceErrorText(e))
  } finally {
    enhancing.value = false
  }
}

/** 把 axios 的英文错误翻成用户看得懂的话。 */
function enhanceErrorText(e: any): string {
  const code = e?.code
  if (code === 'ECONNABORTED' || /timeout/i.test(String(e?.message || ''))) {
    return '模型响应超时，请稍后再试，或换用响应更快的模型'
  }
  if (code === 'ERR_NETWORK') {
    return '网络异常，增强失败，请检查网络后重试'
  }
  return toErrorText(e, '增强失败')
}

/** 撤销增强：把输入框恢复成增强前的原文。 */
function undoEnhance() {
  if (enhancedOriginal.value == null) {
    return
  }
  input.value = enhancedOriginal.value
  enhancedOriginal.value = null
  enhancedText.value = null
  ElMessage.info('已还原为原来的描述')
}

/** 专家团开关：部署专家可亲自执行，诊断专家只读会诊后交给主模型。 */
async function togglePanelRole() {
  await setCollaboration(collabMode.value !== 'PANEL')
}

async function setCollaboration(enabled: boolean) {
  if (sessionLoading.value || running.value || collaborationChanging.value) return
  const next = enabled ? 'PANEL' : 'SOLO'
  if (next === collabMode.value) return
  collaborationChanging.value = true
  const draft = input.value
  try {
    collabMode.value = next
    if (!enabled) { summonedExpert.value = ''; summonedKeys.value = [] }
    if (msgs.value.length || sessionId.value) {
      await startNewSession(true)
      input.value = draft
    }
    ElMessage.success(enabled ? '已启用智能体团队协作' : '已切换为单智能体模式')
  } finally { collaborationChanging.value = false }
}

function resetExpertSelection() {
  collabMode.value = 'SOLO'
  summonedExpert.value = ''
  summonedKeys.value = []
}

async function newChat() {
  if (sessionLoading.value) return
  resetExpertSelection()
  cancelAutoChoose()
  if (running.value) {
    // 允许多个会话并行：当前这条在后台继续跑，切回左侧会话列表即可看进度和结果。
    // 不要自动停止 —— 用户可能正是想让它跑完才开新建会话的。
    ElMessage.info('当前会话将在后台继续运行，可通过左侧会话列表查看结果')
  }
  await startNewSession()
}

async function loadGroups() {
  try {
    const g = await listHostGroups()
    if (g.code === 0) {
      groups.value = g.data || []
    }
  } catch (e) {
    // 对象加载失败不影响单机诊断，只是选择器里少一组选项
    console.error('加载资源对象失败', e)
  }
}

let hostsRequest: Promise<void> | null = null
function reloadHosts() {
  return hostsRequest ??= fetchHosts().finally(() => { hostsRequest = null })
}

async function fetchHosts() {
  loadError.value = ''
  hostsLoading.value = true
  try {
    const h = await listHosts()
    if (h.code !== 0) {
      loadError.value = h.message || '请稍后重试'
      return
    }
    hosts.value = h.data || []

    // 默认盯一台，而不是全部：诊断通常从单机开始，全量诊断应是一次显式选择。
    if (hosts.value.length && !hasTarget.value) {
      hostId.value = hosts.value[0].id
    }
  } catch (e) {
    loadError.value = toErrorText(e)
    console.error('加载主机列表失败', e)
  } finally {
    hostsLoading.value = false
  }
}

let lastDiagnosePath: string | null = null
let resuming = false

async function refreshCurrentSession(id: number) {
  const refresh = session.load(id)
  const generation = session.generation()
  const result = await refresh
  if (session.generation() !== generation || !viewActive.value || sessionId.value !== id) return
  if (result) stream.resetReplay()
  if (running.value) subscribe(id, true, !!result)
}

watch(
  () => viewActive.value && route.name === 'diagnose' ? route.fullPath : null,
  async (path, _prev, onCleanup) => {
    if (path === null) return
    const { query: q } = route
    let active = true
    onCleanup(() => { active = false })
    const resume = resuming
    resuming = false
    const resumedSameRoute = resume && lastDiagnosePath === path
    lastDiagnosePath = path
    if (resumedSameRoute && (!q.session || Number(q.session) === sessionId.value)) {
      if (sessionId.value) await refreshCurrentSession(sessionId.value)
      return
    }
    if (sessionLoading.value) session.invalidate()
    const review = q.review ? takeFaultReviewDraft(q.review) : null
    if (q.review && review === null) return
    if (groupDraft && (q.resource || q.new || q.host || q.group || q.session)) { input.value = ''; groupDraft = null }

    if (q.resource) {
      const handoff = takeResourceChat(q.resource)
      if (!handoff) return
      resetExpertSelection()
      session.reset()
      if (!active) return
      attachments.value = []
      currentExecutor.value = null
      taskMode.value = 'DIAGNOSE'
      allHosts.value = false
      hostId.value = null
      groupId.value = null
      if ('k8sCase' in handoff.target) {
        if (handoff.materialSource?.kind !== 'k8s') return
        const source = handoff.materialSource
        caseNotice.value = '正在核对排查证据…'
        materialSource.value = source
        input.value = ''
        const abort = new AbortController()
        onCleanup(() => abort.abort())
        try {
          const currentCase = await getCase(source.clusterId, source.caseId, abort.signal)
          if (!active) return
          if (currentCase.uid !== source.uid || currentCase.name !== source.name || currentCase.namespace !== source.namespace || !currentCase.entries.length)
            throw new Error('目标已变更或暂无可读取的证据，请返回排查记录。')
          caseNotice.value = ''
          if (currentCase.sessionId) {
            const loaded = await session.load(currentCase.sessionId)
            if (!active) return
            if (loaded) {
              await router.replace({name:'diagnose',query:{session:String(currentCase.sessionId)}})
              if (loaded.running) subscribe(currentCase.sessionId, true, true)
              return
            }
          }
          input.value = handoff.prompt
        } catch (e) { if (active) caseNotice.value = toErrorText(e, '读取排查证据失败，请返回排查记录重试。') }
        return
      }
      if ('scriptOnly' in handoff.target) {
        materialSource.value = { kind: 'script' }
        input.value = handoff.prompt
        return
      }
      if (handoff.target.groupId != null) {
        const available = await listHostGroups().catch(() => null)
        if (!active) return
        const group = available?.code === 0 && available.data.find(g => g.id === handoff.target.groupId && g.hostIds.length)
        if (!group) { input.value = ''; ElMessage.warning('资源组不可用或不含主机，请返回重新选择'); return }
        const members = handoff.target.hostIds
        if (!sameTargets(members, group.hostIds)) {
          input.value = ''; ElMessage.warning('资源组成员已变更，请返回重新选择'); return
        }
        groupDraft = { id:group.id, members:[...members] }
        groups.value = available!.data
        hostId.value = null
        groupId.value = group.id
      } else if ('allHosts' in handoff.target && handoff.target.allHosts) {
        await reloadHosts()
        if (!active) return
        if (loadError.value || !hosts.value.length) {
          input.value = ''; allHosts.value = false; hostId.value = null; ElMessage.warning('暂无可用主机，请返回重新选择'); return
        }
        allHosts.value = true
        hostId.value = null
        groupId.value = null
      } else {
        await reloadHosts()
        if (!active) return
        if (loadError.value || !hostIndex.value.has(handoff.target.hostId)) {
          input.value = ''; hostId.value = null; ElMessage.warning('目标主机不可用，请返回重新选择'); return
        }
        hostId.value = handoff.target.hostId
      }
      materialSource.value = handoff.materialSource ?? null
      input.value = handoff.prompt
      if (handoff.start) await send()
      return
    }

    if (materialSource.value && (q.new || q.group || q.host)) session.reset()
    if (!active) return
    if (q.new) resetExpertSelection()
    // 从「专家团」工作台跳过来：开启专家团并把问题预填到输入框
    if (q.panel === '1') {
      collabMode.value = 'PANEL'
    }
    if (typeof q.expert === 'string' && q.expert) {
      summonedExpert.value = q.expert
      collabMode.value = 'PANEL'
    }
    // key 才是后端点将依据：名字只用于显示
    if (typeof q.expertKey === 'string' && q.expertKey) {
      summonedKeys.value = [q.expertKey]
    }
    if (typeof q.expertKeys === 'string' && q.expertKeys) {
      summonedKeys.value = q.expertKeys
        .split(',')
        .map((k) => k.trim())
        .filter(Boolean)
    }
    if (typeof q.q === 'string' && q.q) {
      input.value = q.q
    }

    // 专家页会把任务模式一起带过来。部署专家只有在部署会话里才会被后端认可为
    // 执行者；落在默认诊断模式会被过滤掉，AI 于是说「当前是诊断模式，没法安装」。
    if (q.mode === 'DEPLOY') {
      taskMode.value = 'DEPLOY'
    } else if (q.mode === 'DIAGNOSE') {
      taskMode.value = 'DIAGNOSE'
    }

    if (q.new) {
      if (running.value) {
        // 与 newChat() 同一口径：允许并行，当前这条留在后台继续跑
        ElMessage.info('当前会话将在后台继续运行，可通过左侧会话列表查看结果')
      }
      resetSessionForTarget()
      if (review !== null) input.value = review
      else if (typeof q.q === 'string' && q.q) input.value = q.q
      if (!hasTarget.value) await reloadHosts()
      if (active && hasTarget.value) await ensureSession()
      return
    }

    if (q.session) {
      const sid = Number(q.session)
      if (Number.isSafeInteger(sid) && sid > 0 && sid !== sessionId.value) {
        const res = await session.load(sid)
        if (!res || !active || !viewActive.value) return
        stream.resetReplay()
        if (!resume || res.running) subscribe(sid, true, res.running)
      } else if (resume && sessionId.value) {
        await refreshCurrentSession(sessionId.value)
      }
      return
    }

    if (q.group) {
      const gid = Number(q.group)
      if (!Number.isNaN(gid) && gid !== groupId.value) {
        if (running.value) {
          ElMessage.warning('会话进行中，请等待当前任务结束后再切换目标')
          return
        }
        groupId.value = gid
        hostId.value = null
        allHosts.value = false
        resetSessionForTarget()
      } else if (resume && sessionId.value) {
        await refreshCurrentSession(sessionId.value)
      }
      return
    }

    if (q.host) {
      const hid = Number(q.host)
      if (!Number.isNaN(hid) && hid !== hostId.value) {
        if (running.value) {
          ElMessage.warning('当前任务执行中，请在任务完成后切换主机')
          return
        }
        hostId.value = hid

        allHosts.value = false
        groupId.value = null
        resetSessionForTarget()
        await ensureSession()
        return
      }
    }
    if (resume && sessionId.value) await refreshCurrentSession(sessionId.value)
  },
  // immediate 必填：从总览/侧栏带 ?host= / ?session= / ?new= 进来时组件是全新挂载，
  // watcher 建立时 query 已存在且之后不再变化，没有 immediate 就永不触发（点哪都没反应）。
  { immediate: true }
)

// 输入区组件需要读写大量页面级状态，用 provide 传递同一份上下文
const diagnoseCtx: DiagnoseCtx = {
  input, attachments, hasTarget, slashOpen, slashItems,
  displayMode, currentScene, pickScene, approvalMode,
  permissionModes, fullAutoAccess, currentModel, modelList, modelListLoading, modelLoadError, modelIssue, loadModelSettings, speechEnabled, speechScope, searchEnabled, searchSaving, searchBlockedReason, toggleSearch,
  showPlusMenu, menuSection, expertQuery, expertResults,
  summonedExpert, collabMode, collaborationChanging, setCollaboration, liveUsage, enhancing, enhancedOriginal,
  running, stopping, sessionLoading, sendBusy, inputRef,
  thinkingIndex, thinkingOptions: THINK_OPTIONS, thinkingLabel, setThinkingIndex,
  removeAttachment, onComposerInput, onComposerKeydown, pickSlash,
  setDisplayMode, pickPermissionMode,
  pickModel, pickFile, addFiles, summonExpert, goExperts, clearSummon,
  enhance, undoEnhance, send, stopRun,
}
provide(DIAGNOSE_CTX, diagnoseCtx)
provide('diagnose-choice', (text: string, accepted: () => void) => onChooseOption(text, undefined, accepted))

onMounted(async () => {
  document.addEventListener('click', onDocumentClick)
  window.addEventListener('keydown', onThinkingHotkey)
  window.addEventListener('focus', loadModelSettings)
  window.addEventListener('blur', resetPageDrag)
  window.addEventListener('dragend', resetPageDrag)
  loadApprovalMode()
  loadModelSettings()
  loadGroups()
  listPanelRoles()
    .then((r) => {
      if (r.code === 0) panelRoles.value = r.data || []
    })
    .catch(() => {
      // 专家名片加载失败不影响正常诊断
    })
  startTabPolling()

  // 首次进入与「重试」走同一条加载路径，避免两份实现慢慢长歪
  await reloadHosts()
})

function onThinkingHotkey(event: KeyboardEvent) {
  if (viewActive.value && !event.defaultPrevented && !event.isComposing && event.keyCode !== 229) handleThinkingHotkey(event)
}

function pauseSession() {
  void unlockAll()
  viewActive.value = false
  session.invalidate()
  flushStreamText()
  closeStream()
  stopTabPolling()
  cancelAutoChoose()
}

onDeactivated(pauseSession)
onActivated(() => {
  if (viewActive.value || authRevoked) return
  resuming = true
  viewActive.value = true
  loadModelSettings()
  startTabPolling()
})

onAuthRevoked(() => {
  authRevoked = true
  pauseSession()
  session.reset()
  attachments.value = []
})

onBeforeUnmount(() => {
  pauseSession()
  document.removeEventListener('click', onDocumentClick)
  window.removeEventListener('keydown', onThinkingHotkey)
  window.removeEventListener('focus', loadModelSettings)
  window.removeEventListener('blur', resetPageDrag)
  window.removeEventListener('dragend', resetPageDrag)
  if (tickTimer != null) clearInterval(tickTimer)
})
const railHidden = ref(false)
</script>

<template>
  <div
    class="page diagnosis-workspace assistant-workspace"
    @dragenter="onPageDragEnter"
    @dragover="onPageDragOver"
    @dragleave="onPageDragLeave"
    @drop="onPageDrop"
  >
    <Transition name="drop-overlay">
      <div v-if="pageDropActive" class="drop-overlay" role="status" aria-live="polite">
        <div class="drop-card">
          <div class="drop-orb" aria-hidden="true">
            <svg viewBox="0 0 24 24" width="28" height="28" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <path d="M12 16V4m0 0-4.5 4.5M12 4l4.5 4.5" />
              <path d="M4 15v3a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-3" />
            </svg>
          </div>
          <strong>松开鼠标上传附件</strong>
          <p>支持日志、配置文件、代码、文档及图片（单次最多 4 个）</p>
        </div>
      </div>
    </Transition>
    <DiagnoseTopBar
      :workspace-id="workspaceId"
      @update:workspace-id="(v) => (workspaceId = v)"
      :llm-has-key="llmHasKey"
      :has-report="hasReport"
      :has-messages="!!msgs.length"
      :has-material="!!materialSource"
      :session-loading="sessionLoading"
      @settings="goSettings"
      @export="exportReport"
      @new-chat="newChat"
      @open-attachments="attachmentLibraryOpen = true"
    >
      <template #records>
        <DiagnoseContext v-if="executionSteps.length" :key="sessionId ?? 'draft'" :steps="executionSteps" @locate="locateTool" />
      </template>
      <template #target>
        <span v-if="materialSource">{{ targetLabel }}</span>
        <RouterLink v-if="k8sSource" class="report-jump disk-return" :to="{name:'k8s',query:{cluster:k8sSource.clusterId,ns:k8sSource.namespace,tab:'cases',case:k8sSource.caseId}}">返回排查证据</RouterLink>
        <HostTargetPicker v-if="!materialSource" ref="targetPicker" :hosts="hosts" :host-id="hostId" :all-hosts="allHosts"
          :groups="groups" :group-id="groupId" @pick="pickTarget" @pick-group="pickGroup" @add-host="goAddHost" />
        <RouterLink v-if="!personal && current?.teamId && !allHosts && !groupId && current.teamId === workTeamId"
          class="report-jump disk-return" :to="{name:'team-overview'}">本组交接</RouterLink>
        <span v-else-if="!personal && current?.teamId && !allHosts && !groupId">其他团队 · {{ searchTeams?.[current.teamId]?.name || '#' + current.teamId }}</span>
        <RouterLink v-if="materialSource?.kind === 'disk'" class="report-jump disk-return"
          :to="{ name:'disks', query:{hostId:String(materialSource.hostId), device:materialSource.device} }">
          返回磁盘 <span>{{ materialSource.device }}</span>
        </RouterLink>
        <RouterLink v-if="hostId && releaseDraftFor(route.query.resource)?.hostId === hostId" class="report-jump disk-return"
          :to="{ name:'releases', query:{ resumeRelease:route.query.resource } }">返回项目发布</RouterLink>
      </template>
      <template #rail-toggle>
        <button type="button" class="rz-ib assistant-toggle" :aria-expanded="!railHidden" aria-controls="assistant-context"
          :title="railHidden?'展开排查上下文':'收起排查上下文'" :aria-label="railHidden?'展开排查上下文':'收起排查上下文'" @click="railHidden=!railHidden">
          <RIcon :name="railHidden?'panel-right-open':'panel-right-close'" :size="17"/>
        </button>
      </template>
    </DiagnoseTopBar>
    <div class="rz-chat-grid" :class="{'context-folded':railHidden}">
    <div class="rz-chat-pane">


    <AttachmentManager
      v-if="attachmentLibraryOpen"
      @close="attachmentLibraryOpen = false"
      @deleted="onDeletedAttachment"
    />

      <!-- 专家团：常驻入口，没诊断专家时点开也能看到主模型与说明 -->
      <input
        ref="fileInput"
        type="file"
        multiple
        class="file-hidden"
        accept=".txt,.log,.conf,.cfg,.ini,.yaml,.yml,.json,.xml,.md,.csv,.env,.sh,.py,.js,.ts,.java,.sql,.html,.htm,.rtf,.doc,.docx,.pdf,.xls,.xlsx,.ppt,.pptx,.odt,.ods,.odp,.zip,.rar,.7z,.tar,.gz,.png,.jpg,.jpeg,.webp,.gif"
        @change="onFilePicked"
      />

      <DiagnoseTabBar
        :tabs="openTabs"
        :active-id="sessionId"
        :running="runningMap"
        :session-loading="sessionLoading"
        @switch="switchTab"
        @close="closeTab"
      />

      <template v-if="!msgs.length">
      <div class="hero">
        <div class="hero-inner">
          <header v-if="materialSource && (hostIndependent || !loadError)" class="material-heading">
            <h1>{{ materialTitle }}</h1>
            <span v-if="k8sSource">排查记录 #{{ k8sSource.caseId }} · {{ targetLabel }} · 只读分析</span>
            <p v-if="k8sSource && !sessionId && caseNotice" role="status">{{ caseNotice }}</p>
            <span v-if="materialSource.kind === 'sql'">{{ materialSource.engine === 'postgres' ? 'PostgreSQL' : 'MySQL' }} · {{ materialSource.database }}</span>
          </header>
          <DiagnoseHeroIntro v-else :has-target="hasTarget" :has-hosts="hosts.length > 0"
            :loading="hostsLoading" :load-error="loadError" :deploy="taskMode === 'DEPLOY'"
            @retry="reloadHosts" @add-host="goAddHost" @pick-target="targetPicker?.openPicker()" />

          <DiagnoseComposer v-if="hasTarget && (hostIndependent || !loadError)" mode="hero" :material-only="!!materialSource" />

          <section v-if="hasTarget && !loadError && !materialSource" class="ops-panel" aria-labelledby="scenario-title">
            <div class="preset-head">
              <div class="preset-title">
                <h2 id="scenario-title">常用运维任务</h2>
                <span>选择后填入草稿，确认后再发送</span>
              </div>
              <div class="preset-actions">
                <button v-if="hostId" type="button" class="release-shortcut" @click="router.push({name:'releases',query:{ai:'plan',host:String(hostId)}})">AI 编排项目上线</button>
                <button type="button" class="scenarios-toggle" :aria-expanded="moreScenarios" aria-controls="scenario-list"
                  @click="moreScenarios = !moreScenarios">
                  {{ moreScenarios ? '收起场景' : '全部场景' }}
                  <svg viewBox="0 0 16 16" width="14" height="14" fill="none" stroke="currentColor"
                    stroke-width="1.5" aria-hidden="true"><path d="m4 6 4 4 4-4" /></svg>
                </button>
              </div>
            </div>
            <div id="scenario-list" class="ops-grid">
              <button v-for="s in (moreScenarios ? opsShortcuts : opsShortcuts.slice(0, 4))" :key="s.label"
                type="button" class="ops-item" :disabled="choosingScenario" :title="`填写任务草稿：${s.label}`" @click="pickSlash(s)">
                <span class="ops-ico" aria-hidden="true">
                  <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor"
                    stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
                    <path v-for="d in s.paths" :key="d" :d="d" />
                  </svg>
                </span>
                <strong>{{ s.label }}</strong>
                <span class="scenario-kind" :class="{ 'change-task': s.deploy }">{{ s.deploy ? '部署' : '只读' }}</span>
                <span class="scenario-detail">{{ s.detail }}</span>
              </button>
            </div>
          </section>
        </div>
      </div>
      </template>

      <template v-else>

        <header class="conversation-head">
          <h1>{{ materialSource ? materialTitle : taskMode === 'DEPLOY' ? '部署记录' : '排查记录' }}</h1>
          <span v-if="!materialSource" :class="taskMode === 'DEPLOY' ? 'deploy-mark' : 'read-mark'">
            {{ taskMode === 'DEPLOY' ? '可执行变更' : '只读排查' }}
          </span>
          <button v-if="hasReport" type="button" class="report-jump" @click="locateReport">
            最新结论 <span aria-hidden="true">↓</span>
          </button>
        </header>
        <div ref="chatBox" class="stream" role="log" aria-label="运维任务对话" aria-live="polite" aria-relevant="additions text" @scroll.passive="onChatScroll">
          <div class="stream-inner">
            <button v-if="msgs.length > 50" type="button" data-testid="history-fold-toggle"
              :aria-expanded="historyExpanded" @click="historyExpanded = !historyExpanded">
              {{ historyExpanded ? '收起更早消息' : `展开更早的 ${msgs.length - 50} 条消息` }}
            </button>
            <template v-for="{ m, i } in visibleMessages" :key="m.id">

              <div v-if="m.kind === 'review'" class="turn review-turn">
                <span
                  class="review-tag"
                  :class="{
                    ok: m.allow && m.risk === 'LOW',
                    ask: m.risk === 'MEDIUM',
                    deny: !m.allow && m.risk === 'HIGH',
                  }"
                >
                  AI 自审 ·
                  {{ m.risk === 'HIGH' ? '高风险' : m.risk === 'MEDIUM' ? '中风险' : m.risk === 'LOW' ? '低风险' : '风险未核对' }} · {{ m.allow ? '已放行' : m.risk === 'HIGH' ? '已拒绝' : '待确认' }}
                </span>
                <span v-if="m.reason" class="review-reason">{{ m.reason }}</span>
              </div>

              <div v-if="m.kind === 'me'" class="turn me" :class="{ 'fresh-turn': m.liveArrival }">
                <div class="bub me">{{ m.text }}</div>

                <span v-if="m.queued" class="inserted-tag" title="已插入当前诊断，AI 会在当前步骤结束后读到">
                  已插入
                </span>
              </div>

              <div
                v-else-if="m.kind === 'ai' && m.text.trim()"
                :id="i === latestReportAnchorIndex ? 'latest-diagnosis-report' : undefined"
                :tabindex="i === latestReportAnchorIndex ? -1 : undefined"
                class="turn answer-turn"
                :class="{
                  'fresh-turn': m.liveArrival,
                  'is-note': isProgressNote(i),
                  'is-streaming': i === lastStreamingAiIndex,
                  'is-collapsed': !isProgressNote(i) && collapsedTurns.has(m.id),
                }"
                aria-label="助手回复"
              >
                <template v-if="isProgressNote(i)">
                  <span class="note-rail" aria-hidden="true">
                    <span class="note-dot" />
                  </span>
                  <div class="bub ai is-note-bub">
                    <MdContent
                      :text="m.text"
                      :streaming="i === lastStreamingAiIndex"
                      :sql-context="materialSource?.kind === 'sql' ? materialSource : undefined"
                      :script-material="scriptChat"
                      :website-host="materialSource?.kind === 'website' ? materialSource.hostId : undefined"
                      :material-only="!!materialSource"
                      :inspection-context="sessionId ? { sessionId, hosts, busy: running || hostsLoading } : undefined"
                      @choose="onGenUiChoose"
                    />
                  </div>
                </template>
                <template v-else>
                  <DiagnoseAvatar v-if="currentExecutor" :executor="currentExecutor" />
                  <span v-else class="ai-avatar" :class="{ 'is-live': i === lastStreamingAiIndex }" aria-hidden="true">
                    <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
                      <path d="M12 3l1.9 4.9L19 10l-5.1 2.1L12 17l-1.9-4.9L5 10l5.1-2.1L12 3z" />
                    </svg>
                  </span>
                  <div class="bub ai is-card-bub">
                    <div class="ai-meta">
                      <span class="speaker">{{ currentExecutor ? currentExecutor.name : '智维助手' }}</span>
                      <span v-if="i === lastStreamingAiIndex" class="live-badge">生成中</span>
                      <span
                        v-else-if="inlineReportBadge(i)"
                        class="inline-sev-badge"
                        :class="inlineReportBadge(i)!.cls"
                      >{{ inlineReportBadge(i)!.label }}</span>
                      <button
                        v-if="isLongAnswer(m.text, i)"
                        type="button"
                        class="fold-btn"
                        @click="toggleTurnCollapse(m.id)"
                      >{{ collapsedTurns.has(m.id) ? '展开全文' : '收起' }}</button>
                    </div>
                    <div class="ai-body-wrap" :class="{ 'is-folded': collapsedTurns.has(m.id) }">
                      <MdContent
                        :text="m.text"
                        :streaming="i === lastStreamingAiIndex"
                        :sql-context="materialSource?.kind === 'sql' ? materialSource : undefined"
                        :script-material="scriptChat"
                        :website-host="materialSource?.kind === 'website' ? materialSource.hostId : undefined"
                        :material-only="!!materialSource"
                        :inspection-context="sessionId ? { sessionId, hosts, busy: running || hostsLoading } : undefined"
                        @choose="onGenUiChoose"
                      />
                    </div>
                    <button
                      v-if="collapsedTurns.has(m.id)"
                      type="button"
                      class="unfold-bar"
                      @click="toggleTurnCollapse(m.id)"
                    >展开完整内容 ↓</button>
                  </div>
                </template>
              </div>

              <div v-else-if="m.kind === 'expert'" class="turn">
                <div class="avatar" :style="{ background: m.key ? 'transparent' : m.color }">
                  <ExpertBadge v-if="m.key" :name="m.key" :color="m.color" :size="26" />
                  <template v-else>{{ m.role.slice(0, 1) }}</template>
                </div>
                <div class="bub ai expert-bub" :class="{ failed: !m.ok, pending: m.pending }">
                  <div class="expert-name" :style="{ color: m.color }">{{ m.role }}</div>
                  <div v-if="m.pending" class="expert-pending">
                    <span class="pending-dot" />正在分析…
                  </div>
                  <MdContent v-else-if="m.ok" :text="m.text" :interactive="false" />
                  <div v-else class="expert-failed">
                    {{ m.text || '该方向未完成' }}
                  </div>
                </div>
              </div>

              <div v-else-if="m.kind === 'sys'" class="sys">
                <span class="sys-pill">{{ m.text }}</span>
              </div>
              <div v-else-if="m.kind === 'memory-used' && !isDuplicateMemoryUsed(i)" class="sys">
                <RouterLink class="memory-pill" :to="{ name: 'memory' }">
                  <svg viewBox="0 0 16 16" width="13" height="13" fill="none" stroke="currentColor" stroke-width="1.6" aria-hidden="true">
                    <path d="M3 3.5A1.5 1.5 0 0 1 4.5 2H13v11.5H4.5A1.5 1.5 0 0 0 3 15V3.5z" />
                    <path d="M3 13.5A1.5 1.5 0 0 1 4.5 12H13" />
                  </svg>
                  已关联 {{ m.count }} 条运维记忆
                </RouterLink>
              </div>
              <div v-else-if="m.kind === 'memory-referenced'" class="sys sys-refs">
                <span class="ref-label">引用经验</span>
                <RouterLink
                  v-for="memory in m.memories"
                  :key="memory.id"
                  class="memory-pill"
                  :to="{ name: 'memory', query: { memory: String(memory.id) } }"
                >
                  {{ memory.title }} · v{{ memory.revision }}
                </RouterLink>
              </div>

              <div v-else-if="m.kind === 'stats'" class="stats-row">
                <span class="stats-text">
                  已完成 · {{ m.rounds }} 轮 · {{ formatDuration(m.totalMs) }}
                </span>
                <TurnUsagePill v-if="m.usage" :usage="m.usage" />
              </div>

              <div v-else-if="m.kind === 'error'" class="err-row">
                <span class="err-dot" />
                <span>
                  <b>任务执行异常</b>{{ m.text }}
                </span>
              </div>

              <div v-else-if="m.kind === 'think' && showProcess" class="think-block">
                <button class="think-head" :aria-expanded="m.expanded" @click="toggleThink(m)">
                  <span class="think-caret" :class="{ open: m.expanded }" />
                  <span class="think-title">思考过程</span>
                </button>
                <div v-if="m.expanded" class="think-body">{{ m.text }}</div>
              </div>

              <div v-else-if="m.kind === 'tool' && showProcess" class="turn tool-turn">
                <DiagnoseToolCard :tool="m" :data-step-id="m.id" :detailed="isDetailed" :flash="flashMessageId === m.id" />
              </div>

              <div v-else-if="m.kind === 'subagent' && showProcess" class="turn">
                <DiagnoseAvatar :executor="currentExecutor" />
                <div class="subagent-card" :class="m.status.toLowerCase()">
                  <div class="sa-head">
                    <span class="sa-spinner" aria-hidden="true" />
                    <span class="sa-role">{{ m.role }}</span>
                    <span class="sa-status">{{ subagentStatusText(m.status) }}</span>
                    <span v-if="m.status !== 'STARTED'" class="sa-ms">
                      {{ (m.durationMs / 1000).toFixed(1) }}s
                    </span>
                  </div>
                  <div class="sa-task">{{ m.task }}</div>
                  <button v-if="subagents.some(item => item.key === m.key)" class="sa-open" @click="openSubagent(m.key)">查看执行步骤</button>
                  <div v-if="m.summary" class="sa-summary">{{ m.summary }}</div>
                  <div v-if="m.error" class="sa-error">{{ m.error }}</div>
                </div>
              </div>

              <div v-else-if="m.kind === 'plan-approve'" class="plan-approve">
                <div class="pa-text">
                  <b>{{ m.approved ? '已批准执行计划' : '执行计划待确认' }}</b>
                  <span>
                    {{ m.approved
                      ? '执行仍遵循权限与安全护栏；未知脚本及高风险操作将按策略确认。'
                      : '批准后计划内常规变更将按当前策略执行，高风险操作仍需确认。' }}
                  </span>
                </div>
                <button
                  v-if="!m.approved"
                  class="sk-btn sk-btn-primary"
                  @click="onApprovePlan(m)"
                >
                  批准执行
                </button>
              </div>

              <div v-else-if="m.kind === 'report' && !reportContext(i).hidden" class="turn report-turn" :class="{ 'is-attached': reportContext(i).attached }" tabindex="-1"
                :id="i === latestReportAnchorIndex ? 'latest-diagnosis-report' : undefined" aria-label="诊断结论">
                <ConclusionCard
                  :report="m.report"
                  :report-id="m.reportId"
                  :fix-executed="m.fixExecuted"
                  :fix-outcome="m.fixOutcome"
                  :remediating="remediating"
                  :host-id="hostId"
                  :tools="toolRefs"
                  :coverage="coverage"
                  :auto-choose-remaining="i === lastReportIndex ? autoChooseRemaining : 0"
                  :can-handoff="!personal && !!current?.teamId && !groupId && !allHosts && taskMode === 'DIAGNOSE'"
                  :attached="reportContext(i).attached"
                  :hide-summary="reportContext(i).hideSummary"
                  @choose="(option) => onChooseOption(option, m)"
                  @locate="locateTool"
                  @remediate="(p) => onRemediate(p, m)"
                  @handoff="openHandoff(m.reportId)"
                />
              </div>
            </template>

            <div v-if="activity && !pendingApprovalCallId" class="thinking">
              <div class="thinking-pill">
                <ThinkingOrb :state="activity.state" />
                <span role="status">{{ activity.text }}</span>
                <span class="thinking-time" role="timer">{{ elapsed }}s</span>
              </div>
            </div>
          </div>
        </div>

        <div v-if="!autoFollow && (showJump || hasNewMessages)" class="latest-jump">
          <button @click="scrollToBottom(true)">{{ hasNewMessages ? '有新消息 · 查看最新' : '回到最新消息' }} ↓</button>
        </div>
        <div class="composer-wrap">
          <div v-if="pendingApprovalCallId && !approvalOpen" class="approval-banner" role="status">
            <span>存在待审批操作，请确认后继续。</span>
            <button class="link" @click="reopenApproval">查看审批</button>
          </div>
          <DiagnoseComposer mode="chat" :material-only="!!materialSource" />
        </div>
      </template>

    </div>
    <AssistantRail v-if="!railHidden" id="assistant-context" :host-id="hostId" :session-id="sessionId" :workspace-id="workspaceId" :multi="allHosts || groupId!=null" />
    </div>
    <!-- 诊断专家详情：它自己的会话过程（命令、输出、思考片段） -->
    <el-dialog
      v-model="subagentDrawer"
      :title="activeSubagent ? `诊断专家 · ${activeSubagent.role}` : '诊断专家'"
      width="min(520px, 94vw)"
      append-to-body
     align-center>
      <div v-if="activeSubagent" class="sa-drawer">
        <div class="sad-head">
          <span class="sad-role">{{ activeSubagent.role }}</span>
          <span class="sad-status">{{ subagentStatusText(activeSubagent.status) }}</span>
          <span v-if="activeSubagent.status !== 'STARTED'" class="sad-ms">
            {{ (activeSubagent.durationMs / 1000).toFixed(1) }}s
          </span>
        </div>
        <p class="sad-task">{{ activeSubagent.task }}</p>
        <div v-if="activeSubagent.error" class="sad-error">{{ activeSubagent.error }}</div>

        <div class="sad-steps">
          <div v-for="(st, i) in activeSubagent.steps" :key="i" class="sad-step" :class="st.kind">
            <template v-if="st.kind === 'tool_call'">
              <div class="sad-cmd">$ {{ st.command }}</div>
              <div v-if="st.purpose" class="sad-purpose">{{ st.purpose }}</div>
            </template>
            <template v-else-if="st.kind === 'tool_result'">
              <div class="sad-res" :class="{ bad: st.ok === false }">
                <span class="sad-res-meta">
                  {{ st.ok === false ? '失败' : '完成' }} · 退出码 {{ st.exitCode ?? '—' }} ·
                  {{ st.durationMs }}ms
                </span>
                <pre v-if="st.text">{{ st.text }}</pre>
              </div>
            </template>
            <template v-else-if="st.kind === 'approval'">
              <div class="sad-approval">
                请求审批：{{ st.command }}<span v-if="st.text">（{{ st.text }}）</span>
              </div>
            </template>
            <template v-else-if="st.kind === 'reasoning'">
              <div class="sad-reason">{{ st.text }}</div>
            </template>
            <template v-else>
              <div class="sad-text">{{ st.text }}</div>
            </template>
          </div>
          <div v-if="!activeSubagent.steps.length" class="sad-empty">
            还没有可展示的步骤（诊断专家刚开始，或这轮没有调用工具）。
          </div>
        </div>

        <div v-if="activeSubagent.summary" class="sad-summary">
          <div class="sad-summary-title">最终结论</div>
          <pre>{{ activeSubagent.summary }}</pre>
        </div>
      </div>
    </el-dialog>

    <ApprovalDialog
      :open="approvalOpen"
      :title="approvalTitle"
      :target="approvalTarget"
      :tool="approvalTool"
      :call-id="approvalCallId"
      :command="approvalCommand"
      :guard-reason="approvalReason"
      :warning="approvalWarning"
      :busy="approving"
      :risk="approvalRisk"
      :danger="approvalRisk === 'HIGH'"
      @approve="onApprove"
      @reject="onReject"
      @dismiss="approvalOpen = false"
    />
    <HandoffCreateDialog v-model="handoffOpen" :session-id="handoffTarget?.sessionId ?? null" :report-id="handoffTarget?.reportId ?? null" />

  </div>
</template>

<style scoped src="./DiagnoseView.css"></style>

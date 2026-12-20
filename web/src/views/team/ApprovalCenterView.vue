<script setup lang="ts">
import { routeId, type EntityId } from '@/utils/entityId'
import '@/styles/pages/approval.css'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { getChange, workTarget, type ChangeCard } from '@/api/teamWork'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { getMyTeams } from '@/api/team'
import { getMe } from '@/api/user'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { resourceChat } from '@/utils/resourceChat'
import {
  aiReviewCommandApproval,
  aiReviewVmQuotaRequest,
  approveApproval,
  cancelApproval,
  getApprovalAiPolicy,
  listApprovalAiReviews,
  listApprovals,
  rejectApproval,
  runApprovalAiBatch,
  submitApproval,
  type ApprovalAiPolicy,
  type ApprovalAiReview,
  type TeamApproval,
} from '@/api/approval'
import {
  approveVmQuotaRequest,
  cancelVmQuotaRequest,
  formatQuotaMem,
  getVmGovernanceOverview,
  listVmQuotaRequests,
  rejectVmQuotaRequest,
  type VmMemberQuota,
  type VmQuotaRequest,
} from '@/api/vmQuota'
import VmQuotaRequestDialog from '@/components/VmQuotaRequestDialog.vue'
import ApprovalAiAutomationPanel from '@/components/approval/ApprovalAiAutomationPanel.vue'
import RIcon from '@/ridge/RIcon.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import { listHosts, type Host } from '@/api/host'

let router: ReturnType<typeof useRouter> | null = null
try { router = useRouter() } catch { router = null }

type Category = 'commands' | 'vmQuota' | 'aiAutomation'
type Tab = 'pending' | 'mine' | 'processed'

const category = ref<Category>('commands')
const approvals = ref<TeamApproval[]>([])
const vmQuotaRequests = ref<VmQuotaRequest[]>([])
const aiPolicy = ref<ApprovalAiPolicy | null>(null)
const aiReviews = ref<ApprovalAiReview[]>([])
const aiRunningBatch = ref(false)
const draftDirty = ref(false)
const savingPolicy = ref(false)
const reviewsError = ref('')
const policyError = ref('')
const myVmQuota = ref<VmMemberQuota | null>(null)
const vmQuotaDialogOpen = ref(false)
const hosts = ref<Host[]>([])
const loading = ref(true)
const error = ref('')
const tab = ref<Tab>('pending')
const riskFilter = ref<'ALL' | 'HIGH' | 'MEDIUM' | 'LOW'>('ALL')
const keyword = ref('')
watch(() => router?.currentRoute?.value?.query, query => {
  const id = query?.quotaRequest ?? query?.approval
  if (id) category.value = query?.quotaRequest ? 'vmQuota' : 'commands'
  if (typeof id === 'string' && /^[1-9]\d*$/.test(id)) keyword.value = '#' + id
}, { immediate: true })
const role = ref<'ADMIN' | 'OPERATOR' | 'READONLY'>('OPERATOR')
const teamId = ref<number | null>(null)
const myId = ref<number | null>(null)
let loadSeq = 0
const { activeTeamId, setActiveTeam } = useActiveTeam()

const isAdmin = computed(() => role.value === 'ADMIN')
const isReadonly = computed(() => role.value === 'READONLY')
const roleLabel = computed(() =>
  isAdmin.value ? '团队管理员' : isReadonly.value ? '只读成员' : '运维成员',
)

const tabs = computed(() => {
  if (isAdmin.value) {
    return [
      { id: 'pending' as const, label: '待审批' },
      { id: 'processed' as const, label: '已处理' },
    ]
  }
  if (isReadonly.value) {
    return [{ id: 'processed' as const, label: '全部记录' }]
  }
  return [
    { id: 'mine' as const, label: '我的申请' },
    { id: 'processed' as const, label: '已处理' },
  ]
})

const filtered = computed(() => {
  let list = approvals.value
  const kw = keyword.value.trim().toLowerCase()
  if (/^#[1-9]\d*$/.test(kw)) return list.filter(item => String(item.id) === kw.slice(1))
  if (!isReadonly.value) {
    if (tab.value === 'pending') list = list.filter((a) => a.status === 'PENDING')
    else if (tab.value === 'processed') list = list.filter((a) => a.status !== 'PENDING')
  }
  if (riskFilter.value !== 'ALL') {
    list = list.filter((a) => a.risk === riskFilter.value)
  }
  if (kw) {
    list = list.filter((a) =>
      `${a.applicant} ${a.hostName} ${a.command} ${a.reason || ''}`.toLowerCase().includes(kw),
    )
  }
  return list
})

const pendingCount = computed(() => approvals.value.filter((a) => a.status === 'PENDING').length)
const vmPendingCount = computed(() => vmQuotaRequests.value.filter((r) => r.status === 'PENDING').length)
const totalPendingCount = computed(() => pendingCount.value + vmPendingCount.value)
const filteredVmRequests = computed(() => {
  let list = vmQuotaRequests.value
  if (/^#[1-9]\d*$/.test(keyword.value)) return list.filter(item => String(item.id) === keyword.value.slice(1))
  if (!isReadonly.value) {
    if (tab.value === 'pending') list = list.filter((a) => a.status === 'PENDING')
    else if (tab.value === 'processed') list = list.filter((a) => a.status !== 'PENDING')
  }
  const kw = keyword.value.trim().toLowerCase()
  if (kw) {
    list = list.filter((a) => `${a.applicant} ${a.reason || ''} ${a.reviewNote || ''}`.toLowerCase().includes(kw))
  }
  return list
})
const highRiskCount = computed(() => approvals.value.filter((a) => a.risk === 'HIGH').length)
const approvedCount = computed(() => approvals.value.filter((a) => a.status === 'APPROVED').length)
const closedCount = computed(() => approvals.value.filter((a) => ['REJECTED', 'CANCELED', 'EXPIRED'].includes(a.status)).length)

const teamHosts = computed(() => hosts.value.filter((h) => h.teamId === teamId.value))

const CMD_PRESETS = [
  { label: '平滑重载 Nginx', cmd: 'nginx -t && systemctl reload nginx', reason: '配置变更后校验并重载 Web 服务' },
  { label: '重启目标容器', cmd: 'docker restart <container_name>', reason: '服务异常恢复，需重启容器实例' },
  { label: '清理过期日志', cmd: 'journalctl --vacuum-time=7d', reason: '释放系统日志占用的根分区磁盘空间' },
]

async function load() {
  const seq = ++loadSeq
  loading.value = true
  draftDirty.value = false
  savingPolicy.value = false
  policyError.value = ''
  reviewsError.value = ''
  error.value = ''
  approvals.value = []
  vmQuotaRequests.value = []
  aiPolicy.value = null
  aiReviews.value = []
  myVmQuota.value = null
  hosts.value = []
  submitOpen.value = false
  vmQuotaDialogOpen.value = false
  try {
    const [teamResp, meResp] = await Promise.all([getMyTeams(), getMe()])
    if (seq !== loadSeq) return
    if (teamResp.code !== 0) {
      error.value = teamResp.message || '读取团队信息失败'
      return
    }
    if (meResp.code !== 0 || !meResp.data?.id) {
      error.value = meResp.message || '读取当前账号失败'
      return
    }
    myId.value = meResp.data.id
    const teams = teamResp.data ?? []
    if (!teams.length) {
      teamId.value = null
      approvals.value = []
      error.value = '当前账号尚未加入团队，无法访问团队审批'
      return
    }
    const current = teams.find((t) => t.id === activeTeamId.value) || teams[0]!
    teamId.value = current.id
    if (current.id !== activeTeamId.value) setActiveTeam(current.id)
    role.value = (current.myRole as typeof role.value) || 'READONLY'
    if (role.value !== 'ADMIN' && category.value === 'aiAutomation') {
      category.value = 'commands'
    }
    if (!tabs.value.some((t) => t.id === tab.value)) {
      tab.value = tabs.value[0]?.id || 'pending'
    }

    const [approvalResp, hostResp, vmReqResp, vmGovResp, aiPolicyResp, aiReviewsResp] = await Promise.all([
      listApprovals(current.id),
      listHosts(),
      Promise.resolve().then(() => listVmQuotaRequests(current.id)).catch(() => ({ code: -1, data: [] as VmQuotaRequest[] })),
      Promise.resolve().then(() => getVmGovernanceOverview(current.id)).catch(() => ({ code: -1, data: null })),
      role.value === 'ADMIN' && typeof getApprovalAiPolicy === 'function'
        ? Promise.resolve().then(() => getApprovalAiPolicy(current.id)).catch(() => ({ code: -1, data: null as ApprovalAiPolicy | null }))
        : Promise.resolve({ code: -1, data: null as ApprovalAiPolicy | null }),
      role.value === 'ADMIN' && typeof listApprovalAiReviews === 'function'
        ? Promise.resolve().then(() => listApprovalAiReviews(current.id, 30)).catch(() => ({ code: -1, data: [] as ApprovalAiReview[] }))
        : Promise.resolve({ code: -1, data: [] as ApprovalAiReview[] }),
    ])
    if (seq !== loadSeq) return
    if (approvalResp.code !== 0) {
      error.value = approvalResp.message || '审批数据加载失败'
      return
    }
    approvals.value = approvalResp.data ?? []
    hosts.value = hostResp.code === 0 ? (hostResp.data ?? []) : []
    vmQuotaRequests.value = vmReqResp.code === 0 ? (vmReqResp.data ?? []) : []
    if (/^#[1-9]\d*$/.test(keyword.value)) {
      const list = category.value === 'vmQuota' ? vmQuotaRequests.value : approvals.value
      const target = list.find(row => String(row.id) === keyword.value.slice(1))
      if (target) tab.value = target.status === 'PENDING' ? 'pending' : 'processed'
      else ElMessage.warning('未找到该申请，可能已失效或无权查看')
    }
    myVmQuota.value = vmGovResp.code === 0 ? (vmGovResp.data?.myQuota ?? null) : null
    aiPolicy.value = aiPolicyResp.code === 0 && aiPolicyResp.data?.teamId === current.id ? aiPolicyResp.data : null
    if (isAdmin.value && !aiPolicy.value) {
      policyError.value = ('message' in aiPolicyResp && aiPolicyResp.message) || '无法读取审批策略，请刷新后重试'
    }
    if (isAdmin.value && (aiReviewsResp.code !== 0 || !aiReviewsResp.data)) {
      reviewsError.value = ('message' in aiReviewsResp && aiReviewsResp.message) || '无法读取审批记录，请刷新后重试'
    }
    aiReviews.value = aiReviewsResp.code === 0 ? (aiReviewsResp.data ?? []) : []
    const requested = routeId(router?.currentRoute?.value?.query?.fromChange)
    if (!isReadonly.value && requested != null) {
      await openFromChange(current.id,requested,seq)
    }
  } catch (e) {
    if (seq === loadSeq) error.value = toErrorText(e, '审批数据加载失败，请稍后重试')
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

// ---------------- 发起申请 ----------------
const submitOpen = ref(false)
const submitting = ref(false)
const submitTeamId = ref<number | null>(null)
const form = ref({ hostId: null as number | null, command: '', reason: '' })

const fromChange = ref<ChangeCard | null>(null)
async function openFromChange(team:number,id:EntityId,seq:number) {
  try {
    const response=await getChange(team,id)
    if (!sameContext(team,seq)) return
    const card=response.data?.change
    if (response.code!==0 || !card || card.state!=='OPEN' || !teamHosts.value.some(h=>h.id===card.hostId))
      throw new Error('关联变更不可用，请回到变更追踪核对团队和主机')
    openSubmit()
    fromChange.value=card
    form.value.hostId=card.hostId
  } catch(e) {
    if (sameContext(team,seq)) ElMessage.error(toErrorText(e,'读取变更失败'))
  } finally {
    if (sameContext(team,seq)) void router?.replace({name:'approvals'})
  }
}

function openSubmit() {
  fromChange.value=null
  submitTeamId.value = teamId.value
  form.value = { hostId: teamHosts.value[0]?.id ?? null, command: '', reason: '' }
  submitOpen.value = true
}

function applyPreset(p: { cmd: string; reason: string }) {
  form.value.command = p.cmd
  if (!form.value.reason.trim()) form.value.reason = p.reason
}

async function doSubmit() {
  if (teamId.value == null || submitTeamId.value !== teamId.value) return
  const targetTeam = teamId.value
  const seq = loadSeq
  const { hostId, command, reason } = form.value
  if (hostId == null) {
    ElMessage.warning('请选择要执行的主机')
    return
  }
  if (!command.trim()) {
    ElMessage.warning('请填写要执行的命令')
    return
  }
  if (!reason.trim()) {
    ElMessage.warning('请填写申请理由，审批人需要知道为什么要执行')
    return
  }
  submitting.value = true
  try {
    const r = fromChange.value
      ? await submitApproval(targetTeam,hostId,command.trim(),reason.trim(),fromChange.value.id)
      : await submitApproval(targetTeam, hostId, command.trim(), reason.trim())
    if (!sameContext(targetTeam, seq)) return
    if (r.code !== 0) {
      ElMessage.error(r.message || '提交失败')
      return
    }
    submitOpen.value = false
    ElMessage.success('已提交，等待另一名管理员审批')
    await load()
  } catch (e) {
    if (sameContext(targetTeam, seq)) ElMessage.error(toErrorText(e, '提交失败'))
  } finally {
    submitting.value = false
  }
}

// ---------------- 审批动作 ----------------
const actions = reactive(new Map<string, 'manual' | 'eval' | 'go'>())
const rowKey = (type: 'cmd' | 'vm', id: number, team = teamId.value) => [team, type, id].join(':')
const confirmationOpen = ref(false)
function reviewing(type: 'cmd' | 'vm', id: number) {
  return confirmationOpen.value || aiRunningBatch.value || actions.has(rowKey(type, id))
}

async function refreshConflict(error: unknown, team: number, seq: number) {
  const failure = error as {code?: number; response?: {status?: number; data?: {code?:number}}}
  if (sameContext(team, seq) && (failure?.code === 409 || failure?.response?.status === 409 || failure?.response?.data?.code === 409)) {
    await load()
  }
}

function sameContext(targetTeam: number, seq: number) {
  return seq === loadSeq && teamId.value === targetTeam && activeTeamId.value === targetTeam
}

function canReview(item: TeamApproval) {
  return isAdmin.value && item.applicantId !== myId.value && item.status === 'PENDING'
}

function canCancel(item: TeamApproval) {
  return item.applicantId === myId.value && item.status === 'PENDING'
}

async function approve(item: TeamApproval) {
  if (reviewing('cmd', item.id) || teamId.value == null || item.teamId !== teamId.value || !canReview(item)) return
  const targetTeam = teamId.value
  const seq = loadSeq
  try {
    confirmationOpen.value = true
    await ElMessageBox.confirm(
      `批准后该命令将立即在「${item.hostName}」上执行：\n${item.command}\n\n确认批准并执行？`,
      '批准并执行',
      { confirmButtonText: '批准并执行', cancelButtonText: '暂不批准', type: 'warning' },
    )
  } catch {
    return
  } finally {
    confirmationOpen.value = false
  }
  if (!sameContext(targetTeam, seq)) return
  const key = rowKey('cmd', item.id, targetTeam)
  actions.set(key, 'manual')
  try {
    const r = await approveApproval(targetTeam, item.id)
    if (!sameContext(targetTeam, seq)) return
    if (r.code !== 0) {
      await refreshConflict(r, targetTeam, seq)
      ElMessage.error(r.message || '批准失败')
      return
    }
    const outcome = execText(r.data)
    if (outcome === '执行成功') ElMessage.success(outcome)
    else ElMessage.warning(`${outcome || '结果待核实'}${r.data.execError ? `：${r.data.execError}` : ''}`)
    await load()
  } catch (e) {
    if (!sameContext(targetTeam, seq)) return
    ElMessage.error(toErrorText(e, '批准失败'))
    await refreshConflict(e, targetTeam, seq)
  } finally {
    actions.delete(key)
  }
}

async function reject(item: TeamApproval) {
  if (reviewing('cmd', item.id) || teamId.value == null || item.teamId !== teamId.value || !canReview(item)) return
  const targetTeam = teamId.value
  const seq = loadSeq
  let note = ''
  try {
    confirmationOpen.value = true
    const r = await ElMessageBox.prompt(
      `拒绝后该命令将不会执行，申请人会收到通知：\n${item.command}`,
      '拒绝申请',
      {
        confirmButtonText: '拒绝',
        cancelButtonText: '取消',
        inputPlaceholder: '写一句原因（可留空）',
        inputType: 'textarea',
      },
    )
    note = r.value || ''
  } catch {
    return
  } finally {
    confirmationOpen.value = false
  }
  if (!sameContext(targetTeam, seq)) return
  const key = rowKey('cmd', item.id, targetTeam)
  actions.set(key, 'manual')
  try {
    const r = await rejectApproval(targetTeam, item.id, note)
    if (!sameContext(targetTeam, seq)) return
    if (r.code !== 0) {
      await refreshConflict(r, targetTeam, seq)
      ElMessage.error(r.message || '拒绝失败')
      return
    }
    ElMessage.success(`已拒绝：${item.hostName}`)
    await load()
  } catch (e) {
    if (!sameContext(targetTeam, seq)) return
    ElMessage.error(toErrorText(e, '拒绝失败'))
    await refreshConflict(e, targetTeam, seq)
  } finally {
    actions.delete(key)
  }
}

async function cancel(item: TeamApproval) {
  if (reviewing('cmd', item.id) || teamId.value == null || item.teamId !== teamId.value || !canCancel(item)) return
  const targetTeam = teamId.value
  const seq = loadSeq
  try {
    confirmationOpen.value = true
    await ElMessageBox.confirm('确认撤回该待审申请？', '撤回申请', {
      confirmButtonText: '撤回', cancelButtonText: '取消', type: 'warning',
    })
  } catch {
    return
  } finally {
    confirmationOpen.value = false
  }
  if (!sameContext(targetTeam, seq)) return
  const key = rowKey('cmd', item.id, targetTeam)
  actions.set(key, 'manual')
  try {
    const r = await cancelApproval(targetTeam, item.id)
    if (!sameContext(targetTeam, seq)) return
    if (r.code !== 0) {
      await refreshConflict(r, targetTeam, seq)
      ElMessage.error(r.message || '撤回失败')
      return
    }
    ElMessage.success('已撤回')
    await load()
  } catch (e) {
    if (!sameContext(targetTeam, seq)) return
    ElMessage.error(toErrorText(e, '撤回失败'))
    await refreshConflict(e, targetTeam, seq)
  } finally {
    actions.delete(key)
  }
}

async function copyCmd(cmd: string) {
  try {
    await navigator.clipboard.writeText(cmd)
    ElMessage.success('命令已复制')
  } catch {
    ElMessage.warning('复制失败，请手动复制')
  }
}

function askAiRisk(item: TeamApproval) {
  if (!router) return
  const prompt = [
    `请帮我评估这条待审批运维命令的风险（仅分析，不要执行）：`,
    `主机：${item.hostName}`,
    `命令：${item.command}`,
    `申请理由：${item.reason || '未填写'}`,
    '请说明：1) 这条命令的具体作用与影响范围；2) 是否存在数据丢失或中断风险；3) 如需批准，建议提前做哪些备份或回滚准备。',
  ].join('\n')
  void router.push(resourceChat({ hostId: item.hostId }, prompt))
}

// ---------------- AI 联动审批 ----------------
function aiReviewBadge(review: ApprovalAiReview): string {
  if (review.actionTaken === 'AUTO_APPROVED') return 'AI 已自动放行'
  if (review.actionTaken === 'ESCALATED_TO_LEADER' || review.actionTaken === 'FAILED') return 'AI 已暂停 · 反馈组长复核'
  if (review.decision === 'APPROVE') return 'AI 评估：建议放行'
  if (review.decision === 'REJECT') return 'AI 评估：建议拒绝'
  return 'AI 评估：需组长人工复核'
}

function aiReviewTone(review: ApprovalAiReview): 'ok' | 'warn' | 'danger' {
  if (review.actionTaken === 'AUTO_APPROVED' || review.decision === 'APPROVE') return 'ok'
  if (review.decision === 'REJECT' || review.actionTaken === 'FAILED') return 'danger'
  return 'warn'
}

async function runAiCommand(item: TeamApproval, autoApprove: boolean) {
  if (teamId.value == null || item.teamId !== teamId.value || !isAdmin.value || reviewing('cmd', item.id)) return
  if (autoApprove && !canReview(item)) return
  const targetTeam = teamId.value
  const seq = loadSeq
  if (autoApprove) {
    try {
      confirmationOpen.value = true
      await ElMessageBox.confirm(
        `AI 将按照当前团队的放行规定评估命令：\n${item.command}\n\n若符合规定且安全，将直接批准并在「${item.hostName}」执行；若发现任何问题或超出规定，将立即暂停并反馈原因。确定继续？`,
        'AI 联动审批放行',
        { confirmButtonText: '开始 AI 审批放行', cancelButtonText: '取消', type: 'info' },
      )
    } catch {
      return
    } finally {
      confirmationOpen.value = false
    }
    if (!sameContext(targetTeam, seq)) return
  }
  const key = rowKey('cmd', item.id, targetTeam)
  actions.set(key, autoApprove ? 'go' : 'eval')
  try {
    const r = await aiReviewCommandApproval(targetTeam, item.id, autoApprove)
    if (!sameContext(targetTeam, seq)) return
    if (r.code !== 0 || !r.data) {
      await refreshConflict(r, targetTeam, seq)
      ElMessage.error(r.message || 'AI 审批评估失败')
      return
    }
    const rev = r.data.review
    if (rev.actionTaken === 'AUTO_APPROVED') {
      ElMessage.success(`AI 已按规定自动放行：${rev.reason}`)
    } else if (rev.actionTaken === 'ESCALATED_TO_LEADER' || rev.actionTaken === 'FAILED') {
      ElMessage.warning(`AI 发现问题已暂停并反馈组长：${rev.reason}`)
    } else {
      ElMessage.success(`AI 评估完成（${aiReviewBadge(rev)}）`)
    }
    await load()
  } catch (e) {
    if (!sameContext(targetTeam, seq)) return
    ElMessage.error(toErrorText(e, 'AI 审批联动失败'))
    await refreshConflict(e, targetTeam, seq)
  } finally {
    actions.delete(key)
  }
}

async function runAiVmQuota(item: VmQuotaRequest, autoApprove: boolean) {
  if (teamId.value == null || item.teamId !== teamId.value || !isAdmin.value || reviewing('vm', item.id)) return
  if (autoApprove && !canReviewVm(item)) return
  const targetTeam = teamId.value
  const seq = loadSeq
  const key = rowKey('vm', item.id, targetTeam)
  actions.set(key, autoApprove ? 'go' : 'eval')
  try {
    const r = await aiReviewVmQuotaRequest(targetTeam, item.id, autoApprove)
    if (!sameContext(targetTeam, seq)) return
    if (r.code !== 0 || !r.data) {
      await refreshConflict(r, targetTeam, seq)
      ElMessage.error(r.message || 'AI 评估虚拟机额度失败')
      return
    }
    const rev = r.data.review
    if (rev.actionTaken === 'AUTO_APPROVED') {
      ElMessage.success(`AI 已按规定自动放行虚拟机额度：${rev.reason}`)
    } else if (rev.actionTaken === 'ESCALATED_TO_LEADER' || rev.actionTaken === 'FAILED') {
      ElMessage.warning(`AI 发现问题已暂停反馈组长：${rev.reason}`)
    } else {
      ElMessage.success(`AI 额度评估完成（${aiReviewBadge(rev)}）`)
    }
    await load()
  } catch (e) {
    if (!sameContext(targetTeam, seq)) return
    ElMessage.error(toErrorText(e, 'AI 额度评估失败'))
    await refreshConflict(e, targetTeam, seq)
  } finally {
    actions.delete(key)
  }
}

async function changeCategory(next: Category, refresh = false) {
  if (confirmationOpen.value || savingPolicy.value || (!refresh && next === category.value)) return
  if (draftDirty.value) {
    const seq = loadSeq
    try {
      confirmationOpen.value = true
      await ElMessageBox.confirm('审批策略有未保存的修改。继续将丢弃这些修改。', '放弃修改？', {
        confirmButtonText: '放弃修改', cancelButtonText: '继续编辑', type: 'warning',
      })
    } catch {
      return
    } finally {
      confirmationOpen.value = false
    }
    if (seq !== loadSeq) return
    draftDirty.value = false
  }
  category.value = next
  if (refresh) await load()
}

function moveCategory(event: KeyboardEvent) {
  const categoryTabs = [...(event.currentTarget as HTMLElement).querySelectorAll<HTMLButtonElement>('[role=tab]')]
  const index = categoryTabs.indexOf(event.target as HTMLButtonElement)
  const offset = event.key === 'ArrowRight' ? 1 : -1
  const target = categoryTabs[(index + offset + categoryTabs.length) % categoryTabs.length]
  target?.click()
  if (!confirmationOpen.value && !savingPolicy.value) target?.focus()
}

async function runAiBatchScan() {
  const policy = aiPolicy.value
  if (teamId.value == null || !policy || !isAdmin.value || aiRunningBatch.value ||
      savingPolicy.value || draftDirty.value || confirmationOpen.value || actions.size) return
  const targetTeam = teamId.value
  const seq = loadSeq
  const scope = policy.autoApproveVmQuota ? '待审命令和虚拟机额度申请' : '待审命令'
  const advisory = policy.actionMode === 'ADVISORY_ONLY'
  const effect = advisory ? '仅生成预审建议，所有申请仍需人工确认。'
    : '符合当前策略的申请会自动批准，命令将直接执行。'
  try {
    confirmationOpen.value = true
    await ElMessageBox.confirm(`将按已保存的策略扫描本团队的${scope}。${effect}`, '手动扫描', {
      confirmButtonText: advisory ? '开始预审' : '扫描并审批', cancelButtonText: '取消',
      type: advisory ? 'info' : 'warning',
    })
  } catch {
    return
  } finally {
    confirmationOpen.value = false
  }
  if (!sameContext(targetTeam, seq) || aiPolicy.value !== policy || draftDirty.value) return
  aiRunningBatch.value = true
  try {
    const r = await runApprovalAiBatch(targetTeam)
    if (!sameContext(targetTeam, seq)) return
    if (r.code !== 0 || !r.data) {
      ElMessage.error(r.message || 'AI 批量审批扫描失败')
      return
    }
    if (r.data.escalated > 0) {
      ElMessage.warning(r.data.summary)
    } else {
      ElMessage.success(r.data.summary)
    }
    await load()
  } catch (e) {
    if (sameContext(targetTeam, seq)) ElMessage.error(toErrorText(e, 'AI 批量审批扫描失败'))
  } finally {
    if (teamId.value === targetTeam) aiRunningBatch.value = false
  }
}

function onAiPolicySaved(saved: ApprovalAiPolicy) {
  if (saved.teamId === teamId.value) aiPolicy.value = saved
}

// ---------------- 展示 helper ----------------
function riskType(risk: TeamApproval['risk']): 'danger' | 'warning' | 'info' {
  return risk === 'HIGH' ? 'danger' : risk === 'MEDIUM' ? 'warning' : 'info'
}
function riskText(risk: TeamApproval['risk']): string {
  return risk === 'HIGH' ? '高危' : risk === 'MEDIUM' ? '中风险' : '低风险'
}
const STATUS_TEXT: Record<TeamApproval['status'], string> = {
  PENDING: '待审批',
  APPROVED: '已批准',
  REJECTED: '已拒绝',
  EXPIRED: '已过期',
  CANCELED: '已撤回',
  EXECUTING: '执行中',
  UNKNOWN: '结果待核实',
}
function statusText(s: TeamApproval['status']): string {
  return STATUS_TEXT[s] || s
}
function statusType(s: TeamApproval['status']): 'success' | 'danger' | 'warning' | 'info' {
  if (s === 'APPROVED') return 'success'
  if (s === 'REJECTED') return 'danger'
  if (s === 'PENDING' || s === 'EXECUTING' || s === 'UNKNOWN') return 'warning'
  return 'info'
}

function fmtTime(iso?: string | null): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  return d.toLocaleString('zh-CN', {
    month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit',
  })
}

function execText(item: TeamApproval): string {
  if (item.status === 'UNKNOWN') return '结果待核实'
  if (item.status !== 'APPROVED') return ''
  if (item.execError?.includes('未发送命令')) return '未发送'
  if (item.exitCode == null) return '结果待核实'
  return item.exitCode === 0 && !item.execError ? '执行成功' : '执行失败'
}

function showRiskReason(item: TeamApproval): boolean {
  const r = (item.riskReason || '').trim()
  if (!r) return false
  return item.risk !== 'LOW' || r.length > 12
}

function riskReasonBrief(item: TeamApproval): string {
  const r = (item.riskReason || '').trim()
  if (!r) return ''
  const cut = r.split(/[。；;]/)[0] || r
  return cut.length > 60 ? `${cut.slice(0, 60)}…` : cut
}

function canReviewVm(item: VmQuotaRequest) {
  return isAdmin.value && item.applicantId !== myId.value && item.status === 'PENDING'
}

function canCancelVm(item: VmQuotaRequest) {
  return item.applicantId === myId.value && item.status === 'PENDING'
}

async function approveVm(item: VmQuotaRequest) {
  if (reviewing('vm', item.id) || teamId.value == null || item.teamId !== teamId.value || !canReviewVm(item)) return
  const targetTeam = teamId.value
  const seq = loadSeq
  let note = ''
  try {
    confirmationOpen.value = true
    const r = await ElMessageBox.prompt(
      `批准后「${item.applicant}」的虚拟机额度将更新为：${item.requestedVms} 台 / ${item.requestedVcpus} 核 / ${formatQuotaMem(item.requestedMemoryMb)} / ${item.requestedDiskGb} GiB`,
      '批准虚拟机额度申请',
      {
        confirmButtonText: '批准并生效',
        cancelButtonText: '暂不批准',
        inputPlaceholder: '审批意见（可选）',
        inputType: 'textarea',
      },
    )
    note = r.value || ''
  } catch {
    return
  } finally {
    confirmationOpen.value = false
  }
  if (!sameContext(targetTeam, seq)) return
  const key = rowKey('vm', item.id, targetTeam)
  actions.set(key, 'manual')
  try {
    const r = await approveVmQuotaRequest(targetTeam, item.id, note)
    if (!sameContext(targetTeam, seq)) return
    if (r.code !== 0) {
      await refreshConflict(r, targetTeam, seq)
      ElMessage.error(r.message || '批准失败')
      return
    }
    ElMessage.success(`已批准 ${item.applicant} 的虚拟机额度申请`)
    await load()
  } catch (e) {
    if (!sameContext(targetTeam, seq)) return
    ElMessage.error(toErrorText(e, '批准失败'))
    await refreshConflict(e, targetTeam, seq)
  } finally {
    actions.delete(key)
  }
}

async function rejectVm(item: VmQuotaRequest) {
  if (reviewing('vm', item.id) || teamId.value == null || item.teamId !== teamId.value || !canReviewVm(item)) return
  const targetTeam = teamId.value
  const seq = loadSeq
  let note = ''
  try {
    confirmationOpen.value = true
    const r = await ElMessageBox.prompt(
      `拒绝「${item.applicant}」的虚拟机额度申请后，额度不会变更：`,
      '拒绝虚拟机额度申请',
      {
        confirmButtonText: '拒绝',
        cancelButtonText: '取消',
        inputPlaceholder: '写一句原因（可留空）',
        inputType: 'textarea',
      },
    )
    note = r.value || ''
  } catch {
    return
  } finally {
    confirmationOpen.value = false
  }
  if (!sameContext(targetTeam, seq)) return
  const key = rowKey('vm', item.id, targetTeam)
  actions.set(key, 'manual')
  try {
    const r = await rejectVmQuotaRequest(targetTeam, item.id, note)
    if (!sameContext(targetTeam, seq)) return
    if (r.code !== 0) {
      await refreshConflict(r, targetTeam, seq)
      ElMessage.error(r.message || '拒绝失败')
      return
    }
    ElMessage.success(`已拒绝 ${item.applicant} 的额度申请`)
    await load()
  } catch (e) {
    if (!sameContext(targetTeam, seq)) return
    ElMessage.error(toErrorText(e, '拒绝失败'))
    await refreshConflict(e, targetTeam, seq)
  } finally {
    actions.delete(key)
  }
}

async function cancelVm(item: VmQuotaRequest) {
  if (reviewing('vm', item.id) || teamId.value == null || item.teamId !== teamId.value || !canCancelVm(item)) return
  const targetTeam = teamId.value
  const seq = loadSeq
  try {
    confirmationOpen.value = true
    await ElMessageBox.confirm('确认撤回这条虚拟机额度申请？', '撤回申请', {
      confirmButtonText: '撤回', cancelButtonText: '取消', type: 'warning',
    })
  } catch {
    return
  } finally {
    confirmationOpen.value = false
  }
  if (!sameContext(targetTeam, seq)) return
  const key = rowKey('vm', item.id, targetTeam)
  actions.set(key, 'manual')
  try {
    const r = await cancelVmQuotaRequest(targetTeam, item.id)
    if (!sameContext(targetTeam, seq)) return
    if (r.code !== 0) {
      await refreshConflict(r, targetTeam, seq)
      ElMessage.error(r.message || '撤回失败')
      return
    }
    ElMessage.success('已撤回')
    await load()
  } catch (e) {
    if (!sameContext(targetTeam, seq)) return
    ElMessage.error(toErrorText(e, '撤回失败'))
    await refreshConflict(e, targetTeam, seq)
  } finally {
    actions.delete(key)
  }
}

watch(activeTeamId, (id) => {
  if (id === teamId.value) return
  if (teamId.value != null) keyword.value = ''
  if (confirmationOpen.value) ElMessageBox.close()
  ++loadSeq
  teamId.value = null
  aiRunningBatch.value = false
  draftDirty.value = false
  savingPolicy.value = false
  approvals.value = []
  vmQuotaRequests.value = []
  aiPolicy.value = null
  aiReviews.value = []
  myVmQuota.value = null
  hosts.value = []
  submitOpen.value = false
  vmQuotaDialogOpen.value = false
  if (id == null) {
    loading.value = false
    error.value = '请选择团队'
    return
  }
  void load()
}, { flush: 'sync' })

onMounted(load)
onBeforeUnmount(() => {
  ++loadSeq
  if (confirmationOpen.value) ElMessageBox.close()
})
</script>

<template>
  <div class="sk-page approval-page">
    <div class="sk-body">
      <ResourceHeading :title="isAdmin ? '审批中心' : isReadonly ? '审批记录' : '我的申请'">
        <template #badge>
          <span class="role-chip">{{ roleLabel }}</span>
          <el-tag v-if="isAdmin && totalPendingCount" size="small" type="warning" effect="plain">
            {{ totalPendingCount }} 条待处理
          </el-tag>
        </template>
        <template #actions>
          <button
            v-if="isAdmin && teamId != null && category !== 'aiAutomation'"
            class="sk-btn"
            :disabled="loading || aiRunningBatch || !aiPolicy"
            @click="runAiBatchScan"
          >
            <RIcon name="scan-search" :size="16"/>{{ aiRunningBatch ? '扫描中…' : 'AI 扫描审批' }}
          </button>
          <button class="sk-btn" :disabled="loading || savingPolicy || aiRunningBatch" @click="changeCategory(category, true)">
            <RIcon name="refresh-cw" :size="15"/>刷新
          </button>
          <button
            v-if="!isReadonly && teamId != null && category === 'vmQuota'"
            class="sk-btn sk-btn-primary"
            @click="vmQuotaDialogOpen = true"
          >
            申请虚拟机额度
          </button>
          <button
            v-else-if="!isReadonly && teamId != null && category !== 'aiAutomation'"
            class="sk-btn sk-btn-primary"
            @click="openSubmit"
          >
            发起申请
          </button>
        </template>
      </ResourceHeading>

      <div class="team-section-tabs" role="tablist" aria-label="审批类型"
        @keydown.left.prevent="moveCategory" @keydown.right.prevent="moveCategory">
        <button type="button" role="tab" :aria-selected="category === 'commands'" :tabindex="category === 'commands' ? 0 : -1"
          @click="changeCategory('commands')">
          高危命令审批<span v-if="pendingCount" class="tab-count">{{ pendingCount }}</span>
        </button>
        <button type="button" role="tab" :aria-selected="category === 'vmQuota'" :tabindex="category === 'vmQuota' ? 0 : -1"
          @click="changeCategory('vmQuota')">
          虚拟机额度审批<span v-if="vmPendingCount" class="tab-count">{{ vmPendingCount }}</span>
        </button>
        <button v-if="isAdmin" type="button" role="tab" :aria-selected="category === 'aiAutomation'"
          :tabindex="category === 'aiAutomation' ? 0 : -1" @click="changeCategory('aiAutomation')">
          AI 自动审批
        </button>
      </div>

      <template v-if="isAdmin && category === 'aiAutomation'">
        <div v-if="loading" class="approval-state" role="status">正在读取审批策略…</div>
        <div v-else-if="error || !aiPolicy || !teamId" class="approval-state approval-state--error" role="alert">
          {{ error || policyError || '请选择团队' }}
          <button class="sk-btn" @click="load">重试</button>
        </div>
        <ApprovalAiAutomationPanel
          v-else
          :key="teamId"
          :team-id="teamId"
          :policy="aiPolicy"
          :reviews="aiReviews"
          :reviews-error="reviewsError"
          :hosts="teamHosts"
          :running-batch="aiRunningBatch"
          :pending-count="pendingCount + (aiPolicy.autoApproveVmQuota ? vmPendingCount : 0)"
          @dirty="draftDirty = $event"
          @saving="savingPolicy = $event"
          @saved="onAiPolicySaved"
          @run-batch="runAiBatchScan"
        />
      </template>

      <!-- 4 列风控汇总 KPI -->
      <div v-if="!error && !loading && category === 'commands'" class="ap-kpi-strip">
        <div class="ap-kpi is-amber">
          <span>待审批队列</span>
          <strong>{{ pendingCount }}</strong>
          <small>需另一名组长复核</small>
        </div>
        <div class="ap-kpi is-danger">
          <span>高危命令申请</span>
          <strong>{{ highRiskCount }}</strong>
          <small>重点关注影响范围</small>
        </div>
        <div class="ap-kpi is-ok">
          <span>已批准执行</span>
          <strong>{{ approvedCount }}</strong>
          <small>已留存完整回显</small>
        </div>
        <div class="ap-kpi">
          <span>已驳回 / 终止</span>
          <strong>{{ closedCount }}</strong>
          <small>未在主机执行</small>
        </div>
      </div>

      <section v-if="category !== 'aiAutomation'" class="sk-card approval-card">
        <div class="sk-card-head">
          <div class="approval-tabs">
            <button
              v-for="t in tabs"
              :key="t.id"
              class="approval-tab"
              :class="{ on: tab === t.id }"
              @click="tab = t.id"
            >
              {{ t.label }}
              <span v-if="t.id === 'pending' && (category === 'commands' ? pendingCount : vmPendingCount)" class="tab-count">
                {{ category === 'commands' ? pendingCount : vmPendingCount }}
              </span>
            </button>
          </div>
          <div class="ap-filters">
            <details v-if="category === 'commands'" class="risk-filter">
              <summary>风险筛选{{ riskFilter === 'ALL' ? '' : ' · ' + ({ HIGH: '高危', MEDIUM: '中风险', LOW: '低风险' }[riskFilter]) }}</summary>
              <div class="ap-risk-pills">
              <button type="button" :class="{ on: riskFilter === 'ALL' }" @click="riskFilter = 'ALL'">全部</button>
              <button type="button" :class="{ on: riskFilter === 'HIGH' }" @click="riskFilter = 'HIGH'">高危</button>
              <button type="button" :class="{ on: riskFilter === 'MEDIUM' }" @click="riskFilter = 'MEDIUM'">中风险</button>
              <button type="button" :class="{ on: riskFilter === 'LOW' }" @click="riskFilter = 'LOW'">低风险</button>
            </div>
            </details>
            <input v-model="keyword" type="search" class="ap-search"
              :placeholder="category === 'commands' ? '搜索申请人、主机或命令…' : '搜索申请人或申请理由…'"
              aria-label="搜索审批" />
          </div>
        </div>

        <div v-if="loading" class="approval-state">正在加载审批…</div>
        <div v-else-if="error" class="approval-state approval-state--error" role="alert">
          {{ error }}
          <el-button size="small" @click="load">重试</el-button>
        </div>
        <template v-else-if="category === 'vmQuota'">
          <div v-if="!filteredVmRequests.length" class="approval-state">
            <div class="empty-icon">✓</div>
            <h3>{{ tab === 'pending' ? '暂无待审批的虚拟机额度申请' : '暂无虚拟机额度记录' }}</h3>
            <p>{{ tab === 'pending' ? '成员可在虚拟机页或此处发起额度申请，管理员批准后立即生效。' : '暂无已处理的虚拟机额度审批记录。' }}</p>
          </div>
          <div v-else class="approval-list">
            <article v-for="item in filteredVmRequests" :key="item.id" class="approval-item">
              <div class="approval-top">
                <span class="mini-avatar">{{ item.applicantInitial }}</span>
                <span class="approval-who">
                  <b>{{ item.applicant }}</b>
                  <small>虚拟机额度申请 · {{ fmtTime(item.createdAt) }}</small>
                </span>
                <el-tag size="small" :type="statusType(item.status)" effect="plain">
                  {{ statusText(item.status) }}
                </el-tag>
              </div>
              <div class="vm-quota-diff">
                <span>台数 <b>{{ item.currentVms }} → {{ item.requestedVms }} 台</b></span>
                <span>vCPU <b>{{ item.currentVcpus }} → {{ item.requestedVcpus }} 核</b></span>
                <span>内存 <b>{{ formatQuotaMem(item.currentMemoryMb) }} → {{ formatQuotaMem(item.requestedMemoryMb) }}</b></span>
                <span>磁盘 <b>{{ item.currentDiskGb }} → {{ item.requestedDiskGb }} GiB</b></span>
              </div>
              <p class="approval-reason">{{ item.reason }}</p>
              <div v-if="item.aiReview" class="ai-feedback-box" :class="`tone-${aiReviewTone(item.aiReview)}`">
                <div class="ai-feedback-head">
                  <b>{{ aiReviewBadge(item.aiReview) }}</b>
                  <span v-if="item.aiReview.matchedRule" class="ai-feedback-rule">{{ item.aiReview.matchedRule }}</span>
                  <span class="ai-feedback-time">{{ fmtTime(item.aiReview.createdAt) }}</span>
                </div>
                <p>{{ item.aiReview.reason }}</p>
                <small v-if="item.aiReview.suggestion">组长建议：{{ item.aiReview.suggestion }}</small>
              </div>
              <div class="approval-foot">
                <span class="approval-flow">
                  <template v-if="item.reviewer">
                    {{ item.reviewer }} · {{ fmtTime(item.reviewedAt) }}
                    <template v-if="item.reviewNote"> · {{ item.reviewNote }}</template>
                  </template>
                  <template v-else>发起 → 等待团队管理员审批 → 额度自动生效</template>
                </span>
                <div v-if="canReviewVm(item)" class="approval-actions">
                  <el-button size="small" class="sk-btn-ai" :disabled="reviewing('vm', item.id)" :loading="actions.get(rowKey('vm', item.id)) === 'eval'" @click="runAiVmQuota(item, false)">AI 评估</el-button>
                  <el-button size="small" class="sk-btn-ai" :disabled="reviewing('vm', item.id)" :loading="actions.get(rowKey('vm', item.id)) === 'go'" @click="runAiVmQuota(item, true)">AI 审批放行</el-button>
                  <el-button size="small" :disabled="reviewing('vm', item.id)" :loading="actions.get(rowKey('vm', item.id)) === 'manual'" @click="rejectVm(item)">拒绝</el-button>
                  <el-button size="small" type="primary" :disabled="reviewing('vm', item.id)" :loading="actions.get(rowKey('vm', item.id)) === 'manual'" @click="approveVm(item)">批准并生效</el-button>
                </div>
                <div v-else-if="canCancelVm(item)" class="approval-actions">
                  <span class="approval-wait">等待管理员审批</span>
                  <el-button size="small" :disabled="reviewing('vm', item.id)" :loading="actions.get(rowKey('vm', item.id)) === 'manual'" @click="cancelVm(item)">撤回</el-button>
                </div>
                <span v-else-if="item.status === 'EXPIRED'" class="approval-wait">已超过有效期</span>
                <span v-else-if="item.status === 'CANCELED'" class="approval-wait">申请人已撤回</span>
              </div>
            </article>
          </div>
        </template>
        <div v-else-if="!filtered.length" class="approval-state">
          <div class="empty-icon">✓</div>
          <h3>{{ tab === 'pending' ? '暂无待审批事项' : '暂无记录' }}</h3>
          <p>
            {{ tab === 'pending'
              ? '新的高危操作申请会显示在这里。'
              : isReadonly
                ? '团队暂无审批记录。'
                : '暂无操作申请' }}
          </p>
        </div>

        <div v-else class="approval-list">
          <article
            v-for="item in filtered"
            :key="item.id"
            class="approval-item"
            :class="'risk-' + (item.risk || 'LOW').toLowerCase()"
          >
            <div class="approval-top">
              <span class="mini-avatar">{{ item.applicantInitial }}</span>
              <span class="approval-who">
                <b>{{ item.applicant }}</b>
                <small>{{ item.hostName }} · {{ fmtTime(item.createdAt) }}</small>
              </span>
              <el-tag size="small" :type="riskType(item.risk)">{{ riskText(item.risk) }}</el-tag>
              <el-tag v-if="item.status !== 'PENDING'" size="small" :type="statusType(item.status)" effect="plain">
                {{ statusText(item.status) }}
              </el-tag>
            </div>

            <div class="approval-command-wrap">
              <div class="approval-command">
                <span class="cmd-host">{{ item.hostName }}</span> $ {{ item.command }}
              </div>
              <div class="cmd-quick-ops">
                <button type="button" class="cmd-mini-btn" @click="copyCmd(item.command)">复制</button>
                <button
                  v-if="isAdmin && item.status === 'PENDING'"
                  type="button"
                  class="cmd-mini-btn is-ai"
                  :disabled="reviewing('cmd', item.id)"
                  @click="runAiCommand(item, false)"
                >
                  {{ actions.get(rowKey('cmd', item.id)) === 'eval' ? 'AI 评估中…' : 'AI 评估' }}
                </button>
                <button v-if="router && item.changeId" type="button" class="cmd-mini-btn" @click="router.push(workTarget('changes',item.changeId))">CHG-{{ item.changeId }}</button>
                <button v-if="router && item.auditId" type="button" class="cmd-mini-btn" @click="router.push({name:'audit',query:{auditId:String(item.auditId)}})">执行审计 #{{ item.auditId }}</button>
                <button v-else-if="router && item.hostId" type="button" class="cmd-mini-btn" @click="router.push({ name: 'audit', query: { hostId: String(item.hostId) } })">主机审计</button>
                <button v-if="router" type="button" class="cmd-mini-btn" @click="askAiRisk(item)">对话深析</button>
              </div>
            </div>

            <div class="approval-context">
              <div class="approval-reason"><strong>申请理由</strong><p>{{ item.reason }}</p></div>
              <p v-if="showRiskReason(item)" class="approval-risk" :title="item.riskReason || ''">
                风险依据：{{ riskReasonBrief(item) }}
              </p>

              <div v-if="item.aiReview" class="ai-feedback-box" :class="`tone-${aiReviewTone(item.aiReview)}`">
                <div class="ai-feedback-head">
                  <b>{{ aiReviewBadge(item.aiReview) }}</b>
                  <span v-if="item.aiReview.matchedRule" class="ai-feedback-rule">{{ item.aiReview.matchedRule }}</span>
                  <span class="ai-feedback-time">{{ fmtTime(item.aiReview.createdAt) }}</span>
                </div>
                <p>{{ item.aiReview.reason }}</p>
                <small v-if="item.aiReview.suggestion">组长建议：{{ item.aiReview.suggestion }}</small>
              </div>

                <div v-if="!item.aiReview && item.applicantId === myId && item.status === 'PENDING'" class="approval-self-note">
                  <strong>我的申请</strong><p>等待另一位团队管理员复核。</p>
                </div>
            </div>

            <div v-if="execText(item)" class="approval-exec" :class="{ bad: execText(item) !== '执行成功' }">
              <b>{{ execText(item) }}</b>
              <span>退出码 {{ item.exitCode ?? '—' }} · {{ fmtTime(item.executedAt) }}</span>
              <span v-if="item.execError" class="exec-err">{{ item.execError }}</span>
              <pre v-if="item.execOutput" class="exec-out">{{ item.execOutput }}</pre>
            </div>

            <div class="approval-foot">
              <span class="approval-flow">
                <template v-if="item.reviewer">
                  {{ item.reviewer }} · {{ fmtTime(item.reviewedAt) }}
                  <template v-if="item.reviewNote"> · {{ item.reviewNote }}</template>
                </template>
                <template v-else>发起 → 等待另一名管理员 → 批准执行 → 写入审计</template>
              </span>
              <div v-if="canReview(item)" class="approval-actions">
                <el-button size="small" class="sk-btn-ai" :disabled="reviewing('cmd', item.id)" :loading="actions.get(rowKey('cmd', item.id)) === 'go'" @click="runAiCommand(item, true)">
                  AI 审批放行
                </el-button>
                <el-button size="small" :disabled="reviewing('cmd', item.id)" :loading="actions.get(rowKey('cmd', item.id)) === 'manual'" @click="reject(item)">拒绝</el-button>
                <el-button size="small" type="primary" :disabled="reviewing('cmd', item.id)" :loading="actions.get(rowKey('cmd', item.id)) === 'manual'" @click="approve(item)">
                  批准并执行
                </el-button>
              </div>
              <div v-else-if="canCancel(item)" class="approval-actions">
                <span class="approval-wait">等待管理员审批</span>
                <el-button size="small" :disabled="reviewing('cmd', item.id)" :loading="actions.get(rowKey('cmd', item.id)) === 'manual'" @click="cancel(item)">撤回</el-button>
              </div>
              <span v-else-if="item.status === 'EXPIRED'" class="approval-wait">已超过有效期，未执行</span>
              <span v-else-if="item.status === 'CANCELED'" class="approval-wait">申请人已撤回</span>
            </div>
          </article>
        </div>
      </section>
    </div>

    <!-- 发起申请 -->
    <el-dialog v-model="submitOpen" title="发起操作申请" width="min(620px, 92vw)" align-center append-to-body>
      <div class="submit-form">
        <p class="sf-hint">{{ fromChange ? '关联 CHG-' + fromChange.id + ' · ' + fromChange.title : '提交后自动创建变更单，保留审批和执行记录。' }}</p>
        <div class="ap-presets">
          <span>常用模板：</span>
          <button v-for="p in CMD_PRESETS" :key="p.label" type="button" class="ap-preset-chip" @click="applyPreset(p)">
            {{ p.label }}
          </button>
        </div>

        <label class="sf-label">目标主机</label>
        <el-select v-model="form.hostId" :disabled="!!fromChange" placeholder="选择团队主机" style="width: 100%">
          <el-option v-for="h in teamHosts" :key="h.id" :label="`${h.name}（${h.host}:${h.port}）`" :value="h.id" />
        </el-select>
        <p v-if="!teamHosts.length" class="sf-hint">
          这个团队还没有共享主机。先到「主机管理」把一台主机设为团队共享。
        </p>

        <label class="sf-label">要执行的命令</label>
        <el-input
          v-model="form.command"
          type="textarea"
          :rows="3"
          spellcheck="false"
          placeholder="例如：systemctl restart nginx"
        />
        <p class="sf-hint">审批人看到的就是这里填的原文，批准后原样执行。</p>

        <label class="sf-label">申请理由</label>
        <el-input
          v-model="form.reason"
          type="textarea"
          :rows="3"
          placeholder="请说明执行该命令的原因，审批人将据此评估风险"
        />
      </div>
      <template #footer>
        <button class="sk-btn" @click="submitOpen = false">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="submitting" @click="doSubmit">
          {{ submitting ? '提交中…' : '提交申请' }}
        </button>
      </template>
    </el-dialog>

    <VmQuotaRequestDialog
      v-model="vmQuotaDialogOpen"
      :team-id="teamId"
      :current-quota="myVmQuota"
      @submitted="load"
    />
  </div>
</template>

<style scoped>
.role-chip { padding: 2px 9px; border-radius: 999px; background: var(--bg-subtle); border: 1px solid var(--accent-border); color: var(--accent); font-size: 12px; font-weight: 500; }

.ap-kpi-strip { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.ap-kpi { display: flex; flex-direction: column; gap: 4px; padding: 14px 16px; border: 1px solid var(--card-border); border-radius: var(--r-md); background: var(--bg-card); box-shadow: var(--shadow-card); }
.ap-kpi span { font-size: 12.5px; color: var(--text-muted); }
.ap-kpi strong { font: 700 24px/1.15 var(--font-mono); color: var(--text); font-variant-numeric: tabular-nums; }
.ap-kpi.is-amber strong { color: var(--warn-text, var(--warn)); }
.ap-kpi.is-danger strong { color: var(--danger); }
.ap-kpi.is-ok strong { color: var(--success); }
.ap-kpi small { font-size: 11.5px; color: var(--text-faint); }

.ai-feedback-box {
  margin-top: 10px;
  padding: 10px 12px;
  border-radius: var(--r-md);
  border: 1px solid var(--border);
  border-left: 3px solid var(--accent);
  background: var(--bg-subtle);
  font-size: var(--fs-xs);
}
.ai-feedback-box.tone-ok {
  border-color: var(--success-border);
  border-left-color: var(--success);
  background: var(--success-soft);
}
.ai-feedback-box.tone-warn {
  border-color: var(--warn-border);
  border-left-color: var(--warn);
  background: var(--warn-soft);
}
.ai-feedback-box.tone-danger {
  border-color: var(--danger-border);
  border-left-color: var(--danger);
  background: var(--danger-soft);
}
.ai-feedback-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 10px;
  margin-bottom: 4px;
}
.ai-feedback-head b { color: var(--text); font-weight: 600; }
.ai-feedback-rule {
  padding: 1px 7px;
  border-radius: 4px;
  background: var(--bg-card);
  border: 1px solid var(--border);
  color: var(--text-muted);
  font-size: 11px;
}
.ai-feedback-time { margin-left: auto; color: var(--text-faint); font-size: 11px; }
.ai-feedback-box p { margin: 0; color: var(--text); line-height: 1.55; }
.ai-feedback-box small { display: block; margin-top: 4px; color: var(--text-muted); line-height: 1.5; }

.vm-quota-diff {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  margin: 10px 0 8px;
  padding: 10px 12px;
  border-radius: var(--r-md);
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  font-size: 13px;
  color: var(--text-muted);
}
.vm-quota-diff b { color: var(--text); font-weight: 600; font-variant-numeric: tabular-nums; }

.approval-card { padding: 0 18px 18px; }
.approval-card .sk-card-head { padding: 14px 0 12px; align-items: center; flex-wrap: wrap; gap: 10px; }
.approval-tabs { display: flex; gap: 4px; }
.approval-tab { display: inline-flex; align-items: center; gap: 5px; padding: 7px 12px; border: 0; border-radius: var(--r-md); background: transparent; color: var(--text-muted); font: inherit; font-size: var(--fs-sm); cursor: pointer; }
.approval-tab:hover { background: var(--bg-subtle); }
.approval-tab.on { background: var(--accent-soft); color: var(--accent); font-weight: 600; }
.tab-count { min-width: 18px; height: 18px; padding: 0 5px; border-radius: 999px; background: var(--badge-bg); color: var(--badge-fg); font-family: var(--font-mono); font-size: 11px; line-height: 18px; text-align: center; }

.ap-filters { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.ap-risk-pills { display: inline-flex; padding: 2px; border: 1px solid var(--border); border-radius: 6px; background: var(--bg-subtle); gap: 2px; }
.ap-risk-pills button { height: 26px; padding: 0 9px; border: 1px solid transparent; border-radius: 4px; background: transparent; color: var(--text-muted); font: inherit; font-size: 12px; cursor: pointer; }
.ap-risk-pills button.on { background: var(--bg-card); border-color: var(--accent-border); color: var(--accent); font-weight: 600; }
.ap-search { width: 210px; height: 30px; padding: 0 10px; border: 1px solid var(--border-strong); border-radius: 6px; background: var(--bg-input); color: var(--text); font: inherit; font-size: 12.5px; }
.ap-search:focus { outline: none; border-color: var(--accent); }

.approval-state { padding: 48px 20px; text-align: center; color: var(--text-muted); }
.approval-state--error { color: var(--danger); }
.empty-icon { width: 44px; height: 44px; margin: 0 auto 10px; border-radius: 50%; background: var(--success-soft); color: var(--success); display: grid; place-items: center; font-size: 19px; }
.approval-state h3 { margin: 0 0 5px; font-size: var(--fs-lg); color: var(--text); }
.approval-state p { margin: 0; font-size: var(--fs-xs); }

.approval-list { display: flex; flex-direction: column; gap: 12px; padding-top: 4px; }
.approval-item {
  padding: 15px 16px;
  border: 1px solid var(--border);
  border-left: 3px solid var(--accent);
  border-radius: var(--r-md);
  background: var(--bg-card);
  transition: border-color 140ms ease, box-shadow 140ms ease;
}
.approval-item:hover { box-shadow: 0 4px 14px rgb(15 23 42 / 0.05); }
.approval-item.risk-high { border-left-color: var(--danger); }
.approval-item.risk-medium { border-left-color: var(--warn); }

.approval-top { display: flex; align-items: center; gap: 8px; }
.mini-avatar { width: 30px; height: 30px; flex: 0 0 30px; border-radius: 50%; background: var(--accent); color: var(--brand-on); display: grid; place-items: center; font-size: 12px; font-weight: 600; }
.approval-who { flex: 1; min-width: 0; }
.approval-who b { display: block; font-size: var(--fs-sm); color: var(--text); }
.approval-who small { display: block; margin-top: 2px; color: var(--text-faint); font-size: var(--fs-2xs); }

.approval-command-wrap { display: grid; grid-template-columns: minmax(0, 1fr); gap: 8px; margin: 12px 0; }
.approval-command {
  flex: 1;
  min-width: 0;
  padding: 10px 12px;
  border-radius: var(--r-md);
  background: var(--term-bg);
  color: var(--term-text);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 1.55;
  overflow-x: auto;
  white-space: pre-wrap;
  word-break: break-all;
}
.cmd-host { color: var(--term-key); }
.cmd-quick-ops { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 12px; }
.cmd-mini-btn {
  min-height: 28px;
  padding: 3px 2px;
  background: transparent;
  color: var(--accent);
  border: 0;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
  overflow-wrap: anywhere;
}
.cmd-mini-btn:hover:not(:disabled) { text-decoration: underline; text-underline-offset: 4px; }
.cmd-mini-btn:disabled { color: var(--text-muted); cursor: not-allowed; }
.cmd-mini-btn.is-ai { font-weight: 600; }

.approval-reason { margin: 0; color: var(--text-muted); font-size: var(--fs-xs); line-height: 1.6; }
.approval-risk { margin: 6px 0 0; color: var(--text-faint); font-size: var(--fs-2xs); line-height: 1.6; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.approval-exec { display: flex; flex-wrap: wrap; align-items: baseline; gap: 6px 12px; margin-top: 10px; padding: 10px 12px; border: 1px solid var(--success-border); border-radius: var(--r-md); background: var(--success-soft); font-size: var(--fs-xs); color: var(--text-muted); }
.approval-exec.bad { border-color: var(--danger-border); background: var(--danger-soft); }
.approval-exec b { color: var(--text); }
.exec-err { flex: 1 1 100%; color: var(--danger); }
.exec-out { flex: 1 1 100%; max-height: 160px; margin: 0; overflow: auto; padding: 8px 10px; border-radius: var(--r-sm); background: var(--bg-inset); font-family: var(--font-mono); font-size: var(--fs-2xs); line-height: 1.55; white-space: pre-wrap; word-break: break-all; }

.approval-foot { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-top: 12px; padding-top: 10px; border-top: 1px solid var(--border); }
.approval-flow { color: var(--text-faint); font-size: var(--fs-2xs); min-width: 0; overflow: hidden; text-overflow: ellipsis; }
.approval-actions { display: flex; align-items: center; gap: 6px; flex: none; }
.approval-wait { color: var(--warn-text, var(--warn)); font-size: var(--fs-2xs); }

.submit-form { display: flex; flex-direction: column; gap: 6px; }
.ap-presets { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; margin-bottom: 6px; padding: 8px 10px; border-radius: 8px; background: var(--bg-subtle); border: 1px solid var(--border); font-size: 12px; color: var(--text-muted); }
.ap-preset-chip { padding: 2px 9px; border: 1px solid var(--border-strong); border-radius: 999px; background: var(--bg-card); color: var(--text); font: inherit; font-size: 12px; cursor: pointer; }
.ap-preset-chip:hover { border-color: var(--accent); color: var(--accent); background: var(--accent-soft); }
.sf-label { margin-top: 8px; font-size: var(--fs-xs); color: var(--text-muted); font-weight: 500; }
.sf-label:first-child { margin-top: 0; }
.sf-hint { margin: 0; color: var(--text-faint); font-size: var(--fs-2xs); line-height: 1.6; }

@media (max-width: 960px) {
  .ap-kpi-strip { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}

.risk-filter { position:relative; }
.risk-filter summary { cursor:pointer; padding:4px 7px; color:var(--text-muted); white-space:nowrap; }
.risk-filter[open] .ap-risk-pills { position:absolute; right:0; top:100%; z-index:5; padding:6px; background:var(--bg-card); box-shadow:var(--shadow-card); border:1px solid var(--border); border-radius:var(--r-sm); min-width:max-content; }
.approval-item { border:1px solid var(--card-border); border-inline-start:4px solid var(--border-strong); background:var(--bg-card); border-radius:var(--r-md); padding:14px; }
.approval-item.risk-high { border-inline-start-color:var(--danger); }
.approval-item.risk-medium { border-inline-start-color:var(--warn); }
.approval-context { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:10px; overflow-wrap:anywhere; }
.approval-context > :only-child { grid-column: 1 / -1; }
.approval-context p { margin: 4px 0 0; }
.approval-context .ai-feedback-box { margin-top: 0; }
.approval-item { overflow-wrap: anywhere; }
.approval-page .approval-list { padding-inline: 0; }
.approval-page .approval-card .sk-card-head { margin: 0; }
.approval-reason,.approval-self-note { border-radius:var(--r-sm); padding:10px; background:var(--bg-subtle); }
.approval-self-note { color:var(--text); background:var(--accent-soft); }
.approval-command { background:var(--term-bg); color:var(--term-text); }
.approval-page .sk-body { display: flex; flex-direction: column; min-width: 0; gap: 16px; }
.approval-page .sk-body > * { flex-shrink: 0; min-width: 0; }
.approval-card .sk-card-head { display: flex; justify-content: space-between; }
.approval-page .team-section-tabs .tab-count { background: var(--accent-soft); color: var(--accent); }
@media (max-width: 700px) {
  .approval-page .team-section-tabs button { font-size: 12px; }
  .approval-card { padding: 0 12px 12px; }
  .ap-search { flex: 1; min-width: 120px; }
  .approval-actions { flex-wrap: wrap; max-width: 100%; }
  .approval-card .approval-actions .el-button { margin-left: 0; }
}
.approval-foot { flex-wrap:wrap; }
.ai-feedback-box { min-width:0; }

@media(max-width:820px){.approval-context{grid-template-columns:minmax(0,1fr)}}

</style>

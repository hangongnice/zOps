<script setup lang="ts">
import RIcon from '@/ridge/RIcon.vue'
import EmptyState from '@/components/EmptyState.vue'
import { toErrorText } from '@/api/http'
import TeamJoinRequestsCard from '@/components/TeamJoinRequestsCard.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { computed, h, onMounted, reactive, ref, watch, onBeforeUnmount } from 'vue'
import { useDraftGuard } from '@/composables/useDraftGuard'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { getMe, type MeInfo } from '@/api/user'
import {
  createTeam,
  getMyTeams,
  getArchivedTeams,
  getDissolutionDependencies,
  listInvitationHistory,
  getTeamDetail,
  getInvitableUsers,
  inviteMember,
  listMyInvitations,
  listTeamInvitations,
  acceptInvitation,
  rejectInvitation,
  cancelInvitation,
  removeMember as removeMemberApi,
  updateMemberRole,
  deleteTeam as deleteTeamApi,
  leaveTeam as leaveTeamApi,
  type Team,
  type TeamDetail,
  type TeamMember,
  type InvitableUser,
  type TeamInvitation,
} from '@/api/team'
import { listApprovals, type TeamApproval } from '@/api/approval'

// ==================== 状态管理 ====================
const router = useRouter()
const me = ref<MeInfo | null>(null)
const loading = ref(false)
const myTeams = ref<Team[]>([])
const archivedTeams = ref<Team[]>([])
const archivedError = ref('')
const currentTeam = ref<TeamDetail | null>(null)
const invitableUsers = ref<InvitableUser[]>([])
const invitations = ref<TeamInvitation[]>([])
const invitationsError = ref('')
const sentInvitations = ref<TeamInvitation[]>([])
const sentInvitationsError = ref('')
const busyInvitationId = ref<number | null>(null)
let teamsSeq = 0
let detailSeq = 0

const myRole = computed(() => {
  const meId = me.value?.id
  const team = currentTeam.value
  if (!meId || !team) return null
  return team.members.find((m) => m.userId === meId)?.role ?? null
})
const canManage = computed(() => myRole.value === 'ADMIN')

const compactScreen = window.matchMedia?.('(max-width: 880px)')
const compact = ref(compactScreen?.matches ?? false)
function syncCompact() { compact.value = compactScreen?.matches ?? false }
onMounted(() => compactScreen?.addEventListener?.('change', syncCompact))
onBeforeUnmount(() => compactScreen?.removeEventListener?.('change', syncCompact))

const memberKeyword = ref('')
const roleFilter = ref<'ALL' | 'ADMIN' | 'OPERATOR' | 'READONLY'>('ALL')
const filteredMembers = computed(() => {
  const list = currentTeam.value?.members || []
  const kw = memberKeyword.value.trim().toLowerCase()
  return list.filter((m) => {
    if (roleFilter.value !== 'ALL' && m.role !== roleFilter.value) return false
    if (!kw) return true
    return (m.username || '').toLowerCase().includes(kw) || (m.nickname || '').toLowerCase().includes(kw)
  })
})

const roleCounts = computed(() => {
  const members = currentTeam.value?.members || []
  return {
    total: members.length,
    admin: members.filter((m) => m.role === 'ADMIN').length,
    operator: members.filter((m) => m.role === 'OPERATOR').length,
    readonly: members.filter((m) => m.role === 'READONLY').length,
  }
})

const { activeTeamId, setActiveTeam } = useActiveTeam()
let initialized = false
const teamError = ref('')
function syncSelection(preferred?: number) {
  const next = myTeams.value.find(t => t.id === (preferred ?? activeTeamId.value)) ?? myTeams.value[0]
  if (next) selectTeam(next)
  else if (!teamError.value) setActiveTeam(null)
  window.dispatchEvent(new Event('zops:teams-changed'))
}
function fmtTime(value?: string | null) {
  if (!value) return '—'
  const d = new Date(value)
  if (Number.isNaN(d.getTime())) return String(value)
  return d.toLocaleString('zh-CN', {
    year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit',
  })
}

// ==================== 创建团队对话框 ====================
const createDialogVisible = ref(false)
const creating = ref(false)
const createForm = reactive({
  name: '',
  description: '',
})
const createFormRef = ref()
const createFormRules = {
  name: [{ required: true, message: '请填写团队名称', trigger: 'blur' }],
}

function openCreateDialog() {
  Object.assign(createForm, { name: '', description: '' })
  createDialogVisible.value = true
}

async function submitCreateTeam() {
  try {
    await createFormRef.value?.validate()
  } catch {
    return
  }
  if (creating.value) return
  creating.value = true
  try {
    const resp = await createTeam(createForm)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success('团队创建成功')
    createDialogVisible.value = false
    const createdId = resp.data?.id
    await loadMyTeams()
    syncSelection(createdId)
  } catch (e) {
    ElMessage.error(toErrorText(e, '创建失败，请检查网络后重试'))
  } finally {
    creating.value = false
  }
}

// ==================== 邀请成员对话框 ====================
const inviteDialogVisible = ref(false)
const inviteUsersLoading = ref(false)
const inviteUsersError = ref('')
const inviting = ref(false)
let inviteUsersRequest = 0
const inviteForm = reactive({
  userId: null as number | null,
  role: 'OPERATOR' as 'ADMIN' | 'OPERATOR' | 'READONLY',
})

function openInviteDialog() {
  if (!currentTeam.value || !canManage.value) return
  Object.assign(inviteForm, { userId: null, role: 'OPERATOR' })
  inviteDialogVisible.value = true
  loadInvitableUsers()
}

async function loadInvitableUsers() {
  const request = ++inviteUsersRequest
  const teamId = currentTeam.value?.id
  inviteUsersLoading.value = true
  inviteUsersError.value = ''
  invitableUsers.value = []
  try {
    const resp = await getInvitableUsers()
    if (request !== inviteUsersRequest || teamId !== currentTeam.value?.id || !inviteDialogVisible.value) return
    if (resp.code !== 0) throw new Error(resp.message || '加载用户列表失败')
    const memberIds = new Set((currentTeam.value?.members || []).map((m) => m.userId))
    invitableUsers.value = (resp.data || []).filter((u) => !memberIds.has(u.id))
  } catch (e) {
    if (request === inviteUsersRequest && teamId === currentTeam.value?.id) inviteUsersError.value = toErrorText(e, '加载用户列表失败')
  } finally {
    if (request === inviteUsersRequest) inviteUsersLoading.value = false
  }
}

async function submitInvite() {
  if (inviting.value || inviteUsersLoading.value || inviteUsersError.value || !canManage.value) return
  if (!inviteForm.userId) {
    ElMessage.warning('请选择要邀请的用户')
    return
  }
  if (!currentTeam.value) return
  inviting.value = true
  try {
    const resp = await inviteMember(currentTeam.value.id, {
      userId: inviteForm.userId,
      role: inviteForm.role,
    })
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success('邀请已发送，等待对方确认')
    inviteDialogVisible.value = false
    if (currentTeam.value) await loadTeamDetail(currentTeam.value.id)
  } catch (e) {
    ElMessage.error(toErrorText(e, '邀请失败'))
  } finally { inviting.value = false }
}

// ==================== 我收到的邀请 ====================
async function loadInvitations() {
  invitationsError.value = ''
  try {
    const resp = await listMyInvitations()
    if (resp.code !== 0) {
      invitationsError.value = resp.message || '邀请加载失败'
      return
    }
    invitations.value = resp.data || []
    const target = router?.currentRoute?.value?.query?.invitation
    if (target) invitations.value.sort((a,b)=>Number(String(b.id)===target)-Number(String(a.id)===target))
  } catch (e) {
    invitationsError.value = toErrorText(e, '邀请加载失败')
  }
}

async function acceptInv(inv: TeamInvitation) {
  if (busyInvitationId.value !== null) return
  busyInvitationId.value = inv.id
  try {
    const resp = await acceptInvitation(inv.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success(`已加入团队「${inv.teamName}」`)
    invitations.value = invitations.value.filter((item) => item.id !== inv.id)
    await loadMyTeams()
    const teamId = resp.data?.teamId
    syncSelection(teamId)
  } catch (e) {
    ElMessage.error(toErrorText(e, '接受邀请失败'))
  } finally {
    busyInvitationId.value = null
  }
}

async function rejectInv(inv: TeamInvitation) {
  if (busyInvitationId.value !== null) return
  busyInvitationId.value = inv.id
  try {
    const resp = await rejectInvitation(inv.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success('已拒绝邀请')
    invitations.value = invitations.value.filter((item) => item.id !== inv.id)
  } catch (e) {
    ElMessage.error(toErrorText(e, '拒绝邀请失败'))
  } finally {
    busyInvitationId.value = null
  }
}

async function loadSentInvitations(teamId: number, seq = detailSeq) {
  sentInvitationsError.value = ''
  try {
    const resp = await listTeamInvitations(teamId)
    if (seq !== detailSeq || currentTeam.value?.id !== teamId) return
    if (resp.code !== 0) {
      sentInvitationsError.value = resp.message || '已发邀请加载失败'
      return
    }
    sentInvitations.value = resp.data || []
  } catch (e) {
    if (seq === detailSeq && currentTeam.value?.id === teamId) {
      sentInvitationsError.value = toErrorText(e, '已发邀请加载失败')
    }
  }
}

async function cancelInv(inv: TeamInvitation) {
  if (busyInvitationId.value !== null) return
  busyInvitationId.value = inv.id
  try {
    const resp = await cancelInvitation(inv.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    sentInvitations.value = sentInvitations.value.filter((item) => item.id !== inv.id)
    ElMessage.success('已撤回邀请')
  } catch (e) {
    ElMessage.error(toErrorText(e, '撤回邀请失败'))
  } finally {
    busyInvitationId.value = null
  }
}

// ==================== 移除成员 ====================
async function confirmDeparture(departingId: number, text: string, title: string, members: TeamMember[]) {
  let successor: number | undefined
  const choices = members.filter(member => member.userId !== departingId && member.role !== 'READONLY')
  await ElMessageBox.confirm(h('div', [
    h('p', text),
    h('label', ['未完成的交接单 ', h('select', {
      'aria-label': '未完成的交接单',
      onChange: (event: Event) => { const value = (event.target as HTMLSelectElement).value; successor = value ? Number(value) : undefined },
    }, [h('option', { value: '' }, '关闭并保留记录'), ...choices.map(member => h('option', { value: member.userId }, '改派给 ' + member.username))])]),
  ]), title, { type: 'warning', confirmButtonText: title, cancelButtonText: '取消' })
  return successor
}
async function removeMember(member: TeamMember) {
  if (!currentTeam.value) return
  if (changing.value) return
  changing.value = true
  try {
    const team = currentTeam.value
    const successor = await confirmDeparture(member.userId, `确定要将 ${member.username} 移出团队吗？`, '移除成员', team.members)
    if (currentTeam.value?.id !== team.id) return
    const resp = await removeMemberApi(team.id, member.userId, successor)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success('已移除成员')
    if (currentTeam.value) await loadTeamDetail(currentTeam.value.id)
  } catch (e: any) {
    if (e === 'cancel' || e === 'close') return
    ElMessage.error(toErrorText(e, '移除失败'))
  } finally { changing.value = false }
}

// ==================== 修改成员角色 ====================
const roleDialogVisible = ref(false)
const roleEditMember = ref<TeamMember | null>(null)
const newRole = ref<'ADMIN' | 'OPERATOR' | 'READONLY'>('OPERATOR')
const roleSuccessorId = ref(0)
const changing = ref(false)
useDraftGuard({
  team: () => createDialogVisible.value && (createForm.name || createForm.description) ? createForm : null,
  invite: () => inviteDialogVisible.value && inviteForm.userId ? inviteForm : null,
  role: () => roleDialogVisible.value && newRole.value !== roleEditMember.value?.role ? newRole.value : null,
})

function openRoleDialog(member: TeamMember) {
  roleEditMember.value = member
  newRole.value = member.role
  roleSuccessorId.value = 0
  roleDialogVisible.value = true
}

async function submitRoleChange() {
  if (!roleEditMember.value || !currentTeam.value) return
  if (changing.value) return
  changing.value = true
  try {
    const resp = await updateMemberRole(
      currentTeam.value.id,
      roleEditMember.value.userId,
      { role: newRole.value, successorId: newRole.value === 'READONLY' ? roleSuccessorId.value || undefined : undefined }
    )
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success('角色修改成功')
    roleDialogVisible.value = false
    if (currentTeam.value) await loadTeamDetail(currentTeam.value.id)
  } catch (e) {
    ElMessage.error(toErrorText(e, '修改失败'))
  } finally { changing.value = false }
}

// ==================== 解散团队 ====================
async function deleteTeam(team: Team) {
  if (changing.value) return
  changing.value = true
  try {
    const check = await getDissolutionDependencies(team.id)
    if (check.code !== 0) {
      ElMessage.error(check.message || '读取团队依赖失败')
      return
    }
    const { hosts, unfinishedApprovals, hostItems = [], approvalItems = [] } = check.data
    if (hosts || unfinishedApprovals) {
      const hostNames = hostItems.map((item) => `${item.name}（#${item.id}）`).join('、')
      const approvalNames = approvalItems.map((item) => `#${item.id} ${item.hostName}（${historyStatus(item.status)}）`).join('、')
      await ElMessageBox.alert(
        `共享主机 ${hosts} 台，未结申请 ${unfinishedApprovals} 条。\n${hostNames ? `主机：${hostNames}\n` : ''}${approvalNames ? `申请：${approvalNames}\n` : ''}请先迁移主机并处理申请。`,
        '暂不能解散', { type: 'warning' },
      )
      return
    }
    await ElMessageBox.confirm(
      `团队「${team.name}」有共享主机 0 台、未结申请 0 条。解散后成员将失去团队资源访问权限。`,
      '解散团队',
      { type: 'warning', confirmButtonText: '确认解散', cancelButtonText: '取消' }
    )
    if (currentTeam.value?.id !== team.id) return
    const resp = await deleteTeamApi(team.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success('团队已解散')
    if (currentTeam.value?.id === team.id) currentTeam.value = null
    await loadMyTeams()
    syncSelection()
    await loadArchivedTeams()
  } catch (e: any) {
    if (e === 'cancel' || e === 'close') return
    ElMessage.error(toErrorText(e, '解散失败'))
  } finally { changing.value = false }
}

const historyOpen = ref(false)
const historyTeam = ref<Team | null>(null)
const historyApprovals = ref<TeamApproval[]>([])
const historyInvitations = ref<TeamInvitation[]>([])
const historyError = ref('')
let historySeq = 0

async function loadArchivedTeams() {
  archivedError.value = ''
  try {
    const resp = await getArchivedTeams()
    if (resp.code !== 0) { archivedError.value = resp.message || '解散团队加载失败'; return }
    archivedTeams.value = resp.data || []
  } catch (e) { archivedError.value = toErrorText(e, '解散团队加载失败') }
}

async function openHistory(team: Team) {
  const seq = ++historySeq
  historyTeam.value = team
  historyApprovals.value = []
  historyInvitations.value = []
  historyError.value = ''
  historyOpen.value = true
  try {
    const [approval, invitations] = await Promise.all([
      listApprovals(team.id),
      team.myRole === 'ADMIN' ? listInvitationHistory(team.id) : Promise.resolve(null),
    ])
    if (seq !== historySeq || historyTeam.value?.id !== team.id) return
    if (approval.code !== 0 || (invitations && invitations.code !== 0)) {
      historyError.value = approval.message || invitations?.message || '历史记录加载失败'
      return
    }
    historyApprovals.value = approval.data || []
    historyInvitations.value = invitations?.data || []
  } catch (e) {
    if (seq === historySeq) historyError.value = toErrorText(e, '历史记录加载失败')
  }
}

async function leaveCurrentTeam() {
  if (!currentTeam.value) return
  const team = currentTeam.value
  if (changing.value) return
  changing.value = true
  try {
    if (!me.value) return
    const successor = await confirmDeparture(me.value.id, `确定要退出团队「${team.name}」吗？`, '退出团队', team.members)
    if (currentTeam.value?.id !== team.id) return
    const resp = await leaveTeamApi(team.id, successor)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success('已退出团队')
    if (currentTeam.value?.id === team.id) currentTeam.value = null
    await loadMyTeams()
    syncSelection()
  } catch (e: any) {
    if (e === 'cancel' || e === 'close') return
    ElMessage.error(toErrorText(e, '退出失败'))
  } finally { changing.value = false }
}

// ==================== 数据加载 ====================
async function loadMe() {
  try {
    const resp = await getMe()
    me.value = resp.data
  } catch (e) {
    ElMessage.error(toErrorText(e, '加载用户信息失败'))
  }
}

async function loadMyTeams() {
  teamError.value = ''
  const seq = ++teamsSeq
  loading.value = true
  try {
    const resp = await getMyTeams()
    if (seq !== teamsSeq) return
    if (resp.code !== 0) {
      teamError.value = resp.message || '加载团队列表失败'
      return
    }
    myTeams.value = resp.data || []
    if (currentTeam.value && !myTeams.value.some((t) => t.id === currentTeam.value!.id)) {
      currentTeam.value = null
    }
  } catch (e) {
    if (seq === teamsSeq) teamError.value = toErrorText(e, '加载团队列表失败')
  } finally {
    if (seq === teamsSeq) loading.value = false
  }
}

async function loadTeamDetail(teamId: number) {
  teamError.value = ''
  const seq = ++detailSeq
  loading.value = true
  try {
    const resp = await getTeamDetail(teamId)
    if (seq !== detailSeq || teamId !== activeTeamId.value) return
    if (resp.code !== 0) {
      teamError.value = resp.message || '加载团队详情失败'
      return
    }
    currentTeam.value = resp.data
    sentInvitations.value = []
    sentInvitationsError.value = ''
    if (canManage.value) await loadSentInvitations(teamId, seq)
  } catch (e) {
    if (seq === detailSeq) teamError.value = toErrorText(e, '加载团队详情失败')
  } finally {
    if (seq === detailSeq) loading.value = false
  }
}

function selectTeam(team: Team) {
  if (team.id !== activeTeamId.value) {
    setActiveTeam(team.id)
    return
  }
  resetSelection()
  void loadTeamDetail(team.id)
}

function resetSelection() {
  ++detailSeq
  ++inviteUsersRequest
  inviteDialogVisible.value = false
  roleDialogVisible.value = false
  roleEditMember.value = null
  invitableUsers.value = []
  loading.value = false
  currentTeam.value = null
  sentInvitations.value = []
  sentInvitationsError.value = ''
  memberKeyword.value = ''
  roleFilter.value = 'ALL'
}

watch(activeTeamId, id => {
  if (!initialized) return
  const team = myTeams.value.find(item => item.id === id)
  if (team) selectTeam(team)
  else resetSelection()
}, { flush: 'sync' })

async function initialize() {
  await Promise.all([loadMe(), loadInvitations(), loadMyTeams(), loadArchivedTeams()])
  initialized = true
  const team = myTeams.value.find(t => t.id === activeTeamId.value) ?? myTeams.value[0]
  if (team) selectTeam(team)
}
onMounted(initialize)

function getRoleType(role: string): 'danger' | 'primary' | 'info' {
  if (role === 'ADMIN') return 'primary'
  if (role === 'OPERATOR') return 'info'
  return 'info'
}

function getRoleText(role: string): string {
  if (role === 'ADMIN') return '组长'
  if (role === 'OPERATOR') return '组员'
  return '只读'
}
function historyStatus(status: string): string {
  return ({ PENDING: '待处理', ACCEPTED: '已接受', REJECTED: '已拒绝', CANCELED: '已撤回',
    APPROVED: '已批准', EXPIRED: '已过期', EXECUTING: '执行中', UNKNOWN: '结果待核实' } as Record<string, string>)[status] || status
}
</script>

<template>
  <div class="sk-page team-manage-view">
    <div class="sk-body">
      <ResourceHeading title="团队管理">
        <template #badge>
          <span class="tm-count-pill">{{ currentTeam?.name || '我的团队' }}</span>
          <span v-if="invitations.length" class="tm-invite-pill">{{ invitations.length }} 条待处理邀请</span>
        </template>
        <template #meta>{{ canManage ? '邀请成员、调整分工并审核入组申请' : '查看本组成员与分工，管理收到的邀请' }}</template>
        <template #actions>
          <button v-if="currentTeam" type="button" class="sk-btn" @click="router.push({name:'team-overview'})">团队总览</button>
          <el-button v-if="!me?.teamSelectionRequired" size="small" @click="openCreateDialog">创建团队</el-button>
          <el-button v-if="canManage" size="small" type="primary" @click="openInviteDialog">邀请成员</el-button>
        </template>
      </ResourceHeading>

      <!-- 收到的团队邀请 -->
      <section v-if="invitations.length || invitationsError" class="sk-card tm-notice-card">
        <div class="sk-card-head">
          <h2 class="sk-card-title">收到的团队邀请</h2>
          <span class="head-sub">{{ invitations.length }} 条待确认</span>
        </div>
        <div class="team-card-body">
          <div v-if="invitationsError" class="invite-row">
            <span class="invite-main">邀请加载失败：{{ invitationsError }}</span>
            <el-button size="small" @click="loadInvitations">重试</el-button>
          </div>
          <div v-for="inv in invitations" :key="inv.id" class="invite-row">
            <strong v-if="router?.currentRoute?.value?.query?.invitation===String(inv.id)">来自消息中心</strong>
            <span class="mini-avatar">{{ inv.teamName.slice(0, 1) }}</span>
            <span class="invite-main"><b>{{ inv.teamName }}</b><span>{{ inv.inviterName }} 发出邀请 · {{ getRoleText(inv.role) }}</span></span>
            <el-button size="small" type="primary" :disabled="busyInvitationId !== null" @click="acceptInv(inv)">接受</el-button>
            <el-button size="small" :disabled="busyInvitationId !== null" @click="rejectInv(inv)">拒绝</el-button>
          </div>
        </div>
      </section>

      <div v-if="loading" class="sk-card team-empty">正在加载团队…</div>
      <div v-else-if="teamError" class="sk-card team-empty" role="alert">{{ teamError }} <button class="sk-btn" @click="initialize">重试</button></div>
      <div v-else-if="!currentTeam" class="sk-card team-empty">
        <EmptyState icon="users-round" title="尚未加入任何团队"
          :sub="me?.teamSelectionRequired ? '入组申请需要组长审核通过。' : '创建团队后即可邀请成员、共享主机并发起审批。'">
          <button v-if="!me?.teamSelectionRequired" type="button" class="sk-btn sk-btn-primary" @click="openCreateDialog"><RIcon name="plus" :size="16"/>创建第一个团队</button>
        </EmptyState>
      </div>

      <template v-else>
        <!-- 成员清单卡片 -->
        <section class="sk-card">
          <div class="sk-card-head">
            <h2 class="sk-card-title">团队成员</h2>
            <div class="tm-segments" role="group" aria-label="按角色筛选">
              <button type="button" :aria-pressed="roleFilter === 'ALL'" @click="roleFilter = 'ALL'">全部 <b>{{ roleCounts.total }}</b></button>
              <button type="button" :aria-pressed="roleFilter === 'ADMIN'" @click="roleFilter = 'ADMIN'">组长 <b>{{ roleCounts.admin }}</b></button>
              <button type="button" :aria-pressed="roleFilter === 'OPERATOR'" @click="roleFilter = 'OPERATOR'">组员 <b>{{ roleCounts.operator }}</b></button>
              <button type="button" :aria-pressed="roleFilter === 'READONLY'" @click="roleFilter = 'READONLY'">只读 <b>{{ roleCounts.readonly }}</b></button>
            </div>
            <div class="filter-row">
              <el-input
                v-model="memberKeyword"
                size="small"
                clearable
                placeholder="搜索成员用户名或昵称"
                style="width: 210px"
              />
            </div>
          </div>
          <div class="team-card-body is-flush">
            <el-table class="member-table table-fill" :fit="false" :data="filteredMembers">
              <el-table-column label="成员" :min-width="compact ? 126 : 205">
                <template #default="{ row }">
                  <span class="member-cell">
                    <span v-if="!compact" class="mini-avatar">{{ (row.nickname || row.username || '?').slice(0, 1) }}</span>
                    <span class="member-name">{{ row.nickname || row.username }}</span>
                    <span v-if="compact" class="member-sub">{{ getRoleText(row.role) }}</span>
                    <span v-if="row.nickname && row.username !== row.nickname" class="member-sub">{{ row.username }}</span>
                  </span>
                  <small v-if="compact" class="member-date">{{ fmtTime(row.joinedAt) }}</small>
                </template>
              </el-table-column>
              <el-table-column v-if="!compact" label="角色"  width="100">
                <template #default="{ row }">
                  <el-tag :type="getRoleType(row.role)" size="small">{{ getRoleText(row.role) }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column v-if="!compact" label="加入时间" width="164">
                <template #default="{ row }"><span class="mono">{{ fmtTime(row.joinedAt) }}</span></template>
              </el-table-column>
              <el-table-column v-if="canManage || !compact" label="操作" :width="compact ? 130 : 156">
                <template #default="{ row }">
                  <el-button
                    v-if="canManage && row.userId !== currentTeam.ownerId"
                    type="primary"
                    size="small"
                    link
                    @click="openRoleDialog(row)"
                  >修改角色</el-button>
                  <el-button
                    v-if="canManage && row.userId !== currentTeam.ownerId"
                    type="danger"
                    size="small"
                    link
                    :disabled="changing" @click="removeMember(row)"
                  >移除</el-button>
                  <span v-if="row.userId === currentTeam.ownerId" class="owner-hint">创建人</span>
                </template>
              </el-table-column>
            </el-table>
          </div>
        </section>

        <TeamJoinRequestsCard :key="currentTeam.id" v-if="canManage" :team-id="currentTeam.id" @reviewed="loadTeamDetail(currentTeam.id)" />

        <section v-if="canManage && (sentInvitations.length || sentInvitationsError)" class="sk-card">
          <div class="sk-card-head">
            <h2 class="sk-card-title">已发邀请</h2>
            <span class="head-sub">等待对方确认</span>
          </div>
          <div class="team-card-body">
            <div v-if="sentInvitationsError" class="invite-row">
              <span class="invite-main">已发邀请加载失败：{{ sentInvitationsError }}</span>
              <el-button size="small" @click="loadSentInvitations(currentTeam.id)">重试</el-button>
            </div>
            <div v-for="inv in sentInvitations" :key="inv.id" class="invite-row">
              <span class="mini-avatar is-soft">{{ inv.inviteeName.slice(0, 1) }}</span>
              <span class="invite-main"><b>{{ inv.inviteeName }}</b><span>受邀角色：{{ getRoleText(inv.role) }}</span></span>
              <el-button size="small" :disabled="busyInvitationId !== null" @click="cancelInv(inv)">撤回</el-button>
            </div>
          </div>
        </section>

        <!-- 等高双栏：团队档案 + 角色与职责 -->
        <div class="team-bottom-grid">
          <section class="sk-card">
            <div class="sk-card-head">
              <h2 class="sk-card-title">团队档案</h2>
              <span class="head-sub">我的角色：{{ myRole ? getRoleText(myRole) : '—' }}</span>
            </div>
            <div class="team-card-body">
              <div class="info-row"><span class="info-label">团队名称</span><b>{{ currentTeam.name }}</b></div>
              <div class="info-row"><span class="info-label">团队描述</span><span>{{ currentTeam.description || '暂无描述' }}</span></div>
              <div class="info-row"><span class="info-label">创建时间</span><span class="mono">{{ fmtTime(currentTeam.createdAt) }}</span></div>
              <div class="info-row"><span class="info-label">成员数量</span><span>{{ currentTeam.members.length }} 人</span></div>
              <div class="info-actions">
                <button v-if="canManage" class="sk-btn" @click="router.push({name:'model-settings',query:{tab:'model'}})">联网检索权限</button>
                <el-button
                  v-if="currentTeam.ownerId === me?.id"
                  type="danger"
                  size="small"
                  :disabled="changing" @click="deleteTeam(currentTeam)"
                >解散团队</el-button>
                <el-button v-else type="warning" size="small" :disabled="changing" @click="leaveCurrentTeam">退出团队</el-button>
              </div>
            </div>
          </section>
          <section class="sk-card">
            <div class="sk-card-head">
              <h2 class="sk-card-title">角色与职责</h2>
              <span class="head-sub"></span>
            </div>
            <div class="team-card-body">
              <div class="role-box is-admin">
                <div class="rb-head"><b>组长</b></div>
                <p>管理团队成员与共享资源，审批高危操作与入组申请，维护团队知识库与联网检索权限。</p>
              </div>
              <div class="role-box is-op">
                <div class="rb-head"><b>组员</b></div>
                <p>执行日常 AI 诊断、只读排查与常规维护，高危操作需提交给组长复核。</p>
              </div>
              <div class="role-box">
                <div class="rb-head"><b>只读</b></div>
                <p>查看共享主机状态、巡检报告与审计记录，无法发起写变更或执行终端写操作。</p>
              </div>
            </div>
          </section>
        </div>
      </template>

      <section v-if="archivedTeams.length || archivedError" class="sk-card">
        <div class="sk-card-head">
          <h2 class="sk-card-title">已解散团队归档</h2>
          <span class="head-sub">{{ archivedTeams.length }} 个历史记录</span>
        </div>
        <div class="team-card-body">
          <div v-if="archivedError" class="invite-row">
            <span class="invite-main">{{ archivedError }}</span>
            <el-button size="small" @click="loadArchivedTeams">重试</el-button>
          </div>
          <div v-for="team in archivedTeams" :key="team.id" class="invite-row">
            <span class="mini-avatar is-muted">{{ team.name.slice(0, 1) }}</span>
            <span class="invite-main"><b>{{ team.name }}</b><span>只读留存审批与邀请历史</span></span>
            <el-button size="small" @click="openHistory(team)">查看历史</el-button>
          </div>
        </div>
      </section>
    </div>

    <el-dialog v-model="historyOpen" :title="`${historyTeam?.name || ''} · 历史记录`" width="min(760px, 92vw)" align-center append-to-body>
      <div v-if="historyError" role="alert">{{ historyError }} <el-button v-if="historyTeam" size="small" @click="openHistory(historyTeam)">重试</el-button></div>
      <template v-else>
        <h3 class="hist-title">审批记录</h3>
        <div v-if="!historyApprovals.length" class="hist-empty">暂无记录</div>
        <div v-for="item in historyApprovals" :key="item.id" class="invite-row">
          <span class="invite-main"><b>{{ item.hostName }} · {{ item.applicant }} · {{ historyStatus(item.status) }}</b><span>{{ item.command }}<template v-if="item.execError"> · {{ item.execError }}</template></span></span>
        </div>
        <template v-if="historyTeam?.myRole === 'ADMIN'">
          <h3 class="hist-title">邀请记录</h3>
          <div v-if="!historyInvitations.length" class="hist-empty">暂无记录</div>
          <div v-for="item in historyInvitations" :key="item.id" class="invite-row">
            <span class="invite-main"><b>{{ item.inviteeName }} · {{ historyStatus(item.status) }}</b><span>{{ getRoleText(item.role) }} · {{ fmtTime(item.createdAt) }}</span></span>
          </div>
        </template>
      </template>
    </el-dialog>

    <el-dialog v-model="createDialogVisible" title="创建团队" width="500px" :close-on-click-modal="false" align-center append-to-body>
      <el-form ref="createFormRef" :model="createForm" :rules="createFormRules" label-width="100px">
        <el-form-item label="团队名称" prop="name">
          <el-input v-model="createForm.name" placeholder="请输入团队名称" maxlength="64" show-word-limit />
        </el-form-item>
        <el-form-item label="团队描述">
          <el-input v-model="createForm.description" type="textarea" :rows="3" placeholder="请输入团队描述（选填）" maxlength="255" show-word-limit />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" :disabled="creating" @click="submitCreateTeam">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="inviteDialogVisible" title="邀请成员" width="500px" :close-on-click-modal="false" align-center append-to-body>
      <p v-if="inviteUsersError" class="invite-users-error" role="alert">{{ inviteUsersError }} <button type="button" class="sk-btn sk-btn-quiet" @click="loadInvitableUsers">重试</button></p>
      <div v-else-if="!inviteUsersLoading && !invitableUsers.length" class="invite-empty" role="status">
        <strong>暂无可邀请账号</strong>
        <p>新成员须先完成账号注册，再接受入组邀请。</p>
        <button v-if="me?.admin" type="button" class="sk-btn" @click="router.push({ name: 'users' })">管理账号与注册邀请码</button>
        <p v-else>请联系平台管理员创建账号或提供注册邀请码。</p>
      </div>
      <el-form :model="inviteForm" label-width="100px">
        <el-form-item label="选择用户" required>
          <el-select v-model="inviteForm.userId" placeholder="请选择要邀请的用户" :loading="inviteUsersLoading" :disabled="inviteUsersLoading || !!inviteUsersError" style="width: 100%">
            <el-option v-for="u in invitableUsers" :key="u.id" :label="u.nickname ? `${u.nickname}（${u.username}）` : u.username" :value="u.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="分配角色" required>
          <el-radio-group v-model="inviteForm.role">
            <el-radio value="ADMIN">组长（管理本组成员）</el-radio>
            <el-radio value="OPERATOR">组员（使用本组主机）</el-radio>
            <el-radio value="READONLY">只读（只能查看）</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="inviteDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="inviting" :disabled="inviteUsersLoading || !!inviteUsersError || !inviteForm.userId" @click="submitInvite">邀请</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="roleDialogVisible" title="修改成员角色" width="400px" :close-on-click-modal="false" align-center append-to-body>
      <el-form label-width="80px">
        <el-form-item label="新角色">
          <el-radio-group v-model="newRole">
            <el-radio value="ADMIN">组长</el-radio>
            <el-radio value="OPERATOR">组员</el-radio>
            <el-radio value="READONLY">只读</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="newRole === 'READONLY'" label="未结交接" for="role-handoff-successor">
          <el-select id="role-handoff-successor" v-model="roleSuccessorId">
            <el-option :value="0" label="关闭并保留记录" />
            <el-option v-for="member in currentTeam?.members.filter(m => m.userId !== roleEditMember?.userId && m.role !== 'READONLY')"
              :key="member.userId" :value="member.userId" :label="'改派给 ' + member.username" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="roleDialogVisible = false">取消</el-button>
        <el-button type="primary" :disabled="changing" @click="submitRoleChange">确认</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.tm-count-pill { padding: 2px 9px; border-radius: 999px; background: var(--bg-subtle); border: 1px solid var(--accent-border); color: var(--accent); font-size: 12px; font-weight: 500; }
.tm-invite-pill { padding: 2px 9px; border-radius: 999px; background: var(--warn-soft); border: 1px solid var(--warn-border); color: var(--warn-text, var(--warn)); font-size: 12px; font-weight: 600; }

.tm-notice-card { border-color: var(--accent-border); background: color-mix(in srgb, var(--accent-soft) 22%, var(--bg-card)); }

.tm-segments{display:flex;align-items:center;flex-wrap:wrap;gap:3px;background:var(--bg-subtle);border-radius:10px;padding:3px}
.tm-segments button{background:none;border:0;color:var(--text-muted);border-radius:8px;padding:6px 12px;cursor:pointer;font:inherit;font-size:13px}
.tm-segments b{font-variant-numeric:tabular-nums;margin-left:4px}
.tm-segments button:hover{color:var(--accent)}
.tm-segments button[aria-pressed=true]{background:var(--bg-card);color:var(--accent);box-shadow:var(--shadow-card)}
.team-manage-view .sk-card-head{flex-wrap:wrap;gap:12px}
.filter-row{margin-left:auto}
.tm-count-pill,.info-row{overflow-wrap:anywhere}
.head-sub { font-size: 12px; color: var(--text-faint); }
.team-card-body { padding: 14px 20px 18px; display: flex; flex-direction: column; gap: 10px; }
.team-card-body.is-flush { padding: 0; }
/* 让成员列吸收剩余宽度，保持角色、日期与操作列的设定宽度。 */
.member-table :deep(col:first-child) { width: auto; }
.filter-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }

.team-empty { padding: 48px 24px; text-align: center; display: flex; flex-direction: column; align-items: center; gap: 8px; }
.tm-empty-ico { width: 52px; height: 52px; border-radius: 14px; background: var(--accent-soft); border: 1px solid var(--accent-border); color: var(--accent); display: grid; place-items: center; }
.team-empty h2 { margin: 4px 0 0; font-size: 17px; color: var(--text); }
.team-empty p { margin: 0 0 12px; font-size: 13px; color: var(--text-muted); }

.invite-empty { margin-bottom:16px; padding:14px; border:1px solid var(--border); border-radius:6px; background:var(--bg-subtle); }
.invite-empty p { margin:8px 0; color:var(--text-muted); font-size:13px; }
.invite-users-error { color:var(--danger); }
.invite-row { display: flex; align-items: center; gap: 12px; padding: 10px 0; border-top: 1px solid var(--border); }
.invite-row:first-child { border-top: 0; padding-top: 0; }
.invite-main { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.invite-main b { font-size: 13.5px; color: var(--text); }
.invite-main span { font-size: 12px; color: var(--text-muted); overflow-wrap: anywhere; }

.mini-avatar { width: 28px; height: 28px; flex: 0 0 28px; border-radius: 50%; background: var(--accent); color: var(--brand-on); display: grid; place-items: center; font-size: 12px; font-weight: 600; }
.mini-avatar.is-soft { background: var(--accent-soft); color: var(--accent); }
.mini-avatar.is-muted { background: var(--bg-subtle); color: var(--text-muted); border: 1px solid var(--border); }

.member-cell { display: inline-flex; align-items: center; gap: 8px; }
.member-name { font-weight: 500; color: var(--text); }
.member-sub { font-size: 12px; color: var(--text-faint); font-family: var(--font-mono); }
.owner-hint { padding: 1px 8px; border-radius: 999px; background: var(--bg-subtle); border: 1px solid var(--border); font-size: 11.5px; color: var(--text-muted); }
.mono { font-family: var(--font-mono); font-size: 12.5px; }

.team-bottom-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.info-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 9px 0; border-bottom: 1px solid var(--border); font-size: 13px; }
.info-row:last-of-type { border-bottom: 0; }
.info-label { color: var(--text-muted); }
.info-actions { display: flex; justify-content: flex-end; padding-top: 10px; border-top: 1px solid var(--border); }

.role-box { padding: 12px 14px; border: 1px solid var(--border); border-radius: 8px; background: var(--bg-subtle); }
.role-box.is-admin { border-color: var(--danger-border); }
.role-box.is-op { border-color: var(--accent-border); }
.rb-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 4px; }
.rb-head b { font-size: 13.5px; color: var(--text); }
.rb-head span { font-family: var(--font-mono); font-size: 11px; color: var(--text-faint); }
.role-box p { margin: 0; font-size: 12.5px; color: var(--text-muted); line-height: 1.55; }

.hist-title { margin: 12px 0 8px; font-size: 14px; font-weight: 600; color: var(--text); }
.hist-title:first-child { margin-top: 0; }
.hist-empty { padding: 10px 0; font-size: 12.5px; color: var(--text-faint); }

@media (max-width: 960px) {

  .team-bottom-grid { grid-template-columns: 1fr; }
}
.member-date{display:block;color:var(--text-muted);font-size:11px}
@media(max-width:880px){.member-cell{display:flex;flex-wrap:wrap;gap:4px;white-space:normal;overflow-wrap:anywhere}.member-cell .member-sub{font-size:11px}}
</style>

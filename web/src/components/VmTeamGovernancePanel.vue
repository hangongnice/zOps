<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  approveVmQuotaRequest,
  assignVmOwner,
  cancelVmQuotaRequest,
  clearAdminVmQuota,
  formatQuotaMem,
  rejectVmQuotaRequest,
  setMemberVmQuota,
  type VmAllocationItem,
  type VmGovernanceOverview,
  type VmMemberQuota,
  type VmQuotaRequest,
} from '@/api/vmQuota'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'

const props = defineProps<{
  teamId: EntityId
  overview: VmGovernanceOverview | null
  requests: VmQuotaRequest[]
  loading: boolean
  error: string
}>()
const emit = defineEmits<{ refresh: []; requestQuota: [] }>()

const isAdmin = computed(() => props.overview?.myRole === 'ADMIN')
const isReadonly = computed(() => props.overview?.myRole === 'READONLY')
const myUserId = computed(() => props.overview?.myUserId ?? null)
const assignableMembers = computed(() =>
  (props.overview?.members ?? []).filter((m) => m.role === 'ADMIN' || m.role === 'OPERATOR'),
)

const reqFilter = ref<'pending' | 'processed'>('pending')
const pendingRequests = computed(() => props.requests.filter((r) => r.status === 'PENDING'))
const visibleRequests = computed(() =>
  reqFilter.value === 'pending'
    ? props.requests.filter((r) => r.status === 'PENDING')
    : props.requests.filter((r) => r.status !== 'PENDING'),
)

// ---- 配置成员额度弹窗 ----
const quotaOpen = ref(false)
const quotaSaving = ref(false)
const quotaTarget = ref<VmMemberQuota | null>(null)
const quotaForm = ref({ maxVms: 2, maxVcpus: 4, maxMemoryGiB: 4, maxDiskGb: 60 })

function openQuotaEdit(m: VmMemberQuota) {
  quotaTarget.value = m
  quotaForm.value = {
    maxVms: m.quotaConfigured ? m.maxVms : Math.max(2, m.usedVms),
    maxVcpus: m.quotaConfigured ? m.maxVcpus : Math.max(4, m.usedVcpus),
    maxMemoryGiB: m.quotaConfigured
      ? Number((m.maxMemoryMb / 1024).toFixed(1))
      : Math.max(4, Math.ceil(m.usedMemoryMb / 1024)),
    maxDiskGb: m.quotaConfigured ? m.maxDiskGb : Math.max(60, m.usedDiskGb),
  }
  quotaOpen.value = true
}

async function saveQuota() {
  if (!quotaTarget.value || quotaSaving.value) return
  quotaSaving.value = true
  try {
    const r = await setMemberVmQuota(props.teamId, quotaTarget.value.userId, {
      maxVms: quotaForm.value.maxVms,
      maxVcpus: quotaForm.value.maxVcpus,
      maxMemoryMb: Math.round(quotaForm.value.maxMemoryGiB * 1024),
      maxDiskGb: quotaForm.value.maxDiskGb,
    })
    if (r.code !== 0) throw new Error(r.message || '保存额度失败')
    ElMessage.success(`已更新 ${quotaTarget.value.username} 的虚拟机额度`)
    quotaOpen.value = false
    emit('refresh')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存额度失败'))
  } finally {
    quotaSaving.value = false
  }
}

async function resetAdminUnlimited(m: VmMemberQuota) {
  const targetTeamId = props.teamId
  try {
    await ElMessageBox.confirm(`取消对管理员「${m.username}」的显式额度上限，恢复为不限额？`, '恢复不限额', {
      confirmButtonText: '确认',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  if (props.teamId !== targetTeamId) return
  try {
    const r = await clearAdminVmQuota(targetTeamId, m.userId)
    if (props.teamId !== targetTeamId) return
    if (r.code !== 0) throw new Error(r.message || '操作失败')
    ElMessage.success('已恢复不限额')
    emit('refresh')
  } catch (e) {
    if (props.teamId === targetTeamId) ElMessage.error(toErrorText(e, '操作失败'))
  }
}

// ---- 分配 / 收回虚拟机 ----
const assignOpen = ref(false)
const assignSaving = ref(false)
const assignTarget = ref<VmAllocationItem | null>(null)
const assignOwnerId = ref<number | null>(null)

function openAssign(row: VmAllocationItem) {
  assignTarget.value = row
  assignOwnerId.value = row.ownerUserId ?? null
  assignOpen.value = true
}

async function saveAssign() {
  if (!assignTarget.value || assignSaving.value) return
  assignSaving.value = true
  try {
    const r = await assignVmOwner(props.teamId, {
      hostId: assignTarget.value.hostId,
      vmName: assignTarget.value.vmName,
      ownerUserId: assignOwnerId.value,
      vcpus: assignTarget.value.vcpus,
      memoryMb: assignTarget.value.memoryMb,
      diskGb: assignTarget.value.diskGb,
    })
    if (r.code !== 0) throw new Error(r.message || '分配失败')
    ElMessage.success(assignOwnerId.value == null ? '已收回至团队未分配池' : '虚拟机归属已更新')
    assignOpen.value = false
    emit('refresh')
  } catch (e) {
    ElMessage.error(toErrorText(e, '分配失败'))
  } finally {
    assignSaving.value = false
  }
}

async function reclaimVm(row: VmAllocationItem) {
  const targetTeamId = props.teamId
  try {
    await ElMessageBox.confirm(`将虚拟机「${row.vmName}」从 ${row.ownerUsername} 收回至团队未分配池？`, '收回虚拟机', {
      confirmButtonText: '确认收回',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  if (props.teamId !== targetTeamId) return
  try {
    const r = await assignVmOwner(targetTeamId, {
      hostId: row.hostId,
      vmName: row.vmName,
      ownerUserId: null,
      vcpus: row.vcpus,
      memoryMb: row.memoryMb,
      diskGb: row.diskGb,
    })
    if (props.teamId !== targetTeamId) return
    if (r.code !== 0) throw new Error(r.message || '收回失败')
    ElMessage.success(`已收回 ${row.vmName}`)
    emit('refresh')
  } catch (e) {
    if (props.teamId === targetTeamId) ElMessage.error(toErrorText(e, '收回失败'))
  }
}

// ---- 审批操作 ----
const actingId = ref<number | null>(null)

function canReview(item: VmQuotaRequest) {
  return isAdmin.value && item.status === 'PENDING' && item.applicantId !== myUserId.value
}

function canCancel(item: VmQuotaRequest) {
  return item.status === 'PENDING' && item.applicantId === myUserId.value
}

async function approve(item: VmQuotaRequest) {
  const targetTeamId = props.teamId
  let note = ''
  try {
    const res = await ElMessageBox.prompt(
      `批准后「${item.applicant}」的虚拟机额度将立即更新为：${item.requestedVms} 台 / ${item.requestedVcpus} 核 / ${formatQuotaMem(item.requestedMemoryMb)} / ${item.requestedDiskGb} GiB`,
      '批准额度申请',
      {
        confirmButtonText: '批准并生效',
        cancelButtonText: '取消',
        inputPlaceholder: '审批意见（可选）',
        inputType: 'textarea',
      },
    )
    note = res.value || ''
  } catch {
    return
  }
  if (props.teamId !== targetTeamId) return
  actingId.value = item.id
  try {
    const r = await approveVmQuotaRequest(targetTeamId, item.id, note)
    if (props.teamId !== targetTeamId) return
    if (r.code !== 0) throw new Error(r.message || '批准失败')
    ElMessage.success(`已批准 ${item.applicant} 的额度申请`)
    emit('refresh')
  } catch (e) {
    if (props.teamId === targetTeamId) ElMessage.error(toErrorText(e, '批准失败'))
  } finally {
    actingId.value = null
  }
}

async function reject(item: VmQuotaRequest) {
  const targetTeamId = props.teamId
  let note = ''
  try {
    const res = await ElMessageBox.prompt(`拒绝「${item.applicant}」的虚拟机额度申请？`, '拒绝额度申请', {
      confirmButtonText: '拒绝',
      cancelButtonText: '取消',
      inputPlaceholder: '写一句拒绝原因（可选）',
      inputType: 'textarea',
    })
    note = res.value || ''
  } catch {
    return
  }
  if (props.teamId !== targetTeamId) return
  actingId.value = item.id
  try {
    const r = await rejectVmQuotaRequest(targetTeamId, item.id, note)
    if (props.teamId !== targetTeamId) return
    if (r.code !== 0) throw new Error(r.message || '拒绝失败')
    ElMessage.success('已拒绝申请')
    emit('refresh')
  } catch (e) {
    if (props.teamId === targetTeamId) ElMessage.error(toErrorText(e, '拒绝失败'))
  } finally {
    actingId.value = null
  }
}

async function cancel(item: VmQuotaRequest) {
  const targetTeamId = props.teamId
  try {
    await ElMessageBox.confirm('确认撤回这条虚拟机额度申请？', '撤回申请', {
      confirmButtonText: '撤回',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  if (props.teamId !== targetTeamId) return
  actingId.value = item.id
  try {
    const r = await cancelVmQuotaRequest(targetTeamId, item.id)
    if (props.teamId !== targetTeamId) return
    if (r.code !== 0) throw new Error(r.message || '撤回失败')
    ElMessage.success('已撤回申请')
    emit('refresh')
  } catch (e) {
    if (props.teamId === targetTeamId) ElMessage.error(toErrorText(e, '撤回失败'))
  } finally {
    actingId.value = null
  }
}

function roleLabel(role: string) {
  if (role === 'ADMIN') return '团队管理员'
  if (role === 'OPERATOR') return '运维成员'
  if (role === 'READONLY') return '只读成员'
  return role
}

function statusLabel(s: VmQuotaRequest['status']) {
  return ({ PENDING: '待审批', APPROVED: '已批准', REJECTED: '已拒绝', CANCELED: '已撤回', EXPIRED: '已过期' })[s] ?? s
}

function statusTagType(s: VmQuotaRequest['status']): 'warning' | 'success' | 'danger' | 'info' {
  if (s === 'APPROVED') return 'success'
  if (s === 'REJECTED') return 'danger'
  if (s === 'PENDING') return 'warning'
  return 'info'
}

function fmtTime(iso?: string | null) {
  if (!iso) return '—'
  const d = new Date(iso)
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleString('zh-CN', { hour12: false })
}
</script>

<template>
  <div class="vm-gov">
    <PanelState v-if="loading && !overview" kind="loading" title="正在读取团队虚拟机分配与额度…" />
    <PanelState v-else-if="error" kind="error" title="读取团队分配数据失败" :message="error" @retry="emit('refresh')" />
    <template v-else-if="overview">
      <!-- 我的额度概览 -->
      <PanelCard :title="`团队虚拟机配额 · ${overview.teamName}`" hint="跨宿主机汇总计量，创建与升配时强校验">
        <template #actions>
          <button v-if="!isReadonly" type="button" class="sk-btn sk-btn-primary" @click="emit('requestQuota')">申请虚拟机额度</button>
          <button type="button" class="sk-btn sk-btn-ghost" :disabled="loading" @click="emit('refresh')">刷新</button>
        </template>
        <div class="vg-my-grid">
          <div class="vg-metric">
            <span>我的虚拟机台数</span>
            <strong>{{ overview.myQuota.usedVms }} / {{ overview.myQuota.unlimited ? '不限' : `${overview.myQuota.maxVms} 台` }}</strong>
          </div>
          <div class="vg-metric">
            <span>我的总 vCPU</span>
            <strong>{{ overview.myQuota.usedVcpus }} / {{ overview.myQuota.unlimited ? '不限' : `${overview.myQuota.maxVcpus} 核` }}</strong>
          </div>
          <div class="vg-metric">
            <span>我的总内存</span>
            <strong>{{ formatQuotaMem(overview.myQuota.usedMemoryMb) }} / {{ overview.myQuota.unlimited ? '不限' : formatQuotaMem(overview.myQuota.maxMemoryMb) }}</strong>
          </div>
          <div class="vg-metric">
            <span>我的总磁盘</span>
            <strong>{{ overview.myQuota.usedDiskGb }} / {{ overview.myQuota.unlimited ? '不限' : `${overview.myQuota.maxDiskGb} GiB` }}</strong>
          </div>
        </div>
      </PanelCard>

      <!-- 成员额度分配 -->
      <PanelCard title="成员虚拟机额度分配" :hint="`共 ${overview.members.length} 名成员`" flush>
        <div class="vg-scroll">
          <table class="vg-table">
            <thead>
              <tr>
                <th>成员</th>
                <th>角色</th>
                <th>台数（已用 / 上限）</th>
                <th>vCPU（已用 / 上限）</th>
                <th>内存（已用 / 上限）</th>
                <th>磁盘（已用 / 上限）</th>
                <th>最近调整</th>
                <th v-if="isAdmin">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="m in overview.members" :key="m.userId">
                <td><strong>{{ m.username }}</strong><span v-if="m.nickname" class="vg-sub">（{{ m.nickname }}）</span></td>
                <td><el-tag size="small" :type="m.role === 'ADMIN' ? 'primary' : m.role === 'OPERATOR' ? 'success' : 'info'" effect="plain">{{ roleLabel(m.role) }}</el-tag></td>
                <td>{{ m.usedVms }} / {{ m.unlimited ? '不限' : `${m.maxVms} 台` }}</td>
                <td>{{ m.usedVcpus }} / {{ m.unlimited ? '不限' : `${m.maxVcpus} 核` }}</td>
                <td>{{ formatQuotaMem(m.usedMemoryMb) }} / {{ m.unlimited ? '不限' : formatQuotaMem(m.maxMemoryMb) }}</td>
                <td>{{ m.usedDiskGb }} / {{ m.unlimited ? '不限' : `${m.maxDiskGb} GiB` }}</td>
                <td class="vg-muted">{{ m.updatedBy ? `${m.updatedBy} · ${fmtTime(m.updatedAt)}` : (m.unlimited ? '管理员默认不限' : '未分配') }}</td>
                <td v-if="isAdmin">
                  <div class="vg-ops">
                    <button v-if="m.role !== 'READONLY'" type="button" class="link-btn" @click="openQuotaEdit(m)">配置额度</button>
                    <button v-if="m.role === 'ADMIN' && m.quotaConfigured" type="button" class="link-btn" @click="resetAdminUnlimited(m)">恢复不限</button>
                    <span v-if="m.role === 'READONLY'" class="vg-muted">只读不可分配</span>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </PanelCard>

      <!-- 团队虚拟机归属台账 -->
      <PanelCard title="团队虚拟机归属清单" :hint="`跨宿主机共 ${overview.allocations.length} 台`" flush>
        <PanelState v-if="!overview.allocations.length" kind="empty" title="暂无团队虚拟机记录" message="在团队宿主机创建或刷新虚拟机列表后，这里会自动汇总全部虚拟机与归属成员。" />
        <div v-else class="vg-scroll">
          <table class="vg-table">
            <thead>
              <tr>
                <th>宿主机</th>
                <th>虚拟机</th>
                <th>规格</th>
                <th>归属成员</th>
                <th>分配记录</th>
                <th v-if="isAdmin">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="a in overview.allocations" :key="`${a.hostId}-${a.vmName}`">
                <td>{{ a.hostName }}</td>
                <td><strong>{{ a.vmName }}</strong></td>
                <td>{{ a.vcpus }} 核 · {{ formatQuotaMem(a.memoryMb) }} · {{ a.diskGb ? `${a.diskGb} GiB` : '未计盘' }}</td>
                <td>
                  <el-tag v-if="a.ownerUsername" size="small" type="success" effect="plain">{{ a.ownerUsername }}</el-tag>
                  <el-tag v-else size="small" type="info" effect="plain">未分配（团队池）</el-tag>
                </td>
                <td class="vg-muted">{{ a.assignedBy ? `${a.assignedBy} · ${fmtTime(a.assignedAt)}` : '—' }}</td>
                <td v-if="isAdmin">
                  <div class="vg-ops">
                    <button type="button" class="link-btn" @click="openAssign(a)">{{ a.ownerUserId ? '移交' : '分配' }}</button>
                    <button v-if="a.ownerUserId" type="button" class="link-btn danger" @click="reclaimVm(a)">收回</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </PanelCard>

      <!-- 虚拟机额度审批 -->
      <PanelCard title="虚拟机额度审批" :hint="`待处理 ${pendingRequests.length} 条 · 与「审批中心」实时同步`">
        <template #actions>
          <div class="vg-pills">
            <button type="button" :class="{ on: reqFilter === 'pending' }" @click="reqFilter = 'pending'">待审批（{{ pendingRequests.length }}）</button>
            <button type="button" :class="{ on: reqFilter === 'processed' }" @click="reqFilter = 'processed'">已处理</button>
          </div>
        </template>
        <PanelState v-if="!visibleRequests.length" kind="empty" :title="reqFilter === 'pending' ? '暂无待审批的额度申请' : '暂无已处理的额度申请'" />
        <div v-else class="vg-req-list">
          <article v-for="item in visibleRequests" :key="item.id" class="vg-req-item">
            <div class="vg-req-head">
              <div>
                <strong>{{ item.applicant }}</strong>
                <span class="vg-muted"> · {{ fmtTime(item.createdAt) }}</span>
              </div>
              <el-tag size="small" :type="statusTagType(item.status)" effect="plain">{{ statusLabel(item.status) }}</el-tag>
            </div>
            <div class="vg-req-diff">
              <span>台数：<b>{{ item.currentVms }} → {{ item.requestedVms }} 台</b></span>
              <span>vCPU：<b>{{ item.currentVcpus }} → {{ item.requestedVcpus }} 核</b></span>
              <span>内存：<b>{{ formatQuotaMem(item.currentMemoryMb) }} → {{ formatQuotaMem(item.requestedMemoryMb) }}</b></span>
              <span>磁盘：<b>{{ item.currentDiskGb }} → {{ item.requestedDiskGb }} GiB</b></span>
            </div>
            <p class="vg-req-reason">{{ item.reason }}</p>
            <div class="vg-req-foot">
              <span class="vg-muted">
                <template v-if="item.reviewer">{{ item.reviewer }} · {{ fmtTime(item.reviewedAt) }}<template v-if="item.reviewNote"> · {{ item.reviewNote }}</template></template>
                <template v-else>等待团队管理员审批（批准后额度自动生效）</template>
              </span>
              <div class="vg-ops">
                <template v-if="canReview(item)">
                  <el-button size="small" :loading="actingId === item.id" @click="reject(item)">拒绝</el-button>
                  <el-button size="small" type="primary" :loading="actingId === item.id" @click="approve(item)">批准并生效</el-button>
                </template>
                <el-button v-else-if="canCancel(item)" size="small" :loading="actingId === item.id" @click="cancel(item)">撤回</el-button>
              </div>
            </div>
          </article>
        </div>
      </PanelCard>
    </template>

    <!-- 配置成员额度弹窗 -->
    <el-dialog v-model="quotaOpen" :title="`配置虚拟机额度 · ${quotaTarget?.username ?? ''}`" width="min(520px, 94vw)" align-center append-to-body>
      <div class="vg-dialog-grid">
        <label class="vg-dialog-field"><span>最大虚拟机台数（台）</span><el-input-number v-model="quotaForm.maxVms" :min="0" :max="1000" :precision="0" controls-position="right" /></label>
        <label class="vg-dialog-field"><span>总 vCPU 上限（核）</span><el-input-number v-model="quotaForm.maxVcpus" :min="0" :max="4096" :precision="0" controls-position="right" /></label>
        <label class="vg-dialog-field"><span>总内存上限（GiB）</span><el-input-number v-model="quotaForm.maxMemoryGiB" :min="0" :max="16384" :step="1" :precision="1" controls-position="right" /></label>
        <label class="vg-dialog-field"><span>总磁盘上限（GiB）</span><el-input-number v-model="quotaForm.maxDiskGb" :min="0" :max="1048576" :step="10" :precision="0" controls-position="right" /></label>
      </div>
      <p class="vg-muted" style="margin-top: 10px">额度按当前团队内全部宿主机汇总计量；设为 0 表示禁止该成员新建或升配虚拟机。</p>
      <template #footer>
        <el-button :disabled="quotaSaving" @click="quotaOpen = false">取消</el-button>
        <el-button type="primary" :loading="quotaSaving" @click="saveQuota">保存额度</el-button>
      </template>
    </el-dialog>

    <!-- 分配/移交虚拟机弹窗 -->
    <el-dialog v-model="assignOpen" :title="`分配虚拟机 · ${assignTarget?.vmName ?? ''}`" width="min(460px, 94vw)" align-center append-to-body>
      <div class="vg-dialog-field">
        <span>归属成员</span>
        <el-select v-model="assignOwnerId" clearable placeholder="未分配（团队公共池）" style="width: 100%">
          <el-option v-for="m in assignableMembers" :key="m.userId" :label="`${m.username}（${roleLabel(m.role)} · 已用 ${m.usedVms} 台）`" :value="m.userId" />
        </el-select>
      </div>
      <p class="vg-muted" style="margin-top: 10px">清空表示收回至团队未分配池；归属成员拥有该虚拟机的开关机、控制台、快照与调配权限。</p>
      <template #footer>
        <el-button :disabled="assignSaving" @click="assignOpen = false">取消</el-button>
        <el-button type="primary" :loading="assignSaving" @click="saveAssign">保存分配</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.vm-gov { display: grid; gap: 14px; min-width: 0; }
.vg-my-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.vg-metric { padding: 12px 14px; border: 1px solid var(--card-border); border-radius: var(--r-sm); background: var(--bg-subtle); display: flex; flex-direction: column; gap: 4px; }
.vg-metric span { font-size: 12px; color: var(--text-muted); }
.vg-metric strong { font-size: 15px; font-weight: 600; color: var(--text); font-variant-numeric: tabular-nums; }
.vg-scroll { overflow-x: auto; }
.vg-table { width: 100%; border-collapse: collapse; text-align: left; font-size: 13.5px; }
.vg-table th, .vg-table td { padding: 10px 14px; border-bottom: 1px solid var(--border); white-space: nowrap; }
.vg-table th { background: var(--bg-subtle); color: var(--text-muted); font-size: 12.5px; font-weight: 600; }
.vg-sub, .vg-muted { color: var(--text-faint); font-size: 12.5px; }
.vg-ops { display: inline-flex; align-items: center; gap: 8px; }
.vg-pills { display: inline-flex; padding: 2px; border: 1px solid var(--border); border-radius: 6px; background: var(--bg-subtle); gap: 2px; }
.vg-pills button { height: 28px; padding: 0 10px; border: 1px solid transparent; border-radius: 4px; background: transparent; color: var(--text-muted); font: inherit; font-size: 12.5px; cursor: pointer; }
.vg-pills button.on { background: var(--bg-card); border-color: var(--accent-border); color: var(--accent); font-weight: 600; }
.vg-req-list { display: flex; flex-direction: column; gap: 10px; }
.vg-req-item { padding: 14px 16px; border: 1px solid var(--border); border-left: 3px solid var(--accent); border-radius: var(--r-sm); background: var(--bg-card); display: flex; flex-direction: column; gap: 8px; }
.vg-req-head, .vg-req-foot { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; }
.vg-req-diff { display: flex; flex-wrap: wrap; gap: 6px 14px; padding: 8px 10px; border-radius: var(--r-sm); background: var(--bg-subtle); font-size: 13px; color: var(--text-muted); }
.vg-req-diff b { color: var(--text); font-weight: 600; }
.vg-req-reason { margin: 0; font-size: 13px; color: var(--text); line-height: 1.55; }
.vg-dialog-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.vg-dialog-field { display: flex; flex-direction: column; gap: 6px; font-size: 13px; color: var(--text-muted); }
.vg-dialog-field :deep(.el-input-number) { width: 100%; }
@media (max-width: 960px) { .vg-my-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 520px) { .vg-dialog-grid { grid-template-columns: 1fr; } }
</style>

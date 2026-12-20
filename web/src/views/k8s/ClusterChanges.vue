<script setup lang="ts">
import { computed, ref, watch, useId } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from '@/plugins/element-plus'
import {
  actOnScale,
  listScales,
  requestScale,
  resources,
  setPermissions,
  type Cluster,
  type Permission,
  type Scale,
} from '@/api/k8s'
import { newRequestId } from '@/utils/requestId'
import { toErrorText } from '@/api/http'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import { useK8sRead } from './useK8sRead'
import { dateLabel } from './kubeObjects'
const p = defineProps<{ cluster: Cluster; namespace: string; permissions: Permission[]; tab: string }>()
const emit = defineEmits<{ updated: [] }>()
const route = useRoute(),
  router = useRouter()
const fieldId = useId()
const error = ref(''),
  busy = ref(false),
  reason = ref(''),
  desired = ref<number | null>(null),
  requestId = ref(newRequestId())
const changes = useK8sRead(
  (s) => (p.tab === 'audit' ? listScales(p.cluster.id, p.namespace, s) : Promise.resolve([])),
  () => [p.cluster.id, p.namespace, p.tab],
)
const selected = computed(() => changes.data.value?.find((x) => x.id === Number(route.query.record)))
const reapplying = computed(() => changes.data.value?.find((x) => x.id === Number(route.query.previousId)))
const targetUid = computed(() => String(route.query.scale || ''))
const deployments = useK8sRead(
  (s) =>
    p.tab === 'audit' && targetUid.value
      ? resources(p.cluster.id, p.namespace, 'deployments', s)
      : Promise.resolve([]),
  () => [targetUid.value, p.cluster.id, p.namespace, route.query.previousId],
)
const target = computed(() => deployments.data.value?.find((d) => d.metadata.uid === targetUid.value))
const base = computed(() => target.value?.spec?.replicas ?? 1)
const allow = computed(
  () =>
    p.cluster.managedEnabled &&
    p.cluster.canWrite &&
    p.permissions.some((r) => r.namespace === p.namespace && r.canWrite),
)
const policy = ref<Permission[]>([])
const imageText = ref<Record<string, string>>({})
const accessChanged = computed(() => JSON.stringify(policy.value) !== JSON.stringify(p.permissions) || p.permissions.some(r => (imageText.value[r.namespace] || '') !== (r.allowedImages || []).join('\n')))
watch(
  () => p.permissions,
  (rows) => {
    policy.value = rows.map((r) => ({ ...r }))
    imageText.value = Object.fromEntries(rows.map(r => [r.namespace, (r.allowedImages || []).join("\n")]))
  },
  { immediate: true },
)
watch([target, reapplying], () => {
  desired.value = reapplying.value?.desired ?? (target.value ? base.value : null)
  reason.value = reapplying.value?.reason || ''
  requestId.value = newRequestId()
})
watch([reason, desired], () => {
  requestId.value = newRequestId()
})
const statuses: Record<string, string> = {
  EXPIRED: '审批已过期',
  PENDING: '等待审批',
  CONFLICT: '需要重新确认',
  CANCELLED: '已取消',
  EXECUTING: '正在执行',
  CLOSED: '已结束跟踪',
  VERIFYING: '等待副本就绪',
  SUCCEEDED: '已验证就绪',
  UNKNOWN: '结果待核实',
  FAILED: '执行失败',
}
function changeQuery(extra: Record<string, string | number> = {}) {
  error.value = ''
  void router.push({ name: 'k8s', query: { cluster: p.cluster.id, ns: p.namespace, tab: 'audit', ...extra } })
}
function review(x: Scale) {
  changeQuery({ record: x.id })
}
function reapply(x: Scale) {
  changeQuery({ record: x.id, previousId: x.id, scale: x.uid })
}
const canResubmit = computed(
  () =>
    reapplying.value?.canReapply === true &&
    reapplying.value.uid === targetUid.value &&
    reapplying.value.namespace === p.namespace,
)
function validScale() {
  return (
    !!target.value &&
    allow.value &&
    Number.isInteger(desired.value) &&
    desired.value !== null &&
    desired.value >= 1 &&
    desired.value <= 12 &&
    desired.value !== base.value &&
    reason.value.trim() !== '' &&
    (!route.query.previousId || canResubmit.value)
  )
}
async function submit() {
  if (busy.value || !validScale() || !target.value || desired.value === null) return
  const origin = route.fullPath
  busy.value = true
  error.value = ''
  try {
    const record = await requestScale(p.cluster.id, {
      namespace: p.namespace,
      name: target.value.metadata.name,
      uid: target.value.metadata.uid,
      resourceVersion: target.value.metadata.resourceVersion,
      base: base.value,
      desired: desired.value,
      reason: reason.value.trim(),
      requestId: requestId.value,
      ...(reapplying.value ? { previousId: reapplying.value.id } : {}),
    })
    if (route.fullPath === origin) {
      changeQuery({ record: record.id })
      changes.refresh()
    }
  } catch (e) {
    error.value = toErrorText(e)
  } finally {
    busy.value = false
  }
}
async function transition(x: Scale, action: 'approve' | 'cancel' | 'verify') {
  if (busy.value) return
  const origin = route.fullPath
  if (action !== 'verify')
    try {
      await ElMessageBox.confirm(
        action === 'approve'
          ? '同意将 ' + x.namespace + ' / ' + x.name + ' 从 ' + x.base + ' 调整到 ' + x.desired + ' 个副本？'
          : x.status === 'UNKNOWN'
            ? '结束跟踪后，结果将记录为未确认。'
            : '撤销这条待处理申请？',
        action === 'approve' ? '审批副本调整' : x.status === 'UNKNOWN' ? '结束跟踪' : '撤销变更申请',
        { confirmButtonText: action === 'approve' ? '同意并执行' : x.status === 'UNKNOWN' ? '结束跟踪' : '确认撤销' },
      )
    } catch {
      return
    }
  if (route.fullPath !== origin || busy.value) return
  busy.value = true
  error.value = ''
  try {
    const updated = await actOnScale(p.cluster.id, x.id, action)
    if (route.fullPath === origin) {
      review(updated)
      changes.refresh()
    }
  } catch (e) {
    error.value = toErrorText(e)
  } finally {
    busy.value = false
  }
}
async function saveAccess() {
  if (busy.value || !p.cluster.canManage || !policy.value.length) return
  busy.value = true
  error.value = ''
  try {
    const updated = policy.value.map(r => ({ ...r, allowedImages: (imageText.value[r.namespace] || '').split(/\r?\n/).map(x => x.trim()).filter(Boolean) }))
    if (updated.some(r => r.allowedImages.length > 32)) throw Error('每个命名空间最多允许32个镜像')
    await setPermissions(p.cluster.id, updated)
    emit('updated')
  } catch (e) {
    error.value = toErrorText(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <div class="k-stack">
    <p v-if="error" class="k-warn" role="alert">{{ error }}</p>
    <PanelCard v-if="tab === 'permissions'" title="命名空间权限" flush>
      <template #actions>
        <button
          v-if="cluster.canManage"
          class="sk-btn sk-btn-primary"
          :disabled="busy || !policy.length || !accessChanged"
          @click="saveAccess"
        >
          保存权限
        </button>
      </template>
      <template #prompt>
        <p class="k-info">
          当前连接{{
            cluster.canViewNodes ? '允许' : '未开放'
          }}读取集群节点。可按命名空间分别授权日志读取、副本调整和创建工作负载。集群服务账号也需要有对应权限。创建镜像需带明确标签或完整sha256摘要，禁止latest及无版本镜像；未填写目录时禁止创建，部署级镜像清单会作为全局上限。
        </p>
      </template>
      <div class="k-wrap" role="region" aria-label="命名空间权限" tabindex="0">
        <table class="k-table">
          <thead>
            <tr>
              <th>命名空间</th>
              <th>资源读取</th>
              <th>日志读取</th>
              <th>调整副本数</th>
              <th>创建应用和任务</th>
              <th>可用镜像目录</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in policy" :key="r.namespace">
              <td>{{ r.namespace }}</td>
              <td>允许</td>
              <td>
                <label>
                  <input
                    v-model="r.logsEnabled"
                    type="checkbox"
                    :disabled="busy || !cluster.canManage || !cluster.logsEnabled"
                    :aria-label="r.namespace + ' 日志读取'"
                  />
                  允许
                </label>
              </td>
              <td>
                <label>
                  <input
                    v-model="r.canWrite"
                    type="checkbox"
                    :disabled="busy || !cluster.canManage || !cluster.canWrite"
                    :aria-label="r.namespace + ' 调整副本数'"
                  />
                  允许
                </label>
              </td>
              <td>
                <label>
                  <input v-model="r.canCreateWorkloads" type="checkbox" :disabled="busy || !cluster.canManage"
                    :aria-label="r.namespace + ' 创建应用和任务'" />
                  允许
                </label>
              </td>
              <td>
                <label :for="fieldId + '-images-' + r.namespace" class="k-meta">{{ r.namespace }}允许创建的镜像（每行一个，最多32个）</label>
                <textarea :id="fieldId + '-images-' + r.namespace" v-model="imageText[r.namespace]" :name="'images-' + r.namespace"
                  :disabled="busy || !cluster.canManage" maxlength="16416" rows="4" class="k-image-catalog" :spellcheck="false"
                  placeholder="registry.example.com/app:1.4.0&#10;nginxinc/nginx-unprivileged:1.27-alpine" />
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </PanelCard>
    <template v-else>
      <PanelState
        v-if="changes.error.value"
        kind="error"
        title="无法读取变更记录"
        :message="changes.error.value"
        @retry="changes.refresh"
      />
      <PanelCard v-if="targetUid" :title="route.query.previousId ? '重新确认副本调整' : '调整副本数'">
        <template #actions>
          <button class="k-link" :disabled="busy" @click="changeQuery()">返回变更记录</button>
        </template>
        <PanelState v-if="deployments.loading.value" kind="loading" title="正在读取当前副本数…" />
        <PanelState
          v-else-if="deployments.error.value"
          kind="error"
          title="无法读取工作负载"
          :message="deployments.error.value"
          @retry="deployments.refresh"
        />
        <p v-else-if="!allow || !target" class="k-info">
          当前无法调整此工作负载。请核对命名空间授权，并确认原 Deployment 仍然存在。
        </p>
        <p v-else-if="route.query.previousId && !canResubmit" class="k-info">
          {{ changes.loading.value ? '正在核对原申请…' : '请由原申请人在冲突记录中重新确认。' }}
        </p>
        <form v-else class="k-form" @submit.prevent="submit">
          <p>
            {{ cluster.name }} / {{ namespace }} /
            <strong>{{ target.metadata.name }}</strong>
          </p>
          <p v-if="reapplying" class="k-warn">
            原申请 #{{ reapplying.id }} 计划从 {{ reapplying.base }} 个副本调整到
            {{ reapplying.desired }} 个。集群当前有 {{ base }} 个副本，原申请已停止。请按当前值重新确认。
          </p>
          <div class="k-row">当前副本 {{ base }} · 已就绪 {{ target.status?.readyReplicas ?? 0 }}</div>
          <label :for="fieldId + '-replicas'">
            目标副本数（1 至 12）
            <input
              :id="fieldId + '-replicas'"
              v-model.number="desired"
              type="number"
              required
              min="1"
              max="12"
              step="1"
              :disabled="busy"
            />
          </label>
          <p v-if="desired === base && reapplying" class="k-info">当前已达到此目标。若无需再调整，可返回变更记录。</p>
          <p
            v-else-if="
              Number.isInteger(desired) && desired !== null && desired >= 1 && desired <= 12 && desired !== base
            "
            :class="desired < base ? 'k-warn' : 'k-info'"
          >
            本次将{{ desired < base ? '减少' : '增加' }} {{ Math.abs(base - desired) }} 个副本。{{
              desired < base ? '请核对剩余容量能否承接当前流量。' : ''
            }}
          </p>
          <label :for="fieldId + '-reason'">
            调整原因
            <textarea :id="fieldId + '-reason'" v-model="reason" required maxlength="320" :disabled="busy" rows="2" />
          </label>
          <p class="k-info">
            {{
              cluster.teamId ? '提交后由另一位团队组长在 24 小时内审批。' : '提交后将尝试调整副本。'
            }}可在变更记录中核对执行结果和就绪状态。
          </p>
          <button class="sk-btn sk-btn-primary" :disabled="busy || !validScale()">
            {{ reapplying ? '按当前副本数重新提交' : cluster.teamId ? '提交审批' : '确认调整副本' }}
          </button>
        </form>
      </PanelCard>
      <PanelCard
        v-else-if="selected"
        :title="'变更详情 · #' + selected.id"
        :hint="statuses[selected.status] || selected.status"
      >
        <template #actions><button class="k-link" @click="changeQuery()">返回变更记录</button></template>
        <div class="k-stack">
          <p>
            {{ selected.namespace }} /
            <strong>{{ selected.name }}</strong>
            · 提交时 {{ selected.base }} 个 → 目标 {{ selected.desired }} 个
          </p>
          <p>
            操作人 {{ selected.operator }} · 审批人 {{ selected.approver || '—' }} ·
            {{ dateLabel(selected.createdAt) }}
          </p>
          <p v-if="selected.expiresAt && ['PENDING', 'EXPIRED'].includes(selected.status)" class="k-meta">
            审批截止 {{ dateLabel(selected.expiresAt) }}
          </p>
          <div>原因 {{ selected.reason }}</div>
          <p :class="selected.status === 'CONFLICT' ? 'k-warn' : 'k-info'">
            {{ selected.detail || statuses[selected.status] }}
            <span v-if="selected.current != null">· 最近读取到 {{ selected.current }} 个副本</span>
          </p>
          <p v-if="selected.previousId">
            此前申请
            <button class="k-link" @click="changeQuery({ record: selected.previousId })">
              #{{ selected.previousId }}
            </button>
          </p>
          <div class="k-actions">
            <button
              v-if="selected.canApprove"
              class="sk-btn sk-btn-primary"
              :disabled="busy"
              @click="transition(selected, 'approve')"
            >
              同意并执行
            </button>
            <button v-if="selected.canCancel" class="sk-btn" :disabled="busy" @click="transition(selected, 'cancel')">
              {{ selected.status === 'UNKNOWN' ? '结束跟踪' : '撤销申请' }}
            </button>
            <button
              v-if="selected.canReapply && allow"
              class="sk-btn sk-btn-primary"
              :disabled="busy"
              @click="reapply(selected)"
            >
              读取当前值并重新确认
            </button>
            <span v-else-if="selected.status === 'CONFLICT'" class="k-meta">
              如仍需调整，请由原申请人核对当前副本数。
            </span>
            <button
              v-if="['VERIFYING', 'EXECUTING', 'UNKNOWN'].includes(selected.status)"
              class="sk-btn"
              :disabled="busy"
              @click="transition(selected, 'verify')"
            >
              核实执行结果
            </button>
            <button
              class="k-link"
              @click="
                router.push({
                  name: 'k8s',
                  query: { cluster: cluster.id, ns: namespace, tab: 'workloads', uid: selected.uid },
                })
              "
            >
              查看工作负载
            </button>
          </div>
        </div>
      </PanelCard>
      <PanelCard v-else title="变更记录" flush>
        <template #actions><button class="sk-btn" @click="changes.refresh">刷新记录</button></template>
        <div class="k-wrap" role="region" aria-label="副本变更记录" tabindex="0">
          <table class="k-table">
            <thead>
              <tr>
                <th>编号</th>
                <th>工作负载</th>
                <th>副本调整</th>
                <th>状态</th>
                <th>提交时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="x in changes.data.value" :key="x.id">
                <td>#{{ x.id }}</td>
                <td>{{ x.name }}</td>
                <td>{{ x.base }} → {{ x.desired }}</td>
                <td>{{ statuses[x.status] || x.status }}</td>
                <td>{{ dateLabel(x.createdAt) }}</td>
                <td><button class="k-link" @click="review(x)">查看详情</button></td>
              </tr>
            </tbody>
          </table>
          <p v-if="changes.loading.value" class="k-empty">正在读取变更记录…</p>
          <p v-else-if="!changes.data.value?.length && !changes.error.value" class="k-empty">
            当前命名空间没有变更记录。打开 Deployment 的详情即可申请调整副本数。
          </p>
        </div>
      </PanelCard>
    </template>
  </div>
</template>

<style scoped>
.k-image-catalog{display:block;min-width:19rem;max-width:100%;box-sizing:border-box;margin-block-start:.4rem;padding:.6rem;font:inherit;font-size:.875rem;line-height:1.5;color:var(--text-primary);background:var(--bg-primary);border:1px solid var(--border-color);border-radius:6px;resize:vertical}.k-image-catalog:focus-visible{outline:2px solid var(--primary-color,#3b82f6);outline-offset:2px}
</style>

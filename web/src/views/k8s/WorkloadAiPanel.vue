<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, useId, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { createCase, addEvidence, type Cluster, type Permission, type EvidenceInput } from '@/api/k8s'
import { k8sCaseChat } from '@/utils/resourceChat'
import {
  actWorkload,
  listWorkloads,
  requestWorkload,
  workloadDraft,
  workloadPolicy,
  type DraftMessage,
  type WorkloadRecord,
} from '@/api/k8sWorkloads'
import { toErrorText } from '@/api/http'
import { newRequestId } from '@/utils/requestId'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PodDetail from './PodDetail.vue'
import AddEvidence from './AddEvidence.vue'
import { useK8sRead } from './useK8sRead'
import { dateLabel } from './kubeObjects'
const p = defineProps<{ cluster: Cluster; namespace: string; permission?: Permission; recordsOnly?: boolean }>()
const route = useRoute(),
  router = useRouter(),
  field = useId()
const open = computed(() => route.query.deploy === '1' || !!route.query.workload)
const selectedId = computed(() => Number(route.query.workload) || 0)
const canCreate = computed(
  () =>
    p.cluster.managedEnabled &&
    p.cluster.canViewNodes &&
    p.cluster.canCreateWorkloads &&
    !!p.permission?.canCreateWorkloads,
)
const records = useK8sRead(
  (s) => listWorkloads(p.cluster.id, p.namespace, s),
  () => [p.cluster.id, p.namespace],
)
const policy = useK8sRead(
  (s) =>
    canCreate.value && open.value && !selectedId.value
      ? workloadPolicy(p.cluster.id, p.namespace, s)
      : Promise.resolve(null),
  () => [p.cluster.id, p.namespace, canCreate.value, open.value, selectedId.value],
)
const current = computed(() =>
  verified.value?.id === selectedId.value ? verified.value : records.data.value?.find((r) => r.id === selectedId.value),
)
const message = ref(''),
  history = ref<DraftMessage[]>([]),
  busy = ref(false),
  error = ref(''),
  drafted = ref(false)
const form = reactive({
  kind: 'Deployment' as 'Deployment' | 'Job',
  name: '',
  image: '',
  replicas: 1,
  cpuMillis: 100,
  memoryMi: 128,
  nodeName: String(route.query.node || ''),
  reason: '',
})
const requestId = ref(newRequestId()),
  podId = ref(''),
  evidence = ref<EvidenceInput | null>(null)
const pod = computed(() => current.value?.pods?.find((x) => x.metadata.uid === podId.value))
const node = computed(() => policy.data.value?.nodes.find((x) => x.metadata.name === form.nodeName))
const verified = ref<WorkloadRecord | null>(null)
let generation = 0
watch(
  () => [p.cluster.id, p.namespace],
  () => {
    generation++
    busy.value = false
    history.value = []
    drafted.value = false
    error.value = ''
    message.value = ''
    podId.value = ''
    evidence.value = null
    verified.value = null
  },
)
watch(form, () => {
  requestId.value = newRequestId()
})
watch(
  () => form.kind,
  (kind) => {
    if (kind === 'Job') form.replicas = 1
  },
)
watch(selectedId, () => {
  podId.value = ''
  evidence.value = null
  verified.value = null
})
onBeforeUnmount(() => {
  generation++
})
function navigate(extra: Record<string, string | number | undefined>) {
  void router.push({
    name: 'k8s',
    query: { cluster: p.cluster.id, ns: p.namespace, tab: p.recordsOnly ? 'audit' : 'workloads', ...extra },
  })
}
async function run(task: () => Promise<void>) {
  if (busy.value) return
  const version = generation
  busy.value = true
  error.value = ''
  try {
    await task()
  } catch (e) {
    if (version === generation) error.value = toErrorText(e)
  } finally {
    if (version === generation) busy.value = false
  }
}
async function ask() {
  if (!message.value.trim() || !canCreate.value) return
  const text = message.value.trim(),
    version = generation
  await run(async () => {
    const reply = await workloadDraft(p.cluster.id, {
      namespace: p.namespace,
      nodeName: form.nodeName || undefined,
      message: text,
      history: history.value.slice(-18),
    })
    if (version !== generation) return
    if (reply.clusterId !== p.cluster.id || reply.namespace !== p.namespace)
      throw Error('AI 返回的目标范围不一致，请重新生成')
    history.value.push({ role: 'user', content: text }, { role: 'assistant', content: reply.reply })
    message.value = ''
    drafted.value = true
    if (reply.kind) form.kind = reply.kind
    form.name = reply.name || ''
    form.image = reply.image || ''
    if (reply.replicas) form.replicas = reply.replicas
    if (reply.nodeName) form.nodeName = reply.nodeName
    form.reason = text
  })
}
async function submit() {
  if (!canCreate.value) return
  const version = generation,
    clusterId = p.cluster.id,
    personal = p.cluster.teamId == null
  await run(async () => {
    if (!policy.data.value?.allowedImages.includes(form.image)) throw Error('请选择当前策略允许的完整镜像名')
    if (!node.value) throw Error('请选择当前可见的目标节点')
    const target = node.value
    const labels = target?.metadata.labels || {}
    const record = await requestWorkload(clusterId, {
      ...form,
      namespace: p.namespace,
      replicas: form.kind === 'Job' ? 1 : form.replicas,
      nodeUid: target?.metadata.uid || '',
      nodeLabelKey: target ? 'kubernetes.io/hostname' : '',
      nodeLabelValue: labels['kubernetes.io/hostname'] || '',
      requestId: requestId.value,
    })
    if (version !== generation) return
    records.refresh()
    navigate({ workload: record.id })
    if (personal && record.canApprove) {
      const next = await actWorkload(clusterId, record.id, 'approve')
      if (version === generation) {
        verified.value = next
        records.refresh()
      }
    }
  })
}
async function action(record: WorkloadRecord, operation: 'approve' | 'cancel' | 'verify') {
  const version = generation
  await run(async () => {
    const reply = await actWorkload(p.cluster.id, record.id, operation)
    if (version === generation) {
      verified.value = reply
      records.refresh()
    }
  })
}
async function diagnose(record: WorkloadRecord) {
  const version = generation,
    clusterId = p.cluster.id,
    namespace = p.namespace
  await run(async () => {
    if (!record.resourceUid || !record.pods.length) throw Error('请先核实运行状态，获取真实 Pod 后再发起排查')
    const c = await createCase(clusterId, {
      namespace,
      name: record.request.name,
      uid: record.resourceUid,
      kind: record.request.kind === 'Job' ? 'jobs' : 'deployments',
      windowStart: record.createdAt,
      requestId: newRequestId(),
    })
    for (const item of record.pods) {
      if (version !== generation) return
      await addEvidence(clusterId, c.id, { kind: 'pod', name: item.metadata.name, uid: item.metadata.uid })
    }
    if (version === generation)
      void router.push(k8sCaseChat({ clusterId, caseId: c.id, namespace, name: c.name, uid: c.uid }))
  })
}
const statuses: Record<string, string> = {
  PENDING: '等待确认 / 审批',
  EXECUTING: '正在创建',
  VERIFYING: '等待运行结果',
  SUCCEEDED: '已就绪 / 已完成',
  FAILED: '失败',
  CANCELLED: '已取消',
  UNKNOWN: '结果待核实',
  CONFLICT: '目标已变化',
  EXPIRED: '已过期',
}
</script>
<template>
  <div class="k-stack">
    <div v-if="!recordsOnly && !open" class="k-row">
      <button type="button" class="sk-btn sk-btn-ai" :disabled="!canCreate" @click="navigate({ deploy: '1' })">
        让 AI 部署
      </button>
      <span v-if="!canCreate" class="k-meta">当前命名空间未开放工作负载创建，或托管操作未启用。</span>
    </div>
    <PanelCard v-if="open && !selectedId" title="让 AI 部署" :hint="cluster.name + ' / ' + namespace">
      <template #actions
        ><button type="button" class="k-link" :disabled="busy" @click="navigate({})">收起</button></template
      >
      <p class="k-info">
        {{
          cluster.teamId == null
            ? 'AI 整理方案后由你确认创建，执行失败或结果不确定时可从记录继续核实。'
            : 'AI 整理方案后提交申请，由另一位组长审批创建。'
        }}
      </p>
      <p v-if="!canCreate" class="k-info">没有当前命名空间的创建权限。</p>
      <template v-else>
        <div class="wa-dialogue" role="log" aria-label="部署对话" aria-live="polite">
          <p v-for="(item, i) in history" :key="i" :class="item.role === 'assistant' ? 'k-info' : 'wa-user'">
            <strong>{{ item.role === 'user' ? '你' : 'AI' }}</strong> {{ item.content }}
          </p>
        </div>
        <form class="k-form" aria-label="部署需求" @submit.prevent="ask">
          <label :for="field + '-message'">部署需求或补充信息</label>
          <textarea
            :id="field + '-message'"
            v-model="message"
            name="message"
            required
            maxlength="4000"
            rows="3"
            :disabled="busy"
            placeholder="例如：使用允许的镜像运行一个 Deployment，2 个副本"
          />
          <button type="submit" class="sk-btn" :disabled="busy">
            {{ busy ? '正在处理…' : history.length ? '补充给 AI' : '生成方案' }}
          </button>
          <button v-if="!drafted" type="button" class="k-link" :disabled="busy" @click="drafted = true">
            手动填写部署方案
          </button>
        </form>
        <p v-if="policy.data.value && !policy.data.value.allowedImages.length" class="k-info">
          当前没有可用镜像。请由集群管理者在「命名空间权限」中添加带明确标签或sha256摘要的镜像目录；若部署配置了全局镜像上限，还需在该范围内选择。
        </p>
        <PanelState
          v-if="policy.error.value"
          kind="error"
          title="读取创建策略失败"
          :message="policy.error.value"
          @retry="policy.refresh"
        />
        <form v-if="drafted" class="k-form wa-confirm" aria-label="结构化部署确认" @submit.prevent="submit">
          <h3>确认部署配置</h3>
          <fieldset :disabled="busy">
            <legend>类型</legend>
            <label><input v-model="form.kind" type="radio" value="Deployment" name="kind" /> Deployment</label>
            <label><input v-model="form.kind" type="radio" value="Job" name="kind" /> Job</label>
          </fieldset>
          <label
            >名称（必填）<input
              v-model.trim="form.name"
              name="name"
              required
              maxlength="63"
              pattern="[a-z0-9]([-a-z0-9]*[a-z0-9])?"
              :disabled="busy"
          /></label>
          <label
            >镜像（必填）<select v-model="form.image" name="image" required :disabled="busy || policy.loading.value">
              <option value="" disabled>选择允许的镜像</option>
              <option
                v-if="form.image && !policy.data.value?.allowedImages.includes(form.image)"
                :value="form.image"
                disabled
              >
                {{ form.image }}（策略未允许）
              </option>
              <option v-for="image in policy.data.value?.allowedImages" :key="image">{{ image }}</option>
            </select></label
          >
          <label
            >{{ form.kind === 'Job' ? '执行数量（Job 固定为 1）' : '副本数'
            }}<input
              v-model.number="form.replicas"
              name="replicas"
              type="number"
              required
              min="1"
              max="3"
              :disabled="busy || form.kind === 'Job'"
          /></label>
          <label
            >目标节点<select v-model="form.nodeName" name="node" :disabled="busy || policy.loading.value">
              <option value="" disabled>选择运行节点</option>
              <option v-if="form.nodeName && !node" :value="form.nodeName" disabled>
                {{ form.nodeName }}（不可用）
              </option>
              <option v-for="n in policy.data.value?.nodes" :key="n.metadata.uid" :value="n.metadata.name">
                {{ n.metadata.name }}
              </option>
            </select></label
          >
          <label
            >CPU（毫核）<input
              v-model.number="form.cpuMillis"
              name="cpu"
              type="number"
              required
              min="50"
              max="1000"
              :disabled="busy"
          /></label>
          <label
            >内存（Mi）<input
              v-model.number="form.memoryMi"
              name="memory"
              type="number"
              required
              min="32"
              max="1024"
              :disabled="busy"
          /></label>
          <label
            >变更原因（必填）<textarea
              v-model.trim="form.reason"
              name="reason"
              required
              maxlength="320"
              :disabled="busy"
            />
          </label>
          <button type="submit" class="sk-btn sk-btn-primary" :disabled="busy || policy.loading.value">
            {{ cluster.teamId ? '提交团队审批' : '确认并创建' }}
          </button>
        </form>
      </template>
    </PanelCard>
    <p v-if="error" role="alert" class="k-warn">{{ error }}</p>
    <PanelCard v-if="recordsOnly || open || records.data.value?.length" title="工作负载创建记录" :hint="namespace">
      <template #actions
        ><button type="button" class="k-link" :disabled="busy" @click="records.refresh">刷新记录</button></template
      >
      <PanelState v-if="records.loading.value" kind="loading" title="正在读取部署记录…" />
      <PanelState
        v-else-if="records.error.value"
        kind="error"
        title="读取部署记录失败"
        :message="records.error.value"
        @retry="records.refresh"
      />
      <template v-else>
        <div v-for="r in records.data.value" :key="r.id" class="k-row k-line">
          <button type="button" class="k-link" @click="navigate({ workload: r.id })">
            #{{ r.id }} {{ r.request.kind }} / {{ r.request.name }}</button
          ><span>{{ statuses[r.status] || r.status }}</span
          ><span class="k-meta">{{ r.operator }} · {{ dateLabel(r.createdAt) }}</span>
        </div>
        <p v-if="!records.data.value?.length" class="k-empty">当前命名空间没有创建记录。</p>
        <p v-if="selectedId && !current" class="k-info">记录不存在或当前账号不可见。</p>
      </template>
    </PanelCard>
    <PanelCard
      v-if="current"
      :title="'#' + current.id + ' · ' + current.request.name"
      :hint="current.request.kind + ' / ' + namespace"
    >
      <p role="status">{{ statuses[current.status] || current.status }} · {{ current.detail }}</p>
      <p class="k-meta">
        镜像 {{ current.request.image }} · 数量 {{ current.request.replicas }} · 目标节点
        {{ current.request.nodeName || '自动调度' }} · 审批人 {{ current.approver || '—' }}
      </p>
      <div class="k-actions">
        <button
          v-if="current.canApprove"
          type="button"
          class="sk-btn sk-btn-primary"
          :disabled="busy"
          @click="action(current, 'approve')"
        >
          {{ cluster.teamId ? '批准并创建' : '确认执行创建' }}
        </button>
        <button
          v-if="current.canCancel"
          type="button"
          class="sk-btn"
          :disabled="busy"
          @click="action(current, 'cancel')"
        >
          取消申请
        </button>
        <button type="button" class="sk-btn" :disabled="busy" @click="action(current, 'verify')">核实运行状态</button>
        <button
          type="button"
          class="sk-btn"
          :disabled="busy || !current.resourceUid || !current.pods?.length"
          @click="diagnose(current)"
        >
          采集 Pod 状态并让 AI 排查
        </button>
      </div>
      <div v-for="item in current.pods" :key="item.metadata.uid" class="k-row k-line">
        <button type="button" class="k-link" @click="podId = item.metadata.uid">
          {{ item.metadata.name }} · 状态 / 日志</button
        ><span>实际节点 {{ item.spec?.nodeName || '尚未调度' }}</span
        ><span
          >{{ item.status?.phase || '未知' }} · Ready
          {{ item.status?.conditions?.find((c) => c.type === 'Ready')?.status || '未知' }}</span
        >
      </div>
      <p v-if="!current.pods?.length" class="k-info">尚未获取运行 Pod；点击「核实运行状态」读取集群结果。</p>
      <p v-for="event in current.events" :key="event.metadata.uid" class="k-line">
        {{ event.reason }} · {{ event.message }}
      </p>
    </PanelCard>
    <PodDetail
      v-if="pod && current"
      :key="pod.metadata.uid"
      :cluster="cluster"
      :namespace="namespace"
      :pod="pod"
      :logs-allowed="!!permission?.logsEnabled && cluster.logsEnabled"
      :can-add="!!current.resourceUid"
      @add="evidence = $event"
    />
    <AddEvidence
      v-if="evidence && current"
      :id="cluster.id"
      :namespace="namespace"
      :workload="{
        kind: current.request.kind === 'Job' ? 'jobs' : 'deployments',
        object: { metadata: { uid: current.resourceUid, name: current.request.name, namespace, resourceVersion: '' } },
      }"
      :evidence="evidence"
      @close="evidence = null"
      @added="router.push({ name: 'k8s', query: { cluster: cluster.id, ns: namespace, tab: 'cases', case: $event } })"
    />
  </div>
</template>
<style scoped>
.wa-dialogue {
  max-height: 340px;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.wa-user {
  padding: 8px 12px;
}
.wa-confirm {
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px solid var(--border);
}
.wa-confirm fieldset {
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  padding: 8px 12px;
}
</style>

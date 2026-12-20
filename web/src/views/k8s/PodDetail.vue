<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { podLogs, type Cluster, type KubeObject, type EvidenceInput } from '@/api/k8s'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import { useK8sRead } from './useK8sRead'
import { condition, dateLabel } from './kubeObjects'
const p = defineProps<{
  cluster: Cluster
  namespace: string
  pod: KubeObject
  logsAllowed: boolean
  canAdd: boolean
}>()
const emit = defineEmits<{ add: [EvidenceInput] }>()
const route = useRoute(),
  router = useRouter()
const logOpen = computed(() => route.query.detail === 'logs'),
  container = ref(p.pod.spec?.containers?.[0]?.name || ''),
  previous = ref(false)
const running = computed(() => p.pod.status?.containerStatuses?.find((c) => c.name === container.value))
watch(
  container,
  () => {
    previous.value = false
  },
  { flush: 'sync' },
)
const logs = useK8sRead(
  (s) =>
    logOpen.value && p.logsAllowed && container.value
      ? podLogs(p.cluster.id, p.namespace, p.pod.metadata, container.value, previous.value, s)
      : Promise.resolve(null),
  () => [
    logOpen.value,
    p.logsAllowed,
    p.cluster.id,
    p.namespace,
    p.pod.metadata.uid,
    container.value,
    previous.value,
  ],
)
const lines = computed(() => {
  const str = logs.data.value?.text?.replace(/\r?\n$/, '')
  return str ? str.split(/\r?\n/) : []
})
const first = ref(1),
  last = ref(1)
watch(
  () => logs.data.value,
  () => {
    first.value = 1
    last.value = Math.min(5, lines.value.length) || 1
  },
)
const valid = computed(
  () =>
    Number.isInteger(first.value) &&
    Number.isInteger(last.value) &&
    first.value >= 1 &&
    last.value >= first.value &&
    last.value <= lines.value.length &&
    last.value - first.value < 30,
)
function evidence(kind: 'pod' | 'log') {
  const { name, uid } = p.pod.metadata
  if (kind === 'pod') {
    emit('add', { kind, name, uid })
    return
  }
  if (valid.value && logs.data.value?.snapshotHash)
    emit('add', {
      kind,
      name,
      uid,
      container: container.value,
      previous: previous.value,
      lineStart: first.value,
      lineEnd: last.value,
      snapshotHash: logs.data.value.snapshotHash,
    })
}
</script>
<template>
  <PanelCard :title="pod.metadata.name" :hint="namespace + ' / Pod'">
    <template #actions>
      <button v-if="canAdd" class="sk-btn" @click="evidence('pod')">补充 Pod 状态到排查</button>
    </template>
    <div class="k-stack">
      <div class="k-row">
        <span>运行阶段 {{ pod.status?.phase || '未知' }}</span>
        <span>
          就绪 {{ condition(pod, 'Ready') === 'True' ? '是' : condition(pod, 'Ready') === 'False' ? '否' : '未知' }}
        </span>
        <span>节点 {{ pod.spec?.nodeName || '尚未分配' }}</span>
      </div>
      <h3>容器运行状态</h3>
      <div v-for="c in pod.status?.containerStatuses" :key="c.name" class="k-line">
        <strong>{{ c.name }}</strong>
        ·
        {{ c.state?.waiting?.reason || c.state?.terminated?.reason || (c.state?.running ? '运行中' : '状态未知') }} ·
        {{ c.ready ? '就绪' : '未就绪' }} · 已重启 {{ c.restartCount }} 次
        <p class="k-meta" v-if="c.lastState?.terminated">
          上次退出 {{ c.lastState.terminated.reason || '原因未上报' }} · 退出码
          {{ c.lastState.terminated.exitCode ?? '未知' }}
        </p>
      </div>
      <p v-if="!logsAllowed" class="k-info">当前命名空间未开放容器日志。可在「权限」中查看授权范围。</p>
      <button
        v-else-if="!logOpen"
        class="sk-btn"
        style="justify-self: start"
        @click="router.push({ name: 'k8s', query: { ...route.query, detail: 'logs' } })"
      >
        查看容器日志
      </button>
      <template v-else>
        <div class="k-row">
          <label>
            容器
            <select v-model="container">
              <option v-for="c in pod.spec?.containers" :key="c.name" :value="c.name">{{ c.name }}</option>
            </select>
          </label>
          <label>
            日志来源
            <select v-model="previous">
              <option :value="false">当前容器</option>
              <option :value="true" :disabled="!running?.restartCount">上次退出的容器</option>
            </select>
          </label>
          <button class="sk-btn" @click="logs.refresh">重新采样</button>
        </div>
        <PanelState v-if="logs.loading.value" kind="loading" title="正在读取容器日志…" />
        <PanelState
          v-else-if="logs.error.value"
          kind="error"
          title="无法读取日志"
          :message="logs.error.value"
          @retry="logs.refresh"
        />
        <template v-else-if="lines.length">
          <p class="k-meta">采样时间 {{ dateLabel(logs.data.value?.sampledAt) }} · {{ lines.length }} 行</p>
          <pre
            class="k-log"
            tabindex="0"
            aria-label="日志行"
          ><span v-for="(line,i) in lines" :key="i">{{i+1}}  {{line}}{{'\n'}}</span></pre>
          <div v-if="canAdd" class="k-row">
            <label>
              起始行
              <input v-model.number="first" type="number" min="1" :max="lines.length" />
            </label>
            <label>
              结束行
              <input v-model.number="last" type="number" :min="first" :max="lines.length" />
            </label>
            <button class="sk-btn" :disabled="!valid" @click="evidence('log')">补充所选日志到排查</button>
            <span class="k-meta">每次最多 30 行</span>
          </div>
        </template>
        <p v-else class="k-info">此次采样没有日志行。</p>
      </template>
    </div>
  </PanelCard>
</template>

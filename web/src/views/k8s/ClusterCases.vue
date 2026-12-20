<script setup lang="ts">
import { ref, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { type Cluster, listCases, getCase, removeEvidence } from '@/api/k8s'
import { k8sCaseChat } from '@/utils/resourceChat'
import { toErrorText } from '@/api/http'
import { ElMessageBox } from '@/plugins/element-plus'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import { useK8sRead } from './useK8sRead'
import { dateLabel } from './kubeObjects'
const p = defineProps<{ cluster: Cluster; namespace: string }>()
const route = useRoute(),
  router = useRouter(),
  error = ref(''),
  busy = ref(false)
const cases = useK8sRead(
  (s) => listCases(p.cluster.id, p.namespace, s),
  () => [p.cluster.id, p.namespace],
)
const selected = computed(() => Number(route.query.case) || 0)
const detail = useK8sRead(
  (s) => (selected.value ? getCase(p.cluster.id, selected.value, s) : Promise.resolve(null)),
  () => [selected.value, p.cluster.id, p.namespace],
)
const current = computed(() => (detail.data.value?.namespace === p.namespace ? detail.data.value : null))
function choose(id: number) {
  error.value = ''
  void router.push({
    name: 'k8s',
    query: { cluster: p.cluster.id, ns: p.namespace, tab: 'cases', case: id || undefined },
  })
}
async function discard(id: number) {
  const c = current.value
  if (!c || busy.value) return
  try {
    await ElMessageBox.confirm('从本次排查移除这份材料？', '移除证据')
  } catch {
    return
  }
  busy.value = true
  error.value = ''
  try {
    await removeEvidence(p.cluster.id, c.id, id)
    if (selected.value === c.id) detail.refresh()
  } catch (e) {
    error.value = toErrorText(e)
  } finally {
    busy.value = false
  }
}
function discuss() {
  const c = current.value
  if (!c) return
  void router.push(
    k8sCaseChat({ clusterId: p.cluster.id, caseId: c.id, namespace: p.namespace, name: c.name, uid: c.uid }),
  )
}
</script>
<template>
  <PanelState v-if="cases.loading.value" kind="loading" title="正在读取排查记录…" />
  <PanelState
    v-else-if="cases.error.value"
    kind="error"
    title="无法读取排查记录"
    :message="cases.error.value"
    @retry="cases.refresh"
  />
  <div v-else class="k-stack">
    <PanelCard v-if="!selected" title="排查记录" flush>
      <div class="k-wrap" role="region" aria-label="排查记录" tabindex="0">
        <table v-if="cases.data.value?.length" class="k-table">
          <thead>
            <tr>
              <th>编号</th>
              <th>工作负载</th>
              <th>故障开始时间</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="c in cases.data.value" :key="c.id">
              <td>#{{ c.id }}</td>
              <td>{{ c.name }}</td>
              <td>{{ dateLabel(c.windowStart) }}</td>
              <td><button class="k-link" @click="choose(c.id)">查看证据</button></td>
            </tr>
          </tbody>
        </table>
        <p v-else class="k-empty">
          还没有排查记录。打开工作负载，选择 Pod 状态、日志片段或事件，再点「补充到排查」。
        </p>
      </div>
    </PanelCard>
    <template v-else>
      <div><button class="k-link" @click="choose(0)">‹ 排查记录</button></div>
      <PanelState v-if="detail.loading.value" kind="loading" title="正在核对可见证据…" />
      <PanelState
        v-else-if="detail.error.value || !current"
        kind="error"
        title="无法读取本次排查"
        :message="detail.error.value || '请确认集群、命名空间和访问权限。'"
        @retry="detail.refresh"
      />
      <PanelCard
        v-else
        :title="'本次排查证据 · #' + current.id"
        :hint="cluster.name + ' / ' + namespace + ' / ' + current.name"
      >
        <template #actions>
          <button class="sk-btn sk-btn-ai" :disabled="!current.entries.length" @click="discuss">
            {{ current.sessionId ? '继续 AI 排查' : '带入 AI 排查' }}
          </button>
        </template>
        <p class="k-meta">故障开始 {{ dateLabel(current.windowStart) }} · {{ current.entries.length }} 份可见证据</p>
        <details v-for="entry in current.entries" :key="entry.id" class="k-line">
          <summary>
            {{ entry.kind === 'log' ? '日志片段' : entry.kind === 'event' ? '事件' : 'Pod 状态' }} ·
            {{ entry.name }} · {{ dateLabel(entry.sampledAt) }}
          </summary>
          <p class="k-meta">{{ entry.source }}</p>
          <pre class="k-log">{{ entry.text }}</pre>
          <button class="k-link" :disabled="busy" @click="discard(entry.id)">移除这份证据</button>
        </details>
        <p v-if="!current.entries.length" class="k-info">此记录暂时没有可读取的材料。</p>
        <p v-if="error" class="k-warn" role="alert">{{ error }}</p>
      </PanelCard>
    </template>
  </div>
</template>

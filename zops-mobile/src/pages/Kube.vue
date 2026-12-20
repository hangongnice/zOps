<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Frame from '../components/Frame.vue'
import Row from '../components/Row.vue'
import I from '../components/I.vue'
import { api, useLoad } from '../lib/state'
import { same, when } from '../lib/rules'
import type { Cluster, KubeObject } from '../lib/opsModels'
import { routeId } from '../lib/entityId'
const router = useRouter(),
  id = routeId(useRoute().params.id),
  base = '/k8s/clusters'
const namespace = ref(''),
  kind = ref('pods'),
  q = ref(''),
  pod = ref<KubeObject>(),
  container = ref(''),
  previous = ref(false)
const kinds = [
  ['pods', 'Pod'],
  ['deployments', 'Deployment'],
  ['statefulsets', 'StatefulSet'],
  ['daemonsets', 'DaemonSet'],
  ['services', '服务'],
  ['events', '事件'],
  ['nodes', '节点']
]
const clusters = useLoad(async () => {
  const list = await api().get<Cluster[]>(base)
  const selected = list.find((t) => same(t.id, id))
  if (id && !selected) throw Error('集群已移除或不可访问')
  const permissions = selected?.logsEnabled
    ? await api().get<{ namespace: string; logsEnabled: boolean }[]>(base + '/' + id + '/permissions')
    : []
  return { list, selected, permissions }
})
const current = computed(() => clusters.data.value?.selected)
const canLog = computed(
  () =>
    current.value?.logsEnabled &&
    clusters.data.value?.permissions.some((p) => p.namespace === namespace.value && p.logsEnabled)
)
const choices = computed(() =>
  kinds.filter(([k]) => (k === 'nodes' ? current.value?.canViewNodes : current.value?.namespaces.length))
)
const inventory = useLoad(async () => {
  const c = current.value,
    ns = namespace.value,
    k = kind.value
  if (!c || !choices.value.some(([v]) => k === v)) return []
  if (k !== 'nodes' && !c.namespaces.includes(ns)) throw Error('未开放此命名空间')
  const r = await api().get<{ items: KubeObject[] }>(
    base + '/' + id + '/resources/' + k + (k === 'nodes' ? '' : '?namespace=' + encodeURIComponent(ns)),
    45000
  )
  return r.items.filter((v) => k === 'nodes' || v.metadata.namespace === ns)
}, false)
const objects = computed(
  () =>
    inventory.data.value?.filter((x) =>
      [x.metadata.name, x.spec?.nodeName, x.message, x.reason]
        .join(' ')
        .toLowerCase()
        .includes(q.value.trim().toLowerCase())
    ) || []
)
const details = useLoad(async () => {
  const p = pod.value
  if (
    !p ||
    kind.value !== 'pods' ||
    !canLog.value ||
    p.metadata.namespace !== namespace.value ||
    !p.metadata.uid ||
    !p.spec?.containers?.some((c) => c.name === container.value)
  )
    throw Error('当前对象或日志权限已变化')
  const params = new URLSearchParams({
    namespace: namespace.value,
    pod: p.metadata.name,
    uid: p.metadata.uid,
    container: container.value,
    previous: String(previous.value)
  })
  return api().get<{ text: string; sampledAt: string }>(base + '/' + id + '/logs?' + params, 60000)
}, false)
watch(current, (c) => {
  if (!c) return
  if (!c.namespaces.includes(namespace.value)) namespace.value = c.namespaces[0] || ''
  if (!choices.value.some(([k]) => kind.value === k)) kind.value = choices.value[0]?.[0] || ''
})
watch([current, namespace, kind], () => {
  q.value = ''
  pod.value = undefined
  void inventory.refresh()
})
function openLog(item: KubeObject) {
  if (item.metadata.uid === pod.value?.metadata.uid) {
    pod.value = undefined
    return
  }
  pod.value = item
  previous.value = false
  container.value = item.spec?.containers?.[0]?.name || ''
  void details.refresh()
}
function describe(v: KubeObject) {
  if (kind.value === 'events') return v.type || '事件'
  if (kind.value === 'services') return v.spec?.type || '服务'
  if (kind.value === 'pods') return v.status?.phase || '状态未知'
  if (kind.value === 'nodes')
    return v.status?.conditions?.find((c) => c.type === 'Ready')?.status === 'True' ? '就绪' : '未就绪'
  const want = kind.value === 'daemonsets' ? v.status?.desiredNumberScheduled : v.spec?.replicas
  const ready = kind.value === 'daemonsets' ? v.status?.numberReady : v.status?.readyReplicas
  return (ready ?? '—') + ' / ' + (want ?? '—') + ' 就绪'
}
function refresh() {
  pod.value = undefined
  void clusters.refresh()
}
</script>
<template>
  <Frame
    :title="current?.name || 'Kubernetes'"
    :loading="clusters.loading.value || inventory.loading.value"
    :refresh="refresh"
    :error="clusters.error.value || inventory.error.value"
  >
    <div class="card group" v-if="!id">
      <Row
        v-for="c in clusters.data.value?.list"
        :key="c.id"
        :title="c.name"
        icon="hexagon"
        :sub="c.namespaces.length + ' 个命名空间'"
        @click="router.push('/kube/' + c.id)"
      />
      <p class="empty" v-if="clusters.data.value && !clusters.data.value.list.length">当前账号暂无可见集群</p>
    </div>
    <template v-if="current">
      <div class="ops-title"><I name="hexagon" />集群 #{{ id }} · 只读查看</div>
      <div class="grid two">
        <label
          >资源类型<select v-model="kind">
            <option v-for="[k, n] in choices" :value="k">{{ n }}</option>
          </select></label
        >
        <label v-if="kind !== 'nodes'"
          >命名空间<select v-model="namespace">
            <option v-for="ns in current.namespaces">{{ ns }}</option>
          </select></label
        >
      </div>
      <div class="sp" />
      <label class="search"
        ><I name="search" /><input
          v-model="q"
          type="search"
          placeholder="搜索名称、节点或事件"
          aria-label="搜索集群资源"
      /></label>
      <div class="head">
        <b>{{ kind === 'nodes' ? '集群节点' : namespace }} · {{ objects.length }} 项</b
        ><small v-if="kind === 'pods' && !canLog">未开放容器日志</small>
      </div>
      <div class="ops-list">
        <article class="card" v-for="v in objects" :key="v.metadata.uid">
          <div class="between">
            <strong>{{ v.metadata.name }}</strong
            ><span class="badge" :class="{ amber: v.type === 'Warning' || v.status?.phase === 'Pending' }">{{
              describe(v)
            }}</span>
          </div>
          <p class="sub">
            {{ when(v.eventTime || v.lastTimestamp || v.metadata.creationTimestamp) }} {{ v.spec?.nodeName }}
          </p>
          <p v-if="v.reason || v.message">{{ v.reason }} · {{ v.message }}</p>
          <p v-if="v.spec?.clusterIP">
            {{ v.spec.clusterIP }} · {{ v.spec.ports?.map((p) => p.port + '/' + p.protocol).join('、') }}
          </p>
          <p class="sub" v-for="c in v.spec?.template?.spec?.containers">{{ c.name }} · {{ c.image }}</p>
          <p v-for="c in v.status?.containerStatuses">
            {{ c.name }} · {{ c.ready ? '就绪' : c.state?.waiting?.reason || '未就绪' }} · 重启
            {{ c.restartCount }} 次
          </p>
          <button
            v-if="kind === 'pods' && canLog && v.spec?.containers?.length"
            class="link"
            @click="openLog(v)"
          >
            {{ pod?.metadata.uid === v.metadata.uid ? '收起日志' : '容器日志' }}
          </button>
          <section class="stack" v-if="pod?.metadata.uid === v.metadata.uid && pod && canLog">
            <label
              >容器<select aria-label="选择容器" v-model="container" @change="details.refresh()">
                <option v-for="c in v.spec?.containers">{{ c.name }}</option>
              </select></label
            >
            <div class="between">
              <label class="check"
                ><input v-model="previous" type="checkbox" @change="details.refresh()" />上次运行</label
              >
              <button class="link" @click="details.refresh()" :disabled="details.loading.value">
                刷新日志
              </button>
            </div>
            <p v-if="details.loading.value" class="sub">正在读取…</p>
            <p v-if="details.error.value" class="chip warn">{{ details.error.value }}</p>
            <template v-if="details.data.value"
              ><small>{{ when(details.data.value.sampledAt) }}</small>
              <pre class="trace">{{ details.data.value.text || '暂无日志' }}</pre>
            </template>
          </section>
        </article>
        <p v-if="!objects.length && !inventory.loading.value && !inventory.error.value" class="empty">
          当前范围没有匹配的资源
        </p>
      </div>
    </template>
  </Frame>
</template>

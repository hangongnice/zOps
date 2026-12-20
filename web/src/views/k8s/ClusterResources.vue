<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, type LocationQueryRaw } from 'vue-router'
import {
  resources,
  workloadKinds,
  type Cluster,
  type EvidenceInput,
  type Kind,
  type KubeObject,
  type Permission,
} from '@/api/k8s'
import { toErrorText } from '@/api/http'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PodDetail from './PodDetail.vue'
import AddEvidence from './AddEvidence.vue'
import { useK8sRead } from './useK8sRead'
import { typeNames, counts, condition, dateLabel, owner, podsFor, readyCounts, sliceEndpoints, type Workload } from './kubeObjects'
const p = defineProps<{ cluster: Cluster; namespace: string; tab: string; permission?: Permission }>()
const emit = defineEmits<{ navigate: [LocationQueryRaw] }>()
const route = useRoute(),
  search = ref(''),
  abnormal = ref(false),
  evidence = ref<EvidenceInput | null>(null)
const uid = computed(() => String(route.query.uid || '')),
  podUid = computed(() => String(route.query.pod || ''))
const labels: Record<Kind, string> = {
  ...typeNames,
  replicasets: 'ReplicaSet',
  pods: 'Pod',
  events: '事件',
  nodes: '节点',
  services: '服务',
  endpointslices: '服务端点',
}
const kinds = computed<Kind[]>(() => {
  switch (p.tab) {
    case 'overview':
      return [...workloadKinds, 'pods', 'services', 'events', ...(p.cluster.canViewNodes ? ['nodes' as const] : [])]
    case 'nodes':
      return p.cluster.canViewNodes ? (uid.value ? ['nodes', 'pods'] : ['nodes']) : []
    case 'workloads':
      return uid.value ? [...workloadKinds, 'pods', 'replicasets', 'events'] : [...workloadKinds]
    case 'services':
      return uid.value ? ['services', 'endpointslices', 'pods'] : ['services', 'endpointslices']
    case 'events':
      return podUid.value ? ['events', 'pods'] : ['events']
    default:
      return []
  }
})
const listing = useK8sRead(
  async (signal) => {
    const replies = await Promise.all(
      kinds.value.map(async (kind) => {
        try {
          return { kind, items: await resources(p.cluster.id, p.namespace, kind, signal) }
        } catch (e) {
          return { kind, error: toErrorText(e) }
        }
      }),
    )
    const data: Partial<Record<Kind, KubeObject[]>> = {},
      errors: string[] = []
    for (const r of replies) {
      if (r.items) data[r.kind] = r.items
      else errors.push(labels[r.kind] + ' · ' + r.error)
    }
    return { data, errors }
  },
  () => [p.cluster.id, p.namespace, kinds.value],
)
const rows = computed(() => listing.data.value?.data || {})
const works = computed<Workload[]>(() =>
  workloadKinds.flatMap((kind) => (rows.value[kind] || []).map((object) => ({ kind, object }))),
)
const knownWorks = computed(() => workloadKinds.every((k) => rows.value[k] !== undefined))
const work = computed(() => works.value.find((w) => w.object.metadata.uid === uid.value))
const filtered = computed(() =>
  works.value.filter(
    (w) => w.object.metadata.name.includes(search.value) && (!abnormal.value || counts(w)[0] < counts(w)[1]),
  ),
)
const node = computed(() => rows.value.nodes?.find((n) => n.metadata.uid === uid.value))
const service = computed(() => rows.value.services?.find((s) => s.metadata.uid === uid.value))
const podRows = computed(() => {
  if (work.value) return podsFor(work.value, rows.value.replicasets || [], rows.value.pods || [])
  if (node.value) return rows.value.pods?.filter((r) => r.spec?.nodeName === node.value?.metadata.name) || []
  if (service.value) {
    const ids = new Set(endpoints.value.map(e => e.targetRef?.uid))
    return rows.value.pods?.filter(r => ids.has(r.metadata.uid)) || []
  }
  return []
})
const pod = computed(() =>
  (p.tab === 'events' ? rows.value.pods : podRows.value)?.find((r) => r.metadata.uid === podUid.value),
)
const events = computed(() => {
  const ids = new Set([uid.value, ...podRows.value.map((r) => r.metadata.uid)])
  if (work.value?.kind === 'deployments')
    for (const rs of rows.value.replicasets || []) if (owner(rs.metadata)?.uid === uid.value) ids.add(rs.metadata.uid)
  return (
    rows.value.events?.filter(
      (e) =>
        (p.tab === 'events' || ids.has(e.involvedObject?.uid || '')) && (!abnormal.value || e.type === 'Warning'),
    ) || []
  )
})
const endpoints = computed(() =>
  service.value ? sliceEndpoints(service.value, rows.value.endpointslices || []) : [],
)
function open(id?: string, pod?: string) {
  emit('navigate', { tab: p.tab, uid: id, pod })
}
function scope(tab: string) {
  emit('navigate', { tab })
}
function addEvent(e: KubeObject) {
  evidence.value = { kind: 'event', name: e.metadata.name, uid: e.metadata.uid }
}
function eventTarget(e: KubeObject): LocationQueryRaw | undefined {
  const object = e.involvedObject
  if (!object?.uid) return
  if (object.kind === 'Pod') return { tab: 'events', pod: object.uid }
  if (object.kind === 'Service') return { tab: 'services', uid: object.uid }
  if (object.kind === 'Node' && p.cluster.canViewNodes) return { tab: 'nodes', uid: object.uid }
  if (Object.values(typeNames).includes(object.kind ?? '')) return { tab: 'workloads', uid: object.uid }
}
function viewEventObject(e: KubeObject) {
  const target = eventTarget(e)
  if (target) emit('navigate', target)
}
function added(id: number) {
  evidence.value = null
  emit('navigate', { tab: 'cases', case: id })
}
const endpointCount = computed(() => rows.value.endpointslices
  ? readyCounts(rows.value.endpointslices)
  : () => '—')
</script>
<template>
  <div class="k-stack">
    <p v-if="tab === 'nodes' && !cluster.canViewNodes" class="k-info">
      当前连接未开放集群级节点读取。请在「权限」中查看授权范围。
    </p>
    <PanelState v-else-if="listing.loading.value" kind="loading" title="正在读取集群资源…" />
    <template v-else>
      <PanelState
        v-if="listing.data.value?.errors.length"
        kind="error"
        title="部分资源未能读取"
        :message="listing.data.value.errors.join('；')"
        @retry="listing.refresh"
      />
      <template v-if="tab === 'overview'">
        <PanelCard title="资源概览" :hint="namespace">
          <div class="k-stats">
            <button
              v-for="item in [
                { tab: 'workloads', label: '工作负载', count: knownWorks ? works.length : '—' },
                { tab: 'services', label: '服务', count: rows.services?.length ?? '—' },
                {
                  tab: 'events',
                  label: '警告事件',
                  count: rows.events?.filter((e) => e.type === 'Warning').length ?? '—',
                },
                ...(cluster.canViewNodes
                  ? [{ tab: 'nodes', label: '集群节点', count: rows.nodes?.length ?? '—' }]
                  : []),
              ]"
              :key="item.tab"
              class="k-stat"
              @click="scope(item.tab)"
            >
              {{ item.label }}
              <strong>{{ item.count }}</strong>
            </button>
          </div>
        </PanelCard>
        <PanelCard title="工作负载就绪情况">
          <div
            v-for="w in works.filter((w) => counts(w)[0] < counts(w)[1])"
            :key="w.object.metadata.uid"
            class="k-row k-line"
          >
            <button class="k-link" @click="emit('navigate', { tab: 'workloads', uid: w.object.metadata.uid })">
              {{ w.object.metadata.name }}
            </button>
            <span>{{ counts(w)[0] }} / {{ counts(w)[1] }} 个副本已就绪</span>
          </div>
          <p v-if="knownWorks && !works.some((w) => counts(w)[0] < counts(w)[1])" class="k-info">
            当前命名空间没有副本数不足的工作负载。
          </p>
        </PanelCard>
      </template>
      <template v-else>
        <div v-if="uid || podUid" class="k-row">
          <button class="k-link" @click="open()">
            ‹ 返回{{
              tab === 'workloads' ? '工作负载' : tab === 'services' ? '服务' : tab === 'events' ? '事件' : '节点'
            }}列表
          </button>
          <button v-if="podUid && uid" class="k-link" @click="open(uid)">‹ 返回资源详情</button>
        </div>
        <PodDetail
          v-if="pod"
          :key="pod.metadata.uid"
          :cluster="cluster"
          :namespace="namespace"
          :pod="pod"
          :logs-allowed="!!permission?.logsEnabled && cluster.logsEnabled"
          :can-add="!!work"
          @add="evidence = $event"
        />
        <p v-else-if="podUid" class="k-info">当前范围内无法定位这项 Pod。请刷新资源列表检查 Pod 是否已被替换。</p>
        <template v-else-if="!uid">
          <PanelCard v-if="tab === 'workloads'" title="工作负载" flush>
            <template #actions>
              <label>
                <input v-model="abnormal" type="checkbox" />
                仅看副本不足
              </label>
              <input v-model.trim="search" type="search" placeholder="按名称搜索" aria-label="搜索工作负载" />
            </template>
            <div class="k-wrap" role="region" aria-label="工作负载" tabindex="0">
              <table class="k-table">
                <thead>
                  <tr>
                    <th>名称</th>
                    <th>类型</th>
                    <th>就绪 / 期望</th>
                    <th>创建时间</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="w in filtered" :key="w.object.metadata.uid">
                    <td>
                      <button class="k-link" @click="open(w.object.metadata.uid)">
                        {{ w.object.metadata.name }}
                      </button>
                    </td>
                    <td>{{ typeNames[w.kind] }}</td>
                    <td>
                      <button class="k-link" @click="open(w.object.metadata.uid)">{{ counts(w).join(' / ') }}</button>
                    </td>
                    <td>{{ dateLabel(w.object.metadata.creationTimestamp) }}</td>
                  </tr>
                </tbody>
              </table>
              <p v-if="knownWorks && !filtered.length" class="k-empty">没有符合当前条件的工作负载。</p>
            </div>
          </PanelCard>
          <PanelCard v-if="tab === 'nodes' && rows.nodes" title="集群节点" flush>
            <div class="k-wrap" role="region" aria-label="节点列表" tabindex="0">
              <table class="k-table">
                <thead>
                  <tr>
                    <th>节点名称</th>
                    <th>就绪状态</th>
                    <th>调度</th>
                    <th>地址</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="n in rows.nodes" :key="n.metadata.uid">
                    <td>
                      <button class="k-link" @click="open(n.metadata.uid)">{{ n.metadata.name }}</button>
                    </td>
                    <td>
                      {{
                        condition(n, 'Ready') === 'True'
                          ? '就绪'
                          : condition(n, 'Ready') === 'False'
                            ? '未就绪'
                            : '未知'
                      }}
                    </td>
                    <td>{{ n.spec?.unschedulable ? '已暂停' : '允许' }}</td>
                    <td>{{ n.status?.addresses?.map((a) => a.address).join('、') || '—' }}</td>
                  </tr>
                </tbody>
              </table>
              <p v-if="!rows.nodes.length" class="k-empty">集群未返回节点。</p>
            </div>
          </PanelCard>
          <PanelCard v-if="tab === 'services' && rows.services" title="服务" flush>
            <div class="k-wrap" role="region" aria-label="服务列表" tabindex="0">
              <table class="k-table">
                <thead>
                  <tr>
                    <th>名称</th>
                    <th>类型</th>
                    <th>集群 IP</th>
                    <th>可用端点</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="s in rows.services" :key="s.metadata.uid">
                    <td>
                      <button class="k-link" @click="open(s.metadata.uid)">{{ s.metadata.name }}</button>
                    </td>
                    <td>{{ s.spec?.type || '—' }}</td>
                    <td>{{ s.spec?.clusterIP || '—' }}</td>
                    <td>{{ endpointCount(s) }}</td>
                  </tr>
                </tbody>
              </table>
              <p v-if="!rows.services.length" class="k-empty">当前命名空间没有服务。</p>
            </div>
          </PanelCard>
        </template>
        <template v-else>
          <PanelCard v-if="work" :title="work.object.metadata.name" :hint="typeNames[work.kind] + ' · ' + namespace">
            <template #actions>
              <button
                v-if="work.kind === 'deployments' && cluster.canWrite && permission?.canWrite"
                class="sk-btn"
                :disabled="!cluster.managedEnabled"
                :title="cluster.managedEnabled ? '调整此应用的目标副本数' : '当前服务未启用托管操作'"
                @click="emit('navigate', { tab: 'audit', scale: work.object.metadata.uid })"
              >
                调整副本数
              </button>
            </template>
            <div class="k-row">
              <span>已就绪 {{ counts(work)[0] }} / {{ counts(work)[1] }}</span>
              <span>创建时间 {{ dateLabel(work.object.metadata.creationTimestamp) }}</span>
            </div>
            <p v-for="c in work.object.spec?.template?.spec?.containers" :key="c.name" class="k-meta">
              {{ c.name }} · {{ c.image }}
            </p>
          </PanelCard>
          <PanelCard v-else-if="node" :title="node.metadata.name" hint="节点状态">
            <template #actions>
              <button type="button" class="sk-btn" :disabled="!cluster.managedEnabled || !cluster.canCreateWorkloads || !permission?.canCreateWorkloads" @click="emit('navigate', { tab: 'workloads', deploy: '1', node: node.metadata.name })">在此节点运行</button>
            </template>
            <p v-for="c in node.status?.conditions" :key="c.type" class="k-line">
              {{ c.type }} · {{ c.status }} · {{ c.message || c.reason || '—' }}
            </p>
          </PanelCard>
          <PanelCard v-else-if="service" :title="service.metadata.name" hint="服务与端点">
            <p>
              入口 {{ service.spec?.clusterIP || '—' }} ·
              {{
                service.spec?.ports
                  ?.map(
                    (port) => port.port + ' → ' + (port.targetPort || port.port) + ' / ' + (port.protocol || 'TCP'),
                  )
                  .join('、') || '未声明端口'
              }}
            </p>
            <p class="k-meta">
              Pod 选择条件
              {{
                Object.entries(service.spec?.selector || {})
                  .map(([k, v]) => k + '=' + v)
                  .join('，') || '未配置'
              }}
            </p>
            <p v-for="(e, i) in endpoints" :key="e.slice + i" class="k-line">
              {{ e.addresses?.join('、') }} ·
              {{
                e.conditions?.ready === false ? '未就绪' : e.conditions?.ready === true ? '就绪' : '就绪状态未上报'
              }}
              · {{ e.targetRef?.name || '未关联 Pod' }}
            </p>
            <p v-if="rows.endpointslices && !endpoints.length" class="k-info">
              没有关联端点。可核对服务的 Pod 选择条件与目标 Pod 标签。
            </p>
          </PanelCard>
          <p v-else class="k-info">当前范围内无法读取这个资源。请返回列表重新选择。</p>
          <PanelCard v-if="(node || work || service) && rows.pods" title="关联 Pod" :hint="namespace" flush>
            <div class="k-wrap" role="region" aria-label="关联 Pod" tabindex="0">
              <table class="k-table">
                <thead>
                  <tr>
                    <th>Pod</th>
                    <th>运行阶段</th>
                    <th>就绪状态</th>
                    <th>所在节点</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="item in podRows" :key="item.metadata.uid">
                    <td>
                      <button class="k-link" @click="open(uid, item.metadata.uid)">{{ item.metadata.name }}</button>
                    </td>
                    <td>{{ item.status?.phase || '未知' }}</td>
                    <td>
                      {{
                        condition(item, 'Ready') === 'True'
                          ? '就绪'
                          : condition(item, 'Ready') === 'False'
                            ? '未就绪'
                            : '未知'
                      }}
                    </td>
                    <td>{{ item.spec?.nodeName || '尚未分配' }}</td>
                  </tr>
                </tbody>
              </table>
              <p v-if="!podRows.length && !listing.data.value?.errors.length" class="k-empty">
                当前命名空间没有关联的 Pod。
              </p>
            </div>
          </PanelCard>
        </template>
        <PanelCard
          v-if="!podUid && (tab === 'events' || work) && rows.events"
          :title="work ? '关联事件' : '事件'"
          flush
        >
          <template #actions>
            <label>
              <input v-model="abnormal" type="checkbox" />
              仅看警告
            </label>
          </template>
          <div class="k-wrap" role="region" aria-label="事件列表" tabindex="0">
            <table class="k-table">
              <thead>
                <tr>
                  <th>最近时间</th>
                  <th>类型</th>
                  <th>资源</th>
                  <th>原因与消息</th>
                  <th v-if="work">操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="e in events" :key="e.metadata.uid">
                  <td>
                    {{
                      dateLabel(
                        e.series?.lastObservedTime ||
                          e.lastTimestamp ||
                          e.eventTime ||
                          e.firstTimestamp ||
                          e.metadata.creationTimestamp,
                      )
                    }}
                  </td>
                  <td>{{ e.type === 'Warning' ? '警告' : e.type === 'Normal' ? '普通' : e.type || '—' }}</td>
                  <td>
                    <button v-if="eventTarget(e)" class="k-link" @click="viewEventObject(e)">
                      {{ e.involvedObject?.name }}
                    </button>
                    <span v-else>{{ e.involvedObject?.name || '—' }}</span>
                  </td>
                  <td>{{ e.reason }} · {{ e.message }}</td>
                  <td v-if="work"><button class="k-link" @click="addEvent(e)">补充到排查</button></td>
                </tr>
              </tbody>
            </table>
            <p v-if="!events.length" class="k-empty">没有符合条件的事件。</p>
          </div>
        </PanelCard>
      </template>
    </template>
    <AddEvidence
      v-if="work && evidence"
      :id="cluster.id"
      :namespace="namespace"
      :workload="work"
      :evidence="evidence"
      @close="evidence = null"
      @added="added"
    />
  </div>
</template>
<style scoped>
.k-stat {
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  color: var(--text-muted);
  text-align: left;
  padding: 12px;
  cursor: pointer;
}
.k-stat:hover {
  background: var(--bg-hover);
}
</style>

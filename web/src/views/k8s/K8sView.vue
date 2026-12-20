<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter, type LocationQueryRaw } from 'vue-router'
import { listClusters, getPermissions, type Cluster } from '@/api/k8s'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'
import { useResourceScope } from '@/composables/useResourceScope'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import PanelState from '@/components/panel/PanelState.vue'
import ClusterDirectory from './ClusterDirectory.vue'
import HostInstallation from './HostInstallation.vue'
import ClusterResources from './ClusterResources.vue'
import ClusterChanges from './ClusterChanges.vue'
import ClusterInstall from './ClusterInstall.vue'
import ClusterCases from './ClusterCases.vue'
import WorkloadAiPanel from './WorkloadAiPanel.vue'
import { useK8sRead } from './useK8sRead'
import './k8s.css'

const route = useRoute(),
  router = useRouter()
const { activeTeamId } = useActiveTeam()
const { personal } = useEdition()
const { scope, scopeKey } = useResourceScope()
const id = computed(() => Number(route.query.cluster) || 0)
const selectedTab = computed(() => String(route.query.tab || 'overview'))
const {
  data: visibleClusters,
  error,
  loading,
  refresh,
} = useK8sRead(listClusters, () => [activeTeamId.value, personal.value])
const clusters = computed(() =>
  visibleClusters.value?.filter((c) => personal.value || !activeTeamId.value || c.teamId === activeTeamId.value),
)
const cluster = computed(() => clusters.value?.find((c) => c.id === id.value))
const ns = computed(() => {
  const names = cluster.value?.namespaces ?? []
  if (route.query.ns) return names.includes(String(route.query.ns)) ? String(route.query.ns) : ''
  return names[0] || ''
})
const permission = useK8sRead(
  async (signal) => (cluster.value ? await getPermissions(cluster.value.id, signal) : []),
  () => cluster.value?.id,
)
const access = computed(() => permission.data.value?.find((x) => x.namespace === ns.value))
const tabs = computed(() => [
  { key: 'overview', label: '概览' },
  { key: 'nodes', label: '节点', disabled: !cluster.value?.canViewNodes },
  { key: 'workloads', label: '工作负载' },
  { key: 'services', label: '服务' },
  { key: 'events', label: '事件' },
  { key: 'cases', label: 'AI 排查' },
  { key: 'audit', label: '变更与审计' },
  { key: 'permissions', label: '权限' },
])
const tab = computed(() => (tabs.value.some((t) => t.key === selectedTab.value) ? selectedTab.value : 'workloads'))
const installing = computed(() => selectedTab.value === 'install')
const creating = computed(() => installing.value && route.query.new === '1' && !route.query.job)
// undefined 表示全部可见，null 只匹配个人主机。扩大候选主机范围时保留原有的团队任务边界。
const installTeam = computed(() => {
  if (personal.value || (creating.value && scope.value === 'all')) return undefined
  if (scope.value === 'private') return null
  return activeTeamId.value ?? undefined
})
function navigate(to: LocationQueryRaw) {
  const query = scope.value === 'all' || to.cluster || to.connect ? to : { scope: scope.value, ...to }
  void router.push({ name: 'k8s', query })
}
function select(c?: Cluster) {
  navigate(c ? { cluster: c.id, ns: c.namespaces[0], tab: 'overview' } : {})
}
function changeTab(t: string) {
  if (cluster.value) navigate({ cluster: id.value, ns: ns.value, tab: t })
}
</script>
<template>
  <div class="sk-page kube-page">
    <ResourceHeading :title="installing ? (creating ? '创建集群' : '安装任务') : cluster ? 'K8s 管理' : '集群管理'">
      <template #meta>
        <span v-if="!personal && !cluster && (!installing || creating)">个人主机可用于安装 K3s。接入已有集群需先选择有权限的团队。</span>
        {{
          installing
            ? creating ? '选择主机与节点角色，检查条件后安装 K3s' : '查看安装任务与节点进度'
            : cluster
              ? cluster.name + ' · ' + cluster.endpoint
              : '已接入的 Kubernetes 集群'
        }}
      </template>
      <template #actions>
        <button v-if="cluster || installing || id" type="button" class="sk-btn" @click="select()">
          返回集群列表
        </button>
        <template v-if="cluster && !installing">
          <label>
            集群
            <select
              aria-label="切换集群"
              :value="id"
              @change="select(clusters?.find((c) => c.id === Number(($event.target as HTMLSelectElement).value)))"
            >
              <option v-for="c in clusters" :key="c.id" :value="c.id">{{ c.name }}</option>
            </select>
          </label>
          <label v-if="!ns || tab !== 'nodes' || route.query.uid">
            命名空间
            <select
              aria-label="切换命名空间"
              :value="ns"
              @change="navigate({ cluster: id, ns: ($event.target as HTMLSelectElement).value, tab })"
            >
              <option v-if="!ns" value="" disabled>请选择命名空间</option>
              <option v-for="n in cluster.namespaces" :key="n">{{ n }}</option>
            </select>
          </label>
          <button type="button" class="sk-btn" @click="refresh">刷新</button>
        </template>
        <template v-if="!installing && !id">
          <button v-if="!route.query.connect" type="button" class="sk-btn" @click="navigate({ connect: '1' })">
            接入已有集群
          </button>
          <button
            type="button"
            class="sk-btn sk-btn-primary"
            @click="navigate({ tab: 'install', new: '1', stage: 'select' })"
          >
            创建集群
          </button>
          <button type="button" class="sk-btn" @click="navigate({ tab: 'install' })">安装任务</button>
        </template>
      </template>
      <template v-if="cluster && !installing" #tabs>
        <ModuleTabs :model-value="tab" :tabs="tabs" @update:model-value="changeTab" />
      </template>
    </ResourceHeading>
    <PanelState v-if="installing && scope === 'team' && activeTeamId == null" kind="info"
      title="请先选择团队" message="也可以返回集群列表，切换到全部可见或个人资源。" />
    <ClusterInstall
      v-else-if="installing"
      :key="[scopeKey, installTeam].join(':')"
      :team-filter="installTeam"
      @connect="navigate({ connect: '1' })"
    />
    <PanelState v-else-if="loading" kind="loading" title="正在读取集群列表…" />
    <PanelState v-else-if="error" kind="error" title="读取集群失败" :message="error" @retry="refresh" />
    <PanelState v-else-if="id && !cluster" kind="info" title="该集群已移除，或当前账号无法访问。" />
    <template v-else-if="!cluster">
      <HostInstallation v-if="!route.query.connect"
        @install="navigate({ tab: 'install', new: '1', stage: 'select', host: String($event) })"
        @connect="navigate({ connect: '1' })" />
      <ClusterDirectory
        :clusters="clusters || []"
        :open-connect="route.query.connect === '1'"
        @select="select"
        @updated="refresh"
      />
    </template>
    <PanelState
      v-else-if="!ns"
      kind="info"
      title="这个命名空间已移除或未获授权"
      message="请在页头选择当前可见的命名空间。"
    />
    <template v-else>
      <WorkloadAiPanel v-if="tab === 'workloads' || tab === 'audit'" :key="'ai-' + id + '/' + ns + '/' + tab" :cluster="cluster" :namespace="ns" :permission="access" :records-only="tab === 'audit'" />
      <p v-if="permission.error.value" class="k-warn" role="alert">
        {{ permission.error.value }}
        <button class="k-link" @click="permission.refresh">重试读取权限</button>
      </p>
      <ClusterChanges
        v-if="tab === 'audit' || tab === 'permissions'"
        :key="[id, ns, tab].join('/')"
        :cluster="cluster"
        :namespace="ns"
        :tab="tab"
        :permissions="permission.data.value || []"
        @updated="refresh"
      />
      <ClusterCases v-else-if="tab === 'cases'" :key="[id, ns].join('/')" :cluster="cluster" :namespace="ns" />
      <ClusterResources
        v-else
        :key="[id, ns, tab].join('/')"
        :cluster="cluster"
        :namespace="ns"
        :tab="tab"
        :permission="access"
        @navigate="navigate({ cluster: id, ns, ...$event })"
      />
    </template>
  </div>
</template>

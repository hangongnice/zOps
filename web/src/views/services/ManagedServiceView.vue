<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { requestedHost } from '@/composables/useHostRoute'
import { listHosts, type Host } from '@/api/host'
import { toErrorText } from '@/api/http'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'
import HostSetupLink from '@/components/HostSetupLink.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import PanelState from '@/components/panel/PanelState.vue'
import JenkinsPanel from './JenkinsPanel.vue'
import CaddyPanel from './CaddyPanel.vue'

const props = defineProps<{ service: 'jenkins' | 'caddy' }>()
const route = useRoute()
const router = useRouter()
const { activeTeamId } = useActiveTeam()
const { personal } = useEdition()
const hosts = ref<Host[]>([])
const loading = ref(true)
const error = ref('')
const scope = computed(() =>
  personal.value || !activeTeamId.value ? hosts.value : hosts.value.filter((h) => h.teamId === activeTeamId.value),
)
const selected = computed(
  () =>
    scope.value.find((h) => h.id === requestedHost(route.query)) ??
    (requestedHost(route.query) === undefined && scope.value.length === 1 ? scope.value[0] : undefined),
)
async function load() {
  loading.value = true
  error.value = ''
  try {
    const result = await listHosts()
    if (result.code !== 0) throw new Error(result.message || '无法读取主机列表')
    hosts.value = result.data || []
  } catch (e) {
    error.value = toErrorText(e, '无法读取主机列表')
  } finally {
    loading.value = false
  }
}
function navigate(host: string) {
  void router.push({ query: { ...route.query, host, hostId:undefined } })
}
onMounted(load)
</script>

<template>
  <div class="sk-page service-page">
    <ResourceHeading :title="props.service === 'jenkins' ? '项目发布' : 'Caddy'">
      <template #meta>{{ props.service === 'jenkins' ? 'Jenkins 构建任务与执行结果' : '管理反向代理站点与服务状态' }}</template>
      <template #actions>
        <HostSelect
          :model-value="selected?.id ?? null"
          :hosts="scope"
          :disabled="loading || !!error || !scope.length"
          :loading="loading"
          placeholder="请选择主机"
          show-host-ip
          @change="navigate(String($event))"
        />
      </template>
      <template v-if="$slots.tabs" #tabs><slot name="tabs" :host-id="selected?.id" /></template>
    </ResourceHeading>
    <PanelState v-if="loading" kind="loading" title="正在读取主机列表…" />
    <PanelState v-else-if="error" kind="error" title="读取主机列表失败" :message="error" @retry="load" />
    <PanelState v-else-if="!scope.length" kind="empty" title="当前范围没有可用主机" message="接入主机后，可管理代理站点和服务状态。" icon="server">
        <HostSetupLink />
      </PanelState>
    <PanelState v-else-if="!selected" kind="info" title="请选择主机" message="在页头选择运行此服务的主机。" />
    <template v-else>
      <JenkinsPanel v-if="props.service === 'jenkins'" :key="selected.id" :host="selected" />
      <CaddyPanel v-else :key="selected.id" :host="selected" />
    </template>
  </div>
</template>

<style scoped>
.service-page {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  /* 滚动容器空间不足时让内容滚动，不能压缩带页签的标题行。 */
  grid-auto-rows: max-content;
  align-content: start;
  gap: 14px;
  min-width: 0;
}
@media (max-width: 600px) {
  .service-page :deep(.resource-actions) { width: 100%; margin-left: 0; }
}
</style>

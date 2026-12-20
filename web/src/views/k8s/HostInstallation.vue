<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { listHosts } from '@/api/host'
import { result } from '@/api/k8s'
import { detectHostInstallation } from '@/api/k8sInstall'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import TeamScopeTabs from '@/components/TeamScopeTabs.vue'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'
import { useResourceScope } from '@/composables/useResourceScope'
import { useK8sRead } from './useK8sRead'
import { hostChoice } from './kubeObjects'

const emit = defineEmits<{ install: [number]; connect: [] }>()
const { activeTeamId } = useActiveTeam()
const { personal } = useEdition()
const { scope, scopeKey, within, selectScope } = useResourceScope()
const selected = ref(0)
const hosts = useK8sRead(() => result(listHosts()), () => [personal.value, activeTeamId.value])
const counts = computed(() => {
  const all = hosts.data.value ?? []
  return {
    all: all.length,
    team: all.filter(h => activeTeamId.value != null && h.teamId === activeTeamId.value).length,
    private: all.filter(h => h.teamId == null).length,
  }
})
const filtered = computed(() => hosts.data.value?.filter(within) ?? [])
const host = computed(() => filtered.value.find(h => h.id === selected.value))
watch(scopeKey, () => { selected.value = 0 }, { flush: 'sync' })
const detection = useK8sRead(async signal => host.value ? await detectHostInstallation(host.value.id, signal) : null, () => host.value?.id)
const titles: Record<string, string> = {
  NOT_INSTALLED: '未检测到 Kubernetes 安装', K3S_SERVER: '已安装 K3s 控制节点', K3S_AGENT: '已安装 K3s 工作节点',
  OTHER_KUBERNETES: '已检测到其他 Kubernetes 安装', UNCERTAIN: '安装状态待核实', OFFLINE: '主机连接失败',
  FORBIDDEN: '无权检测此主机', UNCONFIRMED: '请先确认 SSH 主机指纹',
}
</script>
<template>
  <PanelCard title="主机安装检测">
    <PanelState v-if="hosts.loading.value" kind="loading" title="正在读取主机…" />
    <PanelState v-else-if="hosts.error.value" kind="error" title="无法读取主机" :message="hosts.error.value" @retry="hosts.refresh" />
    <div v-else class="host-picker">
      <TeamScopeTabs :scope="scope" :count="counts" @change="selectScope" />
      <label v-if="filtered.length">选择主机
        <select v-model="selected" aria-label="选择检测主机">
          <option :value="0">请选择主机</option>
          <option v-for="h in filtered" :key="h.id" :value="h.id">
            {{ hostChoice(h, !personal && scope === 'all' ? activeTeamId : undefined) }}
          </option>
        </select>
      </label>
      <p v-else-if="counts.all" class="k-meta" role="status">
        {{ scope === 'private' ? '暂无个人主机' : '当前团队暂无共享主机' }}，可切换到“全部可见”。
      </p>
      <p v-else class="k-meta">暂无可见主机。请先在 <RouterLink :to="{ name: 'hosts' }">主机管理</RouterLink> 登记主机并测试连接。</p>
    </div>
    <template v-if="host">
      <PanelState v-if="detection.loading.value" kind="loading" title="正在只读检测安装状态…" />
      <PanelState v-else-if="detection.error.value" kind="error" title="未能确认安装状态" :message="detection.error.value" @retry="detection.refresh" />
      <div v-else-if="detection.data.value" class="detection-result">
        <p class="k-info">{{ titles[detection.data.value.state] || '安装状态待核实' }} · {{ detection.data.value.message }}</p>
        <button v-if="detection.data.value.state === 'NOT_INSTALLED' && host.canManage" class="sk-btn sk-btn-primary" @click="emit('install', host.id)">在这台主机安装 K3s</button>
        <p v-else-if="detection.data.value.state === 'NOT_INSTALLED'" class="k-meta">当前账号无权在此主机安装，请联系主机管理员。</p>
        <button v-else-if="detection.data.value.state === 'K3S_SERVER'" class="sk-btn" @click="emit('connect')">接入已有集群</button>
        <p v-else-if="detection.data.value.state === 'K3S_AGENT'" class="k-meta">此主机是工作节点，请通过所属集群的控制节点接入管理。</p>
        <p v-else-if="detection.data.value.state === 'OTHER_KUBERNETES'" class="k-meta">请使用现有集群的 API 地址和访问令牌接入管理。</p>
        <RouterLink v-else :to="{ name: 'hosts' }">前往主机管理测试连接与核对权限</RouterLink>
        <button class="k-link" @click="detection.refresh">重新检测</button>
      </div>
    </template>
  </PanelCard>
</template>

<style scoped>
.host-picker, .host-picker label { display: flex; flex-wrap: wrap; align-items: center; gap: 10px 24px; min-width: 0; }
.host-picker label { gap: 8px; flex: 0 1 460px; }
.host-picker select { flex: 1 1 215px; width: 100%; text-overflow: ellipsis; }
.host-picker p { margin: 0; }
.host-picker:has(+ *) { margin-bottom: 14px; }
.detection-result { display: flex; align-items: center; flex-wrap: wrap; gap: 10px 14px; }
.detection-result .k-info { width: 100%; box-sizing: border-box; overflow-wrap: anywhere; }
.detection-result p { margin: 0; }
@media (max-width: 600px) {
  .host-picker :deep(.resource-scope) { width: 100%; justify-content: space-between; gap: 3px; }
  .host-picker :deep(.resource-scope button) { padding-inline: 5px; min-height: 40px; }
  .host-picker label { display: grid; grid-template-columns: minmax(0, 1fr); }
  .host-picker select { min-height: 40px; }
}
</style>

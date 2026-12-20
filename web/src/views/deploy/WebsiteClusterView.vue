<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { listWebsiteClusterDirectory, type WebsiteCluster, type WebsiteClusterDirectory } from '@/api/websiteReleases'
import { toErrorText } from '@/api/http'
import { websiteClusterStatuses as statuses, websiteEntry, websiteReleaseRoute } from '@/utils/websiteCluster'
import { workspaceKey } from '@/utils/workspace'
import HostManagementMasthead from '@/components/panel/HostManagementMasthead.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import WebsiteClusterPanel from '@/components/WebsiteClusterPanel.vue'

const route = useRoute()
const router = useRouter()
const username = localStorage.getItem(workspaceKey('aiops.username'))
const data = ref<WebsiteClusterDirectory | null>(null)
const loading = ref(false)
const error = ref('')
const selectedId = ref('')
const groupId = computed(() => route.query.groupId == null ? null : Number(String(route.query.groupId)))
const choices = computed(() => {
  const names = new Map((data.value?.groups ?? []).map(g => [g.id,g.name]))
  for (const r of data.value?.sites ?? []) names.set(r.site.groupId,r.site.groupName)
  return names
})
const badGroup = computed(() => groupId.value !== null && !choices.value.has(groupId.value))
const visible = computed(() => (data.value?.sites ?? []).filter(r => groupId.value === null || r.site.groupId === groupId.value))
const selected = computed(() => visible.value.find(r => r.site.id === selectedId.value)
  ?? (groupId.value !== null && visible.value.length === 1 ? visible.value[0] : undefined))
const unconfigured = computed(() => (data.value?.groups ?? []).filter(g =>
  (groupId.value === null || groupId.value === g.id) && !data.value?.sites.some(r => r.site.groupId === g.id)))
const emptyScopes = computed(() => (data.value?.contexts ?? []).filter(c => groupId.value === null && c.writable
  && !data.value?.projects.some(p => p.scopeKey === c.scopeKey) && !data.value?.groups.some(g => g.scopeKey === c.scopeKey)))
const hasProject = (scope: string) => data.value?.projects.some(p => p.scopeKey === scope)
const canConfigure = (scope: string) => data.value?.contexts.some(c => c.scopeKey === scope && c.writable)
function releaseHost(g: WebsiteClusterDirectory['groups'][number]) {
  const hint = Number(route.query.host)
  return g.hostIds.includes(hint) ? hint : g.hostId
}
function filter(event: Event) {
  const id = (event.target as HTMLSelectElement).value
  void router.replace({ name:'website-clusters', query:id ? {groupId:id} : {} })
}
watch(groupId, () => { selectedId.value = '' })
let ticket=0
async function refresh() {
  const thisRequest=++ticket
  loading.value=true
  try {
    const res=await listWebsiteClusterDirectory()
    if (ticket!==thisRequest) return
    if (res.code!==0) throw new Error(res.message || '加载网站集群目录失败')
    data.value=res.data; error.value=''
  } catch (e) {
    if (ticket===thisRequest) { error.value=toErrorText(e,'加载网站集群目录失败'); data.value=null }
  } finally { if (ticket===thisRequest) loading.value=false }
}
function updated(site: WebsiteCluster) {
  const row=data.value?.sites.find(r=>r.site.id===site.id)
  if (row) row.site=site
  void refresh()
}
let poll: ReturnType<typeof setInterval>
onMounted(() => {
  void refresh()
  poll=setInterval(() => {
    if (!loading.value && data.value?.sites.some(r=>['REVIEW','QUEUED','DEPLOYING','ACTIVATING','UNKNOWN'].includes(r.site.status))) void refresh()
  },4000)
})
onBeforeUnmount(() => { ++ticket; clearInterval(poll) })
</script>

<template>
  <div class="sk-page wc-directory">
    <HostManagementMasthead title="网站集群" subtitle="管理逻辑集群的统一访问入口、节点验收与发布状态">
      <template #actions>
        <button type="button" class="sk-btn sk-btn-ghost" :disabled="loading" @click="refresh">刷新</button>
      </template>
    </HostManagementMasthead>
    <PanelState v-if="error" kind="error" :message="error" @retry="refresh" />
    <PanelState v-else-if="!data" kind="loading" title="正在读取网站集群…" />
    <template v-else>
      <PanelCard title="统一访问入口">
        <template #actions>
          <select aria-label="筛选逻辑集群" :value="groupId ?? ''" @change="filter">
            <option value="">全部逻辑集群</option>
            <option v-if="badGroup" :value="groupId">原逻辑集群不可用</option>
            <option v-for="[id,label] in choices" :key="id" :value="id">{{ label }}</option>
          </select>
        </template>
        <PanelState v-if="badGroup" kind="blocked" title="无法打开这个逻辑集群" message="集群已删除，或其成员不在同一可见发布空间。" />
        <PanelState v-else-if="!visible.length" kind="empty" :title="groupId ? '该逻辑集群尚无网站入口' : '暂无网站集群入口'" />
        <div v-else class="wc-scroll">
          <table><thead><tr><th>项目</th><th>逻辑集群</th><th>统一访问入口</th><th>状态</th><th>上次确认版本</th><th>节点验收</th><th>操作</th></tr></thead>
            <tbody><tr v-for="r in visible" :key="r.site.id">
              <td>{{ r.projectName }}</td><td>{{ r.site.groupName }}</td>
              <td><a v-if="r.site.activePackageId && websiteEntry(r.site)" :href="websiteEntry(r.site)" target="_blank" rel="noopener noreferrer">{{ websiteEntry(r.site) }}</a><span v-else>{{ websiteEntry(r.site) || '—' }}</span></td>
              <td>{{ statuses[r.site.status] ?? r.site.status }}</td><td>{{ r.activeVersion ?? '尚无' }}</td>
              <td>{{ r.site.operation === 'WITHDRAW' ? '—' : r.site.nodes.filter(n=>n.status==='VERIFIED').length + ' / ' + r.site.nodes.length }}</td>
              <td><button type="button" class="sk-btn sk-btn-ghost" :aria-label="`查看${r.projectName} · ${r.site.groupName}详情`" @click="selectedId=r.site.id">查看详情</button></td>
            </tr></tbody>
          </table>
        </div>
      </PanelCard>
      <template v-if="selected">
        <div class="detail-head"><strong>{{ selected.projectName }} · {{ selected.site.groupName }}</strong>
          <RouterLink v-if="selected.writable && data.groups.some(g=>g.id===selected!.site.groupId)" class="sk-btn sk-btn-primary" :to="websiteReleaseRoute(selected.hostId,selected.site.groupId,selected.site.projectId)">配置发布</RouterLink>
        </div>
        <WebsiteClusterPanel :key="selected.site.id" detail-only :review-only="false"
          :project="{id:selected.site.projectId,name:selected.projectName,scopeKey:selected.scopeKey,kind:'ZIP'}"
          :sites="[selected.site]" :hosts="[]" :packages="[]" :targets="[]" :loading="false" error=""
          :version-labels="{[selected.site.packageId]:selected.requestedVersion ?? selected.site.packageId,...(selected.site.activePackageId ? {[selected.site.activePackageId]:selected.activeVersion ?? selected.site.activePackageId} : {})}"
          :target-labels="selected.targetNames" :username="username" :writable="selected.writable" @updated="updated" />
      </template>
      <PanelCard v-if="unconfigured.length" title="待配置逻辑集群">
        <div v-for="g in unconfigured" :key="g.id" class="wc-row"><div><strong>{{ g.name }}</strong><span>{{ g.hostIds.length }} 台主机</span></div>
          <span v-if="g.hostIds.length<2 || g.hostIds.length>32">需要 2 至 32 台节点</span>
          <span v-else-if="!canConfigure(g.scopeKey)">当前空间只读</span>
          <RouterLink v-else class="sk-btn sk-btn-ghost" :to="websiteReleaseRoute(releaseHost(g),g.id)">{{ hasProject(g.scopeKey) ? '配置发布' : '创建静态 ZIP 项目' }}</RouterLink>
        </div>
      </PanelCard>
      <PanelCard v-if="!badGroup && groupId === null && (!data.groups.length || emptyScopes.length)" title="发布准备">
        <div v-if="!data.groups.length || !data.contexts.length" class="wc-prep-empty">
          <RouterLink v-if="!data.groups.length" class="sk-btn sk-btn-ghost" :to="{name:'groups'}">管理逻辑集群</RouterLink>
          <span v-if="!data.contexts.length">当前账号没有可见的发布主机。</span>
        </div>
        <div v-for="c in emptyScopes" :key="c.scopeKey" class="wc-row"><span>{{ c.hostName }}</span>
          <RouterLink class="sk-btn sk-btn-ghost" :to="websiteReleaseRoute(c.hostId)">创建静态 ZIP 项目</RouterLink>
        </div>
      </PanelCard>
    </template>
  </div>
</template>

<style scoped>
.wc-directory { display: grid; grid-auto-rows: max-content; align-content: start; min-width: 0; gap: 12px; overflow-y: auto; }
.wc-directory select { border: 1px solid var(--border-strong); border-radius: var(--r-sm); color: var(--text); background: var(--bg-input); font: inherit; padding: 6px 10px; }
.wc-scroll { overflow: auto; }
.wc-scroll table { width: 100%; border-collapse: collapse; text-align: left; }
.wc-scroll th,.wc-scroll td { padding: 9px 10px; border-bottom: 1px solid var(--card-border); }
.wc-scroll a { color: var(--accent); overflow-wrap: anywhere; }
.wc-row,.wc-row > div,.detail-head,.wc-prep-empty { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
.wc-row,.detail-head { justify-content: space-between; }
.wc-row { padding: 8px 0; }
.wc-row span,.wc-prep-empty span { color: var(--text-muted); }
</style>

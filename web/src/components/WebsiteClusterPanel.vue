<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { Host } from '@/api/host'
import { listHostGroups, type HostGroup } from '@/api/hostGroup'
import type { ReleasePackage, ReleaseProject, ReleaseTarget } from '@/api/releases'
import { toErrorText, type ApiResult } from '@/api/http'
import {
  deployWebsiteCluster, reconcileWebsiteCluster, reviewWebsiteCluster, withdrawWebsiteCluster, type WebsiteCluster,
} from '@/api/websiteReleases'
import { newRequestId } from '@/utils/requestId'
import { websiteClusterStatuses as statuses, websiteEntry as entry } from '@/utils/websiteCluster'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'

const props = defineProps<{
  project: ReleaseProject; hosts: Host[]; targets: ReleaseTarget[]; packages: ReleasePackage[]
  sites: WebsiteCluster[]; loading: boolean; error: string; writable: boolean; username: string | null; reviewOnly: boolean
  initialGroupId?: number; detailOnly?: boolean; versionLabels?: Record<string,string>; targetLabels?: Record<string,string>
}>()
const emit = defineEmits<{
  refresh: []; updated: [site: WebsiteCluster]; reviews: []; targets: []; packages: []
}>()
const groupList = ref<HostGroup[]>([])
const groupLoading = ref(false)
const groupsLoaded = ref(false)
const groupError = ref('')
const groupId = ref<number | ''>('')
const gatewayId = ref<number | ''>('')
const packageId = ref('')
const listenPort = ref<number | null>(80)
const nodePort = ref<number | null>(18089)
const domain = ref('')
const selection = ref<Record<number, string>>({})
const action = ref<{ kind: 'review' | 'withdraw'; site: WebsiteCluster } | null>(null)
const note = ref('')
const errorText = ref('')
const busy = ref(false)
let alive = true
let groupRequest = 0
const retryKeys = new Map<string, string>()
const shared = computed(() => props.project.scopeKey.startsWith('team:'))
const available = computed(() => props.packages.filter(p => p.projectId === props.project.id && p.available))
const group = computed(() => groupList.value.find(g => g.id === groupId.value))
const existing = computed(() => props.sites.find(s => s.groupId === groupId.value))
const lockedGateway = computed(() => !!existing.value && (!!existing.value.activePackageId || isPending(existing.value)))
const isPending = (s: WebsiteCluster) => ['REVIEW', 'QUEUED', 'DEPLOYING', 'ACTIVATING', 'UNKNOWN'].includes(s.status)
const eligible = (g: HostGroup) => g.hostIds.length >= 2 && g.hostIds.length <= 32
  && new Set(g.hostIds).size === g.hostIds.length && g.hostIds.every(id => props.hosts.some(h => h.id === id))
const entryGroupUnavailable = computed(() => props.initialGroupId != null && groupsLoaded.value
  && !groupList.value.some(g => g.id === props.initialGroupId && eligible(g)))
const envs = (id: number) => props.targets.filter(t => t.projectId === props.project.id && t.hostId === id)
const hostName = (id: number) => props.hosts.find(h => h.id === id)?.name ?? `主机 #${id}`
const version = (id: string | null) => id ? props.versionLabels?.[id] ?? props.packages.find(p => p.id === id)?.version ?? id : '尚无'
const portValid = (p: number | null) => p !== null && Number.isInteger(p) && p >= 1 && p <= 65535
const plainDomain = (s: string) => s.length <= 253 && s.split('.').every(part => /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/i.test(part))
function checked<T>(res: ApiResult<T>) {
  if (res.code !== 0) throw new Error(res.message || '网站集群操作失败')
  return res.data
}
async function loadGroups() {
  const id = ++groupRequest
  groupLoading.value = true
  try {
    const groups = checked(await listHostGroups())
    if (!alive || id !== groupRequest) return
    groupList.value = groups.filter(g => g.type === 'CLUSTER')
    groupsLoaded.value = true
    groupError.value = ''
  } catch (e) {
    if (alive && id === groupRequest) groupError.value = toErrorText(e, '读取逻辑集群失败')
  } finally {
    if (alive && id === groupRequest) groupLoading.value = false
  }
}
watch(() => [props.reviewOnly, props.writable] as const, ([review, writable]) => {
  action.value = null
  errorText.value = ''
  if (!review && writable && !props.detailOnly) void loadGroups()
}, { immediate: true })
let appliedGroup: number | undefined
watch(() => props.initialGroupId, () => { groupId.value = ''; appliedGroup = undefined })
watch([() => props.initialGroupId, groupList], ([id, groups]) => {
  if (id == null) { appliedGroup = undefined; return }
  if (appliedGroup === id || !groups.some(g => g.id === id && eligible(g))) return
  groupId.value = id
  appliedGroup = id
}, { immediate: true })
onBeforeUnmount(() => { alive = false; ++groupRequest })
watch(groupId, () => {
  const site = existing.value
  selection.value = Object.fromEntries((group.value?.hostIds ?? []).map(id => {
    const targets = envs(id)
    const previous = site?.nodes.find(n => n.hostId === id)?.targetId
    return [id, targets.find(t => t.id === previous)?.id ?? (targets.length === 1 ? targets[0]!.id : '')]
  }))
  gatewayId.value = site?.gatewayHostId ?? ''
  listenPort.value = site?.listenPort ?? 80
  nodePort.value = site?.nodePort ?? 18089
  domain.value = site?.domain ?? ''
  errorText.value = ''
})
watch(() => existing.value?.id, () => {
  if (lockedGateway.value && existing.value) {
    gatewayId.value = existing.value.gatewayHostId
    listenPort.value = existing.value.listenPort
    nodePort.value = existing.value.nodePort
    domain.value = existing.value.domain ?? ''
  }
})
function checkForm() {
  if (!props.writable) throw new Error('当前账号没有发布权限')
  if ((props.loading && !props.sites.length) || props.error || groupError.value) throw new Error('请先成功读取集群数据')
  const g = group.value
  if (!g) throw new Error('请选择逻辑集群')
  if (!eligible(g)) throw new Error('集群须包含当前项目空间内 2 至 32 台不同的可见主机')
  if (existing.value && isPending(existing.value)) throw new Error('该集群已有待处理操作')
  if (!available.value.some(p => p.id === packageId.value)) throw new Error('请选择本项目可用的业务包版本')
  if (gatewayId.value === '' || !props.hosts.some(h => h.id === gatewayId.value)) throw new Error('请选择当前项目空间的入口主机')
  if (!portValid(listenPort.value) || !portValid(nodePort.value)) throw new Error('入口端口和节点转发端口须为 1 至 65535 的整数')
  const name = domain.value.trim()
  if (name && !plainDomain(name)) throw new Error('请输入 ASCII 域名，如 www.example.com，不含协议、路径或通配符')
  const addresses = new Set<string>()
  const selected = g.hostIds.map(id => {
    const host = props.hosts.find(h => h.id === id)!
    if (addresses.has(host.host)) throw new Error('不同集群成员不能使用同一个资产地址')
    addresses.add(host.host)
    if (id !== gatewayId.value) {
      const parts = host.host.split('.')
      if (parts.length !== 4 || parts.some(o => !/^(0|[1-9]\d{0,2})$/.test(o) || Number(o) > 255)
        || Number(parts[0]) === 0 || Number(parts[0]) === 127 || Number(parts[0]) >= 224) {
        throw new Error(`「${host.name}」须登记入口主机可访问的单播 IPv4 地址`)
      }
    }
    const target = envs(id).find(t => t.id === selection.value[id])
    if (!target) throw new Error(`请为「${hostName(id)}」选择同一项目中属于该节点的发布环境`)
    if (target.port === nodePort.value) throw new Error(`「${target.name}」的业务端口与节点转发端口重复`)
    if (id === gatewayId.value && (listenPort.value === nodePort.value || target.port === listenPort.value)) {
      throw new Error(`入口主机同时也是节点，请为入口、节点转发和发布环境选择不同端口`)
    }
    return target.id
  })
  if (new Set(selected).size !== g.hostIds.length) throw new Error('每个节点必须使用不同的发布环境')
  return { groupId: g.id, gatewayHostId: gatewayId.value, packageId: packageId.value, targetIds: selected,
    domain: name, listenPort: listenPort.value!, nodePort: nodePort.value! }
}
function requestKey(key: string) {
  if (!retryKeys.has(key)) retryKeys.set(key, newRequestId())
  return retryKeys.get(key)!
}
async function mutate(work: () => Promise<WebsiteCluster>) {
  if (busy.value) return
  errorText.value = ''
  busy.value = true
  try {
    const site = await work()
    if (alive) { emit('updated', site); action.value = null }
  } catch (e) {
    if (alive) errorText.value = toErrorText(e, '网站集群操作失败')
  } finally {
    if (alive) busy.value = false
  }
}
function deploy() {
  void mutate(async () => {
    const body = checkForm()
    const fingerprint = JSON.stringify(body)
    const res = checked(await deployWebsiteCluster(props.project.id, { ...body, requestId: requestKey(fingerprint) }))
    retryKeys.delete(fingerprint)
    return res
  })
}
function openAction(kind: 'review' | 'withdraw', site: WebsiteCluster) {
  action.value = { kind, site }; note.value = ''; errorText.value = ''
}
function confirmAction(approve: boolean) {
  void mutate(async () => {
    const current = action.value
    if (!current || !props.writable) throw new Error('当前账号没有操作权限')
    const site = props.sites.find(s => s.id === current.site.id)
    if (!site || site.requestId !== current.site.requestId || site.status !== current.site.status) throw new Error('申请状态已更新，请关闭后重新核对')
    if (current.kind === 'review') {
      if (site.status !== 'REVIEW' || site.actor === props.username) throw new Error('请由其他具备权限的成员复核待审申请')
      if (!approve && !note.value.trim()) throw new Error('请填写驳回原因')
      return checked(await reviewWebsiteCluster(site.id, site.requestId, approve, note.value.trim()))
    }
    const key = `withdraw:${site.id}:${site.requestId}`
    const res = checked(await withdrawWebsiteCluster(site.id, requestKey(key), site.requestId))
    retryKeys.delete(key)
    return res
  })
}
</script>

<template>
  <div v-if="!reviewOnly || sites.length || error" class="wc-panel">
    <PanelCard v-if="!reviewOnly && !detailOnly && writable" title="部署网站集群">
      <PanelState v-if="groupError" kind="error" :message="groupError" @retry="loadGroups" />
      <PanelState v-else-if="groupLoading" kind="loading" message="正在读取逻辑集群…" />
      <PanelState v-else-if="entryGroupUnavailable" kind="blocked" title="原逻辑集群不可用于发布" message="请核对集群是否仍在当前空间、成员是否可见，以及节点数是否为 2 至 32 台。">
        <RouterLink class="sk-btn sk-btn-ghost" :to="{name:'website-clusters'}">返回网站集群</RouterLink>
      </PanelState>
      <PanelState v-else-if="!groupList.some(eligible)" kind="empty" title="暂无可用逻辑集群" message="集群需包含当前项目空间内 2 至 32 台不同主机。">
        <RouterLink class="sk-btn" :to="{ name: 'groups' }">管理逻辑集群</RouterLink>
      </PanelState>
      <form v-else class="wc-form" @submit.prevent="deploy">
        <fieldset :disabled="busy">
          <label>逻辑集群<select v-model="groupId" required><option value="" disabled>选择逻辑集群</option>
            <option v-for="g in groupList" :key="g.id" :value="g.id" :disabled="!eligible(g)">{{ g.name }} · {{ g.hostIds.length }} 台</option>
          </select></label>
          <label>业务包版本<select v-model="packageId" required><option value="" disabled>选择可用版本</option>
            <option v-for="p in available" :key="p.id" :value="p.id">{{ p.version }}</option>
          </select></label>
          <label>入口主机<select v-model="gatewayId" required :disabled="!!lockedGateway"><option value="" disabled>选择入口主机</option>
            <option v-for="h in hosts" :key="h.id" :value="h.id">{{ h.name }} · {{ h.host }}</option>
          </select></label>
          <label>入口端口<input v-model.number="listenPort" required type="number" min="1" max="65535" :disabled="!!lockedGateway"></label>
          <label>节点转发端口<input v-model.number="nodePort" required type="number" min="1" max="65535" :disabled="!!lockedGateway"></label>
          <label>访问域名（可选）<input v-model="domain" maxlength="253" placeholder="www.example.com" spellcheck="false" :disabled="!!lockedGateway"></label>
        </fieldset>
        <p v-if="lockedGateway" class="wc-hint">撤下现有入口后可更换入口主机、端口和域名。</p>
        <fieldset v-if="group" :disabled="busy"><legend>节点发布环境</legend>
          <label v-for="id in group.hostIds" :key="id">{{ hostName(id) }}
            <select v-model="selection[id]" required><option value="" disabled>{{ envs(id).length ? '选择发布环境' : '该节点尚无发布环境' }}</option>
              <option v-for="t in envs(id)" :key="t.id" :value="t.id">{{ t.name }} · :{{ t.port }}</option>
            </select>
          </label>
        </fieldset>
        <div class="wc-actions">
          <button v-if="!available.length" class="sk-btn" type="button" @click="emit('packages')">前往业务包</button>
          <button v-if="group?.hostIds.some(id => !envs(id).length)" class="sk-btn" type="button" @click="emit('targets')">配置发布环境</button>
          <span v-if="existing && isPending(existing)">当前操作{{ statuses[existing.status] }}</span>
          <button class="sk-btn sk-btn-primary" type="submit" :disabled="busy || !available.length || !!error || (loading && !sites.length) || (!!existing && isPending(existing)) || !!group?.hostIds.some(id => !envs(id).length)">{{ shared ? '提交集群发布复核' : '发布网站集群' }}</button>
        </div>
      </form>
    </PanelCard>
    <p v-if="errorText && !action" class="wc-error" role="alert">{{ errorText }}</p>
    <PanelCard :title="detailOnly ? '网站集群详情' : reviewOnly ? '网站集群待复核' : '网站集群入口'">
      <template v-if="!reviewOnly && !detailOnly" #actions><button class="sk-btn" type="button" :disabled="loading || busy" @click="emit('refresh'); if (writable) loadGroups()">刷新</button></template>
      <PanelState v-if="error" kind="error" :message="error" @retry="emit('refresh')" />
      <PanelState v-else-if="loading && !sites.length" kind="loading" message="正在读取网站集群…" />
      <PanelState v-else-if="!sites.length" kind="empty" title="暂无网站集群入口" :message="writable ? '' : '当前账号只有查看权限。'" />
      <article v-for="s in sites" :key="s.id" class="wc-site">
        <header><h3>{{ s.groupName }}</h3><span>{{ s.operation === 'WITHDRAW' ? '撤下' : '发布' }} · {{ statuses[s.status] ?? s.status }}</span></header>
        <dl><dt>统一访问入口</dt><dd>
          <a v-if="s.activePackageId && entry(s)" :href="entry(s)" target="_blank" rel="noopener noreferrer">{{ entry(s) }}</a>
          <span v-else>{{ entry(s) || '—' }}</span>
        </dd><dt>入口主机</dt><dd>{{ s.gatewayName }} · {{ s.gatewayAddress }}</dd>
        <dt>节点转发端口</dt><dd>{{ s.nodePort }}</dd><dt>最近确认上线版本</dt><dd>{{ version(s.activePackageId) }}</dd>
        <dt>申请版本</dt><dd>{{ version(s.packageId) }}</dd><dt>申请人</dt><dd>{{ s.actor }}</dd></dl>
        <p v-if="s.detail">{{ s.detail }}</p>
        <div class="wc-scroll"><table><caption>节点验收</caption><thead><tr><th>主机</th><th>发布环境</th><th>状态</th><th>结果</th></tr></thead>
          <tbody><tr v-for="n in s.nodes" :key="n.hostId"><td>{{ n.hostName }}</td><td>{{ targetLabels?.[n.targetId] ?? targets.find(t => t.id === n.targetId)?.name ?? n.targetId }} · :{{ n.port }}</td><td>{{ statuses[n.status] ?? n.status }}</td><td>{{ n.detail || '—' }}</td></tr></tbody>
        </table></div>
        <div v-if="writable" class="wc-actions">
          <button v-if="s.status === 'REVIEW' && s.actor !== username" class="sk-btn sk-btn-primary" :disabled="busy" @click="(reviewOnly || detailOnly) ? openAction('review', s) : emit('reviews')">{{ reviewOnly || detailOnly ? '复核申请' : '前往团队复核' }}</button>
          <span v-else-if="s.status === 'REVIEW'">等待其他成员复核</span>
          <button v-if="s.status === 'UNKNOWN'" class="sk-btn" :disabled="busy" @click="mutate(async () => checked(await reconcileWebsiteCluster(s.id, s.requestId)))">核对实际状态</button>
          <button v-if="['LIVE','FAILED','REJECTED'].includes(s.status)" class="sk-btn" :disabled="busy" @click="openAction('withdraw', s)">撤下入口</button>
        </div>
      </article>
    </PanelCard>
    <el-dialog :model-value="!!action" :title="action?.kind === 'review' ? '网站集群复核' : '撤下网站入口'" width="480px" :close-on-click-modal="false" :show-close="!busy" :close-on-press-escape="!busy" @update:model-value="(v: boolean) => { if (!v && !busy) action = null }">
      <template v-if="action"><p>{{ action.site.groupName }} · {{ entry(action.site) }}</p>
        <p>{{ action.kind === 'review' && action.site.operation === 'DEPLOY' ? '部署版本 ' + version(action.site.packageId) : '撤下后将停止这个统一入口的访问。' }}</p>
        <label v-if="action.kind === 'review'" class="wc-note">复核意见<textarea v-model="note" maxlength="240" placeholder="驳回时填写原因" /></label>
        <p v-if="errorText" class="wc-error" role="alert">{{ errorText }}</p>
        <div class="wc-actions"><button class="sk-btn" :disabled="busy" @click="action = null; errorText = ''">取消</button>
          <button v-if="action.kind === 'review'" class="sk-btn" :disabled="busy" @click="confirmAction(false)">驳回</button>
          <button class="sk-btn" :class="action.kind === 'review' ? 'sk-btn-primary' : 'sk-btn-danger'" :disabled="busy" @click="confirmAction(true)">{{ action.kind === 'review' ? '批准' : shared ? '提交撤下复核' : '确认撤下' }}</button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.wc-panel,.wc-form,.wc-note { display: grid; gap: 12px; }
.wc-form fieldset { margin: 0; padding: 0; border: 0; display: grid; gap: 12px 16px; grid-template-columns: repeat(auto-fit,minmax(min(100%,230px),1fr)); }
.wc-form legend { padding: 8px 0; font-weight: 600; }
.wc-form label,.wc-note { display: grid; gap: 5px; min-width: 0; color: var(--text-primary); }
.wc-form input,.wc-form select,.wc-note textarea { box-sizing: border-box; width: 100%; min-height: 34px; border: 1px solid var(--card-border); border-radius: 4px; padding: 5px 9px; background: var(--bg-card); color: var(--text-primary); font: inherit; }
.wc-site { padding-block: 12px; overflow-wrap: anywhere; }
.wc-site + .wc-site { border-top: 1px solid var(--card-border); }
.wc-site header,.wc-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
.wc-site h3 { margin: 0; }
.wc-site dl { display: grid; grid-template-columns: max-content 1fr; gap: 4px 12px; }
.wc-site dt,.wc-actions span { color: var(--text-muted); }
.wc-hint { margin: 0; color: var(--text-muted); }
.wc-site dd { margin: 0; }
.wc-site a { color: var(--accent); }
.wc-scroll { overflow: auto; }
.wc-site table { width: 100%; border-collapse: collapse; text-align: left; }
.wc-site caption { text-align: left; font-weight: 600; }
.wc-site th,.wc-site td { padding: 8px; border-bottom: 1px solid var(--card-border); }
.wc-actions { margin-top: 10px; }
.wc-error { color: var(--danger); }
</style>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { hostTools, resources } from '../lib/catalog'
import HostRows from '../components/HostRows.vue'
import SessionBar from '../components/SessionBar.vue'
import Frame from '../components/Frame.vue'
import I from '../components/I.vue'
import { api, fleet, liveHosts, filter, search, sync, refreshing, env, errors, hostSnapshot, useLoad } from '../lib/state'
import { hostOrder, type HostOrder, favoriteIds, hostScope, recentHosts, recentTerminals, visibleHosts } from '../lib/hostPreferences'
import { touch } from '../lib/touch'
import { reachable } from '../lib/rules'
import type { HostSummary } from '../lib/models'
import type { HostGroup } from '../lib/opsModels'
const route = useRoute(),
  router = useRouter(),
  pick = String(route.query.pick || '')
const titles: Record<string, string> = { files: '选择文件主机', terminal: '选择终端主机', ai: '选择排查主机' }
const tool = hostTools.find((t) => t.key === pick)
const resource = resources.find((t) => t.key === pick)
if (pick === 'containers') titles.containers = '容器与日志 · 选主机'
if (resource) titles[pick] = resource.label + ' · 选主机'
const query = pick ? ref('') : search
const searchField = ref<HTMLInputElement>()
function clearSearch() {
  query.value = ''
  searchField.value?.focus({ preventScroll: true })
}
function finishSearch(event: KeyboardEvent) {
  if (event.isComposing || event.keyCode === 229) return
  event.preventDefault()
  searchField.value?.blur()
}
function searchEscape(event: KeyboardEvent) {
  if (event.isComposing || event.keyCode === 229 || !query.value) return
  event.preventDefault()
  event.stopPropagation()
  clearSearch()
}
const status = pick ? ref('全部') : filter
const scope = pick ? ref('') : hostScope
const orderNames = { '': '默认顺序', openAlerts: '告警数优先', cpu: 'CPU 从高到低', mem: '内存从高到低', disk: '磁盘从高到低' }
const order = pick ? ref<HostOrder>('') : hostOrder
const limit = pick ? ref(40) : visibleHosts
const dense = ref(false)
if (!pick) {
  try { dense.value = localStorage.getItem('zops.denseHosts') === '1' } catch {}
}
function switchDensity() {
  dense.value = !dense.value
  touch('select')
  try { localStorage.setItem('zops.denseHosts', dense.value ? '1' : '0') } catch {}
}
const { data: groups, error: groupError, refresh, loading } = useLoad(() => api().get<HostGroup[]>('/host-groups'))
const snapshot = computed(() => !fleet.value && hostSnapshot.value)
const all = computed(() => fleet.value?.hosts ?? hostSnapshot.value?.hosts ?? [])
const group = computed(() => groups.value?.find(g => String(g.id) === scope.value))
const hasGroup = computed(() => !!scope.value && !['favorite', 'recent', 'terminal'].includes(scope.value))
const scopedHosts = computed(() => {
  if (scope.value === 'recent' || scope.value === 'terminal') {
    const order = scope.value === 'recent' ? recentHosts.value : recentTerminals.value
    const index = snapshot.value ? new Map(all.value.map(h => [String(h.hostId), h])) : liveHosts.value
    return order.map(id => index.get(id)).filter((h): h is HostSummary => !!h)
  }
  const ids = scope.value === 'favorite' ? favoriteIds.value :
    hasGroup.value ? new Set(group.value?.hostIds?.map(String)) : null
  return ids ? all.value.filter(h => ids.has(String(h.hostId))) : all.value
})
const ranked = computed(() => {
  const key = order.value
  if (!key) return scopedHosts.value
  function score(h: HostSummary) {
    if (key === 'openAlerts') return h.openAlerts
    if (!key || !reachable(h)) return -1
    const value = h[key]
    return value != null && Number.isFinite(value) ? value : -1
  }
  return [...scopedHosts.value].sort((a, b) => score(b) - score(a))
})
const keyword = computed(() => query.value.trim().toLowerCase())
function collect(q: string) {
  const counts = { 全部: 0, 在线: 0, 告警: 0, 离线: 0, 过期: 0 }
  const selected = status.value
  const items: HostSummary[] = []
  let total = 0
  const size = limit.value
  for (const h of ranked.value) {
    if (q && !h.name?.toLowerCase().includes(q) && !h.address?.toLowerCase().includes(q)
        && !env(h)?.toLowerCase().includes(q)) continue
    const online = h.status === 'online'
    const offline = h.status === 'offline'
    const expired = h.stale || h.status === 'unknown'
    const alarm = h.openAlerts > 0
    counts.全部++
    if (online) counts.在线++
    if (offline) counts.离线++
    if (alarm) counts.告警++
    if (expired) counts.过期++
    if ((selected === '在线' && !online) || (selected === '离线' && !offline)
        || (selected === '告警' && !alarm) || (selected === '过期' && !expired)) continue
    if (total < size) items.push(h)
    total++
  }
  return { counts, items, total }
}
// 保留当前范围和排序的原列表。清空关键词时复用统计和卡片引用。
const unfiltered = computed(() => collect(''))
const results = computed(() => keyword.value ? collect(keyword.value) : unfiltered.value)
watch([keyword, status, scope, order], () => { limit.value = 40 })
const refined = computed(() => !!scope.value || status.value !== '全部' || !!order.value)
function resetSelection() {
  status.value = '全部'
  scope.value = order.value = ''
  touch('select')
}
function clearFilters() {
  query.value = ''
  resetSelection()
}
function open(h: HostSummary, action = pick) {
  if (!fleet.value) return
  if (resource) return router.push('/resources/' + h.hostId + '/' + resource.key)
  if (action === 'containers') return router.push('/records?kind=containers&host=' + h.hostId)
  if (tool) return router.push('/ops/' + h.hostId + '/' + tool.key)
  router.push(action === 'ai' ? '/ai?host=' + h.hostId : '/' + (action || 'host') + '/' + h.hostId)
}
function reload() {
  void sync()
  void refresh(true)
}
onMounted(() => {
  if (!refreshing.value && !fleet.value) void sync()
})
</script>
<template>
  <Frame
    :title="tool ? tool.label + ' · 选主机' : titles[pick] || '主机'"
    :tab="pick ? undefined : '/hosts'"
    :refresh="reload"
    :loading="refreshing || loading"
    :restoring="(hasGroup && loading) || (!fleet && !snapshot && refreshing)"
    :error="errors.find((x) => x.startsWith('监控')) || groupError"
  >
    <template #right>
      <button v-if="!pick" class="link" @click="router.push('/groups')">分组</button>
      <button v-if="!pick" class="back" aria-label="新建主机" @click="router.push('/host-edit')">
        <I name="plus" />
      </button>
    </template>
    <SessionBar v-if="!pick || pick === 'terminal'" />
    <div v-if="snapshot" class="chip warn" role="status">
      <I name="wifi-off" :n="16" />只读快照 · {{ snapshot.time }} 更新，状态与指标可能已变化
    </div>
    <div class="host-search">
      <div class="search" @click.self="searchField?.focus()">
        <I name="search" :n="18" />
        <input ref="searchField" type="search" inputmode="search" enterkeyhint="search"
          autocapitalize="off" autocorrect="off" :spellcheck="false" v-model="query" @keydown.esc="searchEscape" @keydown.enter="finishSearch" aria-label="搜索主机名或地址" placeholder="主机名、地址或环境" />
        <button v-show="query" class="back" @pointerdown.prevent @click="clearSearch" aria-label="清空主机搜索">
          <I name="circle-x" :n="17" />
        </button>
      </div>
      <div class="group-picker" :class="{ scoped: scope }" v-memo="[scope, groups, loading]">
        <I :name="scope === 'favorite' ? 'star' : scope === 'recent' ? 'history' : scope === 'terminal' ? 'square-terminal' : 'folder-tree'" :n="15" />
        <select aria-label="按主机分组筛选" v-model="scope" @change="touch('select')">
          <option value="">全部分组</option>
          <option value="favorite">我的收藏</option>
          <option value="recent">最近访问</option>
          <option value="terminal">最近终端</option>
          <option v-if="hasGroup && !group" :value="scope" disabled>{{ loading ? '读取中…' : '分组不可用' }}</option>
          <option v-for="g in groups" :key="g.id" :value="String(g.id)">{{ g.name }}</option>
        </select>
        <I name="chevron-down" :n="14" />
      </div>
    </div>
    <div class="tabs host-filters">
      <button
        v-for="(count, f) in results.counts" :key="f" :aria-label="f" :aria-description="fleet || snapshot ? count + ' 台' : undefined"
        class="tab" :class="{ on: status === f, positive: count && f === '在线', dangerCount: count && f === '告警' }" :aria-pressed="status === f" @click="status !== f && touch('select'); status = f"
      >
        <b>{{ fleet || snapshot ? count : '—' }}</b>{{ f }}
      </button>
    </div>
    <div v-if="fleet || snapshot" class="between host-order">
      <small role="status" :class="{ blue: keyword }">
        <template v-if="!refined || !results.total">{{ snapshot ? '快照' : '匹配' }} · </template>{{ results.total }} 台
      </small>
      <button v-if="refined && results.total" class="reset-selection" type="button"
        :aria-label="keyword ? '重置筛选和排序，保留关键词' : '重置筛选和排序'" @click="resetSelection"><span>重置</span></button>
      <button v-if="!pick" class="density" :class="{ active: dense }" :aria-label="dense ? '切换卡片视图' : '切换紧凑视图'" @click="switchDensity">
        <I :name="dense ? 'layout-grid' : 'layout-list'" :n="16" />{{ dense ? '卡片' : '紧凑' }}
      </button>
      <label :class="{ blue: order }" v-memo="[order]">
        <I name="arrow-up-down" :n="15" />
        <span aria-hidden="true">{{ orderNames[order] }}</span>
        <select aria-label="主机排序" v-model="order" @change="touch('select')">
          <option v-for="(label, key) in orderNames" :key="key" :value="key">{{ label }}</option>
        </select>
      </label>
    </div>
    <div class="stack" :class="{ 'no-actions': pick || !fleet, dense }">
      <!-- 小列表仅切换可见性。大列表保留首批卡片，刷新、分页和快照时释放隐藏批次。 -->
      <template v-if="ranked.length <= 20">
        <div v-for="h in ranked" :key="h.hostId" class="host-item" :hidden="!results.items.includes(h)"
          :class="{ first: h === results.items[0], last: h === results.items[results.items.length - 1] }">
          <HostRows :items="h" :dense="dense" :pick="pick" :snapshot="!!snapshot"
            :favorite-ids="favoriteIds" @open="open" />
        </div>
      </template>
      <template v-else>
        <HostRows v-if="!keyword || (fleet && !refreshing && limit <= 40)" :hidden="!!keyword"
          :items="unfiltered.items" :dense="dense" :pick="pick" :snapshot="!!snapshot"
          :favorite-ids="favoriteIds" @open="open" />
        <!-- 只缓存单页检索结果，避免清空时同步销毁卡片。 -->
        <KeepAlive :exclude="!fleet || refreshing || limit > 40 ? 'HostRows' : undefined">
          <HostRows v-if="keyword" :items="results.items" :dense="dense" :pick="pick" :snapshot="!!snapshot"
            :favorite-ids="favoriteIds" @open="open" />
        </KeepAlive>
      </template>
      <button v-if="results.total > limit" class="btn" @click="limit += 40">
        加载更多主机（已显示 {{ limit }} / {{ results.total }}）
      </button>
      <div v-if="hasGroup && !group && !loading" class="empty">
        {{ groupError ? '暂时无法核对当前分组' : '此分组已不可用' }}
        <button class="link full" @click="clearFilters">{{ snapshot ? '查看全部只读快照' : '查看全部主机' }}</button>
      </div>
      <div v-else-if="!refreshing && !loading && !results.total && (fleet || snapshot)" class="empty no-hosts">
        <I name="search" :n="24" />
        <template v-if="keyword && scopedHosts.length">
          <p>{{ results.counts.全部 ? '「' + status + '」中没有匹配的主机' : '没有匹配的主机' }}</p>
          <button v-if="results.counts.全部" class="btn primary full" @click="status = '全部'; touch('select')">
            查看匹配的 {{ results.counts.全部 }} 台主机
          </button>
          <button class="btn full" @click="clearSearch">只清空关键词</button>
          <button v-if="refined" class="link full" @click="clearFilters">清空筛选</button>
        </template>
        <template v-else>
          {{ !all.length ? '当前没有可见主机' : scope === 'favorite' && !favoriteIds.size ? '点击主机卡片的星标添加收藏' :
            scope === 'recent' && !recentHosts.length ? '本次登录还没有访问主机' : '没有匹配的主机' }}
          <button v-if="all.length" class="btn full" @click="clearFilters">清空筛选</button>
        </template>
      </div>
    </div>
  </Frame>
</template>

<style scoped>
.host-item:not([hidden]) { display: contents; }
.host-search {
  display: grid;
  grid-template-columns: minmax(0, 1fr) clamp(110px, 34%, 170px);
  gap: 8px;
}
.host-search .search { min-width: 0; padding-inline: 11px 3px; contain: layout; }
.host-search .search > svg { pointer-events: none; }
.host-search .back { flex: none; color: var(--accent); }
.host-search input::-webkit-search-cancel-button { display: none; }
.host-search .search:focus-within { border-color: var(--accent); box-shadow: 0 0 0 3px var(--soft); }
.host-search input:focus-visible { outline: 0; }
.group-picker { position: relative; color: var(--muted); }
.group-picker select {
  appearance: none;
  height: 100%;
  min-width: 0;
  padding: 0 23px 0 30px;
  font-size: 13px;
  font-weight: 500;
  border-radius: 12px;
  text-overflow: ellipsis;
}
.group-picker svg { position: absolute; top: 50%; transform: translateY(-50%); pointer-events: none; }
.group-picker svg:first-child { left: 10px; }
.group-picker svg:last-child { right: 7px; }
.group-picker.scoped, .scoped select { color: var(--accent); }
.scoped select { background: var(--soft); border-color: var(--soft); }
.host-filters { margin: 10px 0 12px; }
.host-filters .tab { border-radius: 12px; line-height: 1.4; contain: layout; }
.host-filters .tab.on { box-shadow: none; }
.host-filters .tab.dangerCount:not(.on) b { color: var(--red); }
.host-filters .tab.positive:not(.on) b { color: var(--green); }
.host-order { margin: -9px 2px 2px; font-variant-numeric: tabular-nums; }
.reset-selection {
  min-width: 44px;
  flex: none;
  margin-left: -4px;
  color: var(--accent);
  font-size: 13px;
  font-weight: 600;
  border-radius: 10px;
  text-align: center;
}
.reset-selection span { padding: 4px 8px; border-radius: 8px; background: var(--soft); }
.reset-selection:active span { background: var(--accent); color: var(--on-accent); }
.host-order .density.active { color: var(--accent); }
.host-order .density:active { background: var(--soft); border-radius: 12px; }
.density {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 13px;
  color: var(--muted);
  margin-left: auto;
  padding: 0 14px;
}
.host-order label {
  display: flex;
  align-items: center;
  gap: 5px;
  position: relative;
  color: var(--muted);
  font-size: 13px;
  min-height: 44px;
}
.host-order label::before { content: ''; height: 14px; width: 1px; background: var(--line); margin-right: 9px; }
.host-order label.blue { color: var(--accent); }
.host-order label:focus-within { outline: 2px solid var(--accent); border-radius: 8px; }
.host-order select {
  appearance: none;
  padding: 0;
  margin: 0;
  background: transparent;
  color: inherit;
  position: absolute;
  inset: 0;
  opacity: 0;
  font-weight: 550;
  border: none;
  font-size: 13px;
  min-height: 44px;
}
.host-order option { color: var(--ink); background: var(--paper); }
.empty .btn + .btn { margin-top: 8px; }
.dense { gap: 0; }
.dense .btn { margin-top: 10px; }
@media (max-width: 350px) {
  .host-search { grid-template-columns: minmax(0, 1fr) 100px; }
  .host-search input { font-size: 13px; }
  .host-search .search { padding-left: 7px; gap: 5px; }
  .group-picker select { padding-left: 24px; padding-right: 18px; }
  .group-picker svg:first-child { left: 5px; }
  .group-picker svg:last-child { right: 4px; }
}
</style>

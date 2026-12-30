<script setup lang="ts">
import { useRouter } from 'vue-router'
import { computed, ref, watch, onMounted, onUnmounted } from 'vue'
import SessionBar from '../components/SessionBar.vue'
import Frame from '../components/Frame.vue'
import Row from '../components/Row.vue'
import I from '../components/I.vue'
import Trend from '../components/Trend.vue'
import FleetTrend from '../components/FleetTrend.vue'
import {
  api,
  auth,
  hostScroll,
  liveHosts,
  hostSnapshot,
  activeAlert,
  errors,
  feed,
  filter,
  fleet,
  pending,
  refreshing,
  search,
  stats,
  sync,
  updated,
  useLoad,
  team
} from '../lib/state'
import { thresholdGap, measure, metricName, when, reachable, percent, statusLabel } from '../lib/rules'
import { routeId } from '../lib/entityId'
import { priorityOf, priorityText } from '../lib/alertPriority'
import type { AgentSession, AlertItem, HostSummary } from '../lib/models'
import { hostOrder, hostScope, favoriteIds, recentHosts, recentTerminals, unverified, visibleHosts } from '../lib/hostPreferences'
const router = useRouter()
const a = computed(() => feed.value[0])
const gapNote = computed(() => a.value && a.value.status !== 'resolved' ? thresholdGap(a.value) : '')
const diagnosisId = computed(() => routeId(a.value?.diagnosis?.sessionId))
function severity(item: AlertItem) {
  const priority = priorityOf(item)
  return priority === 'P3' ? 'muted' : priority === 'P2' ? 'amber' : 'red'
}
const expired = computed(() => fleet.value?.hosts.reduce(
  (count, h) => count + Number(h.stale || h.status === 'unknown'), 0
))
const rate = computed(() => {
  const f = fleet.value
  return f?.total ? percent(100 * f.online / f.total) : '—'
})
const lists = computed(() => [
  { key: 'favorite', title: '我的收藏', ids: [...favoriteIds.value].reverse() },
  { key: 'recent', title: '最近访问', ids: recentHosts.value },
  { key: 'terminal', title: '最近终端', ids: recentTerminals.value }
].map(list => ({
  ...list, ids: list.ids.filter(id => liveHosts.value.has(id))
})).filter(list => list.ids.length))
const activeList = ref('')
const currentList = computed(() => lists.value.find(list => list.key === activeList.value) || lists.value[0])
const quick = [
  ['/hosts?pick=terminal', 'square-terminal', '终端'],
  ['/records?kind=inspect', 'calendar-check', '巡检'],
  ['/hosts?pick=files', 'folder-open', '文件'],
  ['/records', 'scroll-text', '审计']
]
const { data: sessions, error, refresh, loading: readingSessions } = useLoad(() => api().get<AgentSession[]>('/agent/sessions'))
const { data: today, refresh: countToday } = useLoad(() => api().get<number>('/agent/sessions/today-count'), false)
const resourcesOpen = ref(false)
const leaders = computed(() => (['cpu','mem','disk'] as const).flatMap(key => {
  let host: HostSummary | undefined
  for (const h of fleet.value?.hosts || []) {
    if (reachable(h) && Number.isFinite(h[key]) && (!host || h[key]! > host[key]!)) host = h
  }
  return host ? [{key, host}] : []
}))
const alertList = computed(() => stats.value?.open === 0 && stats.value.ack > 0 ? '/inbox?status=ack' : '/inbox')
const allClear = computed(() => !refreshing.value && stats.value?.open === 0 && stats.value.ack === 0 &&
  !errors.value.some(error => error.startsWith('告警')))
const canReview = computed(() => team.value?.myRole === 'ADMIN')
const waitingRole = computed(() => auth.value?.enterprise && !team.value && refreshing.value)
watch(refreshing, busy => {
  if (!busy && !canReview.value) void countToday(true)
})
function reload() {
  void sync()
  void refresh(true)
}
function showHosts(status: string, scope = '') {
  hostScroll.value = 0
  visibleHosts.value = 40
  hostOrder.value = ''
  hostScope.value = scope
  search.value = ''
  filter.value = status
  router.push('/hosts')
}
function view(item: AlertItem) {
  activeAlert.value = item
  router.push('/alert/' + item.id)
}
let timer: number
onMounted(() => {
  if (!refreshing.value) void sync()
  timer = window.setInterval(() => {
    if (!document.hidden && !refreshing.value) reload()
  }, 30000)
})
onUnmounted(() => clearInterval(timer))
</script>
<template>
  <Frame title="zOps" tab="/" :refresh="reload" :loading="refreshing">
    <section class="card summary">
      <div class="overview-surface">
      <div class="scenery overview-hero">
        <div class="flex">
          <h1>值班概览</h1>
          <button class="link team-name" @click="router.replace('/tools')">
            <span class="cut">{{ auth?.enterprise ? team?.name || '团队版' : '个人版' }}</span>
            <I name="chevron-right" :n="15" />
          </button>
        </div>
        <small v-if="hostSnapshot && !fleet">只读快照 · {{ hostSnapshot.time }}</small>
        <small v-else class="updated"><I name="clock-3" :n="13" />{{ updated ? updated + ' 更新' : '等待采集' }}</small>
      </div>
      <div class="grid nums">
        <button @click="showHosts('在线')">
          <span class="num"
            >{{ fleet?.online ?? '—'
            }}<small style="display: inline"> / {{ fleet?.total ?? '—' }}</small></span
          ><small><I name="activity" :n="14" />主机在线</small>
        </button>
        <button @click="router.replace(alertList)">
          <span class="num" :class="{ red: stats && stats.open + stats.ack > 0 }">{{
            stats ? stats.open + stats.ack : '—'
          }}</span
          ><small><I name="bell" :n="14" />未恢复告警</small>
        </button>
        <button v-if="canReview" @click="router.replace('/inbox?tab=reviews')">
          <span class="num blue">{{ pending ?? '—' }}</span
          ><small
            ><I name="clipboard-check" :n="14" />待审批</small
          >
        </button>
        <button v-else :disabled="waitingRole" @click="router.replace('/ai')">
          <span class="num blue">{{ waitingRole ? '—' : today ?? '—' }}</span>
          <small v-if="waitingRole">正在核对</small>
          <small v-else><I name="message-square" :n="14" />今日排查</small>
        </button>
      </div>
      </div>
      <div class="summary-status" v-if="fleet || (refreshing && !hostSnapshot)">
        <button :disabled="!fleet" @click="showHosts('全部')"><i class="dot green" />在线率 <b>{{ rate }}</b></button>
        <button :disabled="!fleet" @click="showHosts('离线')"><i class="dot" :class="{ red: fleet?.offline }" />离线 <b>{{ fleet?.offline ?? '—' }}</b></button>
        <button :disabled="!fleet" @click="showHosts('过期')"><i class="dot" :class="{ amber: expired }" />采集过期 <b>{{ expired ?? '—' }}</b></button>
      </div>
      <button v-else-if="hostSnapshot" class="link full" @click="showHosts('全部')">
        查看上次同步的 {{ hostSnapshot.hosts.length }} 台主机 · 只读<I name="chevron-right" :n="15" />
      </button>
    </section>
    <div v-if="errors.length" class="chip warn">
      <div class="grow">{{ errors.join(' / ') }}</div>
    </div>
    <div class="head">
      <h2>近期关注</h2>
      <span v-if="stats?.open" class="attention">{{ stats.open }} 条待确认</span>
      <button @click="router.replace(alertList)" class="link">
        查看告警<I name="chevron-right" :n="16" />
      </button>
    </div>
    <div v-if="a" class="card focus" :class="{ critical: severity(a) === 'red' }">
      <div class="between">
        <span class="flex grow"
          ><span class="badge" :class="severity(a)">{{ priorityText(a) }}</span
          ><b class="cut">{{ a.hostName || '#' + a.hostId }}</b></span
        ><small>{{ when(a.lastAt) }}</small>
      </div>
      <h2>{{ a.ruleName || metricName(a.metric) + '异常' }}</h2>
      <div class="between">
        <div>
          <span class="num big" :class="severity(a)">{{
            measure(a, a.value)
          }}</span>
          <div class="sub threshold">
            <span>阈值 {{ a.comparator ? { gt: '>', ge: '≥', lt: '<', le: '≤' }[a.comparator] : '' }} {{ measure(a, a.threshold) }}</span>
            <strong :class="a.status === 'ack' ? 'muted' : severity(a)">{{ a.status === 'ack' ? '已确认' : '待确认' }}</strong>
          </div>
          <small class="gap-note" v-if="gapNote">{{ gapNote }}</small>
        </div>
        <button v-if="['cpu', 'mem', 'disk'].includes(a.metric)" class="alert-trend"
          aria-label="查看近 1 小时趋势" @click="view(a)">
          <Trend :id="a.hostId" :metric="a.metric" :hours="1" :revision="updated" :limit="a.threshold" mini />
          <small>近 1 小时<span>趋势</span><I name="chevron-right" :n="13" /></small>
        </button>
      </div>
      <div class="actions">
        <button class="btn" @click="view(a)">查看详情</button>
        <button
          v-if="diagnosisId"
          class="btn wide primary"
          @click="router.push('/ai/' + diagnosisId)"
        >
          <I name="sparkles" :n="17" />查看排查
        </button>
        <button
          v-else
          class="btn wide primary"
          @click="router.push('/host/' + a.hostId + '?metric=' + a.metric)"
        >
          主机详情
        </button>
      </div>
      <button v-for="item in feed.slice(1)" :key="item.id" class="row divide" @click="view(item)">
        <span class="badge" :class="severity(item)">{{ priorityText(item) }}</span>
        <span class="grow cut">{{item.ruleName || metricName(item.metric)}} · {{item.hostName}}</span>
        <I name="chevron-right" :n="16"/>
      </button>
    </div>
    <div v-else-if="refreshing && !errors.length && (!stats || stats.open || stats.ack)" class="card waiting-alert" role="status">
      <span class="flex"><I name="bell" :n="17" />正在读取告警…</span>
      <i aria-hidden="true" />
    </div>
    <div v-else class="card clear-state" role="status">
      <span class="iconbox" :class="{green: allClear}">
        <I :name="allClear ? 'circle-check' : refreshing ? 'refresh-cw' : 'bell'" />
      </span>
      <span class="grow">
        <strong>{{ allClear ? '当前没有未恢复告警' : refreshing ? '正在读取告警…' : '暂时无法读取告警' }}</strong>
        <small v-if="allClear" class="block">已核对账号可见范围</small>
      </span>
      <button v-if="!allClear && !refreshing" class="link" @click="reload">重试</button>
    </div>
    <div class="head"><h2>快捷操作</h2></div>
    <div class="grid four quick-actions">
      <button v-for="[url, icon, label] in quick" :key="url" class="shortcut" @click="router.push(url)">
        <span class="iconbox"><I :name="icon" /></span>{{ label }}
      </button>
    </div>
    <SessionBar />
    <section class="card group saved" v-if="currentList">
      <div class="between">
        <button v-for="list in lists" :key="list.key" :aria-pressed="list.key === currentList.key"
          @click="activeList = list.key">{{ list.title }}</button>
        <button v-if="currentList.ids.length > 3" class="link" @click="showHosts('全部', currentList.key)">
          全部<I name="chevron-right" :n="14" />
        </button>
      </div>
      <div v-for="id in currentList.ids.slice(0, 3)" :key="id" class="row">
        <button class="flex grow" @click="router.push('/host/' + id)">
          <I :name="currentList.key === 'favorite' ? 'star' : 'server'" :n="16" />
          <b class="cut">{{ liveHosts.get(id)?.name }}</b>
          <small>{{ statusLabel(liveHosts.get(id)!) }}</small>
        </button>
        <button v-if="currentList.key === 'terminal'" class="link"
          :disabled="!reachable(liveHosts.get(id)!) || unverified.has(id)" @click="router.push('/terminal/' + id)">
          <I name="square-terminal" :n="16" />终端
        </button>
        <I v-else name="chevron-right" :n="15" />
      </div>
    </section>
    <div class="head">
      <h2>最近排查</h2>
      <button class="link" @click="router.replace('/ai')">全部<I name="chevron-right" :n="16" /></button>
    </div>
    <div class="card group">
      <Row
        v-for="s in sessions?.slice(0, 3)"
        :key="s.id"
        icon="sparkles"
        :title="s.title || '新会话'"
        :sub="when(s.updatedAt)"
        @click="router.push('/ai/' + s.id)"
        ><span v-if="s.running" class="badge">进行中</span></Row
      >
      <p v-if="!sessions?.length" class="empty">{{ readingSessions ? '正在读取排查记录…' : error || '暂无排查记录' }}</p>
    </div>
    <button class="head resources" :aria-expanded="resourcesOpen" @click="resourcesOpen = !resourcesOpen">
      资源趋势与主机排名<I :name="resourcesOpen ? 'chevron-up' : 'chevron-down'" :n="16"/>
    </button>
    <template v-if="resourcesOpen">
      <FleetTrend :revision="updated" :total="fleet?.total"/>
      <div v-if="leaders.length" class="card group">
        <small>各项占用最高的主机</small>
        <button v-for="{key,host} in leaders" :key="key" class="row leader" @click="router.push('/host/'+host.hostId+'?metric='+key)">
          <span>{{ {cpu:'CPU',mem:'内存',disk:'磁盘'}[key] }}</span><b class="cut">{{host.name}}</b>
          <i :class="key"><i :style="{width:Math.max(0,Math.min(100,host[key]!))+'%'}"/></i>
          <b>{{percent(host[key])}}</b><I name="chevron-right" :n="15"/>
        </button>
      </div>
    </template>
  </Frame>
</template>

<style scoped>
.team-name { max-width: 27%; }
.overview-hero .updated { display: flex; align-items: center; gap: 6px; font-variant-numeric: tabular-nums; }
.overview-surface { background: var(--paper); }
[data-skin="prism"] .overview-hero {
  min-height: clamp(96px, 26vw, 126px);
  background: #f0f6ff;
  color: #10264b;
}
[data-skin="prism"] .overview-hero::before {
  width: 100%;
  background: url('../assets/ridge-640.webp') right 37% / cover no-repeat;
  -webkit-mask-image: linear-gradient(90deg, transparent 8%, black 54%);
  mask-image: linear-gradient(90deg, transparent 8%, black 54%);
}
@media (min-width: 540px) {
  [data-skin="prism"] .overview-hero::before {
    background-image: url('../assets/ridge-1200.webp');
    background-size: auto 120%;
    width: min(100%, 440px);
  }
}
[data-skin="prism"] .overview-hero :is(.link,small) { color: #284775; }
[data-skin="prism"] .night .overview-hero {
  background: #102245;
  color: #f1f7ff;
}
[data-skin="prism"] .night .overview-hero::before {
  -webkit-mask-image: linear-gradient(90deg, transparent 24%, #0002 42%, #000b 72%);
  mask-image: linear-gradient(90deg, transparent 24%, #0002 42%, #000b 72%);
}
[data-skin="prism"] .night .overview-hero :is(.link,small) { color: #d6e8ff; }
[data-skin="prism"] .overview-surface .nums { padding-block: 14px; border-bottom: 1px solid var(--line); }
[data-skin="prism"] .overview-surface .nums .num.blue { color: var(--accent); }
.overview-surface .nums svg { display: block; }
@media (max-width: 345px) { .overview-surface .nums svg { display: none; } }
.overview-surface .nums .num { font-variant-numeric: tabular-nums; font-size: clamp(23px,7.4vw,30px); }
.attention { margin-right:auto; font-size:12px; font-weight:600; color:var(--amber); background:var(--sand); padding:2px 7px; border-radius:6px; }
.clear-state { display: flex; gap: 12px; align-items: center; }
.waiting-alert {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-height: 208px;
  color: var(--muted);
}
.waiting-alert i { width: 62%; height: 18px; border-radius: 6px; background: var(--bg); }
.waiting-alert::after { content: ''; height: 44px; margin-top: auto; border-radius: 12px; background: var(--bg); }

.summary .overview-hero { padding-block: 10px 14px; }
.summary .nums { padding-block: 9px 16px; }
.summary .nums button { gap: 4px; }
.summary .nums button:active, .summary-status button:active { background: var(--soft); }
.head { min-height: 44px; margin-top: 4px; }
.card.focus { padding: 13px 15px; }
.focus .badge { flex: none; }
.focus .cut { min-width:0; }
.focus h2 { margin: 7px 0 3px; font-size: 18px; }
.focus .actions { margin-top: 11px; }
.focus .divide { margin-top: 8px; padding-top: 7px; }
.focus .divide + .divide { margin-top: 0; }
.threshold { display: flex; flex-wrap: wrap; gap: 0 7px; }
.threshold strong { white-space: nowrap; }
.alert-trend { width: 42%; flex-shrink: 0; align-self: center; min-height: 55px; border-radius: 8px; }
.alert-trend:active { background: var(--bg); }
.alert-trend :deep(div) { width: 100% !important; }
.alert-trend :deep(.tiny) { height: 38px; }
.alert-trend small { display: flex; justify-content: flex-end; align-items: center; font-size: 12px; }
.alert-trend small:first-child { justify-content: center; font-size: 12px; color: var(--accent); }
.alert-trend small:not(:first-child) span { display: none; }
.quick-actions { padding: 5px; gap: 0; }
.shortcut { flex-direction: row; gap: 5px; font-weight: 600; border-radius: 10px; }
.shortcut .iconbox { width: 30px; height: 30px; border-radius: 9px; }
.shortcut .iconbox svg { width: 17px; height: 17px; }
@media (max-width: 350px) { .shortcut { gap: 3px; } .shortcut .iconbox { width: 26px; height: 26px; } }
@media (max-width: 350px) {
  .summary .overview-hero { padding-block: 4px 10px; }
  .summary .nums { padding-block: 8px; }
  .card.focus { padding: 12px; }
  .focus h2 { font-size: 17px; }
}
@media (max-width: 370px) { .waiting-alert { min-height: 198px; } }
@media (prefers-reduced-motion: no-preference) {
  .shortcut .iconbox { transition: transform .14s ease-out; }
  .shortcut:active .iconbox { transform: scale(.98); }
}
.summary-status {
  display: flex;
  margin: 0 12px;
}
.summary-status button {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  font-size: 12px;
  color: var(--muted);
  flex: 1;
}
.summary-status b { color: var(--ink); font-size: 13px; }
.summary-status .dot { width: 6px; height: 6px; }
.focus h2 { overflow-wrap: anywhere; }
.saved { margin-top: 14px; }
.saved .between { gap: 10px; justify-content: start; font-size: 13px; }
.saved .between button { color: var(--muted); }
.saved .between button[aria-pressed=true] { color: var(--accent); font-weight: bold; }
.saved .between .link { margin-left: auto; gap: 0; }
.saved .row { border-top: 1px solid var(--line); padding: 4px 0; min-height: 52px; }
.saved .row small { white-space: nowrap; }
@media (max-width: 350px) {
  .summary-status { margin: 0 5px; }
  .summary-status button { gap: 3px; }
  .saved .between { gap: 6px; font-size: 12px; }
}
.resources{width:100%;font-weight:600}
.resources + .fleet-trend{margin-top:0}
.fleet-trend + .group{margin-top:12px;padding-top:12px}
.group .row.leader{display:grid;grid-template-columns:36px 1fr minmax(28px,.55fr) 48px 14px;gap:8px;min-height:48px;width:100%}
.leader i{display:block;height:5px;border-radius:4px;background:var(--line)}
.leader i i{background:var(--rz-blue)}
.leader .mem i{background:var(--rz-teal)}
.leader .disk i{background:var(--disk-tone)}
.leader b:last-of-type{text-align:right}
</style>

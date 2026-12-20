<script setup lang="ts">
import { useRouter } from 'vue-router'
import { computed, ref, onMounted, onUnmounted } from 'vue'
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
import { measure, metricName, when, reachable, percent } from '../lib/rules'
import { priorityText } from '../lib/alertPriority'
import type { AgentSession, AlertItem } from '../lib/models'
const router = useRouter(),
  a = computed(() => feed.value[0])
const quick = [
  ['/hosts?pick=terminal', 'square-terminal', '终端'],
  ['/records?kind=inspect', 'calendar-check', '巡检'],
  ['/hosts?pick=files', 'folder-open', '文件'],
  ['/records', 'scroll-text', '审计']
]
const { data: sessions, error, refresh } = useLoad(() => api().get<AgentSession[]>('/agent/sessions'))
const { data: today, refresh: countToday } = useLoad(() => api().get<number>('/agent/sessions/today-count'))
const resourcesOpen = ref(false)
const leaders = computed(() => (['cpu','mem','disk'] as const).flatMap(key => {
  const ranked = (fleet.value?.hosts || []).filter(h => reachable(h) && Number.isFinite(h[key]))
  ranked.sort((a, b) => b[key]! - a[key]!)
  return ranked.length ? [{key, host:ranked[0]}] : []
}))
const canReview = computed(() => team.value?.myRole === 'ADMIN')
function reload() {
  void sync()
  void refresh(true)
  void countToday()
}
function online() {
  hostScroll.value = 0
  search.value = ''
  filter.value = '在线'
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
      <div class="scenery overview-hero">
        <div class="flex">
          <h1>值班概览</h1>
          <button class="link" @click="router.replace('/tools')">
            {{ auth?.enterprise ? '团队版' : '个人版' }}<I name="chevron-right" :n="15" />
          </button>
        </div>
        <small>账号可见范围 · {{ updated ? updated + ' 更新' : '等待采集' }}</small>
      </div>
      <div class="grid nums">
        <button @click="online">
          <span class="num"
            >{{ fleet?.online ?? '—'
            }}<small style="display: inline"> / {{ fleet?.total ?? '—' }}</small></span
          ><small><I name="activity" :n="14" />主机在线</small>
        </button>
        <button @click="router.replace('/inbox')">
          <span class="num" :class="{ red: stats && stats.open + stats.ack > 0 }">{{
            stats ? stats.open + stats.ack : '—'
          }}</span
          ><small><I name="bell" :n="14" />未恢复告警</small>
        </button>
        <button v-if="canReview" @click="router.replace('/inbox?tab=reviews')">
          <span class="num blue">{{ pending ?? '—' }}</span
          ><small
            ><I name="clipboard-check" :n="14" /><span class="cut">{{ team?.name }}待审批</span></small
          >
        </button>
        <button v-else @click="router.replace('/ai')">
          <span class="num blue">{{ today ?? '—' }}</span
          ><small><I name="message-square" :n="14" />今日排查</small>
        </button>
      </div>
    </section>
    <div v-if="errors.length" class="chip warn">
      <div class="grow">{{ errors.join(' / ') }}</div>
    </div>
    <div class="head">
      <h2>近期关注</h2>
      <button @click="router.replace('/inbox')" class="link">
        查看告警<I name="chevron-right" :n="16" />
      </button>
    </div>
    <div v-if="a" class="card focus">
      <div class="between">
        <span class="flex grow"
          ><span class="badge" :class="a.level === 'critical' ? 'red' : 'amber'">{{ priorityText(a) }}</span
          ><b class="cut">{{ a.hostName || '#' + a.hostId }}</b></span
        ><small>{{ when(a.lastAt) }}</small>
      </div>
      <h2>{{ a.ruleName || metricName(a.metric) + '异常' }}</h2>
      <div class="between">
        <div>
          <span class="num big" :class="a.level === 'critical' ? 'red' : 'amber'">{{
            measure(a, a.value)
          }}</span>
          <div class="sub">
            阈值 {{ measure(a, a.threshold) }} · {{ a.status === 'ack' ? '已确认' : '待确认' }}
          </div>
        </div>
        <Trend
          v-if="['cpu', 'mem', 'disk'].includes(a.metric)"
          :id="a.hostId"
          :metric="a.metric"
          :hours="1"
          :revision="updated"
          :limit="a.threshold"
          mini
        />
      </div>
      <div class="sp" />
      <div class="actions">
        <button class="btn" @click="view(a)">查看详情</button>
        <button
          v-if="a.diagnosis?.sessionId"
          class="btn wide primary"
          @click="router.push('/ai/' + a.diagnosis.sessionId)"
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
        <span class="badge" :class="item.level === 'critical' ? 'red' : 'amber'">{{ priorityText(item) }}</span>
        <span class="grow cut">{{item.ruleName || metricName(item.metric)}} · {{item.hostName}}</span>
        <I name="chevron-right" :n="16"/>
      </button>
    </div>
    <div v-else class="card empty">{{ refreshing ? '正在读取告警…' : stats && stats.ack + stats.open === 0 ? '当前没有未恢复告警' : '暂时无法读取告警' }}</div>
    <div class="head"><h2>快捷操作</h2></div>
    <div class="grid four">
      <button v-for="[url, icon, label] in quick" class="shortcut" @click="router.push(url)">
        <span class="iconbox"><I :name="icon" /></span>{{ label }}
      </button>
    </div>
    <SessionBar />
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
      <p v-if="!sessions?.length" class="empty">{{ error || '暂无排查记录' }}</p>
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

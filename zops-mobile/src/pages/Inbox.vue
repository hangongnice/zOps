<script setup lang="ts">
import { computed, ref, watch, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Frame from '../components/Frame.vue'
import Row from '../components/Row.vue'
import {
  activeAlert,
  api,
  auth,
  team,
  teams,
  sync,
  unread,
  useAction,
  useLoad,
  refreshing
} from '../lib/state'
import type { AlertItem, TeamApproval, HandoffItem, NotificationItem } from '../lib/models'
import { priorityText } from '../lib/alertPriority'
import { byRisk, metricName, same, when } from '../lib/rules'
import { inboxSignal } from '../lib/notifications'
import { ask } from '../lib/ui'
const route = useRoute(),
  router = useRouter()
const key = String(route.query.tab || 'alerts')
const tabs = computed(() => [
  ['alerts', '告警'],
  ...(auth.value?.enterprise
    ? [
        ['reviews', '审批'],
        ['handoffs', '交接']
      ]
    : []),
  ['messages', '消息']
])
const scope = key === 'reviews' || key === 'handoffs'
const status = ref(String(route.query.status || 'open'))
const page = ref(Number(route.query.page) || 0)
const expanded = ref('')
const { run, busy, error: actionError } = useAction()
const { data, error, loading, refresh } = useLoad(async () => {
  const c = api(),
    tid = team.value?.id
  if (key === 'messages') return { messages: await c.get<NotificationItem[]>('/notifications/my?limit=100') }
  if (key === 'alerts')
    return {
      alerts: (
        await c.get<AlertItem[]>('/alerts?status=' + status.value + '&page=' + page.value + '&limit=50')
      ).sort(byRisk)
    }
  if (!tid) throw Error('请选择有权限的团队')
  if (key === 'reviews')
    return {
      reviews: (await c.get<TeamApproval[]>('/teams/' + tid + '/approvals')).filter((x) =>
        same(x.teamId, tid)
      )
    }
  return {
    handoffs: (await c.get<HandoffItem[]>('/team-handoffs/team/' + tid)).filter((x) => same(x.teamId, tid))
  }
})
watch(inboxSignal, () => {
  if (key === 'messages' && !busy.value) void refresh(true)
})
const empty = computed(() => data.value && !Object.values(data.value).some((x) => x?.length))
watch(
  () => team.value?.id,
  () => {
    if (scope) void refresh()
  }
)
onMounted(() => {
  if (scope && !team.value && !refreshing.value) void sync()
})
function changeTeam(e: Event) {
  const chosen = teams.value.find((x) => same(x.id, (e.target as HTMLSelectElement).value))
  if (chosen) {
    team.value = chosen
    void sync()
  }
}
function alertFilter(s: string, n = 0) {
  router.replace({ path: '/inbox', query: { status: s, page: n } })
}
function open(a: AlertItem) {
  activeAlert.value = a
  router.push('/alert/' + a.id)
}
function read(m: NotificationItem) {
  void run(async () => {
    if (!(await ask('标为已读？', '仅修改这条消息的已读状态，不影响告警与审批。', '标为已读'))) return
    await api().post('/notifications/mark-read', { notificationIds: [m.id] })
    m.read = true
    unread.value = Math.max(0, (unread.value || 0) - 1)
    await refresh(true)
    void sync()
  })
}
const outcomes = {
  PENDING: '待审批',
  APPROVED: '已批准',
  EXECUTING: '执行中',
  UNKNOWN: '结果未知',
  CANCELED: '已撤回',
  REJECTED: '已驳回',
  EXPIRED: '已过期'
}
</script>
<template>
  <Frame
    title="待办"
    tab="/inbox"
    :loading="loading"
    :error="error || actionError"
    :refresh="
      () => {
        refresh()
        sync()
      }
    "
  >
    <div class="tabs">
      <button
        class="tab"
        v-for="[id, label] in tabs"
        :class="{ on: key === id }"
        :aria-pressed="key === id"
        @click="router.replace('/inbox?tab=' + id)"
      >
        <span>{{ label }}</span>
      </button>
    </div>
    <div class="tabs" v-if="key === 'alerts'">
      <button
        v-for="[id, label] in [
          ['open', '待确认'],
          ['ack', '已确认'],
          ['resolved', '已恢复']
        ]"
        class="tab"
        :class="{ on: status === id }"
        @click="alertFilter(id)"
      >
        <span>{{ label }}</span>
      </button>
    </div>
    <div v-if="scope">
      <label
        >当前团队<select :value="team?.id" @change="changeTeam">
          <option v-for="t in teams" :value="t.id">{{ t.name }}</option>
        </select></label
      >
      <div class="sp" />
    </div>
    <p class="sub" v-if="key === 'messages'">最近 100 条 · {{ unread ?? '—' }} 条未读</p>
    <p class="sub" v-if="key === 'reviews'">团队待审批包含自己的申请。本人不能审批自己提交的操作。</p>
    <div class="card group" v-if="data && !empty">
      <Row
        v-for="a in data.alerts"
        :key="a.id"
        icon="alert-circle"
        :title="a.ruleName || metricName(a.metric) + '异常'"
        :sub="(a.hostName || '#' + a.hostId) + ' · ' + when(a.lastAt)"
        :tone="a.status === 'resolved' ? 'green' : a.level === 'critical' ? 'red' : 'amber'"
        @click="open(a)"
      >
        <span class="badge" :class="{ red: a.level === 'critical' && a.status !== 'resolved' }">{{
          priorityText(a)
        }}</span></Row
      >
      <Row
        v-for="v in data.reviews"
        :key="v.id"
        icon="shield-check"
        :title="v.hostName + ' · #' + v.id"
        :sub="v.applicant + ' · ' + when(v.createdAt)"
        @click="router.push('/review/' + v.teamId + '/' + v.id)"
        ><span class="badge" :class="{ amber: v.status === 'UNKNOWN' }">{{ outcomes[v.status] }}</span></Row
      >
      <Row
        v-for="v in data.handoffs"
        :key="v.id"
        icon="users"
        :title="v.hostName"
        :sub="v.senderName + ' → ' + v.recipientName"
        @click="router.push('/handoff/' + v.id)"
        ><span class="badge">{{
          { PENDING: '待接收', ACCEPTED: '待复核', REVIEWED: '已复核', CLOSED: '已关闭' }[v.status]
        }}</span></Row
      >
      <template v-for="m in data.messages" :key="m.id"
        ><Row
          icon="bell"
          :title="m.title"
          :sub="when(m.createdAt)"
          @click="expanded = expanded === String(m.id) ? '' : String(m.id)"
          ><span v-if="!m.read" class="badge">未读</span></Row
        >
        <div v-if="expanded === String(m.id)">
          <p class="wrap">{{ m.content }}</p>
          <button class="link" v-if="!m.read" :disabled="busy" @click="read(m)">标为已读</button>
          <button
            v-if="m.handoffId && auth?.enterprise"
            class="link"
            @click="router.push('/handoff/' + m.handoffId)"
          >
            查看交接
          </button>
          <button v-else-if="m.type === 'ALERT'" class="link" @click="router.replace('/inbox')">
            前往告警列表
          </button>
        </div>
      </template>
    </div>
    <div v-if="empty" class="empty">暂无记录</div>
    <div v-if="key === 'alerts' && (page || data?.alerts?.length === 50)" class="actions">
      <button class="link" :disabled="!page" @click="alertFilter(status, page - 1)">上一页</button
      ><button class="link" :disabled="data?.alerts?.length !== 50" @click="alertFilter(status, page + 1)">
        下一页
      </button>
    </div>
  </Frame>
</template>

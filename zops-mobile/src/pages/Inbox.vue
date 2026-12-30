<script setup lang="ts">
import { computed, ref, watch, onMounted, onScopeDispose, nextTick, type VNode } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Frame from '../components/Frame.vue'
import { useListState } from '../lib/listState'
import Row from '../components/Row.vue'
import {
  activeAlert,
  resumed,
  api,
  auth,
  team,
  teams,
  sync,
  unread,
  tell,
  refreshUnread,
  useAction,
  useLoad,
  refreshing
} from '../lib/state'
import type { AlertItem, TeamApproval, HandoffItem, NotificationItem } from '../lib/models'
import { priorityText } from '../lib/alertPriority'
import { byRisk, metricName, same, when } from '../lib/rules'
import { inboxSignal } from '../lib/notifications'
import { ask } from '../lib/ui'
import I from '../components/I.vue'
import { touch } from '../lib/touch'
import { ApiError } from '../lib/api'
import { routeId, type EntityId } from '../lib/entityId'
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
const { expanded, bodyTop, onlyUnread, category, keyword, applied, cursors } = useListState({
  expanded: '', bodyTop: 0, onlyUnread: false, category: '', keyword: '', applied: '', cursors: [] as EntityId[]
})
const legacy = ref(false)
const categories = [
  ['alert', '告警'], ['approval', '审批'], ['handoff', '交接'], ['work', '任务'],
  ['invite', '邀请'], ['announcement', '公告'], ['other', '其他']
]
type Messages = { items: NotificationItem[]; nextBeforeId: EntityId | null }
async function messages() {
  const c = api()
  const before = cursors.value.at(-1)
  const params = new URLSearchParams({ unreadOnly: String(onlyUnread.value) })
  if (before != null) params.set('beforeId', String(before))
  if (applied.value) params.set('q', applied.value)
  if (category.value) params.set('category', category.value)
  try {
    const result = await c.get<Messages>('/notifications/page?' + params)
    const next = result?.nextBeforeId
    if (!Array.isArray(result?.items) || (next != null && (!routeId(next) ||
      (before != null && BigInt(next) >= BigInt(before))))) throw Error('消息分页异常，请刷新')
    return { messages: result.items, next, legacy: false }
  } catch (e) {
    if (!(e instanceof ApiError && e.code === 404) || before != null) throw e
    const list = await c.get<NotificationItem[]>('/notifications/my?limit=100' + (onlyUnread.value ? '&read=false' : ''))
    if (category.value) throw Error('当前服务仅支持按标题检索最近 100 条，请切回全部类型')
    const q = applied.value.toLowerCase()
    return { messages: list.filter(m => m.title?.toLowerCase().includes(q)), next: null, legacy: true }
  }
}
const { run, busy, error: actionError } = useAction()
interface InboxData {
  alerts?: AlertItem[]
  reviews?: TeamApproval[]
  handoffs?: HandoffItem[]
  messages?: NotificationItem[]
  next?: EntityId | null
  legacy?: boolean
}
const { data, error, loading, refresh } = useLoad<InboxData>(async () => {
  const c = api(),
    tid = team.value?.id
  if (key === 'messages') return messages()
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
watch(data, value => {
  if (value?.legacy != null) legacy.value = value.legacy
})
let refreshQueued = false
function reconcile() {
  if (busy.value || loading.value) {
    refreshQueued = true
    return
  }
  refreshQueued = false
  void refresh(true)
}
watch(inboxSignal, () => { if (key === 'messages') reconcile() })
watch(resumed, reconcile)
watch([busy, loading], () => {
  if (refreshQueued && !busy.value && !loading.value) reconcile()
})
function clearSearch(e: Event) {
  if (!(e.target as HTMLInputElement).value && applied.value) {
    keyword.value = ''
    findMessages()
  }
}
function findMessages() {
  if (busy.value) return
  applied.value = keyword.value.trim()
  cursors.value = []
  expanded.value = ''
  void refresh()
}
function messagePage(action: 'filter' | 'prev' | 'next' | 'first') {
  if (loading.value || busy.value) return
  touch('select')
  if (action === 'filter') onlyUnread.value = !onlyUnread.value
  if (action === 'next' && data.value?.next != null) cursors.value.push(data.value.next)
  else if (action === 'prev') cursors.value.pop()
  else cursors.value = []
  expanded.value = ''
  void refresh()
}
const empty = computed(() => data.value && !Object.values(data.value).some(x => Array.isArray(x) && x.length))
watch(
  [() => team.value?.id, () => team.value?.myRole],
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
function restoreBody({ el }: VNode) {
  if (el) el.scrollTop = bodyTop.value
}
function toggleMessage(m: NotificationItem, event: MouseEvent) {
  const row = event.currentTarget as HTMLElement
  bodyTop.value = 0
  expanded.value = expanded.value === String(m.id) ? '' : String(m.id)
  if (expanded.value) nextTick(() => {
    const body = row.nextElementSibling
    if (body?.classList.contains('message-body')) body.scrollIntoView({ block: 'nearest' })
  })
}
let active = true
onScopeDispose(() => { active = false })
async function refreshMessages() {
  await Promise.all([refresh(true), refreshUnread().catch(() => {})])
}
function read(m: NotificationItem) {
  void run(async () => {
    const c = api()
    if (!(await ask('标为已读？', '仅修改这条消息的已读状态，不影响告警与审批。', '标为已读')) || !active) return
    await c.post('/notifications/mark-read', { notificationIds: [m.id] })
    if (!active || !c.active) return
    if (onlyUnread.value) expanded.value = ''
    await refreshMessages()
  })
}
const confirmed = ref(new Set<string>())
function teamPost(m: NotificationItem) {
  return auth.value?.enterprise && m.sourceType === 'TEAM_ANNOUNCEMENT' &&
    (m.eventCode === 'ACK_REQUIRED' || (m.eventCode === 'POSTED' && !m.read)) &&
    m.refType === 'POST' && routeId(m.teamId) && routeId(m.refId)
}
interface PostReceipt { id: EntityId; title: string; content: string; requiredAck: boolean; revoked: boolean; confirmed: boolean }
function openPost(m: NotificationItem) {
  if (!teamPost(m)) return
  void run(async () => {
    const c = api()
    const requiresAck = m.eventCode === 'ACK_REQUIRED'
    if (!requiresAck && !(await ask('标为已读？', '团队将看到你已打开这条公告，无需确认回执。', '标为已读'))) return
    if (!active || !c.active) return
    const path = '/teams/' + m.teamId + '/announcements/' + m.refId
    try {
      const post = await c.post<PostReceipt>(path + '/open')
      if (!active || !c.active) return
      if (!same(post?.id, m.refId) || post.revoked !== false || post.requiredAck !== requiresAck ||
          typeof post.confirmed !== 'boolean' || !post.title || !post.content) throw Error('公告状态已变化，请重新核对')
      if (!requiresAck) {
        if (onlyUnread.value) expanded.value = ''
        return
      }
      if (!post.confirmed) {
        const body = [m.teamName || '团队 #' + m.teamId, post.title, post.content].join('\n\n')
        if (!(await ask('向团队确认已阅？', body, '确认已阅')) || !active || !c.active) return
        const result = await c.post<PostReceipt>(path + '/confirm')
        if (!same(result?.id, m.refId) || result.revoked !== false || result.requiredAck !== true || result.confirmed !== true)
          throw Error('未取得有效回执，请重新查看公告状态')
      }
      if (active && c.active) {
        confirmed.value.add(String(m.id))
        tell('已确认阅读公告')
      }
    } finally {
      if (active && c.active) await refreshMessages()
    }
  })
}
// 仅在惰性模板内解析公告，不挂载服务端 HTML，也不请求其中的资源。
const expandedContent = computed(() => {
  const msg = data.value?.messages?.find(m => String(m.id) === expanded.value)
  if (msg?.contentIsHtml !== true || !msg.content) return msg?.content || ''
  const template = document.createElement('template')
  template.innerHTML = msg.content
  const fragment = template.content
  fragment.querySelectorAll('script,style,noscript,iframe,object,svg,template,head,title,[hidden]').forEach(node => node.remove())
  fragment.querySelectorAll('img').forEach(img => img.replaceWith(img.alt || '[图片]'))
  fragment.querySelectorAll('th,td').forEach(node => { if (node.nextElementSibling) node.after(' · ') })
  fragment.querySelectorAll('li').forEach(node => node.prepend('• '))
  fragment.querySelectorAll('br,hr').forEach(node => node.replaceWith('\n'))
  fragment.querySelectorAll('p,div,section,li,h1,h2,h3,h4,h5,h6,tr,blockquote,pre').forEach(node => {
    node.before('\n')
    node.after('\n')
  })
  return (fragment.textContent || '').replace(/\n{3,}/g, '\n\n').trim()
})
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
    :loading="loading || busy"
    :error="error || actionError"
    :refresh="
      () => {
        refresh(true)
        sync()
      }
    "
  >
    <div class="tabs inbox-sections">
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
    <div class="tabs state-switch" v-if="key === 'alerts'">
      <button
        v-for="[id, label] in [
          ['open', '待确认'],
          ['ack', '已确认'],
          ['resolved', '已恢复']
        ]"
        class="tab"
        :class="{ on: status === id }"
        :aria-pressed="status === id"
        @click="alertFilter(id)"
      >
        <span>{{ label }}</span>
      </button>
    </div>
    <div v-if="scope">
      <label
        >当前团队<select :value="team?.id ?? ''" @change="changeTeam">
          <option v-if="!team" disabled value="">请选择团队</option>
          <option v-for="t in teams" :value="t.id">{{ t.name }}</option>
        </select></label
      >
      <div class="sp" />
    </div>
    <form v-if="key === 'messages'" class="message-search" role="search" @submit.prevent="findMessages">
      <div class="search">
        <input v-model="keyword" aria-label="搜索消息标题" placeholder="搜索消息标题" type="search"
          enterkeyhint="search" maxlength="120" :disabled="busy" @input="clearSearch" />
        <button type="submit" class="link" :disabled="busy" aria-label="搜索消息"><I name="search" :n="18" /></button>
      </div>
      <select v-if="!legacy" v-model="category" aria-label="消息类型" :disabled="busy" @change="findMessages">
        <option value="">全部类型</option>
        <option v-for="[id,label] in categories" :key="id" :value="id">{{ label }}</option>
      </select>
    </form>
    <div v-if="key === 'messages'" class="between message-filter">
      <span class="sub">{{ data?.legacy ? '最近 100 条' : '第 ' + (cursors.length + 1) + ' 页' }} · {{ unread ?? '—' }} 条未读</span>
      <button v-if="cursors.length" class="link" :disabled="busy || loading" @click="messagePage('first')">最新</button>
      <button class="link" :disabled="busy || loading" :aria-pressed="onlyUnread" @click="messagePage('filter')">
        {{ onlyUnread ? '显示全部' : '仅看未读' }}
      </button>
    </div>
    <p class="sub" v-if="key === 'reviews'">团队待审批包含自己的申请。本人不能审批自己提交的操作。</p>
    <p v-if="loading && !data" class="empty" role="status">正在读取{{ tabs.find(t => t[0] === key)?.[1] }}…</p>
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
          class="message-row"
          :disabled="busy"
          :icon="m.contentIsHtml || m.sourceType === 'TEAM_ANNOUNCEMENT' ? 'file-text' : m.read ? 'bell' : 'bell-ring'"
          :expanded="expanded === String(m.id)"
          :title="m.title || '无标题消息'"
          :sub="[m.contentIsHtml ? '公告' : m.sourceType === 'TEAM_ANNOUNCEMENT' ? '团队公告' : '', m.teamName, when(m.createdAt)].filter(Boolean).join(' · ')"
          @click="toggleMessage(m, $event)"
          ><span v-if="!m.read" class="badge">未读</span></Row
        >
        <div v-if="expanded === String(m.id)" class="message-body">
          <p class="wrap" dir="auto" tabindex="0" @vue:mounted="restoreBody"
            @scroll.passive="bodyTop = ($event.target as HTMLElement).scrollTop">{{ expandedContent || '暂无正文' }}</p>
          <template v-if="teamPost(m)">
            <span v-if="confirmed.has(String(m.id))" class="badge green">已确认阅读</span>
            <button v-else class="link" :disabled="busy || loading" @click="openPost(m)">
              {{ m.eventCode === 'POSTED' ? '标为已读' : m.read ? '查看公告回执' : '查看回执并标为已读' }}
            </button>
          </template>
          <button class="link" v-else-if="!m.read" :disabled="busy || loading" @click="read(m)">标为已读</button>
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
    <div v-if="empty" class="empty inbox-empty">
      <I :name="key === 'alerts' ? 'bell' : key === 'reviews' ? 'shield-check' : key === 'handoffs' ? 'users' : 'message-square'" :n="26" />
      <strong role="status">{{ key === 'messages' && (applied || category || onlyUnread) ? '没有符合筛选条件的消息'
        : key === 'alerts' ? (page ? '本页暂无告警' : '暂无' + (status === 'open' ? '待确认' : status === 'ack' ? '已确认' : '已恢复') + '告警')
        : key === 'reviews' ? '暂无审批记录' : key === 'handoffs' ? '暂无交接记录' : '暂无消息' }}</strong>
      <small v-if="key === 'alerts' && !page">可切换告警状态，或下拉刷新</small>
      <button v-if="key === 'messages' && (applied || category || onlyUnread)" class="link full"
        @click="keyword = category = ''; onlyUnread = false; findMessages()">清空筛选</button>
    </div>
    <div v-if="key === 'messages' && (cursors.length || data?.next)" class="actions">
      <button class="link" :disabled="busy || loading || !cursors.length" @click="messagePage('prev')">上一页</button>
      <button class="link" :disabled="busy || loading || !data?.next" @click="messagePage('next')">下一页</button>
    </div>
    <div v-if="key === 'alerts' && (page || data?.alerts?.length === 50)" class="actions">
      <button class="link" :disabled="!page" @click="alertFilter(status, page - 1)">上一页</button
      ><button class="link" :disabled="data?.alerts?.length !== 50" @click="alertFilter(status, page + 1)">
        下一页
      </button>
    </div>
  </Frame>
</template>

<style scoped>
.message-row :deep(strong), .message-row :deep(small) { overflow-wrap: anywhere; }
.message-row[aria-expanded="false"] :deep(strong) {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
}
.message-row[aria-expanded="true"] :deep(strong) { color: var(--accent); }
.message-body p { line-height: 1.75; overflow-wrap: anywhere; user-select: text; }
.message-body + .message-row { border-top: 1px solid var(--line); }
</style>

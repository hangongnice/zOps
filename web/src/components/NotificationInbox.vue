<script setup lang="ts" generic="T extends { id: number | string; read: boolean; title: string; content: string | null; type: string; createdAt: string; teamName?: string | null; handoffId?: number | string | null; contentIsHtml?: boolean; actorName?: string; taskLabel?: string; refType?: string; refId?: number | string; sourceType?: string }">
import '@/styles/pages/inbox.css'
import EmptyState from '@/components/EmptyState.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import { computed, ref, watch } from 'vue'
import { sanitizeHtml } from '@/utils/sanitizeHtml'
import PanelState from '@/components/panel/PanelState.vue'

const props = defineProps<{
  title?: string
  items: T[]
  unread: number
  loading: boolean
  error?: string
  remote?: boolean
  filterTabs?: string[]
  teamFilters?: boolean
  encodedText?: boolean
  more?: boolean
  securityLink?: boolean
}>()
defineEmits<{ retry: []; open: [item: T] }>()
const search = ref('')
const tab = ref('全部')
const unreadOnly = ref(false)
const selectedId = ref<string | number | null>(null)
const mobileDetail = ref(false)
const teamTypes = ['TEAM', 'INVITE', 'HANDOFF', 'TEAM_APPROVAL', 'TEAM_HANDOFF', 'TEAM_WORK']
const labels: Record<string, string> = {
  TEAM: '团队', TEAM_WORK: '团队值班', INVITE: '团队', HANDOFF: '交接', TEAM_HANDOFF: '交接', TEAM_APPROVAL: '权限',
  ANNOUNCEMENT: '公告', DEPLOY_GRANT: '权限', ALERT: '告警', ALERT_PERSONAL: '告警', ALERT_GOVERNANCE: '告警',
}
const icons = {
  security: 'M12 3 3.5 6.5v5c0 4.4 3.1 7.9 8.5 10 5.4-2.1 8.5-5.6 8.5-10v-5z',
  alert: 'M12 3l9 16H3zM12 9v4M12 16h.01',
  team: 'M9 11a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM3 20c0-3 2.7-5 6-5s6 2 6 5M16 5.5a3 3 0 0 1 0 5.8M18 20c0-2.2-.8-4-2.2-5',
  system: 'M6 9a6 6 0 1 1 12 0c0 4 1.5 5.5 2 6H4c.5-.5 2-2 2-6zM10 19a2 2 0 0 0 4 0',
}
function present(item: T) {
  const html = item.contentIsHtml || item.type === 'ANNOUNCEMENT'
  let body = item.content || ''
  if (item.handoffId) body = `交接记录 #${item.handoffId}`
  else if (html || props.encodedText) {
    const template = document.createElement('template')
    template.innerHTML = sanitizeHtml(body)
    body = template.content.textContent || ''
  }
  const security = !html && (item.type === 'security' || (item.type === 'SYSTEM' && /^安全告警[：:]/.test(item.title)))
  const team = teamTypes.includes(item.type)
  const tone: keyof typeof icons = security ? 'security' : team ? 'team' : item.type.startsWith('ALERT') ? 'alert' : 'system'
  const priority = tone === 'alert' ? (item.title.match(/^[【\[]\s*(P[0-3])\b/i)?.[1]?.toUpperCase() || '') : ''
  const severity = priority === 'P3' ? 'mild' : priority === 'P2' || ['TEAM_APPROVAL', 'DEPLOY_GRANT'].includes(item.type) ? 'warn' : ''
  const title = security ? item.title.replace(/^安全告警[：:]\s*/, '') : item.title
  const account = security ? body.match(/^账号\s*[「【\[]([^」】\]\n]+)[」】\]]/)?.[1] : ''
  const metric = security && account ? body.match(/^[^」】\]]+[」】\]]\s*(\d+)\s*分钟内(被护栏拦截|试探硬底线命令)\s*(\d+)\s*次[。.]?/) : null
  const windowLabel = metric ? `${metric[1]} 分钟内${metric[2] === '被护栏拦截' ? '拦截' : '试探硬底线命令'}` : ''
  const summary = metric ? `${account} · ${windowLabel} ${metric[3]} 次` : body
  // 待办的负数 id 只是当前页的位置，不同业务表还可能使用相同的 refId。
  const key = item.taskLabel && item.refType && item.refId != null ? item.refType + '/' + item.refId : item.id
  return { item, key, title, html, body, team, tone, priority, severity, account, metric, windowLabel, summary, label: item.sourceType === 'TEAM_ANNOUNCEMENT' || item.sourceType === 'ANNOUNCEMENT' ? '公告' : security ? '安全告警' : labels[item.type] || '系统' }
}
const rows = computed(() => props.items.map(present))
const alertCount = computed(() => rows.value.filter(r => !r.item.read && (r.tone === 'security' || (r.tone === 'alert' && !r.severity))).length)
const visible = computed(() => {
  if (props.remote) return rows.value
  const query = search.value.trim().toLocaleLowerCase()
  return rows.value.filter(r => (!unreadOnly.value || !r.item.read)
    && (tab.value === '全部' || (tab.value === '团队' ? r.team : !r.team))
    && `${r.item.title} ${r.body} ${r.item.teamName || ''}`.toLocaleLowerCase().includes(query))
})
const groups = computed(() => {
  const now = new Date()
  const yesterday = new Date(now)
  yesterday.setDate(now.getDate() - 1)
  const result = new Map<string, typeof visible.value>()
  for (const row of visible.value) {
    const d = new Date(row.item.createdAt)
    const key = d.toDateString() === now.toDateString() ? '今天' : d.toDateString() === yesterday.toDateString() ? '昨天'
      : Number.isFinite(+d) ? d.toLocaleDateString('zh-CN') : '更早'
    if (!result.has(key)) result.set(key, [])
    result.get(key)!.push(row)
  }
  return [...result]
})
const selected = computed(() => visible.value.find(r => r.key === selectedId.value) || visible.value[0])
watch(() => selected.value?.key, (id) => {
  selectedId.value = id ?? null
  mobileDetail.value = false
}, { flush: 'sync', immediate: true })
function pick(id: string | number) {
  selectedId.value = id
  mobileDetail.value = true
}
const highlightRules = [
  { kind: 'account', pattern: /账号\s*[「【\[][^」】\]\r\n]{1,64}[」】\]]/ },
  { kind: 'asset', pattern: /主机\s*#\d+/ },
  { kind: 'command', pattern: /`[^`\r\n]{1,240}`|'[a-zA-Z_/][^'\r\n]{0,239}'|(?:命令[：:]\s*|·\s*)[a-zA-Z_/][\w./:=+-]*(?:[ \t]+[\w./:=+-]+)*/ },
  { kind: 'risk', pattern: /硬拒绝|高危|被拦截|强制禁止|执行失败|校验失败|\b(?:disabled|inactive|failed)\b/ },
]
const highlightPattern = new RegExp(`(${highlightRules.map((rule) => rule.pattern.source).join('|')})`, 'g')
const contentParts = computed(() => {
  const item = selected.value
  if (!item) return []
  const content = item.body
  return content.split(highlightPattern).filter((text) => text.length > 0).map((text) => ({
    text,
    kind: highlightRules.find((rule) => rule.pattern.test(text))?.kind || '',
  }))
})


function formatTime(value: string, short = false) {
  const date = new Date(value)
  if (Number.isNaN(+date)) return '—'
  return short ? date.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false })
    : date.toLocaleString('zh-CN', { hour12: false })
}
</script>

<template>
  <div class="sk-page inbox-page">
    <div class="sk-body">
      <section class="inbox">
        <ResourceHeading :title="title || '通知中心'"><template #badge>
            <span v-if="remote" class="count-pill" :class="{ 'has-unread': unread > 0 }">{{ unread }} 条未读</span>
            <button v-else type="button" class="count-pill" :class="{ 'has-unread': unread > 0 }" :aria-pressed="unreadOnly" @click="unreadOnly = !unreadOnly">{{ unread }} 条未读</button>
            <span v-if="alertCount" class="count-pill risk-count">{{ alertCount }} 条高优先级</span>
            <slot name="status" />
          </template>
          <template #actions><div class="tools"><slot name="tools" /></div></template>
        </ResourceHeading>

        <slot name="navigation" />
        <div v-if="error" class="state-wrap"><PanelState kind="error" title="通知加载失败" :message="error" @retry="$emit('retry')" /></div>
        <div v-else class="inbox-grid" :class="{ reading: mobileDetail && selected, 'is-empty': !selected }" :aria-busy="loading">
          <section class="list" aria-label="通知列表">
            <slot name="filters" />
            <div v-if="!remote" class="filters split-bar">
              <div class="filter-tabs">
                <button v-for="name in filterTabs ?? (teamFilters ? ['全部', '团队', '系统'] : ['全部', '系统'])" :key="name" class="tab" type="button" :aria-pressed="tab === name" @click="tab = name">{{ name }}</button>
              </div>
              <button class="unread-filter" type="button" :aria-pressed="unreadOnly" @click="unreadOnly = !unreadOnly">只看未读</button>
            </div>
            <div v-if="!remote" class="list-search">
              <div class="search-box">
                <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="11" cy="11" r="6.5" /><path d="m16 16 4.5 4.5" /></svg>
                <input v-model="search" type="search" placeholder="搜索通知" aria-label="搜索通知" />
                <button v-if="search" type="button" class="search-clear" aria-label="清空搜索" @click="search = ''">×</button>
              </div>
            </div>
            <div class="list-body">
              <section v-for="[day, entries] in groups" :key="day" class="day-group">
                <h2 class="day">{{ day }}</h2>
                <article v-for="r in entries" :key="r.key" class="notification-row notice-row" :class="[r.tone, r.severity, { unread: !r.item.read, active: selected?.key === r.key }]">
                  <button class="notification-summary notice-open" type="button" :aria-current="selected?.key === r.key ? 'true' : undefined" @click="pick(r.key); if (!unreadOnly) $emit('open', r.item)">
                    <span class="row-meta">
                      <span class="kind" :class="[r.tone, r.severity]">{{ r.label }}</span>
                      <span v-if="r.priority" class="priority">{{ r.priority }}</span>
                      <span v-if="r.item.teamName" class="team-badge">{{ r.item.teamName }}</span>
                      <time :datetime="r.item.createdAt">{{ formatTime(r.item.createdAt, true) }}</time>
                    </span>
                    <strong :title="r.title">{{ r.title }}</strong>
                    <span class="notification-preview notice-preview">{{ r.item.actorName ? r.item.actorName + ' · ' : '' }}{{ r.summary }}</span>
                  </button>
                </article>
              </section>
              <PanelState v-if="!visible.length && loading" kind="loading" title="加载中…" />
              <EmptyState v-else-if="!visible.length" icon="bell" :title="items.length ? '无符合条件的通知' : '暂无通知'">
                <button v-if="items.length" type="button" class="sk-btn sk-btn-ghost" @click="tab = '全部'; search = ''; unreadOnly = false">清除筛选</button>
              </EmptyState>
              <div v-if="$slots.more" class="list-more"><slot name="more" /></div>
            </div>
          </section>

          <section v-if="selected" class="notification-detail notice-detail" aria-label="通知详情">
            <header class="detail-bar split-bar">
              <div class="detail-badges">
                <span class="kind" :class="[selected.tone, selected.severity]">{{ selected.label }}</span>
                <span class="status-pill" :class="{ 'is-unread': !selected.item.read }">{{ selected.item.taskLabel || (selected.item.read ? '已读' : '未读') }}</span>
                <time :datetime="selected.item.createdAt">{{ formatTime(selected.item.createdAt) }}</time>
              </div>
              <div class="detail-quick"><slot name="quick-actions" :item="selected.item" /></div>
            </header>
            <div class="detail-inner">
              <button class="back sk-btn sk-btn-ghost" type="button" @click="mobileDetail = false">‹ 返回列表</button>
              <h2>{{ selected.title }}</h2>
              <p v-if="selected.item.actorName">发起人 · {{ selected.item.actorName }}</p>
              <div v-if="selected.metric" class="telemetry">
                <strong class="metric">{{ selected.metric[3] }} 次</strong>
                <div class="telemetry-summary"><b>安全拦截统计</b><span>{{ selected.account }} · {{ selected.windowLabel }}</span></div>
                <RouterLink v-if="securityLink" :to="{ name: 'security' }">查看安全中心</RouterLink>
              </div>
              <slot v-if="selected.item.handoffId && $slots.handoff" name="handoff" :item="selected.item" />
              <div v-else class="detail-surface">
                <div v-if="selected.html" class="notification-text notice-content" v-html="sanitizeHtml(selected.item.content || '')" />
                <p v-else class="notification-text notice-content"><span v-for="(part, i) in contentParts" :key="i" :class="part.kind ? 'notification-key ' + part.kind : undefined">{{ part.text }}</span></p>
              </div>
              <dl class="detail-facts">
                <div><dt>类别</dt><dd>{{ selected.label }}</dd></div>
                <div><dt>状态</dt><dd>{{ selected.item.taskLabel || (selected.item.read ? '已读' : '未读') }}</dd></div>
                <div><dt>{{ selected.item.teamName ? '团队' : '来源' }}</dt><dd>{{ selected.item.teamName || (selected.tone === 'security' ? '系统通知' : selected.label) }}</dd></div>
                <div><dt>时间</dt><dd>{{ formatTime(selected.item.createdAt) }}</dd></div>
              </dl>
              <footer v-if="$slots.actions || (securityLink && selected.tone === 'security' && !selected.metric)" class="actions">
                <RouterLink v-if="securityLink && selected.tone === 'security' && !selected.metric" class="sk-btn sk-btn-primary" :to="{ name: 'security' }">查看安全中心</RouterLink>
                <slot name="actions" :item="selected.item" />
              </footer>
            </div>
          </section>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.inbox-page { overflow: auto; }
.inbox { container: notification-inbox / inline-size; display: flex; flex-direction: column; gap: 14px; min-width: 0; color: var(--text); }
.inbox-head { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px; padding: 14px 20px; background: var(--bg-card); border: 1px solid var(--card-border); border-inline-start: 3px solid var(--accent); border-radius: var(--r-md, 6px); box-shadow: var(--shadow-card); }
.inbox-brand, .tools { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; min-width: 0; }
h1 { margin: 0 6px 0 0; font-size: 18px; font-weight: 600; line-height: 1.35; letter-spacing: -0.01em; }
.count-pill, .status-pill, .team-badge, .kind { display: inline-flex; align-items: center; gap: 4px; padding: 3px 8px; border: 1px solid var(--border); border-radius: var(--r-pill); background: var(--bg-subtle); color: var(--text-muted); font: inherit; font-size: 12px; line-height: 1.4; }
.count-pill { cursor: pointer; font-variant-numeric: tabular-nums; }
.count-pill.has-unread, .status-pill.is-unread { background: var(--accent-soft); border-color: var(--accent-border); color: var(--accent); }
.risk-count { background: var(--danger-soft); border-color: var(--danger-border); color: var(--danger-text); }
.inbox :deep(.sk-btn) { display: inline-flex; align-items: center; justify-content: center; gap: 6px; min-height: 32px; height: auto; padding: 5px 10px; border: 1px solid var(--border-strong); border-radius: 6px; background: var(--bg-card); color: var(--text); font-size: 12px; line-height: 20px; box-shadow: none; white-space: nowrap; cursor: pointer; transition: background-color var(--dur-fast) var(--ease-out); }
.inbox :deep(.sk-btn-primary) { background: var(--accent-soft); border-color: var(--accent-border); color: var(--accent); }
.inbox :deep(.sk-btn-danger) { color: var(--danger-text); border-color: var(--danger-border); background: var(--danger-soft); }
.inbox :deep(.sk-btn:hover:not(:disabled)) { background: var(--bg-hover); border-color: var(--accent-border); }
.inbox :deep(.sk-btn:disabled) { opacity: .5; cursor: not-allowed; }
.state-wrap { padding: 20px; border: 1px solid var(--card-border); border-radius: 10px; background: var(--bg-card); }
.inbox-grid { display: grid; grid-template-columns: minmax(320px, 38%) minmax(0, 1fr); min-height: calc(100dvh - 210px); background: var(--bg-card); border: 1px solid var(--card-border); border-radius: 10px; overflow: hidden; box-shadow: var(--shadow-card); }
.inbox-grid.is-empty { grid-template-columns: minmax(0, 1fr); min-height: 0; }
.list { min-width: 0; border-inline-end: 1px solid var(--card-border); }
.is-empty .list { border-inline-end: 0; }
.split-bar { box-sizing: border-box; display: flex; align-items: center; justify-content: space-between; gap: 8px; min-height: 48px; padding: 7px 12px; border-bottom: 1px solid var(--card-border); background: var(--bg-subtle); }
.filters { padding-block: 0; }
.filter-tabs { display: flex; align-self: stretch; }
.tab { border: 0; border-bottom: 2px solid transparent; padding: 0 10px; background: transparent; color: var(--text-muted); font: inherit; font-size: 13px; cursor: pointer; }
.tab[aria-pressed='true'] { color: var(--accent); border-bottom-color: var(--accent); font-weight: 600; }
.tab:hover { color: var(--accent); }
.unread-filter { flex: none; border: 1px solid var(--border-strong); border-radius: var(--r-pill); background: var(--bg-card); color: var(--text-muted); height: 26px; padding: 0 9px; font: inherit; font-size: 12px; cursor: pointer; }
.unread-filter[aria-pressed='true'] { background: var(--accent-soft); border-color: var(--accent-border); color: var(--accent); }
.list-search { padding: 10px 12px; border-bottom: 1px solid var(--border); }
.search-box { position: relative; display: flex; align-items: center; }
.search-box svg { position: absolute; left: 10px; width: 16px; height: 16px; fill: none; stroke: var(--text-faint); stroke-width: 1.8; pointer-events: none; }
.search-box input { box-sizing: border-box; min-width: 0; width: 100%; height: 36px; padding: 0 30px 0 32px; border: 1px solid var(--border-strong); border-radius: 9px; background: var(--bg-input); color: var(--text); font: inherit; font-size: 13px; }
.search-box input::placeholder { color: var(--text-faint); }
.search-box input::-webkit-search-cancel-button { display: none; }
.search-clear { position: absolute; right: 5px; width: 24px; height: 24px; border: 0; border-radius: 6px; background: transparent; color: var(--text-muted); cursor: pointer; }
.search-clear:hover { background: var(--bg-hover); }
.list-body { padding: 0 0 12px; }
.day { margin: 0; padding: 10px 14px 6px; color: var(--text-faint); font-size: 12px; font-weight: 500; }
.notification-row { position: relative; border-inline-start: 3px solid transparent; border-bottom: 1px solid var(--border); }
.notification-row.unread { border-inline-start-color: var(--accent); }
.notification-row.security, .notification-row.alert:not(.mild):not(.warn) { border-inline-start-color: var(--danger); }
.notification-row.warn { border-inline-start-color: var(--warn); }
.notification-row.active { background: var(--accent-soft); }
.notification-row:not(.active):hover { background: var(--bg-hover); }
.notification-summary { display: grid; gap: 6px; width: 100%; padding: 12px 14px 14px 11px; text-align: start; background: transparent; border: 0; color: var(--text); font: inherit; cursor: pointer; }
.row-meta { display: flex; align-items: center; gap: 6px; min-width: 0; }
.row-meta time { margin-inline-start: auto; flex: none; }
.kind { padding: 1px 7px; font-weight: 500; }
.kind.system, .kind.team, .kind.mild { background: var(--accent-soft); color: var(--accent); border-color: var(--accent-border); }
.kind.security, .kind.alert:not(.mild):not(.warn) { background: var(--danger-soft); color: var(--danger-text); border-color: var(--danger-border); }
.kind.warn { background: var(--warn-soft); color: var(--warn-text); border-color: var(--warn-border); }
.team-badge { display: block; min-width: 0; max-width: 110px; padding: 1px 6px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; background: var(--bg-card); }
.priority { font-family: var(--font-mono); font-size: 11px; color: var(--danger-text); }
.notification-summary strong, .notification-preview { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; overflow-wrap: anywhere; }
.notification-summary strong { font-size: 14px; line-height: 1.5; font-weight: 500; }
.unread .notification-summary strong { font-weight: 600; }
.notification-preview { color: var(--text-muted); font-size: 13px; line-height: 1.6; }
time { color: var(--text-faint); font-size: 12px; font-variant-numeric: tabular-nums; }
.list-more { display: flex; justify-content: center; padding: 12px; }
.notification-detail { min-width: 0; overflow-wrap: anywhere; }
.detail-bar { gap: 10px; }
.detail-badges, .detail-quick { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; min-width: 0; }
.detail-badges { flex-wrap: nowrap; }
.detail-badges .kind, .detail-badges .status-pill { flex: none; }
.detail-badges time { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.detail-quick { justify-content: flex-end; flex: none; }
.detail-inner { padding: 20px 24px; }
.notification-detail h2 { margin: 0 0 18px; color: var(--text); font-size: 18px; font-weight: 600; line-height: 1.4; }
.telemetry { display: flex; align-items: center; flex-wrap: wrap; gap: 14px; margin-bottom: 18px; padding: 14px 16px; border: 1px solid var(--danger-border); border-inline-start: 3px solid var(--danger); border-radius: 8px; background: var(--danger-soft); color: var(--danger-text); }
.metric { font-size: 28px; font-weight: 600; font-variant-numeric: tabular-nums; }
.telemetry-summary { display: grid; gap: 4px; font-size: 12px; }
.telemetry a { margin-inline-start: auto; color: var(--danger-text); font-size: 12px; text-underline-offset: 3px; }
.detail-surface { padding: 16px 18px; border: 1px solid var(--border); border-radius: 8px; background: var(--bg-subtle); }
.notification-text { margin: 0; color: var(--text); white-space: pre-wrap; font-size: 14px; line-height: 1.9; overflow-wrap: anywhere; }
.notification-text :deep(p) { margin: 0 0 10px; }
.notification-text :deep(p:last-child) { margin-bottom: 0; }
.notification-text :deep(a) { color: var(--accent); text-decoration: underline; text-underline-offset: 3px; }
.notification-text :deep(img) { max-width: 100%; height: auto; border-radius: 6px; }
.notification-key { display: inline; padding: 1px 5px; border-radius: 4px; box-decoration-break: clone; -webkit-box-decoration-break: clone; }
.notification-key.account { background: var(--accent-soft); color: var(--accent); }
.notification-key.asset { background: var(--bg-card); color: var(--text); border: 1px solid var(--border-strong); }
.notification-key.command { background: var(--term-bg); color: var(--term-text); font-family: var(--font-mono); font-size: .92em; }
.notification-key.risk { background: var(--danger-soft); color: var(--danger-text); font-weight: 600; }
.detail-facts { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px 18px; margin: 20px 0 0; padding-block: 16px; border-block: 1px solid var(--border); }
.detail-facts dt { margin-bottom: 5px; color: var(--text-faint); font-size: 12px; }
.detail-facts dd { margin: 0; color: var(--text-muted); font-size: 13px; font-variant-numeric: tabular-nums; }
.actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; padding-top: 18px; }
.inbox .back { display: none; }
.inbox :is(button, input, a):focus-visible, .inbox :deep(.sk-btn:focus-visible) { outline: 2px solid var(--accent); outline-offset: 2px; box-shadow: none; }
@container notification-inbox (min-width: 1200px) {
  .detail-facts { grid-template-columns: repeat(4, minmax(0, 1fr)); }
}
@container notification-inbox (max-width: 780px) {
  .inbox-head { padding: 14px; }
  .tools { width: 100%; }
  .inbox-grid { display: block; min-height: 420px; }
  .list { border-inline-end: 0; }
  .split-bar { min-height: 48px; }
  .detail-bar { flex-direction: row; align-items: center; flex-wrap: wrap; }
  .notification-detail { display: none; }
  .reading .list { display: none; }
  .reading .notification-detail { display: block; }
  .detail-inner { padding: 18px; }
  .inbox .back { display: inline-flex; margin-bottom: 16px; }
  .detail-badges { flex-wrap: wrap; }
  .detail-badges time { white-space: normal; }
}
</style>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { toErrorText } from '@/api/http'
import { useEdition } from '@/composables/useEdition'
import {
  auditSessionDetail, listAuditHosts, listAuditSessions,
  type AuditHostOption, type AuditSessionDetail, type AuditSessionMessage, type AuditSessionRow,
} from '@/api/audit'
import MdContent from './MdContent.vue'
import PanelPager from './panel/PanelPager.vue'
import PanelState from './panel/PanelState.vue'

const { platformPersonal } = useEdition()
const PAGE_SIZE = 20
const hosts = ref<AuditHostOption[]>([])
const hostError = ref('')
const items = ref<AuditSessionRow[]>([])
const total = ref(0)
const page = ref(0)
const loading = ref(true)
const loadError = ref('')
const emptyFilters = { operator:'', hostId:'', from:'', to:'', keyword:'' }
const filters = ref({ ...emptyFilters })
const applied = ref({ ...emptyFilters })
const advanced = ref(false)
const filterError = ref('')
const isFiltered = computed(() => Object.values(applied.value).some(Boolean))
let request = 0
let hostRequest = 0
const detailOpen = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detail = ref<AuditSessionDetail | null>(null)
const selected = ref<AuditSessionRow | null>(null)
const meta = computed(() => detail.value ?? selected.value)
const messages = computed(() => detail.value?.messages.filter(m => m.role !== 'system') ?? [])
let detailSequence = 0
let detailAbort: AbortController | null = null

function fmtTime(value: string) {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('zh-CN', { hour12:false })
}
function scopeName(row: AuditSessionRow) {
  if (row.groupId != null) return '资源组 #' + row.groupId
  if (row.hostId != null) return row.hostName || '主机 #' + row.hostId
  return row.groupId === null ? '全部主机' : '范围未记录'
}
const taskModes: Record<string,string> = { DIAGNOSE:'故障排查', DEPLOY:'部署', MATERIAL:'材料解读' }
function runLabel(row: AuditSessionRow) {
  if (row.running === true) return '正在执行'
  if (row.status === 'ARCHIVED') return '已归档'
  if (row.status === 'ACTIVE') return row.running === false ? '可继续' : '会话开放'
  return row.status || '状态未知'
}
function rounds(row: AuditSessionRow) { return row.roundCount == null ? '轮次未记录' : row.roundCount + ' 轮' }

async function loadHosts() {
  const turn = ++hostRequest
  hostError.value = ''
  try {
    const r = await listAuditHosts()
    if (turn !== hostRequest) return
    if (r.code !== 0 || !r.data) throw new Error(r.message || '读取主机列表失败')
    hosts.value = r.data
  } catch (e) { if (turn === hostRequest) hostError.value = toErrorText(e,'读取主机列表失败') }
}
async function load() {
  const turn = ++request
  const p = new URLSearchParams({ page:String(page.value), size:String(PAGE_SIZE) })
  const f = applied.value
  for (const key of ['hostId','from','to','keyword','operator'] as const) {
    if (f[key] && !(key === 'operator' && platformPersonal.value)) p.set(key,f[key])
  }
  loading.value = true
  loadError.value = ''
  try {
    const r = await listAuditSessions(p.toString())
    if (turn !== request) return
    if (r.code !== 0 || !r.data) throw new Error(r.message || '加载会话审计失败')
    const last = Math.max(0,Math.ceil(r.data.total/PAGE_SIZE)-1)
    if (page.value > last) { page.value=last; await load(); return }
    items.value = r.data.items
    total.value = r.data.total
  } catch (e) {
    if (turn === request) { items.value=[]; total.value=0; loadError.value=toErrorText(e,'加载会话审计失败') }
  } finally { if (turn === request) loading.value=false }
}
function apply() {
  const f = filters.value
  if (f.from && f.to && f.from > f.to) {
    advanced.value = true
    filterError.value = '结束日期不能早于开始日期'
    return
  }
  filterError.value = ''
  applied.value = { ...f, keyword:f.keyword.trim(), operator:platformPersonal.value ? '' : f.operator.trim() }
  page.value=0
  void load()
}
function reset() { filters.value={...emptyFilters}; apply() }
function day(offset: number) {
  const d = new Date()
  d.setDate(d.getDate()+offset)
  return [d.getFullYear(), String(d.getMonth()+1).padStart(2,'0'), String(d.getDate()).padStart(2,'0')].join('-')
}
function datePreset(days: number) {
  filters.value.from=days ? day(1-days) : ''
  filters.value.to=days ? day(0) : ''
  apply()
}
function goPage(next: number) { page.value=next; void load() }
async function openDetail(row: AuditSessionRow) {
  const turn = ++detailSequence
  detailAbort?.abort()
  const abort = new AbortController()
  detailAbort=abort
  selected.value=row
  detailOpen.value=true
  detailLoading.value=true
  detailError.value=''
  detail.value=null
  try {
    const r = await auditSessionDetail(row.id,abort.signal)
    if (turn !== detailSequence) return
    if (r.code !== 0) throw new Error(r.message || '读取会话回放失败')
    if (r.data?.id !== row.id) throw new Error('返回的记录与所选会话不一致，请重新读取')
    detail.value=r.data
  } catch (e) {
    if (turn === detailSequence) detailError.value=toErrorText(e,'读取会话回放失败')
  } finally { if (turn === detailSequence) detailLoading.value=false }
}
watch(detailOpen, open => {
  if (!open) { ++detailSequence; detailAbort?.abort(); detailAbort=null; detail.value=null; selected.value=null }
}, {flush:'sync'})
function toolCalls(msg: AuditSessionMessage): Array<{name:string; text:string}> {
  if (!msg.toolCallsJson) return []
  try {
    const calls = JSON.parse(msg.toolCallsJson)
    if (!Array.isArray(calls)) return []
    return calls.map(call => {
      const fn=call?.function
      const raw=typeof fn?.arguments === 'string' ? fn.arguments : JSON.stringify(fn?.arguments ?? {})
      let text=raw
      try { const args=JSON.parse(raw); if (typeof args?.command === 'string') text=args.command } catch { /* 保留旧格式原文 */ }
      return {name:String(fn?.name || '工具'),text}
    })
  } catch { return [] }
}
function speaker(role: string) {
  return ({ user:'用户', assistant:'AI 助手', tool:'工具结果' } as Record<string,string>)[role] || role
}
function modeTone(mode?: string | null) {
  if (mode === 'DEPLOY') return 'mode-deploy'
  if (mode === 'MATERIAL') return 'mode-material'
  return 'mode-diagnose'
}
function actorInitial(row: AuditSessionRow) {
  const s = (row.nickname || row.createdBy || '').trim()
  return s ? s.slice(0, 1).toUpperCase() : '?'
}
onMounted(() => { void loadHosts(); void load() })
onBeforeUnmount(() => { ++request; ++hostRequest; ++detailSequence; detailAbort?.abort() })
</script>

<template>
  <section class="session-panel" aria-labelledby="sessions-heading">
    <header class="panel-heading">
      <div class="title-line">
        <h2 id="sessions-heading">AI 会话记录</h2>
        <span v-if="!loading && !loadError" class="count-pill">{{ isFiltered ? '匹配' : '共' }} {{ total }} 条</span>
      </div>
      <span class="scope-badge">{{ platformPersonal ? '本账号' : '平台范围' }}</span>
    </header>

    <form class="session-filters" role="search" aria-label="筛选会话" @submit.prevent="apply">
      <div class="filter-bar">
        <div class="search-field">
          <svg class="search-icon" viewBox="0 0 20 20" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
            <circle cx="9" cy="9" r="6" />
            <path d="M13.5 13.5L17 17" stroke-linecap="round" />
          </svg>
          <input v-model="filters.keyword" type="search" class="ctrl-input ctrl-search" aria-label="标题关键词" placeholder="搜索会话标题…" />
        </div>
        <select v-model="filters.hostId" class="ctrl-select" aria-label="目标主机">
          <option value="">全部主机</option>
          <option v-for="h in hosts" :key="h.id" :value="String(h.id)">{{ h.name }}</option>
        </select>
        <button
          type="button"
          class="sk-btn more-toggle"
          :class="{ 'is-active': advanced || applied.from || applied.to || applied.operator }"
          :aria-expanded="advanced"
          aria-controls="audit-session-more"
          @click="advanced=!advanced"
        >
          更多筛选
          <span v-if="applied.from || applied.to || applied.operator" class="active-dot" aria-hidden="true" />
        </button>
        <button type="submit" class="sk-btn sk-btn-primary query-btn">查询</button>
        <button v-if="isFiltered" type="button" class="link-btn reset-btn" @click="reset">重置筛选</button>
      </div>

      <div v-if="advanced" id="audit-session-more" class="more-filters">
        <label v-if="!platformPersonal">用户账号<input v-model="filters.operator" class="ctrl-input" placeholder="完整登录账号" /></label>
        <label>开始日期<input v-model="filters.from" type="date" class="ctrl-input" :max="filters.to || undefined" /></label>
        <label>结束日期<input v-model="filters.to" type="date" class="ctrl-input" :min="filters.from || undefined" /></label>
        <div class="date-presets" role="group" aria-label="最后活动日期">
          <button type="button" class="preset-pill" @click="datePreset(1)">今天</button>
          <button type="button" class="preset-pill" @click="datePreset(7)">近 7 天</button>
          <button type="button" class="preset-pill" @click="datePreset(0)">全部日期</button>
        </div>
      </div>

      <span v-if="(applied.from || applied.to || applied.operator) && !advanced" class="filter-summary">
        {{ [applied.operator, (applied.from || applied.to) && ((applied.from || '最早') + ' 至 ' + (applied.to || '今天'))].filter(Boolean).join(' · ') }}
      </span>
      <p v-if="filterError" class="filter-error" role="alert">{{ filterError }}</p>
      <p v-if="hostError" class="filter-error" role="alert">{{ hostError }} <button type="button" class="link-btn" @click="loadHosts">重读主机</button></p>
    </form>

    <PanelState v-if="loadError" kind="error" title="会话记录读取失败" :message="loadError" @retry="load" />
    <PanelState v-else-if="loading" kind="loading" title="正在读取会话记录…" />
    <PanelState v-else-if="!items.length" kind="empty" :title="isFiltered ? '无符合条件的会话' : '暂无可回放的会话'" />
    <template v-else>
      <div class="table-wrap">
        <table class="sessions" aria-label="会话审计记录">
          <thead>
            <tr>
              <th scope="col">会话</th>
              <th scope="col">用户 / 目标范围</th>
              <th scope="col">最后活动</th>
              <th scope="col">状态</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in items" :key="row.id">
              <th scope="row" class="session-col">
                <button type="button" class="subject" :title="row.title" @click="openDetail(row)">
                  {{ row.title || '未命名会话' }}
                </button>
                <small class="meta-strip">
                  <span class="meta-id">#{{ row.id }}</span>
                  <span class="meta-rounds">{{ rounds(row) }}</span>
                  <span v-if="taskModes[row.taskMode || '']" class="meta-mode" :class="modeTone(row.taskMode)">
                    {{ taskModes[row.taskMode!] }}
                  </span>
                  <span v-if="row.modelUsed" class="meta-model">{{ row.modelUsed }}</span>
                </small>
              </th>
              <td class="actor">
                <div class="actor-head">
                  <span class="actor-avatar" aria-hidden="true">{{ actorInitial(row) }}</span>
                  <div class="actor-names">
                    <strong>{{ row.nickname || row.createdBy || '未记录用户' }}</strong>
                    <small v-if="row.nickname && row.createdBy !== row.nickname" class="actor-login">@{{ row.createdBy }}</small>
                  </div>
                </div>
                <span class="scope-chip" :class="{ 'is-all': row.hostId == null && row.groupId == null }">
                  <span class="scope-dot" aria-hidden="true" />
                  {{ scopeName(row) }}
                </span>
              </td>
              <td class="stamp">
                <time :datetime="row.updatedAt">{{ fmtTime(row.updatedAt) }}</time>
              </td>
              <td class="state-col">
                <span
                  class="run-state"
                  :class="{
                    working: row.running,
                    archived: row.status === 'ARCHIVED',
                    ready: !row.running && row.status === 'ACTIVE',
                  }"
                >
                  <span class="state-dot" aria-hidden="true" />
                  {{ runLabel(row) }}
                </span>
              </td>
              <td class="open">
                <button type="button" class="replay-btn" :aria-label="'回放会话 #' + row.id" @click="openDetail(row)">
                  回放
                  <svg viewBox="0 0 16 16" width="12" height="12" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
                    <path d="M6 4l4 4-4 4" stroke-linecap="round" stroke-linejoin="round" />
                  </svg>
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <PanelPager :page="page" :page-size="PAGE_SIZE" :total="total" @update:page="goPage" />
    </template>

    <el-dialog v-model="detailOpen" title="会话回放" width="min(860px, 94vw)" append-to-body align-center>
      <div class="replay" v-if="meta">
        <header class="replay-heading">
          <div class="replay-title-wrap">
            <small class="replay-sub">#{{ meta.id }} · {{ rounds(meta) }}</small>
            <h3>{{ meta.title || '未命名会话' }}</h3>
          </div>
          <span
            class="run-state"
            :class="{
              working: meta.running,
              archived: meta.status === 'ARCHIVED',
              ready: !meta.running && meta.status === 'ACTIVE',
            }"
          >
            <span class="state-dot" aria-hidden="true" />
            {{ runLabel(meta) }}
          </span>
        </header>
        <dl class="facts">
          <div class="fact-item"><dt>用户</dt><dd>{{ meta.nickname || meta.createdBy }}<template v-if="meta.nickname && meta.createdBy !== meta.nickname">（{{ meta.createdBy }}）</template></dd></div>
          <div class="fact-item"><dt>目标范围</dt><dd>{{ scopeName(meta) }}</dd></div>
          <div class="fact-item"><dt>模型</dt><dd>{{ meta.modelUsed || '未记录' }}</dd></div>
          <div class="fact-item"><dt>创建时间</dt><dd class="mono-val">{{ fmtTime(meta.createdAt) }}</dd></div>
          <div class="fact-item"><dt>最后活动</dt><dd class="mono-val">{{ fmtTime(meta.updatedAt) }}</dd></div>
        </dl>
        <PanelState v-if="detailLoading" kind="loading" title="正在读取回放…" />
        <PanelState v-else-if="detailError" kind="error" title="无法读取会话回放" :message="detailError" @retry="selected && openDetail(selected)" />
        <p v-else-if="!messages.length" class="empty-replay">该会话暂无可回放的消息</p>
        <ol v-else class="timeline" aria-label="会话消息">
          <li v-for="(m,i) in messages" :key="i" :class="['turn','role-'+m.role]">
            <strong>{{ speaker(m.role) }}</strong>
            <template v-if="m.role==='user' || m.role==='assistant'">
              <MdContent v-if="m.content" :text="m.content" :interactive="false" />
              <details v-if="m.reasoningContent"><summary>思考过程</summary><pre>{{ m.reasoningContent }}</pre></details>
              <details v-if="m.role==='assistant' && m.toolCallsJson">
                <summary>工具调用</summary>
                <div v-for="(c,ci) in toolCalls(m)" :key="ci"><b>{{ c.name }}</b><pre>{{ c.text || '（无参数）' }}</pre></div>
              </details>
            </template>
            <details v-else><summary>{{ m.role==='tool' ? '查看工具输出' : '查看记录内容' }}</summary><pre>{{ m.content || '（空）' }}</pre></details>
          </li>
        </ol>
      </div>
    </el-dialog>
  </section>
</template>

<style scoped>
.session-panel {
  container: session-audit / inline-size;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
  min-width: 0;
  overflow: hidden;
}

.panel-heading,
.title-line,
.filter-bar,
.more-filters,
.date-presets,
.replay-heading {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 12px;
}
.panel-heading,
.replay-heading {
  justify-content: space-between;
}
.panel-heading {
  padding: 16px 20px 14px;
  border-bottom: 1px solid var(--border);
}
.panel-heading h2 {
  position: relative;
  margin: 0;
  padding-left: 12px;
  font-size: 16px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--text);
}
.panel-heading h2::before {
  content: '';
  position: absolute;
  left: 0;
  top: 50%;
  width: 4px;
  height: 15px;
  margin-top: -7.5px;
  border-radius: 10px;
  background: var(--accent);
}
.count-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 10px;
  border-radius: 999px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 12px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.scope-badge {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--text-muted);
  font-size: 12px;
  font-weight: 500;
}

.session-filters {
  display: grid;
  gap: 10px;
  padding: 12px 20px;
  background: color-mix(in srgb, var(--bg-subtle) 78%, var(--bg-card));
  border-bottom: 1px solid var(--border);
}
.search-field {
  position: relative;
  display: inline-flex;
  align-items: center;
  flex: 0 1 250px;
}
.search-icon {
  position: absolute;
  left: 10px;
  color: var(--text-faint, var(--text-muted));
  pointer-events: none;
}
.ctrl-input,
.ctrl-select {
  box-sizing: border-box;
  height: 34px;
  padding: 0 11px;
  border: 1px solid var(--border-strong);
  border-radius: 8px;
  background: var(--bg-card);
  color: var(--text);
  font: inherit;
  font-size: 13px;
  min-width: 0;
  max-width: 100%;
  transition: border-color var(--dur-fast), box-shadow var(--dur-fast);
}
.ctrl-search {
  width: 100%;
  padding-left: 31px;
}
.ctrl-select {
  width: 168px;
  padding-right: 28px;
  appearance: none;
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='12' height='12' viewBox='0 0 12 12' fill='none'%3E%3Cpath d='M3 4.5L6 7.5L9 4.5' stroke='%23646a73' stroke-width='1.5' stroke-linecap='round' stroke-linejoin='round'/%3E%3C/svg%3E");
  background-repeat: no-repeat;
  background-position: right 10px center;
  cursor: pointer;
}
.ctrl-input:hover,
.ctrl-select:hover {
  border-color: color-mix(in srgb, var(--accent) 45%, var(--border-strong));
}
.ctrl-input:focus,
.ctrl-select:focus {
  outline: none;
  border-color: var(--accent);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--accent) 14%, transparent);
}
.more-toggle {
  position: relative;
  height: 34px;
  padding: 0 13px;
  border-radius: 8px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.more-toggle.is-active {
  border-color: var(--accent-border);
  color: var(--accent);
  background: var(--accent-soft);
}
.active-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--accent);
}
.query-btn {
  height: 34px;
  padding: 0 16px;
  border-radius: 8px;
  font-weight: 600;
}
.reset-btn {
  font-size: 13px;
  padding: 4px 8px;
}

.more-filters {
  align-items: flex-end;
  padding: 12px 14px;
  border-radius: 9px;
  background: var(--bg-card);
  border: 1px solid var(--border);
}
.more-filters label {
  display: grid;
  gap: 4px;
  color: var(--text-muted);
  font-size: 12px;
  font-weight: 500;
}
.date-presets {
  min-height: 34px;
  gap: 6px;
}
.preset-pill {
  height: 28px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px solid var(--border-strong);
  background: var(--bg-subtle);
  color: var(--text-muted);
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: color var(--dur-fast), background-color var(--dur-fast), border-color var(--dur-fast), transform var(--dur-fast);
}
.preset-pill:hover {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}
.filter-summary {
  color: var(--text-muted);
  font-size: 12px;
}
.filter-error {
  margin: 0;
  color: var(--danger-text, var(--danger));
  font-size: 12.5px;
}

.table-wrap {
  width: 100%;
  overflow-x: auto;
}
.sessions {
  width: 100%;
  table-layout: fixed;
  border-collapse: collapse;
  font-size: var(--fs-sm);
  text-align: left;
}
.sessions th,
.sessions td {
  border-top: 1px solid var(--border);
  padding: 14px 18px;
  vertical-align: middle;
  overflow-wrap: anywhere;
}
.sessions thead th {
  height: 40px;
  padding-block: 0;
  border-top: 0;
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.03em;
  white-space: nowrap;
}
.sessions tbody th { width: 43%; font-weight: 400; }
.sessions .actor { width: 21%; }
.sessions .stamp { width: 17%; font-variant-numeric: tabular-nums; }
.sessions .state-col { width: 11%; }
.sessions .open { width: 88px; text-align: center; }
.sessions tbody tr {
  transition: background var(--dur-fast);
}
.sessions tbody tr:hover {
  background: color-mix(in srgb, var(--accent) 3.2%, var(--bg-card));
}

.subject {
  display: -webkit-box;
  -webkit-line-clamp: 1;
  -webkit-box-orient: vertical;
  overflow: hidden;
  text-align: left;
  width: 100%;
  color: var(--text);
  border: 0;
  background: none;
  padding: 0;
  cursor: pointer;
  font: 600 14px/1.45 var(--font-sans, inherit);
  letter-spacing: -0.01em;
  transition: color var(--dur-fast);
}
.subject:hover {
  color: var(--accent);
}
.meta-strip {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 5px;
  margin-top: 7px;
  font-size: 11.5px;
}
.meta-id {
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--text-muted);
  font-family: var(--font-mono);
  font-weight: 600;
}
.meta-rounds {
  padding: 1px 7px;
  border-radius: 5px;
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}
.meta-mode {
  padding: 1px 7px;
  border-radius: 999px;
  font-weight: 600;
  border: 1px solid transparent;
}
.meta-mode.mode-diagnose {
  color: var(--tone-sky);
  background: color-mix(in srgb, var(--tone-sky) 12%, var(--bg-card));
  border-color: color-mix(in srgb, var(--tone-sky) 26%, transparent);
}
.meta-mode.mode-deploy {
  color: var(--tone-emerald);
  background: color-mix(in srgb, var(--tone-emerald) 12%, var(--bg-card));
  border-color: color-mix(in srgb, var(--tone-emerald) 26%, transparent);
}
.meta-mode.mode-material {
  color: var(--tone-violet);
  background: color-mix(in srgb, var(--tone-violet) 12%, var(--bg-card));
  border-color: color-mix(in srgb, var(--tone-violet) 26%, transparent);
}
.meta-model {
  padding: 1px 7px;
  border-radius: 5px;
  background: color-mix(in srgb, var(--accent) 7%, var(--bg-card));
  border: 1px solid color-mix(in srgb, var(--accent) 20%, transparent);
  color: var(--accent);
  font-family: var(--font-mono);
  font-size: 11px;
  font-weight: 500;
}

.actor-head {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.actor-avatar {
  flex: none;
  display: grid;
  place-items: center;
  width: 24px;
  height: 24px;
  border-radius: 7px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 11.5px;
  font-weight: 700;
}
.actor-names {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 2px 5px;
  min-width: 0;
}
.actor-names strong {
  font-size: 13px;
  font-weight: 600;
  color: var(--text);
}
.actor-login {
  font-size: 11.5px;
  color: var(--text-muted);
}
.scope-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-top: 6px;
  padding: 2px 8px;
  border-radius: 6px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 500;
  max-width: 100%;
}
.scope-chip.is-all {
  color: var(--accent);
  background: var(--accent-soft);
  border-color: var(--accent-border);
}
.scope-dot {
  flex: none;
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--success);
}
.scope-chip.is-all .scope-dot {
  background: var(--accent);
}

.stamp time {
  font-size: 12.5px;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}

.run-state {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-muted);
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
}
.state-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}
.run-state.ready {
  color: var(--tone-emerald);
  background: color-mix(in srgb, var(--tone-emerald) 12%, var(--bg-card));
  border-color: color-mix(in srgb, var(--tone-emerald) 26%, transparent);
}
.run-state.working {
  color: var(--accent);
  background: var(--accent-soft);
  border-color: var(--accent-border);
}
.run-state.working .state-dot {
  animation: auditPulse 1.4s ease-in-out infinite;
}
.run-state.archived {
  border-style: dashed;
  color: var(--text-muted);
}

.replay-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 3px;
  height: 28px;
  padding: 0 11px;
  border-radius: 7px;
  border: 1px solid var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
  font: inherit;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  transition: color var(--dur-fast), background-color var(--dur-fast), border-color var(--dur-fast), transform var(--dur-fast);
}
.replay-btn:hover {
  background: var(--accent);
  border-color: var(--accent);
  color: #fff;
}

.session-panel :deep(.p-pager) {
  padding: 12px 18px;
}

.replay {
  min-width: 0;
  display: grid;
  gap: 14px;
}
.replay-heading {
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
}
.replay-title-wrap {
  display: grid;
  gap: 3px;
  min-width: 0;
}
.replay-sub {
  color: var(--text-muted);
  font-size: 12px;
  font-family: var(--font-mono);
}
.replay-heading h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  color: var(--text);
  overflow-wrap: anywhere;
}
.facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 10px;
  margin: 0;
}
.fact-item {
  padding: 9px 12px;
  border-radius: 8px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
}
.facts dt {
  color: var(--text-muted);
  font-size: 11.5px;
}
.facts dd {
  margin: 3px 0 0;
  overflow-wrap: anywhere;
  font-size: 13px;
  font-weight: 500;
  color: var(--text);
}
.mono-val {
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}
.empty-replay {
  padding: 20px 0;
  text-align: center;
  color: var(--text-muted);
  font-size: 13px;
}
.timeline {
  margin: 0;
  padding: 0;
  list-style: none;
  display: grid;
  gap: 10px;
}
.turn {
  padding: 12px 15px;
  border-radius: 10px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  border-left: 3px solid var(--border-strong);
  overflow-wrap: anywhere;
}
.turn.role-user {
  background: color-mix(in srgb, var(--accent) 5%, var(--bg-card));
  border-color: color-mix(in srgb, var(--accent) 20%, var(--border));
  border-left-color: var(--accent);
}
.turn.role-assistant {
  background: var(--bg-card);
  border-left-color: var(--success);
}
.turn > strong {
  display: inline-block;
  margin: 0 0 6px;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--bg-card);
  border: 1px solid var(--border);
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 600;
}
.turn.role-user > strong {
  color: var(--accent);
  border-color: var(--accent-border);
  background: var(--accent-soft);
}
.turn details {
  margin: 8px 0 0;
}
.turn summary {
  cursor: pointer;
  color: var(--accent);
  font-size: 12.5px;
  font-weight: 500;
}
.turn pre {
  margin: 6px 0 0;
  padding: 10px 12px;
  background: var(--term-bg);
  color: var(--term-text);
  border: 1px solid var(--term-border);
  border-radius: 8px;
  font: 12px/1.6 var(--font-mono);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-height: 260px;
  overflow: auto;
}

@keyframes auditPulse {
  0%, 100% { opacity: 1; transform: scale(1); }
  50% { opacity: 0.45; transform: scale(1.25); }
}

@container session-audit (max-width: 720px) {
  .panel-heading,
  .session-filters {
    padding-inline: 12px;
  }
  .search-field,
  .ctrl-select {
    flex: 1 1 150px;
    width: auto;
  }
  .sessions,
  .sessions tbody {
    display: block;
  }
  .sessions thead {
    position: absolute;
    width: 1px;
    height: 1px;
    clip-path: inset(50%);
    overflow: hidden;
  }
  .sessions tbody tr {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 8px 10px;
    border-top: 1px solid var(--border);
    padding: 14px 12px;
  }
  .sessions tbody :is(td, th) {
    width: auto;
    padding: 0;
    border: 0;
  }
  .sessions tbody th { grid-column: 1 / -1; }
  .sessions .actor { grid-row: 2; grid-column: 1; }
  .sessions .stamp { grid-row: 3; grid-column: 1; }
  .sessions .state-col { grid-row: 2; grid-column: 2; align-self: start; }
  .sessions .open { grid-row: 3; grid-column: 2; text-align: right; }
  .more-filters label { flex: 1 1 145px; }
  .session-panel :deep(.p-pager) { flex-wrap: wrap; }
}
</style>

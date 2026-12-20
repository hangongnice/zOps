<script setup lang="ts">
/**
 * 操作日志：平台自己做过什么。
 *
 * <p>数据来自命令审计表 —— 平台里「动过目标机」的动作都会留一条，
 * 包括 AI 自主执行、人工在终端里敲、定时任务、巡检。所以这一页同时是
 * 「操作记录」和「AI 行为记录」，用「资源」这一列区分是谁、动了什么。
 */
import { computed, onMounted, onBeforeUnmount, reactive, ref, watch } from 'vue'
import RIcon from '@/ridge/RIcon.vue'
import { useAuthStore } from '@/stores/auth'
import { useEdition } from '@/composables/useEdition'
import { toErrorText } from '@/api/http'
import { executionResult } from '@/utils/auditResult'
import {
  auditDetail,
  listAuditSources,
  listAudits,
  type AuditDetail,
  type AuditItem,
  type AuditSourceItem,
} from '@/api/audit'
import { listHosts, type Host } from '@/api/host'
import PanelPager from '@/components/panel/PanelPager.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'

const PAGE_SIZE = 20
const props = defineProps<{ auditId?: number; hostId?: number }>()
const auth = useAuthStore()
const { platformPersonal } = useEdition()
const canFilterOperator = computed(() => auth.admin && !platformPersonal.value)

const items = ref<AuditItem[]>([])
const total = ref(0)
const page = ref(0)
const loading = ref(false)
const loadError = ref('')
const hosts = ref<Host[]>([])
const sources = ref<AuditSourceItem[]>([])
const lookupError = ref('')
const sourceLabels = computed(() => {
  const map: Record<string, string> = {}
  sources.value.forEach((s) => {
    map[s.value] = s.label
  })
  return map
})

/** 筛选：资源 / 结果 / 主机 / 操作者 / 关键字。 */
const defaults = {
  source: '',
  result: '',
  hostId: null as number | null,
  operator: '',
  teamId: '', from: '', to: '',
  keyword: '',
}
const filters = reactive({ ...defaults })
const applied = ref({ ...defaults })
const hasFilters = computed(() => Object.values(applied.value).some(Boolean))

const detailOpen = ref(false)
const detail = ref<AuditDetail | null>(null)
const detailError = ref('')
const selectedId = ref<number | null>(null)
let listRequest = 0
let detailRequest = 0

async function load() {
  const request = ++listRequest
  loading.value = true
  loadError.value = ''
  try {
    const p = new URLSearchParams()
    p.set('page', String(page.value))
    p.set('size', String(PAGE_SIZE))
    const f = applied.value
    if (f.teamId) p.set('teamId', String(f.teamId))
    if (f.from) p.set('from', new Date(f.from).toISOString())
    if (f.to) p.set('to', new Date(f.to).toISOString())
    if (f.source) p.set('source', f.source)
    if (f.result) p.set('result', f.result)
    if (f.hostId != null) p.set('hostId', String(f.hostId))
    if (canFilterOperator.value && f.operator) p.set('operator', f.operator)
    if (f.keyword) p.set('keyword', f.keyword)

    const r = await listAudits(p.toString())
    if (request !== listRequest) return
    if (r.code === 0) {
      items.value = Array.isArray(r.data?.items) ? r.data.items : []
      total.value = typeof r.data?.total === 'number' ? r.data.total : 0
    } else {
      loadError.value = r.message || '加载操作日志失败'
    }
  } catch (e) {
    if (request === listRequest) loadError.value = toErrorText(e, '加载操作日志失败')
  } finally {
    if (request === listRequest) loading.value = false
  }
}

function apply() {
  if (filters.from && filters.to && filters.from > filters.to) {
    loadError.value = '开始时间不能晚于结束时间'
    return
  }
  applied.value = { ...filters, operator:canFilterOperator.value ? filters.operator.trim() : '', keyword:filters.keyword.trim() }
  page.value = 0
  void load()
}

watch(canFilterOperator, () => { filters.operator = ''; detailOpen.value = false; apply() })

function resetFilters() {
  Object.assign(filters, defaults)
  apply()
}

function goPage(p: number) {
  page.value = p
  void load()
}

function hostName(id: number | null): string {
  if (id === null) return '—'
  const hit = hosts.value.find((h) => h.id === id)
  return hit?.name || `#${id}`
}

function fmtTime(s: string): string {
  if (!s) return '—'
  const d = new Date(s)
  if (Number.isNaN(d.getTime())) return s
  return d.toLocaleString('zh-CN', { hour12: false })
}

function sourceLabel(row: AuditItem): string {
  return row.sourceLabel || sourceLabels.value[row.source] || row.source || '—'
}

async function openDetail(row: Pick<AuditItem, 'id'>) {
  const request = ++detailRequest
  selectedId.value = row.id
  detail.value = null
  detailError.value = ''
  detailOpen.value = true
  try {
    const r = await auditDetail(row.id)
    if (request !== detailRequest) return
    if (r.code !== 0 || r.data?.id !== row.id) throw new Error(r.message || '未取得所选操作记录')
    detail.value = r.data
  } catch (e) {
    if (request === detailRequest) detailError.value = toErrorText(e, '读取操作详情失败')
  }
}

watch(detailOpen, open => { if (!open) { detailRequest++; detail.value = null } }, {flush:'sync'})
onBeforeUnmount(() => { listRequest++; detailRequest++ })

watch(() => props.auditId, id => {
  if (id !== undefined) void openDetail({ id })
}, { immediate: true })

async function loadOptions() {
  lookupError.value = ''
  const [h, s] = await Promise.allSettled([listHosts(), listAuditSources()])
  if (h.status === 'fulfilled' && h.value.code === 0) hosts.value = h.value.data
  else lookupError.value = '主机选项读取失败'
  if (s.status === 'fulfilled' && s.value.code === 0) sources.value = s.value.data
  else lookupError.value += (lookupError.value ? '，' : '') + '来源选项读取失败'
}
function applyHost(id?: number) {
  detailOpen.value = false
  filters.hostId = id ?? null
  apply()
}
watch(() => props.hostId, applyHost)
onMounted(() => {
  void loadOptions()
  if (props.hostId) applyHost(props.hostId)
  else void load()
})

function resultTone(row: AuditItem) {
  if (!row.allowed) return 'blocked'
  if (row.source === 'SYSTEM' || !Number.isInteger(row.exitCode) || row.exitCode === -1) return 'unknown'
  return row.exitCode === 0 ? 'success' : 'failed'
}

/** 区分真实 Shell 命令与中文可读动作描述，避免中文落入等宽字体造成锯齿与廉价感。 */
function isShellCommand(text?: string | null): boolean {
  const s = (text || '').trim()
  if (!s) return false
  const cjk = (s.match(/[\u4e00-\u9fff]/g) || []).length
  if (cjk >= 2 && cjk / s.length > 0.2) return false
  return /[/$|&;><=`~]|\s--?[a-zA-Z0-9]|^(sudo|docker|systemctl|service|nginx|mysql|psql|redis-cli|cat|ls|ps|ss|df|du|free|top|grep|awk|sed|curl|wget|chmod|chown|tar|apt|yum|dnf|journalctl|crontab|ufw|iptables)\b/i.test(s)
}

function sourceIcon(row: AuditItem): string {
  const key = (row.source || '').toLowerCase()
  if (key.includes('agent')) return 'sparkles'
  if (key.includes('database')) return 'database'
  if (key.includes('website')) return 'globe'
  if (key.includes('host')) return 'server'
  if (key.includes('tool')) return 'wrench'
  if (key.includes('manual') || key.includes('terminal')) return 'square-terminal'
  return 'scroll-text'
}
</script>

<template>
  <section class="audit-records" aria-label="操作日志">
    <form class="filters" role="search" aria-label="筛选操作记录" @submit.prevent="apply">
      <div class="filter-group">
        <select v-model="filters.source" class="ctrl-select" aria-label="操作来源" @change="apply">
          <option value="">全部来源</option>
          <option v-for="s in sources" :key="s.value" :value="s.value">{{ s.label }}</option>
        </select>
        <select v-model="filters.result" class="ctrl-select" aria-label="授权结果" @change="apply">
          <option value="">全部授权结果</option>
          <option value="allowed">已放行</option>
          <option value="blocked">未放行</option>
        </select>
        <select v-model="filters.hostId" class="ctrl-select" aria-label="目标主机" @change="apply">
          <option :value="null">全部主机</option>
          <option v-for="h in hosts" :key="h.id" :value="h.id">{{ h.name }}</option>
        </select>
        <input v-if="canFilterOperator" v-model="filters.operator" class="ctrl-input" aria-label="操作者" placeholder="操作者账号" />
        <div class="search-field">
          <svg class="search-icon" viewBox="0 0 20 20" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
            <circle cx="9" cy="9" r="6" />
            <path d="M13.5 13.5L17 17" stroke-linecap="round" />
          </svg>
          <input v-model="filters.teamId" type="number" min="1" class="ctrl-input" aria-label="团队编号" placeholder="团队编号" />
        <input v-model="filters.from" type="datetime-local" class="ctrl-input" aria-label="审计开始时间" />
        <input v-model="filters.to" type="datetime-local" class="ctrl-input" aria-label="审计结束时间" />
        <input v-model="filters.keyword" type="search" class="ctrl-input ctrl-search" aria-label="搜索命令" placeholder="搜索操作内容或命令…" />
        </div>
      </div>
      <div class="filter-actions">
        <button type="submit" class="sk-btn sk-btn-primary query-btn">查询</button>
        <button v-if="hasFilters" type="button" class="link-btn reset-btn" @click="resetFilters">清除筛选</button>
      </div>
      <span v-if="!loading && !loadError" class="record-count" role="status">{{ total.toLocaleString('zh-CN') }} 条记录</span>
    </form>

    <p v-if="lookupError" class="lookup-error" role="status">
      {{ lookupError }}
      <button type="button" class="link-btn" @click="loadOptions">重试选项</button>
    </p>

    <PanelState v-if="loading" kind="loading" title="正在读取操作记录…" />
    <PanelState v-else-if="loadError" kind="error" title="读取操作日志失败" :message="loadError" @retry="load" />
    <div v-else-if="!items.length" class="empty" role="status">{{ hasFilters ? '无匹配的操作记录' : '暂无操作记录' }}</div>
    <template v-else>
      <div class="table-wrap">
        <table class="events" aria-label="操作记录">
          <thead>
            <tr>
              <th scope="col">操作者 / 时间</th>
              <th scope="col">目标主机</th>
              <th scope="col">操作来源</th>
              <th scope="col">操作内容</th>
              <th scope="col">执行结果</th>
              <th scope="col">证据</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in items" :key="row.id">
              <td class="person">
                <div class="person-cell">
                  <div class="person-info">
                    <strong>{{ row.operator || '未记录' }}</strong>
                    <time :datetime="row.createdAt">{{ fmtTime(row.createdAt) }}</time>
                  </div>
                </div>
              </td>
              <td class="target">
                <span v-if="row.hostId != null" class="host-chip">
                  <RIcon name="server" :size="15" />
                  <span class="host-name">{{ hostName(row.hostId) }}</span>
                </span>
                <span v-else class="host-empty">—</span>
                <small v-if="row.teamId != null" class="team-chip">团队 #{{ row.teamId }}</small>
              </td>
              <td class="source">
                <span class="source-label"><RIcon :name="sourceIcon(row)" :size="15" />{{ sourceLabel(row) }}</span>
              </td>
              <td class="action">
                <div class="action-cell">
                  <code
                    class="action-cmd"
                    :class="isShellCommand(row.command) ? 'is-shell' : 'is-prose'"
                    :title="row.command"
                  >{{ row.command || '未记录操作内容' }}</code>
                </div>
              </td>
              <td class="result">
                <PanelStatus :status="resultTone(row)" :label="executionResult(row)" dot />
                <span v-if="row.durationMs > 0" class="dur-chip">{{ row.durationMs }} ms</span>
              </td>
              <td class="evidence">
                <button type="button" class="detail-btn" :aria-label="'查看记录 ' + row.id + ' 的详情'" @click="openDetail(row)">
                  详情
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

    <el-dialog v-model="detailOpen" title="操作详情" width="min(700px, 94vw)" append-to-body align-center>
      <PanelState v-if="detailError" kind="error" title="读取操作详情失败" :message="detailError" @retry="selectedId != null && openDetail({id:selectedId})" />
      <PanelState v-else-if="!detail" kind="loading" title="正在读取操作详情…" />
      <article v-else class="audit-detail">
        <header class="detail-banner">
          <div class="detail-id-group">
            <span class="detail-id-chip">#{{ detail.id }}</span>
            <strong>记录 #{{ detail.id }}</strong>
          </div>
          <PanelStatus :status="resultTone(detail)" :label="executionResult(detail)" />
        </header>
        <dl class="detail-grid">
          <div class="detail-kv"><dt>操作者</dt><dd>{{ detail.operator || '未记录' }}</dd></div>
          <div class="detail-kv"><dt>时间</dt><dd class="mono-val">{{ fmtTime(detail.createdAt) }}</dd></div>
          <div class="detail-kv">
            <dt>目标主机</dt>
            <dd>
              {{ hostName(detail.hostId) }}
              <RouterLink
                v-if="detail.hostId != null && hosts.some(h => h.id === detail?.hostId)"
                class="host-link"
                :to="{name:'host-detail', params:{id:detail.hostId}}"
                target="_blank"
                rel="noopener"
                title="在新标签页查看主机"
              >查看主机</RouterLink>
            </dd>
          </div>
          <div class="detail-kv"><dt>操作来源</dt><dd>{{ sourceLabel(detail) }}</dd></div>
          <div class="detail-kv"><dt>团队</dt><dd>{{ detail.teamId == null ? '未记录' : '#' + detail.teamId }}</dd></div>
          <div class="detail-kv"><dt>授权结果</dt><dd>{{ detail.allowed ? '已放行' : '未放行' }}</dd></div>
          <div v-if="detail.allowed && detail.exitCode !== -1 && Number.isInteger(detail.exitCode)" class="detail-kv"><dt>退出码</dt><dd class="mono-val">{{ detail.exitCode }}</dd></div>
          <div v-if="detail.durationMs > 0" class="detail-kv"><dt>耗时</dt><dd class="mono-val">{{ detail.durationMs }} ms</dd></div>
        </dl>
        <div class="detail-block">
          <h3>操作内容</h3>
          <pre class="detail-pre">{{ detail.command || '未记录' }}</pre>
        </div>
        <div v-if="detail.rejectReason" class="detail-block">
          <h3>记录原因</h3>
          <pre class="detail-pre is-warn">{{ detail.rejectReason }}</pre>
        </div>
        <div class="detail-block">
          <h3>标准输出</h3>
          <pre class="detail-pre is-term">{{ detail.stdout || '（空）' }}</pre>
        </div>
        <div v-if="detail.stderr" class="detail-block">
          <h3>错误输出</h3>
          <pre class="detail-pre is-err">{{ detail.stderr }}</pre>
        </div>
      </article>
    </el-dialog>
  </section>
</template>

<style scoped>
.audit-records {
  min-width: 0;
  overflow: hidden;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
}

h3 { margin:0 }
.record-count { margin-left:auto;font-size:13px;color:var(--text-muted);font-variant-numeric:tabular-nums }
.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-start;
  gap: 10px 12px;
  padding: 12px 20px;
  background: color-mix(in srgb, var(--bg-subtle) 78%, var(--bg-card));
  border-bottom: 1px solid var(--border);
}
.filter-group,
.filter-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
.ctrl-select,
.ctrl-input {
  box-sizing: border-box;
  height: 34px;
  padding: 0 11px;
  border: 1px solid var(--border-strong);
  border-radius: 8px;
  background: var(--bg-card);
  color: var(--text);
  font: inherit;
  font-size: 13px;
  transition: border-color var(--dur-fast), box-shadow var(--dur-fast);
}
.ctrl-select {
  width: 144px;
  padding-right: 28px;
  appearance: none;
  background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='12' height='12' viewBox='0 0 12 12' fill='none'%3E%3Cpath d='M3 4.5L6 7.5L9 4.5' stroke='%23646a73' stroke-width='1.5' stroke-linecap='round' stroke-linejoin='round'/%3E%3C/svg%3E");
  background-repeat: no-repeat;
  background-position: right 10px center;
  cursor: pointer;
}
.ctrl-input {
  width: 146px;
}
.search-field {
  position: relative;
  display: inline-flex;
  align-items: center;
}
.search-icon {
  position: absolute;
  left: 10px;
  color: var(--text-faint, var(--text-muted));
  pointer-events: none;
}
.ctrl-search {
  width: clamp(230px,20vw,350px);
  padding-left: 31px;
}
.ctrl-select:hover,
.ctrl-input:hover {
  border-color: color-mix(in srgb, var(--accent) 45%, var(--border-strong));
}
.ctrl-select:focus,
.ctrl-input:focus {
  outline: none;
  border-color: var(--accent);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--accent) 14%, transparent);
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

.lookup-error,
.empty {
  margin: 0;
  padding: 14px 20px;
  color: var(--text-muted);
}
.empty {
  text-align: center;
  padding: 56px 20px;
  font-size: 13.5px;
}

.table-wrap {
  width: 100%;
  overflow-x: auto;
}
.events {
  width: 100%;
  table-layout: fixed;
  border-collapse: collapse;
  text-align: left;
  font-size: var(--fs-sm);
}
.events th,
.events td {
  padding: 11px 18px;
  border-top: 1px solid var(--border);
  vertical-align: middle;
  overflow-wrap: anywhere;
}
.events thead th {
  height: 40px;
  padding-block: 0;
  border-top: 0;
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.03em;
}
.events th:first-child { width: clamp(180px, 19%, 280px); }
.events th:nth-child(2) { width: 16%; }
.events th:nth-child(3) { width: 13%; }
.events th:nth-last-child(2) { width: clamp(150px, 15%, 220px); }
.events th:last-child { width: 92px; text-align: center; }
.events td.evidence { text-align: center; }
.events tbody tr {
  transition: background var(--dur-fast);
}
.events tbody tr:hover {
  background: color-mix(in srgb, var(--accent) 3.2%, var(--bg-card));
}

.person-cell {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}
.person-info {
  display: grid;
  gap: 2px;
  min-width: 0;
}
.person-info strong {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--text);
  line-height: 1.25;
}
.person-info time {
  font-size: 12px;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.01em;
}

.host-chip, .source-label {
  display:inline-flex;align-items:center;gap:7px;max-width:100%;font-size:13px;color:var(--text-muted);
}
.host-name { color:var(--text) }
.host-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.host-empty {
  color: var(--text-faint, var(--text-muted));
  font-size: 13px;
}
.team-chip {
  display: block;
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--text-muted);
}

.action-cell {
  display: grid;
  gap: 6px;
  min-width: 0;
}
.action-cmd {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
}
.action-cmd.is-prose {
  font-family: var(--font-sans, inherit);
  font-size: 13.5px;
  font-weight: 600;
  color: var(--text);
  letter-spacing: -0.005em;
}
.action-cmd.is-shell {
  display: inline-block;
  width: fit-content;
  padding: 3px 8px;
  border-radius: 6px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  font-family: var(--font-mono);
  font-size: 12.5px;
  color: var(--text);
}
.events td.result :deep(.p-status) {
  padding:0;border:0;background:transparent;white-space:normal;height:auto;font-weight:500;line-height:1.5;
}
.dur-chip {
  display:block;margin-top:3px;font-size:12px;line-height:1.3;color:var(--text-muted);font-variant-numeric:tabular-nums;
}
@media (min-width:761px) and (max-width:1300px) {
  .events th,.events td { padding-inline:10px }
  .events th:nth-child(3) { width:112px }
  .events th:nth-last-child(2) { width:128px }
  .events th:last-child { width:74px }
}
.detail-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 3px;
  height: 28px;
  padding: 0 11px;
  border-radius: 7px;
  border: 1px solid var(--border-strong);
  background: var(--bg-card);
  color: var(--text);
  font: inherit;
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  transition: color var(--dur-fast), background-color var(--dur-fast), border-color var(--dur-fast), transform var(--dur-fast);
}
.detail-btn:hover {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}

.audit-detail {
  min-width: 0;
  display: grid;
  gap: 14px;
}
.detail-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
}
.detail-id-group {
  display: flex;
  align-items: center;
  gap: 8px;
}
.detail-id-chip {
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--accent-soft);
  color: var(--accent);
  font-family: var(--font-mono);
  font-size: 12px;
  font-weight: 600;
}
.detail-banner strong {
  font-size: 14px;
  color: var(--text);
}
.detail-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin: 0;
}
.detail-kv {
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
}
.detail-kv dt {
  font-size: 11.5px;
  color: var(--text-muted);
}
.detail-kv dd {
  margin: 4px 0 0;
  font-size: 13px;
  font-weight: 500;
  color: var(--text);
  overflow-wrap: anywhere;
}
.mono-val {
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}
.detail-block {
  display: grid;
  gap: 6px;
}
.detail-block h3 {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--text-muted);
}
.detail-pre {
  margin: 0;
  padding: 12px 14px;
  font: 12.5px/1.65 var(--font-mono);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-height: 32vh;
  overflow: auto;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  border-radius: 8px;
  color: var(--text);
}
.detail-pre.is-term {
  background: var(--term-bg);
  border-color: var(--term-border);
  color: var(--term-text);
}
.detail-pre.is-err {
  background: var(--danger-soft);
  border-color: var(--danger-border);
  color: var(--danger-text, var(--danger));
}
.detail-pre.is-warn {
  background: var(--warn-soft);
  border-color: var(--warn-border);
}
.host-link {
  margin-inline-start: 8px;
  color: var(--accent);
  font-size: 12px;
  font-weight: 600;
}
:where(button, a, select, input):focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 1px;
}

@media (max-width: 760px) {
  .filters {
    padding: 12px;
  }
  .filter-group {
    width: 100%;
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .ctrl-select,
  .ctrl-input,
  .ctrl-search,
  .search-field {
    width: 100%;
  }
  .search-field {
    grid-column: 1 / -1;
  }
  .events,
  .events tbody {
    display: block;
  }
  .events thead {
    position: absolute;
    width: 1px;
    height: 1px;
    overflow: hidden;
    clip-path: inset(50%);
  }
  .events tr {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    align-items: center;
    gap: 8px 12px;
    border-top: 1px solid var(--border);
    padding: 14px 12px;
  }
  .events td {
    display: block;
    padding: 0;
    border: 0;
  }
  .events .person { grid-column: 1; grid-row: 1; }
  .events .result { grid-column: 2; grid-row: 1; text-align: right; }
  .events .action { grid-column:1 / -1;grid-row:2 }
  .events .source { grid-column:1;grid-row:3 }
  .events .target { grid-column:1;grid-row:4 }
  .events .evidence { grid-column:2;grid-row:3 / span 2;text-align:right }
  .events .person-info time { line-height:1.45 }
  .events .detail-btn { height:40px }
  .filter-group select:nth-child(3):nth-last-child(2) { grid-column:1 / -1 }
  .action-cmd { white-space: normal; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
}
</style>

<script setup lang="ts">
import { computed, onActivated, onDeactivated, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { listRecentScheduleRuns } from '@/api/schedule'
import { listRuns, listPolicies } from '@/api/inspection'
import { auditDetail, listAudits } from '@/api/audit'
import { listHosts } from '@/api/host'
import { toErrorText, type ApiResult } from '@/api/http'
import { useActiveTeam } from '@/composables/useActiveTeam'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import PanelPager from '@/components/panel/PanelPager.vue'
import PanelState from '@/components/panel/PanelState.vue'
import RIcon from '@/ridge/RIcon.vue'
import { automationTabs, automationRoutes } from './automation'

const sources = { task: '计划任务', script: '脚本执行', ai: 'AI 巡检' }
const labels = { SUCCESS:'成功', FAILED:'失败', RUNNING:'执行中', UNKNOWN:'结果未知', NOT_RUN:'未执行',
  ABNORMAL:'异常', NORMAL:'正常', REJECTED:'已拦截' }
type Entry = {
  key:string; kind:keyof typeof sources; name:string; time:string; host:number|null; state:keyof typeof labels
  trigger?:string; result?:string|null; session?:number|null; audit?:number
}
const entries = ref<Entry[]>([])
const hosts = ref(new Map<number,string>())
const { activeTeamId } = useActiveTeam()
const loading = ref(false)
const errors = ref<string[]>([])
const kind = ref('')
const status = ref('')
const keyword = ref('')
const page = ref(0)
const detail = ref<Entry|null>(null)
const reading = ref(false)
const detailError = ref('')
let epoch = 0
let active = true

function hostLabel(id:number|null) {
  return id == null ? '未关联主机' : hosts.value.get(id) || '主机 #' + id
}
const matches = computed(() => {
  const q = keyword.value.trim().toLowerCase()
  return entries.value.filter(e => (!kind.value || kind.value === e.kind) && (!status.value || status.value === e.state)
    && (!q || [e.name,hostLabel(e.host),e.trigger].join(' ').toLowerCase().includes(q)))
})
const rows = computed(() => matches.value.slice(page.value * 20, page.value * 20 + 20))
watch([keyword,kind,status], () => { page.value = 0 })
function clearFilters() { keyword.value = ''; kind.value = ''; status.value = '' }
async function load() {
  const seq = ++epoch
  loading.value = true
  const failed:string[] = []
  async function read<T>(source:string, action:()=>Promise<ApiResult<T>>) {
    try {
      const res = await action()
      if (res.code !== 0 || res.data == null) throw new Error(res.message || '未返回数据')
      return res.data
    } catch (e) {
      failed.push(source + '加载失败，' + toErrorText(e,'请重试'))
    }
  }
  const [tasks, scripts, runs, policies, machines] = await Promise.all([
    read('计划任务', listRecentScheduleRuns),
    read('脚本审计', () => listAudits('source=SCRIPT&page=0&size=50')),
    read('巡检记录', () => listRuns()), read('巡检名称', listPolicies), read('主机名称', listHosts),
  ])
  if (seq !== epoch) return
  const names = new Map(policies?.map(p => [p.id,p.name]))
  hosts.value = new Map(machines?.map(h => [h.id,h.name]))
  const next:Entry[] = []
  for (const {taskName,currentHostId,run} of tasks ?? []) {
    next.push({key:'task-'+run.id, kind:'task', name:taskName, time:run.startedAt, host:currentHostId,
      state:run.state, trigger:run.trigger === 'MANUAL' ? '手动触发' : '定时触发', result:run.result})
  }
  for (const log of scripts?.items ?? []) {
    if (log.source !== 'SCRIPT') continue
    next.push({key:'audit-'+log.id, kind:'script', name:log.command || '脚本执行', time:log.createdAt,
      host:log.hostId, state:!log.allowed ? 'REJECTED' : log.exitCode === 0 ? 'SUCCESS' : log.exitCode == null || log.exitCode < 0 ? 'UNKNOWN' : 'FAILED',
      trigger:log.operator, audit:log.id, result:log.rejectReason})
  }
  for (const run of runs ?? []) {
    next.push({key:'ai-'+run.id, kind:'ai', name:names.get(run.policyId) || '巡检策略 #' + run.policyId,
      time:run.startedAt, host:run.hostId, state:run.status, session:run.sessionId, result:run.summary})
  }
  entries.value = next.sort((a,b) => Date.parse(b.time)-Date.parse(a.time))
  page.value = 0
  errors.value = failed
  loading.value = false
}
async function inspect(entry:Entry) {
  detail.value = {...entry}
  const target = detail.value
  detailError.value = ''
  reading.value = !!entry.audit
  if (!entry.audit) return
  try {
    const res = await auditDetail(entry.audit)
    if (target !== detail.value) return
    if (res.code !== 0 || !res.data) throw new Error(res.message || '无法获取输出')
    target.result = [res.data.rejectReason, res.data.stdout, res.data.stderr].filter(Boolean).join('\n')
  } catch (e) {
    if (target === detail.value) detailError.value = toErrorText(e,'读取脚本输出失败')
  } finally {
    if (target === detail.value) reading.value = false
  }
}
function reset() {
  epoch++
  loading.value = reading.value = false
  detailError.value = ''
  entries.value = []
  hosts.value.clear()
  detail.value = null
  errors.value = []
  clearFilters()
}
watch(activeTeamId, () => { reset(); if (active) void load() })
onMounted(load)
onActivated(() => { if (!active) { active = true; void load() } })
onDeactivated(() => { active = false; reset() })
onBeforeUnmount(reset)
</script>

<template>
  <div class="sk-page automation-runs">
    <ResourceHeading title="执行记录">
      <template #meta>汇总各来源的近期记录，按开始时间倒序排列。计划任务显示当前绑定主机。</template>
      <template #actions><button class="sk-btn" :disabled="loading" @click="load">{{ loading ? '刷新中…' : '刷新' }}</button></template>
      <template #tabs><ModuleTabs :tabs="automationTabs" :route-map="automationRoutes" /></template>
    </ResourceHeading>
    <section class="sk-card run-list" aria-label="自动化执行记录" :aria-busy="loading">
      <header>
        <select v-model="kind" aria-label="执行来源">
          <option value="">全部来源</option><option v-for="(label,id) in sources" :key="id" :value="id">{{ label }}</option>
        </select>
        <select v-model="status" aria-label="执行状态">
          <option value="">全部状态</option><option v-for="(label,id) in labels" :key="id" :value="id">{{ label }}</option>
        </select>
        <label><RIcon name="search" :size="16"/><input v-model="keyword" type="search" aria-label="搜索执行记录" placeholder="搜索任务、脚本、主机或执行人" /></label>
        <button v-if="kind || status || keyword" class="link-btn" @click="clearFilters">清除筛选</button>
      </header>
      <p v-for="err in errors" :key="err" role="alert">{{ err }}</p>
      <div v-if="rows.length">
        <div class="run-row columns" aria-hidden="true"><span>任务或命令</span><span>来源</span><span>主机</span><span>开始时间</span><span>状态</span><span>操作</span></div>
        <article v-for="item in rows" :key="item.key" class="run-row">
          <div><strong :title="item.name">{{ item.name }}</strong><small v-if="item.trigger">{{ item.trigger }}</small></div>
          <span>{{ sources[item.kind] }}</span>
          <span>{{ hostLabel(item.host) }}</span>
          <time :datetime="item.time">{{ new Date(item.time).toLocaleString('zh-CN',{hour12:false}) }}</time>
          <b :class="item.state">{{ labels[item.state] }}</b>
          <button class="link-btn" :aria-label="'查看详情 · '+item.name" @click="inspect(item)">详情</button>
        </article>
        <PanelPager :page="page" :page-size="20" :total="matches.length" @update:page="page=$event" />
      </div>
      <PanelState v-else-if="loading" kind="loading" title="正在读取执行记录…" />
      <PanelState v-else-if="errors.length" kind="error" title="未能取得完整记录" @retry="load" />
      <PanelState v-else kind="empty" :title="entries.length ? '没有符合筛选条件的记录' : '暂无执行记录'" />
    </section>
    <el-dialog :model-value="!!detail" title="执行详情" width="min(680px,94vw)" align-center append-to-body @update:model-value="detail=null">
      <template v-if="detail">
        <strong class="run-name">{{ detail.name }}</strong>
        <p>{{ sources[detail.kind] }} · {{ hostLabel(detail.host) }} · {{ labels[detail.state] }} · {{ new Date(detail.time).toLocaleString('zh-CN') }}</p>
        <p v-if="reading" role="status">正在读取输出…</p>
        <p v-else-if="detailError" role="alert">{{ detailError }} <button class="link-btn" @click="inspect(detail)">重试</button></p>
        <pre v-else>{{ detail.result || (detail.state === 'RUNNING' ? '任务仍在执行，请稍后刷新。' : '本次执行没有输出。') }}</pre>
        <RouterLink v-if="detail.session" :to="{name:'diagnose',query:{session:String(detail.session)}}">查看巡检会话</RouterLink>
      </template>
    </el-dialog>
  </div>
</template>
<style scoped>
.automation-runs { display:flex; flex-direction:column; }
.run-list { padding:16px 20px; }
.run-list header { display:flex; gap:10px; align-items:center; flex-wrap:wrap; margin-bottom:14px; }
.run-list select,.run-list label { border:1px solid var(--border-strong); background:var(--bg-input); color:var(--text); padding:0 10px; border-radius:var(--r-sm); height:36px; font:inherit; }
.run-list label { margin-left:auto; display:flex; gap:8px; align-items:center; width:min(100%,310px); color:var(--text-muted); }
.run-list input { color:var(--text); font:inherit; background:transparent; border:0; width:100%; min-width:0; }
.run-row { display:grid; grid-template-columns:minmax(150px,2fr) 100px minmax(95px,1fr) 175px 76px 48px; align-items:center; gap:12px; padding:14px 10px; border-bottom:1px solid var(--border); font-size:13px; overflow-wrap:anywhere; }
.run-row>div { min-width:0; }
.run-row strong { display:block; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.run-row small,.columns,time { color:var(--text-muted); font-variant-numeric:tabular-nums; }
.columns { padding-block:10px; background:var(--bg-subtle); border-radius:var(--r-sm); }
.FAILED,.REJECTED,[role=alert] { color:var(--danger); }
.SUCCESS,.NORMAL { color:var(--success); }
.RUNNING { color:var(--accent); }
.ABNORMAL,.UNKNOWN { color:var(--warn); }
pre,.run-name { white-space:pre-wrap; overflow-wrap:anywhere; }
pre { max-height:52vh; overflow:auto; padding:14px; background:var(--bg-subtle); border-radius:var(--r-sm); }
@media(max-width:1100px) {
  .run-row { grid-template-columns:1fr 1fr; gap:8px; padding-inline:0; }
  .columns { display:none; }
  .run-row>div,.run-row time { grid-column:1/-1; }
  .run-row button { justify-self:end; }
}
@media(max-width:640px) { .run-list { padding:14px; } .run-list label { width:100%; } }
</style>

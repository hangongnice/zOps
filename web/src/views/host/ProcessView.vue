<script setup lang="ts">
import { useListQuery } from '@/composables/useListQuery'
import HostSetupLink from '@/components/HostSetupLink.vue'
import { computed, onBeforeUnmount, onDeactivated, ref, watch } from 'vue'
import { toErrorText } from '@/api/http'
import {
  getProcesses,
  humanDuration,
  humanMemory,
  killProcess,
  type ProcessItem,
  type ProcessList,
} from '@/api/hostinfo'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { useHostSelector } from '@/composables/useHostSelector'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import { useRouter } from 'vue-router'
import { resourceChat } from '@/utils/resourceChat'
import HostCredentialAlert from '@/components/HostCredentialAlert.vue'
import { isCredentialError } from '@/utils/credentialError'
import PanelState from '@/components/panel/PanelState.vue'

const router = useRouter()
const sampleBy = ref<'cpu' | 'mem'>('cpu')
const data = ref<ProcessList | null>(null)
const sampledAt = ref('')
const pollError = ref('')
const detail = ref<{hostId:number; row:ProcessItem; at:string} | null>(null)
const detailOpen = ref(false)
const loading = ref(false)
const error = ref('')
/** 错误是不是「主机密码用不了」：这类错误要给可操作的修复入口 */
const credentialBroken = computed(() => isCredentialError(error.value))
let loadVersion = 0
let hostVersion = 0
let requestActive = false

async function load(silent = false) {
  if (!hostId.value || (silent && requestActive)) return
  const version = ++loadVersion
  const targetId = hostId.value
  requestActive = true
  // 自动刷新时不挂全屏遮罩：每 3 秒闪一次会把整页弄得像坏了
  if (!silent) loading.value = true
  // 静默轮询不覆盖已有错误：手动刷新失败的原因要留着给人看
  if (!silent) error.value = ''
  try {
    const r = sampleBy.value === 'cpu' ? await getProcesses(targetId) : await getProcesses(targetId, 'mem')
    if (version !== loadVersion || hostId.value !== targetId) return
    if (r.code !== 0) throw new Error(r.message || '读取进程列表失败')
    if (r.data?.hostId !== targetId) throw new Error('返回数据与所选主机不一致')
    data.value = r.data
    sampledAt.value = new Date().toISOString()
    pollError.value = ''
    error.value = ''
  } catch (e) {
    if (version !== loadVersion) return
    if (silent && data.value) pollError.value = toErrorText(e, '自动刷新失败')
    else error.value = toErrorText(e, '读取进程列表失败')
  } finally {
    if (version === loadVersion) {
      requestActive = false
      loading.value = false
    }
  }
}

const { hosts, hostId, selectHost, hostsLoading, hostsError, reloadHosts } =
  useHostSelector(() => {
    void load()
  }, {page:'processes'})
watch(hostId, () => {
  hostVersion++
  loadVersion++
  data.value = null
  detail.value = null
  detailOpen.value = false
  loading.value = requestActive = false
}, {flush:'sync'})

// ---------------- 自动刷新（每 3 秒轮询） ----------------
const autoRefresh = ref(false)
let timer: ReturnType<typeof setInterval> | null = null

function stopTimer() {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
}

function toggleAutoRefresh() {
  autoRefresh.value = !autoRefresh.value
  stopTimer()
  if (autoRefresh.value && hostId.value) {
    timer = setInterval(() => { if (!document.hidden) void load(true) }, 3000)
  }
}

// 换主机时停掉轮询，避免新主机还没选中就去读旧主机
function onSelectHost(id: number) {
  stopTimer()
  autoRefresh.value = false
  // 换主机前先作废在途请求并复位遮罩：新主机的加载不能被旧请求的状态拖住
  loadVersion += 1
  hostVersion += 1
  loading.value = false
  requestActive = false
  data.value = null
  detailOpen.value = false
  detail.value = null
  pollError.value = ''
  void selectHost(id)
}

function leave() {
  stopTimer()
  autoRefresh.value = false
  hostVersion++
  detailOpen.value = false
}
onBeforeUnmount(() => { leave(); loadVersion++ })
onDeactivated(leave)


const stateFilter = ref<string[]>([])
const query = ref('')
const keywordName = ref('')
const keywordPid = ref('')
const keywordUser = ref('')
const sortKey = ref<'cpuPct' | 'memPct' | 'rssKb' | 'pid' | 'ppid' | 'elapsedSeconds'>('cpuPct')
const ascending = ref(false)
const stateLabels: Record<string,string> = { R:'运行中', S:'睡眠', D:'不可中断', Z:'僵尸', T:'已停止', I:'空闲' }
const processSorts = ['cpuPct','memPct','rssKb','pid','ppid','elapsedSeconds'] as const
// 原始命令片段可能含凭据，不把“筛选命令”写入地址或浏览历史。
useListQuery(router, () => ({
  sample: sampleBy.value === 'mem' ? 'mem' : undefined,
  sort: sortKey.value === 'cpuPct' ? undefined : sortKey.value,
  asc: ascending.value ? '1' : undefined,
  states: stateFilter.value.join(',') || undefined,
  q: query.value || undefined,
  pid: keywordPid.value || undefined,
  user: keywordUser.value || undefined,
}), (values) => {
  const sample = values.sample === 'mem' ? 'mem' : 'cpu'
  const changed = sampleBy.value !== sample
  sampleBy.value = sample
  query.value = values.q ?? ''
  keywordPid.value = values.pid ?? ''
  keywordUser.value = values.user ?? ''
  stateFilter.value = [...new Set(values.states?.split(',').filter(k => Object.hasOwn(stateLabels, k)))]
  sortKey.value = processSorts.find(key => key === values.sort) ?? 'cpuPct'
  ascending.value = values.asc === '1'
  if (changed && hostId.value) {
    data.value = null
    void load()
  }
})
const hasFilters = computed(() => !!(query.value.trim() || keywordName.value.trim() || keywordPid.value.trim() || keywordUser.value.trim() || stateFilter.value.length))
function clearFilters() {
  query.value = keywordName.value = keywordPid.value = keywordUser.value = ''
  stateFilter.value = []
}
function processName(row: ProcessItem) {
  const token = row.command.trim().split(/\s+/)[0]?.replace(/:+$/, '')
  return token?.split('/').pop() || token || '未知进程'
}
function stateName(raw: string) { return stateLabels[raw.charAt(0).toUpperCase()] || raw || '未知' }
function elapsed(seconds: number) { return seconds === 0 ? '不足 1 秒' : humanDuration(seconds) }
function clockTime(value: string) { return new Date(value).toLocaleTimeString('zh-CN', {hour12:false}) }
const rows = computed(() => {
  const keywords = query.value.trim().toLowerCase().split(/\s+/).filter(Boolean)
  return (data.value?.items ?? []).filter(p => {
    const command = p.command.toLowerCase(), user = p.user.toLowerCase(), pid = String(p.pid)
    return (!stateFilter.value.length || stateFilter.value.includes(p.state.charAt(0).toUpperCase()))
      && pid.includes(keywordPid.value.trim()) && user.includes(keywordUser.value.trim().toLowerCase())
      && command.includes(keywordName.value.trim().toLowerCase())
      && keywords.every(k => pid.includes(k) || user.includes(k) || command.includes(k))
  }).sort((a,b) => (a[sortKey.value] - b[sortKey.value]) * (ascending.value ? 1 : -1) || a.pid - b.pid)
})
const ranked = computed(() => [...(data.value?.items ?? [])].sort((a,b) =>
  sampleBy.value === 'cpu' ? b.cpuPct - a.cpuPct : b.rssKb - a.rssKb).slice(0,5))
function measure(p: ProcessItem) { return sampleBy.value === 'cpu' ? p.cpuPct : p.rssKb }
function chooseSample(key: 'cpu' | 'mem') {
  if (sampleBy.value === key) return
  sampleBy.value = key
  sortKey.value = key === 'cpu' ? 'cpuPct' : 'rssKb'
  ascending.value = false
  data.value = null
  void load()
}
function openDetail(row: ProcessItem) {
  if (!data.value || data.value.hostId !== hostId.value) return
  detail.value = {hostId:data.value.hostId, row:{...row}, at:sampledAt.value}
  detailOpen.value = true
}
function currentIdentity(row: ProcessItem) {
  return row.bootId && row.startTicks && data.value?.hostId === hostId.value &&
    data.value.items.some(p => p.pid === row.pid && p.bootId === row.bootId && p.startTicks === row.startTicks)
}
function analyze() {
  if (!detailOpen.value || !detail.value || detail.value.hostId !== hostId.value || !hostId.value) return
  const { row, at } = detail.value
  const sample = { PID:row.pid, PPID:row.ppid, 状态:row.state, CPU百分比:row.cpuPct, 内存百分比:row.memPct, 常驻内存:humanMemory(row.rssKb), 已运行秒数:row.elapsedSeconds, 读取时间:at }
  void router.push(resourceChat({hostId:hostId.value}, '请分析所选进程的一次资源采样，区分已知现象和仍需核对的原因，给出只读核查建议。\n' + JSON.stringify(sample)))
}
const killing = ref(false)
async function stopProcess(row: ProcessItem, force = false) {
  const id = hostId.value, version = hostVersion
  if (!id || killing.value || row.pid <= 1 || !currentIdentity(row)) return
  const title = force ? '强制结束进程' : '结束进程'
  const target = (data.value?.hostName ?? '') + ' / ' + processName(row) + '（PID ' + row.pid + '）'
  try {
    await ElMessageBox.confirm(force ? '向 ' + target + ' 将发送 SIGKILL，进程无法保存数据。' : '向 ' + target + ' 发送 SIGTERM，请求进程正常退出。',
      title, {confirmButtonText:title, cancelButtonText:'取消', type:'warning'})
  } catch { return }
  if (hostId.value !== id || version !== hostVersion || killing.value || !currentIdentity(row)) return
  killing.value = true
  try {
    const r = await killProcess(id, row.pid, row.bootId!, row.startTicks!, force)
    if (version !== hostVersion) return
    if (r.code !== 0) throw new Error(r.message || '结束请求失败')
    detailOpen.value = false
    ElMessage.success(force ? '已发送强制结束信号' : '已发送结束信号')
    await load()
  } catch (e) { if (version === hostVersion) ElMessage.error(toErrorText(e, '结果未知，请刷新并核对进程状态')) }
  finally { killing.value = false }
}
</script>

<template>
  <div class="sk-page proc-page">
    <ResourceHeading title="进程管理">
      <template #meta><span v-if="data">{{ data.hostName }} · 采样于 {{ clockTime(sampledAt) }}</span></template>
      <template #actions>
        <HostSelect
          :model-value="hostId"
          :hosts="hosts"
          :loading="hostsLoading"
          @change="onSelectHost"
        />
        <button class="sk-btn" :aria-pressed="autoRefresh" :disabled="!hostId" @click="toggleAutoRefresh">{{ autoRefresh ? '停止自动刷新' : '自动刷新' }}</button>
        <button class="sk-btn" :disabled="!hostId || loading" @click="load()">刷新</button>
      </template>
    </ResourceHeading>
    <PanelState v-if="hostsLoading" kind="loading" title="正在读取主机列表…" />
    <PanelState v-else-if="hostsError" kind="error" title="主机列表加载失败" :message="hostsError" @retry="reloadHosts" />
    <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，可查看运行中的进程和资源占用。" icon="server">
        <HostSetupLink />
      </PanelState>
    <template v-else-if="error"><HostCredentialAlert v-if="credentialBroken" :message="error" :host-id="hostId" />
      <PanelState v-else kind="error" :target-host="hostId" title="读取进程列表失败" :message="error" @retry="load()" /></template>
    <PanelState v-else-if="!data" kind="loading" title="正在读取进程列表…" />
    <template v-else>
      <p v-if="pollError" class="proc-notice" role="status">自动刷新失败，当前显示 {{ clockTime(sampledAt) }} 的采样。{{ pollError }}</p>
      <section class="proc-top surface">
        <div class="top-copy"><h2>{{ sampleBy === 'cpu' ? 'CPU 占用前 5' : '常驻内存前 5' }}</h2>
          <div class="scope" role="group" aria-label="选择进程采样方式">
            <button type="button" :aria-pressed="sampleBy === 'cpu'" @click="chooseSample('cpu')">CPU 占用</button>
            <button type="button" :aria-pressed="sampleBy === 'mem'" @click="chooseSample('mem')">常驻内存</button>
          </div>
          <dl class="proc-meta"><div><dt>主机负载 <small>1 / 5 / 15 分钟</small></dt><dd>{{ data.loadAverage || '—' }}</dd></div><div><dt>开机时长</dt><dd>{{ humanDuration(data.uptimeSeconds) }}</dd></div></dl>
        </div>
        <ol v-if="ranked.length" class="ranking">
          <li v-for="p in ranked" :key="p.pid"><button type="button" :aria-label="'查看 ' + processName(p) + '，PID ' + p.pid" @click="openDetail(p)">
            <span class="rank-name">{{ processName(p) }}</span><span class="track" aria-hidden="true"><i :style="{width: (measure(ranked[0]!) > 0 ? measure(p) / measure(ranked[0]!) * 100 : 0)+'%'}"></i></span>
            <b>{{ sampleBy === 'cpu' ? p.cpuPct.toFixed(1)+'%' : humanMemory(p.rssKb) }}</b>
          </button></li>
        </ol><span v-else class="no-pressure">本次采样暂无进程</span>
      </section>
      <section class="surface process-list" aria-labelledby="sample-list-title">
        <header><div class="title-row"><h2 id="sample-list-title">进程列表</h2><span>{{ hasFilters ? rows.length + ' / ' : '' }}{{ data.items.length }} 个采样进程</span></div>
          <input type="search" v-model="query" placeholder="搜索进程、PID 或用户" aria-label="搜索进程、PID 或用户" /></header>
        <div class="tools"><label>排序 <select v-model="sortKey" aria-label="进程排序"><option value="cpuPct">CPU 占用</option><option value="rssKb">常驻内存</option><option value="memPct">内存占比</option><option value="pid">PID</option><option value="ppid">父进程 PID</option><option value="elapsedSeconds">运行时长</option></select></label>
          <button class="sk-btn" @click="ascending = !ascending">{{ ascending ? '升序 ↑' : '降序 ↓' }}</button>
          <details><summary>筛选</summary><div class="filter-fields">
            <input v-model="keywordPid" aria-label="筛选 PID" placeholder="PID" /><input v-model="keywordName" aria-label="筛选命令" placeholder="命令包含" /><input v-model="keywordUser" aria-label="筛选用户名" placeholder="用户名" />
            <label v-for="(label,key) in stateLabels" :key="key"><input type="checkbox" v-model="stateFilter" :value="key" />{{ label }}</label>
          </div></details>
          <button v-if="hasFilters" class="link-btn" @click="clearFilters">清除筛选</button>
        </div>
        <table v-if="rows.length" aria-label="进程采样"><thead><tr><th scope="col">进程 / PID</th><th scope="col">CPU</th><th scope="col">内存</th><th scope="col">状态</th><th scope="col">用户</th><th scope="col">运行时长</th></tr></thead>
          <tbody><tr v-for="p in rows" :key="p.pid">
            <th scope="row"><button type="button" class="proc-name" :title="processName(p)" @click="openDetail(p)">{{ processName(p) }}</button><small>PID {{ p.pid }}</small></th>
            <td data-label="CPU">{{ p.cpuPct.toFixed(1) }}%</td><td data-label="内存">{{ humanMemory(p.rssKb) }} <small>{{ p.memPct.toFixed(1) }}%</small></td>
            <td data-label="状态"><span :title="p.state">{{ stateName(p.state) }}</span></td><td data-label="用户">{{ p.user }}</td><td data-label="运行时长">{{ elapsed(p.elapsedSeconds) }}</td>
          </tr></tbody></table>
        <PanelState v-else kind="empty" :title="hasFilters ? '无匹配的进程' : '本次采样暂无进程'" />
      </section>
    </template>
    <el-dialog v-model="detailOpen" title="进程详情" width="min(600px,94vw)" align-center append-to-body>
      <template v-if="detail"><div class="proc-detail"><h2>{{ processName(detail.row) }}</h2>
        <p>{{ data?.hostName }} · PID {{ detail.row.pid }} · {{ clockTime(detail.at) }} 采样</p>
        <dl><div><dt>父进程 PID</dt><dd>{{ detail.row.ppid }}</dd></div><div><dt>用户</dt><dd>{{ detail.row.user }}</dd></div><div><dt>状态</dt><dd>{{ stateName(detail.row.state) }} ({{ detail.row.state }})</dd></div><div><dt>CPU</dt><dd>{{ detail.row.cpuPct }}%</dd></div><div><dt>常驻内存</dt><dd>{{ humanMemory(detail.row.rssKb) }}</dd></div></dl>
        <h3>命令</h3><pre tabindex="0">{{ detail.row.command }}</pre>
        <p v-if="detail.row.pid <= 1">系统保留进程</p><p v-else-if="!currentIdentity(detail.row)">当前采样无法核对该进程身份</p>
      </div></template>
      <template #footer><div v-if="detail" class="proc-actions">
        <button class="sk-btn sk-btn-ai" @click="analyze">AI 分析采样</button>
        <button class="sk-btn" :disabled="killing || detail.row.pid <= 1 || !currentIdentity(detail.row)" @click="stopProcess(detail.row)">结束进程</button>
        <button class="link-btn force" :disabled="killing || detail.row.pid <= 1 || !currentIdentity(detail.row)" @click="stopProcess(detail.row,true)">强制结束</button>
      </div></template>
    </el-dialog>
  </div>
</template>

<style scoped>
.proc-page { container:proc / inline-size; display:grid; grid-auto-rows:max-content; align-content:start; gap:10px; min-width:0; overflow-y:auto; }
.surface { min-width:0; border:1px solid var(--card-border); border-radius:6px; background:var(--bg-card); box-shadow:var(--shadow-card); overflow:hidden; }
.proc-top { display:grid; grid-template-columns:minmax(180px,.65fr) minmax(0,1.35fr); align-items:center; }
.top-copy { padding:18px 20px; } h2,h3,p,dl,dd { margin:0; } h2 { position:relative; padding-left:12px; font-size:16px; font-weight:500; } h2::before { content:''; position:absolute; left:0; top:50%; width:4px; height:14px; margin-top:-7px; border-radius:10px; background:var(--accent); } h3 { font-size:var(--fs-base); }
.proc-page :is(select,input:not([type=checkbox])) { max-width:100%; min-width:0; height:32px; border:1px solid var(--border-strong); border-radius:var(--r-sm); padding:0 9px; color:var(--text); font:inherit; background:var(--bg-input); }
.scope { display:inline-flex; flex-wrap:wrap; gap:3px; margin:10px 0; padding:2px; border-radius:var(--r-sm); background:var(--bg-subtle); }
.scope button { border:0; background:transparent; font:inherit; font-size:var(--fs-sm); padding:5px 10px; color:var(--text-muted); cursor:pointer; }
.scope button[aria-pressed=true] { background:var(--accent-soft); color:var(--accent); font-weight:600; }
.proc-meta { display:flex; flex-wrap:wrap; gap:8px 22px; }.proc-meta dt,small,.title-row span,.no-pressure,.proc-detail dt,.proc-detail p { color:var(--text-muted); font-size:var(--fs-xs); }.proc-meta dd { margin-top:4px; font-weight:600; }
.ranking { min-width:0; list-style:none; padding:10px clamp(12px,2vw,28px); margin:0; border-left:1px solid var(--border); }
.ranking button { display:grid; grid-template-columns:minmax(60px,1fr) minmax(24px,1.4fr) minmax(56px,auto); align-items:center; gap:12px; width:100%; padding:5px 2px; border:0; background:transparent; color:var(--text); font:inherit; text-align:left; cursor:pointer; }
.ranking button:hover { background:var(--bg-subtle); }.rank-name { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; font-family:var(--font-mono); }
.track { height:7px; background:var(--bg-inset); border-radius:2px; overflow:hidden; }.track i { display:block; height:100%; background:var(--accent); }.ranking b { text-align:right; font-variant-numeric:tabular-nums; }
.process-list header,.tools,.title-row,.proc-actions { display:flex; flex-wrap:wrap; align-items:center; gap:8px 12px; }.process-list header { justify-content:space-between; padding:15px 18px 10px; }.tools { padding:0 18px 10px; }.tools label { display:inline-flex; align-items:center; gap:6px; }.tools details[open] { flex-basis:100%; }.tools summary { cursor:pointer; color:var(--accent); }.filter-fields { display:flex; flex-wrap:wrap; gap:10px; margin:10px 0; }.filter-fields input:not([type=checkbox]) { width:120px; }.filter-fields input[type=checkbox] { accent-color:var(--accent); }
table { width:100%; border-spacing:0; text-align:left; font-variant-numeric:tabular-nums; } th,td { padding:9px 12px; border-top:1px solid var(--border); overflow-wrap:anywhere; } thead { background:var(--bg-subtle); color:var(--text-muted); } th { font-weight:500; }
.proc-name { display:block; border:0; background:transparent; color:var(--accent); font:600 var(--fs-sm) var(--font-mono); cursor:pointer; padding:2px 0; text-align:left; overflow-wrap:anywhere; }.process-list tbody tr:hover { background:var(--bg-subtle); } .proc-detail { display:grid; gap:10px; }.proc-detail dl { display:flex; flex-wrap:wrap; gap:12px 20px; }.proc-detail dd { margin-top:5px; }.proc-detail pre { margin:0; max-height:170px; overflow:auto; white-space:pre-wrap; overflow-wrap:anywhere; font-family:var(--font-mono); background:var(--bg-subtle); padding:10px; }
.proc-notice { padding:8px 12px; background:var(--warn-soft); color:var(--warn-text); }.proc-actions .force { color:var(--danger-text,var(--danger)); }.proc-actions button:disabled { opacity:.5; cursor:not-allowed; }
@container proc (max-width:650px) { .proc-top { grid-template-columns:minmax(0,1fr); }.ranking { border:0; padding-top:0; }.top-copy { padding:12px; }.process-list header,.tools { padding-inline:12px; }
  table,tbody,tr { display:block; } thead { position:absolute; width:1px; height:1px; clip-path:inset(50%); overflow:hidden; }
  tbody tr { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:4px 8px; padding:10px; border-top:1px solid var(--border); } tbody th { grid-column:1/-1; } tbody th,tbody td { border:0; padding:0; } td::before { content:attr(data-label) ' '; color:var(--text-muted); font-size:var(--fs-xs); } .proc-name { display:inline; margin-right:8px; } }
</style>

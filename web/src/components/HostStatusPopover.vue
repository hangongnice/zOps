<script lang="ts">
let activePopover: { close: () => void; isPinned: () => boolean; isBusy: () => boolean } | undefined
</script>
<script setup lang="ts">
import { computed, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import { getHostStatusDetails, getProcesses, killProcess, humanMemory, type HostStatusDetails, type ProcessItem } from '@/api/hostinfo'
import { toErrorText } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import type { PopoverInstance } from 'element-plus'
import HostStatusSheet from './HostStatusSheet.vue'

const props = defineProps<{ sheet?: boolean; initialHost?: number | null; kind: 'load' | 'cpu' | 'mem' | 'disk'; hosts: Array<{ hostId: number; name: string }>; snapshot?: HostStatusDetails | null; snapshotLoading?: boolean; snapshotError?: string }>()
const emit = defineEmits<{ refresh: [] }>()
const open = ref(false)
const processExpanded = ref(false)
let processTimer: ReturnType<typeof setInterval> | undefined
let processVersion = 0
const confirming = ref(false)
const triggerElement = ref<HTMLElement>()
const contentElement = ref<HTMLElement>()
const popover = ref<PopoverInstance>()
const popperOptions = {
  modifiers: [
    { name: 'flip', options: { padding: 12, rootBoundary: 'viewport' } },
    // When neither side fits, keep the whole panel inside the viewport rather than tethering it offscreen.
    { name: 'preventOverflow', options: { padding: 12, rootBoundary: 'viewport', altAxis: true, tether: false } },
  ],
}
let pinned = false
let closing = false
let closeTimer: ReturnType<typeof setTimeout> | undefined
let hoverTimer: ReturnType<typeof setTimeout> | undefined
function cancelHover() { clearTimeout(hoverTimer); hoverTimer = undefined }
const owner = { close, isPinned: () => pinned, isBusy: () => confirming.value || killing.value }
function close() { if (owner.isBusy()) return; cancelHover(); if (open.value) closing = true; pinned = false; open.value = false; if (activePopover === owner) activePopover = undefined }
function afterLeave() { clearTimeout(closeTimer); closeTimer = setTimeout(() => { closing = false }, 0) }
function focusReveal() { if (!props.sheet && !closing) reveal() }
function claim(pin: boolean) {
  if (activePopover?.isBusy() && activePopover !== owner) return false
  if (activePopover !== owner) {
    if (!pin && activePopover?.isPinned()) return false
    activePopover?.close()
    activePopover = owner
  }
  pinned ||= pin
  open.value = true
  return true
}
function hoverEnter() {
  if (props.sheet) return
  cancelHover()
  if (open.value || closing) return
  hoverTimer = setTimeout(() => { if (claim(false)) void load() }, 100)
}
function hoverLeave() { if(props.sheet) return; cancelHover(); if (!pinned) hoverTimer = setTimeout(close, 800) }
function pin() { cancelHover(); claim(true) }
function outside(event: PointerEvent) {
  if (props.sheet) return
  if (!open.value || confirming.value || killing.value) return
  const path = event.composedPath()
  const popper = contentElement.value?.closest('.host-status-popper')
  if (path.includes(triggerElement.value!) || path.includes(contentElement.value!) || (popper && path.includes(popper))) return
  close()
}
function escape(event: KeyboardEvent) { if (event.key === 'Escape') close() }
onMounted(() => { document.addEventListener('pointerdown', outside); document.addEventListener('keydown', escape) })
const selectedHost = ref<number | null>(null)
const hostId = computed(() => props.hosts.some(h => h.hostId === selectedHost.value) ? selectedHost.value : props.hosts[0]?.hostId ?? null)
const data = ref<HostStatusDetails | null>(null)
const loading = ref(false)
const error = ref('')
const processes = ref<ProcessItem[]>([])
const processLoading = ref(false)
const processError = ref('')
const killing = ref(false)
const allCores = ref(false)
watch([open, data, loading, error, processExpanded, processes, processLoading, processError, allCores,
  () => props.snapshotLoading, () => props.snapshotError], () => {
  if (open.value) void popover.value?.popperRef?.popperInstanceRef?.update()
}, { flush: 'post' })
let version = 0
let loadedAt = 0
function reset() {
  stopProcesses()
  version++; loadedAt = 0; data.value = null; processes.value = []; loading.value = false; processLoading.value = false
  error.value = ''; processError.value = ''; allCores.value = false
}
function reveal() {
  clearTimeout(closeTimer)
  closing = false
  const wasOpen = open.value
  if (!wasOpen && props.sheet) selectedHost.value = props.initialHost ?? null
  pin()
  if (!wasOpen && open.value) void load()
}
watch(open, value => { if (!value) reset() })
function stopProcesses() {
  clearInterval(processTimer); processTimer = undefined
  processVersion++; processExpanded.value = false; processLoading.value = false
  processes.value = []; processError.value = ''
}
function cancelConfirmation() { if (confirming.value) { ElMessageBox.close(); confirming.value = false } }
function dispose() { clearTimeout(closeTimer); closing = false; cancelConfirmation(); cancelHover(); open.value = false; pinned = false; if (activePopover === owner) activePopover = undefined; reset() }
function toggleProcesses() {
  if (processExpanded.value) { stopProcesses(); return }
  pin(); processExpanded.value = true
  void loadProcesses()
  processTimer = setInterval(() => {
    if (document.visibilityState !== 'hidden' && !confirming.value && !killing.value) void loadProcesses()
  }, 5000)
}
onDeactivated(dispose)
onBeforeUnmount(() => {
  dispose()
  document.removeEventListener('pointerdown', outside); document.removeEventListener('keydown', escape)
})
const width = computed(() => props.kind === 'load' ? 340 : 480)
const coreUsage = computed(() => allCores.value ? data.value?.cpu.usage ?? [] : data.value?.cpu.usage.slice(0, 8) ?? [])
const topProcesses = computed(() => [...processes.value].sort((a, b) => props.kind === 'mem' ? b.memPct - a.memPct : b.cpuPct - a.cpuPct).slice(0, 5))
const validNumber = (n: unknown): n is number => typeof n === 'number' && Number.isFinite(n) && n >= 0
const percent = (used: number, total: number) => validNumber(used) && validNumber(total) && total > 0 ? `${(used / total * 100).toFixed(1)}%` : '—'
const bytes = (n: number) => validNumber(n) ? humanMemory(n / 1024) : '—'
const num = (n: number | null | undefined) => validNumber(n) ? n.toFixed(2) : '—'
const cpuAverage = computed(() => { const samples=data.value?.cpu.usage; return samples?.length && samples.every(validNumber) ? `${(samples.reduce<number>((sum,n)=>sum+(n??0),0)/samples.length).toFixed(1)}%` : '—' })
const processName = (p: ProcessItem) => p.command.split(/\s/)[0]?.split('/').pop() || String(p.pid)

async function load() {
  if (props.snapshot !== undefined) { data.value = props.snapshot; return }
  const target = hostId.value
  if (!target || loading.value || (data.value && Date.now() - loadedAt < 10000)) return
  const current = version
  loading.value = true
  error.value = ''
  try {
    const r = await getHostStatusDetails(target)
    if (current !== version || target !== hostId.value) return
    if (r.code !== 0 || !r.data) throw new Error(r.message || '主机状态读取失败')
    data.value = r.data
    loadedAt = Date.now()
  } catch (e) {
    if (current === version) error.value = toErrorText(e, '主机状态读取失败，请重试')
  } finally {
    if (current === version) loading.value = false
  }
}
function retry() { if (props.snapshot !== undefined) emit('refresh'); else void load() }
watch(() => [props.snapshot, props.snapshotLoading] as const, ([snapshot, refreshing]) => {
  if (open.value && snapshot !== undefined && !(refreshing && snapshot === null)) data.value = snapshot
})
async function loadProcesses() {
  const target = hostId.value
  if (!target || !processExpanded.value || !open.value || processLoading.value) return
  const current = processVersion
  processLoading.value = true
  processError.value = ''
  try {
    const r = await getProcesses(target, props.kind === 'mem' ? 'mem' : 'cpu')
    if (current !== processVersion || target !== hostId.value || !processExpanded.value || !open.value) return
    if (r.code !== 0 || !r.data || !Array.isArray(r.data.items)) throw new Error(r.message || '进程列表读取失败')
    processes.value = r.data.items
  } catch (e) {
    if (current === processVersion) processError.value = toErrorText(e, '进程列表读取失败')
  } finally {
    if (current === processVersion) processLoading.value = false
  }
}
async function stopProcess(item: ProcessItem) {
  const target = hostId.value
  const current = version
  const { pid, bootId, startTicks } = item
  if (!target || killing.value || confirming.value) return
  if (!bootId || !startTicks) {
    ElMessage.error('无法确认进程身份，请刷新列表或检查主机支持情况')
    return
  }
  confirming.value = true
  try {
    await ElMessageBox.confirm(`向 ${processName(item)}（PID ${item.pid}）发送结束信号？`, '结束进程',
      { confirmButtonText: '结束进程', cancelButtonText: '取消', type: 'warning' })
  } catch { return } finally { confirming.value = false }
  if (target !== hostId.value || current !== version || !open.value) return
  killing.value = true
  try {
    const r = await killProcess(target, pid, bootId, startTicks)
    if (r.code !== 0) throw new Error(r.message)
    ElMessage.success('已发送结束信号')
    if (target === hostId.value && processExpanded.value) await loadProcesses()
  } catch (e) {
    const message = toErrorText(e, '结束请求结果未知，请刷新并重新核对进程状态')
    ElMessage.error(message.includes('超时') ? '结束请求超时，结果未知，请刷新并重新核对进程状态' : message)
  }
  finally { killing.value = false }
}
watch(hostId, () => {
  cancelConfirmation()
  reset()
  if (open.value) void load()
}, {flush:'sync'})
</script>

<template>
  <!-- Visibility has one owner: library hover/blur handlers must not dismiss interactive content. -->
  <component :is="sheet ? HostStatusSheet : 'el-popover'" ref="popover"
    v-bind="sheet ? { caption: ({load:'系统负载',cpu:'CPU 使用情况',mem:'内存使用情况',disk:'磁盘使用情况'})[kind], busy:confirming || killing, onDismiss:close } : {}" :visible="open" trigger="hover" :width="width" placement="top" :fallback-placements="['bottom']"
    strategy="fixed" :popper-options="popperOptions" role="dialog" :hide-after="0" :show-after="0" popper-class="host-status-popper" @after-leave="afterLeave">
    <template #reference>
      <button ref="triggerElement" type="button" class="status-trigger" :aria-label="`${kind === 'load' ? '负载' : kind === 'cpu' ? 'CPU' : kind === 'mem' ? '内存' : '磁盘'}详情`"
        aria-haspopup="dialog" :aria-expanded="open" @mouseenter="hoverEnter" @mouseleave="hoverLeave" @focus="focusReveal" @click="reveal" @keydown.enter.prevent="reveal" @keydown.space.prevent="reveal" @keydown.esc="close">
        <slot />
      </button>
    </template>
    <div v-if="open" ref="contentElement" class="host-status-content" @mouseenter="cancelHover" @mouseleave="hoverLeave" @pointerdown="pin" @focusin="pin" @keydown.esc="close">
      <button v-if="!sheet" type="button" class="detail-link status-close" aria-label="关闭状态详情" :disabled="confirming || killing" @click="close">关闭</button>
      <select v-if="hosts.length > 1" :value="hostId ?? undefined" class="status-host" aria-label="选择主机"
        @change="selectedHost = Number(($event.target as HTMLSelectElement).value)">
        <option v-for="host in hosts" :key="host.hostId" :value="host.hostId">{{ host.name }}</option>
      </select>
      <p v-if="loading || snapshotLoading" role="status">正在读取主机状态…</p>
      <p v-if="error || snapshotError" role="alert">{{ error || snapshotError }} <button class="detail-link" @click="retry">重试</button></p>
      <p v-if="!hostId">暂无可查看的主机</p>
      <template v-else-if="data">
        <dl v-if="kind === 'load'" class="status-kv">
          <div><dt>最近 1 分钟平均负载</dt><dd>{{ num(data.cpu.load1) }}</dd></div>
          <div><dt>最近 5 分钟平均负载</dt><dd>{{ num(data.cpu.load5) }}</dd></div>
          <div><dt>最近 15 分钟平均负载</dt><dd>{{ num(data.cpu.load15) }}</dd></div>
        </dl>
        <template v-if="kind === 'cpu'">
          <h3>{{ data.cpu.model }}</h3>
          <dl class="status-kv inline">
            <div><dt>物理核心</dt><dd>{{ data.cpu.physicalCores ?? '—' }}</dd></div>
            <div><dt>逻辑核心</dt><dd>{{ data.cpu.logicalCores }}</dd></div>
            <div><dt>CPU 频率</dt><dd>{{ data.cpu.frequencyMHz == null ? '—' : `${num(data.cpu.frequencyMHz)} MHz` }}</dd></div>
            <div><dt>CPU 占用率</dt><dd>{{ cpuAverage }}</dd></div>
          </dl>
          <h4>核心使用率</h4>
          <div class="core-grid"><span v-for="(usage, index) in coreUsage" :key="index">CPU-{{ index }}: {{ usage == null ? '—' : `${usage.toFixed(1)}%` }}</span></div>
          <button v-if="data.cpu.usage.length > 8" class="detail-link" @click="allCores = !allCores">{{ allCores ? '收起核心' : '全部核心' }}</button>
        </template>
        <template v-if="kind === 'mem'">
          <h3>系统内存</h3>
          <dl class="status-matrix">
            <div><dt>总数</dt><dd>{{ bytes(data.memory.total) }}</dd></div><div><dt>已用</dt><dd>{{ bytes(data.memory.used) }}</dd></div>
            <div><dt>空闲</dt><dd>{{ bytes(data.memory.free) }}</dd></div><div><dt>可用</dt><dd>{{ bytes(data.memory.available) }}</dd></div>
            <div><dt>共享</dt><dd>{{ bytes(data.memory.shared) }}</dd></div><div><dt>缓存</dt><dd>{{ bytes(data.memory.cached) }}</dd></div>
            <div><dt>使用率</dt><dd>{{ percent(data.memory.used, data.memory.total) }}</dd></div>
          </dl>
          <h3>Swap 分区</h3>
          <dl v-if="data.memory.swapTotal" class="status-matrix">
            <div><dt>总数</dt><dd>{{ bytes(data.memory.swapTotal) }}</dd></div><div><dt>已用</dt><dd>{{ bytes(data.memory.swapUsed) }}</dd></div>
            <div><dt>空闲</dt><dd>{{ bytes(data.memory.swapTotal - data.memory.swapUsed) }}</dd></div><div><dt>使用率</dt><dd>{{ percent(data.memory.swapUsed, data.memory.swapTotal) }}</dd></div>
          </dl><p v-else-if="data.memory.swapTotal === 0">未配置 Swap</p><p v-else>Swap 数据未知</p>
        </template>
        <template v-if="kind === 'disk'">
          <dl class="status-kv"><div><dt>挂载点</dt><dd>{{ data.disk.mount }}</dd></div><div><dt>类型</dt><dd>{{ data.disk.type }}</dd></div><div><dt>文件系统</dt><dd>{{ data.disk.device }}</dd></div></dl>
          <h3>Inode</h3><dl class="status-matrix">
            <div><dt>总数</dt><dd>{{ validNumber(data.disk.inodesTotal) ? data.disk.inodesTotal.toLocaleString() : '—' }}</dd></div><div><dt>已用</dt><dd>{{ validNumber(data.disk.inodesUsed) ? data.disk.inodesUsed.toLocaleString() : '—' }}</dd></div>
            <div><dt>空闲</dt><dd>{{ validNumber(data.disk.inodesFree) ? data.disk.inodesFree.toLocaleString() : '—' }}</dd></div><div><dt>使用率</dt><dd>{{ percent(data.disk.inodesUsed, data.disk.inodesTotal) }}</dd></div>
          </dl>
          <h3>磁盘</h3><dl class="status-matrix">
            <div><dt>总数</dt><dd>{{ bytes(data.disk.total) }}</dd></div><div><dt>已用</dt><dd>{{ bytes(data.disk.used) }}</dd></div>
            <div><dt>空闲</dt><dd>{{ bytes(data.disk.free) }}</dd></div>
            <div><dt>可用</dt><dd>{{ bytes(data.disk.available) }}</dd></div><div><dt>使用率</dt><dd>{{ percent(data.disk.used, data.disk.used + data.disk.available) }}</dd></div>
          </dl>
        </template>
        <button v-if="kind !== 'disk'" type="button" class="detail-link process-top-trigger" :aria-expanded="processExpanded" :disabled="confirming || killing" @click="toggleProcesses">{{ kind === 'mem' ? '内存' : 'CPU' }} 占用 Top 5 进程 <span aria-hidden="true">{{ processExpanded ? '⌄' : '›' }}</span></button>
        <section v-if="processExpanded" class="host-process-content" aria-label="Top 5 进程">
          <div class="process-toolbar">
            <button type="button" class="detail-link process-refresh" :disabled="processLoading || killing || confirming" @click="loadProcesses"><span v-if="processLoading" role="status">正在读取进程…</span><span v-else>刷新进程</span></button>
            <span v-if="processError" role="alert" class="process-feedback"><span :title="processError">{{ processError }}</span> <button type="button" class="detail-link" @click="loadProcesses">重试</button></span>
          </div>
          <table><thead><tr><th>进程</th><th v-if="kind === 'mem'">内存</th><th>占比</th><th>操作</th></tr></thead>
            <tbody><tr v-for="item in topProcesses" :key="item.pid"><td :title="item.command">{{ processName(item) }}</td>
              <td v-if="kind === 'mem'">{{ humanMemory(item.rssKb) }}</td><td>{{ (kind === 'mem' ? item.memPct : item.cpuPct).toFixed(2) }}%</td>
              <td><button class="detail-link" :disabled="killing || item.pid <= 1" @click="stopProcess(item)">结束</button></td></tr>
              <tr v-if="!topProcesses.length && !processLoading && !processError"><td :colspan="kind === 'mem' ? 4 : 3">暂无可显示的进程</td></tr></tbody></table>

        </section>
      </template>
      <p v-else-if="!loading && !snapshotLoading && !error && !snapshotError">暂无主机状态采样</p>
    </div>
  </component>

</template>

<style scoped>
.status-trigger { display:block; width:100%; padding:0; margin:0; border:0; background:none; color:inherit; font:inherit; text-align:inherit; cursor:pointer; }
.status-trigger:focus-visible { outline:2px solid var(--accent); outline-offset:3px; border-radius:10px; }
.host-status-content { color:var(--text-muted); font-size:12px; line-height:1.7; }
.status-close { display:block; margin-inline-start:auto; margin-bottom:8px; }
h3 { margin:0 0 12px; color:var(--text); font-size:13px; font-weight:600; overflow-wrap:anywhere; }
h3:not(:first-child) { margin-top:16px; }
h4 { margin:12px 0 8px; font-size:12px; color:var(--accent); font-weight:500; }
p { margin:8px 0; }
dl { margin:0; } dt { color:var(--text); } dd { margin:0; font-variant-numeric:tabular-nums; }
.status-kv > div { display:flex; gap:16px; margin:8px 0; } .status-kv dt { min-width:64px; } .status-kv.inline { display:flex; flex-wrap:wrap; column-gap:16px; } .status-kv.inline dt { min-width:0; }
.status-matrix { display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); gap:12px 16px; } .status-matrix dt { margin-bottom:8px; font-weight:500; }
.core-grid { display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); gap:4px 12px; }
.status-host { width:100%; margin-bottom:12px; padding:4px 8px; border:1px solid var(--border-strong); border-radius:4px; background:var(--bg-card); color:var(--text); }
.detail-link { padding:0; border:0; background:none; color:var(--accent); font:inherit; cursor:pointer; } .detail-link:disabled { opacity:.5; cursor:not-allowed; }
.process-top-trigger { display:block; margin-top:12px; }
.host-process-content { overflow-x:auto; }
.process-toolbar { display:flex; align-items:center; gap:12px; height:28px; white-space:nowrap; }
.process-refresh { flex:0 0 100px; text-align:left; }
.process-feedback { display:flex; gap:8px; min-width:0; align-items:center; }
.process-feedback > span { overflow:hidden; text-overflow:ellipsis; }
.process-feedback > button { flex:none; }
table { width:100%; border-collapse:collapse; margin-top:12px; table-layout:fixed; } th,td { padding:10px 8px; text-align:left; border-bottom:1px solid var(--border); overflow:hidden; text-overflow:ellipsis; white-space:nowrap; } th { color:var(--text-faint); font-weight:500; } th:first-child,td:first-child { width:40%; }
</style>
<style>
.host-status-popper.el-popover { box-sizing:border-box; max-width:calc(100vw - 24px); max-height:min(680px,calc(100dvh - 24px)); overflow-y:auto; padding:16px; background:var(--bg-card); color:var(--text); border:1px solid var(--card-border); border-radius:4px; box-shadow:0 2px 12px rgb(0 0 0 / .08); }
</style>

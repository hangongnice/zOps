<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { getMonitorSummary, type HostSummary, type MonitorSummary } from '@/api/monitor'
import { toErrorText } from '@/api/http'
import { useWallPolling } from '@/composables/useWallPolling'
import WallFrame from '@/components/monitor/WallFrame.vue'
import WallCpuTrend from '@/components/monitor/WallCpuTrend.vue'

defineProps<{ embedded?: boolean }>()
const metrics = [
  { key: 'cpu', label: 'CPU' }, { key: 'mem', label: '内存' }, { key: 'disk', label: '磁盘' },
] as const
const statusText: Record<string, string> = { online: '在线', offline: '离线', unknown: '未知' }
const clock = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false })
const summary = shallowRef<MonitorSummary>()
const error = ref('')
const updated = ref(0)

function sampleText(host: HostSummary) {
  if (!host.collectedAt) return '暂无采样'
  const at = Date.parse(host.collectedAt)
  const expired = host.stale && host.load1 == null && metrics.every(m => host[m.key] == null)
  const label = expired ? '采样过期' : '采样'
  return Number.isFinite(at) ? `${label} ${clock.format(at)}` : label
}

const { active, refresh } = useWallPolling(async signal => {
  try {
    const result = await getMonitorSummary(signal)
    if (signal.aborted) return
    if (result.code !== 0 || !result.data) throw Object.assign(new Error(result.message || '读取主机监控失败'), {code:result.code})
    summary.value = result.data
    updated.value = Date.now()
    error.value = ''
  } catch (cause) {
    if (signal.aborted) return
    const status = Number((cause as {code?:number})?.code)
    if (!(status >= 500)) summary.value = undefined
    error.value = toErrorText(cause, '读取主机监控失败') + (summary.value ? '，显示上次成功采样' : '')
  }
})
watch(active, running => { if (!running) summary.value = undefined })
</script>

<template>
  <WallFrame title="主机监控大屏" icon="monitor" :items="summary?.hosts" :item-key="host => host.hostId"
    :error="error" :updated="updated" :active="active" unit="台主机" density-label="每屏主机数" empty-text="暂无可监控的主机" @retry="refresh">
    <template v-if="summary" #counts>
      <span><i class="dot online" />在线 <b>{{ summary.online }}</b></span>
      <span><i class="dot offline" />离线 <b>{{ summary.offline }}</b></span>
        <span><i class="dot" />未知 <b>{{ summary.unknown }}</b></span>
    </template>
    <template #emptyAction><router-link to="/hosts">主机管理 ↗</router-link></template>
    <template #tile="{ item: host, size }">
      <header class="tile-head">
        <div class="tile-id"><h2><router-link :to="{ name: 'monitor', query: { host: host.hostId } }" :title="`查看 ${host.name} 的监控`">{{ host.name }}</router-link></h2><span :title="host.address">{{ host.address }}</span></div>
        <span v-if="host.openAlerts > 0" class="wall-alert-count">告警 {{ host.openAlerts }}</span>
        <span class="host-status" :class="host.status"><i class="dot" :class="host.status" />{{ statusText[host.status] || '未知' }}</span>
      </header>
      <div class="readings">
        <div v-for="m in metrics.slice(0,2)" :key="m.key" class="reading" :class="m.key">
          <span>{{ m.label }}</span>
          <strong>{{ host[m.key]?.toFixed(1) ?? '—' }}<small v-if="host[m.key] != null">%</small></strong>
          <i class="track" aria-hidden="true"><i v-if="host[m.key] != null" :style="{ width: Math.max(0, Math.min(100, host[m.key]!)) + '%' }" /></i>
        </div>
        <div class="reading load"><span>负载</span><strong>{{ host.load1?.toFixed(2) ?? '—' }}</strong></div>
      </div>
      <WallCpuTrend v-if="!embedded && size === 4 && active" :host-id="host.hostId" :minute="Math.floor(updated / 60_000)" />
      <div v-if="embedded && host.cpu != null" class="wall-usage" aria-label="CPU 使用率">
        <i :style="{width:Math.max(0, Math.min(100, host.cpu)) + '%'}" :class="{ warning: host.openAlerts > 0 }" />
      </div>
      <footer class="tile-foot">
        <span>磁盘 <b>{{ host.disk == null ? '—' : host.disk.toFixed(1) + '%' }}</b></span>
        
        <span :title="host.collectedAt || undefined">{{ sampleText(host) }}</span>
      </footer>
    </template>
  </WallFrame>
</template>

<style scoped>

.wall-alert-count { margin-inline-start:auto; color:#ffb7be; border:1px solid #a85a64; padding:2px 6px; border-radius:var(--r-sm); font-size:11px; }
.monitor-wall :deep(.wall-tile:has(.wall-alert-count,.host-status.offline)) { border-color:#dd7884; }
.monitor-wall :deep(.reading) { background:#0f1929; padding:5px; border-radius:4px; }

.wall-usage { height:6px; border-radius:4px; background:#34445a; overflow:hidden; }
.wall-usage i { display:block; height:100%; background:#60d7a7; }
.wall-usage i.warning { background:#f1878c; }
.monitor-sidewall[data-size="4"] :deep(.tile-field) { grid-template-columns:repeat(2,minmax(0,1fr)); grid-template-rows:repeat(2,minmax(0,1fr)); grid-auto-rows:1fr; align-content:stretch; }
.monitor-sidewall[data-size="4"] :deep(.wall-tile) { padding:9px; gap:6px; }
.monitor-sidewall[data-size="4"] :deep(.readings) { flex:0; align-content:start; gap:4px; }
.monitor-sidewall[data-size="4"] :deep(.reading strong) { font-size:14px; }
.monitor-sidewall[data-size="4"] :deep(.tile-head) { flex-wrap:wrap; }
.monitor-sidewall[data-size="4"] :deep(.tile-foot) { margin-top:auto; }
@container wall (max-width:345px) { .monitor-sidewall[data-size="4"] :deep(.tile-field) { grid-template-columns:minmax(0,1fr); grid-template-rows:none; } }

</style>

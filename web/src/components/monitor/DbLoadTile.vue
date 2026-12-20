<script lang="ts">
import type { DatabaseLoadRow, DbEngine } from '@/api/database'
export interface DatabaseCard extends DatabaseLoadRow {
  id: string; host: string; source: string; port: number | null; engine: DbEngine
  time: number; rate?: number; history: { time: number; value: number }[]
}
</script>
<script setup lang="ts">
import { computed } from 'vue'
const props = defineProps<{ db: DatabaseCard; size: number }>()
const names = {mysql:'MySQL', postgres:'PostgreSQL', redis:'Redis', mongodb:'MongoDB'}
const unit = computed(() => ({mysql:'默认库语句/秒', postgres:'事务/秒', mongodb:'集合操作/秒', redis:'键数'})[props.db.engine])
const format = new Intl.NumberFormat('zh-CN', {maximumFractionDigits:2})
const clock = new Intl.DateTimeFormat('zh-CN', {hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false})
const metrics = computed(() => {
  const d = props.db
  if (d.engine === 'redis') return [{label:'键数', value:d.keys}, {label:'设有过期时间的键', value:d.expires}, {label:'已选中此库的连接', value:d.connections}]
  if (d.engine === 'mongodb') return [{label:unit.value, value:d.rate}, {label:'磁盘占用（MiB）', value:d.bytes == null ? undefined : d.bytes/1048576}]
  return [{label:'连接数',value:d.connections}, {label:unit.value,value:d.rate}, {label:'活跃连接',value:d.active}]
})
const plot = computed(() => {
  const h = props.db.history
  if (h.length < 2) return
  const peak = Math.max(...h.map(p => p.value), 1)
  const span = h[h.length-1]!.time-h[0]!.time
  return {peak, span: Math.round(span/1000), points: h.map(p => `${(p.time-h[0]!.time)/span*100},${30-p.value/peak*28}`).join(' ')}
})
const note = computed(() => props.db.engine === 'redis' ? '键数趋势' : props.db.total == null ? '分库速率统计不可用' : props.db.rate == null ? '等待第二次采样' : '')
</script>
<template>
  <header class="tile-head">
    <div class="tile-id"><h2 :title="db.name">{{ db.name }}</h2><span :title="db.source">{{ names[db.engine] }} · {{ db.host }}{{ db.port ? ':' + db.port : '' }} · {{ db.source }}</span></div>
    <span class="host-status"><i class="dot online" />已采样</span>
  </header>
  <div class="readings db-readings">
    <div v-for="m in metrics" :key="m.label" class="reading"><span>{{ m.label }}</span><strong>{{ m.value == null ? '—' : format.format(m.value) }}</strong></div>
  </div>
  <figure v-if="size === 4" class="db-trend">
    <figcaption>{{ unit }}<span v-if="plot">近 {{ plot.span }} 秒 · 0–{{ format.format(plot.peak) }}</span></figcaption>
    <div class="db-plot"><svg v-if="plot" viewBox="0 0 100 32" preserveAspectRatio="none" role="img" :aria-label="unit+'趋势'"><polyline :points="plot.points" fill="none" stroke="currentColor" stroke-width="1.6" vector-effect="non-scaling-stroke"/></svg>
      <span v-else>{{ db.engine !== 'redis' && db.total == null ? '分库速率统计不可用' : '等待趋势样本' }}</span></div>
  </figure>
  <footer class="tile-foot"><span>{{ note }}</span><span>采样 {{ Number.isFinite(db.time) ? clock.format(db.time) : '未知' }}</span></footer>
</template>
<style scoped>
.db-readings .reading strong { overflow-wrap: anywhere; }
.db-trend { flex: 1; min-height: 54px; display: flex; flex-direction: column; margin: 0; gap: 6px; color: var(--cyan); }
.db-trend figcaption { display: flex; justify-content: space-between; flex-wrap: wrap; gap: 4px; }
.db-trend figcaption, .db-trend span { color: var(--muted); font-size: 12px; }
.db-plot { position: relative; min-height: 30px; flex: 1; display: grid; place-items: center; border-block: 1px solid var(--rule); background: repeating-linear-gradient(to top, transparent 0 calc(25% - 1px), #263543 calc(25% - 1px) 25%); }
.db-plot svg { position: absolute; inset: 0; width: 100%; height: 100%; }
</style>

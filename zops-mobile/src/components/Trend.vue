<script setup lang="ts">
import { computed, watch, ref } from 'vue'
import { api, useLoad } from '../lib/state'
import { lines, metricName, percent } from '../lib/rules'
import type { MetricSeries } from '../lib/models'
import type { EntityId } from '../lib/entityId'
const p = defineProps<{
  id: EntityId
  hours: number
  metric: string
  limit?: number | null
  mini?: boolean
  summary?: boolean
  revision?: string
}>()
const { data, error, loading, refresh } = useLoad(() =>
  api().get<MetricSeries>('/hosts/' + p.id + '/metrics?hours=' + p.hours + '&maxPoints=180')
)
watch(
  () => [p.id, p.hours, p.revision],
  ([id, hours], [oldId, oldHours]) => refresh(id === oldId && hours === oldHours)
)
const end = computed(() => {
  void data.value
  return Date.now()
})
const start = computed(() => end.value - p.hours * 3600000)
const points = computed(() => {
  const metric = p.metric
  if (metric !== 'cpu' && metric !== 'mem' && metric !== 'disk') return []
  return (data.value?.points || []).map((v) => ({ time: Date.parse(v.t), value: v[metric] }))
})
const paths = computed(() => lines(points.value, start.value, end.value))
const samples = computed(() => points.value
  .filter(v => v.time >= start.value && v.time <= end.value && Number.isFinite(v.value))
  .sort((a, b) => a.time - b.time))
const bounds = computed(() => {
  const values = samples.value.map(point => point.value!)
  return { low: Math.min(...values), high: Math.max(...values) }
})
const selected = ref<number | null>(null)
const sample = computed(() => selected.value == null ? undefined : samples.value[selected.value])
const timestamp = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false
}).format
const readout = computed(() => {
  const v = sample.value ?? samples.value.at(-1)
  return v ? timestamp(v.time) + ' · ' + percent(v.value) : ''
})
let drag: { id: number; left: number; width: number; previous: number | null } | undefined
watch(points, () => { selected.value = null; drag = undefined })
function pick(e: PointerEvent) {
  if (!drag || drag.id !== e.pointerId) return
  // Match the plot's 0–300 range inside the padded SVG viewBox.
  const fraction = ((e.clientX - drag.left) / drag.width * 306 - 3) / 300
  const time = start.value + fraction * (end.value - start.value)
  const rows = samples.value
  let i = 0
  while (i + 1 < rows.length && time > (rows[i].time + rows[i + 1].time) / 2) i++
  selected.value = i
}
function begin(e: PointerEvent) {
  if (!e.isPrimary || e.button !== 0) return
  const el = e.currentTarget as HTMLElement
  const { left, width } = el.getBoundingClientRect()
  if (!width) return
  el.setPointerCapture(e.pointerId)
  drag = { id: e.pointerId, left, width, previous: selected.value }
  pick(e)
}
function finish(e: PointerEvent) {
  if (!drag || drag.id !== e.pointerId) return
  if (e.type === 'pointercancel') selected.value = drag.previous
  drag = undefined
}
function navigate(e: KeyboardEvent) {
  const last = samples.value.length - 1
  switch (e.key) {
    case 'Home': selected.value = 0; break
    case 'End': selected.value = last; break
    case 'ArrowRight':
    case 'ArrowUp': selected.value = Math.min(last, (selected.value ?? -1) + 1); break
    case 'ArrowLeft':
    case 'ArrowDown': selected.value = Math.max(0, (selected.value ?? last + 1) - 1); break
    case 'Escape':
      if (!sample.value) return
      selected.value = null
      break
    default: return
  }
  e.preventDefault()
  e.stopPropagation()
}
const events = { pointerdown: begin, pointermove: pick, pointerup: finish, pointercancel: finish, keydown: navigate }
const fmt = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false }).format
const day = new Intl.DateTimeFormat('zh-CN', { month: '2-digit', day: '2-digit' }).format
const crossesDay = computed(() => day(start.value) !== day(end.value))
const color = computed(() => {
  if (p.limit != null) return 'var(--red)'
  if (p.metric === 'mem') return 'var(--rz-teal)'
  if (p.metric === 'disk') return 'var(--disk-tone)'
  return 'var(--rz-blue)'
})
const uid = ref('g' + Math.random().toString(36).slice(2))
</script>
<template>
  <div v-if="paths.length" :style="mini ? { width: '40%' } : {}">
    <div
      :class="{ 'trend-picker': !mini }"
      :role="mini ? undefined : 'slider'"
      :tabindex="mini ? undefined : 0"
      :aria-label="mini ? undefined : metricName(metric) + ' ' + hours + ' 小时采样'"
      :aria-valuemin="mini ? undefined : 1"
      :aria-valuemax="mini ? undefined : samples.length"
      :aria-valuenow="mini ? undefined : (selected ?? samples.length - 1) + 1"
      :aria-valuetext="mini ? undefined : readout"
      v-on="mini ? {} : events"
    >
      <svg
        v-memo="[paths, color, limit, mini]"
        :aria-hidden="!mini"
        :class="['spark', { tiny: mini }]"
        style="width: 100%"
        viewBox="-3 0 306 100"
        preserveAspectRatio="none"
        role="img"
        :aria-label="hours + ' 小时趋势，共 ' + data?.points.length + ' 个样本'"
      >
        <defs>
          <linearGradient :id="uid" x2="0" y2="1">
            <stop :stop-color="color" stop-opacity=".22" />
            <stop offset="1" :stop-color="color" stop-opacity=".02" />
          </linearGradient>
        </defs>
        <path v-if="!mini" d="M0 25H300 M0 50H300 M0 75H300" stroke="var(--line)" stroke-dasharray="3 4" />
        <path
          v-if="limit != null && limit >= 0 && limit <= 100"
          :d="'M0 ' + (98 - limit * 0.94) + 'H300'"
          stroke="var(--red)"
          stroke-dasharray="5 4"
        />
        <template v-for="(line, i) in paths" :key="i">
          <circle
            v-if="!line.includes(' ')"
            :cx="line.split(',')[0]"
            :cy="line.split(',')[1]"
            r="2.8"
            :fill="color"
          />
          <template v-else>
            <polygon
              :points="line + ' ' + line.split(' ').at(-1)!.split(',')[0] + ',98 ' + line.split(',')[0] + ',98'"
              :fill="'url(#' + uid + ')'"
            />
            <polyline
              :points="line"
              fill="none"
              :stroke="color"
              :stroke-width="mini ? 4 : 2.4"
              stroke-linejoin="round"
            />
          </template>
        </template>
      </svg>
      <div v-if="!mini && sample" class="trend-cursor" :style="{
        left: ((sample.time - start) / (end - start) * 300 + 3) / 306 * 100 + '%',
        '--y': (98 - Math.max(0, Math.min(sample.value!, 100)) * 0.94) + '%',
        color
      }" />
    </div>
    <div v-if="!mini" class="scale">
      <span>{{ crossesDay && !sample ? day(start) + ' ' : '' }}{{ fmt(start) }}</span>
      <strong v-if="sample" class="trend-value">{{ readout }}</strong>
      <span v-else>{{ hours }} 小时 · 滑动查看</span>
      <span>{{ crossesDay && !sample ? day(end) + ' ' : '' }}{{ fmt(end) }}</span>
    </div>
    <div v-if="summary && samples.length" class="sample-strip" aria-label="图中采样统计">
      <small>最低 <b>{{ percent(bounds.low) }}</b></small>
      <small>最高 <b>{{ percent(bounds.high) }}</b></small>
      <small>有效点 <b>{{ samples.length }}</b></small>
    </div>
  </div>
  <div v-else-if="!mini" class="empty">{{ error || (loading ? '读取趋势…' : '本时段没有有效采样') }}</div>
</template>

<style scoped>
.sample-strip {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 5px;
  padding: 10px 3px 0;
  margin-top: 9px;
  border-top: 1px solid var(--line);
}
.sample-strip b { color: var(--ink); font-variant-numeric: tabular-nums; }
.scale { align-items: center; gap: 5px; text-align: center; }
.trend-picker {
  position: relative;
  touch-action: pan-y pinch-zoom;
  user-select: none;
  cursor: crosshair;
}
.trend-picker:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.trend-cursor {
  position: absolute;
  inset-block: 0;
  border-left: 1px dashed var(--muted);
  pointer-events: none;
}
.trend-cursor::after {
  content: '';
  position: absolute;
  top: var(--y);
  left: -0.5px;
  transform: translate(-50%, -50%);
  width: 8px;
  height: 8px;
  border-radius: 50%;
  border: 2px solid var(--paper);
  background: currentColor;
}
.trend-value { color: var(--ink); text-align: center; font-variant-numeric: tabular-nums; }
</style>

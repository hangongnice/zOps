<script setup lang="ts">
import { computed, watch, ref } from 'vue'
import { api, useLoad } from '../lib/state'
import { lines } from '../lib/rules'
import type { MetricSeries } from '../lib/models'
import type { EntityId } from '../lib/entityId'
const p = defineProps<{
  id: EntityId
  hours: number
  metric: string
  limit?: number | null
  mini?: boolean
  revision?: string
}>()
const { data, error, loading, refresh } = useLoad(() =>
  api().get<MetricSeries>('/hosts/' + p.id + '/metrics?hours=' + p.hours + '&maxPoints=180')
)
watch(
  () => [p.id, p.hours, p.revision],
  () => refresh()
)
const end = computed(() => {
  void data.value
  return Date.now()
})
const start = computed(() => end.value - p.hours * 3600000)
const paths = computed(() => {
  const metric = p.metric
  if (metric !== 'cpu' && metric !== 'mem' && metric !== 'disk') return []
  return lines(
    (data.value?.points || []).map((v) => ({ time: Date.parse(v.t), value: v[metric] })),
    start.value,
    end.value
  )
})
const fmt = (n: number) =>
  new Date(n).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false })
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
    <svg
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
    <div v-if="!mini" class="scale">
      <span>{{ fmt(start) }}</span
      ><span>{{ hours }} 小时</span><span>{{ fmt(end) }}</span>
    </div>
  </div>
  <div v-else-if="!mini" class="empty">{{ error || (loading ? '读取趋势…' : '本时段没有有效采样') }}</div>
</template>

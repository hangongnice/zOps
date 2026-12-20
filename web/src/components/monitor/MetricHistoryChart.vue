<script setup lang="ts">
import { computed, toRef } from 'vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import { formatRate, useMetricChart, type ChartSeries } from '@/composables/useMetricChart'
import type { MetricPoint } from '@/api/metric'

const props = defineProps<{ title: string; points: MetricPoint[]; series: ChartSeries[]; unit?: 'percent' | 'rate' | 'number' }>()
const { lines, gridLines, xLabels, lastValues, PAD, PW, PH } = useMetricChart(toRef(props, 'points'), props.series, props.unit === 'percent' ? 100 : undefined)
const populated = computed(() => props.points.some((point) => props.series.some((series) => typeof point[series.key] === 'number')))
function value(v: number | null | undefined) {
  if (v == null) return '—'
  if (props.unit === 'rate') return formatRate(v)
  return `${Number(v.toFixed(2))}${props.unit === 'percent' ? '%' : ''}`
}
</script>

<template>
  <PanelCard :title="title" class="history-chart">
    <template v-if="$slots.controls" #actions><slot name="controls" /></template>
    <div v-if="populated" class="chart-plot" role="img" :aria-label="`${title}历史曲线，共 ${points.length} 条采样`">
      <div class="chart-y-labels" aria-hidden="true">
        <span v-for="tick in gridLines" :key="tick.y" :style="{ top: `${(tick.y - PAD.t) / PH * 100}%` }">{{ value(tick.value) }}</span>
      </div>
      <svg :viewBox="`${PAD.l} ${PAD.t} ${PW} ${PH}`" preserveAspectRatio="none" aria-hidden="true">
        <line v-for="tick in gridLines" :key="tick.y" :x1="PAD.l" :x2="PAD.l + PW" :y1="tick.y" :y2="tick.y" class="chart-grid" />
        <g v-for="line in lines" :key="line.key">
          <path :d="line.area" :fill="line.color" fill-opacity=".08" />
          <path :d="line.d" :stroke="line.color" :stroke-dasharray="line.dash" class="chart-line" />
          <circle v-for="(dot, i) in line.dots" :key="i" :cx="dot.x" :cy="dot.y" r="3" :fill="line.color" />
        </g>
      </svg>
      <div class="chart-x-labels" aria-hidden="true">
        <span v-for="(label, i) in xLabels" :key="i" :style="{ left: `${(label.x - PAD.l) / PW * 100}%` }">{{ label.label }}</span>
      </div>
    </div>
    <el-empty v-else :image-size="54" description="当前范围内暂无采样" class="chart-empty" />
    <div class="chart-legend">
      <span v-for="item in lastValues" :key="item.key"><i :style="{ background: item.color }" />{{ item.label }}<b>{{ value(item.value) }}</b></span>
    </div>
  </PanelCard>
</template>

<style scoped>
.history-chart { min-width: 0; }
.chart-plot { position: relative; height: 214px; margin: 12px 14px 36px 70px; }
.chart-plot svg { display: block; width: 100%; height: 100%; overflow: visible; }
.chart-grid { stroke: var(--border); stroke-dasharray: 4 4; vector-effect: non-scaling-stroke; }
.chart-line { fill: none; stroke-width: 1.8; vector-effect: non-scaling-stroke; }
.chart-y-labels { position: absolute; inset: 0 auto 0 -70px; width: 62px; }
.chart-y-labels span { position: absolute; right: 0; transform: translateY(-50%); font-size: 12px; color: var(--text-muted); white-space: nowrap; }
.chart-x-labels { position: absolute; inset: 100% 0 auto; height: 26px; margin-top: 10px; }
.chart-x-labels span { position: absolute; transform: translateX(-50%); color: var(--text-muted); white-space: nowrap; font-size: 12px; }
.chart-x-labels span:first-child { transform: none; }
.chart-x-labels span:last-child:not(:first-child) { transform: translateX(-100%); }
.chart-legend { display: flex; justify-content: center; gap: 12px 22px; flex-wrap: wrap; min-height: 22px; font-size: 13px; }
.chart-legend span { display: flex; align-items: center; gap: 7px; color: var(--text-muted); }
.chart-legend i { width: 7px; height: 7px; border-radius: 50%; }
.chart-legend b { color: var(--text); font-weight: 500; font-variant-numeric: tabular-nums; }
.chart-empty { min-height: 250px; }
</style>

<script setup lang="ts">
import { ref, watch, useId } from 'vue'
import { getHostMetrics, type MetricPoint } from '@/api/metric'
import { useMetricChart } from '@/composables/useMetricChart'

const fillId = 'wall-' + useId().replace(/[^a-z0-9]/gi, '')
const props = defineProps<{ hostId: number; minute: number }>()
const points = ref<MetricPoint[]>([])
const message = ref('正在读取曲线…')
const { lines, PAD, PW, PH } = useMetricChart(points, [{ key: 'cpu', label: 'CPU', color: 'currentColor' }], 100)

watch(() => [props.hostId, props.minute] as const, async ([id], _, cleanup) => {
  const request = new AbortController()
  cleanup(() => request.abort())
  try {
    const result = await getHostMetrics(id, 1, 60, request.signal)
    if (request.signal.aborted) return
    if (result.code !== 0) throw new Error()
    points.value = result.data.points
    message.value = '近 1 小时暂无 CPU 采样'
  } catch {
    if (request.signal.aborted) return
    points.value = []
    message.value = 'CPU 曲线读取失败'
  }
}, { immediate: true })
</script>

<template>
  <figure class="cpu-trend">
    <figcaption><span>CPU 趋势</span><span>近 1 小时</span></figcaption>
    <div class="trend-plot">
      <svg v-if="lines[0]?.d" :viewBox="`${PAD.l} ${PAD.t} ${PW} ${PH}`" preserveAspectRatio="none" role="img" aria-label="近一小时 CPU 使用率，纵轴 0 至 100%">
        <defs>
          <linearGradient :id="fillId" x1="0" x2="0" y1="0" y2="1">
            <stop stop-color="currentColor" stop-opacity=".24"/>
            <stop offset="1" stop-color="currentColor" stop-opacity=".015"/>
          </linearGradient>
        </defs>
        <path :d="lines[0].area" :fill="'url(#'+fillId+')'" />
        <path :d="lines[0].d" fill="none" stroke="currentColor" stroke-width="1.7" vector-effect="non-scaling-stroke" />
        <circle v-for="(dot, index) in lines[0].dots" :key="index" :cx="dot.x" :cy="dot.y" r="4" fill="currentColor" />
      </svg>
      <span v-else>{{ message }}</span>
    </div>
  </figure>
</template>

<style scoped>
.cpu-trend { margin: 0; display: flex; flex: 1; flex-direction: column; gap: 9px; min-height: 58px; }
figcaption { display: flex; justify-content: space-between; color: #a8b7c6; font-size: 12px; }
.trend-plot { flex: 1; min-height: 34px; position: relative; display: grid; place-items: center; color: #63dad4; border-block: 1px solid #334253; background: repeating-linear-gradient(to top, transparent 0 calc(25% - 1px), #263543 calc(25% - 1px) 25%); }
.trend-plot svg { position: absolute; inset: 0; width: 100%; height: 100%; }
.trend-plot span { padding: 3px 8px; background: #16212d; color: #a8b7c6; font-size: 12px; }
</style>

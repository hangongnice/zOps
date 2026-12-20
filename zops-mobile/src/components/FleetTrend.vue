<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, useLoad } from '../lib/state'
import { lines, percent } from '../lib/rules'
import { liveTrend, gapMs, type Sample, type TrendSample, type SeriesKey } from '../lib/fleetTrend'

const props = defineProps<{revision:string; total?:number}>()
const hours = ref(0)
const metrics = [
  {key:'cpu', label:'CPU', color:'var(--rz-blue)'},
  {key:'mem', label:'内存', color:'var(--rz-teal)'},
  {key:'disk', label:'磁盘', color:'var(--disk-tone)'}
] as const
const hidden = ref<SeriesKey[]>([])
function toggle(key: SeriesKey) {
  if (hidden.value.includes(key)) hidden.value = hidden.value.filter(k => k !== key)
  else if (hidden.value.length === 2) hidden.value = []
  else hidden.value.push(key)
}
const {data, loading, error, refresh} = useLoad(async () => {
  if (hours.value) return api().get<{end:string; points:TrendSample[]}>('/monitor/trend?hours='+hours.value)
  const snapshot = await api().get<{end:string; samples:Sample[]}>('/monitor/live')
  return {end:snapshot.end, points:liveTrend(snapshot.samples)}
})
watch(hours, () => refresh())
watch(() => props.revision, () => { if (!loading.value) void refresh(true) })
const latest = computed(() => data.value?.points.at(-1))
const end = computed(() => Date.parse(data.value?.end || ''))
const start = computed(() => end.value - (hours.value || 1/12)*3600000)
const stale = computed(() => !hours.value && latest.value && end.value - Date.parse(latest.value.at) > gapMs)
const series = computed(() => metrics.filter(m => !hidden.value.includes(m.key)).map(m => ({
  ...m, paths: lines((data.value?.points || []).map(p => ({time: Date.parse(p.at), value:p[m.key] ?? null})),start.value,end.value, hours.value ? undefined : gapMs)
})))
function clock(t:number) {return new Date(t).toLocaleTimeString('zh-CN',{hour12:false,hour:'2-digit',minute:'2-digit'})}
</script>
<template>
  <section class="card fleet-trend">
    <div class="between">
      <h2>资源使用趋势</h2>
      <small v-if="stale">等待新采样</small>
      <small v-else-if="latest && !hours">{{latest.hosts}} / {{total ?? '—'}} 台采样</small>
    </div>
    <div class="ranges" role="group" aria-label="时间范围">
      <button v-for="h in [0,1,6,24]" :key="h" :aria-pressed="hours===h" @click="hours=h">{{ h ? h+' 小时' : '近 5 分钟' }}</button>
    </div>
    <div class="between" role="group" aria-label="显示指标">
      <button v-for="m in metrics" :key="m.key" :aria-pressed="!hidden.includes(m.key)" @click="toggle(m.key)">
        <small><i :style="{background:m.color}"/>平均 {{m.label}}</small>
        <b>{{stale ? '—' : percent(latest?.[m.key])}}</b>
      </button>
    </div>
    <button v-if="error" class="link" @click="refresh()">{{ error }} · 重试</button>
    <template v-else-if="series.some(s => s.paths.length)">
      <div class="plot">
        <small v-for="n in [0,50,100]" :key="n" :style="{top:(98-n*.94)+'%'}">{{n}}%</small>
        <svg viewBox="0 0 300 100" preserveAspectRatio="none" role="img" :aria-label="clock(start)+' 至 '+clock(end)+' 各主机平均使用率趋势'">
          <path d="M0 4H300 M0 51H300 M0 98H300" stroke="var(--line)" stroke-dasharray="4 3"/>
          <g v-for="s in series" :key="s.key">
            <template v-for="(path,i) in s.paths" :key="i">
              <polyline v-if="path.includes(' ')" :points="path" fill="none" :stroke="s.color" stroke-width="2" :stroke-dasharray="s.key==='disk'?'6 4':undefined" stroke-linejoin="round" vector-effect="non-scaling-stroke"/>
              <circle v-else :cx="path.split(',')[0]" :cy="path.split(',')[1]" r="2.5" :fill="s.color"/>
            </template>
          </g>
        </svg>
      </div>
      <div class="between"><small>{{clock(start)}}</small><small>{{clock((start+end)/2)}}</small><small>{{clock(end)}}</small></div>
    </template>
    <p v-else class="sub">{{loading ? '读取采样中…' : '所选时段暂无采样'}}</p>
  </section>
</template>
<style scoped>
.fleet-trend{margin-top:14px}
.ranges{display:flex;background:var(--bg);border-radius:12px;margin:10px 0;padding:3px}
.ranges button{flex:1;text-align:center;white-space:nowrap;min-height:38px;font-size:13px;color:var(--muted);border-radius:10px}
.ranges [aria-pressed=true]{color:var(--ink);font-weight:600;background:var(--paper);box-shadow:0 1px 4px #11245116}
.between [aria-pressed=false]{opacity:.6;text-decoration:line-through}
small{font-size:12px;color:var(--muted)}
button b{display:block;font-size:16px}
i{display:inline-block;width:8px;height:8px;border-radius:50%;margin-right:5px}
.plot{position:relative;padding-left:41px;margin:12px 0 7px}
.plot svg{width:100%;height:108px;overflow:visible}
.plot small{position:absolute;left:0;transform:translateY(-50%)}
</style>

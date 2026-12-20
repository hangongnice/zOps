<script setup lang="ts">
import { computed } from 'vue'
import type { HostSummary } from '@/api/monitor'
import RIcon from './RIcon.vue'

const props = defineProps<{hosts:HostSummary[]}>()
const metrics = [
  { key:'cpu', title:'CPU', icon:'cpu' },
  { key:'mem', title:'内存', icon:'memory-stick' },
  { key:'disk', title:'磁盘', icon:'hard-drive' },
] as const
const leaders = computed(() => metrics.map(metric => {
  let host:HostSummary | undefined
  let max:number | null = null
  for (const h of props.hosts) {
    const value = h[metric.key]
    if (h.stale || h.status !== 'online' || value == null || !Number.isFinite(value)) continue
    if (max === null || value > max) {
      host = h
      max = value
    }
  }
  return { ...metric, host, max }
}).filter(row => row.host))
</script>

<template>
  <section v-if="leaders.length" class="leaders">
    <h3>各项占用最高的主机</h3>
    <RouterLink v-for="row in leaders" :key="row.key"
      :to="{name:'host-detail',params:{id:row.host!.hostId}}" :class="['leader',row.key]"
      :title="row.title+' · '+row.host!.name+' · 查看主机详情'">
      <i><RIcon :name="row.icon" :size="15"/></i>
      <span>{{row.title}}</span>
      <strong>{{ row.host!.name }}</strong>
      <b>{{row.max!.toFixed(1)}}%</b>
      <RIcon name="chevron-right" :size="13"/>
    </RouterLink>
  </section>
  <RouterLink v-else-if="!hosts.length" class="rz-link setup" to="/hosts">前往主机管理 <RIcon name="arrow-right" :size="14"/></RouterLink>
  <p v-else class="waiting">等待在线主机上报新数据</p>
</template>

<style scoped>
.leaders{container-type:inline-size;flex:1;display:flex;flex-direction:column;min-height:0;padding-block:12px 0}
.leaders h3,.waiting{font-size:12.5px;color:var(--text-muted);font-weight:500;margin:0 0 5px}
.waiting,.setup{margin:auto;text-align:center}
.leader{--ink:var(--rz-blue);flex:1;display:grid;align-items:center;gap:9px;grid-template-columns:26px 38px minmax(0,1fr) auto 13px;color:var(--text-secondary);text-decoration:none;font-size:13px;min-height:34px;border-radius:9px;transition:background .18s ease}
.leader:hover{background:var(--bg-hover)}
.leader i{display:grid;place-items:center;width:26px;height:26px;border-radius:8px;color:var(--ink);background:color-mix(in srgb,var(--ink) 9%,var(--bg-card))}
.leader.mem{--ink:var(--rz-teal)}.leader.disk{--ink:var(--disk-tone)}
.leader strong{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--text);font-weight:540}
.leader b{text-align:right;font-weight:590;color:var(--text);font-variant-numeric:tabular-nums}
.leader>.rz-i{color:var(--text-faint);transition:transform .2s}
.leader:hover strong,.leader:hover>.rz-i{color:var(--accent)}
.leader:hover>.rz-i{transform:translateX(2px)}
@container (max-width:300px){.leader{grid-template-columns:26px 36px 1fr 48px 13px;gap:6px}}
@media(max-width:520px){.leader{min-height:44px}.leaders{padding-top:16px}}
</style>

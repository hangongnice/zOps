<script setup lang="ts">
import RIcon from './RIcon.vue'
import { useTheme } from '@/composables/useTheme'
const { currentSkin } = useTheme()
const symbols: Record<string, string> = { hosts:'server', online:'circle-check', alerts:'bell-ring', diagnose:'message-square-text' }
defineProps<{
  cards: {key:string;name:string;tone:string;n?:number}[]
  current?: boolean
  stamp:string
  error:string
  busy:boolean
}>()
defineEmits<{refresh:[], open:[], go:[key:string]}>()
</script>
<template>
  <section class="summit-banner" aria-labelledby="summary-title">
    <div class="rz-art" aria-hidden="true"/>
    <header>
      <h1 id="summary-title">运维总览</h1>
      <span :class="['sample-age',{fresh:current && !error,failed:error}]" :key="stamp">
        <i aria-hidden="true"/>{{ error?'重新连接中':stamp?'最近采集 '+stamp:cards[0]?.n==null?'正在加载':cards[0].n?'等待采集':'暂无主机' }}
      </span>
      <button type="button" class="rz-ib" title="刷新数据" aria-label="刷新数据" :disabled="busy" @click="$emit('refresh')"><RIcon name="refresh-cw" :size="15"/></button>
      <button type="button" class="open-detail" @click="$emit('open')"><RIcon name="chart-spline" :size="16"/>详细监控<RIcon name="arrow-up-right" :size="14"/></button>
    </header>
    <div class="headline-values">
      <button v-for="c in cards" :key="c.key" type="button" :title="c.key==='alerts'?'未恢复的告警，包含待处理和已确认':c.key==='diagnose'?'今日新建的排查会话（北京时间）':undefined" :class="[c.tone,c.key,{'has-alert':c.key==='alerts' && c.n}]" @click="$emit('go',c.key)">
        <span class="stat-caption"><RIcon v-if="currentSkin !== 'prism'" :name="symbols[c.key]" :size="16"/>{{ c.name }}</span>
        <b v-if="c.n!=null" :key="c.n">{{c.n}}</b>
        <span v-else class="summit-skeleton" aria-label="暂无数据">—</span>
      </button>
    </div>
  </section>
</template>
<style scoped>
.summit-banner{isolation:isolate;position:relative;overflow:hidden;padding:20px 28px 24px;container:summary / inline-size;background:linear-gradient(110deg,var(--bg-card) 34%,var(--surface-blue));border:1px solid var(--border);border-radius:var(--shell-radius);box-shadow:var(--rz-shadow)}
.summit-banner .rz-art{width:56%;background-position:81% 32%;mask-image:linear-gradient(90deg,transparent,rgba(0,0,0,.3) 24%,#000 53%)}
header{display:flex;align-items:center;gap:13px;flex-wrap:wrap}
.rz-grid header h1{font-size:clamp(25px,2.3cqw,30px);line-height:1.36;letter-spacing:-.03em;font-weight:660;color:var(--text)}
.sample-age{display:flex;align-items:center;gap:8px;font-size:12.5px;color:var(--text-muted);padding-left:4px}
.sample-age i{width:7px;height:7px;border-radius:100%;background:currentColor;position:relative}
.sample-age.fresh i{background:var(--rz-teal);color:var(--rz-teal)}
.sample-age.fresh i::after{position:absolute;content:'';inset:-3px;border:1px solid currentColor;border-radius:100%;opacity:.25}
.sample-age.failed{color:var(--rz-orange)}
.summit-banner .rz-ib{width:36px;height:36px;display:grid;place-items:center;border-radius:7px;color:var(--text-muted);margin-inline-start:-7px}
.summit-banner .rz-ib:hover{background:var(--accent-soft);color:var(--accent)}
.summit-banner .open-detail{display:flex;align-items:center;gap:7px;margin-left:1px;border-radius:10px;height:34px;padding:0 12px;font-size:13px;line-height:1;font-weight:560;color:var(--nav-ink);background:color-mix(in srgb,var(--bg-card) 91%,transparent);backdrop-filter:blur(12px);border:1px solid color-mix(in srgb,var(--accent) 16%,var(--bg-card));box-shadow:0 2px 8px #16346e0d}
.summit-banner .open-detail:hover{background:var(--bg-card);border-color:var(--accent-border)}
.headline-values{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));width:min(62%,800px);gap:0;margin-top:24px}
.headline-values button{display:grid;justify-items:start;align-content:center;gap:4px;padding-left:clamp(16px,2.4cqw,36px);position:relative;min-width:0}
.headline-values button:first-child{padding-left:0}
.headline-values button+button::before{content:'';height:74%;width:1px;background:var(--border);position:absolute;inset:13% auto auto 0}
.headline-values .stat-caption{display:flex;align-items:center;gap:6px;color:var(--text-secondary);font-weight:500;font-size:14px;white-space:nowrap}
.headline-values .stat-caption::after{content:"";width:5px;height:5px;transform:rotate(45deg);border:solid var(--text-faint);border-width:1px 1px 0 0;opacity:0;transition:opacity .16s,translate .16s}
.headline-values button:is(:hover,:focus-visible) .stat-caption::after{opacity:1;translate:2px 0}
.headline-values button:is(:hover,:focus-visible) .stat-caption{color:var(--accent)}
.headline-values b{font-size:clamp(28px,2.5cqw,36px);line-height:1.14;color:var(--text);font-weight:600;letter-spacing:-.02em;font-variant-numeric:tabular-nums}
.headline-values button.has-alert b{color:var(--rz-red)}
.headline-values .summit-skeleton{min-height:30px;width:48px;border-radius:6px;background:var(--bg-inset);color:var(--text-muted);display:grid;place-items:center}
@media screen{.sample-age.fresh i::after{animation:ping-in 1.05s ease-out}.headline-values b{animation:metric-in .25s ease-out}@keyframes ping-in{from{transform:scale(.5);opacity:.85}to{transform:scale(1.6);opacity:0}}@keyframes metric-in{from{opacity:.55;transform:translateY(3px)}}}
@container summary (max-width:1040px){
 .headline-values{width:70%}
 .summit-banner .rz-art{width:51%;mask-image:linear-gradient(90deg,transparent,#000 72%)}
}
@container summary (max-width:820px){
 .headline-values{width:80%}
 .summit-banner .rz-art{width:46%;mask-image:linear-gradient(90deg,transparent,rgba(0,0,0,.75))}
 .headline-values button{padding-left:16px}
}
@container summary (max-width:580px){
 .stat-caption .rz-i{display:none}
 header{gap:6px}
 .sample-age{order:3;flex:1 0 100%;padding-left:4px;font-size:12px}
 .summit-banner .rz-art{width:61%;height:70%;mask-image:radial-gradient(ellipse at 95% 20%,#000 0%,transparent 78%)}
 .summit-banner .open-detail{margin-left:auto;padding:0 8px;font-size:12px;height:36px}
 .open-detail .rz-i:last-child,.headline-values .stat-caption::after{display:none}
 .headline-values{width:100%;margin-top:18px}
 .headline-values button{padding-left:12px}
 .headline-values .stat-caption{font-size:12px}
 .headline-values b{font-size:24px}
}
@container summary (max-width:290px){
 .headline-values{grid-template-columns:repeat(2,minmax(0,1fr));row-gap:10px}
 .headline-values button:nth-child(3){padding-left:0}
 .headline-values button:nth-child(3)::before{display:none}
}
@media(max-width:760px){.summit-banner{padding:16px}}
@media(min-width:961px) and (max-height:820px){
 .summit-banner{padding:16px 24px}
 .headline-values{margin-top:12px}
}
@media(pointer:coarse){.summit-banner .rz-ib{width:44px;height:44px}}
</style>

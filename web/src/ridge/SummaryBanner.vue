<script setup lang="ts">
import RIcon from './RIcon.vue'
const symbols: Record<string, string> = { hosts:'server', online:'circle-check', alerts:'bell-ring', diagnose:'message-square-text' }
defineProps<{
  cards: {key:string;name:string;tone:string;n?:number}[]
  current?: boolean
  stamp:string
  error:string
  busy:boolean
  offline?:number
  unknown?:number
}>()
defineEmits<{refresh:[], open:[], go:[key:string]}>()
</script>
<template>
  <section class="summit-banner" aria-labelledby="summary-title">
    <div class="rz-art" aria-hidden="true"/>
    <header>
      <h1 id="summary-title">运维总览</h1>
      <span :class="['sample-age',{fresh:current && !error,failed:error || (stamp && !current)}]">
        <i aria-hidden="true"/>{{ error?'重新连接中':stamp?(current?'最近采集 ':'等待更新 · ')+stamp:cards[0]?.n==null?'正在加载':cards[0].n?'等待采集':'暂无主机' }}
      </span>
      <button type="button" class="rz-ib" title="刷新数据" aria-label="刷新数据" :disabled="busy" @click="$emit('refresh')"><RIcon name="refresh-cw" :size="15"/></button>
      <div v-if="offline || unknown" class="exceptions" role="group" aria-label="按主机状态查看">
        <button v-if="offline" type="button" class="offline-count" @click="$emit('go','offline')">离线 {{offline}}</button>
        <button v-if="unknown" type="button" @click="$emit('go','unknown')">未知 {{unknown}}</button>
      </div>
      <button type="button" class="open-detail" @click="$emit('open')"><RIcon name="chart-spline" :size="16"/>详细监控<RIcon name="arrow-up-right" :size="14"/></button>
    </header>
    <div class="headline-values">
      <button v-for="c in cards" :key="c.key" type="button" :title="c.key==='alerts'?'未恢复的告警，包含待处理和已确认':c.key==='diagnose'?'今日新建的排查会话（北京时间）':undefined" :class="[c.tone,c.key,{'has-alert':c.key==='alerts' && c.n}]" @click="$emit('go',c.key)">
        <span class="stat-icon" aria-hidden="true"><RIcon :name="symbols[c.key]" :size="19"/></span>
        <span class="stat-caption">{{ c.name }}</span>
        <b v-if="c.n!=null" :key="c.n">{{c.n}}</b>
        <span v-else class="summit-skeleton" aria-label="暂无数据">—</span>
      </button>
    </div>
  </section>
</template>
<style scoped>
.summit-banner{isolation:isolate;position:relative;overflow:hidden;padding:15px 24px 18px;container:summary / inline-size;background:linear-gradient(110deg,var(--bg-card) 34%,var(--surface-blue));border:1px solid var(--border);border-radius:var(--shell-radius);box-shadow:var(--rz-shadow)}
.summit-banner .rz-art{width:56%;background-position:81% 32%;mask-image:linear-gradient(90deg,transparent,rgba(0,0,0,.3) 24%,#000 53%)}
header{display:flex;align-items:center;gap:10px;flex-wrap:wrap}
.rz-grid header h1{font-size:25px;line-height:1.36;letter-spacing:-.02em;font-weight:660;color:var(--text)}
.exceptions{display:flex;align-items:center;gap:6px}
.exceptions button{display:inline-flex;align-items:center;gap:5px;padding:4px 9px;min-height:30px;border-radius:7px;background:var(--bg-subtle);color:var(--text-muted);font:550 12px/1.4 var(--font-sans)}
.exceptions button.offline-count{background:var(--danger-soft);color:var(--danger)}
.exceptions button:hover{box-shadow:inset 0 0 0 1px currentColor}
.sample-age{display:flex;align-items:center;gap:8px;font-size:12.5px;color:var(--text-muted);padding-left:4px}
.sample-age i{width:7px;height:7px;border-radius:100%;background:currentColor;position:relative}
.sample-age.fresh i{background:var(--rz-teal);color:var(--rz-teal)}
.sample-age.fresh i::after{position:absolute;content:'';inset:-3px;border:1px solid currentColor;border-radius:100%;opacity:.25}
.sample-age.failed{color:var(--warn-text);font-weight:550}
.summit-banner .rz-ib{width:36px;height:36px;display:grid;place-items:center;border-radius:7px;color:var(--text-muted);margin-inline-start:-7px}
.summit-banner .rz-ib:hover{background:var(--accent-soft);color:var(--accent)}
.summit-banner .open-detail{display:flex;align-items:center;gap:7px;margin-left:5px;border-radius:10px;height:36px;padding:0 12px;font-size:13px;line-height:1;font-weight:560;color:var(--accent);background:color-mix(in srgb,var(--bg-card) 95%,transparent);backdrop-filter:blur(12px);border:1px solid var(--accent-border);box-shadow:0 2px 8px #16346e0d}
.summit-banner .open-detail:hover{background:var(--bg-card);border-color:var(--accent-border)}
.headline-values{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));width:min(70%,880px);margin-top:14px}
.headline-values button{display:grid;grid-template-columns:auto minmax(0,1fr);justify-items:start;align-items:center;gap:2px 11px;padding-left:clamp(14px,2cqw,32px);position:relative;min-width:0}
.stat-icon{display:grid;place-items:center;grid-row:1/3;width:38px;height:38px;border-radius:12px;background:var(--accent-soft);color:var(--accent)}
.online .stat-icon{background:var(--success-soft);color:var(--success)}
.has-alert .stat-icon{background:var(--danger-soft);color:var(--danger)}
.diagnose .stat-icon{background:color-mix(in srgb,var(--disk-tone) 12%,var(--bg-card));color:var(--disk-tone)}
.headline-values button:first-child{padding-left:0}
.headline-values button+button::before{content:'';height:74%;width:1px;background:var(--border);position:absolute;inset:13% auto auto 0}
.headline-values .stat-caption{display:flex;align-items:center;gap:6px;color:var(--text-secondary);font-weight:500;font-size:14px;white-space:nowrap}
.headline-values .stat-caption::after{content:"";width:5px;height:5px;transform:rotate(45deg);border:solid var(--text-faint);border-width:1px 1px 0 0;opacity:0;transition:opacity .16s,translate .16s}
.headline-values button:is(:hover,:focus-visible) .stat-caption::after{opacity:1;translate:2px 0}
.headline-values button:is(:hover,:focus-visible) .stat-caption{color:var(--accent)}
.headline-values b{font-size:clamp(25px,2.5cqw,31px);line-height:1.14;color:var(--text);font-weight:640;letter-spacing:-.02em;font-variant-numeric:tabular-nums;overflow-wrap:anywhere;max-width:100%}
.headline-values button.has-alert b{color:var(--rz-red)}
.headline-values .summit-skeleton{min-height:30px;width:48px;border-radius:6px;background:var(--bg-inset);color:var(--text-muted);display:grid;place-items:center}
@container summary (max-width:1040px){
 .headline-values{width:80%}
 .summit-banner .rz-art{width:51%;mask-image:linear-gradient(90deg,transparent,#000 72%)}
}
@container summary (max-width:875px){
 .headline-values{width:80%}
 .summit-banner .rz-art{width:46%;mask-image:linear-gradient(90deg,transparent,rgba(0,0,0,.75))}
 .headline-values button{grid-template-columns:minmax(0,1fr);padding-left:14px}
 .stat-icon{display:none}
}
@container summary (max-width:630px){
 header{gap:6px}
 .sample-age{order:3;padding-left:1px;font-size:12px}
 .exceptions{order:4;gap:4px;margin-left:4px}
 .exceptions button{min-height:30px;padding-inline:7px}
 .rz-grid header h1{font-size:22px}
 .summit-banner .rz-ib{margin-left:0}
 .summit-banner .rz-art{width:61%;height:70%;mask-image:radial-gradient(ellipse at 95% 20%,#000 0%,transparent 78%)}
 .summit-banner .open-detail{margin-left:auto;padding:0 8px;font-size:12px;height:36px}
 .open-detail .rz-i:last-child,.headline-values .stat-caption::after{display:none}
 .headline-values{width:100%;margin-top:10px}
 .headline-values button{padding-left:9px}
 .headline-values .stat-caption{font-size:12px}
 .headline-values b{font-size:22px}
}
@container summary (max-width:360px){
 .headline-values{grid-template-columns:repeat(2,minmax(0,1fr));row-gap:12px}
 .headline-values button{padding-left:4px}
 .exceptions button{padding-inline:5px}
 .headline-values button+button::before{display:none}
}
@media(max-width:760px){.summit-banner{padding:12px 13px 14px}}
@media(min-width:961px) and (max-height:960px){
 .summit-banner{padding:12px 22px 14px}
 .headline-values{margin-top:10px}
}
@media(pointer:coarse){.summit-banner .rz-ib{width:44px;height:44px}}
</style>

<script setup lang="ts">
import '@/styles/pages/dashboard.css'
import {computed,ref,onBeforeUnmount,onMounted,onActivated,onDeactivated,watch,useId} from 'vue'
import {http,unwrapResult,toErrorText} from '@/api/http'
import {getHostMetrics} from '@/api/metric'
import { animateSurface } from './motion'
import RIcon from './RIcon.vue'
import {gapMs,type TrendSample as Sample} from './live'
const props=defineProps<{host?:number;total?:number;refresh:number;live?:Sample[];current?:boolean;pending?:boolean;interrupted?:boolean}>()
const time=ref(props.live===undefined?1:0),historical=ref<Sample[]>([]),err=ref(''),busy=ref(false),hover=ref(-1)
const streaming=computed(()=>time.value===0)
const data=computed(()=>streaming.value ? props.live??[] : historical.value)
const sampled=computed(()=>data.value.at(-1)?.hosts)
const partial=computed(()=>sampled.value!=null && props.total!=null && sampled.value<props.total)
const tip=computed(()=>props.interrupted?'连接中断，正在重试':props.pending?'读取采样中…':!props.live?.length?'近 5 分钟暂无采样':props.current?'近 5 分钟':'等待新采样')
let ctl:AbortController|undefined
let active=false
async function load(){
 if(!active)return
 ctl?.abort()
 if(streaming.value){busy.value=false;return}
 const ac=ctl=new AbortController()
 busy.value=true
 try{
   let list:Sample[]
   if(props.host!==undefined){
     const s=await unwrapResult(getHostMetrics(props.host,time.value,180,ac.signal))
     list=s.points.map(p=>({...p,at:p.t}))
   }else{
     const s=await unwrapResult(http.get<never,import('@/api/http').ApiResult<{points:Sample[]}>>('/monitor/trend',{params:{hours:time.value},signal:ac.signal}))
     list=s.points
   }
   if(!ac.signal.aborted){historical.value=list;err.value='';hover.value=-1}
 }catch(e){if(!ac.signal.aborted)err.value=toErrorText(e,'趋势读取失败')}
 finally{if(!ac.signal.aborted)busy.value=false}
}
watch([time,()=>props.host],()=>{historical.value=[];clearHover();err.value='';void load()})
watch(()=>props.refresh,()=>{if(!streaming.value&&!busy.value)void load()})
watch(data, (next,old)=>{
 if(hover.value<0||!streaming.value)return
 const at=old[hover.value]?.at
 hover.value=next.findIndex(p=>p.at===at)
})
function stop(){active=false;ctl?.abort()}
function start(){if(!active){active=true;void load()}}
onMounted(start);onActivated(start);onDeactivated(stop);onBeforeUnmount(stop)
const gradientId = 'usage-' + useId().replace(/[^\w-]/g, '')
const keys = ['cpu','mem','disk'] as const
type Metric = typeof keys[number]
const names = {cpu:'CPU',mem:'内存',disk:'磁盘'}
const colors = {cpu:'var(--chart-ink)',mem:'var(--rz-teal)',disk:'var(--disk-tone)'}
const visible = ref<Metric[]>([...keys])
const ranges = computed(() => props.live === undefined ? [1,6,24] : [0,1,6,24])
function toggle(k:Metric) {
 if (!visible.value.includes(k)) visible.value = [...visible.value,k]
 else if (visible.value.length===1) visible.value = [...keys]
 else visible.value = visible.value.filter(v => v!==k)
}
const available = computed(()=>data.value.some(p=>visible.value.some(k=>p[k]!=null)))
const ceiling = computed(()=>{
 let peak = 0
 for (const point of data.value) for (const k of visible.value) peak = Math.max(peak,point[k]??0)
 return Math.min(100,Math.max(20,Math.ceil(peak/20)*20))
})
const topOf = (v:number) => 100 - Math.min(100,Math.max(0,v*100/ceiling.value))
function fmt(v?:number|null){return v==null?'—':v.toFixed(1)+'%'}
const fmtTime=(t:number)=>new Date(t).toLocaleTimeString('zh-CN',{hour:'2-digit',minute:'2-digit',second:streaming.value?'2-digit':undefined,hour12:false})
function when(i:number){const s=data.value[i];return s?fmtTime(Date.parse(s.at)):''}
const times=computed(()=>data.value.map(s=>Date.parse(s.at)))
function describe(i:number) {
 const s=data.value[i]
 if (!s) return ''
 return [when(i), ...visible.value.map(k=>names[k]+' '+fmt(s[k])), s.hosts!=null?s.hosts+' 台采样':''].filter(Boolean).join('，')
}
const graph = ref<HTMLDivElement>()
const gapEnd = ref<number | null>(null)
function clearHover(){ hover.value=-1; gapEnd.value=null }
watch(times,(now,previous)=>{
 if(!active || !streaming.value || !previous?.length || now.length<3 || hover.value>=0 || activeGap.value) return
 const last=previous.at(-1)!
 const next=now.at(-1)!
 const duration=next-now[0]
 const startShift=now[0]-previous[0]
 const endShift=next-last
 if(startShift<0 || endShift<=0 || endShift>gapMs || duration<=0 || !now.includes(last))return
 const oldDuration = last-previous[0]
 if(oldDuration < 90000 || startShift>gapMs)return
 // 保留同一采样点的时间坐标，从上一帧真实位置过渡，不生成数据点。
 const shift=100*startShift/oldDuration
 animateSurface(graph.value,[
   {transform:'translateX('+shift+'%) scaleX('+(duration/oldDuration)+')'},
   {transform:'translateX(0) scaleX(1)'}
 ],420)
},{flush:'post'})
const span=computed(()=>(times.value.at(-1)??0)-(times.value[0]??0))
function x(i:number){return span.value>0 ? 100*(times.value[i]-times.value[0])/span.value : 50}
// 仅实时模式使用 30 秒阈值。历史曲线的聚合粒度不同，不按这个阈值判定。
function intervalLabel(ms:number) {
 const total=Math.round(ms/1000)
 const minutes=Math.floor(total/60), seconds=total%60
 return [(minutes && minutes+' 分'), (seconds && seconds+' 秒')].filter(Boolean).join(' ')
}
const gaps=computed(()=>{
 const intervals:{end:number;left:number;right:number;duration:string;range:string}[]=[]
 if(!streaming.value || span.value<=0)return intervals
 const t=times.value
 for(let i=1;i<t.length;i++){
  const diff=t[i]-t[i-1]
  if(diff>gapMs) intervals.push({
   end:t[i],left:x(i-1),right:x(i),duration:intervalLabel(diff),range:when(i-1)+' – '+when(i),
  })
 }
 return intervals
})
const activeGap=computed(()=>gaps.value.find(g=>g.end===gapEnd.value))
const gapDescription=computed(()=>gaps.value.map(g=>g.range+' 之间无采样，间隔 '+g.duration).join('。') || undefined)
const ticks=computed(()=>{
 const count=data.value.length
 const n=count <= 3 ? count : count <= 5 ? 5 : 7
 return Array.from({length:n},(_,i)=>{
  const fraction=n === 1 ? 0.5 : i/(n-1)
  return {left:fraction*100,label:fmtTime(times.value[0]+span.value*fraction)}
 })
})
const series=computed(()=>keys.filter(k=>visible.value.includes(k)).map(k=>{
 const paths:{points:string;area:string;single:boolean;left:number;top:number}[]=[]
 let segment:string[]=[]
 let a=0,b=0,top=0
 function end(){
  if(segment.length)paths.push({points:segment.join(' '),area:[a+',100',...segment,b+',100'].join(' '),single:segment.length===1,left:a,top})
  segment=[]
 }
 data.value.forEach((p,i)=>{
  if(streaming.value && i && times.value[i]-times.value[i-1]>gapMs)end()
  const v=p[k]; if(v==null){end();return}
  if(!segment.length)a=x(i)
  top=topOf(v);b=x(i)
  segment.push(b+','+top)
 })
 end()
 const latest=data.value.at(-1)?.[k]
 return {latest:latest==null?null:topOf(latest),key:k,name:names[k],color:colors[k],paths}
}))
function point(e:PointerEvent){
 const rect=(e.currentTarget as HTMLElement).getBoundingClientRect()
 if(!rect.width)return
 const pos=(e.clientX-rect.left)*100/rect.width
 // 靠近断点时仍能查看真实端点；中间不能吸附出一个不存在的读数。
 const tolerance=400/rect.width
 const gap=gaps.value.find(g=>pos>g.left+tolerance && pos<g.right-tolerance)
 gapEnd.value=gap?.end ?? null
 if(gap){hover.value=-1;return}
 hover.value=times.value.reduce((best,_,i)=>Math.abs(x(i)-pos)<Math.abs(x(best)-pos)?i:best,0)
}
function key(e:KeyboardEvent){
 if(e.key==='Escape'){clearHover();return}
 if(!['ArrowLeft','ArrowRight','Home','End'].includes(e.key))return
 e.preventDefault()
 gapEnd.value=null
 const end=data.value.length-1
 hover.value=e.key==='Home'?0:e.key==='End'?end:Math.min(end,Math.max(0,(hover.value<0?end:hover.value)+(e.key==='ArrowLeft'?-1:1)))
}
</script>
<template>
 <section class="rz-card rz-trend" :class="{streaming}">
  <header>
    <h2>资源使用趋势 <span v-if="!host && streaming && current && sampled!=null" class="sample-coverage" :class="{partial}"
      title="按最近 30 秒内每台主机的最新采样统计，各项均值仅计算有读数的主机">{{sampled}} / {{total ?? '—'}} 台采样</span></h2>
    <div class="rz-seg glide" role="group" aria-label="时间范围" :style="{'--columns':ranges.length,'--chosen':ranges.indexOf(time)}">
      <button v-for="h in ranges" :key="h" :aria-pressed="time===h" @click="time=h">{{h?h+' 小时':'实时'}}</button>
    </div>
  </header>
  <div class="rz-leg" role="group" aria-label="显示指标">
    <button type="button" v-for="metric in keys" :key="metric" :style="{'--line':colors[metric]}"
      :aria-pressed="visible.includes(metric)" @click="toggle(metric)"
      :title="visible.includes(metric)?(visible.length===1?'显示所有指标':'隐藏'+names[metric]):'显示'+names[metric]">
      <i :class="metric"/><span v-if="!host">平均</span>{{names[metric]}}<strong>{{fmt(data.at(-1)?.[metric])}}</strong>
    </button>
    <small v-if="streaming && available" class="trend-state" :class="{fresh:current}" title="每 2 秒检查一次新采样，曲线按主机实际采集时间更新">{{tip}}</small>
  </div>
  <div v-if="(pending && streaming || busy) && !data.length" class="trend-skeleton" role="status" aria-label="读取采样中"><i/><i/><i/><i/></div>
  <div v-else-if="err||!available" class="rz-empty"><RIcon :name="err?'circle-alert':'activity'" :size="27"/>{{err||(streaming?(pending||interrupted?tip:'近 5 分钟暂无可用采样'):busy?'读取采样中…':'所选时段暂无采样')}}<button class="rz-link" v-if="err" @click="load">重新加载</button></div>
  <div v-else class="rz-plot" tabindex="0" role="slider" aria-label="采样时间，左右键切换" aria-valuemin="0" :aria-valuemax="data.length-1" :aria-valuenow="hover>=0?hover:data.length-1" :aria-description="gapDescription" :aria-valuetext="activeGap ? activeGap.range+' 之间无采样' : describe(hover>=0?hover:data.length-1)" @pointermove="point" @pointerdown="point" @pointerleave="clearHover" @keydown="key" @blur="clearHover">
  <span v-for="v in [0,25,50,75,100]" :key="v" class="rz-line" :style="{bottom:v+'%'}"><i>{{ceiling*v/100}}%</i></span>
  <div class="rz-ticks"><span v-for="v in ticks" :key="v.left" :style="{left:v.left+'%'}">{{v.label}}</span></div>
  <div class="plot-window"><div class="plot-track" ref="graph">
   <div v-for="gap in gaps" :key="gap.end" class="sample-gap" aria-hidden="true"
     :class="{inspecting:gap.end===gapEnd}" :style="{left:gap.left+'%',width:(gap.right-gap.left)+'%'}">
     <span>暂无采样<small>间隔 {{gap.duration}}</small></span>
   </div>
   <svg viewBox="0 0 100 100" preserveAspectRatio="none">
   <g v-for="s in series" :key="s.key">
    <defs><linearGradient :id="gradientId+s.key" x1="0" y1="0" x2="0" y2="1"><stop offset="0" :stop-color="s.color" :stop-opacity="s.key==='cpu'||series.length===1 ? .22 : .09"/><stop offset="1" :stop-color="s.color" stop-opacity=".015"/></linearGradient></defs>
    <template v-for="path in s.paths" :key="path.left">
     <polygon :points="path.area" :fill="'url(#'+gradientId+s.key+')'"/>
     <polyline :points="path.points" :stroke="s.color" :stroke-dasharray="s.key==='mem'?'7 4':s.key==='disk'?'2 4':undefined" stroke-width="2.2" stroke-linejoin="round" stroke-linecap="round" fill="none" vector-effect="non-scaling-stroke"/>
    </template>
   </g>
  </svg></div></div>
  <div v-if="activeGap" class="gap-detail" aria-hidden="true"
    :style="{'--center':(activeGap.left+activeGap.right)/2+'%'}">
    <strong>暂无采样 · 间隔 {{activeGap.duration}}</strong>
    <span>{{activeGap.range}}</span>
  </div>
  <template v-for="s in series" :key="s.key"><i v-for="p in s.paths.filter(p=>p.single)" :key="p.left" class="rz-point" :style="{left:p.left+'%',top:p.top+'%',background:s.color}"/></template>
  <template v-if="streaming && current">
   <template v-for="s in series" :key="s.key">
    <i v-if="s.latest!=null" class="rz-point live-point" :style="{left:x(data.length-1)+'%',top:s.latest+'%',color:s.color,background:s.color}"><i :key="data.at(-1)?.at"/></i>
   </template>
  </template>
  <div v-if="hover>=0&&data[hover]" class="rz-cursor" :style="{left:x(hover)+'%'}">
    <template v-for="s in series" :key="s.key">
     <i v-if="data[hover][s.key]!=null" class="cross-dot" :style="{top:topOf(data[hover][s.key]!)+'%',background:s.color}"/>
    </template>
    <div :class="{flip:x(hover)>50}"><b>{{when(hover)}}</b><span v-for="s in series" :key="s.key"><i :style="{background:s.color}"/>{{s.name}}<b>{{fmt(data[hover][s.key])}}</b></span><small v-if="!host">{{data[hover].hosts}} 台有采样</small></div>
  </div>
  </div>
 </section>
</template>

<style scoped>
.sample-coverage{display:inline-flex;align-items:center;gap:6px;color:var(--text-muted);font-size:12px;font-weight:450;vertical-align:middle;margin-left:6px;white-space:nowrap}
.sample-coverage::before{content:'';width:6px;height:6px;border-radius:50%;background:var(--rz-teal)}
.sample-coverage.partial{color:var(--warn-text);font-weight:550}
.sample-coverage.partial::before{background:currentColor}
.rz-trend .rz-leg button[aria-pressed=true] i.mem{background:linear-gradient(to right,var(--line) 40%,transparent 40% 60%,var(--line) 60%)}
.rz-trend .rz-leg button[aria-pressed=true] i.disk{background:radial-gradient(circle,var(--line) 1.4px,transparent 1.6px) center/4px 4px}
.plot-track { position:relative; width:100%; height:100%; transform-origin:0 50% }
.sample-gap {
  position:absolute; inset-block:0; box-sizing:border-box; container-type:inline-size;
  display:grid; place-items:center; color:var(--text-muted);
  border-inline:1px dashed var(--border-strong);
  background:repeating-linear-gradient(-45deg, transparent 0 6px, color-mix(in srgb,var(--text-muted) 6%,transparent) 6px 7px);
}
.sample-gap span {
  display:grid; justify-items:center; gap:2px; border-radius:7px; padding:4px 8px;
  font:550 12px/1.45 var(--font-sans); white-space:nowrap; background:var(--bg-card);
}
.sample-gap small { font-weight:400; font-size:11px }
.sample-gap.inspecting span { visibility:hidden }
@container (max-width:112px) { .sample-gap small { display:none } }
@container (max-width:70px) { .sample-gap span { display:none } }
.gap-detail {
  position:absolute; top:50%; left:clamp(min(50%,88px), var(--center), max(50%,100% - 88px));
  transform:translate(-50%,-50%); display:grid; gap:4px; z-index:2; text-align:center;
  box-sizing:border-box; width:max-content; max-width:100%; padding:9px 12px;
  border:1px solid var(--border);border-radius:10px;background:var(--bg-card);box-shadow:var(--ui-lift);
  font:12px/1.45 var(--font-sans); color:var(--text-muted);font-variant-numeric:tabular-nums;
}
.gap-detail strong { color:var(--text); font-weight:600 }
</style>

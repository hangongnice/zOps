<script setup lang="ts">
import '@/styles/pages/dashboard.css'
import '@/styles/pages/fleet.css'
import HostSetupLink from '@/components/HostSetupLink.vue'
import EmptyState from '@/components/EmptyState.vue'
import {ref,shallowRef,computed,watch} from 'vue'
import { positiveInt, useListQuery } from '@/composables/useListQuery'
import {useRouter} from 'vue-router'
import type {HostSummary,LiveSample} from '@/api/monitor'
import {spark} from './live'
import type {HostGroup} from '@/api/hostGroup'
import type {Host} from '@/api/host'
import {useAuthStore} from '@/stores/auth'
import {workspaceKey} from '@/utils/workspace'
import {cycle,compareHosts,type Column,type SortRule} from './ordering'
import RIcon from './RIcon.vue'
const props=defineProps<{rows:HostSummary[];history?:Map<number,LiveSample[]>;groups?:HostGroup[];assets?:Host[];ownership?:(id:number)=>string;short?:boolean;canUse?:(id:number)=>boolean;canEdit?:(id:number)=>boolean}>()
const emit=defineEmits<{edit:[id:number],create:[],fingerprint:[id:number]}>()
const router=useRouter(),auth=useAuthStore()
const key=workspaceKey('ridge.favorites.'+auth.username)
const fav=ref<number[]>([])
const favorites=computed(()=>new Set(fav.value))
try{const x=JSON.parse(localStorage.getItem(key)||'[]');if(Array.isArray(x))fav.value=x.filter(Number.isInteger)}catch{}
const star=(id:number)=>{
 fav.value=favorites.value.has(id)?fav.value.filter(i=>i!==id):fav.value.concat(id)
 try{localStorage.setItem(key,JSON.stringify(fav.value))}catch{}
}
const categories=[['all','主机总数','server'],['online','在线主机','circle-check'],['alarm','有告警','bell-ring'],['offline','离线主机','cloud-off'],['unknown','状态未知','circle-question-mark']]
const query=ref(''),filter=ref('all'),group=ref<number|null>(null),onlyStar=ref(false),page=ref(1)
const sort=shallowRef<SortRule[]>([])
const keys=['cpu','mem','disk'] as const
function order(k:Column){sort.value=cycle(sort.value,k)}
function rank(k:Column){return sort.value.findIndex(r=>r.column===k)+1}
const symbol=(k:Column)=>!rank(k)?'arrow-up-down':sort.value[rank(k)-1].asc?'arrow-up':'arrow-down'
function announce(k:Column){
 const title={name:'主机名称',cpu:'CPU 使用率',mem:'内存使用率',disk:'磁盘使用率'}[k]
 return !rank(k)?title+'，点击排序':title+'，第 '+rank(k)+' 排序，'+(sort.value[rank(k)-1].asc?'升序':'降序')
}
const members=computed(()=>new Set(props.groups?.find(g=>g.id===group.value)?.hostIds||[]))
const pending=computed(()=>new Set(props.assets?.filter(h=>!h.hostKeyFp).map(h=>h.id)))
const assetInfo = computed(() => new Map(props.assets?.map(host => [host.id,host])))
const hasFilters = computed(() => !!query.value.trim() || group.value !== null || filter.value !== 'all' || onlyStar.value)
const shortLabels: Record<string,string> = {all:'全部',online:'在线',alarm:'告警',offline:'离线',unknown:'未知'}
function clearFilters() {
  filter.value='all'
  query.value=''
  group.value=null
  onlyStar.value=false
}
function searchMatch(h:HostSummary, term:string) {
  if (!term) return true
  const asset = assetInfo.value.get(h.hostId)
  return [h.name,h.address,asset?.owner,asset?.env,asset?.tags].join(' ').toLowerCase().includes(term)
}
const context=computed(()=>group.value==null && !onlyStar.value ? props.rows :
  props.rows.filter(h=>(group.value==null||members.value.has(h.hostId))&&(!onlyStar.value||favorites.value.has(h.hostId))))
function statusOf(h:HostSummary){return pending.value.has(h.hostId)?'unknown':h.status}
const counts=computed(()=>{
  const totals:Record<string,number>={all:context.value.length,online:0,offline:0,unknown:0,alarm:0}
  for(const h of context.value){
    const state=statusOf(h)
    if(state==='online'||state==='offline'||state==='unknown') totals[state]++
    if(h.openAlerts>0) totals.alarm++
  }
  return totals
})
const list=computed(()=>{
 const s=query.value.trim().toLowerCase()
 const state=filter.value
 const order=sort.value
 const rows=state==='all'&&!s ? context.value : context.value.filter(h=>
   (state==='all'||(state==='alarm'?h.openAlerts>0:statusOf(h)===state))&&searchMatch(h,s))
 return order.length ? rows.slice().sort((a,b)=>compareHosts(a,b,order)) : rows
})
const size=8
const pages=computed(()=>Math.max(1,Math.ceil(list.value.length/size)))
const section=computed(()=>props.short?list.value:list.value.slice((page.value-1)*size,page.value*size))
const paths=computed(()=>new Map(section.value.map(h=>[h.hostId,keys.map(k=>spark(props.history?.get(h.hostId)??[],k))])))
watch([pages, () => props.rows.length], ([n,count]) => { if (count) page.value=Math.min(n,page.value) })
const table=ref<HTMLElement>()
watch([filter,sort],()=>{if(props.short && table.value) table.value.scrollTop=0})
watch([query,filter,group,onlyStar,sort],()=>page.value=1,{flush:'sync'})
if (!props.short) useListQuery(router, () => ({
  q: query.value || undefined,
  state: filter.value === 'all' ? undefined : filter.value,
  group: group.value ? String(group.value) : undefined,
  starred: onlyStar.value ? '1' : undefined,
  page: page.value > 1 ? String(page.value) : undefined,
  sort: sort.value.map(rule => (rule.asc ? '' : '-') + rule.column).join(',') || undefined,
}), values => {
  query.value = values.q ?? ''
  filter.value = categories.some(([key]) => key === values.state) ? values.state! : 'all'
  group.value = positiveInt(values.group, 0) || null
  onlyStar.value = values.starred === '1'
  const rules: SortRule[] = []
  for (const token of values.sort?.split(',') ?? []) {
    const column = token.replace(/^-/, '')
    if ((column === 'cpu' || column === 'disk' || column === 'mem' || column === 'name') &&
        !rules.some(rule => rule.column === column)) rules.push({ column, asc: !token.startsWith('-') })
  }
  sort.value = rules
  page.value = props.rows.length ? Math.min(pages.value, positiveInt(values.page)) : positiveInt(values.page)
})
const statusName=(s:string)=>s==='unknown'?'未知':categories.find(x=>x[0]===s)?.[1].replace('主机','')||'未知'
function splitAddress(value:string){
 const split=value.lastIndexOf(':')
 return split>0 && /^\d+$/.test(value.slice(split+1))
   ? [value.slice(0,split),value.slice(split)] : [value,'']
}
function detail(id:number){void router.push({name:'host-detail',params:{id}})}
const clock = new Intl.DateTimeFormat('zh-CN', {hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false})
function when(s:string|null){
  const at = s ? Date.parse(s) : NaN
  return Number.isFinite(at) ? clock.format(at) : '—'
}
</script>
<template>
 <section class="rz-card rz-fleet" :class="{short,'host-board':!short,'with-owners':!short && !!ownership}" :aria-label="short ? undefined : '主机列表'">
  <header>
   <slot v-if="short"><h2>主机列表 <small>{{list.length}} 台</small></h2></slot>
   <div v-else class="fleet-filters" role="group" aria-label="监控状态">
    <button v-for="[k,t,i] in categories" :key="k" :aria-pressed="filter===k" :title="k==='alarm'?'有告警的主机数':t" :class="k"
      @click="filter=filter===k?'all':k">
      <RIcon :name="i" :size="16"/><span>{{shortLabels[k]}}</span><strong>{{counts[k]}}</strong>
    </button>
   </div>
   <div class="rz-actions">
    <template v-if="!short">
    <label class="rz-field" data-guide="搜索主机列表"><RIcon name="search" :size="16"/><input v-model="query" type="search" placeholder="搜索主机" title="可搜索名称、地址、负责人、环境或标签" aria-label="搜索主机列表"></label>
    <select v-model="group" aria-label="选择资源组"><option :value="null">全部分组</option><option v-for="g in groups" :key="g.id" :value="g.id">{{g.name}}</option><option v-if="group!==null && !groups?.some(g=>g.id===group)" :value="group">原分组不可用</option></select>
    <button class="rz-btn favorites-only" title="仅显示收藏的主机" aria-label="仅看收藏" :aria-pressed="onlyStar" @click="onlyStar=!onlyStar"><RIcon name="star" :size="16"/><span>收藏</span></button>
    </template>
    <button v-else-if="sort.length" class="rz-link" @click="sort=[]">恢复默认排序</button>
    <select v-if="short" v-model="filter" aria-label="筛选主机状态"><option v-for="[k,n] in categories" :key="k" :value="k">{{k==='all'?'全部状态':n}}</option></select>
    <RouterLink v-if="short" class="rz-link" :to="{name:'hosts'}">查看全部<RIcon name="arrow-up-right" :size="14"/></RouterLink>
   </div>
  </header>
  <div v-if="!short && hasFilters && rows.length" class="fleet-match">
    <span role="status">匹配 <b>{{list.length}}</b> 台，共 {{rows.length}} 台</span>
    <button v-if="list.length" type="button" @click="clearFilters"><RIcon name="x" :size="14"/>清除筛选</button>
  </div>
  <div class="rz-sort-note" v-if="!short && sort.length"><span>{{sort.map(r=>({name:'主机名称',cpu:'CPU',mem:'内存',disk:'磁盘'}[r.column])+(r.asc?' ↑':' ↓')).join('　›　')}}</span><button @click="sort=[]">恢复默认排序</button></div>
  <div ref="table" class="fleet-table" :role="short?'region':undefined" :aria-label="short?'主机监控列表':undefined">
  <div class="heading" :class="short?'rz-hrow':'fleet-row'">
   <button @click="order('name')" :class="{sorted:rank('name')}" :title="announce('name')" :aria-label="announce('name')">主机名称 <RIcon :name="symbol('name')" :size="12"/><sup v-if="rank('name')&&sort.length>1">{{rank('name')}}</sup></button>
   <span v-if="!short && ownership" class="owner-col">归属 / 负责人</span>
   <span>状态</span>
   <button v-for="(k,i) in keys" :key="k" @click="order(k)" :class="{sorted:rank(k)}" :aria-label="announce(k)" :title="announce(k)">{{['CPU','内存','磁盘'][i]}}<span>使用率</span><RIcon :name="symbol(k)" :size="12"/><sup v-if="rank(k)&&sort.length>1">{{rank(k)}}</sup></button><span>最近采集</span><span>{{short?'':'快捷操作'}}</span>
  </div>
  <div v-for="h in section" :key="h.hostId" class="record" :class="short?'rz-hrow':'fleet-row'" @click="detail(h.hostId)">
   <button class="rz-host" :title="h.name+' '+h.address" @click.stop="detail(h.hostId)">
    <RIcon name="server"/>
    <span><template v-if="short">{{h.name}}</template><span v-else class="host-name">{{h.name}}</span>
      <small class="fleet-endpoint" :aria-label="h.address"><span>{{splitAddress(h.address)[0]}}</span><span>{{splitAddress(h.address)[1]}}</span></small>
      <small v-if="ownership" class="fleet-owner" :title="ownership(h.hostId)">{{ ownership(h.hostId) }}</small>
    </span>
   </button>
   <span v-if="!short && ownership" class="owner-col" :title="ownership(h.hostId)">{{ownership(h.hostId)}}</span>
   <span class="host-health" :title="pending.has(h.hostId)?undefined:statusName(h.status)+(h.stale?' · 数据过期或探测状态未知':'')">
    <template v-if="pending.has(h.hostId)">
     <button v-if="canEdit?.(h.hostId)" type="button" class="rz-state unknown" title="获取并确认 SSH 指纹" :aria-label="h.name+' 待确认指纹'" @click.stop="emit('fingerprint', h.hostId)">待确认指纹</button>
     <span v-else class="rz-state unknown">待确认指纹</span>
    </template>
    <span v-else class="rz-state" :class="h.status">{{statusName(h.status)}}</span>
    <span v-if="h.openAlerts" class="host-warning">告警 {{h.openAlerts}}</span>
   </span>
   <span class="rz-bar" v-for="(k,i) in keys" :key="k" :data-label="['CPU','内存','磁盘'][i]" :class="[k,{hot:(h[k]??0)>=85}]">
    <i v-if="h[k]!=null"><b :style="{width:'100%',transformOrigin:'left',transform:'scaleX('+Math.min(100,Math.max(0,h[k]!))/100+')'}"/></i>
    <span :key="h[k]??'missing'" class="metric-number" :class="{'live-value':short}">{{h[k]==null?'—':h[k]!.toFixed(1)+'%'}}</span>
    <svg v-if="short && h[k]!=null && paths.get(h.hostId)?.[i]" class="fleet-spark" viewBox="0 0 68 26" preserveAspectRatio="none" aria-hidden="true">
     <path :d="paths.get(h.hostId)?.[i]" fill="none" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round" stroke-width="1.65" vector-effect="non-scaling-stroke"/>
    </svg>
   </span>
   <time :datetime="h.collectedAt||undefined" :title="h.collectedAt||'尚无采集记录'">{{when(h.collectedAt)}}<small v-if="h.stale && h.collectedAt" class="stale-label">数据过期</small></time>
   <div class="rz-actions fleet-actions" @click.stop>
    <template v-if="!short">
     <button v-if="canEdit?.(h.hostId)" type="button" class="edit-host" :aria-label="'编辑主机 '+h.name" title="编辑主机名称与连接信息" @click="emit('edit',h.hostId)">
      <RIcon name="square-pen" :size="15"/><span>编辑</span>
     </button>
     <button class="rz-ib" :title="favorites.has(h.hostId)?'取消收藏':'收藏主机'" :aria-label="'收藏主机 '+h.name" :aria-pressed="favorites.has(h.hostId)" @click="star(h.hostId)"><RIcon name="star" :size="16"/></button>
     <RouterLink v-if="canUse?.(h.hostId)" class="rz-ib" title="终端" :aria-label="h.name+' 终端'" :to="{name:'terminal',query:{host:h.hostId}}"><RIcon name="square-terminal" :size="16"/></RouterLink>
     <RouterLink v-if="canUse?.(h.hostId)" class="rz-ib" title="文件管理" :aria-label="h.name+' 文件管理'" :to="{name:'host-exec',query:{id:h.hostId}}"><RIcon name="folder-open" :size="16"/></RouterLink>
    </template>
    <button class="rz-link" @click="detail(h.hostId)" title="主机详情" :aria-label="h.name+' 主机详情'"><span v-if="short">详情</span><RIcon name="chevron-right" :size="15"/></button>
   </div>
  </div>
  </div>
  <EmptyState v-if="!short && !rows.length && assets?.length" title="尚无监控数据" sub="可刷新列表或切换到资产管理查看主机。"/>
  <EmptyState v-else-if="!rows.length" title="暂无可管理的主机" sub="添加 Linux 主机后，可查看连接状态和资源使用情况。" :compact="short">
    <HostSetupLink v-if="short"/>
    <button v-else type="button" class="sk-btn sk-btn-primary" data-guide-action="add" @click="emit('create')"><RIcon name="plus" :size="16"/>添加主机</button>
  </EmptyState>
  <EmptyState v-else-if="!section.length" title="没有符合条件的主机" icon="search" :compact="short">
    <button class="sk-btn" @click="clearFilters">清除筛选</button>
  </EmptyState>
  <footer v-if="!short&&list.length">
    <span>第 {{ (page-1)*size+1 }}–{{ (page-1)*size+section.length }} 台，共 {{list.length}} 台</span>
    <button class="rz-ib" :disabled="page<=1" @click="page--" aria-label="上一页"><RIcon name="chevron-left" :size="16"/></button>
    <label class="fleet-page">{{page}} / {{pages}} <RIcon name="chevron-down" :size="14"/>
      <select aria-label="跳转到页码" v-model.number="page"><option v-for="n in pages" :key="n" :value="n">第 {{n}} 页</option></select>
    </label>
    <button class="rz-ib" :disabled="page>=pages" @click="page++" aria-label="下一页"><RIcon name="chevron-right" :size="16"/></button>
  </footer>
 </section>
</template>

<style scoped>
.fleet-owner{display:block;line-height:17px;font-size:11px;color:var(--text-muted);overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
.host-board {
  container: fleet / inline-size;
  background:var(--bg-card);
  color:var(--text);
  font-variant-numeric:tabular-nums;
  --fleet-pad:20px;
}
.host-board > header,.fleet-filters,.fleet-filters button,.fleet-match,
.fleet-match button,.fleet-row.heading button,.host-board footer,.fleet-page {
  display:flex;
  align-items:center;
}
.host-board.rz-card > header {
  justify-content:space-between;
  gap:12px;
  padding:0 var(--fleet-pad);
  min-height:66px;
}
.fleet-filters { align-self:stretch;align-items:stretch;gap:clamp(14px,1.9cqi,28px); }
.fleet-filters button {
  position:relative;gap:6px;min-height:44px;white-space:nowrap;
  font-size:14px;color:var(--text-muted);font-weight:550;
}
.fleet-filters button[aria-pressed=true] { color:var(--accent); }
.fleet-filters button[aria-pressed=true]::after {
  content:"";position:absolute;inset:auto 0 0;height:3px;
  background:var(--accent);border-radius:3px 3px 0 0;
}
.fleet-filters strong {
  padding:1px 6px;border-radius:6px;
  font:600 12px/1.6 var(--font-sans);
  color:var(--text-muted);background:var(--bg-subtle);
}
.fleet-filters [aria-pressed=true] strong {color:var(--bg-card);background:var(--accent)}
.fleet-filters .online .rz-i {color:var(--success)}
.fleet-filters .alarm .rz-i {color:var(--warn-text,var(--rz-orange))}
.fleet-filters .offline .rz-i {color:var(--danger)}
.host-board header .rz-actions {display:flex;gap:8px;min-width:0}
.host-board.rz-card header .rz-actions > * {min-width:0;height:36px;border-radius:9px;font-size:13px}
.host-board header .rz-actions select {width:122px;text-overflow:ellipsis}
.host-board header .rz-field {width:clamp(183px,20cqi,283px);background:var(--bg-input);color:var(--text-muted)}
.host-board header .rz-field input {width:100%;min-width:0;max-width:none;line-height:1.5}
.host-board .rz-sort-note {display:flex; flex-wrap:wrap; gap:4px 16px; align-items:center; padding:3px var(--fleet-pad); font-size:13px}
.host-board .rz-sort-note span {min-width:0;white-space:normal;overflow-wrap:anywhere}
.host-board button:focus-visible,.host-board a:focus-visible,.host-board select:focus-visible {outline:2px solid var(--accent);outline-offset:-2px}
.host-board input::placeholder {color:var(--text-faint);opacity:1}
.host-board .rz-field:focus-within,.fleet-page:focus-within {outline:2px solid var(--accent);outline-offset:1px}
.host-board button[aria-pressed=true] .rz-i:has(use[href="#i-star"]) {fill:currentColor}
.fleet-match {justify-content:space-between;gap:10px;padding:0 var(--fleet-pad);min-height:40px;color:var(--text);font-size:13px;background:var(--accent-soft)}
.fleet-match button,.host-board .rz-sort-note button {color:var(--accent);gap:4px;min-height:36px}
.fleet-row {
  display:grid;
  grid-template-columns:minmax(206px,1.9fr) minmax(92px,.8fr) repeat(3,minmax(86px,1fr)) minmax(82px,.8fr) 176px;
  gap:14px;align-items:center;padding:0 var(--fleet-pad);
  border-top:1px solid var(--border-faint);
  font-size:13px;
}
.fleet-row > * {min-width:0}
.fleet-row.heading {min-height:42px;border-color:var(--border);color:var(--text-muted);background:var(--bg-subtle);font-weight:550}
.fleet-row.heading button {gap:4px;min-height:36px;white-space:nowrap}
.fleet-row.heading .sorted,.host-board .fleet-actions .edit-host {color:var(--accent)}
.fleet-row.heading > span:last-child {text-align:right;padding-right:7px}
.fleet-row.record {min-height:72px;cursor:pointer;transition:background-color 150ms ease-out}
.fleet-row .rz-host {gap:11px;padding-block:7px;max-width:100%}
.fleet-row .rz-host>.rz-i {display:block;flex:none;width:34px;height:34px;padding:7px;border-radius:10px;color:var(--accent);background:var(--accent-soft);border:0}
.fleet-row .rz-host > span {display:flex; flex-wrap:wrap; align-items:baseline; column-gap:9px;min-width:0;flex:1}
.fleet-row .host-name {width:100%;line-height:1.5;font-weight:600;font-size:14px}
.fleet-row .fleet-endpoint {display:flex;min-width:0;max-width:100%;align-items:baseline;font:12px/1.4 var(--font-mono)}
.fleet-row .fleet-endpoint span:last-child {flex:none}
.fleet-row .fleet-owner {margin-top:2px;font:12px/1.4 var(--font-sans);max-width:100%;color:var(--text-muted)}
.fleet-row .owner-col {display:none}
@container fleet (min-width:1040px) {
  .with-owners .fleet-row {
    grid-template-columns:minmax(170px,1.7fr) minmax(118px,1.1fr) 92px repeat(3,minmax(90px,1fr)) 83px 175px;
    gap:12px;
  }
  .with-owners .fleet-row .owner-col {display:block;color:var(--text-muted);overflow-wrap:anywhere}
  .with-owners .fleet-row .fleet-owner {display:none}
}
.fleet-row .host-health {display:flex;align-items:flex-start;flex-direction:column;gap:4px}
.fleet-row .host-health .rz-state {font-weight:550;font-size:12.5px;line-height:1.4;padding:3px 8px}
.fleet-row .host-health .rz-state.online {color:var(--success);background:var(--success-soft)}
.fleet-row .host-health .rz-state.offline {color:var(--danger);background:var(--danger-soft)}
.fleet-row .host-health .rz-state.unknown {color:var(--text-muted);background:var(--bg-inset)}
.fleet-row .host-health button.rz-state {text-decoration:underline;text-underline-offset:3px;min-height:32px}
.fleet-row .host-warning,.fleet-row time small {font:550 12px/1.45 var(--font-sans);color:var(--warn-text,var(--rz-orange));overflow-wrap:anywhere}
.fleet-row .host-warning {padding-left:6px}
.fleet-row .rz-bar {
  display:grid;grid-template-columns:minmax(18px,1fr) 52px;align-items:center;gap:6px;
  --meter:var(--rz-blue);
}
.fleet-row .rz-bar.mem {--meter:var(--rz-teal)}
.fleet-row .rz-bar.disk {--meter:var(--disk-tone)}
.fleet-row .rz-bar.hot {--meter:var(--rz-orange);color:var(--warn-text,var(--rz-orange));font-weight:650}
.fleet-row .rz-bar > i {display:block;width:100%;max-width:none;height:6px}
.fleet-row .rz-bar b {background:var(--meter)}
.fleet-row .metric-number {text-align:right;grid-column:2;font-variant-numeric:tabular-nums}
.fleet-row .metric-number:only-child {grid-column:1/-1;text-align:center;color:var(--text-muted)}
.fleet-row time {display:flex;flex-direction:column;gap:2px;font:12px/1.5 var(--font-mono);color:var(--text-muted)}
.fleet-row .fleet-actions {justify-content:flex-end;gap:1px;flex-wrap:nowrap}
.host-board .fleet-row .fleet-actions :is(.edit-host,.rz-ib,.rz-link) {
  display:inline-flex;justify-content:center;align-items:center;
  min-width:31px;min-height:34px;gap:4px;white-space:nowrap;
}
.host-board .fleet-row .fleet-actions .edit-host {padding-inline:6px}
.host-board footer {padding:8px var(--fleet-pad);gap:10px;min-height:55px;font-size:13px}
.host-board footer button:disabled {opacity:.45;cursor:default}
.fleet-page {position:relative;gap:5px;min-height:36px;border-radius:6px}
.fleet-page select {position:absolute;inset:0;width:100%;height:100%;opacity:0;cursor:pointer}
@media (hover:hover) {
  .fleet-row.record:hover {background:color-mix(in srgb,var(--accent-soft) 42%,transparent)}
  .fleet-filters button:hover,.fleet-row.heading button:hover,.fleet-row.record:hover .host-name {color:var(--accent)}
}
@container fleet (max-width:970px) {
  .host-board.rz-card > header {display:flex;flex-direction:column;align-items:stretch;gap:0;padding:13px 15px 0}
  .fleet-filters {justify-content:space-between;order:2;gap:6px}
  .fleet-filters button {min-height:49px}
  .host-board header .rz-actions {width:100%}
  .host-board header .rz-field {flex:1}
  .fleet-row {grid-template-columns:minmax(175px,1.6fr) 90px repeat(3,minmax(68px,1fr)) 69px 161px;gap:8px;padding-inline:14px}
  .fleet-row .rz-host>.rz-i,.fleet-row.heading button span {display:none}
  .host-board .fleet-row .fleet-actions .edit-host {padding:0 1px}
}
@container fleet (max-width:823px) {
  .fleet-row.heading {display:flex;justify-content:space-between;gap:4px;min-height:40px;font-size:12.5px}
  .fleet-row.heading > span {display:none}
  .fleet-row.record {
    grid-template-columns:repeat(6,minmax(0,1fr));
    grid-template-areas:"name name name name state state" "cpu cpu mem mem disk disk" "time time actions actions actions actions";
    row-gap:9px;column-gap:15px;padding:13px 16px 6px;
  }
  .fleet-row .rz-host {grid-area:name;padding:0;gap:9px}
  .fleet-row .rz-host>.rz-i {display:block}
  .fleet-row .host-health {grid-area:state;align-items:flex-end}
  .fleet-row .rz-bar.cpu {grid-area:cpu}
  .fleet-row .rz-bar.mem {grid-area:mem}
  .fleet-row .rz-bar.disk {grid-area:disk}
  .fleet-row .rz-bar {grid-template-columns:auto 1fr;gap:5px 2px;font-size:13px}
  .fleet-row .rz-bar:before {content:attr(data-label);font-size:12px;color:var(--text-muted)}
  .fleet-row .rz-bar>i {grid-area:2/1/3/-1;height:5px}
  .fleet-row .metric-number,.fleet-row .metric-number:only-child {grid-area:1/2;text-align:right}
  .fleet-row time {grid-area:time}
  .fleet-row .fleet-actions {grid-area:actions;gap:1px}
  .host-board .fleet-row .fleet-actions :is(.edit-host,.rz-ib,.rz-link),.host-board footer .rz-ib {min-width:42px;min-height:42px}
  .host-board .fleet-row .fleet-actions .edit-host span {display:none}
  .host-board.rz-card header .rz-actions > * {height:42px}
  .host-board header .rz-field input {font-size:16px}
  .fleet-row .fleet-owner {flex-basis:100%;margin-top:1px}
}
@container fleet (max-width:535px) {
  .host-board.rz-card > header {padding:12px 12px 0}
  .fleet-filters button {gap:4px;font-size:13px;min-height:46px}
  .fleet-filters {flex-wrap:wrap}
  .fleet-filters strong {font-size:12px;padding:1px 4px}
  .fleet-filters .rz-i,.favorites-only span {display:none}
  .host-board header .rz-actions {display:grid;grid-template-columns:minmax(0,1fr) minmax(97px,29%) 42px;gap:6px}
  .host-board.rz-card header .rz-actions > * {width:100%;max-width:100%;padding-inline:8px}
  .host-board header .rz-actions .favorites-only {justify-content:center}
  .host-board header .rz-field input {font-size:16px}
  .host-board header .rz-field input::placeholder {font-size:13px}
  .fleet-row.record {column-gap:10px;padding-inline:13px}
  .fleet-row .rz-bar {font-size:12.5px}
  .fleet-row .fleet-endpoint,.fleet-row .fleet-owner {margin-top:1px}
  .host-board footer {flex-wrap:wrap;gap:6px;padding:7px 12px}
}
@container fleet (max-width:345px) {
  .fleet-filters button {flex-direction:column;justify-content:center;gap:2px;min-height:60px;flex:1}
  .fleet-row.record {column-gap:8px;padding-inline:11px}
  .fleet-row .rz-host>.rz-i {display:none}
  .fleet-row .rz-bar {font-size:12px}
  .fleet-row .fleet-actions {gap:0}
  .host-board .fleet-row .fleet-actions :is(.edit-host,.rz-ib,.rz-link) {min-width:36px;width:36px}
  .host-board footer {font-size:12px}
}
</style>

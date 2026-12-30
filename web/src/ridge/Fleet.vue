<script setup lang="ts">
import '@/styles/pages/dashboard.css'
import '@/styles/pages/fleet.css'
import HostSetupLink from '@/components/HostSetupLink.vue'
import EmptyState from '@/components/EmptyState.vue'
import {ref,computed,watch} from 'vue'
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
const sort=ref<SortRule[]>([])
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
const context=computed(()=>props.rows.filter(h=>(group.value==null||members.value.has(h.hostId))&&(!onlyStar.value||favorites.value.has(h.hostId))))
function matches(h:HostSummary,k:string){return k==='all'||(k==='alarm'?h.openAlerts>0:(pending.value.has(h.hostId)?'unknown':h.status)===k)}
const list=computed(()=>{
 const s=query.value.trim().toLowerCase()
 const data=context.value.filter(h=>matches(h,filter.value)&&[h.name,h.address].join(' ').toLowerCase().includes(s))
 if(sort.value.length)data.sort((a,b)=>compareHosts(a,b,sort.value))
 return data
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
function when(s:string|null){return s?new Date(s).toLocaleTimeString('zh-CN',{hour12:false}):'—'}
</script>
<template>
 <div v-if="!short" class="rz-stats">
  <button v-for="[k,t,i] in categories" :key="k" :aria-pressed="filter===k" @click="filter=k" :class="k"><RIcon :name="i"/><span>{{t}}</span><strong>{{context.filter(h=>matches(h,k)).length}}</strong></button>
 </div>
 <section class="rz-card rz-fleet" :class="{short,'with-edits':!short&&!!canEdit}">
  <header><slot><h2>主机列表 <small>{{list.length}} 台</small></h2></slot>
   <div class="rz-actions">
    <template v-if="!short">
    <button class="rz-btn" :aria-pressed="onlyStar" @click="onlyStar=!onlyStar"><RIcon name="star" :size="15"/>收藏</button>
    <select v-model="group" aria-label="选择资源组"><option :value="null">全部分组</option><option v-for="g in groups" :key="g.id" :value="g.id">{{g.name}}</option></select>
    <label class="rz-field" data-guide="搜索主机列表"><RIcon name="search" :size="15"/><input v-model="query" type="search" placeholder="主机名或 IP" aria-label="搜索主机列表"></label>
    </template>
    <button v-else-if="sort.length" class="rz-link" @click="sort=[]">恢复默认排序</button>
    <select v-if="short" v-model="filter" aria-label="筛选主机状态"><option v-for="[k,n] in categories" :key="k" :value="k">{{k==='all'?'全部状态':n}}</option></select>
    <RouterLink v-if="short" class="rz-link" :to="{name:'hosts'}">查看全部<RIcon name="arrow-up-right" :size="14"/></RouterLink>
   </div>
  </header>
  <div class="rz-sort-note" v-if="!short && sort.length"><span>{{sort.map(r=>({name:'主机名称',cpu:'CPU',mem:'内存',disk:'磁盘'}[r.column])+(r.asc?' ↑':' ↓')).join('　›　')}}</span><button @click="sort=[]">恢复默认排序</button></div>
  <div ref="table" class="fleet-table">
  <div class="rz-hrow heading"><button @click="order('name')" :class="{sorted:rank('name')}" :title="announce('name')" :aria-label="announce('name')">主机名称 <RIcon :name="symbol('name')" :size="12"/><sup v-if="rank('name')&&sort.length>1">{{rank('name')}}</sup></button><span>状态</span>
   <button v-for="(k,i) in keys" :key="k" @click="order(k)" :class="{sorted:rank(k)}" :aria-label="announce(k)" :title="announce(k)">{{['CPU','内存','磁盘'][i]}}<span>使用率</span><RIcon :name="symbol(k)" :size="12"/><sup v-if="rank(k)&&sort.length>1">{{rank(k)}}</sup></button><span>最近采集</span><span>{{short?'':'快捷操作'}}</span>
  </div>
  <div v-for="h in section" :key="h.hostId" class="rz-hrow record" @click="detail(h.hostId)">
   <button class="rz-host" :title="h.name+' '+h.address" @click.stop="detail(h.hostId)"><RIcon name="server"/><span>{{h.name}}<small class="fleet-endpoint" :aria-label="h.address"><span>{{splitAddress(h.address)[0]}}</span><span>{{splitAddress(h.address)[1]}}</span></small><small v-if="ownership" class="fleet-owner" :title="ownership(h.hostId)">{{ ownership(h.hostId) }}</small></span></button>
   <span class="host-health" :title="pending.has(h.hostId)?undefined:statusName(h.status)+(h.stale?' · 数据过期或探测状态未知':'')">
    <template v-if="pending.has(h.hostId)">
     <button v-if="canEdit?.(h.hostId)" type="button" class="rz-state unknown" title="获取并确认 SSH 指纹" @click.stop="emit('fingerprint', h.hostId)">待确认指纹</button>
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
   <time :datetime="h.collectedAt||undefined" :title="h.collectedAt||'尚无采集记录'">{{when(h.collectedAt)}}</time>
   <div class="rz-actions fleet-actions" @click.stop>
    <template v-if="!short">
     <button v-if="canEdit?.(h.hostId)" type="button" class="edit-host" :aria-label="'编辑主机 '+h.name" title="编辑主机名称与连接信息" @click="emit('edit',h.hostId)">
      <RIcon name="square-pen" :size="15"/><span>编辑</span>
     </button>
     <button class="rz-ib" :title="favorites.has(h.hostId)?'取消收藏':'收藏主机'" :aria-pressed="favorites.has(h.hostId)" @click="star(h.hostId)"><RIcon name="star" :size="16"/></button>
     <RouterLink v-if="canUse?.(h.hostId)" class="rz-ib" title="终端" :to="{name:'terminal',query:{host:h.hostId}}"><RIcon name="square-terminal" :size="16"/></RouterLink>
     <RouterLink v-if="canUse?.(h.hostId)" class="rz-ib" title="文件管理" :to="{name:'host-exec',query:{id:h.hostId}}"><RIcon name="folder-open" :size="16"/></RouterLink>
    </template>
    <button class="rz-link" @click="detail(h.hostId)" title="主机详情"><span v-if="short">详情</span><RIcon name="chevron-right" :size="15"/></button>
   </div>
  </div>
  </div>
  <EmptyState v-if="!rows.length" title="暂无可管理的主机" sub="添加 Linux 主机后，可查看连接状态和资源使用情况。" :compact="short">
    <HostSetupLink v-if="short"/>
    <button v-else type="button" class="sk-btn sk-btn-primary" data-guide-action="add" @click="emit('create')"><RIcon name="plus" :size="16"/>添加主机</button>
  </EmptyState>
  <EmptyState v-else-if="!section.length" title="没有符合条件的主机" icon="search" :compact="short">
    <button class="sk-btn" @click="filter='all';query='';group=null;onlyStar=false">清除筛选</button>
  </EmptyState>
  <footer v-if="!short&&list.length"><span>共 {{list.length}} 台</span><button class="rz-ib" :disabled="page<=1" @click="page--" aria-label="上一页">‹</button>{{page}} / {{pages}}<button class="rz-ib" :disabled="page>=pages" @click="page++" aria-label="下一页">›</button></footer>
 </section>
</template>

<style scoped>
.fleet-owner{display:block;line-height:17px;font-size:11px;color:var(--text-muted);overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
</style>

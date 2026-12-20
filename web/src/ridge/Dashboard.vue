<script setup lang="ts">
import '@/styles/pages/dashboard.css'
import {computed,ref,nextTick,onMounted,onBeforeUnmount,onActivated,onDeactivated,defineAsyncComponent} from 'vue'
import {useRouter} from 'vue-router'
import {useLiveFleet} from './useLiveFleet'
import {priorityOf,priorityText} from '@/utils/alertPriority'
import {overviewAlerts,ackAlert,type AlertItem} from '@/api/alert'
import {listSessions,todayDiagnoses,type AgentSession} from '@/api/agent'
import {listLatestRuns,type InspectionRun} from '@/api/inspection'
import {unwrapResult,toErrorText} from '@/api/http'
import {resourceChat} from '@/utils/resourceChat'
import RIcon from './RIcon.vue'
import { motionEnabled } from './motion'
import Trend from './Trend.vue'
import Fleet from './Fleet.vue'
import SummaryBanner from './SummaryBanner.vue'
import FleetLeaders from './FleetLeaders.vue'
const Advanced=defineAsyncComponent(()=>import('@/views/host/OverviewView.vue'))
const router=useRouter(), advanced=ref(false),alerts=ref<AlertItem[]>(),sessions=ref<AgentSession[]>(),runs=ref<InspectionRun[]>()
const tab=ref(0),refresh=ref(0),loading=ref(false),errors=ref<string[]>([]),selected=ref<AlertItem>(),saving=ref(false),ackError=ref('')
const {summary,stamp,current,trend,history,error:liveError,sync}=useLiveFleet(advanced)
const warnings=computed(()=>liveError.value ? ['实时采集：'+liveError.value+'，正在重试', ...errors.value] : errors.value)
function refreshAll(){void sync();void reload()}
let seq=0,timer:number|undefined,active=false
const selectedId=ref(0)
const recents = ref<HTMLElement>()
const today=ref<number>()
const cards=computed(()=>[
 {name:'主机总数',n:summary.value?.total,key:'hosts',tone:'blue'},
 {name:'在线主机',n:summary.value?.online,key:'online',tone:'online'},
 {name:'未恢复告警',n:summary.value?.openAlerts,key:'alerts',tone:'alarm'},
 {name:'今日排查',n:today.value,key:'diagnose',tone:'blue'}
])
const names=['主机列表','最近排查','巡检记录']
const metrics:Record<string,string>={ssh_failures:'SSH 连续探测失败次数',cpu:'CPU 使用率',mem:'内存使用率',disk:'磁盘使用率',load1:'系统负载'}
const time=(iso:string)=>new Date(iso).toLocaleString('zh-CN',{month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false})
const value=(a:AlertItem,v:number|null)=>v==null?'—':String(a.metric)==='ssh_failures'?Math.round(v)+' 次':v.toFixed(1)+(a.metric==='load1'?'':'%')
const status={RUNNING:'进行中',NORMAL:'正常',ABNORMAL:'异常',FAILED:'失败',UNKNOWN:'未完成'}
function card(k:string){
 if(k==='online')void router.push({name:'hosts',query:{state:'online'}})
 else if(k==='diagnose'&&sessions.value?.length){
  tab.value=1
  void nextTick(()=>{
   const target=recents.value
   if(!target)return
   target.querySelector<HTMLElement>('button[aria-pressed=true]')?.focus({preventScroll:true})
   const section = target.parentElement ?? target
   section.scrollIntoView?.({block:'nearest',behavior:motionEnabled()?'smooth':'auto'})
  })
 }
 else void router.push({name:k})
}
async function reload(){
 if(!active||advanced.value||document.hidden)return
 const version=++seq
 loading.value=true
 const failures:string[]=[]
 async function read<T>(label:string,task:Promise<T>,write:(val:T|undefined)=>void){
   try{const v=await task;if(version===seq)write(v)}
   catch(e){if(version===seq){write(undefined);failures.push(label+'：'+toErrorText(e,'暂时无法读取'))}}
 }
 await Promise.all([
  read('告警',unwrapResult(overviewAlerts()),v=>alerts.value=v),
  read('今日排查',unwrapResult(todayDiagnoses()),v=>today.value=v),
  read('排查记录',unwrapResult(listSessions()),v=>sessions.value=v),
  read('巡检记录',unwrapResult(listLatestRuns()),v=>runs.value=v)
 ])
 if(version!==seq)return
 loading.value=false;errors.value=failures;refresh.value++
 if(selected.value&&!saving.value)selected.value=alerts.value?.find(a=>a.id===selectedId.value)
}
function start(){if(active)return;active=true;void reload();timer=window.setInterval(()=>{if(!loading.value)void reload()},30000);document.addEventListener('visibilitychange',reload)}
function stop(){active=false;seq++;window.clearInterval(timer);document.removeEventListener('visibilitychange',reload)}
onMounted(start);onActivated(start);onDeactivated(stop);onBeforeUnmount(stop)
function show(a:AlertItem){selected.value=a;selectedId.value=a.id;ackError.value=''}
async function ack(){
 const a=selected.value
 if(!a||!a.canOperate||saving.value||a.status!=='open')return
 saving.value=true
 try{await unwrapResult(ackAlert(a.id));if(selected.value?.id===a.id)selected.value=undefined;window.dispatchEvent(new Event('notices-updated'));void sync();await reload()}
 catch(e){ackError.value=toErrorText(e,'确认告警失败')}
 finally{saving.value=false}
}
function ask(a:AlertItem){
 selected.value=undefined
 void router.push(resourceChat({hostId:a.hostId},'请只读排查「'+(a.ruleName||metrics[a.metric])+'」告警，触发值 '+value(a,a.value)+'，最后触发于 '+time(a.lastAt)+'。请说明依据与下一步建议。'))
}
</script>
<template>
 <div v-if="advanced" class="rz-classic"><Advanced @back="advanced=false;reload()"/></div>
 <div v-else class="rz-scroll">
  <div class="rz-grid summit-home">
  <SummaryBanner :cards="cards" :current="current" :stamp="stamp" :error="liveError" :busy="loading"
    @refresh="refreshAll" @open="advanced=true" @go="card"/>
  <div v-if="warnings.length" class="rz-warning" role="alert">{{warnings.join('　')}} <button class="rz-link" @click="refreshAll">重试</button></div>
  <div class="rz-mid">
    <Trend :total="summary?.total" :refresh="refresh" :live="trend" :current="current" :pending="!summary && !liveError" :interrupted="!!liveError"/>
    <section class="rz-card rz-alerts">
      <header><h2>告警概况 <small v-if="summary?.openAlerts">{{summary.openAlerts}}</small></h2><RouterLink class="rz-link" to="/alerts">告警中心 <RIcon name="arrow-up-right" :size="14"/></RouterLink></header>
      <button v-for="a in alerts" :key="a.id" class="rz-issue" :class="[a.level,priorityOf(a)]" @click="show(a)">
       <i class="priority">{{priorityText(a)}}</i>
       <span><b>{{a.ruleName||metrics[a.metric]}}</b><small>{{a.hostName||'主机 #'+a.hostId}} · {{value(a,a.value)}}</small></span>
       <time>{{a.status==='ack'?'已确认':time(a.lastAt)}}</time><RIcon name="chevron-right" :size="14"/>
      </button>
      <template v-if="alerts && !alerts.length && !summary?.openAlerts">
        <div class="alert-quiet"><RIcon name="circle-check" :size="17"/>暂无活跃告警</div>
        <FleetLeaders v-if="summary" :hosts="summary.hosts"/>
        <div v-else class="rz-empty">{{liveError?'监控数据暂不可用':'正在读取主机状态'}}</div>
      </template>
      <div v-else-if="!alerts?.length" class="rz-empty"><RIcon name="bell" :size="26"/>
        {{loading?'读取中…':summary?.openAlerts?'正在同步未恢复告警':'暂时无法读取告警'}}
        <button class="rz-link" :disabled="loading" @click="reload">刷新告警</button>
      </div>
    </section>
  </div>
  <component :is="!tab&&summary?Fleet:'section'" :class="tab||!summary?'rz-card rz-recents':''" v-bind="!tab&&summary?{rows:summary.hosts,short:true,history}:{}">
    <div ref="recents" class="rz-tabs"><button v-for="(t,n) in names" :key="n" :aria-pressed="tab===n" @click="tab=n">{{t}}<small v-if="n===0&&summary">{{ summary.total }}</small></button></div>
    <template v-if="tab===1">
     <RouterLink class="rz-rec" v-for="s in sessions?.slice(0,6)" :key="s.id" :to="{name:'diagnose',query:{session:s.id}}"><RIcon name="message-square-text"/>{{s.title||'未命名会话'}} <time>{{time(s.updatedAt)}}</time></RouterLink>
     <div v-if="!sessions?.length" class="rz-empty">{{sessions?'暂无排查记录':'尚未读取记录'}}<RouterLink class="rz-link" to="/diagnose">打开运维助手</RouterLink></div>
    </template>
    <template v-else-if="tab===2">
     <RouterLink v-for="s in runs?.slice(0,6)" :key="s.id" class="rz-rec" :to="s.sessionId?{name:'diagnose',query:{session:s.sessionId}}:{name:'schedules'}"><RIcon name="clipboard-check"/>{{summary?.hosts.find(h=>h.hostId===s.hostId)?.name||'主机 #'+s.hostId}} · {{status[s.status]}} <time>{{time(s.startedAt)}}</time></RouterLink>
     <div class="rz-empty" v-if="!runs?.length">{{runs?'暂无巡检记录':'尚未读取记录'}}<RouterLink class="rz-link" to="/schedules">管理计划任务</RouterLink></div>
    </template>
    <div v-else-if="!summary" class="rz-empty">{{liveError?'暂时无法加载主机列表':'正在读取主机…'}}</div>
  </component>
  </div>
  <el-drawer :model-value="!!selected" title="告警详情" size="min(470px,100vw)" @close="selected=undefined" append-to-body>
   <article v-if="selected" class="rz-drawer">
    <h2>{{priorityText(selected)}} · {{selected.ruleName||metrics[selected.metric]}}</h2>
    <div class="rz-compare"><span>触发值<b>{{value(selected,selected.value)}}</b></span><span>规则阈值<b>{{value(selected,selected.threshold)}}</b></span></div>
    <RouterLink class="rz-link" :to="{name:'host-detail',params:{id:selected.hostId}}">{{selected.hostName||'主机 #'+selected.hostId}} →</RouterLink>
    <p>首次触发　{{time(selected.firstAt)}}</p><p>最近触发　{{time(selected.lastAt)}}</p><p>触发次数　{{selected.fireCount}}</p>
    <p v-if="selected.ackBy">已由 {{selected.ackBy}} 确认</p><p v-if="selected.note">{{selected.note}}</p>
    <div class="rz-actions"><button v-if="selected.canOperate" class="rz-btn primary" @click="ask(selected)">AI 排查</button>
    <button class="rz-btn" v-if="selected.canOperate&&selected.status==='open'" :disabled="saving" @click="ack">确认告警</button><RouterLink class="rz-btn" to="/alerts">告警中心</RouterLink></div>
    <p v-if="ackError" role="alert">{{ackError}}</p>
   </article>
  </el-drawer>
 </div>
</template>

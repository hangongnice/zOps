<script setup lang="ts">
import '@/styles/pages/dashboard.css'
import {computed,ref,watch,nextTick,onMounted,onBeforeUnmount,onActivated,onDeactivated,defineAsyncComponent} from 'vue'
import {useAuthStore,onAuthRevoked} from '@/stores/auth'
import {useActiveTeam} from '@/composables/useActiveTeam'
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
const auth=useAuthStore()
const {activeTeamId}=useActiveTeam()
const alertHeading=ref<HTMLElement>()
let trigger:HTMLElement|null=null
let scopeVersion=0
const recents = ref<HTMLElement>()
const pendingOnly = ref(false)
const today=ref<number>()
const snapshotNotice=computed(()=>{
 if(!selected.value)return ''
 if(!alerts.value)return '刷新失败，以下为上次读取的告警。请稍后重试。'
 return alerts.value.includes(selected.value)?'':'此告警未列入本次总览前三条。以下为上次读取的内容，请到告警中心核实当前状态。'
})
function denied(error:unknown){
 const code=(error as {code?:number}|null)?.code
 return code===401||code===403
}
function cancelPending(){
 scopeVersion++
 seq++
 trigger=null
 selected.value=undefined
 loading.value=false
 saving.value=false
 ackError.value=''
}
function resetScope(){
 cancelPending()
 alerts.value=undefined
 sessions.value=undefined
 runs.value=undefined
 today.value=undefined
 errors.value=[]
 pendingOnly.value=false
}
const pending = computed(() => alerts.value?.filter(a => a.status === 'open') ?? [])
const displayedAlerts = computed(() => pendingOnly.value ? pending.value : alerts.value)
const alertState = {open:'待确认',ack:'已确认',resolved:'已恢复'}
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
 if(k==='online'||k==='offline'||k==='unknown')void router.push({name:'hosts',query:{state:k}})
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
 if(!active||advanced.value||document.hidden||!auth.loggedIn)return
 const version=++seq
 loading.value=true
 const failures:string[]=[]
 async function read<T>(label:string,task:Promise<T>,write:(val:T|undefined,error?:unknown)=>void){
   try{const v=await task;if(version===seq)write(v)}
   catch(e){if(version===seq){write(undefined,e);failures.push(label+'：'+toErrorText(e,'暂时无法读取'))}}
 }
 await Promise.all([
  read('告警',unwrapResult(overviewAlerts()),(rows,error)=>{
   alerts.value=rows
   if(denied(error))selected.value=undefined
   // 总览只返回前三条，未命中时保留只读快照。
   else if(selected.value)selected.value=rows?.find(a=>a.id===selected.value?.id)??selected.value
  }),
  read('今日排查',unwrapResult(todayDiagnoses()),v=>today.value=v),
  read('排查记录',unwrapResult(listSessions()),v=>sessions.value=v),
  read('巡检记录',unwrapResult(listLatestRuns()),v=>runs.value=v)
 ])
 if(version!==seq)return
 loading.value=false;errors.value=failures;refresh.value++
}
function start(){if(active)return;active=true;void reload();timer=window.setInterval(()=>{if(!loading.value)void reload()},30000);document.addEventListener('visibilitychange',reload)}
function stop(){
 active=false
 cancelPending()
 window.clearInterval(timer)
 document.removeEventListener('visibilitychange',reload)
}
onMounted(start);onActivated(start);onDeactivated(stop);onBeforeUnmount(stop)
onAuthRevoked(resetScope)
watch([activeTeamId,()=>auth.username,()=>auth.admin,()=>auth.loggedIn],()=>{
 resetScope()
 if(active&&auth.loggedIn)refreshAll()
},{flush:'sync'})
function show(a:AlertItem,event:MouseEvent){
 trigger=event.currentTarget as HTMLElement
 selected.value=a
 ackError.value=''
}
function restoreFocus(){
 if(!active||selected.value||!trigger)return
 const target=trigger.isConnected?trigger:alertHeading.value
 target?.focus()
 trigger=null
}
async function ack(){
 const a=selected.value
 if(!a||snapshotNotice.value||!a.canOperate||saving.value||a.status!=='open')return
 const scope=scopeVersion
 saving.value=true
 try{
  await unwrapResult(ackAlert(a.id))
  if(scope!==scopeVersion)return
  if(selected.value?.id===a.id)selected.value=undefined
  window.dispatchEvent(new Event('notices-updated'))
  void sync()
  await reload()
 }catch(e){
  if(scope!==scopeVersion)return
  if(denied(e)){
   seq++
   loading.value=false
   alerts.value=undefined
   selected.value=undefined
   errors.value=[toErrorText(e,'无权确认告警')]
  }else if(selected.value?.id===a.id)ackError.value=toErrorText(e,'确认告警失败')
 }finally{if(scope===scopeVersion)saving.value=false}
}
function ask(a:AlertItem){
 if(snapshotNotice.value||!a.canOperate||a!==selected.value||saving.value)return
 selected.value=undefined
 void router.push(resourceChat({hostId:a.hostId},'请只读排查「'+(a.ruleName||metrics[a.metric])+'」告警，触发值 '+value(a,a.value)+'，最后触发于 '+time(a.lastAt)+'。请说明依据与下一步建议。'))
}
</script>
<template>
 <div v-if="advanced" class="rz-classic"><Advanced @back="advanced=false;reload()"/></div>
 <div v-else class="rz-scroll overview-screen">
  <div class="rz-grid summit-home" :class="{'has-pending': pending.length>0 || pendingOnly}">
  <SummaryBanner :cards="cards" :current="current" :stamp="stamp" :error="liveError" :busy="loading" :offline="summary?.offline" :unknown="summary?.unknown"
    @refresh="refreshAll" @open="advanced=true" @go="card"/>
  <div v-if="warnings.length" class="rz-warning" role="alert">{{warnings.join('　')}} <button class="rz-link" @click="refreshAll">重试</button></div>
  <div class="rz-mid">
    <Trend :total="summary?.total" :refresh="refresh" :live="trend" :current="current" :pending="!summary && !liveError" :interrupted="!!liveError"/>
    <section class="rz-card rz-alerts" aria-label="告警概况">
      <header>
        <h2 ref="alertHeading" tabindex="-1">告警概况 <small v-if="summary?.openAlerts" title="全部未恢复告警">{{summary.openAlerts}}</small></h2>
        <button v-if="alerts?.length" type="button" class="pending-filter" :aria-pressed="pendingOnly"
          title="仅查看总览中待确认的告警" @click="pendingOnly=!pendingOnly">
          <RIcon :name="pendingOnly?'check':'list-filter'" :size="14"/>待确认 {{pending.length}}
        </button>
        <RouterLink class="rz-link" to="/alerts">告警中心 <RIcon name="arrow-up-right" :size="14"/></RouterLink>
      </header>
      <div v-if="displayedAlerts?.length" class="alert-list">
        <button v-for="a in displayedAlerts" :key="a.id" class="rz-issue" :class="[a.level,priorityOf(a)]" @click="show(a,$event)">
          <i class="priority">{{priorityText(a)}}</i>
          <span class="issue-text">
            <b :title="a.ruleName||metrics[a.metric]">{{a.ruleName||metrics[a.metric]}}</b>
            <small><span>{{a.hostName||'主机 #'+a.hostId}}</span> · {{value(a,a.value)}}</small>
          </span>
          <span class="issue-meta">
            <span :class="{unread:a.status==='open'}">{{alertState[a.status]}}</span>
            <time :datetime="a.lastAt">{{time(a.lastAt)}}</time>
          </span>
          <RIcon name="chevron-right" :size="14"/>
        </button>
      </div>
      <div v-else-if="alerts?.length && pendingOnly" class="rz-empty" role="status">
        总览中暂无待确认告警
        <button class="rz-link" @click="pendingOnly=false">显示全部</button>
      </div>
      <template v-else-if="alerts && !alerts.length && summary?.openAlerts===0">
        <div class="alert-quiet"><RIcon name="circle-check" :size="17"/>暂无活跃告警</div>
        <FleetLeaders v-if="summary" :hosts="summary.hosts"/>
        <div v-else class="rz-empty">{{liveError?'监控数据暂不可用':'正在读取主机状态'}}</div>
      </template>
      <div v-else-if="!alerts?.length" class="rz-empty"><RIcon name="bell" :size="26"/>
        {{loading?'读取中…':alerts && summary?.openAlerts?'正在同步未恢复告警':'暂时无法读取告警'}}
        <button class="rz-link" :disabled="loading" @click="reload">刷新告警</button>
      </div>
    </section>
  </div>
  <component :is="!tab&&summary?Fleet:'section'" :class="tab||!summary?'rz-card rz-recents':''" v-bind="!tab&&summary?{rows:summary.hosts,short:true,history}:{}">
    <div ref="recents" class="rz-tabs" role="group" aria-label="运维记录"><button v-for="(t,n) in names" :key="n" :aria-pressed="tab===n" @click="tab=n">{{t}}<small v-if="n===0&&summary">{{ summary.total }}</small></button></div>
    <template v-if="tab===1">
     <RouterLink class="rz-rec" v-for="s in sessions?.slice(0,6)" :key="s.id" :to="{name:'diagnose',query:{session:s.id}}"><RIcon name="message-square-text"/><span>{{s.title||'未命名会话'}}</span><time :datetime="s.updatedAt">{{time(s.updatedAt)}}</time></RouterLink>
     <div v-if="!sessions?.length" class="rz-empty">{{sessions?'暂无排查记录':'尚未读取记录'}}<RouterLink class="rz-link" to="/diagnose">打开运维助手</RouterLink></div>
    </template>
    <template v-else-if="tab===2">
     <RouterLink v-for="s in runs?.slice(0,6)" :key="s.id" class="rz-rec" :to="s.sessionId?{name:'diagnose',query:{session:s.sessionId}}:{name:'schedules'}"><RIcon name="clipboard-check"/><span>{{summary?.hosts.find(h=>h.hostId===s.hostId)?.name||'主机 #'+s.hostId}}</span><b class="run-status" :class="s.status">{{status[s.status]}}</b><time :datetime="s.startedAt">{{time(s.startedAt)}}</time></RouterLink>
     <div class="rz-empty" v-if="!runs?.length">{{runs?'暂无巡检记录':'尚未读取记录'}}<RouterLink class="rz-link" to="/schedules">管理计划任务</RouterLink></div>
    </template>
    <div v-else-if="!summary" class="rz-empty">{{liveError?'暂时无法加载主机列表':'正在读取主机…'}}</div>
  </component>
  </div>
  <el-drawer :model-value="!!selected" title="告警详情" size="min(470px,100vw)" @close="selected=undefined" @closed="restoreFocus" append-to-body>
   <article v-if="selected" class="rz-drawer alert-detail">
    <div v-if="snapshotNotice" class="snapshot-notice" role="status">
      {{snapshotNotice}} <button type="button" class="rz-link" :disabled="loading" @click="reload">重新读取</button>
    </div>
    <div class="alert-flags"><span :class="[selected.level,priorityOf(selected)]">{{priorityText(selected)}}</span>{{snapshotNotice?'上次状态 · ':''}}{{alertState[selected.status]}}</div>
    <h2>{{selected.ruleName||metrics[selected.metric]}}</h2>
    <RouterLink class="rz-link host-target" :to="{name:'host-detail',params:{id:selected.hostId}}"><RIcon name="server" :size="16"/>{{selected.hostName||'主机 #'+selected.hostId}}<RIcon name="arrow-up-right" :size="15"/></RouterLink>
    <div class="rz-compare"><span>触发值<b>{{value(selected,selected.value)}}</b></span><span>规则阈值<b>{{value(selected,selected.threshold)}}</b></span></div>
    <dl>
      <dt>首次触发</dt><dd>{{time(selected.firstAt)}}</dd>
      <dt>最近触发</dt><dd>{{time(selected.lastAt)}}</dd>
      <dt>触发次数</dt><dd>{{selected.fireCount}} 次</dd>
      <template v-if="selected.ackBy"><dt>确认人</dt><dd>{{selected.ackBy}}</dd></template>
    </dl>
    <p v-if="selected.note">{{selected.note}}</p>
    <div class="rz-actions"><button v-if="selected.canOperate&&!snapshotNotice" class="rz-btn primary" :disabled="saving" @click="ask(selected)">AI 排查</button>
    <button class="rz-btn" v-if="selected.canOperate&&!snapshotNotice&&selected.status==='open'" :disabled="saving" @click="ack">确认告警</button><RouterLink class="rz-btn" to="/alerts">告警中心</RouterLink></div>
    <p v-if="ackError" role="alert">{{ackError}}</p>
   </article>
  </el-drawer>
 </div>
</template>

<style scoped>
.rz-scroll.overview-screen {
  container:overview / inline-size;
  padding-block:18px;
  font-variant-numeric:tabular-nums;
}
.overview-screen .summit-home {
  --rz-gap:14px;
  --rz-chart:clamp(282px,32vh,330px);
}
.overview-screen .summit-home .rz-mid {
  grid-template-columns:minmax(0,1.6fr) minmax(367px,1fr);
}
.overview-screen .rz-grid .rz-mid > .rz-card {padding-inline:18px}
.overview-screen .rz-mid > .rz-card :deep(header) {min-height:51px;gap:9px}
.overview-screen .rz-mid .rz-alerts {padding-bottom:6px;min-width:0}
.rz-alerts header {display:flex;align-items:center;gap:10px;flex-wrap:wrap}
.rz-alerts header h2 {white-space:nowrap}
.rz-alerts header a {margin-left:auto}
.rz-alerts header .pending-filter {
  display:flex;align-items:center;gap:4px;
  border:1px solid var(--border);border-radius:8px;
  min-height:31px;padding:0 8px;color:var(--text-muted);font-size:12px;
}
.rz-alerts .pending-filter[aria-pressed=true] {background:var(--accent-soft);border-color:var(--accent-border);color:var(--accent)}
.alert-list {flex:1;min-height:0;overflow:auto;overscroll-behavior:contain;scrollbar-width:thin}
.rz-alerts .alert-list .rz-issue {
  display:grid;grid-template-columns:auto minmax(0,1fr) auto 14px;
  gap:10px;min-height:55px;height:25%;align-items:center;
  padding-block:4px;line-height:1.4;
}
.rz-alerts .rz-issue i.priority,.alert-flags span {
  border-radius:6px;min-width:0;padding:3px 7px;
  font:600 12px/1.55 var(--font-sans);white-space:nowrap;
  background:var(--warn-soft);color:var(--warn-text);
}
.rz-alerts .rz-issue:is(.P0,.P1) i,.alert-flags span:is(.P0,.P1) {color:var(--danger);background:var(--danger-soft)}
.rz-alerts .rz-issue.P0 i,.alert-flags span.P0 {color:var(--bg-card);background:var(--danger)}
.rz-alerts .rz-issue.P3 i,.alert-flags span.P3 {color:var(--accent);background:var(--accent-soft)}
.rz-alerts .rz-issue .issue-text {min-width:0}
.issue-text b {color:var(--text);font-size:14px}
.rz-alerts .issue-text small {display:flex;align-items:baseline;gap:4px;min-width:0;white-space:nowrap;color:var(--text-muted)}
.issue-text small span {overflow:hidden;white-space:nowrap;text-overflow:ellipsis}
.issue-meta {text-align:right;font-size:12px;color:var(--text-muted)}
.issue-meta .unread {font-weight:550;color:var(--warn-text)}
.rz-alerts .issue-meta time {margin:3px 0 0;display:block;white-space:nowrap;max-width:none;font-size:12px}
.rz-alerts .alert-list .rz-issue:hover i {transform:none}
.rz-alerts .rz-issue>.rz-i {color:var(--text-muted)}
.overview-screen :is(button,a):focus-visible,.alert-detail :is(button,a):focus-visible {outline:2px solid var(--accent);outline-offset:-2px}
.overview-screen .rz-mid :deep(.rz-trend .rz-leg) {margin:1px 0 10px;gap:8px}
.overview-screen .rz-mid :deep(.rz-trend .rz-leg button) {
  margin:0;padding:4px 9px;gap:5px;min-height:36px;
  background:color-mix(in srgb,var(--line) 6%,var(--bg-card));
  border:1px solid color-mix(in srgb,var(--line) 18%,var(--bg-card));
  color:var(--text-muted);font-size:13px;white-space:nowrap;
}
.overview-screen .rz-mid :deep(.rz-leg button strong) {font-size:15px;font-weight:630}
.overview-screen .rz-mid :deep(.rz-leg button i) {border-radius:2px;width:10px;height:4px}
.overview-screen .rz-mid :deep(.rz-leg button[aria-pressed=false]) {opacity:1;background:transparent;border-color:var(--border)}
.overview-screen .rz-mid :deep(.rz-leg button[aria-pressed=false] strong) {color:var(--text-muted)}
.overview-screen .rz-mid :deep(.rz-trend .rz-plot) {margin-block:7px 37px}
.overview-screen .rz-mid :deep(.rz-plot:focus-visible) {outline:2px solid var(--accent);outline-offset:4px}
.overview-screen .rz-recents>.rz-tabs {min-height:48px}
.overview-screen .rz-tabs button {min-height:44px;height:48px}
.overview-screen .rz-rec {min-height:56px;height:auto;padding-block:9px;min-width:0;gap:10px}
.rz-rec>span {font-size:14px;line-height:1.55;overflow-wrap:anywhere;min-width:0;flex:1}
.rz-rec .rz-i {color:var(--accent)}
.run-status {font-size:12px;border-radius:6px;color:var(--text-muted);background:var(--bg-subtle);padding:2px 7px;white-space:nowrap;font-weight:550}
.run-status.NORMAL {background:var(--success-soft);color:var(--success)}
.run-status.RUNNING {background:var(--accent-soft);color:var(--accent)}
.run-status.FAILED,.run-status.ABNORMAL {background:var(--danger-soft);color:var(--danger)}
.rz-warning {overflow-wrap:anywhere}
.alert-detail {min-width:0;overflow-wrap:anywhere;font-variant-numeric:tabular-nums;color:var(--text)}
.snapshot-notice {margin-bottom:16px;padding:12px 14px;border-inline-start:3px solid var(--rz-orange);background:var(--bg-subtle);color:var(--warn-text);line-height:1.6}
.snapshot-notice button {min-height:32px}
.rz-alerts h2:focus-visible {outline:2px solid var(--accent);outline-offset:3px}
.alert-flags {display:flex;align-items:center;gap:10px;font-size:13px;color:var(--text-muted);margin-bottom:12px}
.alert-detail h2 {font-size:21px;line-height:1.4}
.alert-detail .host-target {white-space:normal;gap:6px;margin-top:6px}
.alert-detail .host-target .rz-i {flex:none}
.alert-detail .rz-compare {display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px;padding:16px;margin-block:18px;border:1px solid var(--border)}
.alert-detail .rz-compare span {color:var(--text-muted)}
.alert-detail .rz-compare b {display:block;font-size:clamp(18px,5.8vw,26px);margin-top:6px;line-height:1.25;color:var(--text)}
.alert-detail .rz-compare span:first-child b {color:var(--warn-text)}
.alert-detail dl {display:grid;grid-template-columns:auto 1fr;gap:12px 14px}
.alert-detail dt {color:var(--text-muted)}
.alert-detail dd {text-align:right;margin:0}
.alert-detail .rz-actions {flex-wrap:wrap;gap:8px;padding-top:16px;border-top:1px solid var(--border)}
.alert-detail .rz-actions .rz-btn {min-height:40px;justify-content:center}
.alert-detail [role=alert] {color:var(--danger)}

@container trend (max-width:600px) {
  .overview-screen .rz-mid :deep(.rz-trend .rz-leg) {display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:6px}
  .overview-screen .rz-mid :deep(.rz-trend .rz-leg .trend-state) {display:none}
  .overview-screen .rz-mid :deep(.rz-trend .rz-leg button) {justify-content:center;gap:4px;padding:3px;font-size:12px}
  .overview-screen .rz-mid :deep(.rz-leg button strong) {font-size:13px}
  .overview-screen .rz-mid :deep(.rz-leg button span) {display:none}
}
@container trend (max-width:465px) {
  .overview-screen .rz-mid :deep(.rz-trend header) {display:grid;grid-template-columns:minmax(0,1fr);gap:7px;align-content:center;padding-block:10px 7px}
  .overview-screen .rz-mid :deep(.rz-trend .rz-seg) {display:grid;grid-template-columns:repeat(4,1fr);width:100%;box-sizing:border-box}
  .overview-screen .rz-mid :deep(.rz-trend .rz-seg button) {min-height:32px;font-size:12px;padding:0 3px}
  .overview-screen .rz-mid :deep(.rz-trend .rz-leg button) {min-height:36px}
  .overview-screen .rz-mid :deep(.rz-leg button i) {width:6px}
}
@container trend (max-width:317px) {
  .overview-screen .rz-mid :deep(.rz-trend .rz-leg button) {display:grid;grid-template-columns:auto auto;gap:0 4px;line-height:1.45}
  .overview-screen .rz-mid :deep(.rz-trend .rz-leg button strong) {grid-column:1/-1}
}
@media (min-width:1200px) and (min-height:821px) and (max-height:960px) {
  .rz-scroll.overview-screen {padding-block:12px}
  .overview-screen .summit-home {--rz-gap:12px;--rz-chart:clamp(248px,29vh,278px)}
}
@container overview (max-width:925px) {
  .overview-screen .summit-home .rz-mid {grid-template-columns:minmax(0,1fr)}
  .overview-screen .summit-home.has-pending .rz-alerts {order:-1}
  .overview-screen .summit-home .rz-alerts {height:auto;min-height:0}
  .overview-screen .summit-home .alert-list {flex:auto;max-height:320px}
  .overview-screen .summit-home .rz-trend {height:280px}
  .overview-screen .summit-home .rz-alerts .rz-issue {min-height:55px;height:auto}
}
@container overview (max-width:760px) {
  .overview-screen .summit-home {--rz-gap:11px}
  .overview-screen .rz-grid .rz-mid > .rz-card {padding-inline:13px}
  .overview-screen .rz-mid > .rz-card :deep(header) {min-height:46px;gap:6px}
  .overview-screen .rz-alerts .alert-list .rz-issue {grid-template-columns:auto minmax(0,1fr) auto;gap:8px}
  .overview-screen .alert-list .rz-issue>.rz-i {display:none}
  .overview-screen .rz-alerts header .pending-filter {padding-inline:6px;min-height:34px}
  .overview-screen .rz-tabs button {height:44px;font-size:13px}
  .overview-screen .rz-tabs {min-height:44px}
  .overview-screen .summit-home :deep(.rz-fleet.short .rz-hrow .rz-host small) {font-size:12px}
  .overview-screen .summit-home :deep(.rz-fleet.short .record .rz-bar .metric-number) {font-size:13px}
  .overview-screen .summit-home :deep(.rz-fleet.short .rz-hrow .fleet-actions .rz-link) {min-height:40px}
  .overview-screen .rz-rec {padding-inline:14px;gap:7px}
}
@container overview (max-width:350px) {
  .overview-screen .rz-alerts .alert-list .rz-issue {gap:5px}
  .overview-screen .rz-issue i.priority {padding-inline:4px}
  .overview-screen .rz-alerts header h2 {font-size:15px}
  .overview-screen .rz-alerts header .pending-filter .rz-i {display:none}
  .overview-screen .issue-meta time {font-size:11px}
  .overview-screen .rz-rec time {font-size:11px}
}
@media(max-width:767px){ .rz-scroll.overview-screen {padding-block:13px} }
/* Keep the complete short table between the shared mobile and desktop breakpoints. */
@media(min-width:761px) and (max-width:767px){
  .overview-screen .summit-home :deep(.rz-fleet.short .rz-hrow) {
    grid-template-columns:minmax(136px,1.65fr) 72px repeat(3,minmax(65px,1fr)) 72px 42px;
    gap:6px;
  }
  .overview-screen .summit-home :deep(.rz-fleet.short .rz-hrow .disk) {display:flex}
  .overview-screen .summit-home :deep(.rz-fleet.short .rz-hrow time),
  .overview-screen .summit-home :deep(.rz-fleet.short .heading>span:nth-child(6)) {display:block}
}
</style>

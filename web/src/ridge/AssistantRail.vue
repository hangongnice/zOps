<script setup lang="ts">
import '@/styles/pages/side-rail.css'
import {computed,ref,onMounted,onBeforeUnmount,onActivated,onDeactivated,watch} from 'vue'
import {listSessions,type AgentSession} from '@/api/agent'
import {getMonitorSummary,type HostSummary} from '@/api/monitor'
import {unwrapResult} from '@/api/http'
import RIcon from './RIcon.vue'
const props=defineProps<{hostId:number|null;sessionId:number|null;workspaceId:number|null;multi:boolean}>()
const sessions=ref<AgentSession[]>([]),rows=ref<HostSummary[]>([])
const historyError=ref(false),hostError=ref(false),pending=ref(false)
const selected=computed(()=>rows.value.find(x=>x.hostId===props.hostId))
let version=0, timer:number|undefined, active=false
async function refresh(){
 if(!active||document.hidden)return
 const n=++version
 pending.value=true
 const [m,s]=await Promise.allSettled([unwrapResult(getMonitorSummary()),unwrapResult(listSessions(props.workspaceId))])
 if(n!==version)return
 hostError.value=m.status==='rejected';historyError.value=s.status==='rejected'
 rows.value=m.status==='fulfilled'?m.value.hosts:[]
 sessions.value=s.status==='fulfilled'?s.value.slice(0,8):[]
 pending.value=false
}
const keys=['cpu','mem','disk'] as const
watch(()=>[props.sessionId,props.workspaceId],()=>{sessions.value=[];void refresh()})
function start(){
 if(active)return
 active=true
 void refresh()
 timer=window.setInterval(()=>{if(!pending.value)void refresh()},15000)
 document.addEventListener('visibilitychange',refresh)
}
function stop(){
 active=false
 version++
 clearInterval(timer)
 document.removeEventListener('visibilitychange',refresh)
}
onMounted(start);onActivated(start);onBeforeUnmount(stop);onDeactivated(stop)
</script>
<template><aside class="rz-rail" aria-label="排查上下文">
 <section class="rz-card"><header><h2>当前主机</h2><button class="rz-ib" aria-label="刷新主机状态" @click="refresh" :disabled="pending"><RIcon name="refresh-cw" :size="15"/></button></header>
 <div v-if="hostError" class="rz-blank">状态读取失败</div>
 <template v-else-if="selected&&!multi">
 <RouterLink class="rz-machine assistant-host" :to="{name:'host-detail',params:{id:selected.hostId}}"><RIcon name="server"/><span>{{selected.name}}<small>{{selected.address}}</small></span><RIcon name="chevron-right" :size="15"/></RouterLink>
 <div class="rail-gauges">
   <div v-for="(k,i) in keys" :key="k" :class="['host-ring',k,{hot:(selected[k]??0)>=85}]" :title="['CPU 使用率','内存使用率','磁盘使用率'][i]">
    <div>
      <svg viewBox="0 0 68 68" aria-hidden="true" fill="none" stroke-width="5">
        <circle cx="34" cy="34" r="29" stroke="var(--bg-inset)"/>
        <circle v-if="selected[k]!=null && selected[k]!>0" cx="34" cy="34" r="29" stroke="currentColor" stroke-linecap="round"
          pathLength="100" :stroke-dasharray="Math.min(100,Math.max(0,selected[k]!))+' 100'" transform="rotate(-90 34 34)"/>
      </svg>
      <strong>{{selected[k]==null?'—':selected[k]!.toFixed(1)+'%'}}</strong>
    </div>
    <span>{{['CPU','内存','磁盘'][i]}}</span>
   </div>
 </div>
 </template>
 <div v-else class="rz-blank"><RIcon name="server" :size="23"/>{{multi?'已选择多个运维对象':pending?'读取中…':rows.length?'请在左侧选择主机':'暂无授权主机'}}<RouterLink class="rz-link" to="/hosts">主机管理 →</RouterLink></div>
 </section>
 <section class="rz-card rail-sessions"><header><h2>历史会话</h2><button class="rz-ib" title="刷新历史" aria-label="刷新历史" @click="refresh"><RIcon name="history" :size="17"/></button></header>
 <div v-if="!sessions.length" class="rz-blank">{{historyError?'历史会话读取失败':pending?'读取中…':'暂无历史会话'}}</div>
 <RouterLink v-for="s in sessions" :key="s.id" :to="{name:'diagnose',query:{session:s.id}}" :class="['rz-machine',{chosen:s.id===sessionId}]"><RIcon name="message-square-text" :size="16"/><span>{{s.title||'未命名会话'}}<small>{{new Date(s.updatedAt).toLocaleString('zh-CN',{month:'numeric',day:'numeric',hour:'2-digit',minute:'2-digit'})}}</small></span></RouterLink>
 </section>
 <section class="rz-card rz-more"><RouterLink to="/experts"><RIcon name="users-round"/>专家团</RouterLink><RouterLink to="/model-settings"><RIcon name="settings-2"/>模型设置</RouterLink></section>
</aside></template>

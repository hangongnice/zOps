<script setup lang="ts">
import '@/styles/pages/dashboard.css'
import {ref,computed,onMounted,onBeforeUnmount,watch} from 'vue'
import {useRouter} from 'vue-router'
import type {Host} from '@/api/host'
import {getMonitorSummary,type HostSummary} from '@/api/monitor'
import {toErrorText,unwrapResult} from '@/api/http'
import {resourceChat} from '@/utils/resourceChat'
import Trend from './Trend.vue'
import RIcon from './RIcon.vue'
const props=defineProps<{host:Host;allow:boolean;busy:boolean}>()
defineEmits<{probe:[];collect:[];advanced:[]}>()
const router=useRouter(),live=ref<HostSummary>(),error=ref(''),refresh=ref(0)
let seq=0
async function load(){
 const v=++seq
 try{
  const data=await unwrapResult(getMonitorSummary())
  if(v!==seq)return
  live.value=data.hosts.find(h=>h.hostId===props.host.id)
  error.value=live.value?'':'无权访问此主机或主机已移除'
  refresh.value++
 }catch(e){if(seq===v){live.value=undefined;error.value=toErrorText(e,'状态暂不可用')}}
}
let interval:number|undefined
onMounted(()=>{void load();interval=window.setInterval(()=>{if(!document.hidden)void load()},30000)})
onBeforeUnmount(()=>{seq++;clearInterval(interval)})
watch(()=>props.busy,v=>{if(!v)void load()})
const cards=computed(()=>[
 ['cpu','CPU',live.value?.cpu,'%'],['memory-stick','内存',live.value?.mem,'%'],
 ['hard-drive','磁盘',live.value?.disk,'%'],['activity','系统负载',live.value?.load1,'']
] as const)
const tools=[['monitor','资源监控','activity'],['disks','磁盘管理','hard-drive'],['processes','进程管理','cpu'],['firewall','防火墙','brick-wall'],['ssh-management','SSH 管理','key-round'],['audit','日志审计','scroll-text']]
</script>
<template><section class="rz-grid">
 <div class="rz-actions"><RouterLink class="rz-link" to="/hosts">← 主机管理</RouterLink><span> / 主机详情</span><button class="rz-link" style="margin-left:auto" @click="$emit('advanced')">资产档案与历史数据 →</button></div>
 <div class="rz-card rz-head">
 <div class="rz-flex"><div><h1 data-guide="主机身份">{{host.name}} <small class="rz-state" :class="host.hostKeyFp ? live?.status : 'unknown'">{{!host.hostKeyFp?'待确认指纹':live?.status==='online'?'在线':live?.status==='offline'?'离线':'状态未知'}}</small></h1><small data-guide="最近采集">{{host.host}}:{{host.port}}　{{host.env}}　{{live?.collectedAt?'最近采集 '+new Date(live.collectedAt).toLocaleString('zh-CN'):'暂无采集记录'}}</small></div>
 <div class="rz-actions"><template v-if="allow"><button class="rz-btn" @click="$emit('probe')" :disabled="busy">{{host.hostKeyFp?'探测可达性':'核对 SSH 指纹'}}</button>
 <button class="rz-btn" @click="$emit('collect')" :disabled="busy">立即采集</button>
 <RouterLink class="rz-btn" :to="{name:'host-exec',query:{id:host.id}}">文件管理</RouterLink>
 <RouterLink class="rz-btn" :to="{name:'terminal',query:{host:host.id}}"><RIcon name="square-terminal" :size="15"/>终端</RouterLink>
 <button class="rz-btn primary" @click="router.push(resourceChat({hostId:host.id},'请只读排查这台主机的资源占用和告警，列出当前可核实的证据。'))"><RIcon name="sparkles" :size="16"/>AI 排查</button></template>
 <button v-else class="rz-btn" @click="load">刷新</button></div></div>
 <button v-if="live?.openAlerts" class="rz-warning" @click="$emit('advanced')">有 {{live.openAlerts}} 条告警尚未恢复，查看记录 →</button>
 <p v-if="error" role="alert">{{error}}</p></div>
 <div class="rz-stats detail"><section v-for="[ic,t,v,u] in cards" :key="t" :class="{alarm:v!=null&&u&&v>=85}"><span><RIcon :name="ic" :size="16"/> {{t}}</span><strong>{{v==null?'—':v.toFixed(u?1:2)+u}}</strong><i v-if="u&&v!=null"><b :style="{width:Math.min(100,v)+'%'}"/></i></section></div>
 <div class="rz-mid detail"><Trend :host="host.id" :refresh="refresh"/><section class="rz-card rz-resources"><h2>主机工具</h2>
 <button v-for="[k,title,ic] in tools" :key="k" :disabled="!allow&&k!=='monitor'&&k!=='audit'" @click="router.push({name:k,query:{host:host.id,hostId:host.id}})"><RIcon :name="ic" :size="17"/>{{title}}<RIcon name="chevron-right" :size="14"/></button>
 </section></div></section></template>

<script setup lang="ts">
import './work.css'
import { routeId, type EntityId } from '@/utils/entityId'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import type { Host } from '@/api/host'
import { toErrorText } from '@/api/http'
import { getBoard, openChange, workTarget, workTime, type WorkPanel, type WorkBoard, type Incident } from '@/api/teamWork'
import ChangeTimeline from './ChangeTimeline.vue'
import KnowledgeQueue from './KnowledgeQueue.vue'

const props=defineProps<{ teamId:EntityId; role:string; hosts:Host[] }>()
const router=useRouter()
const query=computed(()=>router?.currentRoute?.value?.query ?? {})
const panel=computed(()=>{
  const p=query.value.panel
  if(p==='alerts' || p==='changes' || (p==='knowledge' && props.role!=='READONLY'))return p
  return ''
})
const teamBoard=ref<WorkBoard|null>(null)
const error=ref('')
const busy=ref(false)
const actionBusy=ref(false)
const filter=ref('all')
const term=ref('')
const newOpen=ref(false)
const title=ref('')
const plan=ref('')
const hostId=ref<number|null>(null)
const canWrite=computed(()=>!!teamBoard.value && teamBoard.value.role!=='READONLY')
const selectedId=computed(()=>routeId(query.value.change))
const cards=computed(()=>teamBoard.value?.changes ?? [])
const incidentMap=computed(()=>new Map(cards.value.filter(c=>c.alertId).map(c=>[c.alertId,c])))
const queue=computed(()=>(teamBoard.value?.alerts??[]).filter(a=>{
  const owner=incidentMap.value.get(a.id)?.ownerId
  return (filter.value==='all' || (filter.value==='mine'?owner===teamBoard.value?.me:!owner))
    && matches(a.rule,a.hostName,incidentMap.value.get(a.id)?.ownerName,'#'+a.id)
}))
const results=computed(()=>cards.value.filter(c=>matches('CHG-'+c.id,c.title,c.hostName,c.ownerName)
  && (filter.value==='all' || (filter.value==='mine'?c.ownerId===teamBoard.value?.me && c.state==='OPEN':c.state===filter.value))))
const focusId=computed(()=>{
  const requested=selectedId.value
  if(!requested || (filter.value!=='all'||term.value.trim()) && !results.value.some(c=>c.id===requested))return results.value[0]?.id
  return requested
})
function matches(...texts:(string|undefined|null)[]) {
  return texts.join(' ').toLowerCase().includes(term.value.toLowerCase().trim())
}
function navigate(p:WorkPanel|'',id?:number) {
  if(p===panel.value && !id && !selectedId.value && !query.value.draft)return
  void router.push(p ? workTarget(p,id) : {name:'team-overview'})
}
let seq=0
async function load(){
  const token=++seq
  busy.value=true
  error.value=''
  try{
    const response=await getBoard(props.teamId)
    if(token!==seq)return
    if(response.code!==0)throw new Error(response.message)
    teamBoard.value=response.data
  }catch(e){
    if(token===seq){teamBoard.value=null;error.value=toErrorText(e,'读取团队工作失败')}
  }finally{if(token===seq)busy.value=false}
}
async function create(incident?:Incident){
  if(!canWrite.value || actionBusy.value || busy.value)return
  const target=incident?.hostId ?? hostId.value
  if(!target)return
  const token=seq
  actionBusy.value=true
  error.value=''
  try{
    const result=await openChange(props.teamId,incident?{hostId:target,alertId:incident.id}:
      {hostId:target,title:title.value.trim(),plan:plan.value.trim()})
    if(token!==seq)return
    if(result.code!==0)throw new Error(result.message)
    newOpen.value=false
    title.value='';plan.value='';hostId.value=null
    term.value='';filter.value='all'
    void router.push(workTarget('changes',result.data.id))
    if(panel.value==='changes')await load()
  }catch(e){if(token===seq)error.value=toErrorText(e,'操作未完成，请刷新后重试')}
  finally{actionBusy.value=false}
}
function newChange(){
  newOpen.value=true
  if(props.hosts.length===1)hostId.value=props.hosts[0]!.id
}
watch(panel,(next)=>{
  ++seq
  filter.value='all';term.value='';newOpen.value=false;error.value=''
  if(next)void load()
},{immediate:true})
onBeforeUnmount(()=>++seq)
</script>

<template>
  <nav class="team-section-tabs" aria-label="团队工作">
    <button :aria-current="!panel?'page':undefined" @click="navigate('')">值班概览</button>
    <button :aria-current="panel==='alerts'?'page':undefined" @click="navigate('alerts')">告警认领</button>
    <button :aria-current="panel==='changes'?'page':undefined" @click="navigate('changes')">变更追踪</button>
    <button v-if="role!=='READONLY'" :aria-current="panel==='knowledge'?'page':undefined" @click="navigate('knowledge')">{{role==='ADMIN'?'知识审核':'我的投稿'}}</button>
  </nav>
  <slot v-if="!panel" />
  <div v-else class="work-hub">
    <div v-if="error && !newOpen" role="alert" class="work-error">{{error}} <button class="sk-btn" @click="load">刷新</button></div>
    <p v-if="busy && !teamBoard" role="status">正在读取团队工作…</p>
    <template v-if="teamBoard">
      <KnowledgeQueue v-if="panel==='knowledge' && canWrite" :team-id="teamId" :board="teamBoard"/>
      <section v-else-if="panel==='alerts'" class="work-paper">
        <header class="work-heading"><div><h2>本组告警 <span>{{teamBoard.alerts.length}}</span></h2><small>仅含未恢复的团队告警。认领后自动建立变更单。</small></div>
          <button class="sk-btn" @click="router.push({name:'alerts'})">告警中心 ↗</button>
        </header>
        <div class="work-filters">
          <button v-for="(label,key) in {all:'全部',waiting:'待认领',mine:'我负责的'}" :key="key" :aria-pressed="filter===key" @click="filter=key">{{label}}</button>
          <input v-model="term" type="search" placeholder="告警、主机或负责人" aria-label="搜索团队告警"/>
          <button class="sk-btn" :disabled="busy||actionBusy" @click="load">刷新</button>
        </div>
        <p v-if="!queue.length" class="work-empty">{{teamBoard.alerts.length?'没有符合筛选条件的告警':'本组暂无未恢复的告警'}}</p>
        <div v-for="row in queue" :key="row.id" class="work-row">
          <span class="work-badge" :class="{warm:row.priority==='P1'||row.priority==='P0'}">{{row.priority}}</span>
          <div class="work-grow"><strong>{{row.rule}}</strong><small>{{row.hostName}} · #{{row.id}} · {{workTime(row.lastAt)}}</small></div>
          <span>{{incidentMap.get(row.id)?.ownerName||'待认领'}}</span>
          <button v-if="incidentMap.has(row.id)" class="sk-btn" @click="navigate('changes',incidentMap.get(row.id)?.id)">CHG-{{incidentMap.get(row.id)?.id}} →</button>
          <button v-else-if="canWrite" class="sk-btn sk-btn-primary" :disabled="actionBusy||busy" @click="create(row)">认领告警</button>
        </div>
      </section>

      <div v-else-if="panel==='changes'" class="work-split">
        <section class="work-paper">
          <header class="work-heading"><div><h2>变更单 <span>{{cards.length}}</span></h2><small>进行中及最近 100 条已完成记录</small></div>
            <button v-if="canWrite" class="sk-btn sk-btn-primary" @click="newChange">新建变更</button>
          </header>
          <div class="work-filters">
            <button v-for="(label,key) in {all:'全部',mine:'我的',OPEN:'进行中',CLOSED:'已完成'}" :key="key" :aria-pressed="filter===key" @click="filter=key">{{label}}</button>
            <input v-model="term" type="search" aria-label="搜索变更" placeholder="编号、主机、标题或负责人"/>
          </div>
          <p v-if="!results.length" class="work-empty">{{cards.length?'无符合条件的变更单':'认领告警、发起审批或新建变更后，进度会显示在这里。'}}</p>
          <div class="work-scroll">
            <button v-for="item in results" :key="item.id" class="work-entry" :aria-pressed="focusId===item.id" @click="navigate('changes',item.id)">
              <span><b>CHG-{{item.id}}</b><span class="work-badge" :class="{good:item.state==='CLOSED'}">{{ item.state==='CLOSED'?'已完成':item.ownerId?'进行中':'待认领' }}</span></span>
              <strong>{{item.title}}</strong><small>{{item.hostName}} · {{item.ownerName||'未分配'}} · {{workTime(item.updatedAt)}}</small>
            </button>
          </div>
        </section>
        <ChangeTimeline v-if="focusId" :key="focusId" :id="focusId"
          :board="teamBoard" :team-id="teamId" @changed="load" />
        <section v-else class="work-paper"><p class="work-empty">选择变更单查看处理记录。</p></section>
      </div>
    </template>
    <el-dialog v-model="newOpen" title="新建变更" width="min(540px,92vw)" append-to-body :close-on-click-modal="false">
      <form class="work-form" @submit.prevent="create()">
        <label>目标主机<select v-model="hostId" required><option disabled :value="null">选择本组主机</option><option v-for="host in hosts" :key="host.id" :value="host.id">{{host.name}}</option></select></label>
        <label>变更标题<input v-model.trim="title" required maxlength="180" placeholder="例如，修复日志轮转异常"/></label>
        <label>影响范围、处理计划与回退办法<textarea v-model.trim="plan" maxlength="1000" required rows="5" placeholder="注明影响的服务、验证方法与撤销条件。不要填写密码或密钥。"/></label>
        <small>创建人将成为负责人。创建变更不会执行任何命令。</small>
        <p v-if="error" role="alert">{{error}}</p>
        <div class="work-actions"><button type="button" class="sk-btn" @click="newOpen=false">取消</button>
          <button class="sk-btn sk-btn-primary" :disabled="actionBusy||!title||!hostId||!plan">创建变更单</button></div>
      </form>
    </el-dialog>
  </div>
</template>

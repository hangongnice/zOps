<script setup lang="ts">
import { routeId, type EntityId } from '@/utils/entityId'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { toErrorText, unwrapResult } from '@/api/http'
import { takeTeamKnowledgeDraft } from '@/utils/resourceChat'
import { listProposals, submitProposal, decideProposal, workTarget, workTime, type WorkBoard, type Proposal, type ProposalDraft, type Decision } from '@/api/teamWork'
const props=defineProps<{teamId:EntityId;board:WorkBoard}>()
const router=useRouter()
const leader=computed(()=>props.board.role==='ADMIN')
const items=ref<Proposal[]>([])
const selectedId=ref<EntityId>()
const filter=ref('all')
const query=ref('')
const loading=ref(false)
const error=ref('')
const draftError=ref('')
const saveError=ref('')
const busy=ref(false)
const edit=ref(false)
const form=ref<ProposalDraft>(emptyDraft())
const decision=ref<Decision|null>(null)
const reason=ref('')
const stateNames={PENDING:'待审核',RETURNED:'已退回',PUBLISHED:'已发布',WITHDRAWN:'已撤回'}
const pending=computed(()=>items.value.filter(i=>i.state==='PENDING' && i.authorId!==props.board.me).length)
const filtered=computed(()=>items.value.filter(i=>{
  const match=filter.value==='all' || (filter.value==='mine'?i.authorId===props.board.me:i.state===filter.value)
  return match && (i.symptom+' '+i.author+' #'+i.id).toLowerCase().includes(query.value.trim().toLowerCase())
}))
const selected=computed(()=>filtered.value.find(i=>i.id===selectedId.value)??filtered.value[0])
const mine=computed(()=>props.board.me===selected.value?.authorId)
const canReview=computed(()=>leader.value&&!mine.value && selected.value?.state==='PENDING')
const nextRevision=computed(()=>items.value.find(p=>p.previousId===selected.value?.id))
const previous=computed(()=>items.value.find(i=>i.id===selected.value?.previousId))
let seq=0
function emptyDraft():ProposalDraft{return {previousId:null,changeId:null,symptom:'',rootCause:'',verification:''}}
function show(id:number){
  query.value='';filter.value='all';selectedId.value=id
}
async function load(){
  const version=++seq
  loading.value=true;error.value=''
  try{
    const data=await unwrapResult(listProposals(props.teamId))
    if(version===seq)items.value=data
  }catch(e){if(version===seq){items.value=[];error.value=toErrorText(e,'读取投稿失败')}}
  finally{if(version===seq)loading.value=false}
}
function compose(p?:Proposal){
  saveError.value=''
  form.value=p?{symptom:p.symptom,rootCause:p.rootCause,verification:p.verification,previousId:p.id,changeId:p.changeId}:emptyDraft()
  edit.value=true
}
watch(()=>router.currentRoute.value.fullPath,()=>{
  const q=router.currentRoute.value.query
  const proposal = routeId(q.proposal)
  if (proposal != null) selectedId.value = proposal
  if(q.draft){
    const value=takeTeamKnowledgeDraft(q.draft,props.teamId)
    if(value){compose();form.value.symptom=value.slice(0,2000)}
    else draftError.value='摘要已失效，请从原团队的巡检结果重新进入。'
  }else if(q.compose==='1' && routeId(q.change)!=null){
    compose()
    form.value.changeId=routeId(q.change)
  }
  if(q.draft || q.compose)void router.replace(workTarget('knowledge'))
},{immediate:true})
function choose(value:Decision){
  decision.value=value;reason.value='';saveError.value=''
}
async function commit(){
  if(busy.value)return
  const version=seq
  busy.value=true;saveError.value=''
  try{
    const data=decision.value && selected.value ?
      await unwrapResult(decideProposal(props.teamId,selected.value.id,decision.value,reason.value.trim())) :
      await unwrapResult(submitProposal(props.teamId,{...form.value}))
    if(seq!==version)return
    edit.value=false;decision.value=null;show(data.id)
    await load()
  }catch(e){saveError.value=toErrorText(e,'提交失败，请核对内容和权限')
    const problem=e as {code?:number;response?:{status?:number}}
    if(problem.code===409 || problem.response?.status===409){
      await load()
      saveError.value+='。已重新读取，请核对后再提交。'
    }
  }
  finally{busy.value=false}
}
void load()
onBeforeUnmount(()=>++seq)
</script>

<template>
  <div class="work-split">
    <section class="work-paper">
      <header class="work-heading">
        <div><h2>{{leader?'经验审核':'我的投稿'}}</h2><small>{{leader?pending+' 条等待你审核':'仅自己和本组组长可查看稿件'}}</small></div>
        <button class="sk-btn sk-btn-primary" @click="compose()">提交经验</button>
      </header>
      <div class="work-filters">
        <button v-for="(text,key) in {all:'全部',PENDING:'待审核',RETURNED:'退回',PUBLISHED:'已发布'}" :key="key" :aria-pressed="filter===key" @click="filter=key">{{text}}</button>
        <button v-if="leader" :aria-pressed="filter==='mine'" @click="filter='mine'">我的</button>
        <input v-model="query" type="search" placeholder="症状、投稿人或编号" aria-label="搜索经验投稿"/>
        <button class="sk-btn" :disabled="busy || loading" @click="load">刷新</button>
      </div>
      <p v-if="draftError" class="work-error" role="alert">{{draftError}}</p>
      <p v-if="error" class="work-error" role="alert">{{error}}</p>
      <p v-else-if="loading" class="work-empty" role="status">正在读取投稿…</p>
      <p v-else-if="!filtered.length" class="work-empty">暂无符合条件的投稿</p>
      <div class="work-scroll">
        <button v-for="p in filtered" :key="p.id" :aria-pressed="selected?.id===p.id" class="work-entry" @click="selectedId=p.id">
          <span><b>#{{p.id}} · 第 {{p.revision}} 版</b><span class="work-badge" :class="{warm:p.state==='RETURNED',good:p.state==='PUBLISHED'}">{{stateNames[p.state]}}</span></span>
          <strong>{{p.symptom}}</strong><small>{{p.author}} · {{workTime(p.createdAt)}}</small>
        </button>
      </div>
    </section>
    <section class="work-paper">
      <template v-if="selected">
        <header class="work-heading work-light">
          <div><small>投稿 #{{selected.id}} · {{selected.author}} · {{workTime(selected.createdAt)}}</small>
            <h2>{{stateNames[selected.state]}} · 第 {{selected.revision}} 版</h2></div>
          <button v-if="selected.changeId" class="sk-btn" @click="router.push(workTarget('changes',selected.changeId))">CHG-{{selected.changeId}} ↗</button>
        </header>
        <div class="work-copy">
          <h3>故障现象</h3><p>{{selected.symptom}}</p>
          <h3>根因与处置方法</h3><p>{{selected.rootCause}}</p>
          <h3>验证过程与结果</h3><p>{{selected.verification}}</p>
          <div v-if="selected.reviewNote" class="work-callout">
            <strong>{{selected.reviewer}} · {{stateNames[selected.state]}} · {{workTime(selected.reviewedAt)}}</strong>
            <p>{{selected.reviewNote}}</p>
          </div>
          <div v-if="previous" class="work-callout">
            <button class="work-link" @click="show(previous.id)">查看上一版 #{{previous.id}}</button>
            <p>{{previous.reviewNote}}</p>
          </div>
          <small v-if="mine && selected.state==='PENDING'">等待其他组长审核。审核通过前，运维助手不会引用这条投稿。</small>
          <div class="work-actions">
            <template v-if="canReview">
              <button class="sk-btn sk-btn-primary" @click="choose('PUBLISH')">通过并发布</button>
              <button class="sk-btn" @click="choose('RETURN')">退回修订</button>
            </template>
            <button v-if="mine && selected.state==='PENDING'" class="sk-btn" @click="choose('WITHDRAW')">撤回投稿</button>
            <button v-if="nextRevision" class="sk-btn" @click="show(nextRevision.id)">查看修订版 #{{nextRevision.id}}</button>
            <button v-else-if="mine && selected.state==='RETURNED'" class="sk-btn sk-btn-primary" @click="compose(selected)">修订并重新提交</button>
            <button v-if="leader && selected.memoryId" class="sk-btn" @click="router.push({name:'memory',query:{memory:String(selected.memoryId)}})">查看团队经验 #{{selected.memoryId}} ↗</button>
          </div>
        </div>
      </template>
      <div v-else class="work-empty"><h3>把处理过的故障留给下一班</h3><p>可以从变更单或巡检结果开始，补充根因和验证依据。组长审核通过后，本组排查可引用这条经验。</p></div>
    </section>
    <el-dialog v-model="edit" :title="form.previousId?'修订团队经验':'提交团队经验'" width="min(620px,92vw)" append-to-body :close-on-click-modal="false">
      <form class="work-form" @submit.prevent="commit">
        <small>审核前仅投稿人和本组组长可见。通过后本组助手可引用，请先移除敏感信息。</small>
        <p v-if="form.previousId" class="work-callout">退回意见 · {{items.find(p=>p.id===form.previousId)?.reviewNote}}</p>
        <label>关联变更（可选）<select v-model="form.changeId" :disabled="!!form.previousId">
          <option :value="null">独立投稿</option>
          <option v-if="form.changeId&&!board.changes.some(c=>c.id===form.changeId)" :value="form.changeId">CHG-{{form.changeId}}</option>
          <option v-for="c in board.changes" :key="c.id" :value="c.id">CHG-{{c.id}} · {{c.title}}</option>
        </select></label>
        <label>故障现象<textarea v-model.trim="form.symptom" required rows="3" maxlength="2000" placeholder="可复现的现象和影响范围"/></label>
        <label>根因与处置方法<textarea v-model.trim="form.rootCause" required rows="4" maxlength="4000" placeholder="填写已核实的原因、解决方法和适用条件"/></label>
        <label>验证过程与结果<textarea v-model.trim="form.verification" required rows="3" maxlength="1000" placeholder="如何确认恢复，观察到了哪些变化"/></label>
        <p v-if="saveError" role="alert">{{saveError}}</p>
        <div class="work-actions"><button type="button" class="sk-btn" @click="edit=false">取消</button><button class="sk-btn sk-btn-primary" :disabled="busy || !form.symptom || !form.rootCause || !form.verification">提交审核</button></div>
      </form>
    </el-dialog>
    <el-dialog :close-on-click-modal="false" :model-value="!!decision" width="min(510px,92vw)" :title="'处理投稿 #'+selected?.id" append-to-body @update:model-value="decision=null">
      <form class="work-form" @submit.prevent="commit">
        <small v-if="decision==='PUBLISH'">请确认已核实根因、验证依据和脱敏情况。发布后将启用本组知识库中的新经验。</small>
        <p v-if="decision==='WITHDRAW'">撤回后停止本次审核，历史稿件仍会保留。</p>
        <label v-else>{{decision==='PUBLISH'?'审核依据':'需要补充或更正的内容'}}<textarea v-model.trim="reason" required maxlength="1000" rows="4"/></label>
        <p v-if="saveError" role="alert">{{saveError}}</p>
        <div class="work-actions"><button type="button" class="sk-btn" @click="decision=null">取消</button><button class="sk-btn sk-btn-primary" :disabled="busy || (decision!=='WITHDRAW'&&!reason)">{{decision==='PUBLISH'?'确认发布':decision==='RETURN'?'确认退回':'确认撤回'}}</button></div>
      </form>
    </el-dialog>
  </div>
</template>

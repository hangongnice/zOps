<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { toErrorText, unwrapResult } from '@/api/http'
import { getChange, updateChange, workTime, workTarget, type WorkBoard, type ChangeDetail, type ChangeAction } from '@/api/teamWork'
import { listHandoffs, type HandoffItem } from '@/api/handoff'
import { resolveAlert } from '@/api/alert'
import { resourceChat } from '@/utils/resourceChat'
import HandoffDetailDialog from '@/components/HandoffDetailDialog.vue'

const props=defineProps<{teamId:EntityId; id:number|string; board:WorkBoard}>()
const emit=defineEmits<{changed:[]}>()
const router=useRouter()
const detail=ref<ChangeDetail|null>(null)
const card=computed(()=>detail.value?.change)
const canWrite=computed(()=>props.board.role!=='READONLY')
const manage=computed(()=>props.board.role==='ADMIN'||props.board.me===card.value?.ownerId)
const active=computed(()=>card.value?.state==='OPEN')
const unresolved=computed(()=>card.value?.alertId && detail.value?.alertStatus && detail.value.alertStatus!=='resolved')
const loading=ref(false)
const busy=ref(false)
const error=ref('')
const note=ref('')
const target=ref<number>()
const handoffId=ref<number|null>(null)
const handoffOpen=ref(false)
const transfers=ref<HandoffItem[]>([])
type Action=ChangeAction|'RESOLVE'
const label:Record<Action,string>={CLAIM:'认领变更',ASSIGN:'转交负责人',RELEASE:'释放认领',NOTE:'记录进展',CLOSE:'完成变更',REOPEN:'重新打开',HANDOFF:'关联交接',RESOLVE:'标记告警恢复'}
const events:Record<string,string>={OPEN:'创建变更',CLAIM:'认领告警',ASSIGN:'负责人变更',RELEASE:'释放认领',NOTE:'处理进展',CLOSE:'完成变更',REOPEN:'重新打开',APPROVAL:'发起审批',REVIEW:'审批处理',EXECUTION:'执行结果',HANDOFF:'关联交接',ACCEPTED:'接手交接',REVIEWED:'完成复核',RESOLVED:'告警已恢复',KNOWLEDGE:'经验发布'}
const statuses:Record<string,string>={PENDING:'待审批',APPROVED:'已批准',REJECTED:'已拒绝',CANCELED:'已撤回',EXPIRED:'已过期',EXECUTING:'执行中',UNKNOWN:'结果未知'}
const action=ref<Action|null>(null)
const actionError=ref('')
const people=computed(()=>props.board.people.filter(p=>p.id!==card.value?.ownerId))
const needNote=computed(()=>!['RESOLVE','CLAIM','HANDOFF'].includes(action.value||''))
const needTarget=computed(()=>action.value==='HANDOFF'||action.value==='ASSIGN')
let seq=0
async function load(){
  const ticket=++seq
  loading.value=true
  error.value=''
  try{
    const data=await unwrapResult(getChange(props.teamId,props.id))
    if(seq===ticket)detail.value=data
  }catch(e){if(seq===ticket){detail.value=null;error.value=toErrorText(e,'无法加载变更单')}}
  finally{if(seq===ticket)loading.value=false}
}
async function start(kind:Action){
  if(!card.value || busy.value)return
  actionError.value='';target.value=undefined;note.value='';action.value=kind
  if(kind==='HANDOFF'){
    const ticket=seq
    busy.value=true
    transfers.value=[]
    try{
      const all=await unwrapResult(listHandoffs(props.teamId))
      if(seq===ticket)transfers.value=all.filter(h=>h.hostId===card.value?.hostId && h.teamId===props.teamId &&
        !detail.value?.steps.some(s=>s.kind==='HANDOFF' && s.refId===h.id))
    }catch(e){actionError.value=toErrorText(e,'无法加载交接记录')}
    finally{busy.value=false}
  }
}
async function confirmAction(){
  const item=card.value
  if(!item || busy.value || !action.value || (needNote.value&&!note.value.trim()) || (needTarget.value&&!target.value))return
  const ticket=seq
  busy.value=true
  actionError.value=''
  try{
    if(action.value==='RESOLVE'){
      if(item.alertId)await unwrapResult(resolveAlert(item.alertId))
    }else await unwrapResult(updateChange(props.teamId,item,action.value,note.value.trim(),target.value))
    if(ticket!==seq)return
    action.value=null
    emit('changed')
    await load()
  }catch(e){actionError.value=toErrorText(e,'更新失败，刷新后重试')
    const problem=e as {code?:number;response?:{status?:number}}
    if(problem.code===409 || problem.response?.status===409){
      await load()
      actionError.value+='。已重新读取，请核对后再提交。'
    }
  }
  finally{busy.value=false}
}
function diagnose(){
  if(!card.value || !canWrite.value)return
  void router.push(resourceChat({hostId:card.value.hostId},'请对这台主机做只读排查，核实异常并整理下一步与交接证据。关联团队变更 CHG-'+card.value.id+'。'))
}
onMounted(load)
onBeforeUnmount(()=>++seq)
</script>
<template>
  <section class="work-paper">
    <div v-if="error" class="work-error" role="alert">{{error}} <button class="sk-btn" @click="load">刷新</button></div>
    <p v-else-if="loading&&!detail" class="work-empty" role="status">正在读取变更…</p>
    <template v-else-if="card && detail">
      <header class="work-heading work-light">
        <div class="work-grow"><small>CHG-{{card.id}} · {{card.hostName}} · {{active?'进行中':'已完成'}}</small>
          <h2>{{card.title}}</h2>
          <small>负责人 · {{card.ownerName||'待认领'}}<template v-if="card.alertId">　告警 #{{card.alertId}} · {{unresolved?'未恢复':detail.alertStatus==='resolved'?'已恢复':'记录不可用'}}</template></small>
        </div>
        <div class="work-actions">
          <button v-if="canWrite && active && manage && card.ownerId" class="work-link" @click="start('RELEASE')">释放认领</button>
          <button class="sk-btn" :disabled="loading||busy" @click="load();emit('changed')">刷新</button>
        </div>
      </header>
      <div v-if="canWrite" class="work-actions work-pad">
        <template v-if="active">
          <button v-if="!card.ownerId" class="sk-btn sk-btn-primary" @click="start('CLAIM')">认领变更</button>
          <button v-else class="sk-btn sk-btn-primary" @click="start('NOTE')">记录进展</button>
          <button v-if="manage && people.length" class="sk-btn" @click="start('ASSIGN')">转交</button>

          <button class="sk-btn" @click="diagnose">单机排查</button>
          <button class="sk-btn" @click="router.push({name:'approvals',query:{fromChange:String(card.id)}})">发起审批</button>
          <button v-if="manage && unresolved" class="sk-btn" @click="start('RESOLVE')">标记告警恢复</button>
          <button v-else-if="manage" class="sk-btn" @click="start('CLOSE')">完成变更</button>
        </template>
        <button v-else-if="manage" class="sk-btn" @click="start('REOPEN')">重新打开</button>
        <button v-if="active && manage" class="work-link" @click="start('HANDOFF')">关联交接</button>
        <button class="work-link" @click="router.push(workTarget('knowledge',card.id,{compose:'1'}))">投稿经验</button>
      </div>
      <div class="work-history">
        <h3>处理时间线</h3>
        <article v-for="(step,i) in detail.steps" :key="i">
          <div><strong>{{events[step.kind]||step.kind}}</strong><span>{{step.actor}}</span><time>{{workTime(step.at)}}</time></div>
          <p v-if="step.note">{{['APPROVAL','REVIEW'].includes(step.kind)?(statuses[step.note]||step.note):step.note}}</p>
          <button v-if="step.kind==='APPROVAL' && step.refId" class="work-link" @click="router.push({name:'approvals',query:{approval:String(step.refId)}})">查看申请 #{{step.refId}} ↗</button>
          <button v-if="step.auditId" class="work-link" @click="router.push({name:'audit',query:{auditId:String(step.auditId)}})">查看执行审计 #{{step.auditId}} ↗</button>
          <small v-else-if="step.kind==='EXECUTION'">暂无关联审计，请人工核对。</small>
          <button v-if="step.kind==='HANDOFF'" class="work-link" @click="handoffId=step.refId;handoffOpen=true">查看交接 #{{step.refId}} ↗</button>
          <button v-if="step.kind==='KNOWLEDGE' && step.refId && board.role==='ADMIN'" class="work-link" @click="router.push({name:'memory',query:{memory:String(step.refId)}})">团队经验 #{{step.refId}} ↗</button>
        </article>
      </div>
      <HandoffDetailDialog v-model="handoffOpen" :handoff-id="handoffId" @changed="load"/>
      <el-dialog :model-value="!!action" :title="action ? label[action] : ''" width="min(530px,92vw)" :close-on-click-modal="false" append-to-body @update:model-value="action=null">
        <form v-if="action" class="work-form" @submit.prevent="confirmAction">
          <b>CHG-{{card.id}} · {{card.title}}</b>
          <small v-if="action==='RESOLVE'">确认已核实恢复。此操作只更新告警，完成变更还需要填写验证结论。</small>
          <small v-if="action==='RELEASE'">释放后将回到待认领队列，已记录的进展不会丢失。</small>
          <label v-if="action==='ASSIGN'">交给谁<select v-model="target" required><option :value="undefined" disabled>选择本组接手人</option>
            <option v-for="p in people" :key="p.id" :value="p.id">{{p.nickname}} · {{p.username}}</option></select></label>
          <label v-if="action==='HANDOFF'">本组同一主机的交接记录<select v-model="target" required>
            <option :value="undefined" disabled>{{busy?'正在读取…':transfers.length?'选择交接记录':'暂无可选记录，请先从诊断报告发起交接'}}</option>
            <option v-for="h in transfers" :key="h.id" :value="h.id">#{{h.id}} {{h.senderName}} → {{h.recipientName}} · {{workTime(h.createdAt)}}</option>
          </select></label>
          <label v-if="needNote">{{action==='CLOSE'?'验证结果和完成说明':action==='NOTE'?'处理进展与下一步':'原因与下一步'}}
            <textarea v-model.trim="note" required :maxlength="action==='ASSIGN'||action==='RELEASE'?800:1000" rows="4" placeholder="本组成员可见，请勿填写密钥或原始日志。"/></label>
          <p v-if="actionError" role="alert">{{actionError}}</p>
          <div class="work-actions"><button type="button" class="sk-btn" :disabled="busy" @click="action=null">取消</button>
            <button class="sk-btn sk-btn-primary" :disabled="busy || (needNote&&!note) || (needTarget&&!target)">{{label[action]}}</button></div>
        </form>
      </el-dialog>
    </template>
  </section>
</template>

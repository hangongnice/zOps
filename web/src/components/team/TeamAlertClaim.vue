<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useActiveTeam } from '@/composables/useActiveTeam'
import type { AlertItem } from '@/api/alert'
import { getBoard, openChange, workTarget, type WorkBoard } from '@/api/teamWork'
import { toErrorText } from '@/api/http'
const props=defineProps<{alert:AlertItem}>()
const router=useRouter()
const {activeTeamId}=useActiveTeam()
const board=ref<WorkBoard|null>(null)
const busy=ref(false)
const error=ref('')
const match=computed(()=>!!activeTeamId.value && props.alert.teamId===activeTeamId.value)
const card=computed(()=>board.value?.changes.find(c=>c.alertId===props.alert.id))
let seq=0
async function refresh(claim=false){
  const token=++seq, team=activeTeamId.value, alert=props.alert
  board.value=null
  busy.value=false
  error.value=''
  if(!team || !match.value)return
  busy.value=true
  try{
    if(claim){
      const result=await openChange(team,{hostId:alert.hostId,alertId:alert.id})
      if(token!==seq)return
      if(result.code!==0)throw new Error(result.message)
    }
    const result=await getBoard(team)
    if(token!==seq)return
    if(result.code!==0)throw new Error(result.message)
    board.value=result.data
  }catch(e){if(token===seq)error.value=toErrorText(e,'读取认领状态失败')}
  finally{if(token===seq)busy.value=false}
}
watch([activeTeamId,()=>props.alert.id,()=>props.alert.status],()=>refresh(),{immediate:true})
onBeforeUnmount(()=>++seq)
</script>
<template>
  <section class="claim-box" aria-label="团队认领">
    <span v-if="!match">该告警属于其他团队，请先切换到对应团队。</span>
    <span v-else-if="busy" role="status">正在更新认领状态…</span>
    <template v-else-if="error"><span role="alert">{{ error }}</span><button class="sk-btn" @click="refresh()">刷新</button></template>
    <template v-else-if="card">
      <b>{{ card.state==='CLOSED' ? '已完成' : card.ownerName ? '负责人 · '+card.ownerName : '待认领' }}</b>
      <button class="sk-btn" @click="router.push(workTarget('changes',card.id))">跟踪 CHG-{{ card.id }} →</button>
    </template>
    <template v-else-if="alert.status!=='resolved' && board">
      <span>尚未认领 · 确认告警不会分配负责人</span>
      <button v-if="alert.canOperate && board.role!=='READONLY'" class="sk-btn sk-btn-primary" @click="refresh(true)">认领告警</button>
    </template>
    <span v-else>无关联变更记录</span>
  </section>
</template>
<style scoped>
.claim-box{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;padding:13px 16px;margin-bottom:12px;background:var(--accent-soft);border:1px solid var(--accent-border);border-radius:12px;font-size:13px;color:var(--text)}
</style>

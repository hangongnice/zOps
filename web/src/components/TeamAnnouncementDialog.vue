<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { computed, onMounted, ref } from 'vue'
import { getTeamDetail, type Team, type TeamMember } from '@/api/team'
import { managed, publish, receipts, respond, revoke, type Post, type Receipt } from '@/api/teamInbox'
import { toErrorText } from '@/api/http'
import { ElMessage } from '@/plugins/element-plus'
import { newRequestId } from '@/utils/requestId'
const props = defineProps<{ teams:Team[]; initial:number; mode:'write'|'manage'|'open'; postId?:EntityId }>()
const emit = defineEmits<{ close:[]; changed:[] }>()
const dialog = ref<HTMLDialogElement>()
const team = ref(props.initial)
const busy = ref(false)
const error = ref('')
const title = ref('')
const content = ref('')
const required = ref(false)
const all = ref(true)
const members = ref<TeamMember[]>([])
const chosen = ref<number[]>([])
const posts = ref<Post[]>([])
const more = ref(false)
const post = ref<Post>()
const rows = ref<Receipt[]>([])
const active = computed(()=>rows.value.filter(r=>r.active))
const count = computed(()=>all.value ? members.value.length : chosen.value.length)
// 响应丢失时服务端可能已提交。一次编辑窗口内按实际提交内容复用请求编号。
const attempts = new Map<string, string>()
function close() {
  if (busy.value) return
  if (props.mode==='write' && (title.value || content.value) && !window.confirm('放弃未发布的公告？')) return
  emit('close')
}
async function run(fn:()=>Promise<void>) {
  if (busy.value) return
  busy.value=true
  error.value=''
  try { await fn() }
  catch(e) { if(e!=='cancel' && e!=='close') error.value=toErrorText(e,'操作失败，请重试') }
  finally { busy.value=false }
}
async function list(append=false) {
  const result=await managed(team.value,append ? posts.value.at(-1)?.id : undefined)
  if(result.code!==0) throw Error(result.message)
  posts.value=append ? [...posts.value,...result.data] : result.data
  more.value=result.data.length===50
}
async function read(action:'open'|'confirm') {
  const result=await respond(team.value,props.postId!,action)
  if(result.code!==0) { post.value=undefined; throw Error(result.message) }
  post.value=result.data
  emit('changed')
}
function load() {
  void run(async()=>{
    chosen.value=[]; members.value=[]; rows.value=[]; posts.value=[]; post.value=undefined
    if(props.mode==='open') return read('open')
    if(props.mode==='manage') return list()
    const r=await getTeamDetail(team.value)
    if(r.code!==0) throw Error(r.message)
    members.value=r.data.members
  })
}
function send() {
  void run(async()=>{
    const name=props.teams.find(t=>t.id===team.value)?.name
    if (!window.confirm('向「'+name+'」的 '+count.value+' 人发布公告'+(required.value?'并要求确认':'')+'？')) return
    const recipients = all.value ? null : [...chosen.value].sort((a, b) => a - b)
    const draft = { title: title.value, content: content.value, requiredAck: required.value, recipients }
    const signature = JSON.stringify([team.value, draft])
    const requestId = attempts.get(signature) ?? newRequestId()
    attempts.set(signature, requestId)
    const result = await publish(team.value, { ...draft, requestId })
    if(result.code!==0) throw Error(result.message)
    ElMessage.success('公告已发送给 '+result.data.sent+' 人')
    emit('changed'); emit('close')
  })
}
function details(p:Post) {
  void run(async()=>{
    post.value=undefined; rows.value=[]
    const result=await receipts(team.value,p.id)
    if(result.code!==0) throw Error(result.message)
    post.value=p; rows.value=result.data
  })
}
function withdraw(p:Post) {
  if(!window.confirm('撤回「'+p.title+'」？所有收件人将无法继续查看和确认。')) return
  void run(async()=>{
    const r=await revoke(team.value,p.id)
    if(r.code!==0) throw Error(r.message)
    post.value=undefined; emit('changed'); await list()
  })
}
onMounted(()=>{ dialog.value?.showModal(); load() })
</script>
<template>
  <dialog ref="dialog" aria-labelledby="team-post-heading" @cancel.prevent="close">
    <header><h2 id="team-post-heading">{{ mode==='write'?'发布团队公告':mode==='manage'?'公告与回执':'团队公告' }}</h2>
      <button class="sk-btn" :disabled="busy" @click="close">关闭</button></header>
    <label v-if="mode!=='open'">所属团队
      <select v-model="team" :disabled="busy" @change="load"><option v-for="t in teams" :key="t.id" :value="t.id">{{ t.name }}</option></select>
    </label>
    <p v-else>{{ teams.find(t=>t.id===team)?.name }}</p>
    <p v-if="error" role="alert">{{ error }} <button class="sk-btn" @click="load">重新加载</button></p>
    <p v-if="busy" role="status">处理中…</p>
    <form v-if="mode==='write'" @submit.prevent="send">
      <fieldset :disabled="busy">
        <label>公告标题<input v-model.trim="title" maxlength="120" required></label>
        <label>公告正文<textarea v-model.trim="content" rows="6" maxlength="5000" required /></label>
        <label><input v-model="all" type="checkbox"> 全体成员（{{ members.length }} 人）</label>
        <div v-if="!all" class="people">
          <label v-for="m in members" :key="m.userId"><input v-model="chosen" type="checkbox" :value="m.userId"> {{ m.nickname || m.username }} · {{ m.username }}</label>
        </div>
        <label><input v-model="required" type="checkbox"> 要求成员确认收到</label>
        <button class="sk-btn sk-btn-primary" :disabled="!title || !content || !count">发布给 {{ count }} 人</button>
      </fieldset>
    </form>
    <template v-if="mode==='manage' && !post">
      <p v-if="!busy && !posts.length">暂无已发布的团队公告</p>
      <article v-for="p in posts" :key="p.id">
        <strong>{{ p.title }}</strong><small>{{ new Date(p.createdAt).toLocaleString() }} · {{ p.revoked?'已撤回':p.requiredAck?'要求确认':'普通公告' }}</small>
        <button class="sk-btn" :disabled="busy" @click="details(p)">查看回执</button>
        <button v-if="!p.revoked" class="sk-btn sk-btn-danger" :disabled="busy" @click="withdraw(p)">撤回</button>
      </article>
      <button v-if="more" class="sk-btn" :disabled="busy" @click="run(()=>list(true))">加载更多</button>
    </template>
    <section v-if="post">
      <h3>{{ post.title }}</h3><p>{{ post.revoked?'已撤回':post.content }}</p>
      <template v-if="mode==='manage'">
        <button class="sk-btn" @click="post=undefined">返回公告列表</button>
        <p>已打开 {{ active.filter(r=>r.openedAt).length }}/{{ active.length }} · 已失效 {{ rows.length-active.length }}
          <span v-if="post.requiredAck"> · 已确认 {{ active.filter(r=>r.confirmedAt).length }}/{{ active.length }}</span></p>
        <article v-for="(r,i) in rows" :key="i">{{ r.name || '已注销' }} · {{ r.active?'':'已失效 · ' }}{{ r.openedAt?'已打开':'未打开' }}
          <span v-if="post.requiredAck"> · {{ r.confirmedAt?'已确认 '+new Date(r.confirmedAt).toLocaleString():'未确认' }}</span></article>
      </template>
      <button v-else-if="post.requiredAck" class="sk-btn sk-btn-primary" :disabled="busy || post.confirmed" @click="run(()=>read('confirm'))">{{ post.confirmed?'已确认收到':'确认收到' }}</button>
    </section>
  </dialog>
</template>
<style scoped>
dialog{width:min(560px,94vw);max-height:85dvh;box-sizing:border-box;padding:24px;border:1px solid var(--card-border);background:var(--bg-card);color:var(--text);border-radius:16px;overflow-wrap:anywhere}
dialog::backdrop{background:#10182866}
header{display:flex;justify-content:space-between;align-items:center;margin-bottom:16px}
h2{font-size:19px;margin:0}
fieldset{border:0;margin:0;padding:0;min-width:0}
label,small{display:block;margin:12px 0}
select,textarea,input:not([type=checkbox]){display:block;width:100%;box-sizing:border-box;padding:10px;border-radius:8px;border:1px solid var(--card-border);background:var(--bg-subtle);color:inherit;margin-top:6px;font:inherit}
article{padding:12px 0;border-bottom:1px solid var(--card-border)}
button{margin-right:6px}
p{white-space:pre-wrap;line-height:1.75}
.people{max-height:180px;overflow:auto}
</style>

<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { toErrorText } from '@/api/http'
import { computed, watch, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import {
  getNotificationPage,
  markNotificationsRead,
  markAllRead,
  deleteNotification,

  type NotificationItem,
} from '@/api/notification'
import { useRouter } from 'vue-router'
import { broadcastNotice, revokeAnnouncement } from '@/api/notice'
import { tasks } from '@/api/teamInbox'
import AnnounceDialog from '@/components/AnnounceDialog.vue'
import TeamAnnouncementDialog from '@/components/TeamAnnouncementDialog.vue'
import { getMyTeams, type Team } from '@/api/team'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'
import HandoffDetailDialog from '@/components/HandoffDetailDialog.vue'
import NotificationInbox from '@/components/NotificationInbox.vue'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const loadError = ref('')

const { personal } = useEdition()
const router = useRouter()
const { activeTeamId, setActiveTeam } = useActiveTeam()
const teams=ref<Team[]>([])
const managers=computed(()=>teams.value.filter(t=>t.myRole==='ADMIN'))
const mode=ref<'全部消息'|'待我处理'|'团队公告'>('全部消息')
const taskMode=computed(()=>mode.value==='待我处理')
const taskTotal=ref<number>()
const scope=ref(0)
const category=ref('')
const search=ref('')
const keyword=ref('')
const onlyUnread=ref(false)
const remote=ref(false)
const through=ref<EntityId>()
const matched=ref(0)
const arrived=ref(false)
const teamError=ref(false)
const labels:Record<string,string>={COMMAND:'命令审批',QUOTA:'额度申请',HANDOFF:'诊断交接',CHANGE:'变更单',KNOWLEDGE:'知识投稿',INVITE:'团队邀请',POST:'公告确认',VM:'虚拟机'}
const filters=computed(()=>({
  teamId:scope.value>0?scope.value:undefined,scope:scope.value===-1?'personal':undefined,
  category:mode.value==='团队公告'?'announcement':category.value||undefined,
  q:keyword.value||undefined,unreadOnly:onlyUnread.value||undefined
}))
const modal=ref<{mode:'write'|'manage'|'open';team:number;id?:EntityId}>()
const platform=ref(false)
const publishing=ref(false)
function manage(mode:'write'|'manage') {
  const team=managers.value.find(t=>t.id===scope.value)??managers.value[0]
  if(team) modal.value={mode,team:team.id}
}
async function submit(payload:{title:string;content:string}){
  if(publishing.value || !window.confirm('向全站账号发布公告？'))return
  publishing.value=true
  try{
    const r=await broadcastNotice(payload.title,payload.content)
    if(r.code!==0)throw Error(r.message)
    platform.value=false
    ElMessage.success('已发送给 '+r.data.sent+' 个账号')
    changed()
  }catch(e){ElMessage.error(toErrorText(e,'请核实发布结果后再重试'))}
  finally{publishing.value=false}
}
async function withdraw(item:NotificationItem){
  if(!window.confirm('撤回全站公告「'+item.title+'」？'))return
  try{
    const r=await revokeAnnouncement(item.id)
    if(r.code!==0)throw Error(r.message)
    changed()
  }catch(e){ElMessage.error(toErrorText(e,'撤回失败'))}
}
function changed(){
  window.dispatchEvent(new Event('notices-updated'))
  void load()
}
function action(item:NotificationItem){
  if(item.refType && labels[item.refType])return item.refType
  if(item.sourceType==='INVITE')return 'INVITE'
  if(item.sourceType==='DEPLOY_GRANT')return auth.admin?'DEPLOY':item.title==='部署权限已批准'?'CHAT':''
  if(item.sourceType==='TEAM_APPROVAL'){
    if(item.title.includes('虚拟机'))return item.title.includes('申请')?'QUOTA':'VM'
    return 'COMMAND'
  }
  if(item.sourceType==='TEAM_WORK'){
    if(/^投稿 #/.test(item.content))return 'KNOWLEDGE'
    if(/^请在团队总览的变更追踪中查看 CHG-/.test(item.content))return 'CHANGE'
  }
  return ''
}
async function openTeamItem(item:NotificationItem){
  const kind=action(item)
  try{
    if(kind==='POST' && item.teamId && item.refId){
      modal.value={mode:'open',team:item.teamId,id:item.refId}
      return
    }
    if(kind==='INVITE'){await router.push({name:'teams',query:{invitation:item.refId}});return}
    if(kind==='DEPLOY'){await router.push({name:'approvals'});return}
    if(kind==='CHAT'){await router.push({name:'diagnose',query:{new:String(Date.now())}});return}
    if(!item.teamId)return
    if(activeTeamId.value!==item.teamId && !window.confirm('切换到「'+item.teamName+'」并查看'+labels[kind]+'？'))return
    const membership=await getMyTeams()
    if(membership.code!==0 || !membership.data?.some(t=>t.id===item.teamId)){
      changed()
      throw Error('已无法访问该团队')
    }
    setActiveTeam(item.teamId)
    if(kind==='VM'){await router.push({name:'vms'});return}
    if(kind==='COMMAND'||kind==='QUOTA'){
      const id=item.refId??(kind==='COMMAND'?item.title.match(/#T(\d+)$/)?.[1]:undefined)
      await router.push({name:'approvals',query:kind==='QUOTA'?{quotaRequest:id||'all'}:{approval:id}})
    }else if(kind==='KNOWLEDGE'||kind==='CHANGE'){
      const id=item.refId??item.content.match(/^(?:投稿 #|请在团队总览的变更追踪中查看 CHG-)(\d+)/)?.[1]
      await router.push({name:'team-overview',query:kind==='KNOWLEDGE'?{panel:'knowledge',proposal:id}:{panel:'changes',change:id}})
    }
  }catch(e){ElMessage.error(toErrorText(e,'读取团队范围失败'))}
}
const taskCursor=ref<string>()
const taskItems=ref<NotificationItem[]>([])
const shown=computed(()=>taskMode.value?taskItems.value:notifications.value)
let taskVersion=0
async function loadTasks(more=false){
  const version=++taskVersion
  const visible=taskMode.value
  if(visible) loading.value=true
  try{
    const r=await tasks(scope.value>0?scope.value:undefined,visible?category.value||undefined:undefined,more?taskCursor.value:undefined)
    if(version!==taskVersion)return
    if(r.code!==0)throw Error(r.message)
    taskTotal.value=r.data.total
    if(!visible)return
    const current=more?taskItems.value:[]
    const rows=r.data.items.map((t,i):NotificationItem=>({
      id:-(current.length+i+1),read:true,scope:'TEAM',teamId:t.teamId,teamName:t.teamName,type:t.kind==='HANDOFF'?'HANDOFF':'TEAM',
      title:labels[t.kind]+' #'+t.refId,content:t.label+' · '+t.teamName,refId:t.refId,refType:t.kind,
      handoffId:t.kind==='HANDOFF'?t.refId:null,taskLabel:t.label,createdAt:t.createdAt
    }))
    taskItems.value=[...current,...rows]
    taskCursor.value=r.data.nextCursor
    loadError.value=''
  }catch(e){
    if(version!==taskVersion)return
    taskTotal.value=undefined
    if(visible) loadError.value=toErrorText(e,'待办加载失败，请重试')
  }finally{if(visible && version===taskVersion)loading.value=false}
}
async function fetchTeams(){
  try{
    const r=await getMyTeams()
    if(r.code!==0)throw Error(r.message)
    teams.value=r.data
    teamError.value=false
  }catch{teams.value=[];teamError.value=true}
}
let debounce:number
watch(search,()=>{clearTimeout(debounce);debounce=window.setTimeout(()=>{keyword.value=search.value.trim()},300)})
watch([mode,scope,category,keyword,onlyUnread],()=>{
  notifications.value=[];taskItems.value=[];nextBeforeId.value=null;taskCursor.value=undefined
  loadError.value='';through.value=undefined;matched.value=0
  void load()
})
function selectTab(name:typeof mode.value){
  mode.value=name;category.value='';keyword.value='';search.value='';onlyUnread.value=false
  if(scope.value<0)scope.value=0
}
const loading = ref(false)
const notifications = ref<NotificationItem[]>([])
// 写操作在途时锁住所有按钮：重复点击会并发打同一个接口，互相覆盖结果。
const pendingIds = ref<EntityId[]>([])
const markingAll = ref(false)
const busy = computed(
  () => loading.value || markingAll.value || pendingIds.value.length > 0,
)

const unreadCount = ref(0)
const nextBeforeId = ref<EntityId | null>(null)
let loadVersion = 0
let hasOlderPages = false
async function load(beforeId?: EntityId) {
  const version = ++loadVersion
  arrived.value=false
  if (beforeId==null) {
    void fetchTeams()
    if(taskMode.value) {
      void getNotificationPage().then(r=>{ if(version===loadVersion && r.code===0) unreadCount.value=r.data.unreadCount }).catch(()=>{})
      return loadTasks()
    }
    if(remote.value) void loadTasks()
  }
  loading.value = true
  try {
    const resp = remote.value ? await getNotificationPage(beforeId,filters.value) : await getNotificationPage(beforeId)
    if (version !== loadVersion) return
    if (resp.code !== 0) {
      loadError.value = resp.message || '通知加载失败，请重试'
      return
    }
    loadError.value = ''
    if (!remote.value && resp.data.matchedUnreadCount!=null) {
      remote.value=true
      void loadTasks()
    }
    if(beforeId==null) through.value=resp.data.throughId
    matched.value=resp.data.matchedUnreadCount??0
    const next = resp.data.items
    if (beforeId != null) hasOlderPages = true
    const keepMore = !remote.value && beforeId == null && hasOlderPages
    const merged = beforeId == null ? [...next, ...(keepMore ? notifications.value : [])] : [...notifications.value, ...next]
    const seen = new Set<EntityId>()
    notifications.value = merged.filter(item => !seen.has(item.id) && !!seen.add(item.id))
    if (!keepMore) nextBeforeId.value = resp.data.nextBeforeId
    unreadCount.value = resp.data.unreadCount
  } catch (e) {
    if (version === loadVersion) loadError.value = toErrorText(e, '通知加载失败，请重试')
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

/**
 * 写操作统一口径：http 层会把带 body 的 HTTP 403/500 还原成正常响应，
 * 只有 code === 0 才算成功；失败时保留原记录，并把后端的中文原因给用户看。
 */
function failureText(resp: { message?: string }, fallback: string): string {
  return resp.message?.trim() || fallback
}

async function markRead(id: EntityId) {
  if (busy.value) return
  pendingIds.value = [...pendingIds.value, id]
  try {
    const resp = await markNotificationsRead({ notificationIds: [id] })
    if (resp.code !== 0) {
      ElMessage.error(failureText(resp, '标记失败'))
      return
    }
    notifications.value = notifications.value.map(i=>i.id === id ? {...i,read:true} : i)
    window.dispatchEvent(new Event('notices-updated'))
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '标记失败'))
  } finally {
    pendingIds.value = pendingIds.value.filter((x) => x !== id)
  }
}

async function markAllAsRead() {
  if (busy.value) return
  markingAll.value = true
  try {
    if(remote.value && (!through.value || !window.confirm('将当前范围内的 '+matched.value+' 条未读消息标为已读？待办不受影响。')))return
    const resp = remote.value ? await markAllRead(through.value,filters.value) : await markAllRead()
    if (resp.code !== 0) {
      ElMessage.error(failureText(resp, '标记失败'))
      return
    }
    window.dispatchEvent(new Event('notices-updated'))
    if(!remote.value) notifications.value = notifications.value.map(item=>({...item,read:true}))
    ElMessage.success('已全部标为已读')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '标记失败'))
  } finally {
    markingAll.value = false
  }
}

async function deleteItem(id: EntityId) {
  if (busy.value) return
  pendingIds.value = [...pendingIds.value, id]
  try {
    const resp = await deleteNotification(id)
    if (resp.code !== 0) {
      ElMessage.error(failureText(resp, '删除失败'))
      return
    }
    window.dispatchEvent(new Event('notices-updated'))
    notifications.value = notifications.value.filter(item=>item.id !== id)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  } finally {
    pendingIds.value = pendingIds.value.filter((x) => x !== id)
  }
}

const handoffOpen = ref(false)
const handoffId = ref<EntityId | null>(null)
function openHandoff(id: EntityId) { handoffId.value = id; handoffOpen.value = true }
let active=false
let timer:number
function incoming(){
  arrived.value=true
  if(remote.value && !taskMode.value) void loadTasks()
}
function refresh(){
  if(!document.hidden && !busy.value && !modal.value && !handoffOpen.value && !platform.value) void load()
}
function enter(){
  if(active)return
  active=true
  void load()
  window.addEventListener('inbox-arrived',incoming)
  window.addEventListener('focus',refresh)
  timer=window.setInterval(()=>{
    if(!taskMode.value && nextBeforeId.value!==null && notifications.value.length>50) {
      arrived.value=true
      return
    }
    refresh()
  },30000)
}
function leave(){
  active=false
  ++loadVersion; ++taskVersion
  window.clearInterval(timer);window.clearTimeout(debounce)
  window.removeEventListener('inbox-arrived',incoming)
  window.removeEventListener('focus',refresh)
  modal.value=undefined;handoffOpen.value=false
}
onMounted(enter)
onActivated(enter)
onDeactivated(leave)
onBeforeUnmount(leave)
</script>

<template>
  <NotificationInbox title="消息中心" :remote="remote" :items="shown" :unread="unreadCount" :loading="loading" :error="loadError" :more="taskMode ? !!taskCursor : nextBeforeId != null" :team-filters="!personal" :security-link="!personal && auth.admin" @retry="load()">
    <template #navigation v-if="remote">
      <nav class="inbox-nav" aria-label="消息分类">
        <button v-for="name in (['全部消息','待我处理','团队公告'] as const)" :key="name" class="sk-btn" :class="{'sk-btn-primary':mode===name}" :aria-pressed="mode===name" @click="selectTab(name)">
          {{ name }} {{ name==='待我处理' ? taskTotal ?? '暂不可用' : '' }}
        </button>
        <select v-model="scope" aria-label="团队范围">
          <option :value="0">全部团队</option>
          <option v-if="!taskMode" :value="-1">无团队消息</option>
          <option v-for="t in teams" :key="t.id" :value="t.id">{{ t.name }}</option>
        </select>
        <button v-if="teamError" class="sk-btn" @click="fetchTeams">团队加载失败，重试</button>
        <button v-if="arrived" class="sk-btn" @click="load()">有新消息，点击更新</button>
      </nav>
    </template>
    <template #filters v-if="remote">
      <div class="inbox-nav inbox-search">
        <select v-if="taskMode" v-model="category" aria-label="待办类型">
          <option value="">全部待办</option>
          <option v-for="key in Object.keys(labels).filter(k=>k!=='VM')" :key="key" :value="key">{{ labels[key] }}</option>
        </select>
        <template v-else>
          <select v-if="mode==='全部消息'" v-model="category" aria-label="消息类型">
            <option value="">全部类型</option>
            <option v-for="(label,key) in {approval:'审批与额度',handoff:'诊断交接',work:'变更与知识',invite:'团队邀请',alert:'告警',announcement:'公告',other:'其他'}" :key="key" :value="key">{{ label }}</option>
          </select>
          <label><input type="checkbox" v-model="onlyUnread"> 只看未读 · {{ matched }}</label>
          <input v-model="search" maxlength="120" type="search" placeholder="搜索消息标题" aria-label="搜索消息标题">
        </template>
      </div>
    </template>
    <template #tools>
      <button v-if="managers.length" class="sk-btn sk-btn-primary" @click="manage('write')">发布团队公告</button>
      <button v-if="managers.length" class="sk-btn" @click="manage('manage')">公告回执</button>
      <button v-if="auth.admin" class="sk-btn" @click="platform=true">发布全站公告</button>
      <button v-if="!taskMode" type="button" class="sk-btn sk-btn-ghost" :disabled="busy || (remote ? !matched : !unreadCount)" @click="markAllAsRead">
        {{ remote && (scope || category || keyword || onlyUnread || mode==='团队公告') ? '当前筛选标为已读' : '全部标为已读' }}
      </button>
      <button class="sk-btn" :disabled="busy" @click="load()">刷新</button>
    </template>
    <template #more>
      <button v-if="taskMode ? taskCursor : nextBeforeId != null" class="sk-btn" :disabled="busy" @click="taskMode ? loadTasks(true) : load(nextBeforeId!)">加载更多</button>
    </template>
    <template #handoff="{ item }">
      <section class="handoff-summary">
        <header><span>诊断交接</span><code>#{{ item.handoffId }}</code></header>
        <p>查看交接记录中的诊断结论、证据与后续处理建议。</p>
        <button type="button" class="sk-btn sk-btn-primary" @click="openHandoff(item.handoffId!)">查看交接</button>
      </section>
    </template>
    <template #quick-actions="{ item }">
      <button v-if="action(item) && !item.handoffId" class="sk-btn sk-btn-primary" @click="openTeamItem(item)">{{ action(item)==='POST'?'查看公告':action(item)==='INVITE'?'查看邀请':action(item)==='CHAT'?'去对话':'查看单据' }}</button>
      <button v-if="auth.admin && item.canRevoke" class="sk-btn sk-btn-danger" @click="withdraw(item)">撤回全站公告</button>
      <button v-if="!item.read" type="button" class="sk-btn sk-btn-ghost" :disabled="busy" @click="markRead(item.id)">
        <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20 6 9 17l-5-5" /></svg>
        标为已读
      </button>
      <button v-if="!taskMode" type="button" class="sk-btn sk-btn-danger" :disabled="busy" @click="deleteItem(item.id)">
        <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 6h18" /><path d="M8 6V4a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v2" /><path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6" /></svg>
        删除
      </button>
    </template>
  </NotificationInbox>
  <AnnounceDialog v-if="platform" :open="platform" :busy="publishing" @submit="submit" @close="platform=false" />
  <TeamAnnouncementDialog v-if="modal" :mode="modal.mode" :initial="modal.team" :post-id="modal.id" :teams="modal.mode==='open'?teams:managers" @changed="changed" @close="modal=undefined"/>
  <HandoffDetailDialog v-model="handoffOpen" :handoff-id="handoffId" @changed="load()" />
</template>

<style scoped>
.inbox-nav {display:flex;align-items:center;flex-wrap:wrap;gap:8px;min-width:0}
.inbox-nav select,.inbox-nav input[type=search]{max-width:100%;min-width:0;background:var(--bg-card);color:var(--text);padding:8px 10px;border-radius:8px;border:1px solid var(--card-border);font:inherit}
.inbox-nav select{max-width:min(100%,260px)}
.inbox-search {padding:12px;border-bottom:1px solid var(--card-border);font-size:13px}
.inbox-search input[type=search]{width:100%}
.inbox-search label {margin-left:auto}
.handoff-summary { padding: 16px 18px; border: 1px solid var(--accent-border); border-radius: 8px; background: var(--bg-subtle); }
.handoff-summary header { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
.handoff-summary header span { padding: 3px 8px; border-radius: var(--r-pill); background: var(--accent-soft); color: var(--accent); font-size: 12px; font-weight: 600; }
.handoff-summary code { color: var(--text-muted); font-family: var(--font-mono); font-size: 13px; }
.handoff-summary p { margin: 12px 0 16px; color: var(--text-muted); font-size: 13px; line-height: 1.7; }
</style>

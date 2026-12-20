<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useAuthStore } from '@/stores/auth'
import { getAlertPush, saveAlertPush, type PushPriority, type PushRoute, type PushSettings } from '@/api/alertPush'
import type { GatewayProvider } from '@/api/messageGateway'
import { toErrorText } from '@/api/http'
import PanelState from '@/components/panel/PanelState.vue'

const auth = useAuthStore()
const levels: {key: PushPriority; label: string}[] = [
  {key:'P0', label:'紧急'}, {key:'P1', label:'严重'}, {key:'P2', label:'警告'}, {key:'P3', label:'提示'},
]
const labels: Record<GatewayProvider,string> = {weixin:'个人微信', feishu:'飞书', qq:'QQ Bot'}
const statusLabels: Record<string,string> = {
  PENDING:'已排队', QUEUED:'已排队', WAITING:'等待重试', SENDING:'正在投递', SENT:'平台已接收', DELIVERED:'平台已接收',
  BLOCKED:'已阻止', FAILED:'投递失败', UNKNOWN:'结果待核对', CANCELLED:'已取消', SKIPPED:'已跳过',
}
const current = ref<PushPriority>('P0')
const data = ref<PushSettings | null>(null)
const routes = ref<PushRoute[]>([])
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const notice = ref('')
const key = (r: PushRoute) => JSON.stringify([r.priority,r.channelId,r.recipient])
const changed = computed(() => data.value !== null &&
  JSON.stringify(routes.value.map(key).sort()) !== JSON.stringify(data.value.routes.map(key).sort()))
const obsolete = computed(() => routes.value.filter(r => r.priority === current.value && !data.value?.channels.some(c =>
  c.id===r.channelId && c.enabled && c.configured && c.supported && c.recipients.includes(r.recipient))))
let seq = 0
let request: AbortController | null = null
function selected(channelId: string, recipient: string) {
  return routes.value.some(r => r.priority === current.value && r.channelId === channelId && r.recipient === recipient)
}
function toggle(channelId: string, recipient: string) {
  if (saving.value) return
  const scope = {priority:current.value, channelId, recipient}
  routes.value = selected(channelId,recipient)
    ? routes.value.filter(r => key(r) !== key(scope))
    : [...routes.value,scope]
  notice.value = ''; error.value = ''
}
async function refresh(keepDraft = false) {
  const id = ++seq
  request?.abort()
  request = new AbortController()
  loading.value = true
  error.value = ''
  try {
    const r = await getAlertPush(request.signal)
    if (id !== seq) return
    if (r.code !== 0 || !r.data) throw new Error(r.message || '读取推送设置失败')
    const preserve = keepDraft && changed.value
    data.value = r.data
    if (!preserve) routes.value = [...r.data.routes]
  } catch(e) { if(id === seq) error.value = toErrorText(e,'读取推送设置失败') }
  finally { if(id === seq) loading.value = false }
}
async function save() {
  if (!changed.value || saving.value || loading.value) return
  const id=++seq
  saving.value=true; error.value=''; notice.value=''
  try {
    const r=await saveAlertPush(routes.value.map(r => ({...r})))
    if (id !== seq) return
    if (r.code !== 0 || !r.data) throw new Error(r.message || '保存失败')
    data.value=r.data; routes.value=[...r.data.routes]; notice.value='推送设置已保存'
  } catch(e) { if (id===seq) error.value=toErrorText(e,'保存失败') }
  finally { if (id===seq) saving.value=false }
}
watch(() => auth.username, () => {
  data.value=null; routes.value=[]; notice.value=''; saving.value=false; current.value='P0'
  void refresh()
}, {immediate:true})
onBeforeUnmount(() => { seq++; request?.abort() })
</script>
<template>
  <div class="push-settings">
    <PanelState v-if="!data && loading" kind="loading" title="读取推送设置…" />
    <PanelState v-else-if="!data && error" kind="error" title="读取推送设置失败" :message="error" @retry="refresh()" />
    <template v-else-if="data">
      <section class="route-panel">
        <header><div><h2>分级推送</h2><p>仅向勾选的网关接收人发送此等级告警。</p></div>
          <RouterLink :to="{name:'model-settings',query:{tab:'gateway'}}">管理消息渠道 ↗</RouterLink></header>
        <nav aria-label="选择推送级别"><button v-for="level in levels" :key="level.key" type="button" :aria-pressed="current===level.key" @click="current=level.key"><b>{{ level.key }}</b> {{ level.label }} <small>{{ routes.filter(r => r.priority===level.key).length }} 个接收端</small></button></nav>
        <div v-if="!data.channels.length" class="channel">尚无可用渠道，请先在消息网关完成绑定。</div>
        <div v-for="channel in data.channels" :key="channel.id || channel.provider" class="channel">
          <strong>{{ labels[channel.provider] || channel.provider }}</strong>
          <div v-if="channel.configured && channel.enabled && channel.supported && channel.recipients.length" class="recipients">
            <label v-for="peer in channel.recipients" :key="peer"><input type="checkbox" :aria-label="current+' '+labels[channel.provider]+' '+peer" :disabled="saving" :checked="selected(channel.id,peer)" @change="toggle(channel.id,peer)" />{{ peer }}</label>
            <small v-if="channel.reason">{{ channel.reason }}</small>
          </div>
          <span v-else>{{ channel.reason || (!channel.supported ? '不支持主动推送' : !channel.configured ? '未绑定' : !channel.enabled ? '渠道已停用' : '未指定接收人') }}</span>
        </div>
        <div v-for="r in obsolete" :key="key(r)" class="obsolete"><span>{{ r.recipient }} · 渠道或接收人不可用</span><button type="button" class="link-btn" :disabled="saving" @click="toggle(r.channelId,r.recipient)">移除</button></div>
        <footer><button type="button" class="sk-btn sk-btn-primary" :disabled="!changed || loading || saving" @click="save">{{ saving ? '正在保存…' : '保存推送设置' }}</button><span v-if="changed">有未保存的修改</span><span v-else-if="notice" role="status">{{ notice }}</span></footer>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
      </section>
      <section class="receipt-panel">
        <header><h2>最近投递</h2><button type="button" class="sk-btn" :disabled="loading || saving" @click="refresh(true)">刷新记录</button></header>
        <p v-if="!data.deliveries.length">暂无外部投递记录</p>
        <article v-for="d in data.deliveries" :key="d.id">
          <div><b>{{ d.priority }}</b> 告警 #{{ d.alertId }}<small>{{ labels[d.provider] || d.provider }} · {{ d.recipient }}</small></div>
          <div><strong>{{ statusLabels[d.status] || d.status }}</strong><small><time :datetime="d.updatedAt">{{ new Date(d.updatedAt).toLocaleString('zh-CN') }}</time></small></div>
          <p v-if="d.reason && d.reason !== statusLabels[d.status]">{{ d.reason }}</p>
        </article>
      </section>
    </template>
  </div>
</template>
<style scoped>
.push-settings { display:grid;gap:12px;min-width:0;container:push / inline-size; }
.route-panel,.receipt-panel { min-width:0;border:1px solid var(--card-border);border-radius:var(--r-md);background:var(--bg-card);padding:16px 20px; }
header,footer,nav,.recipients,.obsolete { display:flex;align-items:center;flex-wrap:wrap;gap:8px 12px; }
header { justify-content:space-between; } h2,p { margin:0; } h2 { font-size:var(--fs-lg); }
p,small,.channel>span,footer span { color:var(--text-muted);font-size:var(--fs-sm); } header p,.receipt-panel>p { margin-top:8px; }
nav { margin:16px 0 8px;gap:6px; }
nav button { background:var(--bg-card);color:var(--text);border:1px solid var(--card-border);border-radius:4px;padding:7px 10px;font:inherit;cursor:pointer; }
nav button[aria-pressed=true] {color:var(--accent);border-color:var(--accent);background:var(--accent-soft);}
nav small { margin-left:4px; }.channel,article { display:grid;grid-template-columns:minmax(84px,.24fr) minmax(0,1fr);gap:8px 16px;align-items:baseline;padding:12px 0;border-bottom:1px solid var(--border); }
.recipients label { display:inline-flex;align-items:center;gap:6px;overflow-wrap:anywhere;min-width:0;padding:3px 0;cursor:pointer; }
input { flex:none;accent-color:var(--accent); } .obsolete {padding:6px 0;color:var(--text-muted);} footer {margin-top:12px;} .error {color:var(--danger-text,var(--danger));}
article {grid-template-columns:1fr auto;} article small {display:block;overflow-wrap:anywhere;}article p {grid-column:1/-1;overflow-wrap:anywhere;}
a,.link-btn {color:var(--accent);} @container push (max-width:480px) { .route-panel,.receipt-panel {padding:12px;} .channel,article {grid-template-columns:minmax(0,1fr);gap:4px;} nav button {padding:5px 8px;} }
</style>

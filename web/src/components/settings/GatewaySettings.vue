<script setup lang="ts">
import { computed, onActivated, onBeforeUnmount, onDeactivated, reactive, ref, watch } from 'vue'
import { listChannels, recentGatewayDeliveries, saveChannel, unlinkChannel, type GatewayDelivery, type GatewayProvider, type GatewayForm, type GatewayChannel, type GatewayTransportMode } from '@/api/messageGateway'
import { toErrorText } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { workspacePath } from '@/utils/workspace'
import { ElMessageBox } from '@/plugins/element-plus'
import RIcon from '@/ridge/RIcon.vue'
import PanelState from '@/components/panel/PanelState.vue'
import WeixinGatewayBinding from './WeixinGatewayBinding.vue'

const auth = useAuthStore()
const choices = [{id:'weixin',label:'个人微信'}, {id:'feishu',label:'飞书'}, {id:'qq',label:'QQ'}] as const
const channelIcons = {weixin:'message-circle-more',feishu:'send',qq:'bot'}
const connections = [
  {id:'websocket',title:'WebSocket 长连接',note:'免公网，推荐使用',icon:'radio'},
  {id:'webhook',title:'Webhook 回调',note:'需要公网 HTTPS 地址',icon:'globe'},
] as const
const quickCommands = [
  ['/hosts','查看主机清单'],['/use <ID或名称>','选择目标主机'],['/alerts','查看告警'],['/metrics','查看监控'],
]
const extraCommands = [
  ['/approvals','待审批操作'],['/yes · /no','同意或拒绝审批'],['/mode','切换排查与部署'],['/status','当前状态'],['/cancel','取消任务'],['/new','新建会话'],
]
const notifyOptions = [
  {key:'alert', label:'主机告警'},
  {key:'inspection', label:'自动巡检异常/恢复'},
  {key:'schedule', label:'定时任务失败'},
  {key:'approval', label:'团队高危操作待审批'},
] as const
const selected = ref<GatewayProvider>('weixin')
const rows = ref<GatewayChannel[]>([])
const receipts = ref<GatewayDelivery[]>([])
const receiptsLoading = ref(false)
const receiptsError = ref('')
const receiptStates: Record<string,string> = {QUEUED:'待投递',WAITING:'等待重试',SENDING:'正在投递',SENT:'平台已接收',FAILED:'失败',BLOCKED:'已阻止',EXPIRED:'已过期',UNKNOWN:'结果未知'}
let receiptVersion = 0
async function loadReceipts() {
  const current = ++receiptVersion
  receiptsLoading.value = true
  receiptsError.value = ''
  try {
    const result = await recentGatewayDeliveries()
    if (current !== receiptVersion) return
    if (result.code !== 0 || !Array.isArray(result.data)) throw new Error(result.message || '读取投递记录失败')
    receipts.value = result.data
  } catch (e) {
    if (current === receiptVersion) receiptsError.value = toErrorText(e, '读取投递记录失败')
  } finally { if (current === receiptVersion) receiptsLoading.value = false }
}
const row = computed(() => rows.value.find(c=>c.provider === selected.value))
const channelName = computed(() => choices.find(c=>c.id===selected.value)!.label)
function stateOf(p: GatewayProvider) {
  const channel=rows.value.find(c=>c.provider===p)
  return !channel?.configured ? 'unbound' : channel.enabled ? 'active' : 'paused'
}
function statusOf(p: GatewayProvider) {
  return {unbound:'未绑定', active:'已启用', paused:'已停用'}[stateOf(p)]
}
const blank = (): GatewayForm => ({appId:'', secret:'', verification:'', encryptKey:'', allowedSender:'', enabled:true, transportMode:'webhook', notifyEvents:'alert'})
const form = reactive<GatewayForm>(blank())
const selectedEvents = ref<string[]>(['alert'])
const senderCount = computed(()=>new Set(form.allowedSender.split(/[,，\s]+/).filter(Boolean)).size)
const sameApp = computed(() => !!row.value?.configured && row.value.appId === form.appId.trim())
const isWebsocket = computed(() => selected.value !== 'weixin' && form.transportMode === 'websocket')
const callback = computed(() => sameApp.value && row.value?.id && selected.value !== 'weixin' && !isWebsocket.value
  ? new URL(workspacePath('/api/gateway-events/' + selected.value + '/' + row.value.id), window.location.origin).href : '')
const loading = ref(false), busy = ref(false), loadError = ref(''), error = ref(''), notice = ref('')
const callbackInput = ref<HTMLInputElement | null>(null)
let version = 0
let mutation = 0
let active = true

function parseEvents(raw?: string): string[] {
  const list = (raw ?? 'alert').split(',').map(s => s.trim()).filter(Boolean)
  return Array.from(new Set(list))
}
function resetForm() {
  const defaultMode: GatewayTransportMode = selected.value === 'weixin' ? 'polling' : (row.value?.transportMode || 'webhook')
  const events = row.value?.notifyEvents ?? 'alert'
  Object.assign(form,blank(),{
    appId:row.value?.appId ?? '',
    allowedSender:row.value?.allowedSender ?? '',
    enabled:row.value?.enabled ?? true,
    transportMode:defaultMode,
    notifyEvents:events,
  })
  selectedEvents.value = parseEvents(events)
  notice.value = error.value = ''
}
function toggleEvent(key: string) {
  selectedEvents.value = selectedEvents.value.includes(key)
    ? selectedEvents.value.filter(k => k !== key)
    : [...selectedEvents.value, key]
  form.notifyEvents = selectedEvents.value.join(',')
}
function setTransport(mode: GatewayTransportMode) {
  form.transportMode = mode
  error.value = ''
}
async function load() {
  const turn = ++version
  loading.value = true
  loadError.value = ''
  try {
    const r = await listChannels()
    if (turn !== version) return
    if (r.code !== 0 || !Array.isArray(r.data)) throw new Error(r.message || '读取消息网关失败')
    rows.value = r.data
    resetForm()
  } catch (e) { if (turn === version) loadError.value = toErrorText(e,'读取消息网关失败') }
  finally { if (turn === version) loading.value = false }
}
function release() {
  receiptVersion++
  receipts.value = []
  receiptsLoading.value = false
  receiptsError.value = ''
  version++
  mutation++
  rows.value = []
  busy.value = loading.value = false
  resetForm()
}
watch(() => [auth.username,auth.session], () => {
  selected.value = 'weixin';release()
  if (active) void load()
}, {immediate:true})
onBeforeUnmount(release)
onDeactivated(() => { active=false;release() })
onActivated(() => { if (!active) { active=true;void load() } })
function select(p: GatewayProvider) {
  if (busy.value || selected.value===p) return
  selected.value=p
  resetForm()
}
async function save(toggleWeixin = true) {
  const provider=selected.value
  if (busy.value || loading.value) return
  const payload: GatewayForm = {
    ...form,
    verification:provider==='feishu' && !isWebsocket.value ? form.verification : '',
    encryptKey:provider==='feishu' && !isWebsocket.value ? form.encryptKey : '',
    appId:form.appId.trim(),
    allowedSender:form.allowedSender.trim(),
    transportMode: provider === 'weixin' ? 'polling' : (form.transportMode || 'webhook'),
    notifyEvents: selectedEvents.value.join(','),
  }
  if (provider==='weixin') {
    if (!row.value?.configured) return
    payload.enabled = toggleWeixin ? !row.value.enabled : row.value.enabled
  } else if (!payload.appId || (!sameApp.value && !payload.secret.trim()) || !payload.allowedSender) {
    error.value='请填写应用标识、密钥和允许私聊的用户 ID'
    return
  }
  if (provider!=='weixin' && senderCount.value>30) {
    error.value='允许私聊的用户不能超过 30 人'
    return
  }
  const turn=version
  const operation=++mutation
  busy.value=true
  error.value=notice.value=''
  try {
    const r=await saveChannel(provider,payload)
    if (turn!==version) return
    if(r.code!==0) throw new Error(r.message || '保存消息网关失败')
    form.secret=form.verification=form.encryptKey=''
    await load()
    if (active && !loadError.value && selected.value===provider) notice.value='已保存配置'
  } catch(e) { if(turn===version) error.value=toErrorText(e,'保存消息网关失败') }
  finally { if(operation===mutation) busy.value=false }
}
async function remove() {
  const provider=selected.value, turn=version
  if(busy.value || !row.value?.configured) return
  const operation=++mutation
  busy.value=true
  try {
    try { await ElMessageBox.confirm('解除后，此渠道将停止接收和回复私聊消息。','解除'+choices.find(p=>p.id===provider)!.label+'绑定',{type:'warning',confirmButtonText:'解除绑定',cancelButtonText:'取消'}) }
    catch {return}
    if(turn!==version || provider!==selected.value) return
    const r=await unlinkChannel(provider)
    if(turn!==version) return
    if(r.code!==0) throw new Error(r.message || '解除绑定失败')
    await load()
  } catch(e) { if(turn===version) error.value=toErrorText(e,'解除绑定失败') }
  finally {if(operation===mutation) busy.value=false}
}
async function copyCallback() {
  const url=callback.value
  try {await navigator.clipboard.writeText(url); if(callback.value===url) notice.value='回调地址已复制'}
  catch { if(callback.value===url) {callbackInput.value?.select();notice.value='请复制选中的回调地址'} }
}
</script>

<template>
  <section class="gateway" aria-label="AI 消息网关">
    <nav aria-label="消息渠道" class="gw-nav" :style="{'--chosen':choices.findIndex(c=>c.id===selected)}">
      <button v-for="choice in choices" :key="choice.id" type="button" :data-channel="choice.id"
        :aria-pressed="selected===choice.id" :disabled="busy" @click="select(choice.id)">
        <RIcon :name="channelIcons[choice.id]" :size="17" />
        <b>{{ choice.label }}</b>
        <span v-if="!loading && !loadError" class="gw-state" :class="stateOf(choice.id)">{{ statusOf(choice.id) }}</span>
      </button>
    </nav>
    <PanelState v-if="loading" kind="loading" title="读取消息渠道…" />
    <PanelState v-else-if="loadError" kind="error" title="读取消息渠道失败" :message="loadError" @retry="load" />
    <div v-else class="gw-layout" :key="selected">
      <section class="gw-card gw-main">
        <header class="gw-title">
          <div><RIcon :name="channelIcons[selected]" :size="19"/><h2>{{ channelName }}{{ selected==='weixin' ? '绑定' : '机器人' }}</h2></div>
          <button v-if="row?.configured" type="button" class="gw-unlink" :disabled="busy" @click="remove">解除绑定</button>
        </header>
        <p v-if="row?.configured && row.status && row.status!==statusOf(selected)" class="gw-feedback" role="status">{{ row.status }}</p>
        <div v-if="selected==='weixin' && !row?.configured" class="gw-pair">
          <div class="gw-pair-art" aria-hidden="true">
            <RIcon name="message-circle-more" :size="28"/><i/><RIcon name="monitor-smartphone" :size="28"/>
          </div>
          <h3>使用微信扫码绑定</h3>
          <p>通过 ClawBot 连接个人微信，无需配置公网域名。</p>
          <WeixinGatewayBinding :key="auth.username" @bound="load" />
        </div>
        <form v-else @submit.prevent="save(false)" autocomplete="off">
          <fieldset :disabled="busy" class="gw-fields">
            <template v-if="selected!=='weixin'">
              <div class="gw-transport" role="group" aria-label="连接方式">
                <h3>连接方式</h3>
                <div class="gw-options">
                  <button v-for="item in connections" :key="item.id" type="button" :data-transport="item.id"
                    :aria-pressed="form.transportMode===item.id" @click="setTransport(item.id)">
                    <RIcon :name="item.icon" :size="18"/>
                    <span><b>{{item.title}}</b><small>{{item.note}}</small></span>
                    <i aria-hidden="true"/>
                  </button>
                </div>
              </div>
              <div class="gw-credentials">
                <label>App ID<input v-model="form.appId" required maxlength="128" spellcheck="false" placeholder="应用标识" /></label>
                <label>App Secret<input v-model="form.secret" type="password" autocomplete="new-password" :required="!sameApp" maxlength="1024"
                  :placeholder="sameApp ? '留空沿用已保存的密钥' : '应用密钥'" /></label>
                <template v-if="selected==='feishu' && !isWebsocket">
                  <label>Verification Token<input v-model="form.verification" type="password" autocomplete="new-password" :required="!sameApp || row?.transportMode !== 'webhook'" maxlength="1024" :placeholder="sameApp && row?.transportMode === 'webhook' ? '留空沿用已保存的值' : '事件校验令牌'" /></label>
                  <label>Encrypt Key<input v-model="form.encryptKey" type="password" autocomplete="new-password" :required="!sameApp || row?.transportMode !== 'webhook'" maxlength="1024" :placeholder="sameApp && row?.transportMode === 'webhook' ? '留空沿用已保存的值' : '事件加密密钥'" /></label>
                </template>
              </div>
              <label class="gw-allow">
                <span>允许私聊的用户 ID <small :class="{over:senderCount>30}">{{ senderCount }} / 30</small></span>
                <textarea v-model="form.allowedSender" rows="2" required spellcheck="false" :placeholder="selected==='feishu'?'填写 open_id，多个 ID 用逗号或换行分隔':'填写 QQ 机器人私聊用户 ID，多个 ID 用逗号或换行分隔'" />
              </label>
              <p v-if="senderCount>30" role="alert">最多允许 30 个不同的用户 ID，请减少后再保存。</p>
              <div v-if="callback" class="gw-callback"><label>Webhook 回调地址<input ref="callbackInput" :value="callback" readonly @focus="callbackInput?.select()" /></label>
                <button type="button" class="sk-btn" @click="copyCallback">复制地址</button></div>
            </template>
            <div v-if="selected!=='qq'" class="gw-notify" role="group" :aria-label="channelName+'主动推送事件'">
              <h3>主动推送 <small>已选 {{selectedEvents.length}} 项</small></h3>
              <div class="gw-checks">
                <label v-for="opt in notifyOptions" :key="opt.key">
                  <input type="checkbox" :checked="selectedEvents.includes(opt.key)" @change="toggleEvent(opt.key)" />{{ opt.label }}
                </label>
              </div>
            </div>
          </fieldset>
          <footer class="gw-actions">
            <label v-if="selected!=='weixin'" class="gw-enable">
              <input v-model="form.enabled" class="setting-switch" role="switch" :disabled="busy" type="checkbox"/>启用此渠道
            </label>
            <button v-else type="button" class="sk-btn weixin-toggle" :disabled="busy" @click="save(true)">{{ row?.enabled ? '暂停接收私聊' : '启用私聊' }}</button>
            <button type="submit" class="sk-btn sk-btn-primary" :disabled="busy || senderCount>30">
              <RIcon name="save" :size="16"/>{{busy ? '处理中…' : selected==='weixin'?'保存推送订阅':'保存配置'}}
            </button>
          </footer>
        </form>
        <p v-if="error" class="gw-feedback" role="alert">{{error}}</p>
        <p v-if="notice" class="gw-feedback" role="status">{{notice}}</p>
      </section>
      <aside class="gw-side">
        <section class="gw-card">
          <header class="gw-title"><div><RIcon name="book-open" :size="18"/><h3>接入指引</h3></div>
            <a v-if="selected!=='weixin'" :href="selected==='feishu'?'https://open.feishu.cn/app':'https://q.qq.com/'"
               target="_blank" rel="noopener noreferrer">{{selected==='feishu'?'飞书开发者后台':'QQ 开放平台'}} <RIcon name="external-link" :size="13"/></a>
          </header>
          <ol class="gw-steps" :key="form.transportMode">
            <template v-if="selected==='weixin'">
              <li><b>获取二维码</b><p>点「绑定微信」生成临时二维码，到期后可重新获取。</p></li>
              <li><b>确认本人账号</b><p>用微信扫码并按手机提示确认。如需验证码，在绑定区输入。</p></li>
              <li><b>选择推送内容</b><p>绑定后勾选要接收的通知，再保存订阅。</p></li>
            </template>
            <template v-else>
              <li><b>创建应用并启用机器人</b><p>在{{channelName}}开放平台启用机器人私聊，复制应用标识和密钥。</p></li>
              <li><b>订阅{{selected==='feishu'?'消息与卡片事件':'私聊事件'}}</b>
                <p v-if="selected==='feishu'">接收私聊消息与审批卡片操作。</p>
                <code>{{selected==='feishu'?'im.message.receive_v1':'C2C_MESSAGE_CREATE'}}</code>
                <code v-if="selected==='feishu'">card.action.trigger</code>
              </li>
              <li v-if="isWebsocket"><b>启用长连接</b><p>开放平台选择 WebSocket，保存后由智维主动连接，无需公网域名或端口映射。</p></li>
              <li v-else><b>填写 Webhook 回调地址</b><p>保存后复制回调地址，填入平台的事件订阅设置。请使用外部可访问的 HTTPS 地址。</p></li>
              <li><b>验证私聊</b><p>用允许列表中的账号发送 <code>/status</code>，确认能收到回复。</p></li>
            </template>
          </ol>
        </section>
        <section class="gw-card gw-guide" aria-label="快捷指令说明">
          <header class="gw-title"><div><RIcon name="square-terminal" :size="18"/><h3>聊天快捷指令</h3></div></header>
          <dl><div v-for="cmd in quickCommands" :key="cmd[0]"><dt><code>{{cmd[0]}}</code></dt><dd>{{cmd[1]}}</dd></div></dl>
          <details>
            <summary>更多指令与语音</summary>
            <dl><div v-for="cmd in extraCommands" :key="cmd[0]"><dt><code>{{cmd[0]}}</code></dt><dd>{{cmd[1]}}</dd></div></dl>
            <p>可以发送报错截图。使用语音前，请先在「语音输入」中开启识别。</p>
          </details>
        </section>
      </aside>
    </div>
    <details v-if="!loading && !loadError" class="gw-card gw-records" @toggle="($event.currentTarget as HTMLDetailsElement).open && loadReceipts()">
      <summary><RIcon name="history" :size="17"/>最近 30 条主动通知<RIcon name="chevron-down" :size="16"/></summary>
      <div class="gw-record-body">
        <button class="sk-btn" type="button" :disabled="receiptsLoading" @click="loadReceipts">刷新记录</button>
        <p v-if="receiptsError" role="alert">{{ receiptsError }}</p>
        <p v-else-if="receiptsLoading" role="status">正在读取…</p>
        <p v-else-if="!receipts.length">暂无投递记录</p>
        <ul v-else class="gw-receipts">
          <li v-for="d in receipts" :key="d.id">
            <b>{{ receiptStates[d.state] ?? d.state }}</b> · {{ choices.find(c => c.id === d.provider)?.label }} · {{ d.recipient }}
            <small>{{ notifyOptions.find(o => o.key === d.category)?.label }} · {{ d.eventKey }} · {{ new Date(d.updatedAt).toLocaleString() }} · 尝试 {{ d.attempts }} 次{{ d.reason ? ' · ' + d.reason : '' }}</small>
          </li>
        </ul>
      </div>
    </details>
  </section>
</template>
<style scoped>
.gateway {
  display:grid;gap:16px;align-content:start;min-width:0;container:gateway / inline-size;
  font:14px/1.55 var(--font-sans);color:var(--text);--gap:clamp(16px,1.6vw,24px)
}
.gateway :is(h2,h3,p,dl,dd,ol,fieldset){margin:0}
.gateway :is(h2,h3,b){font-weight:610}
.gateway button,.gateway input,.gateway textarea{font-family:inherit}
.gateway button:not(:disabled),.gateway summary,.gateway label:has(input[type=checkbox]){cursor:pointer}
.gateway :is(button,a,summary):focus-visible{outline:2px solid var(--accent);outline-offset:3px}
.gw-nav{
  isolation:isolate;position:relative;display:grid;grid-template-columns:repeat(3,minmax(0,1fr));
  padding:5px;gap:0;min-width:0;border-radius:15px;border:1px solid var(--border);
  background:linear-gradient(115deg,var(--surface-blue),var(--bg-card) 48%,var(--bg-subtle));
}
.gw-nav::before{
  content:"";position:absolute;inset:5px auto 5px 5px;width:calc((100% - 10px) / 3);
  transform:translateX(calc(var(--chosen) * 100%));border-radius:11px;z-index:-1;
  background:color-mix(in srgb,var(--bg-card) 87%,transparent);
  backdrop-filter:blur(9px) saturate(1.18);
  box-shadow:inset 0 0 0 1px var(--accent-border),inset 0 2px 0 color-mix(in srgb,white 35%,transparent),0 2px 5px rgba(var(--shadow-color),.07)
}
.gw-nav button{border:none;display:flex;align-items:center;justify-content:center;gap:9px;min-height:47px;
 color:var(--text-secondary);font-size:14px;background:none;border-radius:10px;padding:7px 8px}
.gw-nav button[aria-pressed=true],.gw-nav button:hover{color:var(--accent)}
.gw-state{display:inline-flex;align-items:center;gap:5px;font-size:12px;color:var(--text-muted);margin-left:5px}
.gw-state::before{content:"";width:6px;height:6px;background:var(--text-faint);opacity:.55;border-radius:50%}
.gw-state.active{color:var(--rz-green)}.gw-state.active::before{background:currentColor;opacity:1}
.gw-layout{display:grid;grid-template-columns:minmax(0,1.7fr) minmax(316px,1fr);align-items:start;gap:16px}
.gw-card,.gw-side,.gw-main,.gw-records{min-width:0}
.gw-side{display:grid;gap:16px}
.gw-card{background:var(--bg-card);border:1px solid var(--border);border-radius:16px;box-shadow:var(--rz-shadow);overflow-wrap:anywhere}
.gw-title,.gw-title>div,.gw-callback,.gw-actions,.gw-enable,.gw-records>summary,.gw-notify h3,.gw-allow>span{display:flex;align-items:center;gap:9px}
.gw-title,.gw-actions,.gw-notify h3,.gw-allow>span{justify-content:space-between}
.gw-title,.gw-actions,.gw-callback{flex-wrap:wrap}
.gw-title{padding:16px var(--gap);border-bottom:1px solid var(--border-faint);min-height:60px}
.gw-title .rz-i,.gw-records>summary .rz-i:first-child{color:var(--accent)}
.gw-title h2{font-size:18px}.gw-title h3{font-size:16px}
.gw-title a{display:inline-flex;align-items:center;gap:4px;text-decoration:none;color:var(--accent);font-size:13px;white-space:nowrap}
.gw-title a:hover{text-decoration:underline}
.gw-unlink{background:none;border:0;color:var(--rz-red);padding:4px;font-size:13px}
.gw-fields{display:grid;gap:18px;min-width:0;border:0;padding:20px var(--gap)}
.gw-fields h3{font-size:14px;font-weight:600}
.gw-options,.gw-credentials,.gw-checks{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:13px}
.gw-options,.gw-checks{margin-top:9px}
.gw-options button{display:flex;align-items:center;gap:10px;min-width:0;padding:13px 14px;border-radius:12px;
  text-align:left;color:var(--text-secondary);font-size:14px;border:1px solid var(--border);background:var(--bg-card)}
.gw-options button[aria-pressed=true]{background:color-mix(in srgb,var(--accent-soft) 65%, var(--bg-card));color:var(--accent);border-color:var(--accent-border)}
.gw-options button:hover{border-color:var(--accent)}
.gw-options i{margin-left:auto;flex:none;width:15px;height:15px;border:1.5px solid var(--border-strong);border-radius:50%;box-sizing:border-box}
.gw-options [aria-pressed=true] i{border:4.5px solid var(--accent);background:var(--bg-card)}
.gw-options small{display:block;margin-top:3px;font-size:12px;color:var(--text-muted)}
.gw-credentials label,.gw-allow,.gw-callback label{display:grid;gap:6px;min-width:0;font-size:13px;font-weight:530}
.gw-fields :is(input:not([type=checkbox]),textarea){display:block;box-sizing:border-box;min-width:0;width:100%;min-height:38px;
  border:1px solid var(--border-strong);border-radius:9px;padding:8px 11px;color:var(--text);background:var(--bg-input);
  font:400 14px/1.5 var(--font-sans);transition:box-shadow var(--dur-fast),border-color var(--dur-fast)}
.gw-fields textarea{resize:vertical;min-height:62px}
.gw-fields :is(input,textarea)::placeholder{color:var(--text-faint);opacity:1}
.gw-fields :is(input:not([type=checkbox]),textarea):focus{border-color:var(--accent);outline:none;box-shadow:var(--focus-ring)}
.gw-fields small,.gw-receipts small{font-size:12px;color:var(--text-muted);font-weight:450}
.gw-notify{padding-top:15px;border-top:1px solid var(--border-faint)}
.gw-checks{gap:8px 10px}
.gw-checks label{display:flex;align-items:center;gap:8px;color:var(--text-secondary);min-height:25px;font-size:13px}
.gw-checks input{margin:0;accent-color:var(--accent);width:15px;height:15px;flex:none}
.gw-callback{align-items:end}.gw-callback label{flex:1 1 210px}
.gw-actions{padding:14px var(--gap);border-top:1px solid var(--border-faint);background:var(--bg-subtle);border-radius:0 0 16px 16px}
.gw-enable{font-size:13px}.gw-actions .sk-btn{min-height:36px;gap:7px}
.gw-pair{display:grid;justify-items:center;text-align:center;gap:12px;padding:clamp(30px,6vw,78px) var(--gap)}
.gw-pair-art{display:flex;align-items:center;gap:10px;color:var(--accent);margin-bottom:10px}
.gw-pair-art svg{width:58px;height:58px;box-sizing:border-box;padding:14px;background:var(--accent-soft);border-radius:17px}
.gw-pair-art i{width:60px;border-top:2px dotted var(--accent-border)}
.gw-pair h3{font-size:18px}.gw-pair p{font-size:14px;color:var(--text-muted);margin-bottom:8px}
.gw-pair :deep(.binding){width:100%;justify-items:center}
.gw-pair :deep(.binding form){justify-content:center}
.gw-steps{display:grid;gap:17px;list-style:none;counter-reset:step;padding:18px var(--gap) 21px}
.gw-steps li{position:relative;padding-left:34px;counter-increment:step;min-width:0}
.gw-steps li::before{content:counter(step);position:absolute;left:0;top:0;display:grid;place-items:center;width:23px;height:23px;
 border-radius:8px;font:600 12px var(--font-sans);background:var(--accent-soft);color:var(--accent)}
.gw-steps p,.gw-guide p,.gw-guide dd,.gw-record-body p{color:var(--text-muted);font-size:13px;line-height:1.7}
.gw-steps p{margin-top:4px}.gw-steps li>code{display:table;max-width:100%;margin-top:5px;word-break:break-word}
.gateway code{font:12px/1.55 var(--font-mono);padding:2px 6px;color:var(--text-secondary);background:var(--bg-subtle);border-radius:5px;border:1px solid var(--border-faint)}
.gw-guide dl{padding:12px var(--gap);display:grid;gap:4px}
.gw-guide dl>div{display:grid;grid-template-columns:minmax(100px,44%) minmax(0,1fr);align-items:center;gap:9px;padding:4px 0}
.gw-guide details{border-top:1px solid var(--border-faint);padding:12px var(--gap);font-size:13px}
.gw-guide details dl{padding-inline:0}.gw-guide summary{color:var(--accent)}
.gw-records>summary{list-style:none;padding:15px var(--gap);font-weight:560}
.gw-records>summary svg:last-child{margin-left:auto;color:var(--text-muted)}
.gw-records[open]>summary svg:last-child{transform:rotate(180deg)}
.gw-record-body{padding:0 var(--gap) 16px}.gw-record-body button{margin-bottom:9px}
.gw-receipts{padding:0;list-style:none;margin:0}.gw-receipts li{padding:11px 0;border-top:1px solid var(--border-faint)}
.gw-receipts small{display:block}
.gw-feedback{padding:10px var(--gap);color:var(--text-muted);font-size:13px}
.gateway [role=alert],.gw-fields small.over{color:var(--rz-red)}
[data-motion=comfort] .gw-nav::before{transition:transform .255s var(--ease-return)}
[data-motion=comfort] .gw-layout,[data-motion=comfort] .gw-steps,[data-motion=comfort] .gw-record-body{animation:gw-in .21s var(--ui-ease)}
[data-motion=comfort] .gw-options button,[data-motion=comfort] .gw-nav button{transition:color .15s,background-color .16s,border-color .17s,scale .23s var(--ease-return)}
[data-motion=comfort] .gw-options i{transition:border-width .16s var(--ease-return),border-color .17s}
[data-motion=comfort] :is(.gw-options,.gw-nav) button:active{scale:.975;transition-duration:70ms}
@keyframes gw-in{from{opacity:.45;transform:translateY(4px)}}
@container gateway (max-width:920px){.gw-layout{grid-template-columns:minmax(0,1fr)}.gw-side{grid-template-columns:repeat(2,minmax(0,1fr))}}
@container gateway (max-width:655px){.gw-side{grid-template-columns:minmax(0,1fr)}.gw-nav button{flex-direction:column;gap:2px;padding:6px 2px}.gw-state{margin:0;font-size:11px}.gw-nav .rz-i{display:none}.gw-options button{padding:12px;gap:7px}.gw-options button>.rz-i{display:none}.gw-title{padding:14px 16px}}
@container gateway (max-width:500px){.gw-credentials,.gw-checks{grid-template-columns:minmax(0,1fr)}.gw-options{gap:8px}.gw-options button{padding:10px;font-size:13px;align-items:flex-start}.gw-options button i{width:12px;height:12px;margin-top:4px}.gw-options small{font-size:11px}.gw-fields{gap:15px;padding:16px}.gw-steps li{padding-left:31px}.gw-steps li>code{font-size:11px}}
@container gateway (max-width:354px){.gw-options{grid-template-columns:1fr}.gw-options button{align-items:center}.gw-options small{font-size:12px}.gw-actions{padding-inline:12px}.gw-actions .sk-btn{padding-inline:10px}.gw-credentials label{gap:4px}.gw-nav button{font-size:13px}}
@media (pointer:coarse){
  .gw-checks label,.gw-actions button,.gw-credentials input,.gw-callback button,.gw-title a,.gw-guide summary,.gw-enable{min-height:44px}
}
@media (forced-colors:active){
  .gw-nav button[aria-pressed=true],.gw-options button[aria-pressed=true]{outline:2px solid Highlight;outline-offset:-3px}
}
</style>

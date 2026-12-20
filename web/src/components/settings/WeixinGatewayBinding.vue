<script setup lang="ts">
import { computed, onDeactivated, onBeforeUnmount, ref } from 'vue'
import qrcode from 'qrcode-generator'
import { toErrorText } from '@/api/http'
import { createBindingQr, checkBindingQr, submitBindingPin, type BindingQr } from '@/api/messageGateway'

const emit = defineEmits<{ bound: [] }>()
const binding = ref<BindingQr | null>(null)
const pin = ref('')
const message = ref('')
const busy = ref(false)
let request: AbortController | null = null
let timer: ReturnType<typeof setTimeout> | undefined
const pending = computed(() => !!binding.value && ['wait','scanned','need_pin'].includes(binding.value.status))
const image = computed(() => {
  const text = binding.value?.qrUrl
  if (!pending.value || !text) return ''
  if (text.length <= 250000 && /^data:image\/png;base64,[A-Za-z0-9+/=]+$/.test(text)) return text
  const bytes = new TextEncoder().encode(text)
  if (bytes.length > 2200) return ''
  try {
    const code = qrcode(0,'M')
    // The library's Byte mode reads one octet per character.
    code.addData(String.fromCharCode(...bytes),'Byte')
    code.make()
    return code.createDataURL(5,20)
  } catch { return '' }
})
const labels: Record<BindingQr['status'],string> = {
  wait:'使用微信扫一扫', scanned:'已扫码，请在微信中确认', need_pin:'请输入手机显示的验证码', expired:'二维码已过期',
  confirmed:'微信账号已绑定', already_bound:'该微信账号已绑定',
}
function clear() {
  clearTimeout(timer)
  request?.abort()
  request = null
  binding.value = null
  pin.value = ''
  busy.value = false
  message.value = ''
}
onBeforeUnmount(clear)
onDeactivated(clear)
async function step(action: 'create'|'poll'|'pin') {
  if (busy.value) return
  if (action === 'create') clear()
  const ticket = binding.value?.ticket
  if (action !== 'create' && !ticket) return
  clearTimeout(timer)
  const current = new AbortController()
  request = current
  busy.value = true
  message.value = ''
  try {
    const res = action === 'create' ? await createBindingQr(current.signal)
      : action === 'pin' ? await submitBindingPin(ticket!,pin.value.trim(),current.signal) : await checkBindingQr(ticket!,current.signal)
    if (request !== current) return
    if (res.code !== 0 || !res.data?.ticket || !(res.data.status in labels)) throw new Error(res.message || '未取得有效的微信绑定状态')
    if (action !== 'create' && res.data.ticket !== ticket) throw new Error('二维码已变化，请重新绑定')
    binding.value = { ...res.data, qrUrl:res.data.qrUrl || binding.value?.qrUrl || '' }
    pin.value = ''
    if (res.data.status === 'confirmed') emit('bound')
    if (res.data.status === 'wait' || res.data.status === 'scanned') timer = setTimeout(() => void step('poll'), 1800)
  } catch (e) {
    if (request === current) message.value = toErrorText(e, '微信绑定服务暂时不可用')
  } finally { if (request === current) busy.value = false }
}
</script>

<template>
  <section class="binding" aria-label="微信扫码绑定">
    <button v-if="!pending" type="button" class="sk-btn sk-btn-primary" :disabled="busy" @click="step('create')">{{ busy ? '正在获取二维码…' : binding ? '获取新二维码' : '绑定微信' }}</button>
    <template v-if="binding"><strong role="status">{{ labels[binding.status] }}</strong>
      <img v-if="image" :src="image" width="180" height="180" alt="微信 ClawBot 绑定二维码" />
      <p v-else-if="pending && binding.status === 'wait'">二维码不可用，请取消后重新获取。</p>
    </template>
    <form v-if="binding?.status === 'need_pin'" @submit.prevent="step('pin')">
      <input v-model="pin" type="password" inputmode="numeric" pattern="[0-9]+" autocomplete="one-time-code" required aria-label="微信验证码" />
      <button class="sk-btn sk-btn-primary" :disabled="busy || !/^\d+$/.test(pin)" type="submit">提交验证码</button>
    </form>
    <p v-if="message" role="alert">{{ message }} <button v-if="pending && binding?.status !== 'need_pin'" type="button" class="link-btn" :disabled="busy" @click="step('poll')">重试查询</button></p>
    <button v-if="pending || busy" type="button" class="sk-btn" @click="clear">关闭二维码</button>
  </section>
</template>
<style scoped>
.binding { display:grid; gap:10px; justify-items:start; }
.binding img { width:min(180px,100%); height:auto; }
.binding p { margin:0; }.binding [role=alert] { color:var(--danger-text,var(--danger)); }
form { display:flex; flex-wrap:wrap; gap:8px; }input { width:8em; min-height:30px; }
</style>

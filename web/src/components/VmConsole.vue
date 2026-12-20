<script setup lang="ts">
import { workspacePath } from '@/utils/workspace'
import { nextTick, onBeforeUnmount, onDeactivated, ref, watch } from 'vue'
import RFB from '@novnc/novnc'
import { toErrorText } from '@/api/http'
import { getConsoleTicket } from '@/api/vm'
import { onAuthRevoked } from '@/stores/auth'

const props = defineProps<{
  inline?: boolean
  modelValue: boolean
  hostId: number | null
  vmName: string
}>()
const emit = defineEmits<{ 'update:modelValue': [boolean]; closed: [] }>()

const screen = ref<HTMLElement | null>(null)
const containerRef = ref<HTMLElement | null>(null)
const toolError = ref('')
const status = ref('')
const connected = ref(false)
type ConsoleRfb = RFB & { sendCtrlAltDel?: () => void; clipboardPasteFrom?: (text: string) => void }
let rfb: ConsoleRfb | null = null
let connectTimer: ReturnType<typeof setTimeout> | undefined
/**
 * 每次连接一个代次号。关闭、重连、换主机都会让它失效，
 * 于是取票这种慢请求回来时能认出「我已经过期了」，不会再建一条没人管的连接。
 */
let generation = 0

function close() {
  // 立即断开，不等父组件把 modelValue 回传过来。
  disconnect()
  status.value = ''
  emit('update:modelValue', false)
  if (props.inline) emit('closed')
}

function onDialogUpdate(value: boolean) {
  if (!value) {
    disconnect()
    status.value = ''
  }
  emit('update:modelValue', value)
}

function disconnect() {
  clearTimeout(connectTimer)
  generation += 1
  const current = rfb
  rfb = null
  connected.value = false
  if (current) {
    try {
      current.disconnect()
    } catch {
      // 已经断开
    }
  }
}

async function connect() {
  disconnect()
  const hostId = props.hostId
  const vmName = props.vmName
  if (!hostId || !vmName) return
  const gen = generation
  const isActive = () => gen === generation && props.modelValue
  status.value = '正在获取控制台凭据…'
  try {
    const r = await getConsoleTicket(hostId, vmName)
    if (!isActive()) return
    if (r.code !== 0 || !r.data) throw new Error(r.message || '获取控制台凭据失败')

    const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
    const url = `${proto}//${window.location.host}${workspacePath(`/ws/vms/console/${hostId}`)}`
      + `/${encodeURIComponent(vmName)}?ticket=${encodeURIComponent(r.data.ticket)}`

    await nextTick()
    if (!isActive() || !screen.value) return
    status.value = '正在连接 VNC…'
    const conn = new RFB(screen.value, url, { credentials: { password: '' } })
    rfb = conn
    conn.scaleViewport = true
    conn.resizeSession = true
    // 回调只认自己这条连接：旧实例迟到的事件不能改变当前状态。
    conn.addEventListener('connect', () => {
      if (rfb !== conn) return
      clearTimeout(connectTimer)
      connected.value = true
      status.value = ''
      conn.focus({ preventScroll: true })
    })
    conn.addEventListener('disconnect', () => {
      if (rfb !== conn) return
      rfb = null
      connected.value = false
      if (props.modelValue) status.value = '连接已断开，可以重新连接'
    })
    conn.addEventListener('securityfailure', () => {
      if (rfb !== conn) return
      clearTimeout(connectTimer)
      status.value = 'VNC 安全握手失败'
    })
    connectTimer = setTimeout(() => {
      if (rfb !== conn || connected.value) return
      disconnect()
      status.value = 'VNC 连接超时，请重新连接'
    }, 20_000)
  } catch (e) {
    if (!isActive()) return
    status.value = toErrorText(e, '连接失败')
  }
}

function reconnect() {
  void connect()
}

function sendCtrlAltDel() {
  rfb?.sendCtrlAltDel?.()
}

async function pasteClipboard() {
  const current = rfb
  toolError.value = ''
  let text: string | null
  try {
    text = navigator.clipboard?.readText ? await navigator.clipboard.readText() : window.prompt('粘贴剪贴板文本')
  } catch {
    text = window.prompt('无法读取剪贴板，请粘贴文本')
  }
  if (text != null && current && rfb === current && connected.value) current.clipboardPasteFrom?.(text)
}

async function toggleFullscreen() {
  toolError.value = ''
  try {
    if (document.fullscreenElement) await document.exitFullscreen?.()
    else if (containerRef.value?.requestFullscreen) await containerRef.value.requestFullscreen()
    else toolError.value = '当前浏览器不支持全屏'
  } catch (e) {
    toolError.value = toErrorText(e, '无法进入全屏')
  }
}

watch(
  () => [props.modelValue, props.hostId, props.vmName] as const,
  ([open]) => {
    if (open) {
      void connect()
    } else {
      disconnect()
      status.value = ''
    }
  },
  // 父组件常常以 modelValue=true 直接挂载，初始也要连。
  { immediate: true },
)

onAuthRevoked(() => { if (props.modelValue) close() })
onDeactivated(() => { if (props.modelValue) close() })
onBeforeUnmount(disconnect)
</script>

<template>
  <component :is="inline ? 'section' : 'el-dialog'" v-if="!inline || modelValue"
    :model-value="modelValue" :class="inline ? 'vm-inline-console' : 'vm-dialog'"
    :aria-label="inline ? 'VNC 控制台' : undefined" :title="inline ? undefined : 'VNC控制台 · ' + vmName"
    width="min(1100px, 92vw)" destroy-on-close align-center append-to-body :close-on-press-escape="false"
    @update:model-value="onDialogUpdate" @close="disconnect" @closed="emit('closed')">
    <section ref="containerRef" class="vnc-bezel">
      <div class="vnc-topbar" @keydown.esc.stop="!$event.isComposing && close()">
        <header class="vnc-head">
          <span class="vnc-icon" aria-hidden="true">›_</span>
          <strong>控制台 · {{ vmName }}</strong>
          <span v-if="connected" class="vnc-live-pill" role="status">已连接</span>
          <button type="button" class="vnc-button vnc-close" @click="close">关闭</button>
        </header>
        <div v-if="connected" class="vnc-tools" aria-label="控制台工具">
          <button type="button" class="vnc-button" @click="sendCtrlAltDel">Ctrl+Alt+Del</button>
          <button type="button" class="vnc-button" @click="pasteClipboard">剪贴板粘贴</button>
          <button type="button" class="vnc-button" @click="toggleFullscreen">全屏</button>
          <button type="button" class="vnc-button" @click="reconnect">重新连接</button>
        </div>
      </div>
      <p v-if="toolError" class="vnc-tool-error" role="alert">{{ toolError }}</p>
      <div class="vnc-wrap vnc-stage" @keydown.esc.stop>
        <div ref="screen" class="vnc-screen" />
        <div v-if="!connected && status" class="vnc-status" role="status">
          <span>{{ status }}</span>
          <button type="button" class="vnc-button" @click="reconnect">重新连接</button>
        </div>
      </div>
    </section>
  </component>
</template>

<style scoped>
.vm-inline-console { margin-top: 14px; }
.vnc-bezel { background: var(--term-bg); color: var(--term-text); border: 1px solid var(--term-border); border-radius: 10px; overflow: hidden; }
.vnc-topbar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 16px; padding: 8px 14px; background: color-mix(in srgb, var(--term-bg) 92%, var(--term-text) 8%); border-bottom: 1px solid var(--term-border); }
.vnc-head { display: flex; align-items: center; flex: 1; gap: 10px; min-width: 0; }
.vnc-head strong { font-size: 13px; overflow-wrap: anywhere; }
.vnc-icon { font-family: var(--font-mono); color: var(--term-text); }
.vnc-live-pill { display: inline-flex; align-items: center; gap: 6px; color: var(--success); font-size: 12px; white-space: nowrap; }
.vnc-live-pill::before { content: ''; width: 6px; height: 6px; border-radius: 50%; background: currentColor; }
.vnc-tools { display: flex; flex-wrap: wrap; gap: 6px; }
.vnc-button { padding: 5px 9px; border: 1px solid var(--term-border); border-radius: var(--r-sm); color: var(--term-text); background: var(--term-bg); font: inherit; font-size: 12px; cursor: pointer; }
.vnc-button:hover { background: color-mix(in srgb, var(--term-bg) 84%, var(--term-text) 16%); }
.vnc-button:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.vnc-close { margin-left: auto; }
.vnc-wrap { position: relative; background: var(--term-bg); overflow: hidden; }
.vnc-screen { width: 100%; height: 64vh; min-height: 320px; }
.vm-inline-console .vnc-screen { height: clamp(280px, 45vh, 520px); min-height: 0; }
.vnc-bezel:fullscreen { display: flex; flex-direction: column; border: 0; border-radius: 0; }
.vnc-bezel:fullscreen .vnc-stage { flex: 1; min-height: 0; }
.vnc-bezel:fullscreen .vnc-screen { height: 100%; }
.vnc-status { position: absolute; inset: 0; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 14px; padding: 20px; text-align: center; color: var(--term-text); font-size: 13px; background: color-mix(in srgb, var(--term-bg) 92%, transparent); }
.vnc-tool-error { margin: 0; padding: 8px 14px; color: var(--warn); font-size: 12px; }
</style>

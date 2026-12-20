<script setup lang="ts">
import { computed, watch, onActivated, onDeactivated, onMounted, onBeforeUnmount, ref, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'
import Frame from '../components/Frame.vue'
import I from '../components/I.vue'
import { api, hostName, hosts, tell } from '../lib/state'
import { message } from '../lib/api'
import { ask, decide, question } from '../lib/ui'
import { same } from '../lib/rules'
import { sessions, park } from '../lib/terminals'
import SessionBar from '../components/SessionBar.vue'
const router = useRouter(),
  route = useRoute(),
  id = String(route.params.id)
const front = () => route.name === 'terminal' && String(route.params.id) === id && !document.hidden
const screen = ref<HTMLElement>(),
  title = ref(hostName(id)),
  mode = ref(''),
  record = ref('off'),
  error = ref(''),
  ctrl = ref(false)
const status = ref<'connecting' | 'ready' | 'closed'>('connecting')
watch(
  status,
  (s) => {
    if (sessions.has(id)) sessions.set(id, s)
  },
  { flush: 'sync' }
)
const connected = computed(() => status.value === 'ready')
const env = hosts.value.find((h) => same(h.id, id))?.env
const keys = ['Esc', 'Tab', 'Ctrl', '←', '↑', '↓', '→']
const codes = ['\x1b', '\t', '', '\x1b[D', '\x1b[A', '\x1b[B', '\x1b[C']
const labels: Record<string, string> = {
  off: '录像关闭',
  active: '录像中',
  recording: '录像中',
  failed: '录像失败',
  truncated: '录像已截断',
  on: '录像中'
}
let term: Terminal | undefined, fit: FitAddon | undefined, socket: WebSocket | undefined
let generation = 0,
  timeout: number,
  observer: ResizeObserver | undefined,
  paused = false,
  raf = 0
function send(data: object) {
  if (connected.value && socket?.readyState === WebSocket.OPEN) socket.send(JSON.stringify(data))
}
function close(reason = '会话已断开') {
  generation++
  clearTimeout(timeout)
  if (paused && question.value) decide(false)
  paused = ctrl.value = false
  send({ type: 'close' })
  socket?.close()
  socket = undefined
  status.value = 'closed'
  mode.value = ''
  error.value = reason
  record.value = 'off'
  if (term) term.options.disableStdin = true
}
function fitScreen() {
  cancelAnimationFrame(raf)
  raf = requestAnimationFrame(() => {
    if (front() && screen.value?.clientHeight) fit?.fit()
  })
}
async function input(data: string) {
  if (connected.value && title.value !== hostName(id)) return close('主机信息已变化，请重新核对目标')
  if (!front() || paused || !connected.value || question.value) return
  if (ctrl.value) {
    ctrl.value = false
    if (!/^[a-zA-Z@[\]\\^_]$/.test(data)) {
      tell('Ctrl 需要配合英文字母或控制键')
      return
    }
    data = String.fromCharCode(data.toUpperCase().charCodeAt(0) & 31)
  }
  if (data.length > 1 && /[\r\n]/.test(data)) {
    const g = generation
    if (
      !(await ask('发送多行输入？', '可能直接执行多条命令，请核对内容。\n' + data, '确认发送', true)) ||
      g !== generation ||
      paused
    )
      return
  }
  send({ type: 'input', data })
}
function key(i: number) {
  term?.focus()
  if (i === 2) ctrl.value = !ctrl.value
  else void input(codes[i])
}
async function connect() {
  const rev = ++generation
  status.value = 'connecting'
  error.value = ''
  term?.dispose()
  const client = api()
  try {
    const r = await client.post<{ ticket: string; allowInteractive?: boolean; mode?: string }>(
      '/ops/terminal/ticket',
      { hostId: id }
    )
    if (generation !== rev || !client.active) return
    if (!r?.ticket) throw Error('未取得终端票据')
    await nextTick()
    if (generation !== rev || !screen.value) return
    const emulator = new Terminal({
      disableStdin: true,
      fontFamily: 'monospace',
      fontSize: 14,
      lineHeight: 1.16,
      scrollback: 1800,
      cursorBlink: true,
      theme: { background: '#0d1728', foreground: '#e6efff', cursor: '#9ac5fa' }
    })
    term = emulator
    fit = new FitAddon()
    emulator.loadAddon(fit)
    emulator.open(screen.value)
    fit.fit()
    const params = new URLSearchParams({
      ticket: r.ticket,
      mode: r.allowInteractive === true && r.mode === 'interactive' ? 'interactive' : 'guarded',
      cols: String(term.cols),
      rows: String(term.rows)
    })
    const ws = new WebSocket(client.base.replace(/^http/, 'ws') + '/ws/terminal?' + params)
    socket = ws
    timeout = window.setTimeout(() => {
      if (generation === rev) close('终端握手超时')
    }, 15000)
    emulator.onResize(({ cols, rows }) => {
      if (rev === generation) send({ type: 'resize', cols, rows })
    })
    emulator.onData((data) => {
      if (rev === generation) void input(data)
    })
    ws.onclose = () => {
      if (generation === rev) close()
    }
    ws.onerror = () => {
      if (generation === rev) close('终端连接失败，请检查网络和权限')
    }
    ws.onmessage = async (event) => {
      if (generation !== rev || !client.active) return
      let m
      try {
        m = JSON.parse(event.data)
      } catch {
        return close('终端响应格式无效')
      }
      if (m.type === 'ready') {
        clearTimeout(timeout)
        if (!['interactive', 'guarded'].includes(m.mode)) return close('无法确认终端授权模式')
        if (!m.hostName || m.hostName !== title.value || m.hostName !== hostName(id))
          return close('终端主机名称与所选目标不一致，请返回刷新后再连接')
        mode.value = m.mode
        record.value = m.recording || 'off'
        status.value = 'ready'

        emulator.options.disableStdin = false
        send({ type: 'resize', cols: emulator.cols, rows: emulator.rows })
        fitScreen()
        if (m.downgraded && front()) tell('当前权限仅允许受控命令')
      } else if (m.type === 'output') emulator.write(String(m.data ?? ''))
      else if (m.type === 'recording') record.value = m.state
      else if (m.type === 'closed') close(m.message || '会话已关闭')
      else if (m.type === 'error' || m.type === 'blocked' || m.type === 'ai_notice') {
        emulator.writeln(
          '\r\n[' +
            (m.type === 'blocked' ? '已拦截' : '提示') +
            '] ' +
            String(m.reason || m.message || '操作失败')
        )
      } else if (m.type === 'confirm' && m.command && mode.value === 'guarded') {
        if (!front() || question.value) {
          send({ type: 'cancel', command: m.command })
          emulator.writeln('\r\n[后台命令确认已取消，请返回当前会话重新核对]')
          return
        }
        if (paused) return close('存在多条待确认指令，请重新连接')
        paused = true
        emulator.options.disableStdin = true
        const ok = await ask(
          '确认执行命令？',
          title.value + '\n' + m.reason + '\n\n' + m.command,
          '确认执行',
          true
        )
        if (rev !== generation) return
        send({ type: ok && front() && title.value === hostName(id) ? 'force' : 'cancel', command: m.command })
        paused = false
        emulator.options.disableStdin = false
        emulator.focus()
      }
    }
  } catch (e) {
    if (rev === generation) close(message(e))
  }
}
onMounted(() => {
  observer = new ResizeObserver(fitScreen)
  observer.observe(screen.value!)
  window.visualViewport?.addEventListener('resize', fitScreen)
  void connect()
})
onActivated(() => {
  ctrl.value = false
  fitScreen()
})
onDeactivated(() => {
  term?.blur()
  ctrl.value = false
})
onBeforeUnmount(() => {
  close()
  observer?.disconnect()
  window.visualViewport?.removeEventListener('resize', fitScreen)
  cancelAnimationFrame(raf)
  term?.dispose()
})
</script>
<template>
  <Frame :title="title">
    <template #right>
      <button class="link" v-if="connected" @click="park(router)">收起</button>
      <button
        v-if="connected"
        class="back"
        aria-label="断开终端"
        @click="ask('断开终端？', title + ' 的会话将结束。', '断开').then((ok) => ok && close())"
      >
        <I name="wifi-off" /></button
    ></template>
    <SessionBar :current="id" />
    <div class="between">
      <small
        >{{ env || '主机' }} ·
        {{
          connected
            ? mode === 'interactive'
              ? '交互终端'
              : '受控命令'
            : status === 'connecting'
              ? '连接中…'
              : '已断开'
        }}</small
      ><small v-if="connected">{{ labels[record] ?? record }}</small>
    </div>
    <div v-if="error" class="chip warn">{{ error }} · 重连将建立新会话。</div>
    <div class="screen" ref="screen" />
    <template #bottom>
      <button v-if="status === 'closed'" class="btn primary" @click="connect">重新连接</button>
      <template v-else
        ><button
          v-for="(label, i) in keys"
          class="key"
          :class="{ active: ctrl && i === 2 }"
          :disabled="!connected"
          @pointerdown.prevent
          @click="key(i)"
        >
          {{ label }}
        </button></template
      >
    </template>
  </Frame>
</template>

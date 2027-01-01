import { Capacitor, registerPlugin, type PluginListenerHandle } from '@capacitor/core'
import { onScopeDispose, ref, watch, type Ref } from 'vue'
import { api } from '../state'
import { newRequestId } from '../requestId'
import type { EntityId } from '../entityId'
import type { UsageStat } from './scenarios'
interface Packet {
  key: string
  type: string
  id: string
  data: string
}
export const bridge = registerPlugin<{
  listen(opts: { key: string; url: string }): Promise<void>
  stop(opts: { key: string }): Promise<void>
  saveText(o: { name: string; text: string }): Promise<void>
  hasDictation(): Promise<{ available: boolean }>
  dictate(): Promise<{ text?: string }>
  addListener(name: 'stream', fn: (p: Packet) => void): Promise<PluginListenerHandle>
}>('AssistantBridge')
const events = [
  'ReplayGap',
  'ReplayEnd',
  'AssistantText',
  'ToolCall',
  'ToolResult',
  'Usage',
  'ExpertStarted',
  'ExpertOpinion',
  'Executor',
  'Report',
  'ApprovalNeeded',
  'Final',
  'Cancelled',
  'Failed'
]
export function useLive(sid: EntityId | null, running: Ref<boolean>, update: () => void) {
  const text = ref(''),
    step = ref(''),
    fallback = ref(false),
    usage = ref<UsageStat>()
  let closed = false,
    retry = 0,
    timer = 0,
    cursor = -1n
  let buffered = '', flushTimer = 0
  function flush() {
    clearTimeout(flushTimer)
    flushTimer = 0
    if (buffered) text.value = (text.value + buffered).slice(-30000)
    buffered = ''
  }
  let cleanup = () => {}
  function close() {
    flush()
    clearTimeout(timer)
    cleanup()
    cleanup = () => {}
  }
  async function connect() {
    if (!sid || closed || document.hidden || !running.value) return
    close()
    const client = api(),
      key = newRequestId()
    let socket: EventSource | undefined,
      handle: PluginListenerHandle | undefined,
      stale = false
    cleanup = () => {
      stale = true
      socket?.close()
      if (handle) {
        void handle.remove().catch(() => {})
        void bridge.stop({ key }).catch(() => {})
      }
    }
    const reconnect = () => {
      if (stale || closed) return
      close()
      fallback.value = true
      timer = window.setTimeout(connect, Math.min(30000, 3000 * 2 ** Math.min(retry++, 4)))
    }
    function receive(p: Packet) {
      if (stale || !client.active || p.key !== key) return
      if (p.type === 'Disconnected') return reconnect()
      if (p.type === 'ReplayGap') {
        // 服务端接下来重放整个保留窗口，文本与游标必须一起重建。
        cursor = -1n
        buffered = ''
        flush()
        text.value = ''
        update()
        return
      }
      if (p.type === 'ReplayEnd') {
        flush()
        fallback.value = false
        retry = 0
        return
      }
      let value
      try {
        value = JSON.parse(p.data)
      } catch {
        return
      }
      if (/^\d+$/.test(p.id)) {
        const id = BigInt(p.id)
        if (id <= cursor) return
        cursor = id
      }
      if (p.type === 'AssistantText' && typeof value?.text === 'string') {
        buffered = (buffered + value.text).slice(-30000)
        if (!flushTimer) flushTimer = window.setTimeout(flush, text.value.length > 8000 ? 96 : 48)
      }
      if (p.type === 'Usage') usage.value = value.usage
      if (p.type === 'ExpertStarted') step.value = (value.role || '专家') + ' · 正在分析'
      if (p.type === 'ToolCall') step.value = value.purpose || value.toolName || '正在采集证据'
      if (p.type === 'ToolResult') {
        step.value = value.ok ? '证据已返回，正在分析' : '工具返回异常'
        if (value.auditUnconfirmed === true && value.withoutCall !== true) {
          step.value += ' · 审计记录写入未确认，勿重复执行'
          update()
        }
      }
      if (p.type === 'ApprovalNeeded' || p.type === 'Report') update()
      if (['Failed', 'Cancelled', 'Final'].includes(p.type)) {
        if (value.usage) usage.value = value.usage
        close()
        if (p.type === 'Final' && typeof value.text === 'string' && value.text.trim())
          text.value = value.text.slice(-30000)
        step.value = '正在核对最新记录'
        update()
      }
    }
    try {
      const r = await client.post<{ ticket: string }>('/agent/sessions/' + sid + '/stream-ticket')
      if (stale || !client.active) return
      if (!r?.ticket) throw Error('未取得票据')
      const url =
        client.base + '/api/agent/sessions/' + sid + '/stream?ticket=' + encodeURIComponent(r.ticket)
      if (Capacitor.isNativePlatform()) {
        handle = await bridge.addListener('stream', receive)
        if (stale) {
          void handle.remove().catch(() => {})
          return
        }
        await bridge.listen({ key, url })
      } else {
        socket = new EventSource(url)
        for (const name of events)
          socket.addEventListener(name, (e) => {
            const m = e as MessageEvent
            receive({ key, type: name, id: m.lastEventId, data: m.data })
          })
        socket.onerror = reconnect
      }
    } catch {
      reconnect()
    }
  }
  watch(
    running,
    (on) => {
      close()
      text.value = step.value = ''
      fallback.value = false
      retry = 0
      cursor = -1n
      if (on) {
        usage.value = undefined
        void connect()
      }
    },
    { immediate: true }
  )
  function visibility() {
    if (document.hidden) close()
    else if (running.value) {
      update()
      void connect()
    }
  }
  function online() {
    if (fallback.value && running.value && !document.hidden) visibility()
  }
  window.addEventListener('online', online)
  document.addEventListener('visibilitychange', visibility)
  onScopeDispose(() => {
    closed = true
    close()
    window.removeEventListener('online', online)
    document.removeEventListener('visibilitychange', visibility)
  })
  return { text, step, usage, fallback }
}

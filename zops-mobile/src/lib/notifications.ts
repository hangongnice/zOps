import { computed, ref, shallowRef, watch } from 'vue'
import { Capacitor } from '@capacitor/core'
import { Duty, type DutyState } from './api'
import { auth, refreshUnread } from './state'

export const inboxSignal = ref(0)
export const online = ref(false)
export const dutyState = shallowRef<DutyState>()
export const onDuty = computed(() => dutyState.value?.enabled === true)
let dutyRead = 0
export const android = Capacitor.getPlatform() === 'android'
export async function readDuty() {
  if (!android || !auth.value) return
  const active = auth.value, id = ++dutyRead
  try {
    const state = await Duty.state()
    if (active === auth.value && id === dutyRead) dutyState.value = state
  } catch (e) {
    if (active === auth.value && id === dutyRead) dutyState.value = undefined
    throw e
  }
}
export function observeInbox() {
  watch(
    auth,
    (account, previous, cleanup) => {
      if (previous && android) void Duty.stop().catch(() => {})
      dutyState.value = undefined
      online.value = false
      if (!account) return
      const c = account.client
      let ws: WebSocket | undefined,
        retry = 0,
        timer = 0,
        disposed = false
      function schedule() {
        if (disposed) return
        clearTimeout(timer)
        timer = window.setTimeout(connect, Math.min(60000, 5000 * 2 ** Math.min(retry++, 4)))
      }
      let queued = false, reading = false, pending = 0
      function update() {
        if (disposed) return
        queued = true
        if (!reading && !pending) pending = window.setTimeout(flush, 50)
      }
      async function flush() {
        pending = 0
        if (disposed) return
        reading = true
        queued = false
        if (android && onDuty.value) void Duty.poke().catch(() => {})
        try {
          await refreshUnread()
        } catch {
          // 消息页仍应刷新，下一次同步负责显示计数错误。
        } finally {
          reading = false
          if (!disposed) {
            inboxSignal.value++
            if (queued) update()
          }
        }
      }
      async function connect() {
        if (disposed) return
        try {
          const r = await c.post<{ ticket: string }>('/notifications/ticket')
          if (disposed) return
          if (!r?.ticket) throw Error('未取得通知票据')
          const socket = new WebSocket(
            c.base.replace(/^http/, 'ws') + '/ws/notifications?ticket=' + encodeURIComponent(r.ticket)
          )
          ws = socket
          socket.onopen = () => {
            if (!disposed) {
              online.value = true
              if (retry) void update()
              retry = 0
            }
          }
          socket.onmessage = (event) => {
            try {
              if (JSON.parse(event.data).type === 'notification') void update()
            } catch {}
          }
          socket.onclose = () => {
            if (!disposed) {
              online.value = false
              schedule()
            }
          }
          socket.onerror = () => socket.close()
        } catch {
          schedule()
        }
      }
      cleanup(() => {
        disposed = true
        clearTimeout(pending)
        clearTimeout(timer)
        ws?.close()
      })
      void connect()
    },
    { flush: 'sync' }
  )
}

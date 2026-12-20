import { ref, watch } from 'vue'
import { Capacitor } from '@capacitor/core'
import { Duty } from './api'
import { auth, unread } from './state'

export const inboxSignal = ref(0)
export const online = ref(false)
export const onDuty = ref(false)
export const android = Capacitor.getPlatform() === 'android'
export async function readDuty() {
  if (!android || !auth.value) return
  const active = auth.value
  const state = await Duty.state()
  if (active === auth.value) onDuty.value = state.enabled
}
export function observeInbox() {
  watch(
    auth,
    (account, previous, cleanup) => {
      if (previous && android) void Duty.stop().catch(() => {})
      onDuty.value = false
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
      async function update() {
        if (disposed) return
        if (android && onDuty.value) void Duty.poke().catch(() => {})
        try {
          const next = await c.get<{ count: number }>('/notifications/unread-count')
          if (!disposed) {
            unread.value = next.count
            inboxSignal.value++
          }
        } catch {
          /* The regular refresh displays service errors. */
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
        clearTimeout(timer)
        ws?.close()
      })
      void connect()
    },
    { flush: 'sync' }
  )
}

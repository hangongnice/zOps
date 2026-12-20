import { computed, onScopeDispose, ref, watch, shallowRef } from 'vue'
import { useRouter } from 'vue-router'
import { api, auth, tell } from '../state'
import { message, ApiError } from '../api'
import { same } from '../rules'
import type { AgentSession, PendingCommandApproval } from '../models'
import type { EntityId } from '../entityId'
import { transcript } from './runtime'
import { useLive } from './live'
import { ask } from '../ui'

export function useConversation(sid: EntityId | null) {
  const router = useRouter()
  const session = shallowRef<AgentSession>(),
    pending = shallowRef<PendingCommandApproval | null>(null)
  const error = ref(''),
    loading = ref(false),
    elapsed = ref(''),
    held = ref(false),
    deciding = ref(false)
  const turns = computed(() => (session.value ? transcript(session.value) : []))
  const running = computed(() => session.value?.running === true)
  const path = '/agent/sessions/' + sid
  let disposed = false,
    started = 0,
    clock = 0,
    version = 0
  async function refresh() {
    if (!sid || disposed) return
    const seq = ++version,
      c = api()
    loading.value = true
    try {
      const s = await c.get<AgentSession>(path)
      if (!same(s.id, sid)) throw Error('会话与当前目标不匹配')
      const next = s.running ? await c.get<PendingCommandApproval | null>(path + '/pending-approval') : null
      if (seq !== version || !c.active) return
      if (
        pending.value?.callId !== next?.callId ||
        pending.value?.command !== next?.command ||
        pending.value?.hostId !== next?.hostId
      )
        pending.value = next
      session.value = s
      error.value = ''
    } catch (e) {
      if (seq !== version) return
      if (e instanceof ApiError && [401, 403, 404].includes(e.code)) session.value = undefined
      error.value = message(e)
      pending.value = null
    } finally {
      if (seq === version) loading.value = false
    }
  }
  const live = useLive(sid, running, () => {
    if (!deciding.value) void refresh()
  })
  watch(running, (on) => {
    clearInterval(clock)
    if (!on) return
    started = Date.now()
    const tick = () => {
      const seconds = Math.floor((Date.now() - started) / 1000)
      elapsed.value = seconds + ' 秒'
      if (
        seconds > 0 &&
        seconds % (live.fallback.value ? 4 : 10) === 0 &&
        !document.hidden &&
        !loading.value &&
        !deciding.value
      )
        void refresh()
    }
    tick()
    clock = window.setInterval(tick, 1000)
  })
  if (sid) void refresh()
  onScopeDispose(() => {
    disposed = true
    version++
    clearInterval(clock)
  })
  async function decide(action: 'stop' | 'yes' | 'no') {
    if (held.value || deciding.value || !sid) return
    deciding.value = true
    const c = api(),
      v = pending.value,
      stop = action === 'stop',
      approve = action === 'yes'
    try {
      if (!stop && !v?.callId) return
      const title = stop ? '停止排查' : approve ? '批准执行' : '拒绝执行'
      const body = stop
        ? '请求停止后续步骤。已经完成的操作不会撤销。'
        : [v?.hostName, v?.reason, v?.command].join('\n')
      if (!(await ask(title + '？', body, title, approve)) || disposed) return
      if (!stop) {
        const fresh = await c.get<PendingCommandApproval | null>(path + '/pending-approval')
        if (
          !fresh ||
          fresh.callId !== v?.callId ||
          fresh.hostId !== v?.hostId ||
          fresh.command !== v?.command
        ) {
          await refresh()
          tell('操作已变化，请核对最新确认请求')
          return
        }
      }
      held.value = true
      if (stop) await c.post(path + '/cancel')
      else await c.post(path + '/approve', { callId: v?.callId, approved: approve })
      await refresh()
      if (!error.value) held.value = false
    } catch (e) {
      tell(message(e))
    } finally {
      deciding.value = false
    }
  }
  function handoff(reportId: EntityId) {
    if (auth.value?.enterprise && sid) router.push('/handoff?session=' + sid + '&report=' + reportId)
  }
  return {
    session,
    pending,
    turns,
    running,
    loading,
    elapsed,
    held,
    deciding,
    error,
    refresh,
    live,
    decide,
    handoff
  }
}

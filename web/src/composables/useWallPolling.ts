import { onActivated, onBeforeUnmount, onDeactivated, onMounted, ref } from 'vue'

/** 同一块监控屏只保留一轮采样，隐藏窗口或切走已固定页签时中止请求。 */
export function useWallPolling(sample: (signal: AbortSignal) => Promise<void>, interval = 10_000) {
  const active = ref(false)
  let attached = false
  let timer: number | undefined
  let pending: AbortController | undefined

  async function refresh() {
    if (!active.value || pending) return
    const request = new AbortController()
    pending = request
    try { await sample(request.signal) }
    finally { if (pending === request) pending = undefined }
  }
  function stop() {
    active.value = false
    window.clearInterval(timer)
    pending?.abort()
    pending = undefined
  }
  function sync() {
    if (!attached || document.visibilityState === 'hidden') { stop(); return }
    if (active.value) return
    active.value = true
    void refresh()
    timer = window.setInterval(refresh, interval)
  }
  function enter() { attached = true; sync() }
  function leave() { attached = false; stop() }
  onMounted(() => { document.addEventListener('visibilitychange', sync); enter() })
  onActivated(enter)
  onDeactivated(leave)
  onBeforeUnmount(() => { document.removeEventListener('visibilitychange', sync); leave() })
  return { active, refresh }
}

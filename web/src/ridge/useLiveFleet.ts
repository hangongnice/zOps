import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, shallowRef, watch, type Ref } from 'vue'
import { getLiveSnapshot, type LiveSample, type MonitorSummary } from '@/api/monitor'
import { unwrapResult, toErrorText } from '@/api/http'
import { byHost, liveTrend, mergeWindow, gapMs } from './live'

export function useLiveFleet(paused: Ref<boolean>) {
  const summary = shallowRef<MonitorSummary>()
  const samples = shallowRef<LiveSample[]>([])
  const error = ref('')
  const end = ref(0)
  const trend = computed(() => liveTrend(samples.value))
  const history = computed(() => byHost(samples.value))
  const latest = computed(() => summary.value?.hosts?.reduce((max, h) => {
    const at = h.collectedAt ? Date.parse(h.collectedAt) : 0
    return at > max ? at : max
  }, 0) ?? 0)
  const stamp = computed(() => latest.value ? new Date(latest.value).toLocaleTimeString('zh-CN', { hour12: false }) : '')
  const current = computed(() => !!trend.value.length &&
    end.value - Date.parse(trend.value[trend.value.length - 1].at) <= gapMs &&
    summary.value?.hosts.some(h => h.cpu != null || h.mem != null))

  let timer: number | undefined
  let controller: AbortController | undefined
  let active = false
  let lastFull = 0

  function stop() {
    window.clearTimeout(timer)
    controller?.abort()
    controller = undefined
  }
  async function sync(full = true) {
    stop()
    if (!active || paused.value || document.hidden) return
    const ac = controller = new AbortController()
    const after = full || end.value - lastFull >= 60_000 ? 0 : end.value
    try {
      const snapshot = await unwrapResult(getLiveSnapshot(after, ac.signal))
      if (ac.signal.aborted) return
      const prev = summary.value
      const scopeChanged = prev && (prev.total !== snapshot.summary.total ||
        prev.hosts.some((h, i) => snapshot.summary.hosts[i]?.hostId !== h.hostId))
      summary.value = snapshot.summary
      samples.value = mergeWindow(after ? samples.value : [], snapshot)
      end.value = Date.parse(snapshot.end)
      if (!after) lastFull = end.value
      else if (scopeChanged) lastFull = 0
      error.value = ''
    } catch (e) {
      if (ac.signal.aborted) return
      summary.value = undefined
      samples.value = []
      end.value = 0
      error.value = toErrorText(e, '主机指标暂时无法读取')
    } finally {
      if (!ac.signal.aborted) {
        controller = undefined
        timer = window.setTimeout(() => void sync(false), error.value ? 5000 : 2000)
      }
    }
  }
  const resume = () => { void sync() }
  function start() {
    if (active) return
    active = true
    document.addEventListener('visibilitychange', resume)
    resume()
  }
  function pause() {
    active = false
    document.removeEventListener('visibilitychange', resume)
    stop()
  }
  watch(paused, resume)
  onMounted(start)
  onActivated(start)
  onDeactivated(pause)
  onBeforeUnmount(pause)
  return { summary, stamp, current, trend, history, error, sync }
}

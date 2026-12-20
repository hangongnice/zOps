import { readonly, ref, watch, type WatchSource } from 'vue'

/** 仅延迟视觉提示。表单禁用、请求互斥和权限判断仍使用原始状态。 */
export function useDelayedLoading(pending: WatchSource<boolean>, delay = 200) {
  const visible = ref(false)
  watch(pending, (busy, _, cleanup) => {
    visible.value = false
    if (!busy) return
    const timer = window.setTimeout(() => { visible.value = true }, delay)
    cleanup(() => window.clearTimeout(timer))
  }, { immediate: true, flush: 'sync' })
  return readonly(visible)
}

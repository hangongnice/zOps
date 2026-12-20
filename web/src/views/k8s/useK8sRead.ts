import { ref, shallowRef, watch } from 'vue'
import { toErrorText } from '@/api/http'

/** A new scope (including a refresh) invalidates both old data and late responses. */
export function useK8sRead<T>(read: (signal: AbortSignal) => Promise<T>, scope: () => unknown) {
  const data = shallowRef<T>()
  const error = ref('')
  const loading = ref(true)
  const refreshKey = ref(0)
  watch(
    [scope, refreshKey],
    async (_, __, onCleanup) => {
      const request = new AbortController()
      onCleanup(() => request.abort())
      data.value = undefined
      error.value = ''
      loading.value = true
      try {
        const next = await read(request.signal)
        if (!request.signal.aborted) data.value = next
      } catch (cause) {
        if (!request.signal.aborted) error.value = toErrorText(cause, '读取集群数据失败')
      } finally {
        if (!request.signal.aborted) loading.value = false
      }
    },
    { immediate: true, flush: 'sync' },
  )
  return {
    data,
    error,
    loading,
    refresh: () => {
      refreshKey.value++
    },
  }
}

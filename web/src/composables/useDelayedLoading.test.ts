import { effectScope, ref } from 'vue'
import { expect, it, vi } from 'vitest'
import { useDelayedLoading } from './useDelayedLoading'

it('快速请求不闪遮罩，连续请求重新计时，卸载取消定时器', () => {
  vi.useFakeTimers()
  const scope = effectScope()
  try {
    const pending = ref(true)
    const delayed = scope.run(() => useDelayedLoading(pending))!
    vi.advanceTimersByTime(199)
    expect(delayed.value).toBe(false)
    pending.value = false
    pending.value = true
    vi.advanceTimersByTime(199)
    expect(delayed.value).toBe(false)
    vi.advanceTimersByTime(1)
    expect(delayed.value).toBe(true)
    pending.value = false
    expect(delayed.value).toBe(false)
    pending.value = true
    scope.stop()
    vi.advanceTimersByTime(500)
    expect(delayed.value).toBe(false)
  } finally { scope.stop(); vi.useRealTimers() }
})

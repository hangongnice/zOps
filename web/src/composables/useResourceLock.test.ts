import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, ref, nextTick } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'

const api = vi.hoisted(() => ({ getLock: vi.fn(), getLocksBatch: vi.fn() }))
vi.mock('@/api/collaboration', () => api)
import { useResourceLock, useResourceLocks } from './useResourceLock'

afterEach(() => { vi.resetAllMocks(); vi.restoreAllMocks(); vi.useRealTimers() })

describe('资源锁查询生命周期', () => {
  it('单个与批量保留不同周期，重复启动和停用均幂等', async () => {
    vi.useFakeTimers()
    api.getLock.mockResolvedValue({ code: 0, data: null })
    api.getLocksBatch.mockResolvedValue({ code: 0, data: [] })
    const page = mount(defineComponent({ setup() {
      const one = useResourceLock('HOST', 7)
      const many = useResourceLocks('HOST', [7])
      return { one, many }
    }, render: () => null }))
    try {
      for (const check of [page.vm.one, page.vm.many]) check.startAutoRefresh()
      await vi.advanceTimersByTimeAsync(60_000)
      expect(api.getLock).toHaveBeenCalledTimes(5)
      expect(api.getLocksBatch).toHaveBeenCalledTimes(4)
      for (const check of [page.vm.one, page.vm.many]) {
        check.stopAutoRefresh()
        check.stopAutoRefresh()
      }
      await vi.advanceTimersByTimeAsync(60_000)
      expect(api.getLock).toHaveBeenCalledTimes(5)
      expect(api.getLocksBatch).toHaveBeenCalledTimes(4)
    } finally { page.unmount() }
  })

  it('异步列表到达立即拉取，重排不重发，换范围后丢弃旧结果', async () => {
    const ids = ref<number[]>([])
    let delayed!: (value: unknown) => void
    api.getLocksBatch.mockReturnValueOnce(new Promise(resolve => { delayed = resolve }))
      .mockResolvedValueOnce({ code: 0, data: [{ resourceType: 'GROUP', resourceId: 4, username: 'new' }] })
    let state!: ReturnType<typeof useResourceLocks>
    const wrapper = mount(defineComponent({ setup() {
      state = useResourceLocks('GROUP', () => ids.value)
      return () => null
    } }))
    try {
      expect(api.getLocksBatch).not.toHaveBeenCalled()
      ids.value = [2, 3, 2]
      await nextTick()
      expect(api.getLocksBatch).toHaveBeenCalledWith('GROUP', [2, 3])
      ids.value = [3, 2]
      await nextTick()
      expect(api.getLocksBatch).toHaveBeenCalledTimes(1)
      ids.value = [4]
      await flushPromises()
      delayed({ code: 0, data: [{ resourceType: 'GROUP', resourceId: 2, username: 'old' }] })
      await flushPromises()
      expect([...state.locks.value.keys()]).toEqual([4])
      expect(state.getLockInfo(4)?.username).toBe('new')
      ids.value = []
      await nextTick()
      expect(state.locks.value.size).toBe(0)
      expect(api.getLocksBatch).toHaveBeenCalledTimes(2)
    } finally { wrapper.unmount() }
  })

  it.each([1, 200, 201, 800, 1001, 5000])('%i 个资源去重分批，同范围并发刷新只查询一次', async count => {
    const ids = Array.from({ length: count }, (_, i) => i + 1)
    let active = 0, peak = 0
    api.getLocksBatch.mockImplementation(async () => {
      peak = Math.max(++active, peak)
      await Promise.resolve()
      active--
      return { code: 0, data: [] }
    })
    let state!: ReturnType<typeof useResourceLocks>
    const wrapper = mount(defineComponent({ setup() {
      state = useResourceLocks('HOST', [...ids, ...ids])
      return () => null
    } }))
    try {
      await Promise.all([state.checkLocks(), state.checkLocks()])
      const parts = api.getLocksBatch.mock.calls.map(call => call[1] as number[])
      expect(parts.length).toBe(Math.ceil(count / 200))
      expect(parts.every(chunk => chunk.length <= 200)).toBe(true)
      expect(parts.flat()).toEqual(ids)
      expect(peak).toBeLessThanOrEqual(4)
      expect(state.locks.value.size).toBe(count)
      expect(state.loading.value).toBe(false)
    } finally { wrapper.unmount() }
  })

  it('批量查询在卸载后返回，不回写锁状态', async () => {
    vi.useFakeTimers()
    let resolve!: (value: unknown) => void
    api.getLocksBatch.mockReturnValueOnce(new Promise(r => { resolve = r }))
    let state!: ReturnType<typeof useResourceLocks>
    const wrapper = mount(defineComponent({ setup() { state = useResourceLocks('HOST', [7]); return () => null } }))
    expect(api.getLocksBatch).toHaveBeenCalledTimes(1)
    wrapper.unmount()
    resolve({ code: 0, data: [{ username: 'alice', resourceType: 'HOST', resourceId: 7 }] })
    await Promise.resolve(); await Promise.resolve(); await flushPromises()
    expect(state.locks.value.size).toBe(0)
    await vi.advanceTimersByTimeAsync(40000)
    expect(api.getLocksBatch).toHaveBeenCalledTimes(1)
  })
  it.each([1, 30])('%i 台主机每次轮询只发一个请求，隐藏时暂停并在恢复后刷新', async (count) => {
    vi.useFakeTimers()
    let visibility: DocumentVisibilityState = 'visible'
    vi.spyOn(document, 'visibilityState', 'get').mockImplementation(() => visibility)
    api.getLocksBatch.mockResolvedValue({ code: 0, data: [] })
    const ids = Array.from({ length: count }, (_, i) => i + 1)
    const wrapper = mount(defineComponent({ setup() { useResourceLocks('HOST', ids); return () => null } }))
    await Promise.resolve(); await Promise.resolve()
    expect(api.getLocksBatch).toHaveBeenCalledTimes(1)
    expect(api.getLocksBatch).toHaveBeenLastCalledWith('HOST', ids)
    expect(api.getLock).not.toHaveBeenCalled()
    visibility = 'hidden'; document.dispatchEvent(new Event('visibilitychange'))
    await vi.advanceTimersByTimeAsync(60000)
    expect(api.getLocksBatch).toHaveBeenCalledTimes(1)
    visibility = 'visible'; document.dispatchEvent(new Event('visibilitychange'))
    await Promise.resolve()
    expect(api.getLocksBatch).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })
  it('仅接受请求范围内的锁，失败时不清除已有状态', async () => {
    api.getLocksBatch.mockResolvedValueOnce({ code: 0, data: [
      { resourceType: 'HOST', resourceId: 1, username: 'alice' },
      { resourceType: 'HOST', resourceId: 99, username: 'other' },
    ] }).mockRejectedValueOnce(new Error('offline'))
    let state!: ReturnType<typeof useResourceLocks>
    const wrapper = mount(defineComponent({ setup() { state = useResourceLocks('HOST', [1, 2]); return () => null } }))
    await flushPromises()
    expect(state.isLocked(1)).toBe(true)
    expect(state.isLocked(2)).toBe(false)
    expect(state.locks.value.has(99)).toBe(false)
    await state.checkLocks()
    expect(state.isLocked(1)).toBe(true)
    wrapper.unmount()
  })
  it('单资源查询在卸载后返回，不回写锁状态', async () => {
    vi.useFakeTimers()
    let resolve!: (value: unknown) => void
    api.getLock.mockReturnValueOnce(new Promise(r => { resolve = r }))
    let state!: ReturnType<typeof useResourceLock>
    const wrapper = mount(defineComponent({ setup() { state = useResourceLock('HOST', 7); return () => null } }))
    wrapper.unmount()
    resolve({ code: 0, data: { username: 'alice', action: '诊断' } })
    await Promise.resolve(); await flushPromises()
    expect(state.lock.value).toBeNull()
    expect(state.lockedBy.value).toBeNull()
    await vi.advanceTimersByTimeAsync(30000)
    expect(api.getLock).toHaveBeenCalledTimes(1)
  })
})

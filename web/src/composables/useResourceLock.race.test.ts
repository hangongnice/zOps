import { defineComponent } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({ getLock: vi.fn(), getLocksBatch: vi.fn() }))
vi.mock('@/api/collaboration', () => api)
import { useResourceLocks } from './useResourceLock'

describe('协作锁的异步生命周期', () => {
  afterEach(() => { vi.resetAllMocks(); vi.restoreAllMocks() })
  it('页面隐藏后旧请求晚于恢复可见的请求返回时，不覆盖当前锁', async () => {
    let visibility: DocumentVisibilityState = 'visible'
    vi.spyOn(document, 'visibilityState', 'get').mockImplementation(() => visibility)
    let oldDone!: (value: unknown) => void
    api.getLocksBatch.mockReturnValueOnce(new Promise(resolve => { oldDone = resolve }))
      .mockResolvedValueOnce({ code: 0, data: [{ resourceType: 'HOST', resourceId: 7, username: 'new-owner' }] })
    let state!: ReturnType<typeof useResourceLocks>
    const wrapper = mount(defineComponent({ setup() { state = useResourceLocks('HOST', [7]); return () => null } }))
    visibility = 'hidden'; document.dispatchEvent(new Event('visibilitychange'))
    visibility = 'visible'; document.dispatchEvent(new Event('visibilitychange'))
    await flushPromises()
    oldDone({ code: 0, data: [{ resourceType: 'HOST', resourceId: 7, username: 'old-owner' }] })
    await flushPromises()
    expect(state.getLockInfo(7)?.username).toBe('new-owner')
    wrapper.unmount()
  })
})

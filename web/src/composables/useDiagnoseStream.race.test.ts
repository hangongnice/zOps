import { ref } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
const api = vi.hoisted(() => ({ ticket: vi.fn() }))
vi.mock('@/api/agent', () => ({ streamTicket: api.ticket }))
import { useDiagnoseStream } from './useDiagnoseStream'

describe('实时连接时序', () => {
  it('跨过 JS 安全整数和 Java long 边界时逐个接收并去重，不把不同编号当成同一事件', () => {
    const stream = useDiagnoseStream({ running: ref(true), push: vi.fn(), sessionId: () => 1,
      cancelAutoChoose: vi.fn(), onSwitched: vi.fn() })
    try {
      for (const limit of [2n ** 53n, 2n ** 63n, 2n ** 128n]) {
        for (let i = limit - 2n; i <= limit + 2n; i++) {
          const e = new MessageEvent('AssistantText', { data: String(i) })
          Object.defineProperty(e, 'lastEventId', { value: String(i) })
          expect(stream.admit('AssistantText', e)).toBe(String(i))
          expect(stream.admit('AssistantText', e)).toBeNull()
        }
      }
    } finally { stream.dispose() }
  })

  it('K8s 证据撤权时先关闭当前材料会话，结束后不会再次建流', async () => {
    api.ticket.mockResolvedValueOnce({code:409,message:'日志授权已撤回'})
    const id = ref<number | null>(7)
    const running = ref(true)
    const denied = vi.fn(() => { id.value = null; running.value = false; return true })
    const push = vi.fn()
    const stream = useDiagnoseStream({running,push,sessionId:() => id.value,onAccessDenied:denied,
      cancelAutoChoose:vi.fn(),onSwitched:vi.fn()})
    stream.subscribe(7)
    await flushPromises()
    expect(denied).toHaveBeenCalledWith(7,'日志授权已撤回')
    expect(stream.isConnected()).toBe(false)
    expect(push).not.toHaveBeenCalled()
    stream.dispose()
  })
  it('切换后旧换票请求失败不能结束当前会话', async () => {
    let rejectOld!: (reason: unknown) => void
    api.ticket.mockReturnValueOnce(new Promise((_resolve, reject) => { rejectOld = reject }))
      .mockResolvedValueOnce({ code: 0, data: { ticket: 'new' } })
    class FakeStream { readyState = 0; close() {}; onopen = null; onerror = null }
    vi.stubGlobal('EventSource', FakeStream)
    try {
      const running = ref(true); const id = ref<number | null>(1); const push = vi.fn()
      const stream = useDiagnoseStream({ running, push, sessionId: () => id.value, cancelAutoChoose: vi.fn(), onSwitched: vi.fn() })
      stream.subscribe(1); id.value = 2; stream.subscribe(2); await flushPromises()
      rejectOld(new Error('old connection failed')); await flushPromises()
      expect(running.value).toBe(true)
      expect(push).not.toHaveBeenCalled()
      stream.dispose()
    } finally { vi.unstubAllGlobals() }
  })
})

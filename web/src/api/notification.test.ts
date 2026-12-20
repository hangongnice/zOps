import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises } from '@vue/test-utils'

/**
 * 通知通道：关闭后（卸载、退出登录）取票请求可能才回来。
 * 这时票据作废，不能再建 socket，否则会留下一条没人关的连接。
 */

function deferred<T>() {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => { resolve = r })
  return { promise, resolve }
}

class FakeSocket {
  static instances: FakeSocket[] = []
  onmessage: ((ev: { data: string }) => void) | null = null
  onclose: (() => void) | null = null
  onerror: (() => void) | null = null
  closed = false
  constructor(public url: string) {
    FakeSocket.instances.push(this)
  }
  close() {
    this.closed = true
    this.onclose?.()
  }
}

const mocks = vi.hoisted(() => ({ post: vi.fn() }))

vi.mock('@/api/http', () => ({
  http: { post: mocks.post, get: vi.fn(), delete: vi.fn() },
}))

import { openNotificationSocket } from './notification'

beforeEach(() => {
  vi.clearAllMocks()
  FakeSocket.instances = []
  vi.stubGlobal('WebSocket', FakeSocket)
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('openNotificationSocket', () => {
  it('关闭后才拿到票据：不再建立 socket', async () => {
    const ticket = deferred<{ code: number; data: { ticket: string } }>()
    mocks.post.mockReturnValue(ticket.promise)

    const handle = openNotificationSocket(() => {})
    handle.close()

    ticket.resolve({ code: 0, data: { ticket: 'abc' } })
    await flushPromises()

    expect(FakeSocket.instances).toHaveLength(0)
  })

  it('关闭后旧 socket 的 onclose 不会触发重连', async () => {
    mocks.post.mockResolvedValue({ code: 0, data: { ticket: 'abc' } })
    const handle = openNotificationSocket(() => {})
    await flushPromises()
    expect(FakeSocket.instances).toHaveLength(1)

    const socket = FakeSocket.instances[0]!
    handle.close()
    expect(socket.closed).toBe(true)

    // 人为再触发一次关闭回调：没有重连定时器的落地，就不该出现第二条连接。
    socket.onclose?.()
    await flushPromises()
    expect(FakeSocket.instances).toHaveLength(1)
  })
})

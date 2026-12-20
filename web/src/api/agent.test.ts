import { describe, it, expect, vi, beforeEach } from 'vitest'

const { postMock, getMock } = vi.hoisted(() => ({
  // 签名要能接收任意参数，否则断言调用参数时类型过不了
  postMock: vi.fn(async (..._args: any[]) => ({
    code: 0, message: 'ok', data: { text: 'x' },
  })),
  getMock: vi.fn(),
}))

vi.mock('@/api/http', () => ({
  http: {
    post: postMock,
    get: getMock,
    put: vi.fn(),
    delete: vi.fn(),
  },
}))

import { enhancePrompt, autoChoose, getSession } from './agent'

describe('会话消息分页', () => {
  beforeEach(() => getMock.mockReset())

  it('按游标倒序取页并恢复原始顺序，保留事件', async () => {
    getMock.mockResolvedValueOnce({ code: 0, message: 'ok', data: { messages: [{ role: 'user', content: 'c' }], nextBefore: '2', events: [{ id: 5 }] } })
      .mockResolvedValueOnce({ code: 0, message: 'ok', data: { messages: [{ role: 'user', content: 'a' }, { role: 'assistant', content: 'b' }], nextBefore: null } })
    const result = await getSession(7)
    expect(result.data.messages?.map(m => m.content)).toEqual(['a', 'b', 'c'])
    expect(result.data.events).toEqual([{ id: 5 }])
    expect(getMock).toHaveBeenLastCalledWith('/agent/sessions/7/messages', { params: { before: '2' }, signal: undefined })
  })

  it('旧服务端没有分页接口时使用旧接口', async () => {
    getMock.mockResolvedValueOnce({ code: 404, message: 'missing' })
      .mockResolvedValueOnce({ code: 0, message: 'ok', data: { messages: [{ role: 'user', content: 'old' }] } })
    expect((await getSession(7)).data.messages?.[0]?.content).toBe('old')
    expect(getMock).toHaveBeenLastCalledWith('/agent/sessions/7', { signal: undefined })
  })

  it('服务端重复游标时停止，避免无限请求', async () => {
    getMock.mockResolvedValueOnce({ code: 0, message: 'ok', data: { messages: [], nextBefore: '2' } })
      .mockResolvedValueOnce({ code: 0, message: 'ok', data: { messages: [], nextBefore: '2' } })
    await expect(getSession(7)).rejects.toThrow('会话历史游标无效')
    expect(getMock).toHaveBeenCalledTimes(2)
  })
})

/**
 * 同步模型调用的超时口径。
 *
 * <p>回归背景：后端给模型的等待上限是 {@code llm.timeout-seconds}（默认 60 秒），
 * 而 http.ts 的全局默认超时只有 15 秒。「增强提示词」和「结论超时自动选择」
 * 都是同步模型调用，当时没单独放宽超时 —— 带推理的模型思考十几秒很常见，
 * 浏览器会先中断，用户看到一句无厘头的英文超时，而服务端还在继续等模型、
 * 免费额度也已经记了一次。
 *
 * <p>口径与 testMyLlm 一致：70 秒。
 */
describe('同步模型调用的超时', () => {
  beforeEach(() => {
    postMock.mockClear()
  })

  it('增强提示词：单独放宽到 70 秒', () => {
    enhancePrompt('磁盘满了')

    expect(postMock).toHaveBeenCalledTimes(1)
    expect(postMock).toHaveBeenCalledWith(
      '/agent/enhance',
      { text: '磁盘满了' },
      { timeout: 70000 },
    )
  })

  it('结论超时自动选择：同样放宽到 70 秒', () => {
    autoChoose({ options: ['A', 'B'] })

    expect(postMock).toHaveBeenCalledWith(
      '/agent/auto-choose',
      { options: ['A', 'B'] },
      { timeout: 70000 },
    )
  })

  it('输入长度、字符集和选项数不改变同步请求的超时下限', () => {
    for (const token of ['a', '。', '🛠']) for (const size of [1, 2, 7, 63, 256, 4096]) {
      const input = token.repeat(size)
      enhancePrompt(input)
      autoChoose({ options: Array.from({ length: size % 5 + 2 }, (_, n) => input + n) })
      for (const call of postMock.mock.calls.slice(-2)) expect(call[2].timeout).toBeGreaterThan(60_000)
    }
  })

  it('超时值必须大于后端的模型等待上限（60 秒），否则前端先断', () => {
    enhancePrompt('x')
    const cfg = postMock.mock.calls[0][2] as { timeout: number }
    expect(cfg.timeout).toBeGreaterThan(60_000)
  })
})

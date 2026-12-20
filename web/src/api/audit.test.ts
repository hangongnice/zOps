import { beforeEach, describe, expect, it, vi } from 'vitest'

const { getMock } = vi.hoisted(() => ({ getMock: vi.fn() }))
vi.mock('@/api/http', () => ({ http: { get: getMock } }))
import { auditSessionDetail } from './audit'

describe('审计消息分页', () => {
  beforeEach(() => getMock.mockReset())
  it('按游标合并并保持原始消息顺序', async () => {
    getMock.mockResolvedValueOnce({ code: 0, message: 'ok', data: { messages: [{ role: 'tool', content: 'c' }], nextBefore: '2' } })
      .mockResolvedValueOnce({ code: 0, message: 'ok', data: { messages: [{ role: 'user', content: 'a' }, { role: 'assistant', content: 'b' }], nextBefore: null } })
    expect((await auditSessionDetail(7)).data.messages.map(m => m.content)).toEqual(['a', 'b', 'c'])
    expect(getMock).toHaveBeenLastCalledWith('/admin/audit/sessions/7/messages', { params: { before: '2' }, signal: undefined })
  })
  it('旧服务端没有分页接口时继续使用旧接口', async () => {
    getMock.mockResolvedValueOnce({ code: 404, message: 'missing' })
      .mockResolvedValueOnce({ code: 0, message: 'ok', data: { messages: [{ role: 'user', content: 'old' }] } })
    expect((await auditSessionDetail(7)).data.messages[0]?.content).toBe('old')
  })
})

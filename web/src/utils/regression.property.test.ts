import { expect, it } from 'vitest'
import { parseInline } from './markdown'
import { createSseGate } from './sseGate'

it('相邻不同标记按原文顺序解析，链接、粗体与代码都不丢失', () => {
  const parts = [
    ['**重要**', { t: 'b', v: '重要' }],
    ['*斜体*', { t: 'i', v: '斜体' }],
    ['`cmd`', { t: 'code', v: 'cmd' }],
    ['[参考](https://example.org/doc)', { t: 'a', v: '参考', href: 'https://example.org/doc' }],
  ] as const
  for (const a of parts) for (const b of parts) for (const c of parts) {
    for (const sep of [' ', '：', '中文', ' / ']) {
      const text = { t: 'text', v: sep }
      expect(parseInline([a[0], b[0], c[0]].join(sep))).toEqual([a[1], text, b[1], text, c[1]])
    }
  }
})

it('同一会话补发只接受新内容，切换会话后从任意游标独立开始', () => {
  for (const running of [true, false]) for (let size = 1; size <= 20; size++) {
    for (let cut = 0; cut <= size; cut++) {
      const gate = createSseGate()
      gate.prepare(1, false)
      for (let i = 0; i < cut; i++) expect(gate.admit('AssistantText', String(i))).toBe(true)
      expect(gate.prepare(1, true, running)).toBe(false)
      expect(gate.catchUp).toBe(true)
      for (let i = 0; i < size; i++) {
        expect(gate.admit('AssistantText', String(i))).toBe(i >= cut)
        expect(gate.admit('AssistantText', String(i))).toBe(false)
      }
      if (cut) for (const event of ['Cancelled', 'Final', 'Failed']) expect(gate.admit(event, '0')).toBe(true)
      expect(gate.prepare(2, true, running)).toBe(true)
      expect(gate.replaying).toBe(!running)
      expect(gate.catchUp).toBe(true)
      expect(gate.admit('AssistantText', '0')).toBe(true)
      gate.endReplay()
      expect(gate.catchUp || gate.replaying).toBe(false)
      expect(gate.admit('AssistantText', '0')).toBe(false)
      expect(gate.admit('AssistantText', '1')).toBe(true)
    }
  }
})

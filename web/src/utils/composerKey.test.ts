import { describe, it, expect } from 'vitest'
import { isImeComposing, shouldSendOnEnter } from './composerKey'

/**
 * 输入框 Enter 发送的按键判定。
 *
 * 发送快捷键不能只判断 Enter 与修饰键，还要排除输入法组词：
 * 用拼音输入时按 Enter 确认候选词，否则会把半句话直接发出去。
 */

function enter(init: KeyboardEventInit & { keyCode?: number } = {}): KeyboardEvent {
  const e = new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, ...init })
  if (init.keyCode != null) {
    Object.defineProperty(e, 'keyCode', { value: init.keyCode })
  }
  return e
}

describe('composerKey', () => {
  it('普通 Enter 发送', () => {
    expect(shouldSendOnEnter(enter())).toBe(true)
  })

  it('Shift+Enter 不发送（换行）', () => {
    expect(shouldSendOnEnter(enter({ shiftKey: true }))).toBe(false)
  })

  it('输入法组词中的 Enter 不发送', () => {
    expect(shouldSendOnEnter(enter({ isComposing: true }))).toBe(false)
  })

  it('兼容 keyCode=229 的旧输入法实现', () => {
    expect(shouldSendOnEnter(enter({ keyCode: 229 }))).toBe(false)
  })

  it('非 Enter 键不发送', () => {
    expect(shouldSendOnEnter(new KeyboardEvent('keydown', { key: 'a' }))).toBe(false)
  })

  it('isImeComposing 单独可用', () => {
    expect(isImeComposing({ isComposing: true })).toBe(true)
    expect(isImeComposing({ isComposing: false, keyCode: 229 })).toBe(true)
    expect(isImeComposing({ isComposing: false, keyCode: 13 })).toBe(false)
  })
})

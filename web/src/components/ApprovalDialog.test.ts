import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ApprovalDialog from './ApprovalDialog.vue'

const cleanup: (() => void)[] = []
afterEach(() => { cleanup.splice(0).reverse().forEach((fn) => fn()) })
function setup(open = false) {
  const trigger = document.createElement('button')
  document.body.append(trigger)
  trigger.focus()
  const page = mount(ApprovalDialog, { attachTo: document.body,
    props: { open, title: '审批测试', command: 'systemctl restart app', guardReason: '需确认' } })
  cleanup.push(() => { page.unmount(); trigger.remove() })
  return { page, trigger }
}

describe('审批弹窗键盘行为', () => {
  it('安全地聚焦弹窗本身，关闭后还原触发点', async () => {
    const { page, trigger } = setup()
    await page.setProps({ open: true })
    await flushPromises()
    const dialog = document.querySelector<HTMLElement>('[role="dialog"]')!
    expect(dialog.getAttribute('aria-modal')).toBe('true')
    expect(document.activeElement).toBe(dialog)
    await page.setProps({ open: false })
    expect(document.activeElement).toBe(trigger)
  })

  it('仅在提供判定时显示对应风险，没有判定时不标高危', async () => {
    const { page } = setup(true)
    await flushPromises()
    expect(document.querySelector('.badge')?.textContent).toContain('需要确认')
    await page.setProps({ risk: 'MEDIUM' })
    expect(document.querySelector('.badge')?.textContent).toContain('AI 判定：中风险')
  })

  it('输入拒绝理由时仍能用 Esc 关闭', async () => {
    const { page } = setup(true)
    await flushPromises()
    const input = document.querySelector<HTMLInputElement>('.reason')!
    input.focus()
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }))
    expect(page.emitted('dismiss')).toHaveLength(1)
    expect(page.emitted('approve')).toBeUndefined()
  })

  it('Tab 在弹窗首尾循环，背景元素不能夺走焦点', async () => {
    const { trigger } = setup(true)
    await flushPromises()
    const first = document.querySelector<HTMLInputElement>('.reason')!
    const last = document.querySelector<HTMLButtonElement>('.btn.approve')!
    first.focus()
    first.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', shiftKey: true, bubbles: true, cancelable: true }))
    expect(document.activeElement).toBe(last)
    last.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true }))
    expect(document.activeElement).toBe(first)
    trigger.focus()
    expect(document.activeElement?.getAttribute('role')).toBe('dialog')
  })
})

it('高风险审批重新计时，换命令或收起重开不能沿用之前的解锁', async () => {
  vi.useFakeTimers()
  try {
    const { page } = setup()
    await page.setProps({ open:true, risk:'HIGH', target:'测试节点', callId:'a' })
    const approve = () => document.querySelector<HTMLButtonElement>('.btn.approve')!
    expect(document.querySelector('.target')?.textContent).toContain('测试节点')
    expect(approve().textContent).toContain('1.5s')
    await vi.advanceTimersByTimeAsync(1400)
    approve().click()
    await page.setProps({ callId:'b' })
    await vi.advanceTimersByTimeAsync(300)
    approve().click()
    expect(page.emitted('approve')).toBeUndefined()
    await vi.advanceTimersByTimeAsync(1200)
    approve().click()
    expect(page.emitted('approve')).toHaveLength(1)
    await page.setProps({ open:false })
    await page.setProps({ open:true })
    approve().click()
    expect(page.emitted('approve')).toHaveLength(1)
  } finally { vi.useRealTimers() }
})

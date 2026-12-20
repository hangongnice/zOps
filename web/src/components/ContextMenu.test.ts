import { afterEach, describe, expect, it } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import ContextMenu from './ContextMenu.vue'

describe('历史操作菜单键盘支持', () => {
  const cleanup: Array<() => void> = []
  afterEach(() => cleanup.splice(0).forEach(fn => fn()))
  it('打开后方向键循环导航，Esc 关闭并还焦触发按钮', async () => {
    const trigger = document.createElement('button'); document.body.append(trigger); trigger.focus()
    const wrapper = mount(ContextMenu, { props: { open: false, x: 0, y: 0, items: [
      { key: 'delete', label: '删除' }, { key: 'batch', label: '批量删除' },
    ] } })
    cleanup.push(() => { wrapper.unmount(); trigger.remove() })
    await wrapper.setProps({ open: true }); await flushPromises()
    const items = [...document.querySelectorAll<HTMLButtonElement>('[role="menuitem"]')]
    expect(document.activeElement).toBe(items[0])
    items[0]!.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true }))
    expect(document.activeElement).toBe(items[1])
    items[1]!.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true, cancelable: true }))
    expect(document.activeElement).toBe(items[0])
    items[0]!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }))
    expect(wrapper.emitted('close')).toHaveLength(1)
    expect(document.activeElement).toBe(trigger)
  })
  it('菜单项执行后还焦并发送对应操作', async () => {
    const trigger = document.createElement('button'); document.body.append(trigger); trigger.focus()
    const wrapper = mount(ContextMenu, { props: { open: false, x: 0, y: 0, items: [{ key: 'delete', label: '删除' }] } })
    cleanup.push(() => { wrapper.unmount(); trigger.remove() })
    await wrapper.setProps({ open: true }); await flushPromises()
    document.querySelector<HTMLButtonElement>('[role="menuitem"]')!.click()
    expect(wrapper.emitted('select')).toEqual([['delete']])
    expect(document.activeElement).toBe(trigger)
  })
})

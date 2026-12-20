// @vitest-environment jsdom
import { afterEach, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import AnnounceDialog from './AnnounceDialog.vue'

const cleanup: Array<() => void> = []
afterEach(() => cleanup.splice(0).forEach(fn => fn()))

it('公告弹窗获得焦点、支持 Escape 并恢复触发按钮', async () => {
  const trigger = document.createElement('button')
  document.body.append(trigger)
  trigger.focus()
  const wrapper = mount(AnnounceDialog, { attachTo: document.body, props: { open: false } })
  cleanup.push(() => { wrapper.unmount(); trigger.remove() })
  await wrapper.setProps({ open: true })
  await flushPromises()
  const dialog = document.querySelector<HTMLElement>('[role="dialog"]')!
  expect(document.activeElement).toBe(dialog)
  expect(dialog.querySelector('[contenteditable="true"]')?.getAttribute('aria-label')).toBe('公告正文')
  dialog.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }))
  expect(wrapper.emitted('close')).toHaveLength(1)
  await wrapper.setProps({ open: false })
  expect(document.activeElement).toBe(trigger)
})

it('拒绝空排版并在提交前清理正文', async () => {
  const w = mount(AnnounceDialog,{props:{open:true},global:{stubs:{teleport:true}}})
  cleanup.push(() => w.unmount())
  await w.get('input').setValue('维护')
  const body = w.get('[contenteditable]')
  body.element.innerHTML = '<p>&nbsp;<br></p>'
  await body.trigger('input')
  await w.get('.an-btn.primary').trigger('click')
  expect(w.emitted('submit')).toBeUndefined()
  await flushPromises()
  const revised = w.get('.rte-body')
  revised.element.innerHTML = '<p style="font-size:18px">维护时间调整</p>'
  await revised.trigger('input')
  await flushPromises()
  await w.get('.an-btn.primary').trigger('click')
  expect(w.emitted('submit')).toEqual([[{title:'维护',content:'<p>维护时间调整</p>'}]])
})

import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { useEdition } from '@/composables/useEdition'
import OperationGuide from './OperationGuide.vue'

let wrapper: ReturnType<typeof mount>
let main: HTMLElement
beforeEach(() => {
  main = document.createElement('main')
  document.body.append(main)
  vi.spyOn(HTMLElement.prototype, 'getClientRects').mockReturnValue([new DOMRect(300, 80, 100, 32)] as unknown as DOMRectList)
  vi.stubGlobal('requestAnimationFrame', (cb: FrameRequestCallback) => window.setTimeout(cb, 0))
  vi.stubGlobal('cancelAnimationFrame', window.clearTimeout.bind(window))
  useEdition().setEdition('personal')
})
afterEach(() => {
  wrapper.unmount()
  main.remove()
  useEdition().setEdition('')
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})
async function open(page = 'hosts') {
  wrapper = mount(OperationGuide, { attachTo: main, props: {page} })
  await wrapper.get('.guide-trigger').trigger('click')
  await flushPromises()
  await vi.waitFor(() => expect(document.querySelector('.guide-panel')?.getAttribute('data-side')).not.toBeNull())
  return document.querySelector<HTMLElement>('.guide-panel')!
}
it('个人主机只显示本版步骤，键盘可跳步并退出', async () => {
  main.innerHTML = '<button>添加主机</button>'
  const guide = await open()
  expect(guide.textContent).not.toContain('团队')
  expect(guide.querySelectorAll('li')).toHaveLength(3)
  guide.dispatchEvent(new KeyboardEvent('keydown', { key:'ArrowRight' }))
  await flushPromises()
  expect(guide.querySelector('[aria-current]')?.textContent).toContain('测试 SSH')
  expect(guide.textContent).toContain('资产管理当前未显示')
  guide.dispatchEvent(new KeyboardEvent('keydown', { key:'Escape' }))
  await flushPromises()
  expect(document.querySelector('.operation-tour')).toBeNull()
  expect(document.activeElement).toBe(wrapper.get('.guide-trigger').element)
})
it('团队版资产管理可定位到测试按钮，定位不会执行连接测试', async () => {
  useEdition().setEdition('enterprise')
  main.innerHTML = '<div data-host-view="assets"><div class="asset-workspace"><button data-guide="测试连通">测试连通</button></div></div>'
  const test = main.querySelector('button')!
  const clicked = vi.fn()
  test.onclick = clicked
  const guide = await open()
  guide.querySelectorAll<HTMLButtonElement>('.step-title')[2].click()
  await vi.waitFor(() => expect(guide.querySelector('.locate')).not.toBeNull())
  expect(guide.textContent).toContain('只读成员')
  guide.querySelector<HTMLButtonElement>('.locate')!.click()
  expect(document.activeElement).toBe(test)
  expect(clicked).not.toHaveBeenCalled()
})
it('消息中心按版本提供待办和回执说明，切换页面清除浮层', async () => {
  useEdition().setEdition('enterprise')
  const guide = await open('notices')
  expect(guide.textContent).toContain('查看仍需处理的事项')
  await wrapper.setProps({page:'settings'})
  expect(document.querySelector('.operation-tour')).toBeNull()
})

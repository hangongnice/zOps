import { mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import NotFoundView from '@/views/auth/NotFoundView.vue'
const state = vi.hoisted(() => ({ admin: false, push: vi.fn(), back: vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => state }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => state }))
let page: VueWrapper
beforeEach(() => { vi.resetAllMocks(); state.admin = false })
afterEach(() => page?.unmount())
it('显示 404、标题与地址说明', () => {
  page = mount(NotFoundView)
  expect(page.get('.nf-code').text()).toBe('404')
  expect(page.get('h1').text()).toBe('页面不存在')
  expect(page.get('.sk-desc').text()).toContain('页面地址可能有误')
})
it.each([true, false])('管理员=%s 时回到对应工作台', async admin => {
  state.admin = admin; page = mount(NotFoundView)
  await page.get('.sk-btn-primary').trigger('click')
  expect(state.push).toHaveBeenCalledExactlyOnceWith({ name: admin ? 'platform' : 'overview' })
})
it('直接进入错误页时返回工作台', async () => {
  page = mount(NotFoundView)
  await page.get('.sk-btn-ghost').trigger('click')
  expect(state.push).toHaveBeenCalledWith({name:'overview'})
})
it('返回上一页', async () => {
  window.history.replaceState({back:'/hosts'}, '')
  page = mount(NotFoundView)
  await page.get('.sk-btn-ghost').trigger('click')
  window.history.replaceState(null, '')
  expect(state.back).toHaveBeenCalledOnce()
})

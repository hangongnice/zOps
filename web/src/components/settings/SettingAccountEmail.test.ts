import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
const api = vi.hoisted(() => ({ change: vi.fn(), success: vi.fn() }))
vi.mock('@/api/user', () => ({ changeOwnEmail: api.change }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { success: api.success } }))
import SettingAccountEmail from './SettingAccountEmail.vue'
function mountCard() {
  return mount(SettingAccountEmail, { props: { email: 'old@example.com', loaded: true }, global: { stubs: {
    ElDialog: { props: ['modelValue'], template: '<div v-if="modelValue"><slot /><slot name="footer" /></div>' },
    ElButton: { template: '<button><slot /></button>' },
  } } })
}
beforeEach(() => {
  vi.clearAllMocks()
  api.change.mockResolvedValue({ code: 0, data: { email: 'new@example.com' } })
})
describe('账号绑定邮箱修改', () => {
  it('要求当前密码，成功后更新绑定邮箱并关闭弹窗', async () => {
    const card = mountCard()
    await card.get('button').trigger('click')
    await card.get('input[type="email"]').setValue('new@example.com')
    await card.get('form').trigger('submit')
    expect(card.text()).toContain('请输入当前密码')
    expect(api.change).not.toHaveBeenCalled()
    await card.get('input[type="password"]').setValue('current-pass')
    await card.get('form').trigger('submit')
    await flushPromises()
    expect(api.change).toHaveBeenCalledWith('new@example.com', 'current-pass')
    expect(card.emitted('saved')).toEqual([['new@example.com']])
    expect(card.find('form').exists()).toBe(false)
    card.unmount()
  })
  it('邮箱被占用时保留输入并展示服务端错误', async () => {
    api.change.mockResolvedValue({ code: 409, message: '这个邮箱已被其他账号绑定' })
    const card = mountCard()
    await card.get('button').trigger('click')
    await card.get('input[type="email"]').setValue('new@example.com')
    await card.get('input[type="password"]').setValue('current-pass')
    await card.get('form').trigger('submit')
    await flushPromises()
    expect(card.get('[role="alert"]').text()).toContain('这个邮箱已被其他账号绑定')
    expect(card.emitted('saved')).toBeUndefined()
    expect((card.get('input[type="email"]').element as HTMLInputElement).value).toBe('new@example.com')
    card.unmount()
  })
})

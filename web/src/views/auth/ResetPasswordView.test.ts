import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import ResetPasswordView from '@/views/auth/ResetPasswordView.vue'
const state = vi.hoisted(() => ({ reset: vi.fn(), send: vi.fn(), push: vi.fn(), success: vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: state.push }) }))
vi.mock('@/api/auth', () => ({ resetPassword: state.reset, sendResetCode: state.send }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { success: state.success } }))
vi.mock('@/composables/useAuthPageSettings', () => ({ useAuthPageSettings: () => ({ setting: {} }) }))
vi.mock('@/components/auth/AuthShell.vue', () => ({ default: { template: '<main><slot /></main>' } }))
let page: VueWrapper
beforeEach(() => {
  vi.resetAllMocks()
  state.reset.mockResolvedValue({ code: 0 }); state.send.mockResolvedValue({ code: 0 })
  page = mount(ResetPasswordView, { global: { stubs: { RouterLink: true } } })
})
afterEach(() => { page.unmount(); vi.useRealTimers() })
async function fill(account = ' alice@example.com ', code = '123456', password = 'secret123', confirm = password) {
  for (const [id, value] of Object.entries({ account, code, password, confirm })) await page.get(`#reset-${id}`).setValue(value)
}
async function submit() { await page.get('form').trigger('submit'); await flushPromises() }
it.each([
  ['', '123456', 'secret123', 'secret123', '请填写账号或邮箱'],
  ['alice', '', 'secret123', 'secret123', '请输入 6 位验证码'],
  ['alice', 'abcdef', 'secret123', 'secret123', '请输入 6 位验证码'],
  ['alice', '12345', 'secret123', 'secret123', '请输入 6 位验证码'],
  ['alice', '123456', '', '', '新密码至少 8 位'],
  ['alice', '123456', 'short', 'short', '新密码至少 8 位'],
  ['alice', '123456', '12345678', '12345678', '密码不能是纯数字'],
  ['alice', '123456', '１２３４５６７８', '１２３４５６７８', '密码不能是纯数字'],
  ['alice', '123456', 'secret123', 'different', '两次输入的密码不一致'],
])('校验账号=%s 验证码=%s 密码=%s 确认=%s', async (account, code, password, confirm, error) => {
  await fill(account, code, password, confirm); await submit()
  expect(page.get('[role="alert"]').text()).toContain(error)
  expect(state.reset).not.toHaveBeenCalled()
})
it('成功提交裁剪后的账号和验证码，提示并返回登录', async () => {
  await fill(' alice ', ' 123456 '); await submit()
  expect(state.reset).toHaveBeenCalledExactlyOnceWith('alice', '123456', 'secret123')
  expect(state.success).toHaveBeenCalledWith('密码已重置，请用新密码登录')
  expect(state.push).toHaveBeenCalledExactlyOnceWith('/login')
})
it.each([false, true])('显示重置业务/网络错误（网络=%s）并允许重试', async network => {
  if (network) state.reset.mockRejectedValueOnce(new Error('网络中断'))
  else state.reset.mockResolvedValueOnce({ code: 1, message: '验证码过期' })
  await fill(); await submit()
  expect(page.get('[role="alert"]').text()).toContain(network ? '网络中断' : '验证码过期')
  expect(state.push).not.toHaveBeenCalled()
  expect(page.get('button[type="submit"]').attributes('disabled')).toBeUndefined()
  await submit(); expect(state.push).toHaveBeenCalledWith('/login')
})
it('未填写账号不发送验证码', async () => {
  await page.get('.code-btn').trigger('click')
  expect(page.get('[role="alert"]').text()).toBe('请先填写账号或邮箱')
  expect(state.send).not.toHaveBeenCalled()
})
it('发送验证码后倒计时并在卸载时清理计时器', async () => {
  vi.useFakeTimers()
  await fill(); await page.get('.code-btn').trigger('click'); await flushPromises()
  expect(state.send).toHaveBeenCalledExactlyOnceWith('alice@example.com')
  expect(state.success).toHaveBeenCalledWith('如果该账号已绑定邮箱，验证码已发送，请查收')
  expect(page.get('.code-btn').attributes('disabled')).toBeDefined()
  await vi.advanceTimersByTimeAsync(60000)
  expect(page.get('.code-btn').attributes('disabled')).toBeUndefined()
  await page.get('.code-btn').trigger('click'); await flushPromises()
  page.unmount(); expect(vi.getTimerCount()).toBe(0)
})
it.each([false, true])('验证码发送失败（网络=%s）恢复按钮', async network => {
  if (network) state.send.mockRejectedValueOnce(new Error('发送中断'))
  else state.send.mockResolvedValueOnce({ code: 1, message: '发送受限' })
  await fill(); await page.get('.code-btn').trigger('click'); await flushPromises()
  expect(page.get('[role="alert"]').text()).toContain(network ? '发送中断' : '发送受限')
  expect(page.get('.code-btn').attributes('disabled')).toBeUndefined()
})

import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { ref } from 'vue'
import RegisterView from '@/views/auth/RegisterView.vue'

const state = vi.hoisted(() => ({
  setting: null as any,
  register: vi.fn(), sendCode: vi.fn(), push: vi.fn(), setLogin: vi.fn(),
}))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: state.push }), useRoute: () => ({ query: {} }) }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ setLogin: state.setLogin }) }))
vi.mock('@/api/auth', () => ({ registerApi: state.register, sendRegisterEmailCode: state.sendCode }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { success: vi.fn() } }))
vi.mock('@/components/auth/AuthShell.vue', () => ({ default: { template: '<main><slot /></main>' } }))
vi.mock('@/composables/useAuthPageSettings', () => ({
  useAuthPageSettings: () => ({ setting: state.setting, loadingSettings: ref(false), loadSettings: vi.fn() }),
}))
const create = () => mount(RegisterView, { global: { stubs: {
  AuthShell: { template: '<main><slot /></main>' },
  RouterLink: { template: '<a><slot /></a>' },
  CaptchaField: { template: '<button type="button" @click="$emit(\'passed\', \'captcha-proof\')">通过图形验证</button>' },
} } })
const fillAccount = async (wrapper: ReturnType<typeof create>) => {
  await wrapper.get('#reg-username').setValue('setup_user')
  await wrapper.get('#reg-password').setValue('Setup-password-2026.')
  await wrapper.get('#reg-confirm').setValue('Setup-password-2026.')
}

beforeEach(() => {
  vi.clearAllMocks()
  state.setting = ref({ initialSetupRequired: true, registrationEnabled: true, registrationEmailVerify: false })
  state.register.mockResolvedValue({ code: 0, data: { username: 'setup_user', nickname: '初始账号', admin: false } })
  state.sendCode.mockResolvedValue({ code: 0, data: { sent: true } })
})

describe('initial setup and team registration', () => {
  it('requires an explicit edition choice and an email before creating the initial account', async () => {
    const wrapper = create()
    expect(wrapper.find('#reg-username').exists()).toBe(false)
    expect(wrapper.get('button.submit').attributes('disabled')).toBeDefined()
    await wrapper.get('input[value="personal"]').setValue(true)
    await wrapper.get('button.submit').trigger('click')
    await fillAccount(wrapper)
    await wrapper.get('button.submit').trigger('click')
    expect(state.register).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('初始化凭据')
    await wrapper.get('#reg-setup-token').setValue('fixture-setup-token-0123456789abcdef')
    await wrapper.get('button.submit').trigger('click')
    expect(wrapper.text()).toContain('有效的邮箱')
    expect(wrapper.find('#reg-code').exists()).toBe(false)
    await wrapper.get('#reg-email').setValue('setup@example.test')
    await wrapper.get('button.submit').trigger('click')
    expect(state.register).not.toHaveBeenCalled()
    await wrapper.get('.swipe-knob').trigger('keydown',{key:'End'})
    await wrapper.get('.swipe-knob').trigger('keydown',{key:'Enter'})
    await flushPromises()
    expect(state.register).toHaveBeenCalledWith(expect.objectContaining({ deploymentMode: 'personal', email: 'setup@example.test', setupToken: 'fixture-setup-token-0123456789abcdef' }))
    wrapper.unmount()
  })

  it('submits the selected team edition rather than silently choosing personal', async () => {
    state.register.mockResolvedValueOnce({ code: 0, data: { username: 'setup_user', nickname: '管理员', admin: true } })
    const wrapper = create()
    await wrapper.get('input[value="enterprise"]').setValue(true)
    await wrapper.get('button.submit').trigger('click')
    await fillAccount(wrapper)
    await wrapper.get('#reg-setup-token').setValue('fixture-setup-token-0123456789abcdef')
    await wrapper.get('#reg-email').setValue('admin@example.test')
    await wrapper.get('button.submit').trigger('click')
    expect(state.register).not.toHaveBeenCalled()
    await wrapper.get('.swipe-knob').trigger('keydown',{key:'End'})
    await wrapper.get('.swipe-knob').trigger('keydown',{key:'Enter'})
    await flushPromises()
    expect(state.register).toHaveBeenCalledWith(expect.objectContaining({ deploymentMode: 'enterprise' }))
    expect(state.push).toHaveBeenCalledWith({ name: 'welcome', query: { entry: 'auto' } })
    wrapper.unmount()
  })

  it('个人版需要邮箱验证码但不显示或发送邀请码', async () => {
    state.setting.value = { deploymentMode: 'personal', initialSetupRequired: false, registrationEnabled: true, registrationEmailVerify: true, registrationInvitationRequired: false }
    const wrapper = create()
    expect(wrapper.find('#reg-invitation').exists()).toBe(false)
    await fillAccount(wrapper)
    await wrapper.get('#reg-email').setValue('personal@example.test')
    await wrapper.get('#reg-code').setValue('123456')
    await wrapper.get('button.submit').trigger('click')
    expect(state.register).not.toHaveBeenCalled()
    await wrapper.get('.swipe-knob').trigger('keydown',{key:'End'})
    await wrapper.get('.swipe-knob').trigger('keydown',{key:'Enter'})
    await flushPromises()
    expect(state.register).toHaveBeenCalledWith(expect.objectContaining({ email: 'personal@example.test', inviteCode: undefined, deploymentMode: undefined }))
    wrapper.unmount()
  })

  it('requires team email verification and passes graphical proof before requesting the email code', async () => {
    state.setting.value = { initialSetupRequired: false, registrationEnabled: true, registrationEmailVerify: true }
    const wrapper = create()
    expect(wrapper.find('input[name="deploymentMode"]').exists()).toBe(false)
    await wrapper.get('#reg-invitation').setValue('abcdefghijklmnopqrstuvwx')
    await fillAccount(wrapper)
    await wrapper.get('#reg-email').setValue('member@example.test')
    await wrapper.get('button.submit').trigger('click')
    expect(state.register).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('邮箱验证码')
    await wrapper.get('.code-btn').trigger('click')
    expect(state.sendCode).not.toHaveBeenCalled()
    const pass = document.body.querySelector('.captcha-modal button:not(.cm-close)') as HTMLButtonElement
    pass.click(); await flushPromises()
    expect(state.sendCode).toHaveBeenCalledWith('member@example.test', 'captcha-proof', 'abcdefghijklmnopqrstuvwx')
    await wrapper.get('#reg-code').setValue('123456')
    await wrapper.get('button.submit').trigger('click')
    expect(state.register).not.toHaveBeenCalled()
    await wrapper.get('.swipe-knob').trigger('keydown',{key:'End'})
    await wrapper.get('.swipe-knob').trigger('keydown',{key:'Enter'})
    await flushPromises()
    expect(state.register).toHaveBeenCalledWith(expect.objectContaining({ email: 'member@example.test', code: '123456', inviteCode: 'abcdefghijklmnopqrstuvwx', deploymentMode: undefined }))
    wrapper.unmount()
  })
})

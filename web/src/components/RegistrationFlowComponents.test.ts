import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'
import RegistrationInvitationCard from './RegistrationInvitationCard.vue'
import RegistrationTeamDialog from './RegistrationTeamDialog.vue'
import TeamJoinRequestsCard from './TeamJoinRequestsCard.vue'
import { provideTeamOnboarding, useTeamOnboarding } from '@/composables/useTeamOnboarding'

const api = vi.hoisted(() => ({ list: vi.fn(), issue: vi.fn(), revoke: vi.fn(), state: vi.fn(), apply: vi.fn(), requests: vi.fn(), review: vi.fn(), success: vi.fn(), error: vi.fn(), logout: vi.fn(), clearAuth: vi.fn(), clearHosts: vi.fn(), replace: vi.fn() }))
vi.mock('@/api/registration', () => ({ listRegistrationInvitations: api.list, issueRegistrationInvitation: api.issue,
  revokeRegistrationInvitation: api.revoke, getRegistrationOnboarding: api.state, applyRegistrationTeam: api.apply,
  listTeamJoinRequests: api.requests, reviewTeamJoinRequest: api.review }))
vi.mock('@/api/auth', () => ({ logoutApi: api.logout }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ clear: api.clearAuth }) }))
vi.mock('@/stores/host', () => ({ useHostStore: () => ({ clear: api.clearHosts }) }))
vi.mock('vue-router', () => ({ useRouter: () => ({ replace: api.replace }) }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { success: api.success, error: api.error } }))
const ElTable = defineComponent({ props: ['data'], setup(props, { slots }) {
  provide('rows', () => props.data || []); return () => h('div', slots.default?.())
} })
const ElTableColumn = defineComponent({ props: ['prop'], setup(props, { slots }) {
  const rows = inject<() => any[]>('rows', () => [])
  return () => h('div', rows().map(row => slots.default?.({ row }) || String(row[props.prop] || '')))
} })
const stubs = {
  ElTable, ElTableColumn,
  'el-dialog': { props: ['modelValue'], template: '<section v-if="modelValue"><slot /><slot name="footer" /></section>' },
  'el-button': { template: '<button><slot /></button>' },
  'el-select': { props: ['modelValue'], emits: ['update:modelValue'], template: '<select :value="modelValue" @change="$emit(\'update:modelValue\', Number($event.target.value))"><slot /></select>' },
  'el-option': { props: ['value', 'label'], template: '<option :value="value">{{ label }}</option>' },
}
const options = { stubs, directives: { loading: {} } }
beforeEach(() => {
  vi.clearAllMocks()
  api.list.mockResolvedValue({ code: 0, data: [{ id: 1, maskedCode: '••••uvwx', status: 'ACTIVE' }] })
  api.issue.mockResolvedValue({ code: 0, data: { code: 'abcdefghijklmnopqrstuvwx', invitation: { id: 1 } } })
  api.revoke.mockResolvedValue({ code: 0 })
  api.state.mockResolvedValue({ code: 0, data: { required: true, teams: [{ id: 2, name: '测试组' }], pendingTeam: null } })
  api.apply.mockResolvedValue({ code: 0 })
  api.logout.mockResolvedValue({ code: 0 })
  api.requests.mockResolvedValue({ code: 0, data: [{ id: 7, username: 'new_member', nickname: '新成员' }] })
  api.review.mockResolvedValue({ code: 0 })
})
describe('registration invitation and group onboarding', () => {
  it('弹窗和引导共享状态，申请成功立即更新，审核退回后重新选组', async () => {
    const Guide = defineComponent({
      setup() {
        const { state, load } = useTeamOnboarding()
        void load()
        return () => h('button', { class: 'check-status', onClick: load }, state.value?.pendingTeam || '查询')
      },
    })
    const Page = defineComponent({
      setup() {
        provideTeamOnboarding()
        return () => h('div', [h(Guide), h(RegistrationTeamDialog)])
      },
    })
    const page = mount(Page, { global: options })
    await flushPromises()
    expect(api.state).toHaveBeenCalledOnce()
    await page.get('select').setValue('2')
    await page.findAll('button').find(b => b.text() === '申请加入')!.trigger('click')
    await flushPromises()
    expect(page.get('.check-status').text()).toBe('测试组')
    expect(page.find('select').exists()).toBe(false)
    await page.get('.check-status').trigger('click')
    await flushPromises()
    expect(page.get('.check-status').text()).toBe('查询')
    expect(page.find('select').exists()).toBe(true)
    expect(page.findAll('button').find(b => b.text() === '申请加入')!.attributes('disabled')).toBeDefined()
    page.unmount()
  })
  it('shows the new code only on generation and can revoke it', async () => {
    const wrapper = mount(RegistrationInvitationCard, { global: options }); await flushPromises()
    expect(wrapper.find('input').exists()).toBe(false)
    await wrapper.findAll('button').find(b => b.text() === '生成邀请码')!.trigger('click'); await flushPromises()
    expect(wrapper.get('input').element.value).toBe('abcdefghijklmnopqrstuvwx')
    expect(wrapper.get('input').attributes('readonly')).toBeDefined()
    await wrapper.findAll('button').find(b => b.text() === '撤销')!.trigger('click'); await flushPromises()
    expect(api.revoke).toHaveBeenCalledWith(1); expect(wrapper.find('input').exists()).toBe(false)
    wrapper.unmount()
  })
  it('requires a group choice and submits an application instead of claiming membership', async () => {
    const wrapper = mount(RegistrationTeamDialog, { global: options }); await flushPromises()
    const submit = () => wrapper.findAll('button').find(b => b.text() === '申请加入')!
    expect(submit().attributes('disabled')).toBeDefined()
    await wrapper.get('select').setValue('2'); await submit().trigger('click'); await flushPromises()
    expect(api.apply).toHaveBeenCalledWith(2)
    expect(api.success).toHaveBeenCalledWith('申请已提交，等待组长审核')
    expect(wrapper.find('select').exists()).toBe(false)
    wrapper.unmount()
  })
  it('does not prompt old accounts and keeps a failed application visible', async () => {
    api.state.mockResolvedValueOnce({ code: 0, data: { required: false, teams: [], pendingTeam: null } })
    const old = mount(RegistrationTeamDialog, { global: options }); await flushPromises()
    expect(old.find('select').exists()).toBe(false); old.unmount()
    api.apply.mockResolvedValueOnce({ code: 400, message: '组别已经解散' })
    const wrapper = mount(RegistrationTeamDialog, { global: options }); await flushPromises()
    await wrapper.get('select').setValue('2')
    await wrapper.findAll('button').find(b => b.text() === '申请加入')!.trigger('click'); await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('组别已经解散')
    expect(wrapper.find('select').exists()).toBe(true); wrapper.unmount()
  })
  it('无组时可退出，服务端失败保留会话', async () => {
    api.state.mockResolvedValueOnce({ code: 0, data: { required: true, teams: [], pendingTeam: null } })
    api.logout.mockResolvedValueOnce({ code: 500, message: '服务端退出失败' }).mockResolvedValueOnce({ code: 0 })
    const wrapper = mount(RegistrationTeamDialog, { global: options }); await flushPromises()
    const exit = () => wrapper.findAll('button').find(b => b.text() === '退出登录')!
    await exit().trigger('click'); await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('服务端退出失败')
    expect(api.clearAuth).not.toHaveBeenCalled()
    await exit().trigger('click'); await flushPromises()
    expect(api.logout).toHaveBeenCalledTimes(2)
    expect(api.clearAuth).toHaveBeenCalledOnce(); expect(api.clearHosts).toHaveBeenCalledOnce()
    expect(api.replace).toHaveBeenCalledWith('/login'); wrapper.unmount()
  })
  it('首次加载失败时可重试并在组别出现后提交申请', async () => {
    api.state.mockRejectedValueOnce(new Error('网络错误'))
    const wrapper = mount(RegistrationTeamDialog, { global: options }); await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('网络错误')
    expect(wrapper.findAll('button').some(b => b.text() === '退出登录')).toBe(true)
    await wrapper.findAll('button').find(b => b.text() === '刷新')!.trigger('click'); await flushPromises()
    await wrapper.get('select').setValue('2')
    await wrapper.findAll('button').find(b => b.text() === '申请加入')!.trigger('click'); await flushPromises()
    expect(api.apply).toHaveBeenCalledWith(2); wrapper.unmount()
  })
  it('submits the team leader review with the correct team and request', async () => {
    const wrapper = mount(TeamJoinRequestsCard, { props: { teamId: 2 }, global: options }); await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '通过')!.trigger('click'); await flushPromises()
    expect(api.review).toHaveBeenCalledWith(2, 7, true)
    expect(wrapper.emitted('reviewed')).toHaveLength(1); wrapper.unmount()
  })
})

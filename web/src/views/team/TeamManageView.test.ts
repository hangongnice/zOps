vi.mock('@/components/TeamJoinRequestsCard.vue', () => ({ default: { template: '<div />' } }))
import { useActiveTeam } from '@/composables/useActiveTeam'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'

const api = vi.hoisted(() => ({
  getMe: vi.fn(),
  getMyTeams: vi.fn(),
  getTeamDetail: vi.fn(),
  getArchivedTeams: vi.fn(),
  getDissolutionDependencies: vi.fn(),
  listInvitationHistory: vi.fn(),
  listApprovals: vi.fn(),
  deleteTeam: vi.fn(),
  updateMemberRole: vi.fn(),
  alert: vi.fn(),
  createTeam: vi.fn(),
  listMyInvitations: vi.fn(),
  listTeamInvitations: vi.fn(),
  acceptInvitation: vi.fn(),
  rejectInvitation: vi.fn(),
  cancelInvitation: vi.fn(),
  error: vi.fn(),
  success: vi.fn(),
  confirm: vi.fn(),
  invitable: vi.fn(), invite: vi.fn(), push: vi.fn(),
}))

vi.mock('@/api/user', () => ({ getMe: api.getMe }))
vi.mock('vue-router', () => ({ onBeforeRouteLeave: vi.fn(), useRouter: () => ({ push: api.push }) }))
vi.mock('@/api/team', () => ({
  getMyTeams: api.getMyTeams,
  getTeamDetail: api.getTeamDetail,
  getArchivedTeams: api.getArchivedTeams,
  getDissolutionDependencies: api.getDissolutionDependencies,
  listInvitationHistory: api.listInvitationHistory,
  createTeam: api.createTeam,
  listMyInvitations: api.listMyInvitations,
  getInvitableUsers: api.invitable,
  inviteMember: api.invite,
  listTeamInvitations: api.listTeamInvitations,
  acceptInvitation: api.acceptInvitation,
  rejectInvitation: api.rejectInvitation,
  cancelInvitation: api.cancelInvitation,
  removeMember: vi.fn(),
  updateMemberRole: api.updateMemberRole,
  deleteTeam: api.deleteTeam,
  leaveTeam: vi.fn(),
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { error: api.error, success: api.success },
  ElMessageBox: { confirm: api.confirm, alert: api.alert },
}))
vi.mock('@/api/approval', () => ({ listApprovals: api.listApprovals }))

import TeamManageView from '@/views/team/TeamManageView.vue'

const TEAMS = [
  { id: 1, name: '团队甲', description: '', ownerId: 9 },
  { id: 2, name: '团队乙', description: '', ownerId: 9 },
]

function detail(id: number, memberName: string) {
  return {
    code: 0,
    data: {
      id,
      name: id === 1 ? '团队甲' : '团队乙',
      description: '',
      ownerId: 9,
      members: [{ userId: 5, username: memberName, nickname: memberName, role: 'ADMIN', joinedAt: null }],
    },
  }
}

const stubs = {
  ElRadioGroup: { name: 'ElRadioGroup', props: ['modelValue'], emits: ['update:modelValue'], template: '<div><slot /></div>' },
  ElRadio: { template: '<span><slot /></span>' },
  ElButton: { props: ['disabled', 'loading', 'type', 'size'], emits: ['click'], template: '<button type="button" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>' },
  ElSelect: { props: ['modelValue'], emits: ['change', 'update:modelValue'], template: '<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.selectedOptions[0]._value)"><slot /></select>' },
  ElOption: { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
  ElDialog: { props: ['modelValue'], template: '<section v-if="modelValue" class="dialog"><slot /><slot name="footer" /></section>' },
  ElForm: { template: '<form><slot /></form>' },
  ElFormItem: { template: '<div><slot /></div>' },
  ElInput: { props: ['modelValue'], emits: ['update:modelValue'], template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
  ElTag: { template: '<span><slot /></span>' },
  ElTable: defineComponent({
    props: { data: { type: Array, default: () => [] } },
    setup(props, { slots }) {
      provide('tableRows', () => props.data as unknown[])
      return () => h('div', { class: 'table' }, slots.default?.())
    },
  }),
  ElTableColumn: defineComponent({
    setup(_, { slots }) {
      const rows = inject<() => unknown[]>('tableRows', () => [])
      return () =>
        h(
          'div',
          { class: 'column' },
          rows().map((row, i) => h('div', { class: 'cell' }, slots.default?.({ row, $index: i }))),
        )
    },
  }),
  ResourceLockBadge: { template: '<span />' },
}

function mountPage() {
  return mount(TeamManageView, { global: { stubs } })
}

function deferred<T>() {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => {
    resolve = r
  })
  return { promise, resolve }
}

beforeEach(() => {
  useActiveTeam().setActiveTeam(null)
  vi.clearAllMocks()
  api.getMe.mockResolvedValue({ code: 0, data: { id: 9, owner: false, username: 'me', admin: true } })
  api.invitable.mockReset().mockResolvedValue({ code: 0, data: [] })
  api.getMyTeams.mockResolvedValue({ code: 0, data: TEAMS })
  api.getArchivedTeams.mockResolvedValue({ code: 0, data: [] })
  api.alert.mockResolvedValue(undefined)
  api.listMyInvitations.mockResolvedValue({ code: 0, data: [] })
  api.listTeamInvitations.mockResolvedValue({ code: 0, data: [] })
  api.getTeamDetail.mockImplementation(async (id: number) =>
    detail(id, id === 1 ? '甲成员' : '乙成员'),
  )
})

afterEach(() => vi.clearAllMocks())

it('成员表交给浏览器分配宽度，避免首屏重新计算列宽', async () => {
  const wrapper = mountPage()
  await flushPromises()
  const table = wrapper.get('.member-table')
  expect(table.attributes('fit')).toBe('false')
  expect(table.classes()).toContain('table-fill')
  expect(table.text()).toContain('甲成员')
  wrapper.unmount()
})

describe('团队管理 · 详情请求隔离', () => {
  it.each([true,false])('没有可邀请账号时解释账号与入组的区别，仅平台管理员=%s可前往发码', async admin => {
    api.getMe.mockResolvedValue({code:0,data:{id:9,admin}})
    api.getTeamDetail.mockResolvedValue({code:0,data:{...TEAMS[0],members:[{userId:9,username:'me',role:'ADMIN'}]}})
    const w=mountPage();await flushPromises()
    await w.findAll('button').find(b=>b.text()==='邀请成员')!.trigger('click');await flushPromises()
    const dialog=w.findAll('.dialog').find(d=>d.find('select').exists())!
    expect(dialog.text()).toContain('暂无可邀请账号')
    const account=dialog.findAll('button').find(b=>b.text()==='管理账号与注册邀请码')
    expect(!!account).toBe(admin)
    if(account){await account.trigger('click');expect(api.push).toHaveBeenCalledWith({name:'users'})}
    expect(dialog.findAll('button').find(b=>b.text()==='邀请')!.attributes('disabled')).toBeDefined()
    w.unmount()
  })
  it('邀请候选读取失败时显示具体错误与重试，不伪装成没有账号',async()=>{
    api.getTeamDetail.mockResolvedValue({code:0,data:{...TEAMS[0],members:[{userId:9,username:'me',role:'ADMIN'}]}})
    api.invitable.mockRejectedValueOnce(new Error('候选账号读取失败'))
    const w=mountPage();await flushPromises()
    await w.findAll('button').find(b=>b.text()==='邀请成员')!.trigger('click');await flushPromises()
    const alert=w.get('.invite-users-error')
    expect(alert.text()).toContain('候选账号读取失败')
    await alert.get('button').trigger('click');await flushPromises()
    expect(api.invitable).toHaveBeenCalledTimes(2)
    expect(w.text()).toContain('暂无可邀请账号')
    w.unmount()
  })
  it('降为只读时只列出其他可接手成员，并随角色提交接任人', async () => {
    api.getTeamDetail.mockResolvedValue({ code: 0, data: {
      ...TEAMS[0], members: [
        { userId: 9, username: 'me', role: 'ADMIN' },
        { userId: 5, username: 'first', role: 'OPERATOR' },
        { userId: 8, username: 'reader', role: 'READONLY' },
      ],
    } })
    api.updateMemberRole.mockResolvedValue({ code: 0 })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === '修改角色')!.trigger('click')
    wrapper.getComponent({ name: 'ElRadioGroup' }).vm.$emit('update:modelValue', 'READONLY')
    await flushPromises()
    const select = wrapper.get('select#role-handoff-successor')
    expect(select.findAll('option').map(option => option.text())).toEqual(['关闭并保留记录', '改派给 me'])
    await select.setValue('9')
    await wrapper.get('.dialog').findAll('button').find(button => button.text() === '确认')!.trigger('click')
    expect(api.updateMemberRole).toHaveBeenCalledWith(1, 5, { role: 'READONLY', successorId: 9 })
    wrapper.unmount()
  })

  it('没有团队时仍能接受邀请并选中新加入的团队', async () => {
    const invitation = { id: 7, teamId: 2, teamName: '团队乙', inviterName: '组长', role: 'OPERATOR' }
    api.listMyInvitations.mockResolvedValue({ code: 0, data: [invitation] })
    api.getMyTeams.mockResolvedValueOnce({ code: 0, data: [] }).mockResolvedValue({ code: 0, data: TEAMS })
    api.acceptInvitation.mockResolvedValue({ code: 0, data: { teamId: 2 } })
    const wrapper = mountPage()
    await flushPromises()
    const accept = wrapper.findAll('button').find((button) => button.text() === '接受')
    expect(accept).toBeDefined()
    await accept!.trigger('click')
    await flushPromises()
    expect(api.acceptInvitation).toHaveBeenCalledWith(7)
    expect(wrapper.text()).toContain('乙成员')
    wrapper.unmount()
  })

  it('邀请加载失败后可重试', async () => {
    api.listMyInvitations.mockRejectedValueOnce(new Error('网络错误')).mockResolvedValue({ code: 0, data: [] })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain('邀请加载失败')
    await wrapper.findAll('button').find((button) => button.text() === '重试')!.trigger('click')
    await flushPromises()
    expect(api.listMyInvitations).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).not.toContain('邀请加载失败')
    wrapper.unmount()
  })

  it('管理员可以查看并撤回本团队待处理邀请', async () => {
    api.getTeamDetail.mockResolvedValue({ code: 0, data: {
      id: 1, name: '团队甲', description: '', ownerId: 9,
      members: [{ userId: 9, username: 'me', role: 'ADMIN', joinedAt: null }],
    } })
    api.listTeamInvitations.mockResolvedValue({ code: 0, data: [
      { id: 8, teamId: 1, inviteeName: '待加入', role: 'OPERATOR' },
    ] })
    api.cancelInvitation.mockResolvedValue({ code: 0 })
    const wrapper = mountPage()
    await flushPromises()
    expect(api.listTeamInvitations).toHaveBeenCalledWith(1)
    expect(wrapper.text()).toContain('待加入')
    await wrapper.findAll('button').find((button) => button.text() === '撤回')!.trigger('click')
    await flushPromises()
    expect(api.cancelInvitation).toHaveBeenCalledWith(8)
    wrapper.unmount()
  })

  it('存在主机和未结申请时展示数量并阻止解散', async () => {
    api.getDissolutionDependencies.mockResolvedValue({ code: 0, data: { hosts: 2, unfinishedApprovals: 1 } })
    const wrapper = mountPage()
    await flushPromises()
    const vm = wrapper.vm as unknown as { deleteTeam: (team: unknown) => Promise<void> }
    await vm.deleteTeam(TEAMS[0])
    expect(api.alert).toHaveBeenCalledWith(expect.stringContaining('共享主机 2 台，未结申请 1 条'), '暂不能解散', expect.anything())
    expect(api.deleteTeam).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('解散团队的历史按角色展示已保留记录', async () => {
    api.getArchivedTeams.mockResolvedValue({ code: 0, data: [{ ...TEAMS[0], myRole: 'ADMIN' }] })
    api.listApprovals.mockResolvedValue({ code: 0, data: [{ id: 5, hostName: '旧主机', applicant: '甲', status: 'CANCELED', command: 'uptime' }] })
    api.listInvitationHistory.mockResolvedValue({ code: 0, data: [{ id: 6, inviteeName: '乙', status: 'REJECTED', role: 'OPERATOR' }] })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('button').find((button) => button.text() === '查看历史')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('旧主机')
    expect(wrapper.text()).toContain('已撤回')
    expect(wrapper.text()).toContain('已拒绝')
    wrapper.unmount()
  })

  it('创建人字段和旧所有者标记不能覆盖当前只读角色', async () => {
    api.getMe.mockResolvedValue({ code: 0, data: { id: 9, username: 'former_admin', admin: true, owner: true } })
    api.getTeamDetail.mockResolvedValue({ code: 0, data: {
      id: 1, name: '团队甲', description: '', ownerId: 9,
      members: [{ userId: 9, username: 'former_admin', role: 'READONLY', joinedAt: null }],
    } })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain('former_admin')
    expect(wrapper.findAll('button').some((button) => button.text() === '邀请成员')).toBe(false)
    expect(wrapper.findAll('button').some((button) => button.text() === '修改角色')).toBe(false)
    wrapper.unmount()
  })

  it('切到另一个团队时，旧团队的慢响应不会覆盖新团队', async () => {
    const slowA = deferred<unknown>()
    api.getTeamDetail.mockImplementation((id: number) =>
      id === 1 ? slowA.promise : Promise.resolve(detail(2, '乙成员')),
    )

    const wrapper = mountPage()
    await flushPromises()

    const vm = wrapper.vm as unknown as { selectTeam: (t: unknown) => void }
    vm.selectTeam(TEAMS[1])
    await flushPromises()
    expect(wrapper.text()).toContain('乙成员')

    slowA.resolve(detail(1, '甲成员'))
    await flushPromises()

    expect(wrapper.text()).not.toContain('甲成员')
    expect(wrapper.text()).toContain('乙成员')
    wrapper.unmount()
  })

  it('创建团队时接口异常必须提示，不能当校验失败静默吞掉', async () => {
    api.createTeam.mockRejectedValue(new Error('Network Error'))
    const wrapper = mountPage()
    await flushPromises()

    const vm = wrapper.vm as unknown as {
      submitCreateTeam: () => Promise<void>
      createFormRef: { validate: () => Promise<void> }
      createForm: { name: string }
    }
    // 表单校验通过，真正的失败发生在网络层
    vm.createFormRef = { validate: async () => undefined }
    vm.createForm.name = '新团队'

    await vm.submitCreateTeam()
    await flushPromises()

    expect(api.error).toHaveBeenCalled()
    expect(String(api.error.mock.calls[0]![0])).toContain('创建失败')
    wrapper.unmount()
  })

  it('表单校验不通过时不发请求也不提示接口错误', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const vm = wrapper.vm as unknown as {
      submitCreateTeam: () => Promise<void>
      createFormRef: { validate: () => Promise<void> }
    }
    vm.createFormRef = {
      validate: async () => {
        throw new Error('请填写团队名称')
      },
    }

    await vm.submitCreateTeam()
    await flushPromises()

    expect(api.createTeam).not.toHaveBeenCalled()
    expect(api.error).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})

it('侧栏团队优先于列表顺序，切换后管理页同步更新', async () => {
  const {setActiveTeam} = useActiveTeam()
  setActiveTeam(2)
  const wrapper = mountPage()
  await flushPromises()
  expect(wrapper.text()).toContain('乙成员')
  expect(wrapper.text()).not.toContain('甲成员')
  setActiveTeam(1)
  await flushPromises()
  expect(wrapper.text()).toContain('甲成员')
  expect(wrapper.text()).not.toContain('乙成员')
  wrapper.unmount()
})

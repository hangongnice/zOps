vi.mock('@/components/RegistrationInvitationCard.vue', () => ({ default: { template: '<div />' } }))
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { useEdition } from '@/composables/useEdition'

const api = vi.hoisted(() => ({
  push: vi.fn(), me: vi.fn(), users: vi.fn(), grants: vi.fn(), grant: vi.fn(), revoke: vi.fn(),
}))
vi.mock('@/api/user', () => ({
  getMe: api.me, listUsers: api.users,
  changeOwnPassword: vi.fn(), createUser: vi.fn(), deleteUser: vi.fn(),
  resetUserPassword: vi.fn(), updateUser: vi.fn(),
}))
vi.mock('@/api/deploy', () => ({
  listValidDeployUsers: api.grants, grantDeploy: api.grant, revokeDeployForUser: api.revoke,
}))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: api.push }) }))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { error: vi.fn(), success: vi.fn() },
  ElMessageBox: { confirm: vi.fn(), prompt: vi.fn() },
}))

import UserListView from '@/views/admin/UserListView.vue'

describe('平台账号与团队授权分离', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    setActivePinia(createPinia())
    useEdition().setPlatformMode('enterprise')
    api.me.mockResolvedValue({ code: 0, data: { id: 1, username: 'admin', role: 'ADMIN', admin: true } })
    api.users.mockResolvedValue({ code: 0, data: [
      { id: 1, username: 'admin', nickname: '管理账号', role: 'ADMIN', status: 1, lastLoginAt: null },
      { id: 2, username: 'member', nickname: '团队成员', role: 'USER', status: 1, lastLoginAt: null },
    ] })
  })

  it('账号列表读取不再查询平台部署授权，也不提供永久授权操作', async () => {
    const page = mount(UserListView, { global: {
      directives: { loading: {} },
      stubs: { ElDialog: { template: '<div />' } },
    } })
    await flushPromises()
    expect(api.users).toHaveBeenCalledOnce()
    expect(api.grants).not.toHaveBeenCalled()
    expect(page.text()).toContain('团队成员')
    expect(page.text()).not.toContain('部署授权')
    expect(page.text()).not.toContain('平台所有者')
    expect(page.findAll('button').some((button) => button.text() === '团队角色')).toBe(true)
    page.unmount()
  })

  it('个人版不显示账号管理列表', async () => {
    useEdition().setPlatformMode('personal')
    // 即使遇到旧服务返回的 ADMIN，个人版界面也不恢复角色入口。
    api.me.mockResolvedValue({ code: 0, data: { id: 1, username: 'user', role: 'ADMIN', admin: true } })
    const page = mount(UserListView, { global: {
      directives: { loading: {} },
      stubs: { ElDialog: { template: '<div />' } },
    } })
    await flushPromises()
    expect(api.users).not.toHaveBeenCalled()
    expect(api.grants).not.toHaveBeenCalled()
    expect(page.findAll('button').some((button) => button.text().includes('新增账号'))).toBe(false)
    page.unmount()
  })

  it('生效中的处罚只能前往限制页面管理', async () => {
    api.users.mockResolvedValueOnce({code:0,data:[
      {id:2,username:'member',role:'USER',status:0,activeBan:true},
    ]})
    const page = mount(UserListView,{global:{directives:{loading:{}},stubs:{ElDialog:{template:'<div />'}}}})
    await flushPromises()
    await page.findAll('button').find(b=>b.text()==='管理封禁')!.trigger('click')
    expect(api.push).toHaveBeenCalledWith({name:'punishments'})
    page.unmount()
  })
})

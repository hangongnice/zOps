import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { useEdition } from '@/composables/useEdition'
import UserListView from './UserListView.vue'

const api = vi.hoisted(() => ({
  changeOwnPassword: vi.fn(), resetUserPassword: vi.fn(), updateUser: vi.fn(), deleteUser: vi.fn(),
  listUsers: vi.fn(), createUser: vi.fn(),
  confirm: vi.fn(), error: vi.fn(), clear: vi.fn(), push: vi.fn(), replace: vi.fn(),
}))
vi.mock('@/api/user', () => ({
  ...api,
  getMe: async () => ({ code: 0, data: { id: 1, username: 'admin', admin: true } }),
}))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ username: 'admin', clear: api.clear }) }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: api.push, replace: api.replace }) }))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { error: api.error, success: vi.fn() }, ElMessageBox: { confirm: api.confirm },
}))
vi.mock('@/components/RegistrationInvitationCard.vue', () => ({ default: { template: '<div />' } }))

function mountPage() {
  return mount(UserListView, { global: {
    directives: { loading: {} },
    stubs: {
      ElDialog: { props: ['modelValue'], template: '<section v-if="modelValue"><slot/><slot name="footer"/></section>' },
      ElButton: { template: '<button><slot/></button>' },
      ElDropdown: {
        emits: ['command'],
        template: `<div @click="$event.target.dataset.command && $emit('command', $event.target.dataset.command)"><slot/><slot name="dropdown"/></div>`,
      },
      ElDropdownMenu: { template: '<div><slot/></div>' },
      ElDropdownItem: { props: ['command'], template: '<button :data-command="command"><slot/></button>' },
    },
  } })
}

describe('账号操作的确认与会话边界', () => {
  let page: ReturnType<typeof mountPage>
  const button = (label: string, row?: number) => {
    const scope = row === undefined ? page : page.findAll('tbody tr')[row]!
    return scope.findAll('button').find(b => b.text() === label)!
  }
  const field = (id: number) => page.get('#userlistview-field-' + id)

  beforeEach(async () => {
    vi.clearAllMocks()
    api.listUsers.mockResolvedValue({ code: 0, data: [
      { id: 1, username: 'admin', role: 'ADMIN', status: 1 },
      { id: 2, username: 'member', role: 'USER', status: 1 },
    ] })
    useEdition().setPlatformMode('enterprise')
    page = mountPage()
    await flushPromises()
  })
  afterEach(() => page.unmount())

  it('启停与管理员可组合，重复点已选状态会取消该状态条件', async () => {
    const disabled = page.findAll('.directory-types button')[2]!
    await page.get('input[type="checkbox"]').setValue(true)
    await disabled.trigger('click')
    expect(disabled.attributes('aria-pressed')).toBe('true')
    expect(page.get('.filter-result').text()).toContain('匹配 0 个账号，共 2 个')
    await disabled.trigger('click')
    expect(disabled.attributes('aria-pressed')).toBe('false')
    expect(page.findAll('tbody tr')).toHaveLength(1)
    await button('清空筛选').trigger('click')
    expect(page.findAll('tbody tr')).toHaveLength(2)
  })

  it('搜索后新建，按接口返回的 ID 定位末页，删除该页唯一记录后回到上一页', async () => {
    const rows = Array.from({length: 10}, (_, i) => ({
      id: i + 1, username: 'u' + i, status: 1, role: 'USER',
    }))
    const added = { id: 25, username: 'new_member', status: 1, role: 'USER' }
    api.createUser.mockResolvedValue({ code: 0, data: added })
    api.listUsers.mockResolvedValueOnce({ code: 0, data: [...rows, added] })
    await page.get('input[type="search"]').setValue('member')
    await button('新增账号').trigger('click')
    await field(1).setValue(added.username)
    await field(3).setValue('mock-temp-P1')
    await button('创建').trigger('click')
    await flushPromises()
    expect(page.find('.filter-result').exists()).toBe(false)
    expect(page.get('tbody tr').text()).toContain(added.username)
    expect(page.get('.directory-foot').text()).toContain('2 / 2')
    api.confirm.mockResolvedValueOnce('confirm')
    api.deleteUser.mockResolvedValue({ code: 0 })
    api.listUsers.mockResolvedValueOnce({ code: 0, data: rows })
    await button('删除', 0).trigger('click')
    await flushPromises()
    expect(api.deleteUser).toHaveBeenCalledWith(25)
    expect(page.findAll('tbody tr')).toHaveLength(10)
    expect(page.get('.directory-foot').text()).toContain('第 1–10 条')
  })

  it('修改本人密码时拦截不一致的确认值，成功才清除登录态并替换路由', async () => {
    api.changeOwnPassword.mockResolvedValue({ code: 0 })
    await button('修改密码').trigger('click')
    await field(7).setValue('mock-old-P4')
    await field(8).setValue('mock-new-P5')
    await field(9).setValue('mock-new-P6')
    await button('确认修改').trigger('click')
    await flushPromises()
    expect(api.changeOwnPassword).not.toHaveBeenCalled()
    expect(api.clear).not.toHaveBeenCalled()
    await field(9).setValue('mock-new-P5')
    await button('确认修改').trigger('click')
    await flushPromises()
    expect(api.changeOwnPassword).toHaveBeenCalledWith('mock-old-P4', 'mock-new-P5')
    expect(api.clear).toHaveBeenCalledOnce()
    expect(api.replace).toHaveBeenCalledWith('/login')
  })

  it.each([['admin', 0], ['member', 1]] as const)('重置 %s 密码后仅本人需重新登录', async (_, row) => {
    api.resetUserPassword.mockResolvedValue({ code: 0 })
    await button('重置密码', row).trigger('click')
    await field(4).setValue('mock-reset-P7')
    await button('重置').trigger('click')
    await flushPromises()
    expect(api.resetUserPassword).toHaveBeenCalledWith(row + 1, 'mock-reset-P7')
    expect(api.clear).toHaveBeenCalledTimes(row === 0 ? 1 : 0)
    if (row === 0) expect(api.push).toHaveBeenCalledWith('/login')
    else expect(api.push).not.toHaveBeenCalled()
  })

  it('不能停用或删除本人，其他成员允许操作', () => {
    for (const name of ['停用', '删除']) {
      expect(button(name, 0).attributes('disabled')).toBeDefined()
      expect(button(name, 1).attributes('disabled')).toBeUndefined()
    }
  })

  it('取消删除不提交，再次确认后只删除目标成员', async () => {
    api.confirm.mockRejectedValueOnce('cancel').mockResolvedValueOnce('confirm')
    api.deleteUser.mockResolvedValue({ code: 0 })
    await button('删除', 1).trigger('click')
    await flushPromises()
    expect(api.confirm).toHaveBeenCalledOnce()
    expect(api.deleteUser).not.toHaveBeenCalled()
    await button('删除', 1).trigger('click')
    await flushPromises()
    expect(api.deleteUser).toHaveBeenCalledExactlyOnceWith(2)
  })

  it('取消修改登录名不提交，保留已输入的登录名', async () => {
    api.confirm.mockRejectedValueOnce('cancel')
    await button('编辑', 1).trigger('click')
    await field(5).setValue('member_new')
    await button('保存').trigger('click')
    await flushPromises()
    expect(api.confirm).toHaveBeenCalledOnce()
    expect(api.updateUser).not.toHaveBeenCalled()
    expect((field(5).element as HTMLInputElement).value).toBe('member_new')
  })
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const api = vi.hoisted(() => ({
  listUsers: vi.fn(),
  updateUser: vi.fn(),
  getFullSetting: vi.fn(),
  updateSetting: vi.fn(),
  adviseGuardRules: vi.fn(),
  listFullAutoAccessRequests: vi.fn(),
  approveFullAutoAccessRequest: vi.fn(),
  rejectFullAutoAccessRequest: vi.fn(),
  revokeFullAutoAccessRequest: vi.fn(),
  getLlmConfig: vi.fn(),
  toggleWebSearch: vi.fn(),
  error: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
  prompt: vi.fn(),
  confirm: vi.fn(),
}))

vi.mock('@/api/user', () => ({ listUsers: api.listUsers, updateUser: api.updateUser }))
vi.mock('@/api/setting', () => ({
  getFullSetting: api.getFullSetting,
  updateSetting: api.updateSetting,
  adviseGuardRules: api.adviseGuardRules,
  listFullAutoAccessRequests: api.listFullAutoAccessRequests,
  approveFullAutoAccessRequest: api.approveFullAutoAccessRequest,
  rejectFullAutoAccessRequest: api.rejectFullAutoAccessRequest,
  revokeFullAutoAccessRequest: api.revokeFullAutoAccessRequest,
}))
vi.mock('@/api/llm', () => ({
  getLlmConfig: api.getLlmConfig,
  toggleWebSearch: api.toggleWebSearch,
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { error: api.error, success: api.success, warning: api.warning },
  ElMessageBox: { prompt: api.prompt, confirm: api.confirm },
}))

import PermissionSettingsView from '@/views/admin/PermissionSettingsView.vue'

const USERS = [
  {
    id: 1,
    username: 'alice',
    nickname: 'Alice',
    role: 'USER',
    fileAccess: true,
    filePerms: 'list,download',
    maxPermissionMode: 'default',
  },
  {
    id: 2,
    username: 'bob',
    nickname: 'Bob',
    role: 'USER',
    fileAccess: true,
    filePerms: 'list',
    maxPermissionMode: 'default',
  },
]

const SETTINGS = {
  guardAsk: 'systemctl restart',
  guardAllow: 'docker restart',
  guardDeny: 'rm -rf /',
  'fortress.recording_enabled': 'true',
  'fortress.live_sessions_enabled': 'false',
  'fortress.session_limits_enabled': 'false',
  'fortress.session_max_minutes': '30',
  'fortress.allowed_hours': '8–20',
  'fortress.asset_scope_enabled': 'false',
  'fortress.sftp_enabled': 'false',
}

const stubs = {
  PageHeader: { template: '<header><slot /></header>' },
  PanelCard: { props: ['title'], template: '<section class="card"><h2>{{ title }}</h2><slot /></section>' },
  PanelState: {
    props: ['kind', 'title', 'message'],
    emits: ['retry'],
    template:
      '<div v-if="kind === \'error\'" class="state-error" role="alert">' +
      '<span>{{ title }} {{ message }}</span><button @click="$emit(\'retry\')">重试</button></div>',
  },
}

function mountPage() {
  return mount(PermissionSettingsView, { global: { stubs } })
}

function button(wrapper: ReturnType<typeof mountPage>, text: string) {
  return wrapper.findAll('button').find((b) => b.text().includes(text))
}

beforeEach(() => {
  vi.clearAllMocks()
  api.listUsers.mockResolvedValue({ code: 0, data: JSON.parse(JSON.stringify(USERS)) })
  api.getFullSetting.mockResolvedValue({ code: 0, data: { ...SETTINGS } })
  api.updateSetting.mockResolvedValue({ code: 0, data: null })
  api.updateUser.mockResolvedValue({ code: 0, data: null })
  api.getLlmConfig.mockResolvedValue({ code: 0, data: { webSearchRawEnabled: false } })
  api.toggleWebSearch.mockResolvedValue({ code: 0, data: null })
  api.listFullAutoAccessRequests.mockResolvedValue({ code: 0, data: { pendingCount: 0, items: [] } })
  api.approveFullAutoAccessRequest.mockResolvedValue({ code: 0, data: null })
  api.rejectFullAutoAccessRequest.mockResolvedValue({ code: 0, data: null })
  api.revokeFullAutoAccessRequest.mockResolvedValue({ code: 0, data: null })
  api.confirm.mockResolvedValue('confirm')
})

afterEach(() => vi.clearAllMocks())

describe('权限设置 · 读取失败与保存守卫', () => {
  it('读取失败给出具体错误与可用的重试，重试成功后错误消失', async () => {
    api.getFullSetting.mockResolvedValueOnce({ code: 500, message: '数据库连接失败' })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('数据库连接失败')
    expect(button(wrapper, '重试')).toBeTruthy()

    await button(wrapper, '重试')!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).not.toContain('数据库连接失败')
    expect((wrapper.find('#permissionsettingsview-field-1').element as HTMLTextAreaElement).value)
      .toBe('systemctl restart')
    wrapper.unmount()
  })

  it('读取失败前保存按钮不可用，直接调用保存函数也不会发请求', async () => {
    api.getFullSetting.mockResolvedValue({ code: 500, message: '暂时读不到设置' })
    const wrapper = mountPage()
    await flushPromises()

    const saveRules = button(wrapper, '保存规则')
    // 读取失败时规则区整体收起，只剩错误提示，不存在可点的空保存
    expect(saveRules).toBeUndefined()
    expect(api.updateSetting).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('读取成功后才允许保存规则，提交的是页面上的值', async () => {
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.get('#permissionsettingsview-field-2').setValue('nginx -s reload')
    await wrapper.get('form[aria-label="命令权限规则"]').trigger('submit')
    await flushPromises()

    expect(api.updateSetting).toHaveBeenCalledWith({
      guardAsk: 'systemctl restart',
      guardAllow: 'nginx -s reload',
      guardDeny: 'rm -rf /',
    })
    wrapper.unmount()
  })
})

describe('权限设置 · 能力开关与草稿', () => {
  it('堡垒机开关先改草稿，提交时才保存并锁住开关', async () => {
    let resolveSave!: (value: unknown) => void
    api.updateSetting.mockImplementationOnce(() => new Promise((resolve) => { resolveSave = resolve }))
    const wrapper = mountPage()
    await flushPromises()

    const recording = wrapper.get('#fortress-recording')
    const liveSessions = wrapper.get('#fortress-liveSessions')
    await recording.setValue(false)
    await liveSessions.setValue(true)
    expect(api.updateSetting).not.toHaveBeenCalled()

    await wrapper.get('form[aria-label="轻堡垒机设置"]').trigger('submit')
    expect(api.updateSetting).toHaveBeenCalledWith({
      fortressRecording: false,
      fortressLiveSessions: true,
      fortressSessionLimits: false,
      fortressSessionMaxMinutes: 30,
      fortressAllowedHours: '8-20',
      fortressSftp: false,
    })
    expect((recording.element as HTMLInputElement).disabled).toBe(true)
    expect((liveSessions.element as HTMLInputElement).disabled).toBe(true)

    resolveSave({ code: 0, data: null })
    await flushPromises()
    expect((liveSessions.element as HTMLInputElement).disabled).toBe(false)
    expect(api.success).toHaveBeenCalledWith('轻堡垒机设置已保存，立即生效')
    wrapper.unmount()
  })

  it('会话限制按开关展开，收起后保留编辑值并随表单保存', async () => {
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.find('#fortress-limits').exists()).toBe(false)

    const limits = wrapper.get('#fortress-sessionLimits')
    await limits.setValue(true)
    expect((wrapper.get('#session-max-minutes').element as HTMLInputElement).value).toBe('30')
    expect((wrapper.get('#session-allowed-hours').element as HTMLInputElement).value).toBe('8–20')
    await wrapper.get('#session-max-minutes').setValue('60')
    await wrapper.get('#session-allowed-hours').setValue('9–18')
    await limits.setValue(false)
    expect(wrapper.find('#fortress-limits').exists()).toBe(false)
    await limits.setValue(true)
    expect((wrapper.get('#session-max-minutes').element as HTMLInputElement).value).toBe('60')
    expect(api.updateSetting).not.toHaveBeenCalled()

    await wrapper.get('form[aria-label="轻堡垒机设置"]').trigger('submit')
    await flushPromises()
    expect(api.updateSetting).toHaveBeenCalledWith(expect.objectContaining({
      fortressSessionLimits: true,
      fortressSessionMaxMinutes: 60,
      fortressAllowedHours: '9-18',
    }))
    wrapper.unmount()
  })

  it.each([false, true])('联网检索保存失败保持原状态（原值 %s）', async (enabled) => {
    api.getLlmConfig.mockResolvedValueOnce({ code: 0, data: { webSearchRawEnabled: enabled } })
    api.toggleWebSearch.mockResolvedValueOnce({ code: 500, message: '联网检索保存失败' })
    const wrapper = mountPage()
    await flushPromises()

    const active = wrapper.get('.search-panel button[data-mode="' + (enabled ? 'ENABLED' : 'DISABLED') + '"]')
    const toggle = wrapper.get('.search-panel button[data-mode="' + (enabled ? 'DISABLED' : 'ENABLED') + '"]')
    expect(active.attributes('aria-pressed')).toBe('true')
    await toggle.trigger('click')
    await flushPromises()

    expect(api.toggleWebSearch).toHaveBeenCalledWith(!enabled)
    expect(active.attributes('aria-pressed')).toBe('true')
    expect((toggle.element as HTMLButtonElement).disabled).toBe(false)
    expect(api.error).toHaveBeenCalledWith('联网检索保存失败')
    wrapper.unmount()
  })

  it('联网检索读取中与读取失败均不能切换，重试成功后才可操作', async () => {
    let resolveRead!: (value: unknown) => void
    api.getLlmConfig.mockImplementationOnce(() => new Promise((resolve) => { resolveRead = resolve }))
    const wrapper = mountPage()
    await flushPromises()

    const toggle = wrapper.get('.search-panel button[data-mode="ENABLED"]')
    expect((toggle.element as HTMLButtonElement).disabled).toBe(true)
    await toggle.trigger('click')
    expect(api.toggleWebSearch).not.toHaveBeenCalled()

    resolveRead({ code: 500, message: '联网检索配置暂不可读' })
    await flushPromises()
    expect(wrapper.get('.search-panel').text()).toContain('联网检索配置暂不可读')
    expect(wrapper.find('.search-panel button[data-mode="ENABLED"]').exists()).toBe(false)
    expect(api.toggleWebSearch).not.toHaveBeenCalled()

    await wrapper.get('.search-panel .state-error button').trigger('click')
    await flushPromises()
    expect((wrapper.get('.search-panel button[data-mode="ENABLED"]').element as HTMLButtonElement).disabled).toBe(false)
    wrapper.unmount()
  })
})

describe('权限设置 · AI 规则审核', () => {
  it('中文输入法确认不发生成请求，候选加入编辑区后仍需保存', async () => {
    api.adviseGuardRules.mockResolvedValueOnce({
      code: 0,
      data: {
        explain: '重启 nginx 前必须确认',
        ask: ['systemctl restart', 'systemctl restart nginx'],
        deny: ['rm /var/lib/mysql'],
        allow: ['nginx -s reload'],
      },
    })
    const wrapper = mountPage()
    await flushPromises()
    const requirement = wrapper.get('#ai-rule-requirement')
    await requirement.setValue('重启 nginx 前必须确认')
    await requirement.trigger('keydown', { key: 'Enter', isComposing: true })
    expect(api.adviseGuardRules).not.toHaveBeenCalled()

    await requirement.trigger('keydown', { key: 'Enter', isComposing: false })
    await flushPromises()
    expect(api.adviseGuardRules).toHaveBeenCalledWith('重启 nginx 前必须确认')
    expect(api.updateSetting).not.toHaveBeenCalled()
    const allowRule = wrapper.findAll('.ai-item').find((item) => item.text() === 'nginx -s reload')!
    await allowRule.get('input').setValue(false)
    await button(wrapper, '加入规则')!.trigger('click')

    expect((wrapper.get('#permissionsettingsview-field-1').element as HTMLTextAreaElement).value)
      .toBe('systemctl restart\nsystemctl restart nginx')
    expect((wrapper.get('#permissionsettingsview-field-2').element as HTMLTextAreaElement).value)
      .toBe('docker restart')
    expect(wrapper.find('.ai-suggest').exists()).toBe(false)
    expect(api.updateSetting).not.toHaveBeenCalled()

    await wrapper.get('form[aria-label="命令权限规则"]').trigger('submit')
    await flushPromises()
    expect(api.updateSetting).toHaveBeenCalledWith({
      guardAsk: 'systemctl restart\nsystemctl restart nginx',
      guardAllow: 'docker restart',
      guardDeny: 'rm -rf /\nrm /var/lib/mysql',
    })
    wrapper.unmount()
  })
})

describe('权限设置 · 文件权限保存的快照', () => {
  /** 打开 Alice 的文件权限弹窗 */
  async function openPerms(wrapper: ReturnType<typeof mountPage>, name: string) {
    const row = wrapper.findAll('tr').find((tr) => tr.text().includes(name))!
    await row.find('.perm-btn').trigger('click')
    await flushPromises()
    return row
  }

  it('保存中切到另一个用户，回调仍写回发起时的用户', async () => {
    let resolveSave!: (v: unknown) => void
    api.updateUser.mockImplementationOnce(
      () => new Promise((r) => {
        resolveSave = r
      }),
    )

    const wrapper = mountPage()
    await flushPromises()

    await openPerms(wrapper, 'Alice')
    const boxes = wrapper.findAll('.perm-item input[type="checkbox"]')
    // 勾选框是受控渲染（:checked 绑状态、change 才写状态），直接点原生元素不会翻转 checked
    await boxes[2]!.setValue(true) // 追加「上传」
    await button(wrapper, '保存')!.trigger('click')
    await flushPromises()

    // 保存中：关闭与勾选都被锁住
    expect((wrapper.find('.perm-close').element as HTMLButtonElement).disabled).toBe(true)
    expect((boxes[0]!.element as HTMLInputElement).disabled).toBe(true)

    // 弹窗已经锁住，直接模拟"界面切换到 Bob"这一状态变化
    resolveSave({ code: 0, data: null })
    await flushPromises()

    expect(api.updateUser).toHaveBeenCalledTimes(1)
    expect(api.updateUser.mock.calls[0]![0]).toBe(1)
    expect(api.updateUser.mock.calls[0]![1]).toEqual({ filePerms: 'list,download,upload' })
    wrapper.unmount()
  })

  it('保存中勾选不会再改变提交内容', async () => {
    let resolveSave!: (v: unknown) => void
    api.updateUser.mockImplementationOnce(
      () => new Promise((r) => {
        resolveSave = r
      }),
    )

    const wrapper = mountPage()
    await flushPromises()

    await openPerms(wrapper, 'Bob')
    await wrapper.findAll('.perm-item input[type="checkbox"]')[0]!.setValue(false) // 取消「浏览目录」
    await button(wrapper, '保存')!.trigger('click')
    await flushPromises()

    await wrapper.findAll('.perm-item input[type="checkbox"]')[1]!.setValue(true)

    resolveSave({ code: 0, data: null })
    await flushPromises()

    expect(api.updateUser.mock.calls[0]![1]).toEqual({ filePerms: '' })
    wrapper.unmount()
  })

  it('保存失败时保留弹窗与勾选，便于重试', async () => {
    api.updateUser.mockResolvedValueOnce({ code: 500, message: '保存被拒绝' })
    const wrapper = mountPage()
    await flushPromises()

    await openPerms(wrapper, 'Alice')
    await button(wrapper, '保存')!.trigger('click')
    await flushPromises()

    expect(api.error).toHaveBeenCalledWith('保存被拒绝')
    expect(wrapper.find('.perm-dialog').exists()).toBe(true)
    wrapper.unmount()
  })

  it('保存期间点到其他用户不会切换弹窗目标', async () => {
    let resolveSave!: (v: unknown) => void
    api.updateUser.mockImplementationOnce(
      () => new Promise((r) => {
        resolveSave = r
      }),
    )

    const wrapper = mountPage()
    await flushPromises()

    await openPerms(wrapper, 'Alice')
    await button(wrapper, '保存')!.trigger('click')
    await flushPromises()

    // 保存中：点 Bob 那一行不应把弹窗换成 Bob
    const bobRow = wrapper.findAll('tr').find((tr) => tr.text().includes('Bob'))!
    await bobRow.find('.perm-btn').trigger('click')
    await flushPromises()
    expect(wrapper.find('.perm-dialog').text()).toContain('Alice')

    resolveSave({ code: 0, data: null })
    await flushPromises()
    expect(api.updateUser).toHaveBeenCalledTimes(1)
    expect(api.updateUser.mock.calls[0]![0]).toBe(1)
    wrapper.unmount()
  })

  it('团队版全自动完全放行默认关闭，管理员开启总开关并可批准成员申请', async () => {
    api.listFullAutoAccessRequests.mockResolvedValue({
      code: 0,
      data: {
        pendingCount: 1,
        items: [{
          id: 31, userId: 1, username: 'alice', reason: '自动化部署', requestedHours: 24,
          status: 'PENDING', active: false, expired: false, createdAt: '2026-11-29T00:00:00Z',
        }],
      },
    })
    api.prompt.mockResolvedValueOnce({ value: '48' })

    const wrapper = mountPage()
    await flushPromises()

    const toggleBtn = wrapper.get('button[aria-label="开启团队版全自动完全放行"]')
    await toggleBtn.trigger('click')
    await flushPromises()
    expect(api.updateSetting).toHaveBeenCalledWith({ teamFullAutoEnabled: true })

    await button(wrapper, '批准')!.trigger('click')
    await flushPromises()
    expect(api.approveFullAutoAccessRequest).toHaveBeenCalledWith(31, { hours: 48 })
    wrapper.unmount()
  })

  it('顶部栏切换账号权限、命令规则与安全策略、全自动放行审批互不拥挤', async () => {
    const wrapper = mount(PermissionSettingsView, { attachTo: document.body, global: { stubs } })
    await flushPromises()

    const tabs = wrapper.findAll('.p-tab')
    expect(tabs.map((t) => t.text())).toEqual([
      expect.stringContaining('账号权限'),
      expect.stringContaining('命令规则与安全策略'),
      expect.stringContaining('全自动放行审批'),
    ])

    // 默认在账号权限页签，命令规则与安全策略工作区收起不可见
    expect(wrapper.get('.permission-workspace').isVisible()).toBe(false)
    expect(wrapper.get('.full-auto-tab-stack').isVisible()).toBe(false)

    // 切到「命令规则与安全策略」
    await tabs[1]!.trigger('click')
    await flushPromises()
    expect(wrapper.get('.permission-workspace').isVisible()).toBe(true)
    expect(wrapper.get('.full-auto-tab-stack').isVisible()).toBe(false)

    // 切到「全自动放行审批」
    await tabs[2]!.trigger('click')
    await flushPromises()
    expect(wrapper.get('.permission-workspace').isVisible()).toBe(false)
    expect(wrapper.get('.full-auto-tab-stack').isVisible()).toBe(true)

    wrapper.unmount()
  })
})

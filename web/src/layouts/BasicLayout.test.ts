vi.mock('@/api/alert', () => ({alertStats: async () => ({code:0,data:{open:0}})}))
vi.mock('@/components/RegistrationTeamDialog.vue', () => ({ default: { template: '<div />' } }))
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'

const mocks = vi.hoisted(() => ({ noticeCount: 2, notificationCount: 7, mode: 'enterprise', admin: false, teams: [] as Array<{ id: number; name: string; myRole: string }>, setting: vi.fn(), me: vi.fn(), setAdmin: vi.fn(), reload: vi.fn(), onAuthRevoked: vi.fn(), closeNotifications: vi.fn() }))

vi.mock('@/api/http', () => ({
  http: { get: (...args: unknown[]) => mocks.me(...args) },
  toErrorText: (_error: unknown, fallback: string) => fallback,
}))
vi.mock('@/api/setting', () => ({
  getSetting: () => mocks.setting(),
}))
vi.mock('@/api/notice', () => ({ unreadNoticeCount: async () => ({ code: 0, data: { count: mocks.noticeCount } }) }))
vi.mock('@/api/notification', () => ({
  getUnreadCount: async () => ({ code: 0, data: { count: mocks.notificationCount } }),
  openNotificationSocket: () => ({ close: mocks.closeNotifications }),
}))
vi.mock('@/api/system', () => ({ getDeploymentMode: async () => ({ code: 0, data: { mode: mocks.mode, admin: mocks.admin } }) }))
vi.mock('@/api/team', () => ({ getMyTeams: async () => ({ code: 0, data: mocks.teams }) }))
vi.mock('@/api/agent', () => ({
  listSessions: async () => ({ code: 0, data: [
    { id: 1, title: '有效会话', roundCount: 1, updatedAt: '' },
    { id: 2, title: '空会话', roundCount: 0, updatedAt: '' },
  ] }),
  deleteSession: vi.fn(),
  deleteSessions: vi.fn(),
}))
vi.mock('@/stores/auth', () => ({
  onAuthRevoked: mocks.onAuthRevoked,
  useAuthStore: () => ({ admin: mocks.admin, username: 'tester', nickname: '测试账号', setAdmin: mocks.setAdmin, setNickname: vi.fn(), clear: vi.fn(), loadAvatar:vi.fn(), avatar:null }),
}))
vi.mock('@/stores/host', () => ({ useHostStore: () => ({ hosts: [], reload: mocks.reload, clear: vi.fn() }) }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { error: vi.fn() }, ElMessageBox: {} }))

import BasicLayout from './BasicLayout.vue'
import { setWelcomeHidden } from '@/utils/welcomePreference'

let narrow = false
let listeners: Set<(event: MediaQueryListEvent) => void>
let wrapper: ReturnType<typeof mount> | undefined

async function setNarrow(value: boolean) {
  narrow = value
  for (const listener of listeners) listener({ matches: value } as MediaQueryListEvent)
  await flushPromises()
}

async function layout(realContextMenu = false) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/welcome', name: 'welcome', component: { name: 'WelcomeView', template: '<div>引导</div>' }, meta: { requiresAuth: true } },
      { path: '/overview', name: 'overview', component: { name: 'OverviewView', template: '<div>总览内容<input aria-label="总览草稿" /></div>' }, meta: { requiresAuth: true } },
      { path: '/team-overview', name: 'team-overview', component: { name: 'TeamOverviewView', template: '<div>团队总览</div>' }, meta: { requiresAuth: true, edition: 'enterprise' } },
      { path: '/approvals', name: 'approvals', component: { name: 'ApprovalCenterView', template: '<div>审批中心</div>' }, meta: { requiresAuth: true, edition: 'enterprise' } },
      { path: '/settings', name: 'settings', component: { template: '<div>账号设置</div>' } },
      { path: '/notices', name: 'notices', component: { name: 'NoticesView', template: '<div>消息内容</div>' }, meta: { requiresAuth: true } },
      { path: '/login', name: 'login', component: { template: '<div>登录</div>' } },
    ],
  })
  await router.push('/overview')
  await router.isReady()
  wrapper = mount(BasicLayout, {
    attachTo: document.body,
    global: {
      plugins: [router],
      stubs: {
        RidgeNav: { name: 'RidgeNav', props: ['badges', 'groups', 'pinned'], template: '<nav data-test="team-count">{{ badges.notices }}</nav>' },
        ...(realContextMenu ? {} : { ContextMenu: true }), BrandMark: true,
        ModeSetupDialog: { props: ['modelValue'], template: '<div v-if="modelValue" data-test="select-edition" />' },
      },
    },
  })
  await flushPromises()
  return router
}

beforeEach(() => {
  narrow = false
  mocks.setting.mockReset().mockResolvedValue({ code: 0, data: { systemName: '智维', shortName: '智维' } })
  mocks.me.mockReset().mockImplementation(async () => ({ code: 0, data: { admin: mocks.admin, username: 'tester' } }))
  mocks.setAdmin.mockReset()
  mocks.reload.mockReset().mockResolvedValue(undefined)
  mocks.onAuthRevoked.mockClear()
  mocks.closeNotifications.mockClear()
  mocks.noticeCount = 2
  mocks.notificationCount = 7
  mocks.mode = 'enterprise'
  mocks.admin = false
  mocks.teams = []
  useActiveTeam().setActiveTeam(null)
  useEdition().setPlatformMode('')
  listeners = new Set()
  vi.stubGlobal('matchMedia', vi.fn(() => ({
    get matches() { return narrow },
    addEventListener: (_event: string, listener: (event: MediaQueryListEvent) => void) => listeners.add(listener),
    removeEventListener: (_event: string, listener: (event: MediaQueryListEvent) => void) => listeners.delete(listener),
  })))
  vi.spyOn(HTMLElement.prototype, 'getClientRects').mockImplementation(function (this: HTMLElement) {
    const hidden = this.closest('.workspace-toolbar') && narrow
    return { length: hidden ? 0 : 1, item: () => null, [Symbol.iterator]: function* () {} } as unknown as DOMRectList
  })
  vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
    const top = this.closest('.workspace-toolbar') ? 20 : 40
    return DOMRect.fromRect({ x: 100, y: top, width: 120, height: 34 })
  })
})

it('两款皮肤共用搜索与明暗按钮之间的唯一换肤入口', async () => {
  const { setSkin, skins } = await import('@/composables/useTheme')
  await layout()
  const tools = wrapper!.get('.workspace-tools')
  try {
    for (const skin of skins) {
      setSkin(skin.id)
      await flushPromises()
      expect(tools.findAll('.skin-trigger')).toHaveLength(1)
      expect(tools.get('.rz-search + .theme-select .skin-trigger').text()).toContain(skin.name)
      expect(tools.get('.theme-select + button').attributes('aria-label')).toMatch(/^切换到[深浅]色$/)
    }
  } finally {
    setSkin('prism')
    localStorage.removeItem('aiops.skin')
  }
})

it('另一标签页退出后立即关闭团队通知连接并返回登录页', async () => {
  vi.stubEnv('MODE', 'development')
  const router = await layout()
  const revoke = mocks.onAuthRevoked.mock.calls[0]![0] as (reason: string) => void
  revoke('remote-logout')
  expect(mocks.closeNotifications).toHaveBeenCalledTimes(1)
  await flushPromises()
  expect(router.currentRoute.value.name).toBe('login')
})

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  vi.restoreAllMocks()
  vi.unstubAllEnvs()
  vi.unstubAllGlobals()
})

describe('运行版本', () => {
  it('旧实例没有版本记录时，不弹出切换版本的对话框', async () => {
    mocks.mode = ''
    await layout()
    expect(wrapper!.find('[data-test="select-edition"]').exists()).toBe(false)
    expect(wrapper!.find('.workspace-tools').exists()).toBe(false)
    mocks.mode = 'personal'
    await wrapper!.get('.mode-unset-banner button').trigger('click')
    await flushPromises()
    expect(wrapper!.find('.workspace-tools').exists()).toBe(true)
  })
})

describe('顶部工具区', () => {
  it('顶部显示账号、历史和消息，折叠侧栏后退出仍有明确的操作名', async () => {
    await layout()
    expect(wrapper!.get('.workspace-tools .rz-profile').text()).toContain('测试账号')
    expect(wrapper!.find('.workspace-tools [aria-label="历史会话"]').exists()).toBe(true)
    expect(wrapper!.find('.workspace-tools [aria-label^="消息"]').exists()).toBe(true)
    await wrapper!.get('.rz-scope button').trigger('click')
    expect(wrapper!.get('.user-row').attributes('aria-label')).toContain('测试账号')
    expect(wrapper!.find('.user-row button[aria-label="退出登录"]').exists()).toBe(true)
    localStorage.removeItem('aiops.sidebarCollapsed')
  })
  it('折叠侧栏后头像仍可直达账号设置', async () => {
    const router = await layout()
    await wrapper!.get('.rz-scope button').trigger('click')
    const link = wrapper!.get('.rz-profile')
    expect(link.attributes('href')).toBe('/settings?section=account')
    expect(link.attributes('aria-label')).toContain('测试账号')
    await link.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ section: 'account' })
    localStorage.removeItem('aiops.sidebarCollapsed')
  })

  it('窄屏自动折叠，手动展开不覆盖桌面偏好，仍可访问会话历史', async () => {
    localStorage.setItem('aiops.sidebarCollapsed', '0')
    await layout()
    await setNarrow(true)
    expect(wrapper!.get('#app-sidebar').classes()).toContain('collapsed')
    expect(wrapper!.get('#app-sidebar').attributes('inert')).toBeUndefined()
    expect(wrapper!.find('header.topbar').exists()).toBe(false)
    expect(wrapper!.find('.mobile-tabs').exists()).toBe(false)
    await wrapper!.get('.rz-scope button').trigger('click')
    expect(wrapper!.get('#app-sidebar').classes()).not.toContain('collapsed')
    expect(localStorage.getItem('aiops.sidebarCollapsed')).toBe('0')
    await wrapper!.get('.workspace-toolbar .history-trigger').trigger('click')
    await flushPromises()
    expect(document.querySelector('#session-history-panel')?.textContent).toContain('有效会话')
    await setNarrow(false)
    expect(wrapper!.get('#app-sidebar').classes()).not.toContain('collapsed')
    await setNarrow(true)
    expect(wrapper!.get('#app-sidebar').classes()).toContain('collapsed')
    localStorage.removeItem('aiops.sidebarCollapsed')
  })
  it('窄屏导航完成后收起侧栏，桌面折叠偏好不变', async () => {
    localStorage.setItem('aiops.sidebarCollapsed', '1')
    const router = await layout()
    await setNarrow(true)
    await wrapper!.get('.rz-scope button').trigger('click')
    expect(wrapper!.get('#app-sidebar').classes()).not.toContain('collapsed')
    await router.push('/notices'); await flushPromises()
    expect(wrapper!.get('#app-sidebar').classes()).toContain('collapsed')
    await setNarrow(false)
    expect(wrapper!.get('#app-sidebar').classes()).toContain('collapsed')
    localStorage.removeItem('aiops.sidebarCollapsed')
  })
  it('锁定页签保留页面实例，解锁并切换后释放缓存', async () => {
    const router = await layout()
    const lock = () => wrapper!.get('button[aria-label="固定页签 · 总览"]')
    const draft = () => wrapper!.get<HTMLInputElement>('input[aria-label="总览草稿"]')
    await draft().setValue('待处理内容')
    await lock().trigger('click')
    expect(lock().attributes('aria-pressed')).toBe('true')
    await router.push('/notices'); await flushPromises()
    expect(wrapper!.find('button[aria-label="关闭页签 · 总览"]').exists()).toBe(false)
    await wrapper!.get('.shell-tab-trigger').trigger('click'); await flushPromises()
    expect(draft().element.value).toBe('待处理内容')
    await lock().trigger('click')
    await router.push('/notices'); await flushPromises()
    await router.push('/overview'); await flushPromises()
    expect(draft().element.value).toBe('')
  })
  it('首个请求未返回时卸载，不再读取身份或安装通知监听', async () => {
    let resolve!: (value: unknown) => void
    mocks.setting.mockReturnValueOnce(new Promise(r => { resolve = r }))
    const add = vi.spyOn(window, 'addEventListener')
    const intervals = vi.spyOn(window, 'setInterval')
    await layout()
    wrapper!.unmount(); wrapper = undefined
    resolve({ code: 0, data: { systemName: '旧身份设置', shortName: '旧' } })
    await flushPromises()
    expect(mocks.me).not.toHaveBeenCalled()
    expect(mocks.setAdmin).not.toHaveBeenCalled()
    expect(mocks.reload).not.toHaveBeenCalled()
    expect(add.mock.calls.some(([name]) => name === 'notices-updated')).toBe(false)
    expect(intervals).not.toHaveBeenCalled()
    expect(document.title).not.toBe('旧身份设置')
  })
  it.each([
    ['ADMIN', true], ['OPERATOR', false], ['READONLY', false],
  ] as const)('记忆库只按当前运维组角色 %s 显示，平台管理员不越权', async (role, visible) => {
    mocks.admin = true
    mocks.teams = [{ id: 7, name: '测试组', myRole: role }]
    await layout()
    type NavGroup = { title: string; items: string[][]; children?: NavGroup[] }
    const flatten = (list: NavGroup[]): string[][] => list.flatMap(g => [...g.items, ...(g.children ? flatten(g.children) : [])])
    const groups = wrapper!.findComponent({ name: 'RidgeNav' }).props('groups') as NavGroup[]
    expect(flatten(groups).some(item => item[0] === 'memory')).toBe(visible)
    const common = groups.find(g => g.title === '通用功能')
    const aiGroup = common?.children?.find(g => g.title === 'AI 运维')
    expect(aiGroup?.items.some(item => item[0] === 'memory')).toBe(visible)
  })
  it.each([false, true])('团队版菜单集中、保留个人版分类结构且没有重复入口，管理员状态为 %s', async (admin) => {
    mocks.admin = admin
    await layout()
    type NavGroup = { title: string; teamOnly?: boolean; items: string[][]; children?: NavGroup[] }
    const flatten = (list: NavGroup[]): string[][] => list.flatMap(g => [...g.items, ...(g.children ? flatten(g.children) : [])])
    const nav = wrapper!.findComponent({ name: 'RidgeNav' })
    const groups = nav.props('groups') as NavGroup[]
    const teamGroups = groups.filter((group) => group.teamOnly)
    expect(teamGroups).toHaveLength(1)
    expect(teamGroups[0]!.title).toBe('团队版')
    const names = teamGroups[0]!.items.map((item) => item[0])
    expect(names).toEqual(expect.arrayContaining(['team-overview', 'teams', 'approvals', 'terminal-sessions', 'notices']))
    expect(names.includes('users')).toBe(admin)
    expect(names.includes('platform')).toBe(admin)
    const allNames = [...flatten(groups), ...nav.props('pinned')].map((item) => item[0])
    expect(allNames.filter((name) => name === 'team-overview')).toHaveLength(1)
    expect(new Set(allNames).size).toBe(allNames.length)
    expect(groups.map((group) => group.title)).toEqual(['团队版', '通用功能'])
    expect(nav.props('pinned')).toEqual([])

    // 通用功能内部保留个人版完整分类结构（总览 + AI 运维 + 常规入口 + 系统 + 尾部入口）
    const commonChildren = groups[1]!.children || []
    expect(groups[1]!.items).toEqual([])
    expect(commonChildren[0]).toEqual({ title: '', items: [['overview', '总览']] })
    expect(commonChildren.filter(g => g.title).map(g => g.title)).toEqual(['AI 运维', '网站', '系统', '自动化'])
    expect(commonChildren.find(g => g.title === '自动化')!.items.map(i=>i[0])).toEqual(['schedules','script-library','inspection','automation-runs'])
    expect(commonChildren.find(g => g.title === '网站')!.items.slice(0, 2).map(i => i[1])).toEqual(['Nginx', 'Caddy'])
    expect(commonChildren.find(g => g.title === '网站')!.items.map(i => i[0])).toEqual([
      'websites', 'website-caddy', 'website-certificates', 'website-templates', 'website-runtimes',
    ])
    expect(allNames).not.toContain('service-management')
    expect(allNames).toEqual(expect.arrayContaining(['releases', 'containers', 'k8s']))
    const aiSub = commonChildren.find(g => g.title === 'AI 运维')!
    expect(aiSub.items.map(i => i[0])).toEqual(['diagnose', 'experts', 'versions', 'model-settings'])
    const sysSub = commonChildren.find(g => g.title === '系统')!
    expect(sysSub.items.map(i => i[0])).toEqual(['host-exec', 'monitor', 'firewall', 'disks', 'processes', 'ssh-management', 'file-share'])
  })

  it('历史菜单 Esc 只关闭菜单并还焦会话操作按钮', async () => {
    await layout(true)
    document.querySelector<HTMLButtonElement>('.workspace-toolbar .history-trigger')!.click()
    await flushPromises()
    const trigger = document.querySelector<HTMLButtonElement>('.history-actions')!
    trigger.focus(); trigger.click(); await flushPromises()
    const menu = document.querySelector<HTMLElement>('[role="menu"]')!
    expect(document.querySelector('#session-history-panel')?.contains(menu)).toBe(true)
    const first = menu.querySelector<HTMLButtonElement>('[role="menuitem"]')!
    expect(document.activeElement).toBe(first)
    first.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }))
    await flushPromises()
    expect(document.querySelector('[role="menu"]')).toBeNull()
    expect(document.querySelector('#session-history-panel')).not.toBeNull()
    expect(document.activeElement).toBe(trigger)
  })

  it('右键菜单可预选会话，面板按钮可直接进入批量删除', async () => {
    await layout(true)
    document.querySelector<HTMLButtonElement>('.workspace-toolbar .history-trigger')!.click()
    await flushPromises()
    const panel = document.querySelector('#session-history-panel')!
    const row = panel.querySelector<HTMLButtonElement>('.session-row')!
    row.dispatchEvent(new MouseEvent('contextmenu', { bubbles: true, cancelable: true, clientX: 40, clientY: 50 }))
    await flushPromises()
    const items = [...panel.querySelectorAll<HTMLButtonElement>('[role="menuitem"]')]
    expect(items.map(button => button.textContent?.trim())).toEqual(['删除会话', '批量删除'])
    items[1]!.click()
    await flushPromises()
    expect(row.getAttribute('aria-checked')).toBe('true')
    panel.querySelector<HTMLButtonElement>('.sel-cancel')!.click()
    await flushPromises()
    panel.querySelector<HTMLButtonElement>('.history-batch')!.click()
    await flushPromises()
    expect(row.getAttribute('aria-checked')).toBe('false')
    expect(panel.querySelector<HTMLButtonElement>('.sel-del')!.disabled).toBe(true)
  })

  it('路由变化时关闭历史面板', async () => {
    const router = await layout()
    document.querySelector<HTMLButtonElement>('.workspace-toolbar .history-trigger')!.click()
    await flushPromises()
    expect(document.querySelector('#session-history-panel')).not.toBeNull()
    await router.push('/notices')
    await flushPromises()
    expect(document.querySelector('#session-history-panel')).toBeNull()
    expect(document.querySelector('.workspace-toolbar .history-trigger')?.getAttribute('aria-expanded')).toBe('false')
  })

  it.each([0, 2, 100])('消息数量为 %i 时保持正确显示和导航', async (count) => {
    mocks.noticeCount = count
    const router = await layout()
    const button = document.querySelector<HTMLButtonElement>('.workspace-tools button[aria-label^="消息"]')!
    expect(button).not.toBeNull()
    expect(button.getAttribute('aria-label')).toContain(String(count))
    expect(button.querySelector('.topbar-count')?.textContent ?? '').toBe(count > 99 ? '99+' : count ? String(count) : '')
    expect(document.querySelector('[data-test="team-count"]')?.textContent).toBe(String(count))
    button.click()
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('notices')
    expect(button.classList.contains('active')).toBe(true)
  })
})

describe('独立部署版本隔离（无侧栏切换器）', () => {
  it.each([true, false])('团队版登录态下管理员与组员侧栏均无切换器（admin=%s）', async (admin) => {
    mocks.admin = admin
    mocks.teams = [{ id: 9, name: '智维运维组', myRole: admin ? 'ADMIN' : 'OPERATOR' }]
    await layout()
    expect(wrapper!.find('.workspace-switch').exists()).toBe(false)
    expect(wrapper!.find('.shell-team').exists()).toBe(true)
    const nav = wrapper!.findComponent({ name: 'RidgeNav' })
    const groups = nav.props('groups') as Array<{ title: string }>
    expect(groups.map((g) => g.title)).toEqual(['团队版', '通用功能'])
    expect(nav.props('pinned')).toEqual([])
  })

  it.each([true, false])('旧个人版偏好不能覆盖团队后端模式（admin=%s）', async (admin) => {
    mocks.admin = admin
    mocks.teams = [{ id: 9, name: '智维运维组', myRole: admin ? 'ADMIN' : 'OPERATOR' }]
    localStorage.setItem('aiops.loginEdition', 'personal')
    localStorage.setItem('aiops.mode', 'personal')
    await layout()
    expect(useEdition().edition.value).toBe('enterprise')
    expect(useEdition().personal.value).toBe(false)
    expect(wrapper!.find('.shell-team').exists()).toBe(true)
    const nav = wrapper!.findComponent({ name: 'RidgeNav' })
    expect((nav.props('groups') as Array<{ title: string }>).map((g) => g.title)).toEqual(['团队版', '通用功能'])
  })
})

it('已有隐藏偏好立即隐藏侧栏，同页恢复和跨标签修改同步且只关闭欢迎页签', async () => {
  localStorage.setItem('aiops.username', 'tester')
  localStorage.setItem('aiops.welcome.hidden.tester', '1')
  const router = await layout()
  expect(wrapper!.find('.welcome-nav-link').exists()).toBe(false)
  setWelcomeHidden(false)
  await flushPromises()
  expect(wrapper!.find('.welcome-nav-link').exists()).toBe(true)
  await router.push('/welcome')
  await router.push('/overview')
  setWelcomeHidden(true)
  await flushPromises()
  expect(wrapper!.find('[aria-label="关闭页签 · 快速上手"]').exists()).toBe(false)
  expect(wrapper!.findAll('.shell-tab-trigger').map(tab => tab.text())).toEqual(['总览'])
  localStorage.removeItem('aiops.welcome.hidden.tester')
  window.dispatchEvent(new StorageEvent('storage', { key: 'aiops.welcome.hidden.tester' }))
  await flushPromises()
  expect(wrapper!.find('.welcome-nav-link').exists()).toBe(true)
  localStorage.removeItem('aiops.username')
})

it('团队选择支持键盘、外部点击及路由关闭，页面标题跟随导航', async () => {
  mocks.teams = [{ id: 9, name:'测试组', myRole:'ADMIN' }, { id:10, name:'研发组', myRole:'MEMBER' }]
  const router = await layout()
  const trigger = wrapper!.get('.shell-team-btn')
  await trigger.trigger('keydown', {key:'ArrowDown'})
  await flushPromises()
  const options = wrapper!.findAll('.shell-team-menu button')
  expect(document.activeElement).toBe(options[0].element)
  await options[0].trigger('keydown', {key:'ArrowDown'})
  await flushPromises()
  expect(document.activeElement).toBe(options[1].element)
  await options[1].trigger('keydown', {key:'Escape'})
  expect(document.activeElement).toBe(trigger.element)
  await trigger.trigger('click')
  document.body.dispatchEvent(new Event('pointerdown', {bubbles:true}))
  await flushPromises()
  expect(trigger.attributes('aria-expanded')).toBe('false')
  await trigger.trigger('click')
  await router.push('/team-overview')
  await flushPromises()
  expect(wrapper!.find('.shell-team-menu').exists()).toBe(false)
  expect(document.title).toBe('团队总览 · 智维')
})

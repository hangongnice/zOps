import { describe, it, expect, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import WorkspaceNav from './WorkspaceNav.vue'

// 结构照真实侧栏：一个折叠分类 + 一个平铺入口 + 另一个折叠分类
const groups = [
  { title: '系统', items: [['monitor', '监控'], ['processes', '进程管理']] },
  { title: '', items: [['containers', '容器']] },
  { title: 'AI 运维', items: [['diagnose', '运维助手'], ['experts', '专家团']] },
]

const STORAGE_KEY = 'aiops.navGroupsExpanded.v1'

function mountNav(activePage = 'monitor') {
  return mount(WorkspaceNav, { props: { groups, activePage, icons: {} } })
}

/** 分类标题按钮，按渲染顺序：0 = 系统，1 = AI 运维。 */
function toggleAt(w: ReturnType<typeof mountNav>, i: number) {
  return w.findAll('.group-toggle')[i]!
}
/** 分类的子项容器，按渲染顺序：0 = 系统，1 = 无标题的容器，2 = AI 运维。 */
function itemsAt(w: ReturnType<typeof mountNav>, i: number) {
  return w.findAll('.group-items')[i]!.findAll('button')
}

describe('侧栏分类折叠', () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it('展开分类后点同组里的另一项，分类保持展开', async () => {
    const w = mountNav('monitor')

    await toggleAt(w, 0).trigger('click')
    expect(toggleAt(w, 0).attributes('aria-expanded')).toBe('true')

    await itemsAt(w, 0)[1]!.trigger('click')

    expect(w.emitted('navigate')?.[0]).toEqual(['processes'])
    expect(toggleAt(w, 0).attributes('aria-expanded')).toBe('true')
  })

  it('展开分类后点平铺入口，分类收起', async () => {
    const w = mountNav('monitor')

    await toggleAt(w, 0).trigger('click')
    await itemsAt(w, 1)[0]!.trigger('click')

    expect(w.emitted('navigate')?.[0]).toEqual(['containers'])
    expect(toggleAt(w, 0).attributes('aria-expanded')).toBe('false')
  })

  it('展开一个分类再展开另一个时，前一个收起（手风琴）', async () => {
    const w = mountNav('monitor')

    await toggleAt(w, 0).trigger('click')
    await toggleAt(w, 1).trigger('click')

    expect(toggleAt(w, 0).attributes('aria-expanded')).toBe('false')
    expect(toggleAt(w, 1).attributes('aria-expanded')).toBe('true')
  })

  it('刷新后保持上次展开的分类', () => {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(['系统']))

    const w = mountNav('monitor')

    expect(toggleAt(w, 0).attributes('aria-expanded')).toBe('true')
    expect(toggleAt(w, 1).attributes('aria-expanded')).toBe('false')
  })

  it('个人版菜单异步替换临时团队版菜单后恢复保存的分类', async () => {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(['系统']))
    const w = mount(WorkspaceNav, { props: {
      groups: [{ title: '团队版', items: [['teams', '团队管理']] }],
      activePage: 'monitor', icons: {}, defaultExpanded: '团队版',
    } })
    expect(w.get('[aria-label="团队版"]').attributes('aria-expanded')).toBe('true')
    await w.setProps({ groups, defaultExpanded: undefined })
    expect(w.get('[aria-label="系统"]').attributes('aria-expanded')).toBe('true')
    expect(JSON.parse(localStorage.getItem(STORAGE_KEY)!)).toEqual(['系统'])
    await w.get('[aria-label="系统"]').trigger('click')
    await w.setProps({ groups: [...groups] })
    expect(w.get('[aria-label="系统"]').attributes('aria-expanded')).toBe('false')
    w.unmount()
  })

  it('点同组子项后展开状态写回本地，刷新仍保持', async () => {
    const w = mountNav('monitor')

    await toggleAt(w, 0).trigger('click')
    await itemsAt(w, 0)[1]!.trigger('click')

    expect(JSON.parse(localStorage.getItem(STORAGE_KEY) || '[]')).toEqual(['系统'])
  })
})


describe('团队版导航标识', () => {
  const teamPages = ['team-overview', 'teams', 'approvals', 'notifications']
  const teamGroups = [
    { title: '团队协作', items: [['approvals', '审批中心'], ['notifications', '通知中心']] },
    { title: '', items: [['teams', '团队管理'], ['platform', '平台看板']] },
  ]
  beforeEach(() => { localStorage.clear() })

  it('只标记团队入口，整组共用标记且保留未读角标与导航行为', async () => {
    const w = mount(WorkspaceNav, { props: {
      groups: teamGroups, pinned: [['team-overview', '团队总览']], activePage: 'teams', icons: {},
      teamPages, badges: { notifications: 12 },
    } })
    expect(w.get('.group-toggle .nav-edition-tag').text()).toBe('团队')
    expect(w.get('.workspace-nav-pinned .nav-edition-tag').text()).toBe('团队')
    expect(w.get('[aria-label="团队管理"] .nav-edition-tag').text()).toBe('团队')
    expect(w.get('[aria-label="平台看板"]').find('.nav-edition-tag').exists()).toBe(false)
    expect(w.get('[aria-label="通知中心"] .nav-badge').text()).toBe('12')
    expect(w.get('[aria-label="通知中心"]').find('.nav-edition-tag').exists()).toBe(false)
    await w.get('[aria-label="团队管理"]').trigger('click')
    expect(w.emitted('navigate')?.[0]).toEqual(['teams'])
    await w.setProps({ teamPages: [] })
    expect(w.findAll('.nav-edition-tag')).toHaveLength(0)
    expect(w.get('[aria-label="平台看板"]').attributes('title')).toBe('平台看板')
    w.unmount()
  })

  it('收起后保留版本提示，弹出菜单仍展示分组标识并可导航', async () => {
    const w = mount(WorkspaceNav, { attachTo: document.body, props: {
      groups: teamGroups, activePage: 'teams', icons: {}, teamPages, collapsed: true,
    } })
    expect(w.get('nav').classes()).toContain('is-collapsed')
    expect(w.get('[aria-label="团队管理"]').attributes('title')).toContain('团队版专属')
    await w.get('[aria-label="团队协作"]').trigger('click')
    const flyout = document.querySelector('.nav-flyout')!
    expect(flyout.querySelector('.nav-flyout-title .nav-edition-tag')?.textContent).toBe('团队')
    const approvals = flyout.querySelector<HTMLButtonElement>('[aria-label="审批中心"]')!
    approvals.click()
    expect(w.emitted('navigate')?.[0]).toEqual(['approvals'])
    w.unmount()
  })
})


describe('团队专属分组', () => {
  it('权限加载后分组减少，终端与计划任务的平铺容器仍占据独立高度', async () => {
    const team = { title: '团队协作', teamOnly: true, items: [['teams', '团队管理']] }
    const terminal = { title: '', items: [['terminal', '终端']] }
    const schedule = { title: '', items: [['schedules', '计划任务']] }
    const w = mount(WorkspaceNav, { props: { groups: [team, terminal, schedule], activePage: 'schedules', icons: {} } })
    await flushPromises()
    await w.setProps({ groups: [terminal, schedule] })
    await flushPromises()
    const containers = w.findAll('.group-items')
    expect(containers).toHaveLength(2)
    for (const c of containers) expect((c.element as HTMLElement).style.maxHeight).toBe('none')
    expect(containers[0]!.text()).toBe('终端')
    expect(containers[1]!.text()).toBe('计划任务')
    w.unmount()
  })

  it('治理和账号整组标记，独立告警仍通用，折叠浮层保留分组归属', async () => {
    const w = mount(WorkspaceNav, { attachTo: document.body, props: {
      groups: [
        { title: '平台治理', teamOnly: true, items: [['platform', '平台看板'], ['alerts', '告警中心']] },
        { title: '权限与账号', teamOnly: true, items: [['users', '账号管理']] },
        { title: '', items: [['alerts', '告警中心']] },
      ],
      activePage: 'platform', icons: {}, teamPages: [], collapsed: true,
    } })
    expect(w.get('[aria-label="平台治理"] .nav-edition-tag').text()).toBe('团队')
    expect(w.get('[aria-label="权限与账号"] .nav-edition-tag').text()).toBe('团队')
    expect(w.get('section.is-plain [aria-label="告警中心"]').find('.nav-edition-tag').exists()).toBe(false)
    await w.get('[aria-label="平台治理"]').trigger('click')
    const flyout = document.querySelector('.nav-flyout')!
    expect(flyout.querySelector('.nav-flyout-title .nav-edition-tag')?.textContent).toBe('团队')
    flyout.querySelector<HTMLButtonElement>('[aria-label="平台看板"]')!.click()
    expect(w.emitted('navigate')?.[0]).toEqual(['platform'])
    w.unmount()
  })
})


describe('嵌套子分类（团队版通用功能）', () => {
  const nestedGroups = [
    {
      title: '团队版',
      teamOnly: true,
      items: [['team-overview', '团队总览'], ['teams', '团队管理']],
    },
    {
      title: '通用功能',
      items: [],
      children: [
        { title: '', items: [['overview', '总览']] },
        { title: 'AI 运维', items: [['diagnose', '运维助手'], ['experts', '专家团']] },
        { title: '', items: [['websites', '网站']] },
        { title: '系统', items: [['host-exec', '文件管理'], ['monitor', '监控']] },
      ],
    },
  ]

  beforeEach(() => {
    localStorage.clear()
  })

  it('通用功能汇总所有嵌套入口数量，二级分类互斥展开且保持父分类打开', async () => {
    const w = mount(WorkspaceNav, {
      props: { groups: nestedGroups, activePage: 'diagnose', icons: {}, defaultExpanded: '团队版' },
    })
    const commonToggle = w.get('button[aria-label="通用功能"]')
    expect(commonToggle.get('.group-count').text()).toBe('6')
    expect(commonToggle.classes()).toContain('is-active')

    await commonToggle.trigger('click')
    expect(commonToggle.attributes('aria-expanded')).toBe('true')

    const aiToggle = w.get('button[aria-label="AI 运维"]')
    const sysToggle = w.get('button[aria-label="系统"]')
    expect(aiToggle.classes()).toContain('is-active')
    expect(sysToggle.classes()).not.toContain('is-active')

    await aiToggle.trigger('click')
    expect(commonToggle.attributes('aria-expanded')).toBe('true')
    expect(aiToggle.attributes('aria-expanded')).toBe('true')
    expect(JSON.parse(localStorage.getItem(STORAGE_KEY) || '[]')).toEqual(['通用功能', 'AI 运维'])

    // 点击二级分类中的项，父分类和该二级分类都保持展开
    await w.get('button[aria-label="专家团"]').trigger('click')
    expect(w.emitted('navigate')?.[0]).toEqual(['experts'])
    expect(commonToggle.attributes('aria-expanded')).toBe('true')
    expect(aiToggle.attributes('aria-expanded')).toBe('true')

    // 展开同级另一个二级分类，前一个收起，父分类保持展开
    await sysToggle.trigger('click')
    expect(commonToggle.attributes('aria-expanded')).toBe('true')
    expect(aiToggle.attributes('aria-expanded')).toBe('false')
    expect(sysToggle.attributes('aria-expanded')).toBe('true')
    expect(JSON.parse(localStorage.getItem(STORAGE_KEY) || '[]')).toEqual(['通用功能', '系统'])

    // 点击父分类内的平铺入口，收起二级分类但保留父分类展开
    await w.get('button[aria-label="网站"]').trigger('click')
    expect(w.emitted('navigate')?.[1]).toEqual(['websites'])
    expect(commonToggle.attributes('aria-expanded')).toBe('true')
    expect(sysToggle.attributes('aria-expanded')).toBe('false')
    expect(JSON.parse(localStorage.getItem(STORAGE_KEY) || '[]')).toEqual(['通用功能'])
    w.unmount()
  })

  it('刷新后恢复嵌套展开路径，旧个人版记录自动回退默认分组', () => {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(['通用功能', '系统']))
    const restored = mount(WorkspaceNav, {
      props: { groups: nestedGroups, activePage: 'monitor', icons: {}, defaultExpanded: '团队版' },
    })
    expect(restored.get('button[aria-label="通用功能"]').attributes('aria-expanded')).toBe('true')
    expect(restored.get('button[aria-label="系统"]').attributes('aria-expanded')).toBe('true')
    expect(restored.get('button[aria-label="AI 运维"]').attributes('aria-expanded')).toBe('false')
    restored.unmount()

    localStorage.setItem(STORAGE_KEY, JSON.stringify(['系统']))
    const fallback = mount(WorkspaceNav, {
      props: { groups: nestedGroups, activePage: 'overview', icons: {}, defaultExpanded: '团队版' },
    })
    expect(fallback.get('button[aria-label="团队版"]').attributes('aria-expanded')).toBe('true')
    expect(fallback.get('button[aria-label="通用功能"]').attributes('aria-expanded')).toBe('false')
    fallback.unmount()
  })

  it('侧栏收起态弹出通用功能浮层时保留二级分类并可导航', async () => {
    const w = mount(WorkspaceNav, {
      attachTo: document.body,
      props: { groups: nestedGroups, activePage: 'overview', icons: {}, collapsed: true },
    })
    await w.get('button[aria-label="通用功能"]').trigger('click')
    const flyout = document.querySelector('.nav-flyout')!
    expect(flyout.querySelector('[aria-label="总览"]')).not.toBeNull()
    expect(flyout.querySelector('[aria-label="专家团"]')).toBeNull()

    flyout.querySelector<HTMLButtonElement>('[aria-label="AI 运维"]')!.click()
    await flushPromises()
    const experts = flyout.querySelector<HTMLButtonElement>('[aria-label="专家团"]')!
    expect(experts).not.toBeNull()
    experts.click()
    await flushPromises()

    expect(w.emitted('navigate')?.[0]).toEqual(['experts'])
    expect(document.querySelector('.nav-flyout')).toBeNull()
    w.unmount()
  })
})

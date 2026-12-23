import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'

/**
 * 平台看板（仅管理员）：
 * 非管理员访问要给出明确提示，不能是一片空白；没有用户时要显示空态；
 * 六个统计指标标签必须始终在，否则「看板」看起来像加载失败。
 */

const getAdminOverview = vi.fn()

vi.mock('@/api/admin', () => ({
  getAdminOverview: () => getAdminOverview(),
}))

vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))
vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({ nickname: '管理员', username: 'admin' }),
}))

import AdminOverviewView from '@/views/admin/AdminOverviewView.vue'

const EMPTY_TOTALS = {
  userCount: 0,
  enabledUserCount: 0,
  hostCount: 0,
  sessionCount: 0,
  roundCount: 0,
  commandCount: 0,
  deniedCommandCount: 0,
  activeToday: 0,
  operatorRejectedCommandCount: 0,
  pendingPasswordChangeCount: 0,
  disabledUserCount: 0,
}

const EMPTY_FREE_USAGE = {
  todayRequests: 0,
  todayTokens: 0,
  todayUsers: 0,
  totalRequests: 0,
  totalTokens: 0,
  dailyRequestLimit: 0,
  dailyTokenLimit: 0,
  ratePerMinute: 0,
}

function mountPage() {
  return mount(AdminOverviewView, {
    global: {
      // v-loading 由 Element Plus 全局注册，单测里用空指令替身即可
      directives: { loading: {} },
    },
  })
}

describe('平台看板 · 权限与空态', () => {
  beforeEach(() => {
    getAdminOverview.mockReset()
  })

  it('非管理员访问时显示 403 提示', async () => {
    getAdminOverview.mockResolvedValue({
      code: 403,
      message: '只有管理员可以查看平台使用总览',
    })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('只有管理员可以查看平台使用总览')

    wrapper.unmount()
  })

  it.each([
    ['OWNER', '成员'],
    ['ADMIN', '管理员'],
    ['USER', '成员'],
  ])('正确显示 %s 的账号身份', async (role, label) => {
    getAdminOverview.mockResolvedValue({
      code: 0,
      data: {
        totals: { ...EMPTY_TOTALS, userCount: 1 },
        users: [{ id: 2, username: 'demoops', nickname: '演示账号', role, status: 1,
          hostCount: 1, sessionCount: 0, roundCount: 0, commandCount: 0, deniedCount: 0,
          lastLoginAt: null, lastActivityAt: null }],
        daily: [], freeUsage: EMPTY_FREE_USAGE,
      },
    })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.get('.users-table').text()).toContain(label)
    expect(wrapper.get('.users-table').text()).not.toContain('所有者')
    expect(wrapper.get('.users-table').text()).not.toContain('普通用户')
    wrapper.unmount()
  })

  it('没有用户时显示空态，统计指标标签仍在', async () => {
    getAdminOverview.mockResolvedValue({
      code: 0,
      data: { totals: EMPTY_TOTALS, users: [], daily: [], freeUsage: EMPTY_FREE_USAGE },
    })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('暂无注册用户')
    expect(wrapper.text()).toContain('注册用户')
    expect(wrapper.text()).toContain('今日活跃')
    expect(wrapper.text()).toContain('诊断会话')
    expect(wrapper.text()).toContain('平台免费模型用量')
    expect(wrapper.text()).toContain('所有用户合计')
    expect(wrapper.text()).toContain('今日请求')
    expect(wrapper.text()).toContain('今日 Token')
    expect(wrapper.text()).toContain('今日使用人数')
    expect(wrapper.text()).toContain('累计请求')
    expect(wrapper.text()).toContain('累计 Token')

    wrapper.unmount()
  })

  it('有每日数据时渲染趋势图与数据表', async () => {
    getAdminOverview.mockResolvedValue({
      code: 0,
      data: {
        totals: EMPTY_TOTALS,
        users: [],
        daily: [
          { date: '2026-10-12', sessions: 1, commands: 2, activeUsers: 1 },
          { date: '2026-10-13', sessions: 3, commands: 4, activeUsers: 2 },
        ],
        freeUsage: EMPTY_FREE_USAGE,
      },
    })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.get('.chart-card .card-title').text()).toBe('近 7 天命令执行趋势')
    expect(wrapper.get('svg.trend-svg').attributes('aria-label')).toBe('近 7 天命令执行趋势')
    expect(wrapper.find('svg.trend-svg').exists()).toBe(true)
    expect(wrapper.text()).toContain('查看数据表')
    expect(wrapper.text()).toContain('2026-10-13')

    wrapper.unmount()
  })

  it('有风险提示时渲染提示条', async () => {
    getAdminOverview.mockResolvedValue({
      code: 0,
      data: {
        totals: EMPTY_TOTALS,
        users: [],
        daily: [],
        freeUsage: EMPTY_FREE_USAGE,
        riskAlerts: [
          {
            level: 'warning',
            title: 'AI 当前可跳过人工确认直接执行命令',
            detail: '审批模式为「全自动执行」',
            route: 'settings',
          },
        ],
      },
    })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('.risk-strip').exists()).toBe(true)
    expect(wrapper.text()).toContain('AI 当前可跳过人工确认直接执行命令')

    wrapper.unmount()
  })

  it('渲染命令质量、被拦截命令与最近动态', async () => {
    getAdminOverview.mockResolvedValue({
      code: 0,
      data: {
        totals: EMPTY_TOTALS,
        users: [],
        daily: [],
        freeUsage: EMPTY_FREE_USAGE,
        riskAlerts: [],
        commandQuality: {
          today: { executed: 4, succeeded: 3, successRate: 75, avgDurationMs: 120 },
          last7d: { executed: 20, succeeded: 18, successRate: 90, avgDurationMs: 110 },
          failedTop: [{ command: 'systemctl restart nginx', count: 2 }],
        },
        blockedTop: [
          { command: 'rm -rf /tmp/x', count: 3, lastAt: '2026-10-19T10:00:00Z' },
        ],
        recentActivity: [
          {
            auditId: 1,
            operator: 'alice',
            hostName: 'web-01',
            command: 'df -h',
            result: 'SUCCESS',
            createdAt: '2026-10-19T10:00:00Z',
          },
        ],
      },
    })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('命令质量')
    expect(wrapper.text()).toContain('75%')
    expect(wrapper.text()).toContain('systemctl restart nginx')
    expect(wrapper.text()).toContain('被拦截命令')
    expect(wrapper.text()).toContain('rm -rf /tmp/x')
    expect(wrapper.text()).toContain('最近动态')
    expect(wrapper.text()).toContain('web-01')

    wrapper.unmount()
  })

  it('趋势图提供 Token 指标切换', async () => {
    getAdminOverview.mockResolvedValue({
      code: 0,
      data: {
        totals: EMPTY_TOTALS,
        users: [],
        daily: [
          { date: '2026-10-12', sessions: 1, commands: 2, activeUsers: 1, tokens: 300 },
          { date: '2026-10-13', sessions: 3, commands: 4, activeUsers: 2, tokens: 500 },
        ],
        freeUsage: EMPTY_FREE_USAGE,
        riskAlerts: [],
      },
    })

    const wrapper = mountPage()
    await flushPromises()

    const buttons = wrapper.findAll('.seg button')
    expect(buttons.some((b) => b.text() === 'Token')).toBe(true)

    wrapper.unmount()
  })

  it('平台合计与单人额度分开：两人各 60 次不会显示成 120%', async () => {
    getAdminOverview.mockResolvedValue({
      code: 0,
      data: {
        totals: EMPTY_TOTALS,
        users: [],
        daily: [],
        freeUsage: {
          ...EMPTY_FREE_USAGE,
          todayRequests: 120,
          todayTokens: 1200,
          todayUsers: 2,
          dailyRequestLimit: 100,
          dailyTokenLimit: 10_000,
          maxUserRequests: 60,
          maxUserTokens: 600,
          maxUserUsagePct: 60,
        },
      },
    })

    const wrapper = mountPage()
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('最高个人请求额度')
    expect(text).toContain('60 / 100')
    expect(text).not.toContain('120 / 100')
    // 平台合计仍在「今日请求」数字里
    expect(wrapper.find('.free-usage-card').text()).toContain('120')
    const widths = wrapper.findAll('.quota-fill').map((el) => el.attributes('style') || '')
    expect(widths.every((w) => !w.includes('width: 100%'))).toBe(true)
    wrapper.unmount()
  })
})

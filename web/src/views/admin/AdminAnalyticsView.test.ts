import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'

const getAdminAnalytics = vi.fn()

vi.mock('@/api/admin', () => ({
  getAdminAnalytics: (days: 7 | 30) => getAdminAnalytics(days),
}))

import AdminAnalyticsView from '@/views/admin/AdminAnalyticsView.vue'

const DATA = {
  days: 7,
  usageTrend: [
    { date: '2026-10-13', requests: 2, tokens: 300 },
    { date: '2026-10-19', requests: 5, tokens: 1000 },
  ],
  userUsageTop: [
    { username: 'alice', nickname: 'Alice', requests: 5, tokens: 1000, avgDailyTokens: 142 },
  ],
  quota: {
    dailyRequests: 500,
    dailyTokens: 1000000,
    ratePerMinute: 20,
    todayRequests: 5,
    todayTokens: 1000,
  },
  funnel: { registered: 10, withHost: 8, withSession: 6, active7d: 4 },
  modelDistribution: [{ model: 'deepseek-chat', sessions: 3 }],
  sessionDepth: { sessionCount: 3, roundCount: 9, avgRounds: 3 },
}

function mountPage() {
  return mount(AdminAnalyticsView, {
    global: { directives: { loading: {} } },
  })
}

describe('运营分析', () => {
  beforeEach(() => {
    getAdminAnalytics.mockReset()
  })

  it('渲染额度、趋势、漏斗、模型和用户排行', async () => {
    getAdminAnalytics.mockResolvedValue({ code: 0, data: DATA })

    const wrapper = mountPage()
    await flushPromises()

    expect(getAdminAnalytics).toHaveBeenCalledWith(7)
    expect(wrapper.text()).toContain('免费模型额度')
    expect(wrapper.text()).toContain('用量趋势')
    expect(wrapper.find('svg.trend-svg').exists()).toBe(true)
    expect(wrapper.text()).toContain('用户使用分布')
    expect(wrapper.text()).toContain('添加主机')
    expect(wrapper.text()).toContain('deepseek-chat')
    expect(wrapper.text()).toContain('用户用量排行')
    expect(wrapper.text()).toContain('Alice')
    expect(wrapper.text()).toContain('平均轮次/会话')

    wrapper.unmount()
  })

  it('切换 30 天会重新请求', async () => {
    getAdminAnalytics.mockResolvedValue({ code: 0, data: { ...DATA, days: 30 } })

    const wrapper = mountPage()
    await flushPromises()

    const buttons = wrapper.findAll('.head-actions .seg button')
    const thirty = buttons.find((b) => b.text().includes('30'))
    expect(thirty).toBeTruthy()
    await thirty!.trigger('click')
    await flushPromises()

    expect(getAdminAnalytics).toHaveBeenLastCalledWith(30)

    wrapper.unmount()
  })

  it('非管理员访问时显示 403 提示', async () => {
    getAdminAnalytics.mockResolvedValue({ code: 403, message: '只有管理员可以查看运营分析' })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('只有管理员可以查看运营分析')

    wrapper.unmount()
  })
})

it('多账号合计超单人额度时仍按单人最高用量画进度',async()=>{
  getAdminAnalytics.mockResolvedValue({code:0,data:{...DATA,quota:{...DATA.quota,todayRequests:625,maxUserRequests:125}}})
  const wrapper=mountPage()
  await flushPromises()
  expect((wrapper.get('.quota-fill').element as HTMLElement).style.width).toBe('25%')
  wrapper.unmount()
})

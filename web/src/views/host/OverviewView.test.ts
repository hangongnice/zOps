import { describe, it, expect, vi, beforeEach } from 'vitest'
import { useEdition } from '@/composables/useEdition'
beforeEach(() => useEdition().setPlatformMode('enterprise'))
import { mount, flushPromises } from '@vue/test-utils'
import OverviewView from '@/views/host/OverviewView.vue'
import { takeResourceChat } from '@/utils/resourceChat'
const mocks = vi.hoisted(() => ({
  push: vi.fn(),
  details: vi.fn(),
  summary: vi.fn(),
  metrics: vi.fn(),
  hosts: vi.fn(),
  sessions: vi.fn(),
}))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }) }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ admin: false, owner: false }) }))
vi.mock('@/api/host', () => ({ listHosts: () => mocks.hosts() }))
vi.mock('@/api/agent', () => ({ listSessions: () => mocks.sessions() }))
vi.mock('@/api/inspection', () => ({ listLatestRuns: async () => ({ code: 0, data: [] }) }))
vi.mock('@/api/deploy', () => ({ getPendingGrantCount: async () => ({ code: 0, data: { count: 0 } }) }))
vi.mock('@/api/metric', () => ({ getHostMetrics: (...a: unknown[]) => mocks.metrics(...a) }))
vi.mock('@/api/monitor', () => ({ getMonitorSummary: (...a: unknown[]) => mocks.summary(...a) }))
vi.mock('@/api/hostinfo', () => ({ getHostStatusDetails: mocks.details, getProcesses: vi.fn(), killProcess: vi.fn(), humanMemory: (n: number) => String(n) }))
const OK_SUMMARY = {
  code: 0,
  data: {
    total: 1,
    online: 1,
    offline: 0,
    unknown: 0,
    openAlerts: 0,
    hosts: [{ hostId: 1, name: '主机甲', status: 'online', stale: false, openAlerts: 0, cpu: 10, mem: 20, disk: 30, load1: 0.1 }],
  },
}

function setupFns() {
  mocks.hosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: '主机甲' }] })
  mocks.sessions.mockResolvedValue({ code: 0, data: [] })
  mocks.summary.mockResolvedValue(OK_SUMMARY)
  mocks.metrics.mockImplementation(async (hostId: number) => ({ code: 0, data: { hostId, points: [] } }))
}

describe('总览首屏与管理入口', () => {
  it('返回总览后首个趋势请求使用同一账号上次选择的主机', async () => {
    setupFns()
    localStorage.setItem('aiops.username','overview-choice-test')
    mocks.hosts.mockResolvedValue({code:0,data:[{id:1,name:'甲'},{id:2,name:'乙'}]})
    let w = mount(OverviewView)
    try {
      await flushPromises()
      await w.get('select[aria-label="选择趋势主机"]').setValue('2')
      await flushPromises()
      w.unmount()
      mocks.metrics.mockClear()
      w = mount(OverviewView)
      await flushPromises()
      expect((w.get('select[aria-label="选择趋势主机"]').element as HTMLSelectElement).value).toBe('2')
      expect(mocks.metrics.mock.calls.map(c => c[0])).toEqual([2])
    } finally {
      w.unmount()
      localStorage.removeItem('aiops.username')
      localStorage.removeItem('aiops.host.overview.overview-choice-test')
    }
  })
  it('切换主机后迟到的旧曲线不能覆盖新数据，文件入口打开所选主机', async () => {
    setupFns()
    mocks.hosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: '甲' }, { id: 2, name: '乙' }] })
    let finish!: (r: unknown) => void
    mocks.metrics.mockImplementation((id: number) => id === 1 ? new Promise(r => { finish = r })
      : Promise.resolve({ code: 0, data: { hostId: id, points: [{ t: '2026-11-23T01:00:00Z', cpu: 61, mem: 42, disk: 30 }] } }))
    const wrapper = mount(OverviewView, { global: { stubs: { 'el-popover': { template: '<span><slot name="reference"/></span>' } } } })
    await flushPromises()
    await wrapper.get('select[aria-label="选择趋势主机"]').setValue('2')
    await flushPromises()
    finish({ code: 0, data: { points: [] } }); await flushPromises()
    expect(mocks.metrics).toHaveBeenCalledWith(2, 1, 180)
    expect(wrapper.get('.trend-legend').text()).toContain('61.0%')
    await wrapper.findAll('.chart-links button').find(b => b.text() === '文件管理')!.trigger('click')
    expect(mocks.push).toHaveBeenCalledWith({ name: 'host-exec', query: { id: '2' } })
    await wrapper.findAll('.chart-links button').find(b => b.text() === 'AI 诊断')!.trigger('click')
    const handoff = takeResourceChat(mocks.push.mock.lastCall?.[0].query.resource)
    expect(handoff).toMatchObject({ target: { hostId: 2 }, start: false })
    expect(handoff!.prompt).toContain('61.0%')
    expect(handoff!.prompt).toContain('最近 1 小时')
    wrapper.unmount()
  })
  it('会话读取失败仍显示监控，重试后从最近排查直达已有工作记录', async () => {
    setupFns()
    mocks.sessions.mockResolvedValue({ code: 503, message: '会话服务暂时不可用' })
    const wrapper = mount(OverviewView, { global: { stubs: {
      'el-popover': { template: '<span><slot name="reference"/></span>' },
    } } })
    await flushPromises()
    expect(wrapper.text()).toContain('会话服务暂时不可用')
    expect(wrapper.text()).toContain('主机监控')
    expect(wrapper.text()).not.toContain('暂无排查记录')
    expect(wrapper.text()).not.toContain('运维工具')
    mocks.sessions.mockResolvedValue({ code: 0, data: [{ id: 128, hostId: 1, title: '磁盘容量排查', roundCount: 3, updatedAt: new Date().toISOString() }] })
    await wrapper.get('.recent-panel [role="alert"] button').trigger('click')
    await flushPromises()
    expect(wrapper.get('.session-line').text()).toContain('磁盘容量排查')
    expect(wrapper.get('.session-line').text()).toContain('主机甲')
    await wrapper.get('.session-line').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith({ name: 'diagnose', query: { session: '128' } })
    wrapper.unmount()
  })

  it('没有已采样主机时不声称指标平稳', async () => {
    setupFns()
    mocks.summary.mockResolvedValue({ code: 0, data: { total: 0, online: 0, openAlerts: 0, hosts: [] } })
    const wrapper = mount(OverviewView, { global: { stubs: {
      'el-popover': { template: '<span><slot name="reference"/></span>' },
    } } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('各项指标平稳')
    expect(wrapper.text()).toContain('暂无可用监控数据')
    wrapper.unmount()
  })

  it('状态未知的主机不计入离线，并明确提示状态未确认', async () => {
    setupFns()
    mocks.summary.mockResolvedValue({ code: 0, data: {
      total: 1, online: 0, offline: 0, unknown: 1, openAlerts: 0,
      hosts: [{ hostId: 1, name: '主机甲', status: 'unknown', stale: true, openAlerts: 0, cpu: 10, mem: 20, disk: 30, load1: 0.1 }],
    } })
    const wrapper = mount(OverviewView, { global: { stubs: {
      'el-popover': { template: '<span><slot name="reference"/></span>' },
    } } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('1 台主机离线')
    expect(wrapper.text()).toContain('1 台主机状态未确认')
    wrapper.unmount()
  })

  it('只展示关键状态与趋势，主机管理由统计入口直达', async () => {
    setupFns()
    const wrapper = mount(OverviewView, { global: { stubs: {
      'el-popover': { template: '<span><slot name="reference"/></span>' },
    } } })
    await flushPromises()
    expect(wrapper.text()).toContain('监控')
    expect(wrapper.text()).not.toContain('主机状态')
    expect(wrapper.text()).not.toContain('我的团队')
    expect(wrapper.text()).not.toContain('安全态势')
    expect(mocks.details).not.toHaveBeenCalled()
    await wrapper.get('button[aria-label="查看主机"]').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith({ name: 'hosts' })
    wrapper.unmount()
  })

  it('刷新失败时保留旧数据，但不把"更新时间"刷新成刚刚', async () => {
    setupFns()
    const wrapper = mount(OverviewView, { global: { stubs: {
      'el-popover': { template: '<span><slot name="reference"/></span>' },
    } } })
    await flushPromises()

    expect(wrapper.text()).toContain('摘要更新于')

    // 之后的刷新全部失败
    mocks.summary.mockResolvedValue({ code: 500, message: '监控服务不可用' })
    mocks.metrics.mockResolvedValue({ code: 500, message: '曲线服务不可用' })
    const vm = wrapper.vm as unknown as { refreshLive: () => Promise<void> }
    await vm.refreshLive()
    await flushPromises()

    // 旧数据还在，并且明确标出这是上次成功的数据
    expect(wrapper.text()).toContain('1 台在线')
    expect(wrapper.text()).toContain('本次刷新失败')
    expect(wrapper.text()).not.toContain('刷新于')
    expect(wrapper.text()).toContain('本次刷新失败，显示的是')
    wrapper.unmount()
  })

  it('只有曲线失败时，摘要时间仍然更新，曲线单独标注过期', async () => {
    setupFns()
    const wrapper = mount(OverviewView, { global: { stubs: {
      'el-popover': { template: '<span><slot name="reference"/></span>' },
    } } })
    await flushPromises()

    mocks.summary.mockResolvedValue(OK_SUMMARY)
    mocks.metrics.mockResolvedValue({ code: 500, message: '曲线服务不可用' })
    const vm = wrapper.vm as unknown as { refreshLive: () => Promise<void> }
    await vm.refreshLive()
    await flushPromises()

    // 摘要成功，不应出现摘要级的失败文案
    expect(wrapper.text()).not.toContain('本次刷新失败，显示的是上次成功的数据')
    expect(wrapper.text()).toContain('监控')
    expect(wrapper.text()).toContain('本次刷新失败')
    wrapper.unmount()
  })

  it('团队版总览支持选择全部主机并聚合趋势，发起全部主机 AI 诊断', async () => {
    setupFns()
    mocks.hosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: 'Debian 12-1' }, { id: 2, name: 'Debian 12-2' }] })
    mocks.metrics.mockImplementation(async (id: number) => ({
      code: 0,
      data: {
        hostId: id,
        points: [{ t: '2026-11-24T20:00:00Z', cpu: id === 1 ? 20 : 40, mem: id === 1 ? 30 : 50, disk: 25 }],
      },
    }))
    const wrapper = mount(OverviewView, { global: { stubs: {
      'el-popover': { template: '<span><slot name="reference"/></span>' },
    } } })
    await flushPromises()

    const select = wrapper.get('select[aria-label="选择趋势主机"]')
    expect(select.text()).toContain('全部主机（2 台）')
    await select.setValue('all')
    await flushPromises()

    expect(wrapper.get('.trend-legend').text()).toContain('30.0%')
    expect(wrapper.get('.trend-legend').text()).toContain('40.0%')

    await wrapper.findAll('.chart-links button').find(b => b.text() === '全部主机 AI 诊断')!.trigger('click')
    const handoff = takeResourceChat(mocks.push.mock.lastCall?.[0].query.resource)
    expect(handoff).toMatchObject({ target: { allHosts: true }, start: false })
    expect(handoff!.prompt).toContain('全部主机')
    expect(handoff!.prompt).toContain('Debian 12-1')
    expect(handoff!.prompt).toContain('Debian 12-2')
    wrapper.unmount()
  })

  it('按有效主机等权聚合，图例和诊断提示使用每项指标的实际覆盖数', async () => {
    setupFns()
    mocks.hosts.mockResolvedValue({ code: 0, data: [1, 2, 3].map(id => ({ id, name: '主机' + id })) })
    mocks.metrics.mockImplementation(async (id: number) => id === 3 ? { code: 503 } : { code: 0, data: {
      hostId: id, points: (id === 1 ? [0, 10, 20, 30, 40, 50] : [0]).map(sec => ({
        t: '2026-11-24T20:00:' + String(sec).padStart(2, '0') + 'Z', cpu: id === 1 ? 100 : 0,
        mem: id === 1 ? 40 : null, disk: null,
      })),
    } })
    const wrapper = mount(OverviewView)
    await flushPromises()
    await wrapper.get('select[aria-label="选择趋势主机"]').setValue('all')
    await flushPromises()
    const legend = wrapper.get('.trend-legend').text()
    expect(legend).toMatch(/CPU\s*50.0%\s*2\/3 台/)
    expect(legend).toMatch(/内存\s*40.0%\s*1\/3 台/)
    await wrapper.findAll('button').find(b => b.text() === '全部主机 AI 诊断')!.trigger('click')
    expect(takeResourceChat(mocks.push.mock.lastCall?.[0].query.resource)!.prompt).toContain('CPU 50.0%（2/3 台）')
    mocks.metrics.mockImplementation(async (hostId: number) => ({ code: 0, data: { hostId,
      points: [{ t: '2026-11-24T20:00:00Z', cpu: null, mem: null, disk: null }] } }))
    await (wrapper.vm as unknown as { refreshLive: () => Promise<void> }).refreshLive()
    expect(wrapper.text()).toContain('最近 1 小时内暂无采样数据')
    expect(wrapper.find('.trend-legend').exists()).toBe(false)
    await wrapper.findAll('button').find(b => b.text() === '全部主机 AI 诊断')!.trigger('click')
    expect(takeResourceChat(mocks.push.mock.lastCall?.[0].query.resource)!.prompt).toContain('没有可确认的集群趋势采样')
    wrapper.unmount()
  })
})

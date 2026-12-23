import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { reactive } from 'vue'

const mocks = vi.hoisted(() => ({
  route: null as null | { params: { id: string } },
  getHost: vi.fn(),
  probeHost: vi.fn(),
  getHostMetrics: vi.fn(),
  collectHostMetrics: vi.fn(),
  hostAlerts: vi.fn(),
  ackAlert: vi.fn(),
  resolveAlert: vi.fn(),
  getMyTeams: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
}))

vi.mock('vue-router', () => ({ useRoute: () => mocks.route }))
vi.mock('@/api/host', () => ({ getHost: mocks.getHost, probeHost: mocks.probeHost }))
vi.mock('@/api/team', () => ({ getMyTeams: mocks.getMyTeams }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ username: 'u' }) }))
vi.mock('@/api/metric', () => ({
  getHostMetrics: mocks.getHostMetrics,
  collectHostMetrics: mocks.collectHostMetrics,
}))
vi.mock('@/api/alert', () => ({
  hostAlerts: mocks.hostAlerts,
  ackAlert: mocks.ackAlert,
  resolveAlert: mocks.resolveAlert,
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { success: mocks.success, error: mocks.error, warning: mocks.warning },
}))

import HostDetailView from '@/views/host/HostDetailView.vue'

const HOST = (id: number, name: string) => ({
  id,
  name,
  host: `10.0.0.${id}`,
  port: 22,
  username: 'ops',
  hostKeyFp: 'fixture',
  osDesc: null,
  env: null,
  room: null,
  owner: null,
  tags: null,
  specCpu: null,
  specMemMb: null,
  specDiskGb: null,
  expireAt: null,
  status: 'online',
  lastCheckAt: null,
  lastCheckError: null,
  createdBy: 'u',
})

const METRICS = (id: number, cpu: number) => ({
  hostId: id,
  hostName: `host-${id}`,
  window: { hours: 6, points: 1 },
  points: [
    {
      t: '2026-11-09T10:00:00',
      cpu,
      mem: 50,
      disk: 40,
      load1: 0.5,
      rxRate: 1024,
      txRate: 2048,
    },
  ],
})

const stubs = {
  RouterLink: { template: '<a><slot /></a>' },
  ElTag: { template: '<span><slot /></span>' },
  ElTable: {
    props: ['data'],
    provide(this: { data: unknown[] }): Record<string, unknown> {
      return { tableData: this.data }
    },
    template: '<div><slot /></div>',
  },
  ElTableColumn: {
    inject: ['tableData'],
    template:
      '<div><template v-for="(row, i) in tableData" :key="i">' +
      '<slot :row="row" /></template></div>',
  },
  ElButton: {
    emits: ['click'],
    template: '<button type="button" @click="$emit(\'click\')"><slot /></button>',
  },
}

function mountPage() {
  return mount(HostDetailView, {
    global: { stubs, directives: { loading: {} } },
  })
}

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((r) => {
    resolve = r
  })
  return { promise, resolve }
}

beforeEach(() => {
  vi.clearAllMocks()
  mocks.route = reactive({ params: { id: '1' } })
  mocks.getMyTeams.mockResolvedValue({ code: 0, data: [] })
  mocks.getHost.mockImplementation(async (id: number) => ({ code: 0, data: HOST(id, `主机${id}`) }))
  mocks.getHostMetrics.mockImplementation(async (id: number) => ({
    code: 0,
    data: METRICS(id, 10 * id),
  }))
  mocks.hostAlerts.mockResolvedValue({ code: 0, data: [] })
  mocks.collectHostMetrics.mockResolvedValue({ code: 0, data: null })
})

describe('主机详情 · 目标切换与错误态', () => {
  it('团队只读成员能看已有指标，但详情页不提供主动采集或探测', async () => {
    mocks.getHost.mockResolvedValue({ code: 0, data: { ...HOST(1, '只读目标'), teamId: 1 } })
    mocks.getMyTeams.mockResolvedValue({ code: 0, data: [{ id: 1, myRole: 'READONLY' }] })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain('只读目标')
    expect(mocks.getHostMetrics).toHaveBeenCalledWith(1, 6, 480)
    expect(wrapper.findAll('button').some(button => button.text().includes('立即采集'))).toBe(false)
    expect(wrapper.findAll('button').some(button => button.text().includes('探测可达性'))).toBe(false)
    expect(mocks.collectHostMetrics).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('route.params.id 变化时重新加载，而不是只加载 onMounted 那一次', async () => {
    const wrapper = mountPage()
    await flushPromises()
    expect(mocks.getHost).toHaveBeenCalledWith(1)

    mocks.route!.params.id = '2'
    await flushPromises()

    expect(mocks.getHost).toHaveBeenCalledWith(2)
    expect(wrapper.text()).toContain('主机2')
    wrapper.unmount()
  })

  it('快速切换主机时旧指标响应不能覆盖新主机', async () => {
    const slow = deferred<{ code: number; data: ReturnType<typeof METRICS> }>()
    mocks.getHostMetrics.mockImplementation((id: number) => {
      if (id === 1) return slow.promise
      return Promise.resolve({ code: 0, data: METRICS(2, 99) })
    })

    const wrapper = mountPage()
    await flushPromises()

    mocks.route!.params.id = '2'
    await flushPromises()
    expect(wrapper.text()).toContain('最新 CPU 99.0%')

    // 旧请求晚到：必须被版本号丢弃。
    slow.resolve({ code: 0, data: METRICS(1, 11) })
    await flushPromises()
    expect(wrapper.text()).toContain('最新 CPU 99.0%')
    expect(wrapper.text()).not.toContain('最新 CPU 11.0%')
    wrapper.unmount()
  })

  it('采集返回 code=0 但 data=null 时不提示“已采集”', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const collect = wrapper.findAll('button').find((b) => b.text().includes('立即采集'))!
    await collect.trigger('click')
    await flushPromises()

    expect(mocks.success).not.toHaveBeenCalled()
    expect(mocks.warning).toHaveBeenCalledWith('本次未采集到数据，主机可能离线或 SSH 不可达')
    wrapper.unmount()
  })

  it('指标返回 500 时显示错误和重试，而不是空曲线', async () => {
    mocks.getHostMetrics.mockResolvedValue({ code: 500, message: '指标读取失败' })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('指标读取失败')
    expect(wrapper.findAll('button').some((b) => b.text() === '重试')).toBe(true)
    expect(wrapper.text()).not.toContain('还没有采样数据')
    wrapper.unmount()
  })

  it('SVG 有 title/desc/role，数据表只在展开后渲染', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const svg = wrapper.get('svg[role="img"]')
    expect(svg.attributes('aria-labelledby')).toContain('usage-title')
    expect(wrapper.get('#usage-title').text()).toContain('资源使用率')
    expect(wrapper.get('#usage-desc').text()).toContain('最新 CPU')
    expect(wrapper.get('path').attributes('vector-effect')).toBe('non-scaling-stroke')

    const details = wrapper.get('details.chart-data')
    expect(details.find('table').exists()).toBe(false)

    ;(details.element as HTMLDetailsElement).open = true
    await details.trigger('toggle')
    await flushPromises()
    expect(details.find('table').exists()).toBe(true)
    wrapper.unmount()
  })
})

it('资产档案显示主机身份和状态，并提供返回主机管理的路径', async () => {
  const wrapper = mountPage()
  await flushPromises()
  const head = wrapper.get('.host-archive-heading.resource-heading')
  expect(head.get('h1').text()).toBe('主机1')
  expect(head.get('.resource-meta').text()).toContain(HOST(1, '主机1').host)
  expect(wrapper.find('.host-archive-nav [aria-label="返回主机管理"]').exists()).toBe(true)
  expect(wrapper.get('.host-archive-nav [aria-current="page"]').text()).toBe('资产档案与历史数据')
  wrapper.unmount()
})

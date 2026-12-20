import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'

const api = vi.hoisted(() => ({
  listHosts: vi.fn(),
  listAudits: vi.fn(),
  queryLoginLogs: vi.fn(),
  getHostLogsParsed: vi.fn(),
  listWebsites: vi.fn(),
  getWebsiteLogs: vi.fn(),
}))

vi.mock('@/api/loginlog', () => ({ queryLoginLogs: api.queryLoginLogs }))
vi.mock('@/api/audit', () => ({ listAudits: api.listAudits, auditDetail: vi.fn() }))
vi.mock('@/api/host', () => ({ listHosts: api.listHosts }))
vi.mock('@/api/hostlog', () => ({ getHostLogsParsed: api.getHostLogsParsed }))
vi.mock('@/api/website', () => ({
  listWebsites: api.listWebsites,
  getWebsiteLogs: api.getWebsiteLogs,
}))

import AuditLoginPanel from './AuditLoginPanel.vue'
import AuditTaskPanel from './AuditTaskPanel.vue'
import AuditAccessPanel from './AuditAccessPanel.vue'
import AuditHostPanel from './AuditHostPanel.vue'
import AuditWebsitePanel from './AuditWebsitePanel.vue'

const HOSTS = [
  { id: 1, name: '主机甲' },
  { id: 2, name: '主机乙' },
]

function line(message: string, raw = message) {
  return { time: '2026-11-14T10:00:00', priority: 'info', priorityLabel: '信息', priorityTone: 'info', service: 'sshd', message, raw }
}

const stubs = {
  PanelCard: { props: ['title', 'hint'], template: '<section class="card"><h2>{{ title }}</h2><slot /><slot name="actions" /></section>' },
  PanelState: {
    props: ['kind', 'title', 'message', 'sub'],
    emits: ['retry'],
    template:
      '<div class="state" :class="kind" role="status"><span>{{ title }} {{ message }} {{ sub }}</span>' +
      '<button @click="$emit(\'retry\')">重试</button></div>',
  },
  PanelPager: { template: '<div class="pager" />' },
  PanelSearch: {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />',
  },
  ElSelect: {
    props: ['modelValue'],
    emits: ['update:modelValue', 'change'],
    template:
      '<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.value); $emit(\'change\', $event.target.value)"><slot /></select>',
  },
  ElOption: { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
  ElDialog: { props: ['modelValue'], template: '<section v-if="modelValue"><slot /></section>' },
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
}

function deferred<T>() {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => {
    resolve = r
  })
  return { promise, resolve }
}

const AUTH_LINES = [
  // 按 tail 的顺序：旧 → 新
  line('Accepted password for alice from 10.0.0.1 port 5000 ssh2'),
  line('Failed password for bob from 10.0.0.2 port 5001 ssh2'),
  line('session closed for user alice'),
  line('pam_unix(sshd:session): some unknown record'),
  line('Accepted publickey for carol from 10.0.0.3 port 5002 ssh2'),
]

it('任务日志异步加载后按浏览器布局展示记录，避免观察回调再次计算列宽', async () => {
  api.listHosts.mockResolvedValueOnce({ code: 0, data: HOSTS })
  api.listAudits.mockResolvedValueOnce({
    code: 0,
    data: { total: 1, items: [{ id: 11, hostId: 1, command: '巡检记录', allowed: true, exitCode: 0 }] },
  })
  const wrapper = mount(AuditTaskPanel, { global: { stubs } })
  await flushPromises()
  const table = wrapper.get('.table')
  expect(table.attributes('fit')).toBe('false')
  expect(table.classes()).toContain('table-fill')
  expect(table.text()).toContain('巡检记录')
  expect(table.text()).toContain('主机甲')
  wrapper.unmount()
})

it.each([
  ['平台登录', AuditAccessPanel],
  ['SSH 登录', AuditLoginPanel],
  ['主机日志', AuditHostPanel],
] as const)('%s 在首次载入有数据的窄屏表格时使用稳定列宽', async (_, panel) => {
  if (panel === AuditAccessPanel) {
    const row = { username: 'tester', success: false, reason: '验证码过期', userAgent: 'Test Browser '.repeat(10) }
    api.queryLoginLogs.mockResolvedValueOnce({ code: 0, data: { items: [row], total: 1 } })
  } else {
    api.listHosts.mockResolvedValueOnce({ code: 0, data: HOSTS })
    api.getHostLogsParsed.mockResolvedValueOnce({ code: 0, data: { items: AUTH_LINES, services: [] } })
  }
  const wrapper = mount(panel, { global: { stubs } })
  await flushPromises()
  const table = wrapper.get('.table')
  expect(table.attributes('fit')).toBe('false')
  expect(table.classes()).toContain('table-fill')
  expect(table.findAll('.cell').length).toBeGreaterThan(0)
  wrapper.unmount()
})

describe('登录日志面板 · 三态与顺序', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    api.listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    api.getHostLogsParsed.mockResolvedValue({ code: 0, data: { items: AUTH_LINES, services: [] } })
  })
  afterEach(() => vi.clearAllMocks())

  async function page() {
    const wrapper = mount(AuditLoginPanel, { global: { stubs } })
    await flushPromises()
    return wrapper
  }

  it('会话关闭与未知记录归「其他」，不被算成失败', async () => {
    const wrapper = await page()

    const cells = wrapper.findAll('.cell').map((c) => c.text())
    // 5 条：成功 ×2、失败 ×1、其他 ×2
    expect(cells.filter((t) => t.includes('失败'))).toHaveLength(1)
    expect(cells.filter((t) => t.includes('其他'))).toHaveLength(2)

    await wrapper.findAll('select')[1].setValue('failed')
    await flushPromises()
    const failedRows = wrapper.findAll('.cell').map((c) => c.text())
    expect(failedRows.join('\n')).toContain('10.0.0.2')
    expect(failedRows.join('\n')).not.toContain('session closed')

    await wrapper.findAll('select')[1].setValue('other')
    await flushPromises()
    expect(wrapper.findAll('.cell').map((c) => c.text()).join('\n')).toContain('其他')
    wrapper.unmount()
  })

  it('最新一条排在最前（按读取源顺序倒转，不靠解析日期）', async () => {
    const wrapper = await page()
    const firstRow = wrapper.findAll('.cell')[0]!.text()
    // 源顺序最后一条是 carol 的公钥登录，倒转后应在最上面
    expect(firstRow).toContain('10.0.0.3')
    wrapper.unmount()
  })

  it('切换主机会把分页与筛选归零', async () => {
    const wrapper = await page()
    await wrapper.findAll('select')[1].setValue('failed')
    await flushPromises()

    const vm = wrapper.vm as unknown as { page: number }
    vm.page = 3
    await wrapper.findAll('select')[0].setValue('2')
    await flushPromises()

    expect(vm.page).toBe(0)
    expect((wrapper.findAll('select')[1]!.element as HTMLSelectElement).value).toBe('all')
    wrapper.unmount()
  })

  it('旧主机的迟到响应不能覆盖新主机的日志', async () => {
    const slow = deferred<unknown>()
    api.getHostLogsParsed.mockImplementation((id: number) =>
      id === 1
        ? slow.promise
        : Promise.resolve({ code: 0, data: { items: [line('Accepted password for zed from 10.9.9.9 port 1 ssh2')], services: [] } }),
    )

    const wrapper = await page()
    await wrapper.findAll('select')[0].setValue('2')
    await flushPromises()
    expect(wrapper.text()).toContain('10.9.9.9')

    slow.resolve({ code: 0, data: { items: [line('Accepted password for old from 10.1.1.1 port 1 ssh2')], services: [] } })
    await flushPromises()

    expect(wrapper.text()).not.toContain('10.1.1.1')
    expect(wrapper.text()).toContain('10.9.9.9')
    wrapper.unmount()
  })
})

describe('主机日志面板 · 主机列表失败可独立重试', () => {
  beforeEach(() => vi.clearAllMocks())
  afterEach(() => vi.clearAllMocks())

  it('主机列表失败时重试会重新拉主机列表，而不是去读日志', async () => {
    api.listHosts.mockResolvedValue({ code: 500, message: '主机服务不可用' })

    const wrapper = mount(AuditHostPanel, { global: { stubs, directives: { loading: {} } } })
    await flushPromises()

    expect(wrapper.text()).toContain('主机服务不可用')

    api.listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    api.getHostLogsParsed.mockResolvedValue({ code: 0, data: { items: [line('hello')], services: [] } })

    const retry = wrapper.findAll('button').find((b) => b.text() === '重试')!
    await retry.trigger('click')
    await flushPromises()

    expect(api.listHosts).toHaveBeenCalledTimes(2)
    expect(api.getHostLogsParsed).toHaveBeenCalledWith(1, expect.objectContaining({ type: 'syslog' }))
    expect(wrapper.text()).not.toContain('主机服务不可用')
    wrapper.unmount()
  })

  it('旧主机日志响应不能写进新主机的表格', async () => {
    api.listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    const slow = deferred<unknown>()
    api.getHostLogsParsed.mockImplementation((id: number) =>
      id === 1
        ? slow.promise
        : Promise.resolve({ code: 0, data: { items: [line('host-b-log')], services: [] } }),
    )

    const wrapper = mount(AuditHostPanel, { global: { stubs, directives: { loading: {} } } })
    await flushPromises()

    await wrapper.get('select').setValue('2')
    await flushPromises()
    expect(wrapper.text()).toContain('host-b-log')

    slow.resolve({ code: 0, data: { items: [line('host-a-stale')], services: [] } })
    await flushPromises()

    expect(wrapper.text()).not.toContain('host-a-stale')
    wrapper.unmount()
  })
})

describe('网站日志面板 · 站点与日志请求隔离', () => {
  beforeEach(() => vi.clearAllMocks())
  afterEach(() => vi.clearAllMocks())

  it('旧主机站点列表迟到不会清空新主机已经选中的站点', async () => {
    const slow = deferred<unknown>()
    api.listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    api.listWebsites.mockImplementation((id: number) => Number(id) === 1 ? slow.promise : Promise.resolve({
      code: 0, data: { sites: [{ name: 'site-b' }] },
    }))
    api.getWebsiteLogs.mockResolvedValue({ code: 0, data: { access: ['site-b-log'], error: [] } })
    const wrapper = mount(AuditWebsitePanel, { global: { stubs } })
    await flushPromises()
    try {
      await wrapper.findAll('select')[0]!.setValue('2')
      await flushPromises()
      expect(wrapper.text()).toContain('site-b-log')
      slow.resolve({ code: 0, data: { sites: [{ name: 'site-a' }] } })
      await flushPromises()
      expect((wrapper.findAll('select')[1]!.element as HTMLSelectElement).value).toBe('site-b')
      expect(wrapper.text()).toContain('site-b-log')
    } finally {
      slow.resolve({ code: 0, data: { sites: [] } })
      wrapper.unmount()
    }
  })

  it('主机列表失败显示实际原因并能重试恢复', async () => {
    api.listHosts.mockRejectedValueOnce(new Error('主机列表连接失败')).mockResolvedValue({ code: 0, data: HOSTS })
    api.listWebsites.mockResolvedValue({ code: 0, data: { sites: [{ name: 'site-a' }] } })
    api.getWebsiteLogs.mockResolvedValue({ code: 0, data: { access: ['recovered-log'], error: [] } })
    const wrapper = mount(AuditWebsitePanel, { global: { stubs } })
    await flushPromises()
    try {
      expect(wrapper.text()).toContain('主机列表连接失败')
      expect(wrapper.text()).not.toContain('还没有可管理的主机')
      await wrapper.findAll('button').find((b) => b.text() === '重试')!.trigger('click')
      await flushPromises()
      expect(api.listHosts).toHaveBeenCalledTimes(2)
      expect(wrapper.text()).toContain('recovered-log')
    } finally {
      wrapper.unmount()
    }
  })

  it('切换主机后站点列表与日志都来自新主机', async () => {
    api.listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    api.listWebsites.mockImplementation((id: number) =>
      Promise.resolve({ code: 0, data: { sites: [{ name: id === 1 ? 'site-a' : 'site-b' }] } }),
    )
    api.getWebsiteLogs.mockImplementation((_id: number, site: string) =>
      Promise.resolve({ code: 0, data: { access: [site + '-access'], error: [] } }),
    )

    const wrapper = mount(AuditWebsitePanel, { global: { stubs, directives: { loading: {} } } })
    await flushPromises()
    expect(wrapper.text()).toContain('site-a-access')

    await wrapper.get('select').setValue('2')
    await flushPromises()

    expect(wrapper.text()).toContain('site-b-access')
    expect(wrapper.text()).not.toContain('site-a-access')
    wrapper.unmount()
  })

  it('站点列表读取失败显示具体原因，重试走站点列表而不是日志', async () => {
    api.listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    api.listWebsites.mockResolvedValue({ code: 500, message: '站点服务不可用' })

    const wrapper = mount(AuditWebsitePanel, { global: { stubs, directives: { loading: {} } } })
    await flushPromises()
    expect(wrapper.text()).toContain('站点服务不可用')

    api.listWebsites.mockResolvedValue({ code: 0, data: { sites: [{ name: 'site-a' }] } })
    api.getWebsiteLogs.mockResolvedValue({ code: 0, data: { access: ['line'], error: [] } })

    const retry = wrapper.findAll('button').find((b) => b.text() === '重试')!
    await retry.trigger('click')
    await flushPromises()

    expect(api.listWebsites).toHaveBeenCalledTimes(2)
    expect(wrapper.text()).toContain('line')
    wrapper.unmount()
  })
})

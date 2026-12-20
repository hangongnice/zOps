import { describe, it, expect, vi, beforeEach } from 'vitest'
import { defineComponent, h, KeepAlive, ref } from 'vue'
import { mount, flushPromises } from '@vue/test-utils'
import HostStatusPopover from './HostStatusPopover.vue'
import componentSource from './HostStatusPopover.vue?raw'
import { ElPopover } from 'element-plus'
const api = vi.hoisted(() => ({ details: vi.fn(), processes: vi.fn(), kill: vi.fn(), confirm: vi.fn(), closeConfirm: vi.fn() }))
vi.mock('@/api/hostinfo', () => ({ getHostStatusDetails: api.details, getProcesses: api.processes,
  killProcess: api.kill, humanMemory: (kb: number) => `${kb} KB` }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { success: vi.fn(), error: vi.fn() }, ElMessageBox: { confirm: api.confirm, close: api.closeConfirm } }))
const Popover = defineComponent({ emits: ['show', 'update:visible'], setup(_, { emit, slots }) {
  return () => h('div', [h('button', { class: 'open-popover', onClick: () => { emit('update:visible', true); emit('show') } }, '打开'), slots.reference?.(), slots.default?.()])
} })
const fixture = { cpu: { model: 'Example CPU', physicalCores: 2, logicalCores: 4, frequencyMHz: 2400,
  usage: [10, 20, 30, 40], load1: 1, load5: 2, load15: 3 }, memory: { total: 10000, used: 6000, free: 1000,
  available: 4000, shared: 100, cached: 2000, swapTotal: 0, swapUsed: 0 }, disk: { device: '/dev/vda1', mount: '/', type: 'ext4',
  total: 1000, used: 300, free: 700, available: 600, inodesTotal: 100, inodesUsed: 20, inodesFree: 80 } }
const hosts = [{ hostId: 1, name: '甲' }, { hostId: 2, name: '乙' }]
const render = (kind: 'load' | 'cpu' | 'mem' | 'disk') => mount(HostStatusPopover, { props: { kind, hosts }, global: { stubs: { 'el-popover': Popover } } })
beforeEach(() => {
  vi.clearAllMocks()
  api.details.mockResolvedValue({ code: 0, data: fixture })
  api.processes.mockResolvedValue({ code: 0, data: { items: [] } })
  api.confirm.mockRejectedValue('cancel')
})
describe('主机状态详情', () => {
  it('按需读取负载，完整显示1/5/15分钟窗口且重复打开不重采样', async () => {
    const wrapper = render('load')
    try {
      expect(api.details).not.toHaveBeenCalled()
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      for (const text of ['最近 1 分钟平均负载', '最近 5 分钟平均负载', '最近 15 分钟平均负载', '1.00', '2.00', '3.00']) expect(wrapper.text()).toContain(text)
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      expect(api.details).toHaveBeenCalledTimes(1)
    } finally { wrapper.unmount() }
  })
  it('内存无Swap如实显示，缺失Swap数据不误写未配置，Top5按内存请求', async () => {
    const wrapper = render('mem')
    try {
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      expect(wrapper.text()).toContain('未配置 Swap')
      await wrapper.get('.process-top-trigger').trigger('click'); await flushPromises()
      expect(api.processes).toHaveBeenCalledWith(1, 'mem')
      await wrapper.setProps({ snapshot: { ...fixture, memory: { ...fixture.memory, swapTotal: undefined as unknown as number } } })
      expect(wrapper.text()).toContain('Swap 数据未知')
      expect(wrapper.text()).not.toContain('未配置 Swap')
    } finally { wrapper.unmount() }
  })
  it('CPU显示真实核心频率和占用，磁盘使用df可用空间口径', async () => {
    const cpu = render('cpu'), disk = render('disk')
    try {
      await cpu.get('.status-trigger').trigger('click'); await flushPromises()
      for (const text of ['Example CPU', '物理核心', '逻辑核心', '2400.00 MHz', 'CPU-0: 10.0%', 'CPU 占用率', '25.0%']) expect(cpu.text()).toContain(text)
      await disk.get('.status-trigger').trigger('click'); await flushPromises()
      expect(disk.text()).toContain('/dev/vda1')
      expect(disk.text()).toContain('33.3%')
      expect(disk.text()).toContain('可用'); expect(disk.text()).toContain('空闲')
    } finally { cpu.unmount(); disk.unmount() }
  })
  it('首次状态读取失败可重试，失败时不显示伪造零值', async () => {
    api.details.mockResolvedValueOnce({ code: 502, message: '主机连接超时' })
    const wrapper = render('disk')
    try {
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      expect(wrapper.get('[role="alert"]').text()).toContain('主机连接超时')
      expect(wrapper.text()).not.toContain('/dev/vda1')
      expect(wrapper.text()).not.toContain('0.0%')
      await wrapper.get('[role="alert"] button').trigger('click'); await flushPromises()
      expect(api.details).toHaveBeenCalledTimes(2)
      expect(wrapper.text()).toContain('/dev/vda1')
    } finally { wrapper.unmount() }
  })
  it('切主机后迟到的状态响应不能覆盖当前主机', async () => {
    let resolve!: (value: unknown) => void
    api.details.mockImplementationOnce(() => new Promise(r => { resolve = r }))
    const wrapper = render('cpu')
    try {
      await wrapper.get('.status-trigger').trigger('click')
      await wrapper.get('select').setValue('2'); await flushPromises()
      resolve({ code: 0, data: { ...fixture, cpu: { ...fixture.cpu, model: '迟到的旧主机' } } }); await flushPromises()
      expect(wrapper.text()).not.toContain('迟到的旧主机')
      expect(wrapper.text()).toContain('Example CPU')
      expect(api.details).toHaveBeenLastCalledWith(2)
    } finally { wrapper.unmount() }
  })
  it('四种浮层复用snapshot不重复SSH，空采样不制造零值', async () => {
    for (const kind of ['load', 'cpu', 'mem', 'disk'] as const) {
      const wrapper = mount(HostStatusPopover, { props: { kind, hosts: [hosts[0]!], snapshot: fixture }, global: { stubs: { 'el-popover': Popover } } })
      try {
        await wrapper.get('.status-trigger').trigger('focus'); await flushPromises()
        expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('true')
        expect(wrapper.text()).not.toContain('暂无主机状态采样')
      } finally { wrapper.unmount() }
    }
    expect(api.details).not.toHaveBeenCalled()
    const empty = mount(HostStatusPopover, { props: { kind: 'mem', hosts, snapshot: null }, global: { stubs: { 'el-popover': Popover } } })
    try {
      await empty.get('.status-trigger').trigger('click'); await flushPromises()
      expect(empty.text()).toContain('暂无主机状态采样')
      expect(empty.text()).not.toContain('未配置 Swap')
      expect(api.details).not.toHaveBeenCalled()
    } finally { empty.unmount() }
  })
  it('弹层由内容超出高度决定纵向滚动，不强制始终显示滚动条', () => {
    const rule = componentSource.match(/\.host-status-popper\.el-popover\s*\{([^}]+)\}/)?.[1] ?? ''
    expect(rule).toMatch(/max-height\s*:\s*min\(680px,\s*calc\(100dvh - 24px\)\)/)
    expect(rule).toMatch(/box-sizing\s*:\s*border-box/)
    expect(rule).toMatch(/overflow-y\s*:\s*auto/)
    expect(rule).not.toMatch(/overflow-y\s*:\s*(scroll|hidden)/)
  })
  it('关闭或Esc后的自动焦点还原不重开，关闭动画结束后Tab及点击仍能打开', async () => {
    vi.useFakeTimers()
    const wrapper = render('cpu')
    try {
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      await wrapper.get('[aria-label="关闭状态详情"]').trigger('click')
      await wrapper.get('.status-trigger').trigger('focus')
      await wrapper.get('.status-trigger').trigger('mouseenter')
      await vi.advanceTimersByTimeAsync(100)
      expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('false')
      wrapper.findComponent(Popover).vm.$emit('after-leave')
      await wrapper.get('.status-trigger').trigger('focus')
      expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('false')
      await vi.advanceTimersByTimeAsync(0)
      await wrapper.get('.status-trigger').trigger('focus'); await flushPromises()
      expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('true')
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); await flushPromises()
      await wrapper.get('.status-trigger').trigger('focus')
      expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('false')
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('true')
    } finally { wrapper.unmount(); vi.useRealTimers() }
  })
  it('等待超过十秒点击Top5只采样一次，独立状态展开收起且保持预览', async () => {
    vi.useFakeTimers()
    const wrapper = render('cpu')
    try {
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      await vi.advanceTimersByTimeAsync(10300)
      await wrapper.get('.process-top-trigger').trigger('pointerdown')
      await wrapper.get('.process-top-trigger').trigger('focusin')
      await wrapper.get('.process-top-trigger').trigger('click'); await flushPromises()
      expect(api.details).toHaveBeenCalledTimes(1)
      expect(api.processes).toHaveBeenCalledTimes(1)
      expect(wrapper.get('.process-top-trigger').attributes('aria-expanded')).toBe('true')
      await wrapper.get('.host-status-content').trigger('mouseleave'); await vi.advanceTimersByTimeAsync(1000)
      expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('true')
      await wrapper.get('.process-top-trigger').trigger('click')
      expect(wrapper.find('.host-process-content').exists()).toBe(false)
    } finally { wrapper.unmount(); vi.useRealTimers() }
  })
  it('只在展开时每5秒刷新，慢请求不重叠，失败保留列表且可重试', async () => {
    vi.useFakeTimers()
    const wrapper = render('mem')
    try {
      api.processes.mockResolvedValue({ code: 0, data: { items: [{ pid: 10, command: 'java', cpuPct: 3, memPct: 7, rssKb: 1 }] } })
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      await vi.advanceTimersByTimeAsync(5000)
      expect(api.processes).not.toHaveBeenCalled()
      await wrapper.get('.process-top-trigger').trigger('click'); await flushPromises()
      const table = wrapper.get('table').element
      let resolve!: (v: unknown) => void
      api.processes.mockImplementationOnce(() => new Promise(r => { resolve = r }))
      await vi.advanceTimersByTimeAsync(15000)
      expect(api.processes).toHaveBeenCalledTimes(2)
      expect(wrapper.get('table').element).toBe(table)
      expect(wrapper.get('table').text()).toContain('java')
      resolve({ code: 1, message: '刷新失败' }); await flushPromises()
      expect(wrapper.get('table').text()).toContain('java')
      expect(wrapper.get('[role="alert"]').text()).toContain('刷新失败')
      await wrapper.get('[role="alert"] button').trigger('click'); await flushPromises()
      expect(api.processes).toHaveBeenCalledTimes(3)
      await wrapper.get('.process-top-trigger').trigger('click'); await vi.advanceTimersByTimeAsync(10000)
      expect(api.processes).toHaveBeenCalledTimes(3)
    } finally { wrapper.unmount(); vi.useRealTimers() }
  })
  it('同id刷新保留展开与表格，切主机清空并忽略迟到进程', async () => {
    const wrapper = render('cpu')
    await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
    await wrapper.get('.process-top-trigger').trigger('click'); await flushPromises()
    const table = wrapper.get('table').element
    await wrapper.setProps({ hosts: [...hosts], snapshot: null, snapshotLoading: true })
    expect(wrapper.get('table').element).toBe(table)
    let resolve!: (v: unknown) => void
    api.processes.mockImplementationOnce(() => new Promise(r => { resolve = r }))
    await wrapper.get('.process-refresh').trigger('click')
    await wrapper.get('select').setValue('2'); await flushPromises()
    resolve({ code: 0, data: { items: [{ pid: 10, command: '旧主机进程', cpuPct: 3, memPct: 7 }] } }); await flushPromises()
    expect(wrapper.find('.host-process-content').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('旧主机进程'); wrapper.unmount()
  })
  it('真实传送浮层展开Top5后能交互，Esc及外点关闭', async () => {
    const wrapper = mount(HostStatusPopover, { attachTo: document.body, props: { kind: 'cpu', hosts }, global: { components: { ElPopover } } })
    await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
    const content = document.querySelector('.host-status-content')!
    ;(content.querySelector('.process-top-trigger') as HTMLButtonElement).click(); await flushPromises()
    expect(content.querySelector('.host-process-content')).not.toBeNull()
    content.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }))
    expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('true')
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); await flushPromises()
    expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('false')
    await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
    document.body.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true })); await flushPromises()
    expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('false'); wrapper.unmount()
  })
  it('真实浮层在内容加载及展开后重新定位，允许在上下均不足时移入viewport', async () => {
    const wrapper = mount(HostStatusPopover, { attachTo: document.body, props: { kind: 'cpu', hosts, snapshot: null }, global: { components: { ElPopover } } })
    try {
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      const popover = wrapper.findComponent(ElPopover)
      expect(popover.props('strategy')).toBe('fixed')
      expect(popover.props('placement')).toBe('top')
      expect(popover.props('fallbackPlacements')).toEqual(['bottom'])
      expect(popover.props('popperOptions')?.modifiers).toEqual(expect.arrayContaining([
        expect.objectContaining({ name: 'preventOverflow', options: expect.objectContaining({ padding: 12, altAxis: true, tether: false }) }),
      ]))
      const instance = popover.vm.popperRef!.popperInstanceRef!
      const update = vi.spyOn(instance, 'update')
      await wrapper.setProps({ snapshot: fixture }); await flushPromises()
      expect(update).toHaveBeenCalled()
      update.mockClear()
      ;(document.querySelector('.host-status-content .process-top-trigger') as HTMLButtonElement).click(); await flushPromises()
      expect(update).toHaveBeenCalled()
      expect(document.querySelector('.host-process-content')).not.toBeNull()
    } finally { wrapper.unmount() }
  })
  it('确认进程期间暂停刷新，外点及Esc不关闭详情，保留进程身份校验', async () => {
    vi.useFakeTimers()
    let confirm!: () => void
    api.confirm.mockImplementationOnce(() => new Promise<void>(r => { confirm = r }))
    api.kill.mockResolvedValue({ code: 0 })
    api.processes.mockResolvedValue({ code: 0, data: { items: [{ pid: 10, command: 'java', cpuPct: 31, memPct: 2, rssKb: 1, bootId: 'boot', startTicks: '1' }] } })
    const wrapper = render('cpu')
    try {
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      await wrapper.get('.process-top-trigger').trigger('click'); await flushPromises()
      await wrapper.get('tbody button').trigger('click')
      document.body.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }))
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
      await vi.advanceTimersByTimeAsync(10000)
      expect(api.processes).toHaveBeenCalledTimes(1)
      expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('true')
      confirm(); await flushPromises()
      expect(api.kill).toHaveBeenCalledWith(1, 10, 'boot', '1')
      await vi.advanceTimersByTimeAsync(5000)
      expect(api.processes.mock.calls.length).toBeGreaterThan(2)
    } finally { wrapper.unmount(); vi.useRealTimers() }
  })
  it('KeepAlive停用后清理刷新定时器', async () => {
    vi.useFakeTimers()
    const visible = ref(true)
    const wrapper = mount(defineComponent({ setup: () => () => h(KeepAlive, null, { default: () => visible.value ? h(HostStatusPopover, { kind: 'cpu', hosts }) : null }) }), { global: { stubs: { 'el-popover': Popover } } })
    try {
      await wrapper.get('.status-trigger').trigger('click'); await flushPromises()
      await wrapper.get('.process-top-trigger').trigger('click'); await flushPromises()
      visible.value = false; await flushPromises(); await vi.advanceTimersByTimeAsync(15000)
      expect(api.processes).toHaveBeenCalledTimes(1)
      visible.value = true; await flushPromises()
      expect(wrapper.get('.status-trigger').attributes('aria-expanded')).toBe('false')
    } finally { wrapper.unmount(); vi.useRealTimers() }
  })
  it('相邻hover互斥，不抢已固定浮层，慢速穿越空隙保持预览', async () => {
    vi.useFakeTimers()
    const cpu = render('cpu'), mem = render('mem')
    try {
      await cpu.get('.status-trigger').trigger('mouseenter'); await vi.advanceTimersByTimeAsync(100)
      await cpu.get('.status-trigger').trigger('mouseleave'); await vi.advanceTimersByTimeAsync(500)
      expect(cpu.get('.status-trigger').attributes('aria-expanded')).toBe('true')
      await cpu.get('.host-status-content').trigger('mouseenter'); await vi.advanceTimersByTimeAsync(1000)
      expect(cpu.get('.status-trigger').attributes('aria-expanded')).toBe('true')
      await mem.get('.status-trigger').trigger('mouseenter'); await vi.advanceTimersByTimeAsync(100)
      expect(cpu.get('.status-trigger').attributes('aria-expanded')).toBe('false')
      await mem.get('.host-status-content').trigger('pointerdown')
      await cpu.get('.status-trigger').trigger('mouseenter'); await vi.advanceTimersByTimeAsync(100)
      expect(cpu.get('.status-trigger').attributes('aria-expanded')).toBe('false')
    } finally { cpu.unmount(); mem.unmount(); vi.useRealTimers() }
  })
})

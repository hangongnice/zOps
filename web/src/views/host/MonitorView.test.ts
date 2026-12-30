import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const api = vi.hoisted(() => ({
  get: vi.fn(),
  details: vi.fn(), partitions: vi.fn(), route: { query: {} as Record<string, string> }, hosts: vi.fn(), history: vi.fn(), settings: vi.fn(),
  update: vi.fn(), clear: vi.fn(), export: vi.fn(), save: vi.fn(), confirm: vi.fn(), error: vi.fn(), success: vi.fn(),
}))
vi.mock('vue-router', () => ({ useRoute: () => api.route }))
vi.mock('@/api/http', async importOriginal => ({
  ...await importOriginal<typeof import('@/api/http')>(), http: { get: api.get },
}))
vi.mock('@/api/host', () => ({ listHosts: api.hosts }))
vi.mock('@/api/hostinfo', () => ({ getDisks: api.partitions, getHostStatusDetails: api.details, humanMemory: (kb: number) => `${(kb/1024/1024).toFixed(1)} GB` }))
vi.mock('@/api/metric', () => ({ getMetricHistory: api.history, getMetricSettings: api.settings, updateMetricSettings: api.update, clearMetricHistory: api.clear, exportMetricHistory: api.export }))
vi.mock('@/utils/apiDownload', () => ({ saveDownload: api.save }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { error: api.error, success: api.success }, ElMessageBox: { confirm: api.confirm } }))
import MonitorView from '@/views/host/MonitorView.vue'

function metadata(id = 1, canManage = true) {
  return { code: 0, data: { settings: { enabled: true, retentionDays: 7, intervalSeconds: 10, network: `eth${id}`, disk: `disk${id}` }, networks: [`eth${id}`], disks: [`disk${id}`], intervals: [10, 30, 60, 300, 600], minRetentionDays: 1, maxRetentionDays: 30, canManage } }
}
function series(id: number) {
  return { code: 0, data: { hostId: id, hostName: `主机${id}`, points: [{ t: '2026-11-16T00:00:00Z', cpu: id * 17, mem: 20, disk: 10, load1: 0.1, rxRate: 1, txRate: 2 }], networks: [`eth${id}`], disks: [`disk${id}`] } }
}
function deferred<T>() { let resolve!: (value: T) => void; let reject!: (error: Error) => void; const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no }); return { promise, resolve, reject } }
const stubs = {
  HostStatusPopover: { props: ['kind', 'hosts', 'snapshot'], template: '<button :aria-label="kind + \'详情\'"><slot /></button>' },
  MonitorWallView: { template: '<aside class="test-wall">主机监控大屏</aside>' },
  ElSelect: { props: ['modelValue', 'disabled'], emits: ['update:modelValue', 'change'], template: `<select :value="modelValue" :disabled="disabled" @change="$emit('update:modelValue', typeof modelValue === 'number' ? Number($event.target.value) : $event.target.value); $emit('change')"><slot /></select>` },
  ElOption: { props: ['value', 'label'], template: '<option :value="value">{{ label }}</option>' },
  ElDatePicker: { template: '<span class="date-picker" />' },
  ElForm: { props: ['disabled'], template: '<fieldset :disabled="disabled"><slot /></fieldset>' },
  ElFormItem: { props: ['label'], template: '<label>{{ label }}<slot /></label>' },
  ElCheckboxGroup: { template: '<div><slot /></div>' }, ElCheckbox: { template: '<span><slot /></span>' },
  ElRadioGroup: { template: '<div><slot /></div>' }, ElRadio: { template: '<span><slot /></span>' },
  ElSwitch: { template: '<input type="checkbox" />' }, ElInputNumber: { template: '<input type="number" />' },
  RouterLink: { template: '<a><slot /></a>' },
  MetricHistoryChart: { props: ['title', 'points'], template: '<section class="history-chart"><h2>{{ title }}</h2><span class="last-value">{{ points.at(-1)?.cpu }}</span><slot name="controls" /></section>' },
}
const page = () => mount(MonitorView, { global: { stubs } })
type View = { hostId: number; tab: string; saveSettings: () => Promise<void>; clearHistory: () => Promise<void>; exportHistory: () => Promise<void>; exportMetrics: string[]; exportFormat: string; settings: Record<string, unknown> }
const vm = (wrapper: ReturnType<typeof page>) => wrapper.vm as unknown as View
async function switchHost(wrapper: ReturnType<typeof page>, id: number) { await wrapper.get('select[aria-label="选择监控主机"]').setValue(String(id)); await flushPromises() }

beforeEach(() => {
  vi.clearAllMocks()
  api.route.query = {}
  api.partitions.mockResolvedValue({code:0,data:{partitions:[]}})
  api.details.mockResolvedValue({code:0,data:null})
  api.hosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: '主机1' }, { id: 2, name: '主机2' }] })
  api.settings.mockImplementation(async (id: number) => metadata(id))
  api.history.mockImplementation(async (id: number) => series(id))
  api.update.mockImplementation(async (_: number, body: unknown) => ({ code: 0, data: body }))
  api.clear.mockResolvedValue({ code: 0, data: 7 })
  api.confirm.mockResolvedValue('confirm')
  api.export.mockResolvedValue({ blob: new Blob(['sample']), filename: 'host-1-metrics.csv' })
})

describe('主机监控的请求与操作边界', () => {
  it('状态四环使用实测核心归一化负载，与 CPU 使用率分开，根分区不采用整盘配置', async () => {
    api.details.mockResolvedValue({ code:0, data:{cpu:{logicalCores:4,usage:[10,20,30,40],load1:2,load5:1,load15:0.5,frequencyMHz:2400},memory:{total:8*1024**3,used:2*1024**3,available:6*1024**3},disk:{mount:'/',used:20*1024**3,total:100*1024**3,available:60*1024**3,device:'/dev/vda1'}} })
    const wrapper=page(); await flushPromises()
    expect(wrapper.findAll('.monitor-status-ring')).toHaveLength(4)
    expect(wrapper.get('[data-metric="load"] strong').text()).toBe('50.0%')
    expect(wrapper.get('[data-metric="cpu"] strong').text()).toBe('25.0%')
    expect(wrapper.get('[data-metric="memory"] strong').text()).toBe('25.0%')
    expect(wrapper.get('[data-metric="root"] strong').text()).toBe('25.0%')
    expect(wrapper.get('[data-metric="load"]').text()).toContain('4 逻辑核心')
    expect(wrapper.find('.history-chart').exists()).toBe(true)
    wrapper.unmount()
  })
  it('状态未知不会把主机配置核心数或历史 CPU 当成实测状态', async () => {
    api.hosts.mockResolvedValue({code:0,data:[{id:1,name:'主机1',specCpu:8}]})
    const wrapper=page(); await flushPromises()
    for(const item of wrapper.findAll('.monitor-status-ring strong')) expect(item.text()).toBe('—')
    wrapper.unmount()
  })
  it('迟到的状态详情不会串到新主机', async () => {
    const slow=deferred<{code:number;data:unknown}>()
    api.details.mockImplementation((id:number)=>id===1?slow.promise:Promise.resolve({code:0,data:null}))
    const wrapper=page();await flushPromises();await switchHost(wrapper,2)
    slow.resolve({code:0,data:{cpu:{logicalCores:99,load1:20,usage:[]}}});await flushPromises()
    expect(wrapper.get('[data-metric="load"] strong').text()).toBe('—')
    expect(wrapper.get('[data-metric="load"]').text()).not.toContain('99')
    wrapper.unmount()
  })
  it('首屏读取历史并使用该主机保存的默认设备，显示组合使用率图及另外三种图表入口', async () => {
    const wrapper = page()
    await flushPromises()
    expect(api.history).toHaveBeenLastCalledWith(1, expect.objectContaining({ disk: 'disk1', network: 'eth1' }))
    expect(wrapper.get('.history-chart h2').text()).toContain('CPU / 内存 / 磁盘')
    expect(wrapper.get('[aria-label="监控图表"]').findAll('button')).toHaveLength(4)
    expect(wrapper.get('.last-value').text()).toBe('17')
    wrapper.unmount()
  })

  it('最近采样按时间倒序显示历史接口的磁盘使用率，区分零值与缺测', async () => {
    const points = [10, 0, null].map((diskPct, i) => ({
      t: `2026-11-16T00:00:${i}0Z`, diskPct, cpu: 17, mem: 20, load1: 0.1, rxRate: 1, txRate: 2,
    }))
    api.get.mockResolvedValueOnce({ code: 0, data: { ...series(1).data, points } })
    const { getMetricHistory } = await vi.importActual<typeof import('@/api/metric')>('@/api/metric')
    api.history.mockImplementationOnce(getMetricHistory)
    const wrapper = page()
    await flushPromises()
    expect(api.get).toHaveBeenCalledWith('/hosts/1/metrics/history', expect.anything())
    const rows = wrapper.findAll('.monitor-sample-card tbody tr')
    expect(rows.map(row => [row.get('td').text(), row.get('td:nth-child(4)').text()])).toEqual([
      [points[2]!.t, '—'], [points[1]!.t, '0.0%'], [points[0]!.t, '10.0%'],
    ])
    wrapper.unmount()
  })

  it('切换监控主机后旧分区请求不能覆盖当前主机的资源', async () => {
    const slow = deferred<{ code: number; data: { partitions: { mountedOn: string; filesystem: string }[] } }>()
    api.partitions.mockImplementation((id: number) => id === 1 ? slow.promise : Promise.resolve({code:0,data:{partitions:[{mountedOn:'/host-2',filesystem:'/dev/vdb'}]}}))
    const wrapper = page()
    await flushPromises()
    await switchHost(wrapper,2)
    slow.resolve({code:0,data:{partitions:[{mountedOn:'/host-1',filesystem:'/dev/vda'}]}})
    await flushPromises()
    expect(wrapper.get('.monitor-resource-card').text()).toContain('/host-2')
    expect(wrapper.get('.monitor-resource-card').text()).not.toContain('/host-1')
    wrapper.unmount()
  })

  it.each(['success', 'failure'])('A 的慢历史响应 %s 不能覆盖 B 的数据或错误', async (outcome) => {
    const slow = deferred<ReturnType<typeof series>>()
    api.history.mockImplementation((id: number) => id === 1 ? slow.promise : Promise.resolve(series(id)))
    const wrapper = page()
    await flushPromises()
    await switchHost(wrapper, 2)
    expect(wrapper.get('.last-value').text()).toBe('34')
    if (outcome === 'success') slow.resolve(series(1)); else slow.reject(new Error('主机A的旧错误'))
    await flushPromises()
    expect(wrapper.get('.last-value').text()).toBe('34')
    expect(wrapper.text()).not.toContain('主机A的旧错误')
    wrapper.unmount()
  })

  it('A 的慢设置响应不能覆盖 B 的设置或触发 A 的历史查询', async () => {
    const slow = deferred<ReturnType<typeof metadata>>()
    api.settings.mockImplementation((id: number) => id === 1 ? slow.promise : Promise.resolve(metadata(2)))
    const wrapper = page()
    await flushPromises()
    await switchHost(wrapper, 2)
    slow.resolve(metadata(1))
    await flushPromises()
    expect(vm(wrapper).settings.network).toBe('eth2')
    expect(api.history).not.toHaveBeenCalledWith(1, expect.anything())
    expect(wrapper.get('.last-value').text()).toBe('34')
    wrapper.unmount()
  })

  it('设置读取失败时不能保存或清空；重试后才能提交', async () => {
    api.settings.mockResolvedValueOnce({ code: 503, message: '配置读取失败' })
    const wrapper = page()
    await flushPromises()
    vm(wrapper).tab = 'settings'
    await flushPromises()
    await vm(wrapper).saveSettings()
    await vm(wrapper).clearHistory()
    expect(api.update).not.toHaveBeenCalled()
    expect(api.confirm).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('配置读取失败')
    await wrapper.findAll('button').find((button) => button.text() === '重试')!.trigger('click')
    await flushPromises()
    await vm(wrapper).saveSettings()
    expect(api.update).toHaveBeenCalledWith(1, metadata().data.settings)
    wrapper.unmount()
  })

  it('只读成员可以看曲线，但不能保存或清空', async () => {
    api.settings.mockResolvedValue(metadata(1, false))
    const wrapper = page()
    await flushPromises()
    expect(wrapper.get('.history-chart h2').text()).toContain('CPU / 内存 / 磁盘')
    expect(wrapper.get('[aria-label="监控图表"]').findAll('button')).toHaveLength(4)
    vm(wrapper).tab = 'settings'
    await flushPromises()
    await vm(wrapper).saveSettings()
    await vm(wrapper).clearHistory()
    expect(api.update).not.toHaveBeenCalled()
    expect(api.clear).not.toHaveBeenCalled()
    expect(wrapper.findAll('button').find((button) => button.text() === '保存')!.attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })

  it('清空确认期间换到另一台主机时不执行旧操作', async () => {
    const confirm = deferred<string>()
    api.confirm.mockReturnValue(confirm.promise)
    const wrapper = page()
    await flushPromises()
    const pending = vm(wrapper).clearHistory()
    await switchHost(wrapper, 2)
    confirm.resolve('confirm')
    await pending
    expect(api.clear).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('导出固定开始时的参数，并在切主机后作废旧下载', async () => {
    const file = deferred<{ blob: Blob; filename: string }>()
    api.export.mockReturnValue(file.promise)
    const wrapper = page()
    await flushPromises()
    vm(wrapper).exportMetrics = ['cpu', 'network']
    const pending = vm(wrapper).exportHistory()
    vm(wrapper).exportMetrics.splice(0)
    vm(wrapper).hostId = 2
    await flushPromises()
    const args = api.export.mock.calls[0]!
    expect(args[0]).toBe(1)
    expect(args[2]).toEqual(['cpu', 'network'])
    expect((args[4] as AbortSignal).aborted).toBe(true)
    file.resolve({ blob: new Blob(['sample']), filename: 'host-1-metrics.zip' })
    await pending
    expect(api.save).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})

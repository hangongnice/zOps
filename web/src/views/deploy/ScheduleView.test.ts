import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { clearScheduleDraft, readScheduleDraft, returnToSchedule } from '@/utils/scheduleDraft'
const api = vi.hoisted(() => ({
  route: { value: { name: 'schedules', query: {} as Record<string, string> } },
  push: vi.fn(), replace: vi.fn(), hosts: vi.fn(), history: vi.fn(),
  list: vi.fn(),
  save: vi.fn(),
  remove: vi.fn(),
  runNow: vi.fn(),
  policies: vi.fn(),
  inspectRuns: vi.fn(), latest: vi.fn(),
  createPolicy: vi.fn(), updatePolicy: vi.fn(),
  deletePolicy: vi.fn(),
  runPolicy: vi.fn(),
  polish: vi.fn(),
  error: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
  confirm: vi.fn(),
  clearSelection: vi.fn(),
  toggleSelection: vi.fn(),
}))
vi.mock('vue-router', async importOriginal => ({ ...await importOriginal<typeof import('vue-router')>(), useRouter: () => ({ currentRoute: api.route, push: api.push, replace: api.replace }) }))
vi.mock('@/api/collaboration', () => ({ getLocksBatch: vi.fn(async () => ({ code: 0, data: [] })) }))
vi.mock('@/api/host', () => ({ listHosts: api.hosts }))
vi.mock('@/api/schedule', () => ({
  listSchedules: () => api.list(),
  createSchedule: (body: unknown) => api.save(body),
  listScheduleRuns: api.history,
  updateSchedule: (id: number, body: unknown) => api.save(id, body),
  deleteSchedule: (id: number) => api.remove(id),
  runScheduleNow: (id: number) => api.runNow(id),
  importSchedules: vi.fn(),
}))
vi.mock('@/api/script', () => ({ listScripts: async () => ({ code: 0, data: [] }) }))
vi.mock('@/api/agent', () => ({ enhancePrompt: api.polish }))
vi.mock('@/composables/useDiagnoseLock', () => ({
  useDiagnoseLock: () => ({ tryLockResource: async () => true, unlockResource: vi.fn(), unlockAll: vi.fn() }),
}))
vi.mock('@/api/inspection', () => ({
  listPolicies: api.policies,
  listRuns: api.inspectRuns, listLatestRuns: api.latest,
  createPolicy: api.createPolicy, updatePolicy: api.updatePolicy,
  runPolicyNow: api.runPolicy,
  deletePolicy: api.deletePolicy,
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { error: api.error, success: api.success, warning: api.warning },
  ElMessageBox: { confirm: api.confirm, prompt: vi.fn() },
}))
import ScheduleView from '@/views/deploy/ScheduleView.vue'
const mounted: ReturnType<typeof mount>[] = []
// el-table / el-table-column 由 Element Plus 按需注册，单测里没有安装，
// 不 stub 时列的作用域插槽会以无参方式执行并抛错。本文件只关心表单与错误态，
// 表格内容整体渲染成普通容器即可（断言不涉及表格）。
const stubs = {
  ModuleTabs: true,
  ElButton: { template: '<button><slot /></button>' },
  ElButtonGroup: { template: '<div><slot /></div>' },
  ElRadioGroup: { template: '<div><slot /></div>' },
  ElRadioButton: { template: '<div><slot /></div>' },
  ElTooltip: { template: '<div><slot /></div>' },
  ElSelect: { template: '<div><slot /></div>' },
  ElOption: { template: '<div />' },
  ElDropdown: { template: '<div><slot /></div>' },
  ElDropdownMenu: { template: '<div><slot /></div>' },
  ElDropdownItem: { template: '<div><slot /></div>' },
  ElCard: { template: '<div><slot /></div>' },
  ElCheckbox: { template: '<div />' },
  ElTag: { template: '<span><slot /></span>' },
  ElSwitch: { template: '<div />' },
  ElTable: {
    name: 'ElTable',
    props: ['data'],
    methods: { clearSelection: api.clearSelection, toggleRowSelection: api.toggleSelection },
    template: '<div><slot /></div>',
  },
  ElTableColumn: { template: '<div />' },
  ElDialog: { props: ['modelValue'], template: '<section v-if="modelValue" role="dialog"><slot /><slot name="footer" /></section>' },
  RouterLink: { template: '<a><slot /></a>' },
}
const page = () => { const wrapper = mount(ScheduleView, { global: { stubs } }); mounted.push(wrapper); return wrapper }
beforeEach(() => {
  vi.clearAllMocks()
  api.route.value = { name: 'schedules', query: {} }
  api.hosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: '主机', host: '10.0.0.1', hostKeyFp: 'fixture' }] })
  api.latest.mockReset().mockResolvedValue({code:0,data:[]})
  api.inspectRuns.mockReset().mockResolvedValue({code:0,data:[]})
  api.list.mockReset().mockResolvedValue({ code: 0, data: [] })
  api.save.mockReset()
  api.policies.mockReset().mockResolvedValue({ code: 0, data: [] })
  api.confirm.mockReset().mockResolvedValue('confirm')
})
afterEach(() => mounted.splice(0).forEach(p => p.unmount()))
describe('任务列表优先与错误恢复', () => {
  it('巡检目标必须全部可用，换主机、删除及原地改编号都重新校验', async () => {
    const wrapper = page()
    await flushPromises()
    const vm = wrapper.vm as unknown as {
      hosts: { id: number }[]
      form: { policy: boolean; hostIds: number[] }
      validTargets: boolean
    }
    vm.form.policy = true
    for (const size of [1, 3, 50, 200]) {
      vm.hosts = Array.from({ length: size }, (_, i) => ({ id: i + 1 }))
      vm.form.hostIds = vm.hosts.map(h => h.id).reverse()
      expect(vm.validTargets).toBe(true)
      vm.hosts[0].id = size + 1
      expect(vm.validTargets).toBe(false)
      vm.form.hostIds = [size + 1]
      expect(vm.validTargets).toBe(true)
      vm.hosts.shift()
      expect(vm.validTargets).toBe(false)
      vm.form.hostIds = []
      expect(vm.validTargets).toBe(false)
    }
  })

  it.each(['schedules', 'inspection'])('%s 使用浏览器分配表格宽度，避免观察回调二次排版', async name => {
    api.route.value.name = name
    const wrapper = mount(ScheduleView, { props: { inspectionOnly: name === 'inspection' }, global: { stubs } })
    mounted.push(wrapper)
    await flushPromises()
    const table = wrapper.get('.task-table')
    expect(table.attributes('fit')).toBe('false')
    expect(table.classes()).toContain('table-fill')
  })

  it('从模板添加主机后，按真实主机编号恢复任务并打开首次执行记录', async () => {
    localStorage.setItem('aiops.username', 'scheduler')
    localStorage.setItem('aiops.session', '1')
    try {
      const first = page(); await flushPromises()
      await first.get('.qs-chip').trigger('click')
      const form = first.get('[role="dialog"]')
      await form.get('input[maxlength="120"]').setValue('周五巡检')
      await form.get('input[placeholder="0 9 * * *"]').setValue('35 17 * * 5')
      await form.get('.draft-host-link').trigger('click')
      const target = api.push.mock.calls[0]![0]
      expect(target).toMatchObject({ name: 'hosts', query: { action: 'add' } })
      expect(readScheduleDraft(target.query.draft)?.stage).toBe('host')
      first.unmount()
      returnToSchedule(target.query.draft, 37)
      api.route.value.query = { draft: target.query.draft }
      api.hosts.mockResolvedValue({code:0,data:[{id:1,name:'旧主机'},{id:37,name:'新主机',hostKeyFp:'fixture'}]})
      const second = page(); await flushPromises()
      const restored = second.get('[role="dialog"]')
      expect((restored.get('input[maxlength="120"]').element as HTMLInputElement).value).toBe('周五巡检')
      expect(restored.get('.draft-status').text()).toBe('已选中新主机，任务名和周期已保留。')
      api.save.mockResolvedValue({code:0,data:{id:103,name:'周五巡检',command:'df -h',enabled:1}})
      api.history.mockResolvedValue({code:0,data:[]})
      await restored.findAll('button').find(b => b.text() === '创建任务')!.trigger('click'); await flushPromises()
      expect(api.save).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({name:'周五巡检',cronExpr:'35 17 * * 5',hostId:37}))
      expect(api.history).toHaveBeenCalledExactlyOnceWith(103)
      expect(second.get('[role="dialog"]').text()).toContain('首次运行后')
      expect(readScheduleDraft()).toBeNull()
      expect(api.runNow).not.toHaveBeenCalled()
    } finally {
      clearScheduleDraft()
      localStorage.removeItem('aiops.username')
      localStorage.removeItem('aiops.session')
    }
  })
  it('日程按服务端下一计划排序，停用项不进日程，类型和状态可组合筛选', async () => {
    const row = { id:7, name:'晚班脚本', hostId:1, groupName:null, command:'uptime', cronExpr:'0 20 * * *', enabled:1, nextPlannedAt:'2026-11-24T12:00:00Z' }
    api.list.mockResolvedValue({code:0,data:[row,{...row,id:8,name:'停用脚本',enabled:0}]})
    api.policies.mockResolvedValue({code:0,data:[{...row,name:'早班巡检',hostIds:'1',focus:'检查磁盘',nextPlannedAt:'2026-11-24T00:00:00Z'}]})
    const wrapper=page(); await flushPromises()
    expect(wrapper.findAll('.schedule-next li button').map(b=>b.text())).toEqual(['早班巡检','晚班脚本'])
    await wrapper.get('[aria-label="按任务类型筛选"]').setValue('script')
    await wrapper.findAll('.schedule-counts button')[2].trigger('click')
    expect((wrapper.vm as unknown as {filtered: {name:string}[]}).filtered.map(t=>t.name)).toEqual(['停用脚本'])
  })
  it('相同编号的脚本和 AI 任务共用列表，AI 执行、历史和润色走原巡检接口', async () => {
    api.list.mockResolvedValue({ code: 0, data: [
      { id: 1, name: '脚本任务', hostId: 1, command: 'uptime', cronExpr: '0 9 * * *', enabled: 1 },
    ] })
    api.policies.mockResolvedValue({ code: 0, data: [
      { id: 1, name: '检查磁盘', hostIds: '1', focus: '看看磁盘', cronExpr: '0 9 * * *', enabled: 1, mailNotify: 0 },
    ] })
    api.runPolicy.mockResolvedValue({ code: 0, data: { ok: true } })
    api.inspectRuns.mockResolvedValue({ code: 0, data: [
      { id: 8, status: 'NORMAL', hostId: 1, startedAt: '2026-11-22T01:00:00Z', summary: '磁盘正常' },
    ] })
    api.polish.mockResolvedValue({ code: 0, data: { text: '检查根分区使用率' } })
    api.updatePolicy.mockResolvedValue({ code: 0 })
    localStorage.setItem('schedule-view-mode', 'card')
    try {
      const wrapper = page()
      await flushPromises()
      const cards = wrapper.findAll('.task-card')
      expect(cards.map((card) => card.get('.task-card-name').text())).toEqual(['脚本任务', '检查磁盘'])

      const row = cards[1]!
      await row.findAll('button').find((b) => b.text() === '执行')!.trigger('click')
      await flushPromises()
      expect(api.runPolicy).toHaveBeenCalledWith(1)
      expect(api.runNow).not.toHaveBeenCalled()
      expect(api.inspectRuns).toHaveBeenCalledWith({ policyId: 1 })
      expect(wrapper.get('[role="dialog"]').text()).toContain('磁盘正常')
      await wrapper.findAll('[role="dialog"] button').find((b) => b.text() === '关闭')!.trigger('click')

      await row.findAll('button').find((b) => b.text() === '编辑')!.trigger('click')
      await wrapper.findAll('[role="dialog"] button').find((b) => b.text() === 'AI 润色')!.trigger('click')
      await flushPromises()
      expect(api.polish).toHaveBeenCalledWith('看看磁盘', 'inspection')
      expect((wrapper.get('[role="dialog"] textarea').element as HTMLTextAreaElement).value).toBe('检查根分区使用率')
      await wrapper.findAll('[role="dialog"] button').find((b) => b.text() === '保存修改')!.trigger('click')
      await flushPromises()
      expect(api.updatePolicy).toHaveBeenCalledWith(1, expect.objectContaining({
        focus: '检查根分区使用率', hostIds: '1', mailNotify: 0,
      }))
      expect(api.save).not.toHaveBeenCalled()
    } finally {
      localStorage.removeItem('schedule-view-mode')
    }
  })

  it('AI 任务暂时不可用时仍可创建脚本任务', async () => {
    api.policies.mockResolvedValue({ code: 500, message: 'AI 任务服务不可用' })
    const wrapper = page()
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('AI 任务服务不可用')
    expect(wrapper.get('.list-card').text()).toContain('创建任务')
  })
  it('同编号的脚本任务与 AI 巡检都可勾选，批量启用分别走对应接口', async () => {
    const task = { id: 1, name: '脚本任务', hostId: 1, command: 'uptime', cronExpr: '0 * * * *', enabled: 0 }
    const policy = { id: 1, name: 'AI 巡检', hostIds: '1', focus: '检查负载', cronExpr: '0 * * * *', enabled: 0, mailNotify: 0 }
    api.list.mockResolvedValue({ code: 0, data: [task] })
    api.policies.mockResolvedValue({ code: 0, data: [policy] })
    api.save.mockResolvedValue({ code: 0 })
    api.updatePolicy.mockResolvedValue({ code: 400, message: '不可用' })
    const w = page()
    await flushPromises()
    const table = w.findComponent({ name: 'ElTable' })
    expect(table.exists()).toBe(true)
    table.vm.$emit('selection-change', table.props('data'))
    await flushPromises()
    expect(w.text()).toContain('批量操作（2）')
    const vm = w.vm as unknown as { selected: { name: string }[]; batchSet: (enabled: number) => Promise<void> }
    await vm.batchSet(1)
    expect(api.save).toHaveBeenCalledExactlyOnceWith(1, expect.objectContaining({ command: 'uptime', enabled: 1 }))
    expect(api.updatePolicy).toHaveBeenCalledExactlyOnceWith(1, { ...policy, enabled: 1 })
    expect(vm.selected.map(row => row.name)).toEqual(['AI 巡检'])
    api.deletePolicy.mockResolvedValue({ code: 0 })
    await (w.vm as unknown as { batchRemove: () => Promise<void> }).batchRemove()
    expect(api.deletePolicy).toHaveBeenCalledExactlyOnceWith(1)
    expect(api.remove).not.toHaveBeenCalled()
  })

  it.each([
    [400, [1]],
    [403, [1, 2, 3]],
  ])('同名任务按 ID 保留失败和未执行项：%s', async (code, expectedIds) => {
    const rows = [1, 2, 3].map((id) => ({
      id, name: id === 3 ? '未执行任务' : '同名任务', groupName: '', cronExpr: '0 * * * *',
      hostId: 1, command: 'uptime', enabled: 0,
    }))
    api.list.mockResolvedValue({ code: 0, data: rows })
    api.save.mockResolvedValue({ code: 0 }).mockResolvedValueOnce({ code, message: '拒绝修改' })
    const p = page()
    await flushPromises()
    const vm = p.vm as unknown as { selected: typeof rows; batchSet: (enabled: number) => Promise<void> }
    vm.selected = rows
    await vm.batchSet(1)
    expect(vm.selected.map((row) => row.id)).toEqual(expectedIds)
    expect(api.toggleSelection.mock.calls.map((call) => call[0].id)).toEqual(expectedIds)
  })

  it('批量开始后修改原表格数据不会改变后续提交参数', async () => {
    const rows = [1, 2].map((id) => ({
      id, name: '任务' + id, groupName: '', cronExpr: '0 * * * *', hostId: 1, command: 'uptime', enabled: 0,
    }))
    let resolveFirst!: (value: unknown) => void
    api.list.mockResolvedValue({ code: 0, data: rows })
    api.save.mockResolvedValue({ code: 0 }).mockImplementationOnce(() => new Promise((resolve) => { resolveFirst = resolve }))
    const p = page()
    await flushPromises()
    const vm = p.vm as unknown as { selected: typeof rows; batchSet: (enabled: number) => Promise<void> }
    vm.selected = rows
    const run = vm.batchSet(1)
    rows[1]!.command = 'changed-after-submit'
    resolveFirst({ code: 0 })
    await run
    expect(api.save.mock.calls[1]![1].command).toBe('uptime')
  })

  it('工具栏按标准布局排列，创建任务走弹窗而不是页面内表单', async () => {
    const p = page(); await flushPromises()
    const labels = p.findAll('button').map((b) => b.text())
    expect(labels).toContain('创建任务')
    expect(labels).toContain('导入')
    expect(labels).toContain('导出')
    expect(labels).toContain('更多工具')
    expect(labels.some(s => s.startsWith('批量操作'))).toBe(false)
    expect(p.find('.form-card').exists()).toBe(false)
    expect(p.find('[role="dialog"]').exists()).toBe(false)
    await p.findAll('button').find((b) => b.text() === '创建任务')!.trigger('click')
    expect(p.get('[role="dialog"]').text()).toContain('Cron 表达式')
  })
  it('重试成功清除旧错误', async () => {
    api.list.mockResolvedValueOnce({ code: 500, message: '任务服务失败' })
    const p = page(); await flushPromises()
    expect(p.get('[role="alert"]').text()).toContain('任务服务失败')
    await p.get('[role="alert"] button').trigger('click'); await flushPromises()
    expect(p.find('[role="alert"]').exists()).toBe(false)
    expect(p.find('.list-card').exists()).toBe(true)
  })

  it('批量启停中途失败：逐项汇总、最终刷新，失败项保留可重试', async () => {
    const TASKS = [
      { id: 1, name: '任务甲', groupName: 'g', cronExpr: '0 * * * *', hostId: 1, command: 'uptime', enabled: 0 },
      { id: 2, name: '任务乙', groupName: 'g', cronExpr: '0 * * * *', hostId: 1, command: 'uptime', enabled: 0 },
      { id: 3, name: '任务丙', groupName: 'g', cronExpr: '0 * * * *', hostId: 1, command: 'uptime', enabled: 0 },
    ]
    api.list.mockResolvedValue({ code: 0, data: TASKS })
    // 甲成功、乙被拒、丙继续（400 不是权限错误，不终止后续）
    api.save
      .mockResolvedValueOnce({ code: 0 })
      .mockResolvedValueOnce({ code: 400, message: '命令不合法' })
      .mockResolvedValueOnce({ code: 0 })

    const p = page()
    await flushPromises()

    const vm = p.vm as unknown as {
      selected: typeof TASKS
      batchSet: (enabled: number) => Promise<void>
    }
    vm.selected = TASKS
    await vm.batchSet(1)
    await flushPromises()

    // 三项都真的尝试了
    expect(api.save).toHaveBeenCalledTimes(3)
    // 成功 2、失败 1，不是「整批失败」
    expect(api.success).not.toHaveBeenCalled()
    expect(api.warning).toHaveBeenCalledWith(expect.stringContaining('成功 2 项'))
    expect(String(api.warning.mock.calls[0]![0])).toContain('失败 1 项')
    expect(String(api.warning.mock.calls[0]![0])).toContain('任务乙')
    // 最后刷新过列表（列表请求次数 > 初次 1 次）
    expect(api.list.mock.calls.length).toBeGreaterThan(1)
    // 失败项仍在选中集合里，可以原地重试
    expect(vm.selected.map((t) => t.name)).toEqual(['任务乙'])
    p.unmount()
  })

  it('批量遇到权限错误：停止后续项并说明未执行数量', async () => {
    const TASKS = [
      { id: 1, name: '任务甲', groupName: 'g', cronExpr: '0 * * * *', hostId: 1, command: 'uptime', enabled: 0 },
      { id: 2, name: '任务乙', groupName: 'g', cronExpr: '0 * * * *', hostId: 1, command: 'uptime', enabled: 0 },
      { id: 3, name: '任务丙', groupName: 'g', cronExpr: '0 * * * *', hostId: 1, command: 'uptime', enabled: 0 },
    ]
    api.list.mockResolvedValue({ code: 0, data: TASKS })
    api.save.mockResolvedValueOnce({ code: 403, message: '没有权限' })

    const p = page()
    await flushPromises()

    const vm = p.vm as unknown as { selected: typeof TASKS; batchSet: (enabled: number) => Promise<void> }
    vm.selected = TASKS
    await vm.batchSet(1)
    await flushPromises()

    // 权限错误后不再继续尝试
    expect(api.save).toHaveBeenCalledTimes(1)
    const msg = String(api.warning.mock.calls[0]![0])
    expect(msg).toContain('失败 1 项')
    expect(msg).toContain('未执行 2 项')
    p.unmount()
  })
})

it('独立巡检分区只加载巡检，从模板创建时重试复用请求标识',async()=>{
  api.route.value.name='inspection'
  api.createPolicy.mockResolvedValueOnce({code:500,message:'超时'}).mockResolvedValueOnce({code:0,data:{id:1}})
  const w=mount(ScheduleView,{props:{inspectionOnly:true},global:{stubs}})
  await flushPromises()
  expect(api.list).not.toHaveBeenCalled()
  await w.get('.qs-chip').trigger('click')
  const vm=w.vm as unknown as {form:{hostIds:number[]};save:()=>Promise<void>}
  vm.form.hostIds=[1]
  await vm.save()
  await vm.save()
  expect(api.createPolicy).toHaveBeenCalledTimes(2)
  expect(api.createPolicy.mock.calls[0]![0]).toMatchObject({hostIds:'1',name:'主机健康',mailNotify:0})
  expect(api.createPolicy.mock.calls[1]![1]).toBe(api.createPolicy.mock.calls[0]![1])
  expect(api.save).not.toHaveBeenCalled()
  w.unmount()
})

it('待确认指纹的目标可保存停用草稿，不能启用定时命令或 AI 巡检', async () => {
  api.hosts.mockResolvedValue({code:0,data:[{id:1,name:'待核验',hostKeyFp:null}]})
  const w = page()
  await flushPromises()
  await w.get('.qs-chip').trigger('click')
  const vm = w.vm as unknown as {form:{enabled:number;policy:object;hostIds:number[]};canSubmit:boolean}
  expect(w.get('[role="dialog"]').text()).toContain('尚未确认 SSH 指纹')
  expect(vm.canSubmit).toBe(false)
  vm.form.enabled = 0
  expect(vm.canSubmit).toBe(true)
  vm.form.policy = {id:null}
  vm.form.hostIds = [1]
  vm.form.enabled = 1
  expect(vm.canSubmit).toBe(false)
})

it('31 台主机按受理时的范围和执行 ID 判断，同秒旧记录和其他策略不混入', async () => {
  vi.useFakeTimers({toFake:['setTimeout','clearTimeout']})
  try {
    const w = page()
    await flushPromises()
    const vm = w.vm as unknown as {runNow:(t:unknown)=>Promise<void>;tracking:Map<string,unknown>}
    const hostIds = Array.from({length:31}, (_,i) => i+1)
    const rows = hostIds.map(hostId => ({id:hostId+50,policyId:7,hostId,startedAt:new Date(1000).toISOString(),status:'NORMAL'}))
    api.runPolicy.mockResolvedValueOnce({code:0,data:{ok:true,acceptedAt:1250,afterRunId:50,hostIds}})
    api.latest.mockResolvedValueOnce({code:0,data:[...rows.slice(0,30),{...rows[30],id:50},{...rows[30],policyId:8}]})
      .mockResolvedValueOnce({code:0,data:[...rows.slice(0,30),{...rows[30],status:'FAILED'}]})
    await vm.runNow({id:7,policy:{id:7,hostIds:'1'}})
    await vi.advanceTimersByTimeAsync(5000)
    expect(vm.tracking.size).toBe(1)
    await vi.advanceTimersByTimeAsync(5000)
    expect(vm.tracking.size).toBe(0)
    expect(api.latest).toHaveBeenCalledTimes(2)
  } finally { vi.useRealTimers() }
})

it('无进展且轮询失败时停止跟踪，提醒先核对实际结果', async () => {
  vi.useFakeTimers({toFake:['Date','setTimeout','clearTimeout']})
  try {
    const w = page()
    await flushPromises()
    const vm = w.vm as unknown as {runNow:(t:unknown)=>Promise<void>;tracking:Map<string,unknown>}
    api.runPolicy.mockResolvedValueOnce({code:0,data:{ok:true,acceptedAt:1000,afterRunId:1}})
    api.latest.mockRejectedValueOnce(new Error('offline'))
    await vm.runNow({id:7,name:'夜巡',policy:{id:7,hostIds:'1'}})
    vi.setSystemTime(Date.now()+36*60_000)
    await vi.advanceTimersByTimeAsync(10000)
    expect(vm.tracking.size).toBe(0)
    expect(api.latest).toHaveBeenCalledTimes(1)
    expect(api.warning).toHaveBeenCalledWith(expect.stringContaining('进度查询超时'))
  } finally { vi.useRealTimers() }
})

it('并行执行按任务分别防重，巡检受理后等待本轮终态', async () => {
  vi.useFakeTimers({toFake:['setTimeout','clearTimeout']})
  try {
    const w = page()
    await flushPromises()
    const vm = w.vm as unknown as {runNow:(t:unknown)=>Promise<void>;runningIds:Set<string>;tracking:Map<string,unknown>}
    let done!:() => void
    api.runNow.mockImplementationOnce(() => new Promise(resolve => { done=()=>resolve({code:0,data:{success:true}}) }))
    api.runPolicy.mockResolvedValueOnce({code:0,data:{ok:true,acceptedAt:1000}})
    api.latest.mockResolvedValueOnce({code:0,data:[{id:2,policyId:1,hostId:1,startedAt:new Date(1100).toISOString(),status:'NORMAL'}]})
    const slow = vm.runNow({id:1})
    await vm.runNow({id:1})
    await vm.runNow({id:1,policy:{id:1,hostIds:'1'}})
    expect(vm.runningIds.has('script:1')).toBe(true)
    expect(vm.tracking.has('ai:1')).toBe(true)
    done()
    await slow
    expect(api.runNow).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(5000)
    expect(vm.tracking.size).toBe(0)
    expect(vm.runningIds.size).toBe(0)
  } finally { vi.useRealTimers() }
})

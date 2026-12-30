import { useEdition } from '@/composables/useEdition'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'

const mocks = vi.hoisted(() => ({
  alertStats: vi.fn(),
  listAlerts: vi.fn(),
  listAlertRules: vi.fn(),
  ackAlert: vi.fn(),
  resolveAlert: vi.fn(),
  diagnoseAlert: vi.fn(),
  draftAlertRuleWithAi: vi.fn(),
  createAlertRule: vi.fn(),
  updateAlertRule: vi.fn(),
  deleteAlertRule: vi.fn(),
  routerPush: vi.fn(),
  getMe: vi.fn(),
  error: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
  confirm: vi.fn(),
}))

vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.routerPush }) }))
vi.mock('@/api/alert', () => ({
  alertStats: mocks.alertStats,
  listAlerts: mocks.listAlerts,
  listAlertRules: mocks.listAlertRules,
  ackAlert: mocks.ackAlert,
  resolveAlert: mocks.resolveAlert,
  diagnoseAlert: mocks.diagnoseAlert,
  draftAlertRuleWithAi: mocks.draftAlertRuleWithAi,
  createAlertRule: mocks.createAlertRule,
  updateAlertRule: mocks.updateAlertRule,
  deleteAlertRule: mocks.deleteAlertRule,
}))
vi.mock('@/api/host', () => ({ listHosts: async () => ({ code: 0, data: [{ id: 1, name: '我的服务器' }] }) }))
vi.mock('@/api/user', () => ({ getMe: mocks.getMe }))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { success: mocks.success, error: mocks.error, warning: mocks.warning },
  ElMessageBox: { confirm: mocks.confirm },
}))

import AlertCenterView from '@/views/team/AlertCenterView.vue'

const stubs = {
  RouterLink: { template: '<a><slot /></a>' },
  ElSelect: {
    props: ['modelValue'],
    emits: ['update:modelValue', 'change'],
    template:
      '<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.value); $emit(\'change\', $event.target.value)"><slot /></select>',
  },
  ElOption: {
    props: ['label', 'value'],
    template: '<option :value="value">{{ label }}</option>',
  },
  ElTable: defineComponent({
    props: { data: { type: Array, default: () => [] } },
    setup(props, { slots }) {
      provide('tableRows', () => props.data as unknown[])
      return () => h('div', slots.default?.())
    },
  }),
  ElTableColumn: defineComponent({
    setup(_, { slots }) {
      const rows = inject<() => unknown[]>('tableRows', () => [])
      return () =>
        h(
          'div',
          rows().map((row, index) =>
            h('div', { class: 'stub-cell' }, slots.default?.({ row, $index: index }))
          )
        )
    },
  }),
  ElButton: {
    emits: ['click'],
    template: '<button type="button" @click="$emit(\'click\')"><slot /></button>',
  },
  ElTag: { template: '<span><slot /></span>' },
  ElDialog: {
    props: ['modelValue'],
    template: '<section v-if="modelValue"><slot /><slot name="footer" /></section>',
  },
  ElForm: { template: '<form><slot /></form>' },
  ElFormItem: { template: '<div><slot /></div>' },
  ElInput: { props: ['modelValue'], template: '<input :value="modelValue" />' },
  ElInputNumber: { props: ['modelValue'], template: '<input type="number" :value="modelValue" />' },
}

function mountPage() {
  return mount(AlertCenterView, {
    global: { stubs, directives: { loading: {} } },
  })
}

beforeEach(() => {
  useEdition().setPlatformMode('enterprise')
  vi.clearAllMocks()
  mocks.getMe.mockResolvedValue({ code: 0, data: { admin: true } })
  mocks.alertStats.mockResolvedValue({
    code: 0,
    data: { open: 0, critical: 0, ack: 0, resolvedToday: 0, matched: 0 },
  })
  mocks.listAlerts.mockResolvedValue({ code: 0, data: [] })
  mocks.listAlertRules.mockResolvedValue({ code: 0, data: [] })
})

describe('告警中心 · 统计错误与筛选名称', () => {
  it('统计接口失败时显示错误和重试，不把 0 当成真实统计', async () => {
    mocks.alertStats.mockResolvedValue({ code: 500, message: '统计读取失败' })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('统计读取失败')
    expect(wrapper.find('.stat-row').exists()).toBe(false)
    expect(wrapper.findAll('button').some((b) => b.text() === '重试')).toBe(true)
    wrapper.unmount()
  })

  it('状态和级别筛选都有可访问名称', async () => {
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('select[aria-label="按状态筛选告警"]').exists()).toBe(true)
    expect(wrapper.find('select[aria-label="按级别筛选告警"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('切换级别时列表和统计使用同一个筛选条件', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.get('select[aria-label="按级别筛选告警"]').setValue('critical')
    await flushPromises()
    expect(mocks.alertStats).toHaveBeenLastCalledWith({ status: 'open', level: 'critical' })
    expect(mocks.listAlerts).toHaveBeenLastCalledWith(expect.objectContaining({ level: 'critical' }))
    wrapper.unmount()
  })

  it('筛选总数超过一页时可查看后续记录', async () => {
    mocks.alertStats.mockResolvedValue({ code: 0, data: { open: 51, critical: 0, ack: 0, resolvedToday: 0, matched: 51 } })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain('共 51 条')
    await wrapper.get('button[aria-label="下一页"]').trigger('click')
    await flushPromises()
    expect(mocks.listAlerts).toHaveBeenLastCalledWith(expect.objectContaining({ page: 1, limit: 50 }))
    wrapper.unmount()
  })

  function alertRow() {
    const at = new Date().toISOString()
    return {
      id: 1,
      ruleId: 1,
      ruleName: 'CPU 高',
      hostId: 9,
      hostName: 'web-01',
      metric: 'cpu',
      value: 90,
      threshold: 85,
      level: 'warning',
      status: 'open',
      fireCount: 1,
      firstAt: at,
      lastAt: at,
      resolvedAt: null,
      ackBy: null,
      ackAt: null,
      note: null,
    }
  }

  it('未恢复合计包含已确认，不重复累加高优先级，筛选后可回到默认队列', async () => {
    mocks.alertStats.mockResolvedValue({ code: 0, data: { open: 8, critical: 3, ack: 3, resolvedToday: 14, matched: 8 } })
    mocks.listAlerts.mockResolvedValue({ code: 0, data: [alertRow()] })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.get('.unresolved').text()).toBe('未恢复 11')
    expect(wrapper.get('.match-count').text()).toBe('8 条')
    await wrapper.get('.tone-danger').trigger('click')
    await flushPromises()
    expect(wrapper.get('.tone-danger').attributes('aria-pressed')).toBe('true')
    expect(wrapper.find('.unresolved').exists()).toBe(false)
    await wrapper.get('.reset-query').trigger('click')
    await flushPromises()
    expect(mocks.listAlerts).toHaveBeenLastCalledWith({status:'open',level:undefined,page:0,limit:50})
    expect(wrapper.get('.tone-primary').attributes('aria-pressed')).toBe('true')
    wrapper.unmount()
  })

  it('切换详情和返回队列时保留当前告警，记录移出筛选后回到队列', async () => {
    const row = { ...alertRow(), canOperate: true }
    mocks.listAlerts.mockResolvedValue({ code: 0, data: [row, { ...row, id: 2, ruleName: '磁盘告警' }] })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('.queue-row')[1]!.trigger('click')
    expect(wrapper.find('.reading-case').exists()).toBe(true)
    await wrapper.get('.queue-back').trigger('click')
    expect(wrapper.find('.reading-case').exists()).toBe(false)
    expect(wrapper.get('.queue-row[aria-pressed=true] .row-title').text()).toBe('磁盘告警')
    await wrapper.findAll('.queue-row')[1]!.trigger('click')
    mocks.resolveAlert.mockResolvedValue({code:0})
    mocks.listAlerts.mockResolvedValue({code:0,data:[row]})
    await wrapper.findAll('.case-actions button').find(b=>b.text()==='标记恢复')!.trigger('click')
    await flushPromises()
    expect(mocks.resolveAlert).toHaveBeenCalledExactlyOnceWith(2)
    expect(wrapper.find('.reading-case').exists()).toBe(false)
    wrapper.unmount()
  })

  it.each([
    ['cpu',93.6,85,'高于阈值 8.6 个百分点'],
    ['mem',0,2,'低于阈值 2 个百分点'],
    ['load1',3.5,3.5,'等于阈值'],
    ['ssh_failures',5,3,'高于阈值 2 次'],
  ] as const)('按指标展示阈值差异 %s',async (metric,value,threshold,expected)=>{
    mocks.listAlerts.mockResolvedValue({code:0,data:[{...alertRow(),metric,value,threshold,canOperate:false}]})
    const wrapper=mountPage()
    await flushPromises()
    expect(wrapper.get('.difference').text()).toBe(expected)
    expect(wrapper.find('.case-actions').exists()).toBe(false)
    wrapper.unmount()
  })

  it('未知触发值不显示差值或虚构读数', async () => {
    mocks.listAlerts.mockResolvedValue({code:0,data:[{...alertRow(),value:null}]})
    const wrapper=mountPage()
    await flushPromises()
    expect(wrapper.get('.reading strong').text()).toBe('—')
    expect(wrapper.find('.difference').exists()).toBe(false)
    expect(wrapper.find('.scale').exists()).toBe(false)
    wrapper.unmount()
  })

  it('管理员看到主机名但不生成会被路由拒绝的主机详情死链', async () => {
    mocks.getMe.mockResolvedValue({ code: 0, data: { admin: true } })
    mocks.listAlerts.mockResolvedValue({ code: 0, data: [alertRow()] })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('web-01')
    expect(wrapper.find('a.host-link').exists()).toBe(false)
    // 管理员仍需保留全局规则管理入口
    expect(wrapper.text()).toContain('告警规则')
    wrapper.unmount()
  })

  it('同页按主机归组，选择告警后只处置所选记录', async () => {
    const row = { ...alertRow(), canOperate: true }
    mocks.listAlerts.mockResolvedValue({ code: 0, data: [row, { ...row, id: 2, ruleName: '磁盘不足', metric: 'disk', value: 98 }, { ...row, id: 3, hostId: 18, hostName: 'db-02' }] })
    mocks.ackAlert.mockResolvedValue({ code: 0 })
    const wrapper = mountPage(); await flushPromises()
    expect(wrapper.findAll('.host-group')).toHaveLength(2)
    await wrapper.findAll('.queue-row')[1].trigger('click')
    expect(wrapper.get('.alert-case h2').text()).toBe('磁盘不足')
    expect(wrapper.get('.reading').text()).toContain('98%')
    await wrapper.findAll('.case-actions button').find(b => b.text() === '确认')!.trigger('click')
    expect(mocks.ackAlert).toHaveBeenCalledWith(2)
    wrapper.unmount()
  })

  it('普通用户的主机名仍链接到主机详情', async () => {
    mocks.getMe.mockResolvedValue({ code: 0, data: { admin: false } })
    mocks.listAlerts.mockResolvedValue({ code: 0, data: [alertRow()] })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.find('a.host-link').exists()).toBe(true)
    wrapper.unmount()
  })

  it('诊断请求期间合并重复点击并将结果显示在原告警行', async () => {
    const row = { ...alertRow(), canOperate: true }
    mocks.getMe.mockResolvedValue({ code: 0, data: { admin: false } })
    const diagnosis = { status: 'INCONCLUSIVE', sessionId: 22, summary: '缺少触发时的进程数据' }
    mocks.listAlerts
      .mockResolvedValueOnce({ code: 0, data: [row] })
      .mockResolvedValue({ code: 0, data: [{ ...row, diagnosis }] })
    let finish!: () => void
    mocks.diagnoseAlert.mockImplementation(() => new Promise(resolve => {
      finish = () => resolve({ code: 0, data: { status: 'RUNNING', sessionId: null, summary: null } })
    }))
    const wrapper = mountPage()
    await flushPromises()
    const button = wrapper.findAll('button').find(b => b.text() === 'AI 诊断')!
    await button.trigger('click')
    await button.trigger('click')
    expect(mocks.diagnoseAlert).toHaveBeenCalledExactlyOnceWith(1)
    finish()
    await flushPromises()
    expect(wrapper.text()).toContain('证据不足')
    expect(wrapper.text()).toContain('缺少触发时的进程数据')
    expect(wrapper.text()).toContain('查看会话')
    expect(wrapper.findAll('button').some(b => b.text() === '重试')).toBe(true)
    wrapper.unmount()
  })
})

 it('个人普通用户可进入规则页，预置规则只读', async () => {
  useEdition().setPlatformMode('personal')
  mocks.getMe.mockResolvedValue({ code: 0, data: { admin: false } })
  mocks.listAlertRules.mockResolvedValue({ code: 0, data: [
    { id: 1, name: '默认 CPU', metric: 'cpu', comparator: 'gt', threshold: 85, durationCount: 3, scope: 'all', enabled: 1, editable: false },
    { id: 2, name: '我的 CPU', metric: 'cpu', comparator: 'gt', threshold: 80, durationCount: 1, scope: 'hosts', targetIds: '1', enabled: 1, editable: true },
  ] })
  const wrapper = mountPage()
  await flushPromises()
  const tab = wrapper.findAll('button').find(b => b.text() === '告警规则')!
  expect(tab).toBeDefined()
  await tab.trigger('click'); await flushPromises()
  expect(wrapper.text()).toContain('只读')
  expect(wrapper.text()).toContain('我的服务器')
  expect(wrapper.findAll('button').filter(b => b.text() === '编辑')).toHaveLength(1)
  wrapper.unmount()
  useEdition().setPlatformMode('enterprise')
 })

it('规则可以选择 P0，保存的兼容级别仍为 critical', async () => {
  mocks.createAlertRule.mockResolvedValue({code:0})
  const w=mountPage()
  await flushPromises()
  const click=async (text:string) => {
    await w.findAll('button').find(b=>b.text()===text)!.trigger('click')
    await flushPromises()
  }
  await click('告警规则'); await click('新增规则')
  await w.get('[aria-label="事故等级"]').setValue('P0')
  const vm=w.vm as unknown as {submitRule:()=>Promise<void>}
  await vm.submitRule()
  expect(mocks.createAlertRule).toHaveBeenCalledWith(expect.objectContaining({priority:'P0',level:'critical'}))
  w.unmount()
})

it('新增告警规则支持 AI 按主机基线生成并自动填充表单，且可一键交由运维助手评估', async () => {
  mocks.draftAlertRuleWithAi.mockResolvedValue({
    code: 0,
    data: {
      name: 'Debian 12-2 内存高水位告警',
      metric: 'mem',
      comparator: 'ge',
      threshold: 82,
      durationCount: 4,
      priority: 'P1',
      level: 'critical',
      scope: 'hosts',
      targetIds: '1',
      enabled: 1,
      reason: '我的服务器当前内存均值 68%，建议设 82% 连续 4 次作为 P1 预警线。',
      analyzedHosts: 1,
    },
  })
  const w = mountPage()
  await flushPromises()
  await w.findAll('button').find(b => b.text() === '告警规则')!.trigger('click')
  await flushPromises()
  await w.findAll('button').find(b => b.text() === '新增规则')!.trigger('click')
  await flushPromises()

  await w.findAll('button').find(b => b.text() === '按主机基线推荐')!.trigger('click')
  await flushPromises()

  expect(mocks.draftAlertRuleWithAi).toHaveBeenCalled()
  expect(w.text()).toContain('内存使用率 ≥ 82%，连续 4 次采样')
  expect(w.text()).toContain('我的服务器当前内存均值 68%')
  expect(w.text()).toContain('已结合 1 台主机监控基线')

  mocks.draftAlertRuleWithAi.mockRejectedValueOnce(new Error('请求超时'))
  await w.findAll('button').find(b => b.text() === '高负载持续告警')!.trigger('click')
  await flushPromises()
  expect(mocks.draftAlertRuleWithAi).toHaveBeenLastCalledWith(expect.objectContaining({metric:'load1'}), expect.any(AbortSignal))
  expect(w.text()).not.toContain('我的服务器当前内存均值 68%')
  expect(w.text()).toContain('表单保留了生成前的值')
  expect(mocks.createAlertRule).not.toHaveBeenCalled()

  await w.findAll('button').find(b => b.text().includes('交由 AI 评估阈值'))!.trigger('click')
  expect(mocks.routerPush).toHaveBeenCalledWith(expect.objectContaining({ name: 'diagnose' }))
  w.unmount()
})


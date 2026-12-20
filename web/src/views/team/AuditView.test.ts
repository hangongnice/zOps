import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'

/**
 * 审计页「加载失败必须是失败态」的回归。
 *
 * <p>后端故障时若只把异常吞进 `console.error`，表格会照常渲染并显示
 * 「暂无记录」。对**审计页**来说这是最危险的一类问题：它把「读不到」
 * 伪装成「没有」，安全设计从「看得见」变成「看不见还说没有」。
 *
 * <p>页面重构之后（一级 5 个页签、面板日志下再挂 4 个二级页签），
 * 这条规矩必须跟着每一张表走，所以测试改成**逐个面板**验证：
 * 每个面板在接口失败时都要渲染错误块 + 重试，且不能把 axios 的英文原文
 * 直接抛给用户。
 */

const routeState = vi.hoisted(() => ({ query: {} as Record<string, string> }))
vi.mock('vue-router', () => ({
  useRoute: () => routeState,
  useRouter: () => ({ push: vi.fn() }),
}))

const listAudits = vi.fn()
const auditDetailMock = vi.fn()
const queryLoginLogsMock = vi.fn()
const readAiopsLogMock = vi.fn()
const getMySettingMock = vi.fn()
vi.mock('@/api/setting', () => ({ getMySetting: () => getMySettingMock() }))

vi.mock('@/api/audit', () => ({
  listAudits: (...a: unknown[]) => listAudits(...a),
  auditStats: async () => ({
    code: 0,
    data: { total: 0, blocked: 0, operatorRejected: 0, agent: 0, manual: 0 },
  }),
  auditDetail: (...a: unknown[]) => auditDetailMock(...a),
  listAuditSources: async () => ({ code: 0, data: [] }),
  listAuditHosts: async () => ({ code: 0, data: [] }),
  listAuditSessions: async () => ({
    code: 0,
    data: { total: 0, page: 0, size: 20, items: [] },
  }),
  auditSessionDetail: async () => ({ code: 0, data: null }),
}))

vi.mock('@/api/host', () => ({
  listHosts: async () => ({ code: 0, data: [{id:2, name:'业务主机'}] }),
}))

// 这几个面板一挂载就真的发请求，测试环境没人监听那个端口，不 mock 会整文件挂掉
vi.mock('@/api/hostlog', () => ({
  getHostLogs: async () => ({ code: 0, data: { type: 'syslog', lines: 0, text: '' } }),
  getHostLogsParsed: async () => ({
    code: 0,
    data: { type: 'syslog', count: 0, items: [], services: [] },
  }),
}))

vi.mock('@/api/loginlog', () => ({
  queryLoginLogs: (...a: unknown[]) => queryLoginLogsMock(...a),
  listLoginLogs: async () => ({ code: 0, data: [] }),
}))

vi.mock('@/api/panellog', () => ({
  listAiopsLogFiles: async () => ({ code: 0, data: [] }),
  readAiopsLog: (...a: unknown[]) => readAiopsLogMock(...a),
}))

vi.mock('@/api/website', () => ({
  listWebsites: async () => ({ code: 0, data: { sites: [] } }),
  getWebsiteLogs: async () => ({ code: 0, data: { access: [], error: [] } }),
}))

vi.mock('@/api/user', () => ({
  getMe: async () => ({ code: 0, data: { admin: true } }),
}))

vi.mock('@/api/team', () => ({
  getMyTeams: async () => ({ code: 0, data: [] }),
}))

import AuditView from '@/views/team/AuditView.vue'
import AuditOperationsPanel from '@/components/audit/AuditOperationsPanel.vue'
import { useEdition } from '@/composables/useEdition'
import AuditAccessPanel from '@/components/audit/AuditAccessPanel.vue'
import AuditSystemPanel from '@/components/audit/AuditSystemPanel.vue'

const stubs = {
  Teleport: true,
  RouterLink: { props:['to'], template:'<a :href="\'/hosts/\' + to.params.id"><slot /></a>' },
  // el-table 不渲染插槽：本测试只关心表格外的失败态
  'el-table': { template: '<div class="el-table" />' },
  'el-table-column': { template: '<div />' },
  'el-drawer': { template: '<div><slot /></div>' },
  'el-dialog': { props: ['modelValue', 'title'], template: '<section v-if="modelValue" role="dialog"><h2>{{ title }}</h2><slot /></section>' },
  'el-select': { template: '<div><slot /></div>' },
  'el-option': { template: '<div />' },
  'el-input': { template: '<input />' },
}

function mountWithPinia(component: unknown, admin = true) {
  // useAuthStore 的 admin 从 localStorage 初始化，测试里得先写进去；
  // 否则「访问日志」「会话审计」这两个只给管理员的页签不会渲染
  localStorage.setItem('aiops.admin', String(admin))
  localStorage.setItem('aiops.mode', 'enterprise')
  setActivePinia(createPinia())
  return mount(component as never, {
    global: { directives: { loading: {} }, stubs },
  })
}

describe('日志审计页 · 结构', () => {
  beforeEach(() => {
    listAudits.mockReset()
    queryLoginLogsMock.mockReset()
    readAiopsLogMock.mockReset()
    listAudits.mockResolvedValue({ code: 0, data: { items: [], total: 0 } })
    queryLoginLogsMock.mockResolvedValue({ code: 0, data: { total: 0, items: [] } })
    readAiopsLogMock.mockResolvedValue({ code: 0, data: { items: [], total: 0, returned: 0 } })
  })

  it('区分主机的 SSH 登录与面板账号的登录记录', async () => {
    const wrapper = mountWithPinia(AuditView)
    await flushPromises()
    const labels = wrapper.findAll('.p-tab').map((t) => t.text())
    expect(labels).toContain('面板日志')
    expect(labels).toContain('主机日志')
    expect(labels).toContain('SSH 登录')
    expect(labels).toContain('网站日志')
    expect(labels).toContain('会话审计')
    wrapper.unmount()
  })

  it('直达页面后才收到个人版信息，仍须等待共享管理权限才能显示系统日志', async () => {
    const edition = useEdition()
    const initial = edition.edition.value
    edition.setPlatformMode('')
    let grant!: (result: unknown) => void
    getMySettingMock.mockReturnValueOnce(new Promise(resolve => { grant = resolve }))
    const w = mountWithPinia(AuditView, false)
    try {
      edition.setPlatformMode('personal')
      await flushPromises()
      expect(w.text()).not.toContain('系统日志')
      grant({ code:0, data:{ canWriteSharedSettings:true } })
      await flushPromises()
      expect(w.text()).toContain('系统日志')
      edition.setPlatformMode('enterprise')
      await flushPromises()
      expect(w.text()).not.toContain('系统日志')
    } finally {
      w.unmount()
      edition.setPlatformMode(initial)
    }
  })

  it('带 auditId 进入时直接读取并打开目标操作详情', async () => {
    routeState.query = { auditId: '37' }
    auditDetailMock.mockResolvedValue({ code: 0, data: { id: 37, command: 'systemctl status nginx' } })
    const wrapper = mountWithPinia(AuditView)
    await flushPromises()
    expect(auditDetailMock).toHaveBeenCalledWith(37)
    expect(wrapper.text()).toContain('操作详情')
    expect(wrapper.text()).toContain('systemctl status nginx')
    routeState.query = {}
    wrapper.unmount()
  })

  it('默认落在「面板日志 → 操作日志」，并渲染出 4 个二级页签', async () => {
    const wrapper = mountWithPinia(AuditView)
    await flushPromises()
    const labels = wrapper.findAll('.p-tab').map((t) => t.text())
    expect(labels).toContain('操作日志')
    expect(labels).toContain('平台登录')
    expect(labels).toContain('系统日志')
    expect(labels).toContain('任务日志')
    expect(listAudits).toHaveBeenCalled()
    wrapper.unmount()
  })
})

describe('操作记录核对', () => {
  const sample = { id:9, hostId:2, teamId:4, operator:'alice', command:'check service', source:'MANUAL', allowed:true, exitCode:3, createdAt:'2026-11-22T10:00:00Z' }
  it('放行后非零退出显示为执行失败，详情保留输出并关联可访问主机', async () => {
    listAudits.mockResolvedValue({code:0,data:{items:[sample],total:1}})
    auditDetailMock.mockResolvedValue({code:0,data:{...sample,stdout:'started',stderr:'failed to bind'}})
    const w = mountWithPinia(AuditOperationsPanel)
    await flushPromises()
    const row = w.get('tbody tr')
    expect(row.text()).toContain('执行失败（3）')
    expect(row.text()).toContain('业务主机')
    await row.get('button').trigger('click')
    await flushPromises()
    const evidence = w.get('[role=dialog]')
    expect(evidence.text()).toContain('已放行')
    expect(evidence.text()).toContain('failed to bind')
    expect(evidence.get('a').attributes('href')).toBe('/hosts/2')
    w.unmount()
  })
  it('关键词查询空态和清空筛选依据服务器结果，普通用户不可按其他操作者查询', async () => {
    listAudits.mockResolvedValue({code:0,data:{items:[],total:0}})
    const w = mountWithPinia(AuditOperationsPanel, false)
    await flushPromises()
    expect(w.text()).toContain('暂无操作记录')
    expect(w.find('input[aria-label="操作者"]').exists()).toBe(false)
    await w.get('input[aria-label="搜索命令"]').setValue('does-not-exist')
    await w.get('form').trigger('submit')
    await flushPromises()
    expect(w.text()).toContain('无匹配的操作记录')
    expect(listAudits.mock.lastCall?.[0]).toContain('keyword=does-not-exist')
    await w.get('form .link-btn').trigger('click'); await flushPromises()
    expect(w.text()).toContain('暂无操作记录')
    expect(listAudits.mock.lastCall?.[0]).not.toContain('keyword=')
    w.unmount()
  })
  it('迟到的旧详情不会覆盖已选记录，错配记录不渲染', async () => {
    let finish!: (r:unknown) => void
    listAudits.mockResolvedValue({code:0,data:{items:[sample,{...sample,id:10}],total:2}})
    auditDetailMock.mockImplementationOnce(() => new Promise(r => { finish = r }))
      .mockResolvedValueOnce({code:0,data:{...sample,id:10,command:'new evidence'}})
      .mockResolvedValueOnce({code:0,data:{...sample,id:11,command:'wrong evidence'}})
    const w = mountWithPinia(AuditOperationsPanel)
    await flushPromises()
    const rows = w.findAll('tbody tr button')
    await rows[0]!.trigger('click'); await rows[1]!.trigger('click')
    finish({code:0,data:{...sample,command:'stale evidence'}}); await flushPromises()
    expect(w.get('[role=dialog]').text()).toContain('new evidence')
    expect(w.text()).not.toContain('stale evidence')
    await rows[0]!.trigger('click'); await flushPromises()
    expect(w.get('[role=dialog]').text()).toContain('读取操作详情失败')
    expect(w.text()).not.toContain('wrong evidence')
    w.unmount()
  })
})

describe('操作日志 · 加载失败必须是失败态', () => {
  beforeEach(() => {
    listAudits.mockReset()
    routeState.query = {}
  })

  it.each(['Failed to fetch', 'Network Error', 'timeout of 15000ms exceeded'])('接口失败时保留重试，隐藏底层异常 %s', async message => {
    listAudits.mockRejectedValue(new Error(message))
    const wrapper = mountWithPinia(AuditOperationsPanel)
    await flushPromises()

    const err = wrapper.find('[role="alert"]')
    expect(err.exists(), '失败时必须渲染错误块，否则用户会以为「没有记录」').toBe(true)
    expect(err.text(), '不能把 axios 的英文原文抛给用户').not.toContain(message)
    expect(err.text(), '必须给一条重试出路').toContain('重试')
    wrapper.unmount()
  })

  it('业务码非 0 时也走失败态，并显示后端给的原因', async () => {
    listAudits.mockResolvedValue({ code: 500, message: '数据库不可用' })
    const wrapper = mountWithPinia(AuditOperationsPanel)
    await flushPromises()

    const err = wrapper.find('[role="alert"]')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain('数据库不可用')
    wrapper.unmount()
  })

  it('正常返回时不出现错误块', async () => {
    listAudits.mockResolvedValue({ code: 0, data: { items: [], total: 0 } })
    const wrapper = mountWithPinia(AuditOperationsPanel)
    await flushPromises()

    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    wrapper.unmount()
  })
})

describe('访问日志 / 系统日志 · 同样不许把失败伪装成空', () => {
  beforeEach(() => {
    queryLoginLogsMock.mockReset()
    readAiopsLogMock.mockReset()
  })

  it('访问日志接口失败时给错误块与重试', async () => {
    queryLoginLogsMock.mockRejectedValue(new Error('Failed to fetch'))
    const wrapper = mountWithPinia(AuditAccessPanel)
    await flushPromises()

    const err = wrapper.find('[role="alert"]')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain('重试')
    wrapper.unmount()
  })

  it('系统日志接口失败时给错误块与重试', async () => {
    readAiopsLogMock.mockRejectedValue(new Error('Failed to fetch'))
    const wrapper = mountWithPinia(AuditSystemPanel)
    await flushPromises()

    const err = wrapper.find('[role="alert"]')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain('重试')
    wrapper.unmount()
  })
})

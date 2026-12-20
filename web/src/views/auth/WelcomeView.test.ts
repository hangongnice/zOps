import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'

const push = vi.fn()
const replace = vi.fn()
const listHosts = vi.fn()
const listSessions = vi.fn()
const getMyLlmConfig = vi.fn()
const getRegistrationOnboarding = vi.fn()
const getMe = vi.fn()
const getTeamOverview = vi.fn()
const getFreeLlmConfig = vi.fn()

vi.mock('vue-router', () => ({ useRouter: () => ({ push, replace }) }))
vi.mock('@/api/host', () => ({ listHosts: () => listHosts() }))
vi.mock('@/api/agent', () => ({ listSessions: () => listSessions() }))
vi.mock('@/api/llm', () => ({ getMyLlmConfig: () => getMyLlmConfig(), getFreeLlmConfig: () => getFreeLlmConfig() }))
vi.mock('@/api/user', () => ({ getMe: () => getMe() }))
vi.mock('@/api/team', () => ({ getTeamOverview: () => getTeamOverview() }))
vi.mock('@/api/registration', () => ({ getRegistrationOnboarding: () => getRegistrationOnboarding() }))

import WelcomeView from '@/views/auth/WelcomeView.vue'
import { useEdition } from '@/composables/useEdition'
import { welcomeHidden } from '@/utils/welcomePreference'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { takeResourceChat } from '@/utils/resourceChat'

it('等待版别确定后显示对应引导，延后确定的团队版也会读取入组状态', async () => {
  const mode = useEdition()
  mode.setPlatformMode('')
  listHosts.mockResolvedValue({code:0,data:[]})
  listSessions.mockResolvedValue({code:0,data:[]})
  getMyLlmConfig.mockResolvedValue({code:0,data:{hasKey:false}})
  getRegistrationOnboarding.mockResolvedValue({code:0,data:{pendingTeam:'验收组'}})
  const page = mount(WelcomeView)
  try {
    await flushPromises()
    expect(page.text()).not.toContain('团队版引导')
    expect(page.find('.check-go').exists()).toBe(false)
    mode.setPlatformMode('enterprise')
    await flushPromises()
    expect(page.text()).toContain('团队版引导')
    expect(page.text()).toContain('验收组')
    mode.setPlatformMode('personal')
    await flushPromises()
    expect(page.text()).toContain('个人版引导')
    expect(page.text()).not.toContain('验收组')
  } finally {
    page.unmount()
    mode.setPlatformMode('personal')
  }
})

function rows(wrapper: ReturnType<typeof mount>) {
  return wrapper.findAll('.check-row').map((r) => r.text())
}

beforeEach(() => {
  push.mockReset()
  listHosts.mockReset()
  listSessions.mockReset()
  getMyLlmConfig.mockReset()
  getRegistrationOnboarding.mockReset().mockResolvedValue({ code: 0, data: { required: false, teams: [], pendingTeam: null } })
  getMe.mockReset().mockResolvedValue({ code: 0, data: { admin: false } })
  getTeamOverview.mockReset().mockResolvedValue({ code: 0, data: { teams: [], teamCount: 0 } })
  getFreeLlmConfig.mockReset().mockResolvedValue({ code: 0, data: { config: { enabled: false, configured: false } } })
  useEdition().setPlatformMode('personal')
})

describe('新手引导 · 准备清单', () => {
  it('可以预览后续步骤与排查说明，前置条件未满足时先引导接入主机', async () => {
    listHosts.mockResolvedValue({ code: 0, data: [] })
    listSessions.mockResolvedValue({ code: 0, data: [] })
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: false } })
    const page = mount(WelcomeView)
    await flushPromises()
    await page.findAll('.step-select')[3].trigger('click')
    expect(page.get('#detail-title').text()).toBe('发起首次诊断')
    expect(page.get('details').text()).toContain('额度')
    await page.get('.check-go').trigger('click')
    expect(page.get('#detail-title').text()).toContain('Linux')
    expect(push).not.toHaveBeenCalled()
    expect(getRegistrationOnboarding).not.toHaveBeenCalled()
    expect(getTeamOverview).not.toHaveBeenCalled()
    page.unmount()
  })

  it('首诊只能选择已验证主机，示例以草稿交给助手，不会自动发送', async () => {
    listHosts.mockResolvedValue({ code: 0, data: [
      {id: 2, name: '未验证'}, {id: 3, name: '甲', sshVerifiedAt: '2026-12-11'},
      {id: 4, name: '乙', sshVerifiedAt: '2026-12-11'},
    ] })
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: true } })
    listSessions.mockResolvedValue({ code: 0, data: [{roundCount: 0}] })
    const page = mount(WelcomeView)
    await flushPromises()
    expect(page.get('select').text()).not.toContain('未验证')
    await page.get('select').setValue('4')
    await page.get('.check-go').trigger('click')
    const route = push.mock.calls[0][0]
    expect(route.name).toBe('diagnose')
    expect(takeResourceChat(route.query.resource)).toMatchObject({
      target: { hostId: 4 }, prompt: expect.stringContaining('只读'), start: false,
    })
    page.unmount()
  })

  it('团队身份读取失败不猜测角色，不使用个人配置；恢复后再展示管理入口', async () => {
    useEdition().setPlatformMode('enterprise')
    getMe.mockRejectedValueOnce(new Error('offline')).mockResolvedValue({code: 0, data: {admin: true}})
    listHosts.mockResolvedValue({ code: 0, data: [] })
    const page = mount(WelcomeView)
    await flushPromises()
    expect(page.get('[role="alert"]').text()).toContain('账号角色')
    expect(page.find('.check-go').exists()).toBe(false)
    expect(getMyLlmConfig).not.toHaveBeenCalled()
    await page.get('button').trigger('click')
    await flushPromises()
    expect(page.text()).toContain('平台管理员')
    expect(getFreeLlmConfig).toHaveBeenCalledOnce()
    expect(listSessions).not.toHaveBeenCalled()
    page.unmount()
  })

  it('审核中可先配置模型，批准后重新检查更新任务，添加主机限定当前团队', async () => {
    useEdition().setPlatformMode('enterprise')
    getRegistrationOnboarding.mockResolvedValueOnce({code: 0, data: {required:false, pendingTeam:'网络组', teams:[]}})
    listHosts.mockResolvedValue({ code: 0, data: [] })
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: false } })
    listSessions.mockResolvedValue({ code: 0, data: [] })
    const page = mount(WelcomeView)
    try {
      await flushPromises()
      expect(page.get('.pending').text()).toContain('审核中')
      expect(page.text()).toContain('网络组')
      await page.get('.detail-actions .guide-link').trigger('click')
      expect(page.get('#detail-title').text()).toContain('模型')
      await page.get('.check-go').trigger('click')
      expect(push).toHaveBeenCalledWith({name: 'model-settings'})
      getTeamOverview.mockResolvedValue({code: 0, data: {teams:[{id:8,name:'网络组',myRole:'OPERATOR',memberCount:2}]}})
      await page.get('.refresh').trigger('click')
      await flushPromises()
      expect(page.find('.pending').exists()).toBe(false)
      expect(rows(page)[0]).toContain('已完成')
      expect(page.text()).not.toContain('邀请成员入组')
      await page.get('.check-go').trigger('click')
      expect(useActiveTeam().activeTeamId.value).toBe(8)
      expect(push).toHaveBeenLastCalledWith({name:'hosts', query:{scope:'team',action:'add'}})
    } finally { page.unmount(); useActiveTeam().setActiveTeam(null) }
  })

  it('按当前组核对权限与主机；只读成员没有操作任务，换到组长后不串用验证记录', async () => {
    useEdition().setPlatformMode('enterprise')
    const { setActiveTeam } = useActiveTeam()
    setActiveTeam(8)
    getTeamOverview.mockResolvedValue({code: 0, data: {teams:[
      {id:7,name:'机房组',myRole:'ADMIN',memberCount:1},
      {id:8,name:'网络组',myRole:'READONLY',memberCount:2},
    ]}})
    listHosts.mockResolvedValue({code: 0, data: [{id:1,teamId:8,sshVerifiedAt:'2026-12-12'}]})
    getMyLlmConfig.mockResolvedValue({code: 0, data: {hasKey:false}})
    listSessions.mockResolvedValue({code:0,data:[]})
    const page = mount(WelcomeView)
    try {
      await flushPromises()
      expect(rows(page)).toHaveLength(2)
      expect(page.text()).toContain('只读成员')
      expect(page.text()).not.toContain('发起首次诊断')
      await page.get('.enter-workspace').trigger('click')
      expect(push).toHaveBeenLastCalledWith({name: 'team-overview'})
      setActiveTeam(7)
      await flushPromises()
      expect(rows(page)[1]).toContain('邀请成员入组未完成')
      expect(rows(page)[2]).toContain('共享主机未完成')
      expect(rows(page)[3]).toContain('连通验证未完成')
      expect(page.text()).toContain('机房组')
    } finally { page.unmount(); setActiveTeam(null) }
  })

  it('切换版别忽略旧请求，空数据不能冒充主机为空或没有诊断', async () => {
    let resolve!: (value: unknown) => void
    listHosts.mockReturnValueOnce(new Promise(done => { resolve = done })).mockResolvedValue({code:0,data:null})
    getMyLlmConfig.mockResolvedValue({ code: 0, data: {hasKey:true} })
    listSessions.mockResolvedValue({code:0,data:null})
    const page = mount(WelcomeView)
    await flushPromises()
    useEdition().setPlatformMode('enterprise')
    await flushPromises()
    resolve({code:0,data:[{id:99,sshVerifiedAt:'2026-12-11'}]})
    await flushPromises()
    expect(page.text()).toContain('团队版引导')
    expect(rows(page)[1]).toContain('暂时无法确认')
    expect(rows(page).at(-1)).toContain('暂时无法确认')
    page.unmount()
  })

  it('直接展示实际待办，不再让下一步切换功能介绍', async () => {
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: false } })
    listHosts.mockResolvedValue({ code: 0, data: [] }); listSessions.mockResolvedValue({ code: 0, data: [] })
    const w = mount(WelcomeView); await flushPromises()
    expect(w.find('[role="tablist"]').exists()).toBe(false)
    expect(w.text()).toContain('开始使用智维')
    expect(w.findAll('button').some(b => b.text() === '下一步')).toBe(false)
    expect(w.find('.check-go').exists()).toBe(true)
    w.unmount()
  })
  it('团队平台管理员先建组与邀请，模型状态读取平台配置而非个人凭据', async () => {
    useEdition().setPlatformMode('enterprise')
    getMe.mockResolvedValue({ code: 0, data: { admin: true } })
    listHosts.mockResolvedValue({ code: 0, data: [] }); listSessions.mockResolvedValue({ code: 0, data: [] })
    const w = mount(WelcomeView); await flushPromises()
    expect(rows(w)[0]).toContain('创建运维组')
    expect(rows(w)[1]).toContain('邀请成员入组')
    expect(rows(w).some(t => t.includes('平台模型'))).toBe(true)
    expect(getFreeLlmConfig).toHaveBeenCalled()
    expect(getMyLlmConfig).not.toHaveBeenCalled()
    await w.get('.check-go').trigger('click')
    expect(push).toHaveBeenCalledWith({ name: 'teams' })
    w.unmount()
  })
  it('团队清单不把个人主机或待接受邀请当作共享资源和实际成员', async () => {
    useEdition().setPlatformMode('enterprise')
    getTeamOverview.mockResolvedValue({ code: 0, data: { teamCount: 1, teams: [{ id: 1, myRole: 'ADMIN', memberCount: 1 }] } })
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: true } })
    listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, teamId: null, sshVerifiedAt: '2026-12-11T05:00:00Z' }] })
    listSessions.mockResolvedValue({ code: 0, data: [] })
    const w = mount(WelcomeView); await flushPromises()
    expect(rows(w).find(t => t.includes('邀请成员入组'))).toContain('未完成')
    expect(rows(w).find(t => t.includes('共享主机'))).toContain('未完成')
    expect(rows(w).find(t => t.includes('连通验证'))).toContain('未完成')
    w.unmount()
  })
  it('本次跳过不改偏好，关闭后手动重开可恢复', async () => {
    localStorage.setItem('aiops.username', 'guide-user')
    listHosts.mockResolvedValue({code:0,data:[]})
    listSessions.mockResolvedValue({code:0,data:[]})
    getMyLlmConfig.mockResolvedValue({code:0,data:{hasKey:false}})
    const wrapper = mount(WelcomeView)
    await flushPromises()
    await wrapper.get('.skip:not(.welcome-preference)').trigger('click')
    expect(welcomeHidden()).toBe(false)
    await wrapper.get('.welcome-preference').trigger('click')
    expect(welcomeHidden()).toBe(true)
    expect(replace).toHaveBeenCalledWith({name:'overview'})
    wrapper.unmount()
    const reopened = mount(WelcomeView)
    await flushPromises()
    expect(reopened.get('.welcome-preference').text()).toBe('恢复快速上手入口')
    await reopened.get('.welcome-preference').trigger('click')
    expect(welcomeHidden()).toBe(false)
    reopened.unmount()
    localStorage.removeItem('aiops.username')
  })
  it('什么都没配时四项都是未完成，并给出直达按钮', async () => {
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: false } })
    listHosts.mockResolvedValue({ code: 0, data: [] })
    listSessions.mockResolvedValue({ code: 0, data: [] })

    const wrapper = mount(WelcomeView)
    await flushPromises()

    expect(rows(wrapper).every((t) => t.includes('未完成'))).toBe(true)
    expect(wrapper.findAll('.check-go')).toHaveLength(1)

    await wrapper.findAll('.check-go')[0].trigger('click')
    expect(push).toHaveBeenCalledWith({ name: 'hosts', query: { action: 'add' } })
  })

  it('配好模型、有主机并测过连通、跑过诊断时全部已完成', async () => {
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: true } })
    listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, hostKeyFp: 'SHA256:abc', sshVerifiedAt: '2026-12-11T05:00:00Z' }] })
    listSessions.mockResolvedValue({ code: 0, data: [{ id: 9, roundCount: 3 }] })

    const wrapper = mount(WelcomeView)
    await flushPromises()

    expect(rows(wrapper).every((t) => t.includes('已完成'))).toBe(true)
    expect(wrapper.find('.check-go').exists()).toBe(false)
  })

  it('用平台免费模型也算模型可用', async () => {
    getMyLlmConfig.mockResolvedValue({
      code: 0,
      data: { hasKey: false, freeModel: { usingFree: true } },
    })
    listHosts.mockResolvedValue({ code: 0, data: [] })
    listSessions.mockResolvedValue({ code: 0, data: [] })

    const wrapper = mount(WelcomeView)
    await flushPromises()

    expect(rows(wrapper)[2]).toContain('已完成')
    expect(rows(wrapper)[2]).toContain('连通性需测试')
    expect(wrapper.text()).toContain('可能消耗额度')
    await wrapper.get('.check-row .check-test').trigger('click')
    expect(push).toHaveBeenCalledWith({ name: 'model-settings' })
  })

  it('有主机但没测过连通：主机已添加、连通未完成', async () => {
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: true } })
    listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, hostKeyFp: null }] })
    listSessions.mockResolvedValue({ code: 0, data: [] })

    const wrapper = mount(WelcomeView)
    await flushPromises()

    const r = rows(wrapper)
    expect(r[0]).toContain('已完成')
    expect(r[1]).toContain('未完成')
  })

  it('仅有指纹不算完成 SSH 认证', async () => {
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: true } })
    listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, hostKeyFp: 'SHA256:abc' }] })
    listSessions.mockResolvedValue({ code: 0, data: [] })
    const wrapper = mount(WelcomeView)
    await flushPromises()
    expect(rows(wrapper)[0]).toContain('已完成')
    expect(rows(wrapper)[1]).toContain('未完成')
    wrapper.unmount()
  })

  it.each(['认证失败', '连接配置变更'])('%s清空验证时间后重新检查恢复未完成', async () => {
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: true } })
    listSessions.mockResolvedValue({ code: 0, data: [] })
    listHosts.mockResolvedValueOnce({ code: 0, data: [{ id: 1, hostKeyFp: 'SHA256:abc', sshVerifiedAt: '2026-12-11T05:00:00Z' }] })
      .mockResolvedValueOnce({ code: 0, data: [{ id: 1, hostKeyFp: 'SHA256:abc', sshVerifiedAt: null }] })
    const wrapper = mount(WelcomeView)
    await flushPromises()
    expect(rows(wrapper)[1]).toContain('已完成')
    const refresh = wrapper.findAll('button').find((button) => button.text() === '重新检查')!
    await refresh.trigger('click')
    await flushPromises()
    expect(rows(wrapper)[1]).toContain('未完成')
    wrapper.unmount()
  })

  it('主机接口拒绝时连通状态无法确认', async () => {
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: true } })
    listHosts.mockRejectedValue(new Error('offline'))
    listSessions.mockResolvedValue({ code: 0, data: [] })
    const wrapper = mount(WelcomeView)
    await flushPromises()
    expect(rows(wrapper)[0]).toContain('暂时无法确认')
    expect(rows(wrapper)[1]).toContain('暂时无法确认')
    wrapper.unmount()
  })

  it('接口失败时显示「暂时无法确认」，不冒充已完成或未完成', async () => {
    getMyLlmConfig.mockRejectedValue(new Error('boom'))
    listHosts.mockResolvedValue({ code: 500, message: '服务不可用' })
    listSessions.mockResolvedValue({ code: 0, data: [] })

    const wrapper = mount(WelcomeView)
    await flushPromises()

    const r = rows(wrapper)
    expect(r[0]).toContain('暂时无法确认')
    expect(r[1]).toContain('暂时无法确认')
    expect(r[2]).toContain('暂时无法确认')
    expect(r[3]).toContain('未完成')
  })

  it('模型接口返回空数据时显示无法确认', async () => {
    getMyLlmConfig.mockResolvedValue({ code: 0, data: null })
    listHosts.mockResolvedValue({ code: 0, data: [] })
    listSessions.mockResolvedValue({ code: 0, data: [] })
    const wrapper = mount(WelcomeView)
    await flushPromises()
    expect(rows(wrapper)[2]).toContain('暂时无法确认')
  })

  it('展示统一页头与可视化完成进度条，全部完成时进度为 100%', async () => {
    getMyLlmConfig.mockResolvedValue({ code: 0, data: { hasKey: true } })
    listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, hostKeyFp: 'SHA256:abc', sshVerifiedAt: '2026-12-11T05:00:00Z' }] })
    listSessions.mockResolvedValue({ code: 0, data: [] })
    const w = mount(WelcomeView)
    await flushPromises()
    expect(w.get('h1').text()).toBe('开始使用智维')
    expect(w.get('[role="progressbar"]').attributes('aria-valuenow')).toBe('75')
    w.unmount()

    listSessions.mockResolvedValue({ code: 0, data: [{ id: 1, roundCount: 2 }] })
    const done = mount(WelcomeView)
    await flushPromises()
    expect(done.get('[role="progressbar"]').attributes('aria-valuenow')).toBe('100')
    expect(done.find('.checklist-progress-fill.done').exists()).toBe(true)
    done.unmount()
  })
})

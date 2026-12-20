import { describe, it, expect, vi, beforeEach } from 'vitest'
import { ref } from 'vue'
import { mount, flushPromises } from '@vue/test-utils'
import TeamOverviewView from '@/views/team/TeamOverviewView.vue'
import { takeResourceChat } from '@/utils/resourceChat'
const mocks = vi.hoisted(() => ({ push: vi.fn(), hosts: vi.fn(), approvals: vi.fn(), detail: vi.fn(), active: null as unknown }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }) }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ username: 'member', nickname: '同名', owner: false }) }))
vi.mock('@/api/http', () => ({ toErrorText: (e: Error) => e.message }))
vi.mock('@/composables/useActiveTeam', () => ({ useActiveTeam: () => ({ activeTeamId: mocks.active, setActiveTeam: (id: number) => { (mocks.active as { value: number }).value = id } }) }))
vi.mock('@/composables/useResourceLock', () => ({ useResourceLocks: () => ({ getLockInfo: () => null, locks: ref(new Map()), checkLocks: vi.fn() }) }))
vi.mock('@/api/host', () => ({ listHosts: mocks.hosts }))
vi.mock('@/api/approval', () => ({ listApprovals: mocks.approvals }))
vi.mock('@/api/team', () => ({
  getMyTeams: async () => ({ code: 0, data: [{ id: 1, name: '甲团队', myRole: 'READONLY' }, { id: 2, name: '乙团队', myRole: 'OPERATOR' }] }),
  getTeamDetail: mocks.detail,
  getTeamOverview: async () => ({ code: 0, data: { onlineCount: 5, teams: [{ id: 1, memberCount: 2, recentLoginCount: 1 }, { id: 2, memberCount: 3, recentLoginCount: 2 }] } }),
}))
const render = () => mount(TeamOverviewView, { global: { directives: { loading: () => {} }, stubs: {
  TeamHandoffPanel: true,
  'el-select': { template: '<select><slot/></select>' }, 'el-option': true, 'el-button': { template: '<button><slot/></button>' }, 'el-tag': true,
} } })
beforeEach(() => {
  mocks.active = ref(1)
  mocks.push.mockReset()
  mocks.hosts.mockResolvedValue({code:0,data:[]})
  vi.clearAllMocks()
  mocks.approvals.mockImplementation(async (id: number) => ({ code: 0, data: [{ id, teamId: id, status: 'PENDING', applicant: 'member', hostName: id === 1 ? '甲主机' : '乙主机', command: 'test', createdAt: '' }] }))
  mocks.detail.mockImplementation(async (id: number) => ({ code: 0, data: { id, members: [{ username: 'other', nickname: '同名', role: 'ADMIN' }, { username: 'member', nickname: '同名', role: id === 1 ? 'READONLY' : 'OPERATOR' }] } }))
})
describe('团队总览作用域', () => {
  it('同昵称不影响角色，登录比例使用当前团队人数', async () => {
    const wrapper = render(); await flushPromises()
    expect(wrapper.text()).toContain('只读成员')
    expect(wrapper.get('.to-kpi.is-violet strong').text()).toMatch(/1\s*\/\s*2\s*人/)
    expect(wrapper.text()).not.toContain('数据每 20 秒自动刷新')
  })
  it('切换团队先清旧审批，迟到响应不能覆盖新团队', async () => {
    let oldResolve!: (r: unknown) => void
    mocks.approvals.mockImplementationOnce(() => new Promise(resolve => { oldResolve = resolve }))
    const wrapper = render(); await flushPromises()
    ;(mocks.active as { value: number }).value = 2
    await flushPromises()
    expect(mocks.approvals).toHaveBeenCalledWith(2)
    expect(wrapper.text()).not.toContain('甲主机')
    oldResolve({ code: 0, data: [{ id: 1, teamId: 1, applicant: 'member', hostName: '旧甲主机', command: 'test', status: 'PENDING' }] })
    await flushPromises()
    expect(wrapper.text()).not.toContain('旧甲主机')
    expect(wrapper.text()).toContain('乙主机')
  })
})

it('切换团队后只允许在目标主机上准备排查，不能扩成全量主机或自动发起请求', async () => {
  mocks.hosts.mockResolvedValue({code:0,data:[{id:7,name:'甲',teamId:1},{id:8,name:'乙',teamId:2},{id:9,name:'丙',teamId:2},{id:10,name:'私有',teamId:null}]})
  const wrapper = render()
  await flushPromises()
  expect(wrapper.findAll('button').some(b=>b.text()==='排查')).toBe(false)
  ;(mocks.active as {value:number}).value = 2
  await flushPromises()
  const links = wrapper.findAll('button').filter(b=>b.text()==='排查')
  expect(links).toHaveLength(2)
  await links[0]!.trigger('click')
  const draft = takeResourceChat(mocks.push.mock.calls[0]![0].query.resource)
  expect(draft?.target).toEqual({hostId:8})
  expect(draft?.start).toBe(false)
  expect(wrapper.text()).not.toContain('私有')
  await wrapper.get('.to-kpi.is-green').trigger('click')
  expect(mocks.push).toHaveBeenLastCalledWith({name:'hosts',query:{scope:'team'}})
  wrapper.unmount()
})

it('只读成员可查看主机审计，锁状态未返回前显示待确认，并保留待审命令入口', async () => {
  mocks.hosts.mockResolvedValue({ code: 0, data: [{ id: 7, teamId: 1, name: '网关', status: 'offline' }] })
  const w = render()
  await flushPromises()
  expect(w.get('.host-line.duty-row').text()).toContain('离线')
  expect(w.get('.host-line.duty-row').text()).toContain('待确认')
  expect(w.text()).not.toContain('未占用')
  expect(w.text()).not.toContain('团队知识库')
  expect(w.get('.to-kpi.is-violet').text()).toContain('近 15 分钟登录')
  await w.get('.host-actions button').trigger('click')
  expect(mocks.push).toHaveBeenLastCalledWith({ name: 'audit', query: { hostId: '7' } })
  await w.get('.pending-row button').trigger('click')
  expect(mocks.push).toHaveBeenLastCalledWith({ name: 'approvals', query: { approval: '1' } })
  w.unmount()
})

it('待审批队列与高危统计只包含当前角色可见的待审命令', async () => {
  mocks.active = ref(2)
  mocks.approvals.mockResolvedValue({ code: 0, data: [
    { id: 1, applicant: 'member', status: 'PENDING', hostName: '我的网关', risk: 'HIGH' },
    { id: 2, applicant: 'other', status: 'PENDING', hostName: '其他网关', risk: 'HIGH' },
    { id: 3, applicant: 'member', status: 'APPROVED', hostName: '已完成', risk: 'HIGH' },
  ] })
  const w = render()
  await flushPromises()
  expect(w.findAll('.pending-row')).toHaveLength(1)
  expect(w.get('.pending-row').text()).toContain('我的网关')
  expect(w.get('.to-kpi:nth-child(2)').text()).toContain('1 条高危命令')
  await w.get('.duty-shortcuts button').trigger('click')
  expect(mocks.push).toHaveBeenLastCalledWith({ name: 'script-library', query: { scope: 'team' } })
  w.unmount()
})

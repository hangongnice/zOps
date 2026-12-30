vi.mock('@/api/monitor', () => ({getMonitorSummary: async () => ({code:0,data:{hosts:[]}})}))
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createMemoryHistory, RouterView, type Router } from 'vue-router'
import { defineComponent, h, KeepAlive } from 'vue'
import { useEdition } from '@/composables/useEdition'
import { faultReviewDraft, k8sCaseChat, resourceChat } from '@/utils/resourceChat'

/**
 * 诊断台「带 query 进入」的测试。
 *
 * <p>从总览点「继续 →」(`/diagnose?session=9`)、点某台主机 (`/diagnose?host=2`)、
 * 侧栏点「新建会话」(`/diagnose?new=...`) 进入诊断台时，处理 query 的时机必须正确：
 * 加载历史、建立 SSE、更新目标标签。
 *
 * <p>`watch(() => route.query, cb)` 需要 `immediate: true`，`onMounted` 也要读 query。
 * 跨路由进入时组件是**全新挂载**，watcher 建立时 query 已存在、之后不再变化，
 * 不加 immediate 回调永不触发。
 *
 * <p>这里**必须用真实 vue-router**（`createMemoryHistory`）：先 `push('/overview')`，
 * 再 `push('/diagnose?host=2')`，然后挂载 —— 以复现真实的跨路由挂载时序。
 * mock 的 route 对象会抹平「watcher 建立时 query 已存在」这个时序。
 */

const listHosts = vi.fn()
const caseDetails = vi.fn()
vi.mock('@/api/k8s', () => ({ getCase: (...args: unknown[]) => caseDetails(...args) }))
const groupChoices = vi.fn()
const chatRequest = vi.fn()
const messageBoxMock = vi.hoisted(() => ({
  confirm: vi.fn((..._args: unknown[]) => Promise.resolve('confirm')),
  alert: vi.fn((..._args: unknown[]) => Promise.resolve('confirm')),
  prompt: vi.fn((..._args: unknown[]) => Promise.resolve({ value: '测试自动化部署' })),
}))
const remediateReportMock = vi.fn()
const cancelChatMock = vi.fn()
const approveMock = vi.fn()
const autoChooseMock = vi.fn()
const getSession = vi.fn()
const createSession = vi.fn()
const listSessions = vi.fn()
const tryLock = vi.fn()
const unlock = vi.fn()
const getDeployStatusMock = vi.fn()
const getMySetting = vi.fn()
const updateMyApprovalMode = vi.fn()
const submitFullAutoAccessRequest = vi.fn()
const cancelFullAutoAccessRequest = vi.fn()
const getFileVersions = vi.fn()
const updateSetting = vi.fn()
const getMe = vi.fn()
const modelConfig = vi.fn()
const setSearch = vi.fn()

vi.mock('@/api/host', () => ({
  listHosts: () => listHosts(),
}))

// 弹窗替身：确认框直接放行，避免真实 ElMessageBox 在 jsdom 里挂起
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: Object.assign(() => {}, {
    success: () => {},
    warning: () => {},
    info: () => {},
    error: () => {},
    closeAll: () => {},
  }),
  ElMessageBox: messageBoxMock,
  installElementPlus: () => {},
}))

vi.mock('@/api/hostGroup', () => ({
  listHostGroups: () => groupChoices(),
}))

// 顶栏工作区选择器在挂载时加载列表；测试不能落到真实 localhost 网络。
vi.mock('@/api/workspace', () => ({
  listWorkspaces: async () => ({ code: 0, data: [] }),
  createWorkspace: vi.fn(), renameWorkspace: vi.fn(), deleteWorkspace: vi.fn(),
}))

vi.mock('@/api/agent', () => ({
  remediateReport: (...args: unknown[]) => remediateReportMock(...args),
  listSessions: () => listSessions(),
  getSession: (id: number) => getSession(id),
  getPendingApproval: async () => ({ code: 0, data: null }),
  createSession: (
    hostId: number | null,
    groupId?: number | null,
    taskMode?: string,
    collabMode?: string,
    workspaceId?: number | null,
    materialSource?: unknown,
  ) => createSession(hostId, groupId, taskMode, collabMode, ...(materialSource ? [workspaceId, materialSource] : [])),
  chat: (...args: unknown[]) => chatRequest(...args),
  approve: (...args: unknown[]) => approveMock(...args),
  cancelChat: (...args: unknown[]) => cancelChatMock(...args),
  autoChoose: (...args: unknown[]) => autoChooseMock(...args),
  // 建流前先换一次性 ticket（生产实现见 DiagnoseView.subscribe）
  streamTicket: async () => ({ code: 0, data: { ticket: 't-' + Math.random(), expiresIn: 60 } }),
}))

vi.mock('@/api/collaboration', () => ({
  tryLock: (...args: unknown[]) => tryLock(...args),
  unlock: (...args: unknown[]) => unlock(...args),
}))

vi.mock('@/api/deploy', () => ({
  getDeployStatus: () => getDeployStatusMock(),
  requestDeployGrant: async () => ({ code: 0, data: null }),
}))

vi.mock('@/api/setting', () => ({
  getMySetting: () => getMySetting(),
  checkFileProtection: async () => ({ code: 0, data: { ready: true } }),
  updateMyApprovalMode: (m: string) => updateMyApprovalMode(m),
  submitFullAutoAccessRequest: (reason: string, hours?: number | null) =>
    submitFullAutoAccessRequest(reason, hours),
  cancelFullAutoAccessRequest: (id: number) => cancelFullAutoAccessRequest(id),
  updateSetting: (b: unknown) => updateSetting(b),
}))

vi.mock('@/api/fileVersion', () => ({
  getFileVersions: (hostId: number) => getFileVersions(hostId),
}))

vi.mock('@/api/llm', () => ({
  getMyLlmConfig: () => modelConfig(),
  setMyWebSearch: (enabled: boolean) => setSearch(enabled),
  listMyLlmModels: async () => ({ code: 0, data: { ok: true, models: [] } }),
  updateMyLlmConfig: async () => ({ code: 0, data: { model: 'test-model' } }),
}))

vi.mock('@/api/user', () => ({
  getMe: () => getMe(),
}))

// 诊断台挂载时会拉专家名片；不模拟的话请求会落到真实网络（连本机 3000 端口被拒）
vi.mock('@/api/panel', () => ({
  listPanelRoles: async () => ({
    code: 0,
    data: [
      {
        key: 'container',
        name: '容器运维工程师',
        description: '容器方向',
        taskMode: 'DIAGNOSE',
        color: '#06b6d4',
        model: '',
        maxTurns: 2,
        tools: ['check'],
        disallowedTools: [],
        prompt: '',
      },
    ],
  }),
}))

vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({ token: 'test-token' }),
  onAuthRevoked: vi.fn(),
}))

// EventSource 替身：统计「建了几条连接」，并记录监听器以便测试派发事件
class FakeEventSource {
  static instances: FakeEventSource[] = []
  static readonly CLOSED = 2
  readyState = 0
  onerror: ((e: unknown) => void) | null = null
  onopen: ((e: unknown) => void) | null = null
  listeners: Record<string, ((e: unknown) => void)[]> = {}
  constructor(public url: string) {
    FakeEventSource.instances.push(this)
  }
  addEventListener(name: string, fn: (e: unknown) => void) {
    ;(this.listeners[name] ??= []).push(fn)
  }
  close() {
    this.readyState = FakeEventSource.CLOSED
  }
}

import DiagnoseView from '@/views/agent/DiagnoseView.vue'
import PermissionModePicker from '@/components/PermissionModePicker.vue'
import * as exportReportUtils from '@/utils/exportReport'

const HOSTS = [
  { id: 1, name: '云靶机A', host: 'a.example.com', port: 2200, username: 'root', osDesc: null },
  { id: 2, name: '云靶机B', host: 'b.example.com', port: 2300, username: 'root', osDesc: null },
]

const Blank = defineComponent({ render: () => h('div') })

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>(done => { resolve = done })
  return { promise, resolve }
}

async function makeRouter(initial: string): Promise<Router> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: Blank },
      { path: '/model-settings', name: 'model-settings', component: Blank },
      { path: '/overview', name: 'overview', component: Blank },
      { path: '/diagnose', name: 'diagnose', component: DiagnoseView },
      { path: '/disks', name: 'disks', component: Blank },
      { path: '/k8s', name: 'k8s', component: Blank },
      { path: '/memory', name: 'memory', component: Blank },
    ],
  })
  await router.push(initial)
  await router.isReady()
  return router
}

/**
 * 模拟真实跨路由进入：先停在一个别的页面，再 push 到带 query 的诊断台，
 * 最后挂载。此时组件是全新挂载且 query 已存在，是需要覆盖的时序。
 */
async function mountViaRoute(query: string) {
  const router = await makeRouter('/overview')
  await router.push(query)
  const wrapper = mount(DiagnoseView, {
    global: {
      plugins: [router],
      directives: { loading: {} },
      stubs: { Teleport: true },
    },
  })
  await flushPromises()
  return { wrapper, router }
}

const MY_SETTING = {
  approvalMode: 'default',
  approvalModes: [
    { value: 'default', label: '默认', desc: '', risk: '低' },
    { value: 'plan', label: '只读规划', desc: '', risk: '低' },
  ],
  autoChooseEnabled: false,
  autoChooseSeconds: 60,
  isAdmin: true,
}

// 全局默认实现：各 describe 可按需覆盖；每个用例前重置，避免角色状态串味。
beforeEach(() => {
  listSessions.mockReset().mockResolvedValue({ code: 0, data: [] })
  tryLock.mockReset().mockResolvedValue({ code: 0, data: { success: true } })
  unlock.mockReset().mockResolvedValue({ code: 0 })
  groupChoices.mockReset().mockResolvedValue({code:0,data:[]})
  chatRequest.mockReset().mockResolvedValue({code:0,data:null})
  getDeployStatusMock.mockReset().mockResolvedValue({ code: 0, data: { hasGrant: true, pending: false, latest: null } })
  modelConfig.mockReset().mockResolvedValue({ code: 0, data: { model: 'test-model', hasKey: true } })
  getMySetting.mockReset()
  updateMyApprovalMode.mockReset()
  updateSetting.mockReset()
  getMe.mockReset()
  getMySetting.mockResolvedValue({ code: 0, data: { ...MY_SETTING } })
  updateMyApprovalMode.mockResolvedValue({ code: 0, data: null })
  updateSetting.mockResolvedValue({ code: 0, data: null })
  getMe.mockResolvedValue({ code: 0, data: { admin: true } })
  cancelChatMock.mockReset()
  cancelChatMock.mockResolvedValue({ code: 0, data: null })
  approveMock.mockReset()
  approveMock.mockResolvedValue({ code: 0, data: null })
  autoChooseMock.mockReset()
  autoChooseMock.mockResolvedValue({ code: 0, data: { choice: '' } })
})

describe('诊断会话切换与提交', () => {
  beforeEach(() => {
    useEdition().setPlatformMode('enterprise')
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    createSession.mockReset()
      .mockResolvedValueOnce({ code: 0, data: { id: 101 } })
      .mockResolvedValue({ code: 0, data: { id: 202 } })
  })

  afterEach(() => {
    useEdition().setPlatformMode('')
    vi.unstubAllGlobals()
  })

  it('模型未配置时在输入区显示配置入口、禁止发送并保留问题草稿', async () => {
    modelConfig.mockResolvedValue({ code: 0, data: { provider: 'custom', model: '', hasKey: false } })
    const { wrapper, router } = await mountViaRoute('/diagnose?host=1')
    await wrapper.get('textarea').setValue('请帮我检查磁盘')
    expect(wrapper.get('.model-readiness').text()).toContain('API Key')
    expect(wrapper.get('.send-btn').attributes('disabled')).toBeDefined()
    const draftSessions = createSession.mock.calls.length
    await wrapper.get('textarea').trigger('keydown', { key: 'Enter' }); await flushPromises()
    expect(createSession).toHaveBeenCalledTimes(draftSessions)
    expect(chatRequest).not.toHaveBeenCalled()
    await wrapper.get('.model-readiness button').trigger('click'); await flushPromises()
    expect(router.currentRoute.value.name).toBe('model-settings')
    expect(wrapper.get<HTMLTextAreaElement>('textarea').element.value).toBe('请帮我检查磁盘')
    wrapper.unmount()
  })
  it('资源锁迟到时释放原主机的锁并保留新目标草稿', async () => {
    const lock = deferred<unknown>()
    tryLock.mockReturnValueOnce(lock.promise)
    const { wrapper, router } = await mountViaRoute('/diagnose?host=1')
    await wrapper.get('textarea').setValue('主机 A 的问题')
    await wrapper.get('.send-btn').trigger('click')
    expect(tryLock).toHaveBeenCalledExactlyOnceWith({ resourceType: 'HOST', resourceId: 1, action: '正在诊断' })

    await router.push('/diagnose?host=2')
    await flushPromises()
    await wrapper.get('textarea').setValue('主机 B 的新草稿')
    lock.resolve({ code: 0, data: { success: true } })
    await flushPromises()

    expect(chatRequest).not.toHaveBeenCalled()
    expect(unlock).toHaveBeenCalledExactlyOnceWith({ resourceType: 'HOST', resourceId: 1 })
    expect(wrapper.get<HTMLTextAreaElement>('textarea').element.value).toBe('主机 B 的新草稿')
    wrapper.unmount()
  })

  it('等待锁时两次提交只发送一条消息', async () => {
    const lock = deferred<unknown>()
    tryLock.mockReturnValueOnce(lock.promise)
    const { wrapper } = await mountViaRoute('/diagnose?host=1')
    const composer = wrapper.get('textarea')
    await composer.setValue('只发送一次')
    await Promise.all([composer.trigger('keydown', { key: 'Enter' }), composer.trigger('keydown', { key: 'Enter' })])
    expect(tryLock).toHaveBeenCalledTimes(1)
    lock.resolve({ code: 0, data: { success: true } })
    await flushPromises()
    expect(chatRequest).toHaveBeenCalledTimes(1)
    expect(chatRequest.mock.calls[0]?.slice(0, 3)).toEqual([101, '只发送一次', 1])
    wrapper.unmount()
  })

  it('路由新建会话作废上一目标的创建响应，切换资源组作废正在加载的历史', async () => {
    const oldCreate = deferred<unknown>()
    createSession.mockReset().mockReturnValueOnce(oldCreate.promise)
      .mockResolvedValueOnce({ code: 0, data: { id: 202, title: '新会话' } })
    const oldLoad = deferred<unknown>()
    getSession.mockReset().mockReturnValueOnce(oldLoad.promise)
    const { wrapper, router } = await mountViaRoute('/diagnose?host=1')
    await router.push('/diagnose?new=1')
    await flushPromises()
    oldCreate.resolve({ code: 0, data: { id: 101, title: '旧创建' } })
    await flushPromises()
    expect(wrapper.text()).toContain('新会话')
    expect(wrapper.text()).not.toContain('旧创建')

    await router.push('/diagnose?session=303')
    await flushPromises()
    await wrapper.get('textarea').setValue('保留这段草稿')
    expect(wrapper.get('.send-btn').attributes('disabled')).toBeDefined()
    expect(wrapper.get('.start-session').attributes('disabled')).toBeDefined()
    await router.push('/diagnose?group=7')
    await flushPromises()
    oldLoad.resolve({ code: 0, data: { id: 303, hostId: 2, title: '旧历史' } })
    await flushPromises()
    expect(wrapper.text()).toContain('已选资源对象')
    expect(wrapper.text()).not.toContain('旧历史')
    expect(FakeEventSource.instances.map(stream => stream.url)).toEqual([expect.stringContaining('/202/stream')])
    expect(wrapper.get<HTMLTextAreaElement>('textarea').element.value).toBe('保留这段草稿')
    wrapper.unmount()
  })
})

it('固定的诊断页停用时断开 SSE、停止轮询和自动选择，回来重新读取并订阅', async () => {
  FakeEventSource.instances = []
  vi.stubGlobal('EventSource', FakeEventSource)
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  getMySetting.mockResolvedValue({ code: 0, data: { ...MY_SETTING, autoChooseEnabled: true, autoChooseSeconds: 2 } })
  getSession.mockReset()
    .mockResolvedValueOnce({ code: 0, data: { hostId: 1, running: false, messages: [] } })
    .mockResolvedValueOnce({ code: 0, data: { hostId: 1, running: true, title: '重新同步的会话', messages: [] } })
  const router = await makeRouter('/diagnose?session=9')
  vi.useFakeTimers()
  const wrapper = mount(defineComponent({
    render: () => h(RouterView, {}, {
      default: ({ Component }: { Component: ReturnType<typeof h> }) => h(KeepAlive, { include: 'DiagnoseView' }, () => Component),
    }),
  }), { global: { plugins: [router], directives: { loading: {} }, stubs: { Teleport: true } } })
  try {
    await flushPromises()
    const source = FakeEventSource.instances[0]
    source.listeners.ReplayEnd?.forEach(fn => fn(new Event('ReplayEnd')))
    source.listeners.Report?.forEach(fn => fn(new MessageEvent('Report', { data: JSON.stringify({
      severity: 'high', rootCause: '磁盘已满', options: ['清理', '扩容'], recommend: '',
    }) })))
    await flushPromises()
    expect(wrapper.text()).toContain('磁盘已满')
    expect(wrapper.text()).toMatch(/2\s*秒/)
    await router.push('/overview')
    await flushPromises()
    expect(source.readyState).toBe(FakeEventSource.CLOSED)
    const polls = listSessions.mock.calls.length
    await vi.advanceTimersByTimeAsync(24_000)
    expect(listSessions).toHaveBeenCalledTimes(polls)
    expect(chatRequest).not.toHaveBeenCalled()
    expect(autoChooseMock).not.toHaveBeenCalled()
    expect(cancelChatMock).not.toHaveBeenCalled()

    await router.push('/diagnose?session=9')
    await flushPromises()
    expect(getSession.mock.calls).toEqual([[9], [9]])
    expect(wrapper.text()).toContain('重新同步的会话')
    expect(FakeEventSource.instances).toHaveLength(2)
    expect(FakeEventSource.instances[1].url).toContain('/9/stream')
    await vi.advanceTimersByTimeAsync(8000)
    expect(listSessions.mock.calls.length).toBeGreaterThan(polls)
  } finally {
    wrapper.unmount()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    getSession.mockReset()
  }
})

it('浏览器返回旧复查令牌时不会把上一账号的草稿带进诊断', async () => {
  localStorage.setItem('aiops.username', 'alice')
  localStorage.setItem('aiops.authGen', 'alice-generation')
  const review = faultReviewDraft('A 的复查内容')
  const oldReview = faultReviewDraft('A 的未领取复查内容')
  localStorage.setItem('aiops.username', 'bob')
  localStorage.setItem('aiops.authGen', 'bob-generation')
  const { wrapper, router } = await mountViaRoute('/diagnose')
  try {
    await router.push(oldReview)
    await flushPromises()
    expect(wrapper.get<HTMLTextAreaElement>('textarea').element.value).toBe('')
    const bob = faultReviewDraft('B 的复查内容')
    await router.push(bob)
    await flushPromises()
    expect(wrapper.get<HTMLTextAreaElement>('textarea').element.value).toBe('B 的复查内容')
    await router.push(review)
    await flushPromises()
    expect(wrapper.get<HTMLTextAreaElement>('textarea').element.value).toBe('B 的复查内容')
  } finally {
    wrapper.unmount()
    localStorage.removeItem('aiops.username')
    localStorage.removeItem('aiops.authGen')
  }
})

it('资源组草稿显式发送时带原始成员快照，后续提问不复用该快照', async () => {
  listHosts.mockResolvedValue({code:0,data:HOSTS})
  groupChoices.mockResolvedValue({code:0,data:[{id:4,name:'测试对象',hostIds:[2,1],hosts:HOSTS}]})
  vi.stubGlobal('EventSource', FakeEventSource)
  createSession.mockResolvedValue({code:0,data:{id:321}})
  const route = resourceChat({groupId:4,hostIds:[1,2]}, '核对两台主机') as { query: {resource:string} }
  const { wrapper } = await mountViaRoute('/diagnose?resource=' + route.query.resource)
  try {
    expect(wrapper.get('textarea').element.value).toBe('核对两台主机')
    expect(chatRequest).not.toHaveBeenCalled()
    const mode = wrapper.vm as unknown as { switchTaskMode(mode:'DEPLOY'|'DIAGNOSE', text:string): Promise<void> }
    await mode.switchTaskMode('DEPLOY','仍然先检查这两台'); await flushPromises()
    await wrapper.get('button[aria-label="发送消息"]').trigger('click'); await flushPromises()
    expect(chatRequest.mock.calls[0]?.[8]).toEqual([1,2])
    await wrapper.get('textarea').setValue('只看上一次的结果')
    await wrapper.get('button[aria-label="发送消息"]').trigger('click'); await flushPromises()
    expect(chatRequest).toHaveBeenCalledTimes(2)
    expect(chatRequest.mock.calls[1]?.[8]).toBeUndefined()
  } finally { wrapper.unmount(); vi.unstubAllGlobals() }
})

it('成员在交接前已改变时不填入原草稿', async () => {
  listHosts.mockResolvedValue({code:0,data:HOSTS})
  groupChoices.mockResolvedValue({code:0,data:[{id:4,name:'已变更',hostIds:[2],hosts:HOSTS.slice(1)}]})
  const route = resourceChat({groupId:4,hostIds:[1,2]}, '不要填入') as { query: {resource:string} }
  const { wrapper } = await mountViaRoute('/diagnose?resource=' + route.query.resource)
  try {
    expect(wrapper.find('textarea').element?.value || '').toBe('')
    expect(chatRequest).not.toHaveBeenCalled()
  } finally { wrapper.unmount() }
})

it('重新打开磁盘材料会话后，返回链接只定位原主机和设备', async () => {
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  getSession.mockResolvedValue({ code:0, data:{
    hostId:2, taskMode:'MATERIAL', messages:[{role:'assistant',content:'已完成用量解读。'}],
    events:[{id:1, type:'MaterialSource', data:{kind:'disk',hostId:2,device:'nvme0n1'}}],
  } })
  const { wrapper, router } = await mountViaRoute('/diagnose?session=33')
  try {
    expect(wrapper.get('h1').text()).toBe('磁盘用量解读')
    const back = wrapper.get('a.disk-return')
    expect(back.text()).toContain('返回磁盘')
    await back.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('disks')
    expect(router.currentRoute.value.query).toEqual({hostId:'2', device:'nvme0n1'})
  } finally { wrapper.unmount() }
})

it('模型配置缺失时保留草稿，避免创建空模型请求', async () => {
  modelConfig.mockResolvedValue({ code: 0, data: { provider: 'custom', model: '', hasKey: true } })
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  createSession.mockClear()
  const { wrapper } = await mountViaRoute('/diagnose')
  const draft = wrapper.get('textarea')
  await draft.setValue('检查磁盘')
  await draft.trigger('keydown', { key: 'Enter' })
  await flushPromises()
  expect(draft.element.value).toBe('检查磁盘')
  expect(createSession).not.toHaveBeenCalled()
  expect(modelConfig).toHaveBeenCalledTimes(1)
  wrapper.unmount()
})

it('首次读取模型配置失败可重试，恢复后保留草稿', async () => {
  modelConfig.mockResolvedValueOnce({ code: 500, message: '模型配置读取失败' })
    .mockResolvedValueOnce({ code: 0, data: { provider: 'custom', model: 'test-model', hasKey: true } })
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  const { wrapper } = await mountViaRoute('/diagnose')
  const draft = wrapper.get('textarea'); await draft.setValue('保留的草稿')
  await wrapper.get('.model-tag').trigger('click'); await flushPromises()
  expect(wrapper.get('[role="alert"]').text()).toContain('模型配置读取失败')
  const retry = wrapper.findAll('button').find(button => button.text() === '重试')!
  await retry.trigger('click'); await flushPromises()
  expect(modelConfig).toHaveBeenCalledTimes(2)
  expect(wrapper.text()).toContain('test-model')
  expect(draft.element.value).toBe('保留的草稿')
  wrapper.unmount()
})

it('窄窗口保留桌面对话页头和输入区的模型、策略入口', async () => {
  const media = vi.spyOn(window, 'matchMedia').mockReturnValue({
    matches: true, addEventListener: vi.fn(), removeEventListener: vi.fn(),
  } as unknown as MediaQueryList)
  const { wrapper } = await mountViaRoute('/diagnose?host=1')
  try {
    expect(wrapper.get('header.diagnose-topbar .host-name').text()).toBeTruthy()
    expect(wrapper.get('.composer .model-name').text()).toBe('test-model')
    expect(wrapper.get('.composer .policy-trigger').text()).toContain('只读排查')
    expect(wrapper.findAll('.model-tag')).toHaveLength(1)
    expect(wrapper.find('#diagnose-model-header').exists()).toBe(false)
    expect(wrapper.get('.send-btn').attributes('title')).toContain('Enter 发送')
  } finally {
    wrapper.unmount()
    media.mockRestore()
  }
})

it('首屏固定显示麦克风，返回语音设置后刷新状态并保留草稿', async () => {
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  const { wrapper } = await mountViaRoute('/diagnose')
  const draft = wrapper.get('textarea')
  await draft.setValue('尚未发送')
  expect(wrapper.find('[aria-label="执行记录"]').exists()).toBe(false)
  const setup = wrapper.get('.mic')
  expect(setup.attributes('href')).toBe('/model-settings?tab=voice')
  expect(setup.attributes('target')).toBe('_blank')
  modelConfig.mockResolvedValue({ code: 0, data: { model: 'test-model', speechEnabled: true } })
  window.dispatchEvent(new Event('focus'))
  await flushPromises()
  expect(wrapper.get('button.mic').attributes('aria-label')).toBe('开始语音输入')
  expect(draft.element.value).toBe('尚未发送')
  wrapper.unmount()
})

it('未保存个人 DeepSeek 密钥时不能启用搜索，悬浮弹窗可前往配置', async () => {
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  modelConfig.mockResolvedValue({ code: 0, data: {
    model: 'other-model', hasKey: true, webSearchMasterEnabled: true, webSearchSupported: false, webSearchEnabled: false,
  } })
  setSearch.mockClear()
  const { wrapper } = await mountViaRoute('/diagnose')
  const search = wrapper.get<HTMLButtonElement>('.search-chip')
  expect(search.attributes('aria-disabled')).toBe('true')
  expect(wrapper.find('.search-flyout').exists()).toBe(false)
  await wrapper.get('.search-control').trigger('mouseenter')
  await search.trigger('click')
  expect(setSearch).not.toHaveBeenCalled()
  const help = wrapper.get('.search-help')
  expect(search.attributes('aria-describedby')).toBe(help.get('span[id]').attributes('id'))
  expect(help.text()).toContain('个人 DeepSeek API Key')
  expect(wrapper.text()).not.toContain('DeepSeek 账户余额')
  expect(help.get('a').attributes('href')).toBe('/model-settings?tab=model#web-search')
  expect(help.get('a').attributes('target')).toBe('_blank')
  await wrapper.get('.search-control').trigger('mouseleave')
  expect(wrapper.find('.search-flyout').exists()).toBe(false)
  wrapper.unmount()
})

it('智能搜索使用账号配置，按服务器返回的有效状态更新按钮', async () => {
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  modelConfig.mockResolvedValue({ code: 0, data: {
    model: 'test-model', webSearchMasterEnabled: true, webSearchSupported: true, webSearchEnabled: false,
  } })
  setSearch.mockResolvedValue({ code: 0, data: { webSearchEnabled: true } })
  const { wrapper } = await mountViaRoute('/diagnose')
  const search = wrapper.get('.search-chip')
  expect(wrapper.find('.search-flyout').exists()).toBe(false)
  await search.trigger('focusin')
  expect(wrapper.get('.search-help a').attributes('href')).toBe('/model-settings?tab=model#web-search')
  await search.trigger('keydown', { key: 'Escape' })
  expect(wrapper.find('.search-flyout').exists()).toBe(false)
  expect(search.attributes('aria-pressed')).toBe('false')
  await search.trigger('click')
  await flushPromises()
  expect(setSearch).toHaveBeenCalledWith(true)
  expect(search.attributes('aria-pressed')).toBe('true')
  wrapper.unmount()
})

it('开启语音后，识别结果追加到现有草稿，可编辑后再发送', async () => {
  modelConfig.mockResolvedValue({ code: 0, data: { provider: 'deepseek', model: 'deepseek-flash', hasKey: true, speechEnabled: true } })
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  createSession.mockClear()
  const { wrapper } = await mountViaRoute('/diagnose')
  const draft = wrapper.get('textarea')
  await draft.setValue('请检查')
  wrapper.getComponent({ name: 'VoiceInput' }).vm.$emit('transcript', '磁盘使用率')
  await flushPromises()
  expect(draft.element.value).toBe('请检查 磁盘使用率')
  expect(createSession).not.toHaveBeenCalled()
  wrapper.unmount()
})

it('加载主机失败时不误报首次添加主机', async () => {
  listHosts.mockResolvedValueOnce({ code: 502, message: '服务暂时不可用', data: null })
  const { wrapper } = await mountViaRoute('/diagnose')
  expect(wrapper.text()).toContain('加载主机失败')
  expect(wrapper.text()).not.toContain('第一步：添加一台主机')
  wrapper.unmount()
})

describe('诊断台 · 会诊专家进度', () => {
  function makeEvent(name: string, data: string, lastEventId: string): MessageEvent {
    const e = new MessageEvent(name)
    Object.defineProperty(e, 'data', { value: data, configurable: true })
    Object.defineProperty(e, 'lastEventId', { value: lastEventId, configurable: true })
    return e
  }

  let seq = 0
  function fire(stream: FakeEventSource, name: string, data: unknown) {
    seq += 1
    stream.listeners[name]?.forEach((fn) =>
      fn(makeEvent(name, JSON.stringify(data), String(seq))),
    )
  }

  function emitReplayEnd(stream: FakeEventSource) {
    for (const fn of stream.listeners['ReplayEnd'] ?? []) {
      fn(makeEvent('ReplayEnd', '{}', '2'))
    }
  }

  beforeEach(() => {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    createSession.mockResolvedValue({ code: 0, data: { id: 99 } })
    seq = 0
  })

  afterEach(() => vi.unstubAllGlobals())

  it('开始分析即显示「正在分析」，结论回来时原地替换', async () => {
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: null, messages: [{ role: 'user', content: '磁盘满了' }] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    emitReplayEnd(stream)

    fire(stream, 'ExpertStarted', { roleKey: 'system', role: '系统方向', color: '#2563eb' })
    await flushPromises()
    expect(wrapper.text()).toContain('正在分析…')

    fire(stream, 'ExpertOpinion', {
      roleKey: 'system',
      role: '系统方向',
      color: '#2563eb',
      text: '磁盘确实满了',
      ok: true,
    })
    await flushPromises()

    expect(wrapper.text()).toContain('磁盘确实满了')
    expect(wrapper.text()).not.toContain('正在分析…')
    expect(wrapper.findAll('.expert-bub').length).toBe(1)

    wrapper.unmount()
  })
})

describe('诊断台 · 一键修复防重复提交', () => {
  beforeEach(() => {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    remediateReportMock.mockReset()
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    getSession.mockResolvedValue({
      code: 0,
      data: {
        id: 9,
        hostId: 2,
        events: [{ id: 101, type: 'Report', data: { rootCause: '日志写满磁盘', fixCommand: 'truncate -s 0 /var/log/app.log' } }],
        messages: [
          {
            role: 'assistant',
            content:
              '---REPORT---\n严重度: high\n根因: 日志写满磁盘\n' +
              '修复命令: truncate -s 0 /var/log/app.log\n复查: df -h\n---END---',
          },
        ],
      },
    })
    createSession.mockResolvedValue({ code: 0, data: { id: 42 } })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('等待执行期间再点一次，不会派发第二条写命令', async () => {
    // 一直挂着：模拟「确认之后、远端返回之前」这段可以被连点的窗口
    remediateReportMock.mockImplementation(() => new Promise(() => {}))

    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    await vi.waitFor(() => expect(wrapper.find('.remediate').exists()).toBe(true))

    const btn = wrapper.find('.remediate')
    await btn.trigger('click')
    await btn.trigger('click')
    await flushPromises()

    expect(remediateReportMock).toHaveBeenCalledTimes(1)
    expect(remediateReportMock).toHaveBeenCalledWith(9, 101)
    wrapper.unmount()
  })

  it('网络中断时给出明确提示，引导去审计页核对，并释放修复锁', async () => {
    const { ElMessage } = await import('@/plugins/element-plus')
    const errorSpy = vi.spyOn(ElMessage, 'error')
    const consoleSpy = vi.spyOn(console, 'error').mockImplementation(() => {})
    remediateReportMock.mockRejectedValueOnce(new Error('network timeout'))

    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    await vi.waitFor(() => expect(wrapper.find('.remediate').exists()).toBe(true))

    await wrapper.find('.remediate').trigger('click')
    await flushPromises()

    expect(errorSpy).toHaveBeenCalledWith(expect.stringContaining('审计页'))
    // 锁已释放：用户核对完之后可以再次发起
    expect((wrapper.vm as any).$.setupState.remediating).toBe(false)

    errorSpy.mockRestore()
    consoleSpy.mockRestore()
    wrapper.unmount()
  })
})

describe('诊断台 · 带 query 进入必须生效（P0 回归）', () => {
  beforeEach(() => {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: null, messages: [] },
    })
    createSession.mockResolvedValue({ code: 0, data: { id: 42 } })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('K8s 复核当前证据，等待用户发送，以无主机的只读材料模式创建会话', async () => {
    const target = {clusterId:4,caseId:9,uid:'workload-uid',namespace:'ops',name:'frontend'}
    caseDetails.mockResolvedValue({...target,id:9,entries:[{id:2,text:'server-only-evidence'}]})
    const link = k8sCaseChat(target) as {query: {resource:string}}
    const before = createSession.mock.calls.length
    const {wrapper} = await mountViaRoute('/diagnose?resource=' + link.query.resource)
    expect(caseDetails).toHaveBeenCalledWith(4,9,expect.any(AbortSignal))
    expect(wrapper.get('.material-heading').text()).toContain('K8s 故障排查')
    expect(wrapper.get('.disk-return').attributes('href')).toContain('case=9')
    expect(createSession).toHaveBeenCalledTimes(before)
    await wrapper.get('.send-btn').trigger('click'); await flushPromises()
    expect(createSession.mock.calls.at(-1)).toEqual([null,null,'MATERIAL','SOLO',null,{kind:'k8s',...target}])
    expect(JSON.stringify(chatRequest.mock.calls.at(-1))).not.toContain('server-only-evidence')
    wrapper.unmount()
  })

  it('证据已撤回时给出原因，并等待用户回到排查记录', async () => {
    const target = { clusterId: 4, caseId: 9, namespace: 'ops', name: 'frontend', uid: 'workload-uid' }
    caseDetails.mockResolvedValue({ ...target, entries: [] })
    const link = k8sCaseChat(target) as { query: { resource: string } }
    const { wrapper } = await mountViaRoute('/diagnose?resource=' + link.query.resource)
    expect(wrapper.get('.material-heading [role=status]').text()).toContain('暂无可读取的证据')
    expect(wrapper.find('.composer-input').exists()).toBe(false)
    expect(wrapper.get('.disk-return').attributes('href')).toContain('case=9')
    wrapper.unmount()
  })

  it('脚本库可以在无主机时预填草稿，由用户发送到独立的材料对话', async () => {
    listHosts.mockResolvedValue({ code: 0, data: [] })
    const { resourceChat } = await import('@/utils/resourceChat')
    const link = resourceChat({scriptOnly: true}, '请解释 df -h') as {query: {resource: string}}
    const before = createSession.mock.calls.length
    const { wrapper } = await mountViaRoute('/diagnose?resource=' + link.query.resource)
    expect(wrapper.get('.material-heading').text()).toContain('脚本对话')
    expect((wrapper.get('.composer-input').element as HTMLTextAreaElement).value).toBe('请解释 df -h')
    expect(createSession).toHaveBeenCalledTimes(before)
    await wrapper.get('.send-btn').trigger('click')
    await flushPromises()
    expect(createSession.mock.calls.at(-1)?.slice(0, 4)).toEqual([null, null, 'MATERIAL', 'SOLO'])
    expect(createSession.mock.calls.at(-1)?.at(-1)).toEqual({kind: 'script'})
    wrapper.unmount()
  })

  it('首屏提供四类运维任务，展开后仍可将性能排查等场景填入草稿', async () => {
    const { wrapper } = await mountViaRoute('/diagnose')

    expect(wrapper.findAll('.ops-item strong').map(label => label.text())).toEqual(['故障排查', '服务部署', '项目上线', '主机巡检'])
    await wrapper.get('.scenarios-toggle').trigger('click')
    const items = wrapper.findAll('.ops-item')
    expect(items.length).toBe(11)

    await items.find(item => item.text().includes('性能排查'))!.trigger('click')
    const input = wrapper.find('.composer-input').element as HTMLTextAreaElement
    expect(input.value).toContain('系统整体性能')
    expect(createSession).not.toHaveBeenCalled()
    await wrapper.get('.scenarios-toggle').trigger('click')
    expect(wrapper.findAll('.ops-item')).toHaveLength(4)
    expect(input.value).toContain('系统整体性能')

    wrapper.unmount()
  })

  it.each(['先核对网关流量', '/var/log/nginx/error.log'])('保留手写草稿 %s 时不切到部署模式，确认后仅填入模板', async (draft) => {
    const { wrapper } = await mountViaRoute('/diagnose')
    const input = wrapper.get('textarea.composer-input')
    await input.setValue(draft)
    messageBoxMock.confirm.mockRejectedValueOnce('cancel')
    const tasks = wrapper.findAll('.ops-item')
    expect(tasks.map(t => t.get('.scenario-kind').text())).toEqual(['只读', '部署', '部署', '只读'])
    await tasks[1].trigger('click')
    await flushPromises()
    expect(messageBoxMock.confirm).toHaveBeenLastCalledWith(expect.any(String), '替换当前草稿？', expect.any(Object))
    expect((input.element as HTMLTextAreaElement).value).toBe(draft)
    expect(wrapper.get('.context-strip').text()).toContain('只读排查')
    await tasks[0].trigger('click')
    await flushPromises()
    expect((input.element as HTMLTextAreaElement).value).not.toBe(draft)
    expect(createSession).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('部署授权有效时，项目上线先填入草稿，发送时按部署模式创建会话', async () => {
    const { wrapper } = await mountViaRoute('/diagnose')
    // 选择全部主机，避免在单元测试里请求团队版的单机资源锁。
    await wrapper.get('.host-tag').trigger('click')
    await wrapper.get('.tm-item').trigger('click')
    await wrapper.findAll('.ops-item').find(item => item.text().includes('项目上线'))!.trigger('click')
    await flushPromises()
    expect(wrapper.getComponent(PermissionModePicker).props('locked')).toBe(false)
    expect((wrapper.get('textarea.composer-input').element as HTMLTextAreaElement).value).toContain('回滚方案')
    expect(wrapper.find('.stream').exists()).toBe(false)
    const before = createSession.mock.calls.length
    await wrapper.get('.send-btn').trigger('click')
    await flushPromises()
    expect(createSession).toHaveBeenCalledTimes(before + 1)
    expect(createSession).toHaveBeenLastCalledWith(null, null, 'DEPLOY', 'SOLO')
    expect(wrapper.get('.conversation-head h1').text()).toBe('部署记录')
    wrapper.unmount()
  })

  it('选择服务部署可直接进入部署草稿', async () => {
    const { wrapper } = await mountViaRoute('/diagnose')
    await wrapper.get('.composer-input').setValue('保留这段原始描述')
    getDeployStatusMock.mockResolvedValue({ code: 0, data: { hasGrant: false, pending: false, latest: null } })
    await wrapper.findAll('.ops-item').find(item => item.text().includes('服务部署'))!.trigger('click')
    await flushPromises()
    expect(wrapper.find('.dr-card').exists()).toBe(false)
    expect(getDeployStatusMock).not.toHaveBeenCalled()
    expect(wrapper.getComponent(PermissionModePicker).props('locked')).toBe(false)
    wrapper.unmount()
  })

  it('?host=2 进入时，目标标签必须是「云靶机B」而不是默认值', async () => {
    const { wrapper } = await mountViaRoute('/diagnose?host=2')

    const tb = wrapper.find('.tb-host')
    expect(tb.exists(), '顶栏应渲染目标标签').toBe(true)
    expect(
      tb.text(),
      '带 ?host=2 进入后目标标签必须切到该主机；若显示「全部主机」或「未选择主机」说明 immediate 丢失'
    ).toContain('云靶机B')
    expect(tb.text()).not.toContain('全部主机')

    wrapper.unmount()
  })

  it('?host=2 进入时会为该主机建会话并建立 SSE 连接', async () => {
    const { wrapper } = await mountViaRoute('/diagnose?host=2')

    expect(createSession).toHaveBeenCalledWith(2, null, 'DIAGNOSE', 'SOLO')
    // 建流是「换票→构造 EventSource」两步异步，等微任务排空后再断言
    await vi.waitFor(() => {
      expect(
        FakeEventSource.instances.length,
        '应当为带 host 进入的会话建立 1 条 SSE 连接'
      ).toBe(1)
    })

    // 新建会话不仅要“连上”，还必须注册事件监听；否则界面永远没有输出
    const stream = FakeEventSource.instances[0]
    const makeEvent = (name: string, data: unknown, id: string) => {
      const e = new MessageEvent(name)
      Object.defineProperty(e, 'data', { value: JSON.stringify(data), configurable: true })
      Object.defineProperty(e, 'lastEventId', { value: id, configurable: true })
      return e
    }
    for (const fn of stream.listeners['AssistantText'] ?? []) {
      fn(makeEvent('AssistantText', { text: '新建会话也能收到事件' }, '1'))
    }
    for (const fn of stream.listeners['Final'] ?? []) {
      fn(makeEvent('Final', {
        text: '新建会话也能收到事件', rounds: 1, totalMs: 10,
        usage: { model: 'test', promptTokens: 0, completionTokens: 0, totalTokens: 0 },
      }, '2'))
    }
    await flushPromises()
    await wrapper.vm.$nextTick()
    expect(wrapper.text()).toContain('新建会话也能收到事件')

    wrapper.unmount()
  })

  it('切回由专家负责的会话时，界面恢复这位专家的名字', async () => {
    getSession.mockResolvedValue({
      code: 0,
      data: {
        id: 9,
        hostId: 2,
        messages: [],
        collabMode: 'PANEL',
        activeExpertKey: 'container',
      },
    })

    const { wrapper } = await mountViaRoute('/diagnose?session=9')

    await vi.waitFor(() => {
      expect(wrapper.text(), '会话由容器专家接管，界面要显示它').toContain('容器运维工程师')
    })

    wrapper.unmount()
  })

  it('两轮工具重号时，从执行记录定位第二次调用只展开并高亮第二张卡', async () => {
    const events = ['first', 'second'].flatMap((command, i) => [
      { id: i*2+1, type: 'ToolCall', data: { callId: 'repeat', command, readOnly: true } },
      { id: i*2+2, type: 'ToolResult', data: { callId: 'repeat', ok: true, exitCode: 0, stdout: command } },
    ])
    getSession.mockResolvedValue({ code: 0, data: { id: 9, hostId: 2, messages: [], events } })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    try {
      await wrapper.get('[aria-label="执行记录"]').trigger('click')
      await wrapper.findAll('[aria-label="定位执行步骤"] button')[1]!.trigger('click')
      await flushPromises()
      const steps = wrapper.findAll('[data-call-id="repeat"]')
      expect(steps.map(s => (s.get('details').element as HTMLDetailsElement).open)).toEqual([false,true])
      expect(steps.map(s => s.classes().includes('flash'))).toEqual([false,true])
    } finally { wrapper.unmount() }
  })

  it('旧的侧栏偏好不会占用版面，执行记录可定位并展开对应步骤', async () => {
    localStorage.setItem('aiops.contextCollapsed', 'false')
    getSession.mockResolvedValue({ code: 0, data: {
      id: 9, hostId: 2, messages: [{ role: 'user', content: '检查磁盘' }],
      events: [
        { id: 1, type: 'ToolCall', data: { callId: 'disk', purpose: '查看磁盘用量', command: 'df -h', readOnly: true } },
        { id: 2, type: 'ToolResult', data: { callId: 'disk', ok: true, exitCode: 0, stdout: '8G' } },
      ],
    } })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    expect(wrapper.find('#diagnosis-context-panel').exists()).toBe(false)
    const step = wrapper.get('[data-call-id="disk"] details').element as HTMLDetailsElement
    expect(step.open).toBe(false)
    await wrapper.get('[aria-label="执行记录"]').trigger('click')
    await wrapper.get('[aria-label="定位执行步骤"] button').trigger('click')
    expect(step.open).toBe(true)
    localStorage.removeItem('aiops.contextCollapsed')
    wrapper.unmount()
  })

  it.each([1, 9, 128, 4294967297])('?session=%i 进入时拉取对应会话历史并订阅', async id => {
    getSession.mockResolvedValue({ code: 0, data: { id, hostId: null, messages: [] } })
    const { wrapper } = await mountViaRoute('/diagnose?session=' + id)

    expect(wrapper.get('.mic').attributes('href')).toBe('/model-settings?tab=voice')
    expect(getSession, '带 ?session 进入必须调用 getSession 拉历史').toHaveBeenCalledWith(id)
    await vi.waitFor(() => {
      expect(
        FakeEventSource.instances.length,
        '订阅历史会话也应建立 1 条 SSE 连接'
      ).toBe(1)
    })

    wrapper.unmount()
  })

  it('从专家页召唤部署专家时，会话必须按部署模式创建', async () => {
    const { wrapper } = await mountViaRoute(
      '/diagnose?new=1&panel=1&expertKey=deploy-fullstack&mode=DEPLOY',
    )

    await vi.waitFor(() => {
      expect(createSession, '召唤部署专家后应自动新建会话').toHaveBeenCalled()
    })
    const call = createSession.mock.calls[createSession.mock.calls.length - 1]
    expect(
      call[2],
      '部署专家必须落在 DEPLOY 模式：诊断模式下后端会把它过滤掉，任务就变成「没法安装」'
    ).toBe('DEPLOY')
    expect(call[3], '从专家页召唤应同时开启专家团').toBe('PANEL')

    wrapper.unmount()
  })

  it('无 query 进入且有主机时，默认选中第一台，而不是「全部主机」', async () => {
    const { wrapper } = await mountViaRoute('/diagnose')

    await vi.waitFor(() => {
      expect(
        wrapper.find('.tb-host').text(),
        '默认目标应为第一台主机；默认「全部主机」会让一次演示连带诊断所有主机'
      ).toContain('云靶机A')
    })
    expect(wrapper.find('.tb-host').text()).not.toContain('全部主机')

    wrapper.unmount()
  })

  it('无 query 进入时不会凭空建会话（防止「immediate 会造一堆空会话」的回归）', async () => {
    const { wrapper } = await mountViaRoute('/diagnose')

    expect(
      createSession,
      '无 query 时分支都不命中，不应调用 createSession'
    ).not.toHaveBeenCalled()
    expect(FakeEventSource.instances.length).toBe(0)

    // 无 query 时默认选中第一台主机（不再默认「全部主机」）
    expect(wrapper.find('.tb-host').text()).toContain('云靶机A')

    wrapper.unmount()
  })
})

/**
 * 诊断台「跟随 AI 输出滚动」的测试。
 *
 * <p>`scrollToBottom()` 里「用户是否在跟着看」的判定必须在 `nextTick` 之前取样。
 * `nextTick` 在 DOM 更新**之后**才执行，此刻 `scrollHeight` 已包含刚追加的
 * 那条消息，`scrollTop` 却仍停在旧位置，量到的「距底部距离」其实是
 * **刚追加内容的高度**。追加内容一旦超过阈值（140px ≈ 7 行），
 * 判定失败、自动滚动被跳过 → 长回复不跟随，短回复却正常。
 *
 * <p>判定必须在内容入 DOM **之前**取样，DOM 更新后再执行滚动；
 * 用户主动上翻历史时仍不硬拽回底部。
 *
 * <p>jsdom 不做布局，故手动桩 scrollHeight/clientHeight 模拟真实高度增长。
 */
describe('诊断台 · 长回复必须跟随滚动（nextTick 里判定距底距离的回归）', () => {
  const NEAR = 140
  const VIEWPORT = 400
  /** 追加前内容总高；追加后总高 = BASE + ADDED（模拟一条很长的 AI 回复） */
  const BASE = 2000
  const ADDED = 600

  /** 装载：会话带一条历史消息（否则渲染 hero 空态，没有 .stream 容器） */
  async function mountStreaming(added = ADDED) {
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: null, messages: [{ role: 'user', content: '帮我看看磁盘' }] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const el = wrapper.find('.stream').element as HTMLElement

    Object.defineProperty(el, 'clientHeight', { value: VIEWPORT, configurable: true })
    // scrollHeight 必须跟着【真实渲染出来的 .turn 数量】变化，不能手动改：
    //   高度增长是 push 的「结果」而非「前提」。提前撑高会让组件取样时高度
    //   已经涨完，取到错误语义，测试就成了自证其说。
    Object.defineProperty(el, 'scrollHeight', {
      get: () => BASE + Math.max(0, el.querySelectorAll('.turn').length - 1) * added,
      configurable: true,
    })
    el.scrollTop = BASE - VIEWPORT // 用户此刻正贴在底部

    return { wrapper, el }
  }

  /**
   * 组件内部用 `e instanceof MessageEvent` 取数（seqOf/rawDataOf），
   * 传普通对象会在解析前就被 return —— 必须造真正的 MessageEvent。
   * jsdom 的 MessageEvent 构造器不支持 lastEventId，故单独定义该属性。
   */
  function makeEvent(name: string, data: string, lastEventId: string): MessageEvent {
    const e = new MessageEvent(name)
    Object.defineProperty(e, 'data', { value: data, configurable: true })
    Object.defineProperty(e, 'lastEventId', { value: lastEventId, configurable: true })
    return e
  }

  /** 驱动真实链路：SSE 派发 AssistantText → pushFromStream → push → scrollToBottom */
  function emitAssistantText(stream: FakeEventSource, text: string) {
    for (const fn of stream.listeners['AssistantText'] ?? []) {
      fn(makeEvent('AssistantText', JSON.stringify({ text }), '1'))
    }
  }

  /** 补发结束事件：补发门在此之前会拦掉一切流式追加（进历史会话的必经步骤） */
  function emitReplayEnd(stream: FakeEventSource) {
    for (const fn of stream.listeners['ReplayEnd'] ?? []) {
      fn(makeEvent('ReplayEnd', '{}', '2'))
    }
  }

  beforeEach(() => {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    createSession.mockResolvedValue({ code: 0, data: { id: 99 } })
  })

  it.each([1, NEAR - 1, NEAR, NEAR + 1, ADDED, BASE])('贴底时追加 %ipx 内容后仍跟随', async added => {
    const { wrapper, el } = await mountStreaming(added)
    const stream = FakeEventSource.instances[0]
    expect(stream, '应已建立 SSE 连接').toBeTruthy()

    // 前置条件：此刻距底为 0，判定为「用户跟随中」
    expect(el.scrollHeight - el.scrollTop - el.clientHeight).toBeLessThan(NEAR)

    emitReplayEnd(stream) // 补发结束，之后才是实时追加
    emitAssistantText(stream, '这是一条很长的回复，'.repeat(60))
    await flushPromises()
    await wrapper.vm.$nextTick()

    expect(
      wrapper.findAll('.turn').length,
      'AI 回复应已追加进会话区'
    ).toBe(2)
    expect(
      el.scrollTop,
      '追加后应保持贴底'
    ).toBe(el.scrollHeight)

    wrapper.unmount()
  })

  it('用户主动上翻后不硬拽回底部（保住原设计意图）', async () => {
    const { wrapper, el } = await mountStreaming()
    const stream = FakeEventSource.instances[0]

    el.scrollTop = 100 // 用户往上翻了历史，距底 1500px
    emitReplayEnd(stream)
    emitAssistantText(stream, '又一条回复')
    await flushPromises()
    await wrapper.vm.$nextTick()

    expect(
      el.scrollTop,
      '用户不在跟随时不该被强行拽到底部'
    ).toBe(100)

    for (const fn of stream.listeners['Final'] ?? []) fn(makeEvent('Final', JSON.stringify({ text: '最终结论', rounds: 1, totalMs: 20,
      usage: { promptTokens: 0, completionTokens: 0, totalTokens: 0, model: 'test' } }), '10'))
    await flushPromises()
    expect(el.scrollTop).toBe(100)
    expect(wrapper.find('.latest-jump').exists()).toBe(true)
    await wrapper.get('.latest-jump button').trigger('click')
    await flushPromises()
    expect(el.scrollTop).toBe(el.scrollHeight)
    expect(wrapper.find('.latest-jump').exists()).toBe(false)

    wrapper.unmount()
  })
})

/**
 * 流式文本的分片合并。
 *
 * <p>流式输出时，模型的一句话被切成几十上百片陆续到达。前端若每片新起一个气泡，
 * 界面上就是一长串碎字。因此要把**连续的同类分片并进同一个气泡**。
 */
describe('诊断台 · 流式分片并进同一个气泡', () => {
  /** 组件用 `e instanceof MessageEvent` 取数，普通对象会在解析前就被 return */
  function makeEvent(name: string, data: string, lastEventId: string): MessageEvent {
    const e = new MessageEvent(name)
    Object.defineProperty(e, 'data', { value: data, configurable: true })
    Object.defineProperty(e, 'lastEventId', { value: lastEventId, configurable: true })
    return e
  }

  /** 装载：会话带一条历史消息（否则渲染 hero 空态，没有 .stream 容器） */
  async function mountStreaming() {
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: null, messages: [{ role: 'user', content: '帮我看看磁盘' }] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    return wrapper
  }

  /** SSE 派发一个带 seq 的事件（seq 必须递增，否则被去重游标当旧事件吃掉） */
  let seq = 0
  function fire(stream: FakeEventSource, name: string, data: unknown) {
    seq += 1
    stream.listeners[name]?.forEach((fn) => fn(makeEvent(name, JSON.stringify(data), String(seq))))
  }

  /** Final 会顺带渲染一条统计条，usage 必须给全，否则 TurnUsagePill 读到 undefined 会炸 */
  const USAGE = {
    model: 'test-model', promptTokens: 10, completionTokens: 20, totalTokens: 30,
    contextTokens: 30, contextWindow: 128000, systemTokens: 5, toolsTokens: 2,
    messageTokens: 3, cachedTokens: 0, reasoningTokens: 0,
  }

  /** 补发结束事件：补发门在此之前会拦掉一切流式追加 */
  function emitReplayEnd(stream: FakeEventSource) {
    for (const fn of stream.listeners['ReplayEnd'] ?? []) {
      fn(makeEvent('ReplayEnd', '{}', '2'))
    }
  }

  beforeEach(() => {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    createSession.mockResolvedValue({ code: 0, data: { id: 99 } })
    seq = 0
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  function controlledFrames() {
    const frames = new Map<number, FrameRequestCallback>()
    let id = 0
    const request = vi.fn((cb: FrameRequestCallback) => { frames.set(++id, cb); return id })
    const cancel = vi.fn((id: number) => { frames.delete(id) })
    vi.stubGlobal('requestAnimationFrame', request)
    vi.stubGlobal('cancelAnimationFrame', cancel)
    return { frames, request, cancel, flush() {
      const callbacks = [...frames.values()]
      frames.clear()
      callbacks.forEach(cb => cb(16))
    } }
  }

  it('200 个快速文本分片只排一帧，帧内合并一次，Final 同步提交剩余文本', async () => {
    const wrapper = await mountStreaming()
    try {
      const clock = controlledFrames()
      const stream = FakeEventSource.instances[0]
      emitReplayEnd(stream)
      const state = (wrapper.vm as any).$.setupState
      for (let i = 0; i < 200; i++) fire(stream, 'AssistantText', { text: '甲' })
      expect(clock.request).toHaveBeenCalledOnce()
      expect(state.msgs).toHaveLength(1)
      clock.flush()
      expect(state.msgs).toHaveLength(2)
      expect(state.msgs[1].text).toBe('甲'.repeat(200))
      fire(stream, 'AssistantText', { text: '尾字' })
      fire(stream, 'Final', { text: '甲'.repeat(200) + '尾字', rounds: 1, totalMs: 100, usage: USAGE })
      expect(state.msgs.filter((m: any) => m.kind === 'ai')).toHaveLength(1)
      expect(state.msgs[1].text).toBe('甲'.repeat(200) + '尾字')
      expect(clock.frames.size).toBe(0)
      expect(clock.cancel).toHaveBeenCalledOnce()
      await flushPromises()
      expect(wrapper.get('.answer-turn').text()).toContain('甲'.repeat(200) + '尾字')
    } finally { wrapper.unmount() }
  })

  it.each(['MemoryUsed', 'Failed', 'Cancelled', 'ReplayEnd'])('%s 边界同步保留待提交文字并取消帧', async boundary => {
    const wrapper = await mountStreaming()
    try {
      const clock = controlledFrames()
      const stream = FakeEventSource.instances[0]
      emitReplayEnd(stream)
      fire(stream, 'Reasoning', { text: '先检查' })
      fire(stream, 'AssistantText', { text: '完整文字' })
      fire(stream, boundary, { count: 1, message: '结束' })
      const state = (wrapper.vm as any).$.setupState
      expect(state.msgs.find((m: any) => m.kind === 'think').text).toBe('先检查')
      expect(state.msgs.find((m: any) => m.kind === 'ai').text).toBe('完整文字')
      expect(clock.frames.size).toBe(0)
    } finally { wrapper.unmount() }
  })

  it('无 rAF 时直接提交；替换消息和卸载均同步排空并取消待执行帧', async () => {
    const wrapper = await mountStreaming()
    const stream = FakeEventSource.instances[0]
    emitReplayEnd(stream)
    const state = (wrapper.vm as any).$.setupState
    vi.stubGlobal('requestAnimationFrame', undefined)
    fire(stream, 'AssistantText', { text: '降级文字' })
    expect(state.msgs[1].text).toBe('降级文字')
    const clock = controlledFrames()
    fire(stream, 'AssistantText', { text: '替换前' })
    const oldMessages = state.msgs
    state.replaceMessages([])
    expect(oldMessages[1].text).toBe('降级文字替换前')
    expect(clock.frames.size).toBe(0)
    fire(stream, 'AssistantText', { text: '卸载前' })
    const finalMessages = state.msgs
    wrapper.unmount()
    expect(finalMessages[0].text).toBe('卸载前')
    expect(clock.frames.size).toBe(0)
  })

  it('220 条历史默认只挂载末尾 50 条，展开和收起保留全部消息', async () => {
    getSession.mockResolvedValue({ code: 0, data: { id: 9, hostId: null,
      messages: Array.from({ length: 220 }, (_, i) => ({ role: 'user', content: `历史消息-${i + 1}` })),
    } })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    try {
      expect(wrapper.findAll('.turn.me')).toHaveLength(50)
      expect(wrapper.findAll('.turn.me')[0]!.text()).toBe('历史消息-171')
      const toggle = wrapper.get('[data-testid="history-fold-toggle"]')
      expect(toggle.attributes('type')).toBe('button')
      expect(toggle.attributes('aria-expanded')).toBe('false')
      expect(toggle.text()).toBe('展开更早的 170 条消息')
      await toggle.trigger('click')
      expect(wrapper.findAll('.turn.me')).toHaveLength(220)
      expect(toggle.attributes('aria-expanded')).toBe('true')
      expect(wrapper.findAll('.turn.me')[0]!.text()).toBe('历史消息-1')
      await toggle.trigger('click')
      expect(wrapper.findAll('.turn.me')).toHaveLength(50)
    } finally { wrapper.unmount() }
  })

  it.each(['tool', 'report'])('定位被折叠的 %s 自动展开并保留原始消息索引', async kind => {
    const wrapper = await mountStreaming()
    try {
      const state = (wrapper.vm as any).$.setupState
      const target = kind === 'tool'
        ? { id: 'old-tool', kind: 'tool', callId: 'old-call', command: 'pwd', toolName: 'exec_command', pending: true }
        : { id: 'old-report', kind: 'report', fixExecuted: false, report: { severity: 'none', rootCause: '早期结论', evidence: '', fixCommand: '', verify: '', options: [], recommend: '' } }
      state.replaceMessages([target, ...Array.from({ length: 219 }, (_, i) => ({ id: `m-${i}`, kind: 'me', text: `问题-${i}` }))])
      await wrapper.vm.$nextTick()
      expect(wrapper.findAll('.turn.me')).toHaveLength(50)
      const scroll = vi.fn()
      vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(scroll)
      if (kind === 'tool') await state.locateTool('old-tool')
      else await wrapper.get('.report-jump').trigger('click')
      await flushPromises()
      expect(wrapper.get('[data-testid="history-fold-toggle"]').attributes('aria-expanded')).toBe('true')
      expect(wrapper.findAll('.turn.me')).toHaveLength(219)
      expect(scroll).toHaveBeenCalledOnce()
      if (kind === 'report') expect(wrapper.find('#latest-diagnosis-report').exists()).toBe(true)
    } finally { wrapper.unmount(); vi.restoreAllMocks() }
  })

  it('同一句话的多个分片只渲染一个气泡，文字连起来', async () => {
    const wrapper = await mountStreaming()
    const stream = FakeEventSource.instances[0]

    emitReplayEnd(stream)
    for (const piece of ['磁盘', '已用', '98%', '，建议清理日志']) {
      fire(stream, 'AssistantText', { text: piece })
    }
    // 会话结束时不能还有字没显示：Final 到达后文本必须已经全部落在气泡里
    fire(stream, 'Final', { text: '磁盘已用98%，建议清理日志', rounds: 1, totalMs: 100, usage: USAGE })
    await flushPromises()
    await wrapper.vm.$nextTick()

    // 会话里有一条 user 消息 + 一个 AI 气泡（四个分片不能变成四个）
    expect(wrapper.findAll('.turn').length).toBe(2)
    expect(wrapper.text()).toContain('磁盘已用98%，建议清理日志')

    wrapper.unmount()
  })

  it('大段文字一次到达时整段显示，且仍只占一个气泡', async () => {
    const wrapper = await mountStreaming()
    const stream = FakeEventSource.instances[0]
    emitReplayEnd(stream)

    // 模拟「厂商一次吐整句」：60 个字作为一个分片到达
    fire(stream, 'AssistantText', { text: '甲'.repeat(60) })
    await flushPromises()
    await wrapper.vm.$nextTick()

    expect((wrapper.text().match(/甲/g) || []).length).toBe(60)
    // user 消息 + 1 个 AI 气泡：整句不能拆成多段
    expect(wrapper.findAll('.turn').length).toBe(2)

    wrapper.unmount()
  })

  it('无人值守巡检的自动选择会在会话里留一行系统说明', async () => {
    const wrapper = await mountStreaming()
    const stream = FakeEventSource.instances[0]
    emitReplayEnd(stream)

    fire(stream, 'AutoChoice', { text: '已自动选择「整体健康巡检」继续' })
    await flushPromises()
    await wrapper.vm.$nextTick()

    expect(wrapper.text()).toContain('无人值守巡检：已自动选择「整体健康巡检」继续')

    wrapper.unmount()
  })

  it('思考内容与正文各占一个气泡，不混在一起', async () => {
    const wrapper = await mountStreaming()
    const stream = FakeEventSource.instances[0]

    emitReplayEnd(stream)
    fire(stream, 'Reasoning', { text: '先看 ' })
    fire(stream, 'Reasoning', { text: 'df 输出' })
    fire(stream, 'AssistantText', { text: '磁盘满了' })
    fire(stream, 'Final', { text: '磁盘满了', rounds: 1, totalMs: 100, usage: USAGE })
    await flushPromises()
    await wrapper.vm.$nextTick()

    expect(wrapper.findAll('.think-block').length).toBe(1)
    expect(wrapper.text()).toContain('磁盘满了')

    wrapper.unmount()
  })

  it('部署专家带队执行时，执行人头像换成该专家的图案', async () => {
    const wrapper = await mountStreaming()
    const stream = FakeEventSource.instances[0]

    emitReplayEnd(stream)
    fire(stream, 'Executor', { key: 'deploy-ops', name: '部署运维工程师', color: '#f97316' })
    fire(stream, 'AssistantText', { text: '开始安装 nginx' })
    fire(stream, 'Final', { text: '开始安装 nginx', rounds: 1, totalMs: 100, usage: USAGE })
    await flushPromises()
    await wrapper.vm.$nextTick()

    const avatar = wrapper.find('.avatar.executor')
    expect(avatar.exists(), '执行中的 AI 气泡头像应切到专家').toBe(true)
    expect(avatar.find('svg').exists(), '头像应渲染该专家的领域图标').toBe(true)
    expect(avatar.attributes('title'), '鼠标悬停应能看出是谁在执行').toContain('部署运维工程师')

    wrapper.unmount()
  })

  it('工具卡插进来之前_队列里攒着的字要先放完_顺序不能乱', async () => {
    const wrapper = await mountStreaming()
    const stream = FakeEventSource.instances[0]

    emitReplayEnd(stream)
    fire(stream, 'AssistantText', { text: '我先看看日志。' })
    fire(stream, 'ToolCall', {
      callId: 'c1', toolName: 'exec_command', command: 'df -h',
      purpose: '看磁盘', hostId: 1, readOnly: true,
    })
    await flushPromises()
    await wrapper.vm.$nextTick()

    // 文字必须排在工具卡前面，而不是被工具卡压在后面
    const html = wrapper.html()
    expect(html.indexOf('我先看看日志。')).toBeLessThan(html.indexOf('exec_command'))

    wrapper.unmount()
  })

  it('Final 与已流式渲染的内容相同时不再补一条（尾部空白不算不同）', async () => {
    const wrapper = await mountStreaming()
    const stream = FakeEventSource.instances[0]

    // 分片原样拼接会带上尾部换行，而 Final 带的是 trim 过的文本：
    // 两者肉眼一样，按全文比较会判成不同、把同一段话显示两遍。
    emitReplayEnd(stream)
    fire(stream, 'AssistantText', { text: '磁盘已用98%' })
    fire(stream, 'AssistantText', { text: '\n' })
    fire(stream, 'Final', { text: '磁盘已用98%', rounds: 1, totalMs: 100, usage: USAGE })
    await flushPromises()
    await wrapper.vm.$nextTick()

    expect(wrapper.text().match(/磁盘已用98%/g)?.length).toBe(1)

    wrapper.unmount()
  })

  it('Final 带着没渲染过的文本时仍然要补上（降级到一次性调用的情形）', async () => {
    const wrapper = await mountStreaming()
    const stream = FakeEventSource.instances[0]

    emitReplayEnd(stream)
    fire(stream, 'Final', { text: '一次性返回的整段回答', rounds: 1, totalMs: 100, usage: USAGE })
    await flushPromises()
    await wrapper.vm.$nextTick()

    expect(wrapper.text()).toContain('一次性返回的整段回答')

    wrapper.unmount()
  })

  it('切进一个还在跑的会话：补发的内容必须显示（否则进行中的回复整段消失）', async () => {
    // 进行中的会话内容尚未落库（REST 是空的），唯一有内容的是 SSE 补发。
    // 若「补发期间不渲染」，回复会缺段；该前提只对已结束的会话成立。
    getSession.mockResolvedValue({
      code: 0,
      data: {
        id: 9,
        hostId: null,
        running: true, // 后端从任务注册表查出来的：这个会话还在跑
        messages: [{ role: 'user', content: '能干嘛' }],
      },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    expect(stream, '应已建立 SSE 连接').toBeTruthy()

    // 匀速释放靠动画帧驱动，测试里没有真实时钟：用假时钟推几帧
    vi.useFakeTimers()
    try {
      vi.stubGlobal('requestAnimationFrame', (cb: FrameRequestCallback) =>
        setTimeout(() => cb(Date.now()), 16) as unknown as number)
      vi.stubGlobal('cancelAnimationFrame', (id: number) => clearTimeout(id))

      // 后端补发进行中的内容（此刻数据库里还没有这些）
      fire(stream, 'AssistantText', { text: '我正在帮你检查磁盘' })
      fire(stream, 'AssistantText', { text: '，请稍等' })

      vi.advanceTimersByTime(200)
      await flushPromises()
      await wrapper.vm.$nextTick()
    } finally {
      vi.useRealTimers()
    }

    expect(wrapper.text()).toContain('我正在帮你检查磁盘，请稍等')

    wrapper.unmount()
  })

  it('切进已结束的会话：补发的旧内容不重复显示（防「历史会话多一份」）', async () => {
    getSession.mockResolvedValue({
      code: 0,
      data: {
        id: 9,
        hostId: null,
        running: false,
        messages: [
          { role: 'user', content: '帮我看看磁盘' },
          { role: 'assistant', content: '磁盘已用 98%' },
        ],
      },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]

    // 服务端把同一条历史又推了一遍
    fire(stream, 'AssistantText', { text: '磁盘已用 98%' })
    await flushPromises()
    await wrapper.vm.$nextTick()

    expect(wrapper.text().match(/磁盘已用 98%/g)?.length).toBe(1)

    wrapper.unmount()
  })

  /**
   * 补发窗口里出来的结论卡是历史内容。
   *
   * <p>这里刻意用「运行中的会话」当场景：它 `replaying` 为 false（补发内容要渲染），
   * 所以只判 `isReplaying` 拦不住 —— 必须用 `catchUp`。
   * 修复前这条用例会让倒计时跑满 60 秒，然后替用户发出一次自动选择（还会花一次模型调用）。
   */
  it.each([30, 60, 120])('补发历史里的结论卡不启动 %i 秒自动选择（P0-3 回归）', async seconds => {
    getMySetting.mockResolvedValue({
      code: 0,
      data: { ...MY_SETTING, autoChooseEnabled: true, autoChooseSeconds: seconds },
    })
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: null, running: true, messages: [] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    expect(stream, '应已建立 SSE 连接').toBeTruthy()

    vi.useFakeTimers()
    try {
      fire(stream, 'Report', {
        severity: 'high',
        rootCause: '磁盘已满',
        evidence: 'df -h /',
        fixCommand: 'rm -f /tmp/x',
        verify: 'df -h /',
        fixExecuted: false,
        options: ['清空日志', '扩容磁盘'],
        recommend: '',
      })
      await flushPromises()
      vi.advanceTimersByTime((seconds + 1) * 1000)
      await flushPromises()
      await wrapper.vm.$nextTick()
    } finally {
      vi.useRealTimers()
    }

    expect(autoChooseMock).not.toHaveBeenCalled()

    wrapper.unmount()
  })
})

describe('诊断台 · 部署交接保留排障上下文', () => {
  let seq = 0
  beforeEach(() => {
    seq = 0
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  })
  afterEach(() => vi.unstubAllGlobals())
  const USAGE = { model: 'test-model', promptTokens: 10, completionTokens: 20, totalTokens: 30,
    contextTokens: 30, contextWindow: 128000, systemTokens: 5, toolsTokens: 2,
    messageTokens: 3, cachedTokens: 0, reasoningTokens: 0 }
  function fire(stream: FakeEventSource, name: string, data: unknown) {
    const event = new MessageEvent(name)
    Object.defineProperty(event, 'data', { value: JSON.stringify(data) })
    Object.defineProperty(event, 'lastEventId', { value: String(++seq) })
    stream.listeners[name]?.forEach(fn => fn(event))
  }
  for (const entry of ['结论推荐项', '模式选择器']) {
    it(`${entry}切到部署后保留目标、结论和修复草稿，不自动执行`, async () => {
      getSession.mockResolvedValue({ code: 0, data: { id: 9, hostId: 2, taskMode: 'DIAGNOSE', running: true,
        messages: [{ role: 'user', content: '网站返回403，不要重启容器。' }] } })
      const { wrapper } = await mountViaRoute('/diagnose?session=9')
      const stream = FakeEventSource.instances[0]
      fire(stream, 'ReplayEnd', {})
      const option = '切到部署模式后只执行 chmod 644，不重启容器'
      fire(stream, 'Report', { reportId: 901, severity: 'medium', rootCause: 'index.html 权限为0000',
        evidence: '', fixCommand: 'chmod 644 /tmp/qa/index.html', verify: 'curl -I http://127.0.0.1:18181/',
        options: [option], recommend: option, fixExecuted: false })
      fire(stream, 'Final', { text: '需要恢复文件权限', rounds: 1, totalMs: 10, usage: USAGE })
      await flushPromises()
      if (entry === '结论推荐项') await wrapper.find('.opt').trigger('click')
      else wrapper.findComponent(PermissionModePicker).vm.$emit('locked-click')
      await flushPromises()
      const state = (wrapper.vm as any).$.setupState
      expect(state.taskMode).toBe('DEPLOY')
      expect(state.hostId).toBe(2)
      expect(state.input).toContain('index.html 权限为0000')
      expect(state.input).toContain('网站返回403，不要重启容器。')
      expect(state.input).toContain('chmod 644 /tmp/qa/index.html')
      expect(state.input).toContain('curl -I http://127.0.0.1:18181/')
      expect(state.running).toBe(false)
      expect(FakeEventSource.instances).toHaveLength(1)
      wrapper.unmount()
    })
  }
})

describe('诊断台 · 切换执行模式只改当前账号', () => {
  beforeEach(() => {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    getSession.mockResolvedValue({ code: 0, data: { id: 42, hostId: null, messages: [] } })
    createSession.mockResolvedValue({ code: 0, data: { id: 42 } })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  /** 挂载后找到模式选择器并模拟用户选了「只读规划」 */
  async function mountAndPickPlan() {
    const { wrapper } = await mountViaRoute('/diagnose?host=2')
    await flushPromises()

    const picker = wrapper.findComponent(PermissionModePicker)
    expect(picker.exists(), '执行模式选择器应已渲染').toBe(true)
    picker.vm.$emit('pick', 'plan')
    await flushPromises()

    return wrapper
  }

  it('诊断会话里审批选择器处于锁定态——审批档位对写操作不生效', async () => {
    const { wrapper } = await mountViaRoute('/diagnose?host=2')
    await flushPromises()

    const picker = wrapper.findComponent(PermissionModePicker)
    expect(picker.exists()).toBe(true)
    expect(picker.props('locked'), '诊断会话应当锁住审批选择器').toBe(true)

    wrapper.unmount()
  })

  it('诊断会话点击审批选择器改为引导切换到部署，而不是静默无效', async () => {
    messageBoxMock.confirm.mockClear()
    const { wrapper } = await mountViaRoute('/diagnose?host=2')
    await flushPromises()

    const picker = wrapper.findComponent(PermissionModePicker)
    picker.vm.$emit('locked-click')
    await flushPromises()

    expect(messageBoxMock.confirm).not.toHaveBeenCalled()
    expect(wrapper.findComponent(PermissionModePicker).props('locked')).toBe(false)

    wrapper.unmount()
  })

  it('普通用户切换模式走个人接口', async () => {
    getMySetting.mockResolvedValue({ code: 0, data: { ...MY_SETTING, isAdmin: false } })
    getMe.mockResolvedValue({ code: 0, data: { admin: false } })

    const wrapper = await mountAndPickPlan()

    expect(updateMyApprovalMode).toHaveBeenCalledWith('plan')
    expect(updateSetting, '普通用户不能改全局设置').not.toHaveBeenCalled()

    wrapper.unmount()
  })

  it('管理员切换模式不会修改全局默认', async () => {
    const wrapper = await mountAndPickPlan()

    expect(updateMyApprovalMode).toHaveBeenCalledExactlyOnceWith('plan')
    expect(updateSetting).not.toHaveBeenCalled()

    wrapper.unmount()
  })

  it('切换到全自动完全放行时，单机未开启文件版本保护则阻断并引导开启', async () => {
    getMySetting.mockResolvedValue({
      code: 0,
      data: {
        ...MY_SETTING,
        isAdmin: false,
        fullAutoAccess: {
          personalMode: true,
          teamEnabled: false,
          allowed: true,
          requiresApproval: false,
          activeGrant: null,
          pendingRequest: null,
        },
      },
    })
    getFileVersions.mockResolvedValue({
      code: 0,
      data: { policy: { enabled: false, paths: [] }, versions: [], canWrite: true },
    })
    messageBoxMock.confirm.mockResolvedValueOnce('confirm')

    const { wrapper, router } = await mountViaRoute('/diagnose?host=2')
    await flushPromises()
    const pushSpy = vi.spyOn(router, 'push').mockResolvedValue(undefined as never)

    wrapper.findComponent(PermissionModePicker).vm.$emit('pick', 'fullAuto')
    await flushPromises()

    expect(getFileVersions).toHaveBeenCalledWith(2)
    expect(updateMyApprovalMode).not.toHaveBeenCalled()
    expect(pushSpy).toHaveBeenCalledWith({ name: 'versions', query: { hostId: '2' } })
    wrapper.unmount()
  })

  it('切换到全自动完全放行时，已开启文件版本保护则放行且始终走个人接口', async () => {
    getMySetting.mockResolvedValue({
      code: 0,
      data: {
        ...MY_SETTING,
        isAdmin: true,
        fullAutoAccess: {
          personalMode: false,
          teamEnabled: true,
          allowed: true,
          requiresApproval: false,
          activeGrant: null,
          pendingRequest: null,
        },
      },
    })
    getFileVersions.mockResolvedValue({
      code: 0,
      data: { policy: { enabled: true, paths: ['/opt/app'] }, versions: [], canWrite: true },
    })
    updateMyApprovalMode.mockResolvedValue({
      code: 0,
      data: { ...MY_SETTING, approvalMode: 'fullAuto' },
    })
    messageBoxMock.confirm.mockResolvedValueOnce('confirm')

    const { wrapper } = await mountViaRoute('/diagnose?host=2')
    await flushPromises()

    wrapper.findComponent(PermissionModePicker).vm.$emit('pick', 'fullAuto')
    await flushPromises()

    expect(updateMyApprovalMode).toHaveBeenCalledWith('fullAuto')
    expect(updateSetting).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('团队版未获批成员选择全自动完全放行时发起管理员审批申请', async () => {
    getMySetting.mockResolvedValue({
      code: 0,
      data: {
        ...MY_SETTING,
        isAdmin: false,
        fullAutoAccess: {
          personalMode: false,
          teamEnabled: true,
          allowed: false,
          requiresApproval: true,
          activeGrant: null,
          pendingRequest: null,
        },
      },
    })
    submitFullAutoAccessRequest.mockResolvedValue({ code: 0, data: { id: 11, status: 'PENDING' } })
    messageBoxMock.prompt.mockResolvedValueOnce({ value: '日常发版需要自动执行' })

    const { wrapper } = await mountViaRoute('/diagnose?host=2')
    await flushPromises()

    wrapper.findComponent(PermissionModePicker).vm.$emit('pick', 'fullAuto')
    await flushPromises()

    expect(submitFullAutoAccessRequest).toHaveBeenCalledWith('日常发版需要自动执行', undefined)
    expect(updateMyApprovalMode).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('对话中不再显示诊断/部署切换入口，任务类型随所选专家自动决定', async () => {
    getSession.mockResolvedValue({
      code: 0,
      data: {
        id: 9,
        hostId: 2,
        messages: [{ role: 'user', content: '你好' }],
      },
    })

    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    await flushPromises()

    expect(wrapper.find('.tb-mode').exists(), '顶部不应再有模式切换').toBe(false)
    expect(wrapper.find('.scene-switch').exists(), '首屏不应再有场景开关').toBe(false)

    wrapper.unmount()
  })
})

/**
 * 切换会话时，上个会话还没显示完的字不能漏进新会话。
 *
 * <p>流式文字先进「匀速释放」队列再上屏。切会话时消息列表被整体替换，
 * 队列里没放出来的字属于旧会话 —— 不清掉的话，下一帧动画帧会把它们推进新会话，
 * 用户看到的是「另一个会话里冒出了上一个会话的回答」。
 */
describe('诊断台 · 切会话不串字', () => {
  function makeEvent(name: string, data: string, lastEventId: string): MessageEvent {
    const e = new MessageEvent(name)
    Object.defineProperty(e, 'data', { value: data, configurable: true })
    Object.defineProperty(e, 'lastEventId', { value: lastEventId, configurable: true })
    return e
  }

  beforeEach(() => {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    createSession.mockResolvedValue({ code: 0, data: { id: 99 } })
  })

  afterEach(() => vi.unstubAllGlobals())

  it('切换会话后，上个会话排队中的流式文字不会出现在新会话里', async () => {
    getSession.mockImplementation((id: number) => Promise.resolve({
      code: 0,
      data: {
        id,
        hostId: null,
        messages: [{ role: 'user', content: id === 9 ? '帮我看看磁盘' : '另一个会话的问题' }],
      },
    }))

    const { wrapper, router } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]

    // 补发结束：补发门放行之后才会渲染流式内容
    for (const fn of stream.listeners['ReplayEnd'] ?? []) {
      fn(makeEvent('ReplayEnd', '{}', '2'))
    }

    // 接管动画帧：让「匀速释放」停在排队状态，字还压在队列里没上屏
    const frames: FrameRequestCallback[] = []
    vi.stubGlobal('requestAnimationFrame', (cb: FrameRequestCallback) => {
      frames.push(cb)
      return frames.length
    })
    vi.stubGlobal('cancelAnimationFrame', () => {})

    stream.listeners['AssistantText']?.forEach((fn) =>
      fn(makeEvent('AssistantText', JSON.stringify({ text: 'QZQ残留' }), '3')))

    expect(wrapper.text(), '字还压在队列里时不该出现在界面上')
      .not.toContain('QZQ残留')

    // 切到另一个会话：消息列表被整体替换
    await router.push('/diagnose?session=10')
    await flushPromises()
    await wrapper.vm.$nextTick()
    expect(wrapper.text()).toContain('另一个会话的问题')

    // 把暂停的动画帧放出来：队列若没清，这段字会被一帧一帧推进新会话
    // （匀速释放每次只放一个字，所以要把帧排干才看得出串字）
    for (let i = 0; i < 30 && frames.length > 0; i++) {
      const batch = frames.splice(0, frames.length)
      batch.forEach((cb) => cb(Date.now()))
      await flushPromises()
    }
    await wrapper.vm.$nextTick()

    // 新会话只有一条用户消息：多出来的气泡就是上个会话的字漏进来了
    expect(wrapper.findAll('.turn').length, '上个会话的流式文字漏进了新会话').toBe(1)
    expect(wrapper.text()).not.toContain('QZQ残留')

    wrapper.unmount()
  })
})

describe('诊断台 · 历史报告模型来源', () => {
  beforeEach(() => {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  })
  afterEach(() => vi.unstubAllGlobals())

  it('导出历史会话时使用会话记录的模型，而不是当前配置的模型', async () => {
    getSession.mockResolvedValue({ code: 0, data: {
      id: 9, hostId: 1, modelUsed: 'history-model-A',
      messages: [{ role: 'user', content: '检查磁盘' }], events: [], remediations: [],
    } })
    const download = vi.spyOn(exportReportUtils, 'downloadReport').mockImplementation(() => {})
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    // 导出入口已收进「导出 ▾」下拉：先展开菜单再点「导出记录」
    await wrapper.get('.export-entry > button').trigger('click')
    const button = wrapper.findAll('button').find((item) => item.text().includes('导出记录'))
    expect(button).toBeTruthy()
    await button!.trigger('click')
    expect(download).toHaveBeenCalledOnce()
    const [filename, content] = download.mock.calls[0]
    expect(filename).toContain('记录预览')
    expect(content).toContain('history-model-A')
    expect(content).not.toContain('test-model')
    download.mockRestore()
    wrapper.unmount()
  })
})

describe('诊断台 · 专家菜单键盘操作', () => {
  beforeEach(() => {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    createSession.mockResolvedValue({ code: 0, data: { id: 99 } })
  })
  afterEach(() => vi.unstubAllGlobals())

  it.each([
    { name: '桌面底部', width: 1920, height: 922, x: 740, y: 860, pageTop: 0 },
    { name: '窄屏右侧不足', width: 390, height: 844, x: 24, y: 770, pageTop: 0 },
    { name: '短视口与页面裁剪', width: 390, height: 400, x: 24, y: 350, pageTop: 160 },
  ])('$name：专家面板完全处于可见区域', async ({ width, height, x, y, pageTop }) => {
    const originalViewport = Object.getOwnPropertyDescriptor(window, 'visualViewport')
    Object.defineProperty(window, 'visualViewport', { configurable: true, value: {
      width, height, offsetLeft: 0, offsetTop: 0, addEventListener: vi.fn(), removeEventListener: vi.fn(),
    } })
    const { wrapper } = await mountViaRoute('/diagnose?host=1')
    const spies: Array<{ mockRestore: () => void }> = []
    try {
      const expert = wrapper.get('.hero .expert-trigger')
      await expert.trigger('click'); await flushPromises()
      const anchor = expert.element as HTMLElement
      const panel = wrapper.get('.expert-panel').element as HTMLElement
      spies.push(vi.spyOn(anchor, 'getBoundingClientRect').mockReturnValue(new DOMRect(x, y, 200, 36)))
      spies.push(vi.spyOn(anchor.parentElement!, 'getBoundingClientRect').mockReturnValue(new DOMRect(x, y, 200, 36)))
      spies.push(vi.spyOn(wrapper.get('.page').element, 'getBoundingClientRect')
        .mockReturnValue(new DOMRect(0, pageTop, width, height - pageTop)))
      Object.defineProperty(panel, 'offsetHeight', { configurable: true, get: () => 270 })
      const composer = wrapper.getComponent({ name: 'DiagnoseComposer' })
      ;(composer.vm as any).$.setupState.placeExpertPanel()
      await wrapper.vm.$nextTick()
      const left = x + parseFloat(panel.style.left)
      const top = y + parseFloat(panel.style.top)
      const renderedHeight = Math.min(270, parseFloat(panel.style.maxHeight))
      expect(left).toBeGreaterThanOrEqual(12)
      expect(left + parseFloat(panel.style.width)).toBeLessThanOrEqual(width - 12)
      expect(top).toBeGreaterThanOrEqual(Math.max(12, pageTop + 8))
      expect(top + renderedHeight).toBeLessThanOrEqual(height - 12)
      expect(panel.style.visibility).toBe('visible')
    } finally {
      wrapper.unmount(); spies.forEach(spy => spy.mockRestore())
      if (originalViewport) Object.defineProperty(window, 'visualViewport', originalViewport)
      else Reflect.deleteProperty(window, 'visualViewport')
    }
  })

  it('专家与附件入口前置到工具栏一级，专家面板可点击或方向键展开并用 Escape 收起', async () => {
    const { wrapper } = await mountViaRoute('/diagnose?host=1')
    expect(wrapper.find('.hero .attach-trigger').exists()).toBe(true)
    const expert = wrapper.get('.hero .expert-trigger')
    expect(expert.attributes('aria-expanded')).toBe('false')
    await expert.trigger('keydown', { key: 'ArrowDown' })
    expect(expert.attributes('aria-expanded')).toBe('true')
    expect(wrapper.find('.hero .expert-search').exists()).toBe(true)
    await wrapper.get('.hero .expert-search').trigger('keydown', { key: 'Escape' })
    expect(wrapper.find('.hero .expert-search').exists()).toBe(false)
    await expert.trigger('click')
    expect(wrapper.find('.hero .expert-search').exists()).toBe(true)
    wrapper.unmount()
  })

  it('挂载到真实 document 时，点击专家按钮冒泡到 document 不会立即把面板关掉，点击外部才关闭', async () => {
    const { wrapper } = await mountViaRoute('/diagnose?host=1')
    document.body.appendChild(wrapper.element)
    try {
      const btn = wrapper.get('.hero .expert-trigger').element as HTMLButtonElement
      btn.dispatchEvent(new MouseEvent('click', { bubbles: true }))
      await flushPromises()
      expect(wrapper.find('.hero .expert-panel').exists()).toBe(true)
      expect(wrapper.find('.hero .expert-search').exists()).toBe(true)

      document.body.dispatchEvent(new MouseEvent('click', { bubbles: true }))
      await flushPromises()
      expect(wrapper.find('.hero .expert-panel').exists()).toBe(false)
    } finally {
      wrapper.element.remove()
      wrapper.unmount()
    }
  })
})


/**
 * A3 新增的六个行为用例：切会话文本槽、快速切换、断线重连、取消、审批、子代理合并。
 * 这些边界在本次拆分前没有自动化覆盖。
 */
describe('诊断台 · 会话与流处理边界（A3）', () => {
  const USAGE = {
    model: 'test-model', promptTokens: 10, completionTokens: 20, totalTokens: 30,
    contextTokens: 30, contextWindow: 128000, systemTokens: 5, toolsTokens: 2,
    messageTokens: 3, cachedTokens: 0, reasoningTokens: 0,
  }

  function makeEvent(name: string, data: string, lastEventId: string): MessageEvent {
    const e = new MessageEvent(name)
    Object.defineProperty(e, 'data', { value: data, configurable: true })
    Object.defineProperty(e, 'lastEventId', { value: lastEventId, configurable: true })
    return e
  }

  let seq = 0
  function fire(stream: FakeEventSource, name: string, data: unknown) {
    seq += 1
    stream.listeners[name]?.forEach((fn) => fn(makeEvent(name, JSON.stringify(data), String(seq))))
  }

  function emitReplayEnd(stream: FakeEventSource) {
    for (const fn of stream.listeners['ReplayEnd'] ?? []) {
      fn(makeEvent('ReplayEnd', '{}', '9999'))
    }
  }

  async function withFastRaf(fn: () => Promise<void>) {
    vi.useFakeTimers()
    vi.stubGlobal('requestAnimationFrame', (cb: FrameRequestCallback) =>
      setTimeout(() => cb(Date.now()), 16) as unknown as number)
    vi.stubGlobal('cancelAnimationFrame', (id: number) => clearTimeout(id))
    try {
      await fn()
    } finally {
      vi.useRealTimers()
      vi.unstubAllGlobals()
    }
  }

  beforeEach(() => {
    FakeEventSource.instances = []
    vi.stubGlobal('EventSource', FakeEventSource)
    listHosts.mockResolvedValue({ code: 0, data: HOSTS })
    getSession.mockReset()
    createSession.mockResolvedValue({ code: 0, data: { id: 99 } })
    seq = 0
  })

  afterEach(() => vi.unstubAllGlobals())

  it('切会话时清掉旧文本槽：新会话的首段文本不会写进旧代理对象', async () => {
    getSession.mockImplementation((id: number) => Promise.resolve({
      code: 0,
      data: id === 9
        ? { id: 9, hostId: null, running: true, messages: [{ role: 'user', content: 'A 会话' }] }
        : { id: 10, hostId: null, running: true, messages: [{ role: 'user', content: 'B 会话' }] },
    }))
    const { wrapper, router } = await mountViaRoute('/diagnose?session=9')
    const streamA = FakeEventSource.instances[0]
    emitReplayEnd(streamA)

    await withFastRaf(async () => {
      fire(streamA, 'AssistantText', { text: 'A 的回复' })
      vi.advanceTimersByTime(200)
      await flushPromises()
      await wrapper.vm.$nextTick()
      expect(wrapper.text()).toContain('A 的回复')

      await router.push('/diagnose?session=10')
      await flushPromises()
      await wrapper.vm.$nextTick()
      const streamB = FakeEventSource.instances[1]
      expect(streamB, '切到会话 10 后应建立第二条连接').toBeTruthy()

      // B 还在跑：补发内容应当直接渲染，且不能续写到 A 的旧气泡
      fire(streamB, 'AssistantText', { text: 'B 的回复' })
      vi.advanceTimersByTime(200)
      await flushPromises()
      await wrapper.vm.$nextTick()
    })

    expect(wrapper.text()).toContain('B 的回复')
    expect(wrapper.text()).not.toContain('A 的回复')
    expect(wrapper.findAll('.turn').length).toBe(2)

    wrapper.unmount()
  })

  it('快速切换：先发出的旧请求后返回时不得覆盖新会话', async () => {
    let resolveNine!: (v: unknown) => void
    const nine = new Promise((resolve) => { resolveNine = resolve })
    getSession.mockImplementation((id: number) => id === 9
      ? nine
      : Promise.resolve({ code: 0, data: { id: 10, hostId: null, messages: [{ role: 'user', content: '十号会话' }] } }))

    const { wrapper, router } = await mountViaRoute('/diagnose?session=9')
    await router.push('/diagnose?session=10')
    await flushPromises()

    resolveNine({ code: 0, data: { id: 9, hostId: null, messages: [{ role: 'user', content: '九号会话' }] } })
    await flushPromises()
    await wrapper.vm.$nextTick()

    expect(wrapper.text()).toContain('十号会话')
    expect(wrapper.text()).not.toContain('九号会话')

    wrapper.unmount()
  })

  it('切换后旧 SSE 终态不能结束或污染新会话', async () => {
    getSession.mockImplementation((id: number) => Promise.resolve({ code: 0, data: {
      id, hostId: null, running: true, messages: [{ role: 'user', content: `会话${id}` }],
    } }))
    const { wrapper, router } = await mountViaRoute('/diagnose?session=9')
    const oldStream = FakeEventSource.instances[0]
    await router.push('/diagnose?session=10'); await flushPromises()
    expect((wrapper.vm as any).$.setupState.running).toBe(true)
    fire(oldStream, 'Final', { text: '旧会话迟到的终态', rounds: 1, totalMs: 10, usage: USAGE })
    await flushPromises()
    expect((wrapper.vm as any).$.setupState.running).toBe(true)
    expect(wrapper.text()).not.toContain('旧会话迟到的终态')
    wrapper.unmount()
  })

  it('断线重连：1500ms 后重建连接，重复补发不产生重复气泡且 running 归零', async () => {
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: null, running: true, messages: [{ role: 'user', content: '检查磁盘' }] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const first = FakeEventSource.instances[0]
    expect(first).toBeTruthy()

    await withFastRaf(async () => {
      fire(first, 'AssistantText', { text: '磁盘已用 98%' })
      vi.advanceTimersByTime(200)
      await flushPromises()

      vi.useFakeTimers()
      first.onopen?.({})
      first.onerror?.({})
      vi.advanceTimersByTime(1600)
      await flushPromises()
      await wrapper.vm.$nextTick()
      const second = FakeEventSource.instances[1]
      expect(second, '断线后应重新换票建流').toBeTruthy()

      // 重连后服务端重推同一段文本，沿用原事件 id；门应挡掉旧序号
      for (const fn of second.listeners['AssistantText'] ?? []) {
        fn(makeEvent('AssistantText', JSON.stringify({ text: '磁盘已用 98%' }), '1'))
      }
      fire(second, 'Final', {
        text: '磁盘已用 98%', rounds: 1, totalMs: 100, usage: USAGE,
      })
      vi.advanceTimersByTime(200)
      await flushPromises()
      await wrapper.vm.$nextTick()
    })

    expect(wrapper.text().match(/磁盘已用 98%/g)?.length).toBe(1)
    expect((wrapper.vm as any).$.setupState.running).toBe(false)

    wrapper.unmount()
  })

  it('正文交互卡与结论选项相同只显示一次，Final和重放不再回灌', async () => {
    getSession.mockResolvedValue({ code: 0, data: { id: 9, hostId: 1, running: true,
      messages: [{ role: 'user', content: '检查服务器' }] } })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    const text = '正常说明。\n```genui\n' + JSON.stringify({ type: 'choice', options: [
      { label: '观察', desc: '记录增量' }, { label: '核对内核', desc: '检查已知问题' },
    ] }) + '\n```'
    const report = { reportId: 901, severity: 'medium', rootCause: '内核异常', evidence: '',
      fixCommand: '', verify: '', options: ['观察', '核对内核'], recommend: '观察', fixExecuted: false }
    fire(stream, 'AssistantText', { text })
    fire(stream, 'Report', report)
    fire(stream, 'Final', { text, rounds: 1, totalMs: 10, usage: USAGE })
    await flushPromises()
    expect(wrapper.findAll('.diagnosis-conclusion')).toHaveLength(1)
    expect(wrapper.findAll('.genui')).toHaveLength(0)
    expect(wrapper.text().match(/正常说明/g)).toHaveLength(1)
    expect(wrapper.findAll('.option-description')).toHaveLength(2)
    const state = (wrapper.vm as any).$.setupState
    state.msgs.find((message: any) => message.kind === 'report').fixExecuted = true
    fire(stream, 'Report', report)
    await flushPromises()
    expect(wrapper.findAll('.diagnosis-conclusion')).toHaveLength(1)
    expect(wrapper.getComponent({ name: 'ConclusionCard' }).props('fixExecuted')).toBe(true)
    wrapper.unmount()
  })

  it('助手正文已包含完整结论且无额外修复操作时，隐藏重复结论卡并在正文头展示状态，同时正文与交互选项左右分栏', async () => {
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: 1, running: true, messages: [{ role: 'user', content: '排查 Docker' }] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    const prose = '### 结论\n\n这台机器上的 Docker 整体运行正常，没有故障。\n\n### 容器清单\n- mysql: Up 3 days\n- halo: Up 3 days\n\n```genui\n'
      + JSON.stringify({
        type: 'choice',
        title: '接下来需要做哪一项？',
        options: [
          { label: '查 MySQL 运行时指标', desc: '只读巡检', recommended: true },
          { label: '就到这，不用继续', desc: '现状已登记完毕' },
        ],
      })
      + '\n```'
    fire(stream, 'AssistantText', { text: prose })
    fire(stream, 'Report', {
      reportId: 902,
      severity: 'none',
      rootCause: '无故障：2 个容器均正常运行 3 天',
      evidence: 'docker ps 显示 Up',
      fixCommand: '',
      verify: 'docker ps',
      options: [],
      recommend: '',
      fixExecuted: false,
    })
    fire(stream, 'Final', { text: prose, rounds: 2, totalMs: 1200, usage: USAGE })
    await flushPromises()
    expect(wrapper.findAll('.diagnosis-conclusion')).toHaveLength(0)
    expect(wrapper.find('.inline-sev-badge').text()).toBe('无异常')
    expect(wrapper.find('#latest-diagnosis-report.answer-turn').exists()).toBe(true)
    expect(wrapper.find('.md.is-split').exists()).toBe(true)
    expect(wrapper.find('.md.is-split .md-main').text()).toContain('Docker 整体运行正常')
    expect(wrapper.find('.md.is-split .md-aside').text()).toContain('接下来需要做哪一项？')
    wrapper.unmount()
  })

  it('运行中的单行过渡短句直接以时间线行呈现，工具启动后不缩回且立即收起流式光标', async () => {
    const frames: FrameRequestCallback[] = []
    vi.stubGlobal('requestAnimationFrame', (cb: FrameRequestCallback) => { frames.push(cb); return frames.length })
    vi.stubGlobal('cancelAnimationFrame', () => {})
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: 1, running: true, messages: [{ role: 'user', content: '查看 mysql 容器情况' }] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]

    fire(stream, 'AssistantText', { text: '我来深挖一下 mysql 容器本身的情况。' })
    frames.splice(0).forEach(cb => cb(16))
    await flushPromises()
    expect(wrapper.findAll('.answer-turn.is-note')).toHaveLength(1)
    expect(wrapper.findAll('.bub.ai.is-card-bub')).toHaveLength(0)
    expect(wrapper.find('.answer-turn.is-note').classes()).toContain('is-streaming')

    fire(stream, 'ToolCall', { callId: 't-1', toolName: 'exec_command', command: 'docker inspect mysql', pending: true })
    await flushPromises()
    expect(wrapper.findAll('.answer-turn.is-note')).toHaveLength(1)
    expect(wrapper.find('.answer-turn.is-note').classes()).not.toContain('is-streaming')

    fire(stream, 'AssistantText', { text: '### 结论\n\n容器运行稳定。' })
    frames.splice(0).forEach(cb => cb(16))
    await flushPromises()
    expect(wrapper.findAll('.bub.ai.is-card-bub')).toHaveLength(1)
    wrapper.unmount()
  })

  it('复用 callId 时按调用分卡，补发去重，失败后迟到的回执只纠正本次', async () => {
    getSession.mockResolvedValue({ code: 0, data: { id: 9, running: true, messages: [] } })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    emitReplayEnd(stream)
    const state = (wrapper.vm as any).$.setupState
    const call = { callId: 'same', toolName: 'exec_command', command: 'first', pending: true }
    const result = { callId: 'same', toolName: 'exec_command', ok: true, exitCode: 0, stdout: 'old' }
    fire(stream, 'ToolCall', call)
    fire(stream, 'ToolCall', { ...call, pending: false, readOnly: true })
    fire(stream, 'ToolResult', result)
    fire(stream, 'Final', { text: '完成', rounds: 1, totalMs: 10, usage: USAGE })
    state.push({ kind: 'me', text: '下一轮' })
    state.running = true
    fire(stream, 'ToolCall', { ...call, command: 'second' })
    stream.listeners.ToolResult?.forEach(fn => fn(makeEvent('ToolResult', JSON.stringify(result), '3')))
    expect(state.executionSteps).toHaveLength(2)
    expect(state.executionSteps[1]).toMatchObject({ command: 'second', done: false, stdout: '' })
    fire(stream, 'Failed', { message: '中断' })
    expect(state.executionSteps[1].unconfirmed).toBe(true)
    fire(stream, 'ToolResult', { ...result, exitCode: 1, ok: false, stdout: 'new' })
    expect(state.executionSteps[0]).toMatchObject({ command: 'first', ok: true, stdout: 'old' })
    expect(state.executionSteps[1]).toMatchObject({ ok: false, exitCode: 1, stdout: 'new', unconfirmed: false })
    wrapper.unmount()
  })

  it('两轮相同命令和 ID 都缺回执时，旧成功不能覆盖任一未确认状态', async () => {
    getSession.mockResolvedValue({ code: 0, data: { id: 9, running: true, messages: [] } })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    emitReplayEnd(stream)
    const state = (wrapper.vm as any).$.setupState
    const call = { callId: 'same', toolName: 'exec_command', command: 'check', pending: true }
    fire(stream, 'ToolCall', call)
    fire(stream, 'Failed', { message: '中断' })
    state.push({ kind: 'me', text: '再检查一次' })
    state.running = true
    fire(stream, 'ToolCall', call)
    fire(stream, 'ToolCall', { ...call, pending: false, readOnly: true })
    expect(state.executionSteps).toMatchObject([{ unconfirmed: true }, { done: false, stdout: '' }])
    fire(stream, 'ToolResult', { callId: 'same', toolName: 'exec_command', ok: true, exitCode: 0, stdout: 'old' })
    expect(state.executionSteps).toMatchObject([
      { unconfirmed: true, ok: false, stdout: '' }, { unconfirmed: true, ok: false, stdout: '' },
    ])
    wrapper.unmount()
  })

  it.each([true, false])('运行中恢复：REST 的第二次调用不能认领首次 SSE 补发的旧成功，持久事件编号 %s', async numbered => {
    const call = { callId: 'same', toolName: 'exec_command', command: 'check', hostId: 1, pending: true }
    const judged = { ...call, pending: false, readOnly: false }
    const result = { callId: 'same', toolName: 'exec_command', ok: true, exitCode: 0, stdout: 'old' }
    getSession.mockResolvedValue({ code: 0, data: { id: 9, running: true, messages: [], events: [
      { id: 101, type: 'ToolCall', data: call }, { id: 102, type: 'ToolCall', data: judged },
      { id: 103, type: 'ToolResult', data: result }, { id: 104, type: 'ToolCall', data: call },
    ] } })
    const requests = chatRequest.mock.calls.length
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    const state = (wrapper.vm as any).$.setupState
    const replay = (storedEventId: number, data: object) => numbered ? { ...data, storedEventId } : data
    fire(stream, 'ToolCall', replay(101, call))
    fire(stream, 'ToolCall', replay(102, judged))
    fire(stream, 'ToolResult', replay(103, result))
    expect(state.executionSteps).toMatchObject([{ stdout: 'old' }, { ok: false, stdout: '' }])
    fire(stream, 'ToolCall', replay(104, call))
    fire(stream, 'AssistantText', { text: '尚未落库的正文' })
    emitReplayEnd(stream)
    expect(state.executionSteps).toHaveLength(2)
    if (numbered) expect(state.executionSteps[1].done).toBe(false)
    else expect(state.executionSteps[1].unconfirmed).toBe(true)
    expect(state.msgs).toContainEqual(expect.objectContaining({ kind: 'ai', text: '尚未落库的正文' }))
    fire(stream, 'ToolCall', replay(105, judged))
    fire(stream, 'ToolResult', replay(106, { ...result, stdout: 'new', ok: false, exitCode: 1 }))
    expect(state.executionSteps).toMatchObject([{ stdout: 'old', ok: true }, { stdout: 'new', ok: false }])
    expect(chatRequest.mock.calls).toHaveLength(requests)
    wrapper.unmount()
  })

  it('补发按库内事件编号精确去重，保留间隙内的新调用和结果，换会话重置', async () => {
    const call = { callId: 'x', toolName: 'exec_command', command: 'check', pending: true }
    const result = { callId: 'x', toolName: 'exec_command', ok: true, exitCode: 0, stdout: 'ok' }
    getSession.mockImplementation((id: number) => Promise.resolve({ code: 0, data: { id, running: true, messages: [],
      events: id === 9 ? [
        { id: 30, type: 'ToolCall', data: call }, { id: 40, type: 'ToolResult', data: result },
        { id: 90, type: 'ToolCall', data: { ...call, callId: 'y' } },
      ] : [] } }))
    const { wrapper, router } = await mountViaRoute('/diagnose?session=9')
    const state = (wrapper.vm as any).$.setupState
    const first = FakeEventSource.instances[0]
    fire(first, 'ToolCall', { ...call, storedEventId: 30 })
    fire(first, 'ToolResult', { ...result, storedEventId: 40 })
    fire(first, 'ToolCall', { ...call, storedEventId: 50 })
    fire(first, 'ToolResult', { ...result, storedEventId: 51 })
    fire(first, 'ToolResult', { ...result, storedEventId: 91, callId: 'y', stdout: 'between' })
    emitReplayEnd(first)
    expect(state.executionSteps).toMatchObject([{ stdout: 'ok' }, { stdout: 'between' }, { stdout: 'ok' }])
    await router.push('/diagnose?session=10')
    await flushPromises()
    const second = FakeEventSource.instances[1]
    fire(second, 'ToolCall', { ...call, storedEventId: 30 })
    fire(second, 'ToolResult', { ...result, storedEventId: 40, stdout: 'other' })
    emitReplayEnd(second)
    expect(state.executionSteps).toMatchObject([{ stdout: 'other' }])
    wrapper.unmount()
  })

  it('已结束会话恢复时，库内编号未见过的真实结果仍可纠正待核对卡片', async () => {
    const call = { callId: 'x', toolName: 'exec_command', command: 'check' }
    getSession.mockResolvedValue({ code: 0, data: { id: 9, running: false, messages: [], events: [
      { id: 7, type: 'ToolCall', data: call }, { id: 8, type: 'Failed', data: {} },
    ] } })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    const state = (wrapper.vm as any).$.setupState
    fire(stream, 'ToolCall', { ...call, storedEventId: 7 })
    const result = { callId: 'x', toolName: 'exec_command', storedEventId: 9, ok: true, exitCode: 0, stdout: 'late' }
    fire(stream, 'ToolResult', result)
    emitReplayEnd(stream)
    fire(stream, 'ToolCall', { ...call, storedEventId: 10 })
    fire(stream, 'ToolResult', result)
    expect(state.executionSteps).toMatchObject([{ stdout: 'late', ok: true }, { done: false, stdout: '' }])
    wrapper.unmount()
  })

  it('旧版补发保留同 ID 不同命令的新卡，不猜测未编号回执的归属', async () => {
    const call = { callId: 'x', toolName: 'exec_command', command: 'old', pending: true }
    const result = { callId: 'x', toolName: 'exec_command', ok: true, exitCode: 0, stdout: 'old' }
    getSession.mockResolvedValue({ code: 0, data: { id: 9, running: true, messages: [], events: [
      { id: 1, type: 'ToolCall', data: call }, { id: 2, type: 'ToolResult', data: result },
    ] } })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    const state = (wrapper.vm as any).$.setupState
    fire(stream, 'ToolCall', call)
    fire(stream, 'ToolResult', result)
    expect(state.msgs).toContainEqual(expect.objectContaining({ kind: 'sys', text: expect.stringContaining('无法区分同号调用') }))
    fire(stream, 'ToolCall', { ...call, command: 'new' })
    fire(stream, 'ToolResult', result)
    emitReplayEnd(stream)
    expect(state.executionSteps).toMatchObject([
      { command: 'old', stdout: 'old' }, { command: 'new', unconfirmed: true, stdout: '' },
    ])
    wrapper.unmount()
  })

  it('下一轮无 ToolCall 的拒绝回执不得覆盖上一轮未确认卡片', async () => {
    getSession.mockResolvedValue({ code: 0, data: { id: 9, running: true, messages: [] } })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    emitReplayEnd(stream)
    const state = (wrapper.vm as any).$.setupState
    fire(stream, 'ToolCall', { callId: 'x', toolName: 'exec_command', command: 'check', storedEventId: 1 })
    fire(stream, 'Failed', { message: '中断' })
    state.push({ kind: 'me', text: '下一轮' })
    state.running = true
    fire(stream, 'ToolResult', { callId: 'x', toolName: 'exec_command', withoutCall: true,
      storedEventId: 2, ok: false, errorMessage: '本次已跳过' })
    expect(state.executionSteps).toMatchObject([{ command: 'check', unconfirmed: true, exitCode: null }])
    fire(stream, 'ToolResult', { callId: 'x', toolName: 'exec_command', storedEventId: 3, ok: true, exitCode: 0 })
    expect(state.executionSteps).toMatchObject([{ command: 'check', ok: true, exitCode: 0 }])
    wrapper.unmount()
  })

  it('已结束会话的旧回执补发不得纠正下一轮同 ID 的未确认卡', async () => {
    const call = { callId: 'same', toolName: 'exec_command', command: 'first' }
    const result = { callId: 'same', toolName: 'exec_command', ok: true, exitCode: 0, stdout: 'old' }
    getSession.mockResolvedValue({ code: 0, data: { id: 9, running: false, messages: [], events: [
      { id: 1, type: 'ToolCall', data: call }, { id: 2, type: 'ToolResult', data: result },
      { id: 3, type: 'ToolCall', data: { ...call, command: 'second' } },
      { id: 4, type: 'Failed', data: { message: '中断' } },
    ] } })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    const state = (wrapper.vm as any).$.setupState
    fire(stream, 'ToolCall', call)
    fire(stream, 'ToolResult', result)
    emitReplayEnd(stream)
    expect(state.executionSteps).toMatchObject([{ stdout: 'old' }, { command: 'second', unconfirmed: true, stdout: '' }])
    fire(stream, 'ToolResult', { ...result, stdout: 'late' })
    expect(state.executionSteps[1]).toMatchObject({ stdout: 'late', unconfirmed: false })
    wrapper.unmount()
  })

  it('取消：重复点击只发一次请求，由真实停止事件收尾并保留已有内容', async () => {
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: null, running: true, messages: [{ role: 'user', content: '检查磁盘' }] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    const state = (wrapper.vm as any).$.setupState

    fire(stream, 'ToolCall', { callId: 'cancel-tool', toolName: 'exec_command', command: 'journalctl -k', pending: true })
    await state.stopRun()
    await state.stopRun()
    await flushPromises()

    expect(cancelChatMock).toHaveBeenCalledWith(9)
    expect(cancelChatMock).toHaveBeenCalledTimes(1)
    expect(state.running, '取消只是请求停止，不能立即自行结束').toBe(true)
    expect(state.stopping).toBe(true)
    expect(wrapper.text()).not.toContain('AI 会在当前步骤结束后停下来')

    fire(stream, 'Cancelled', { message: '已停止' })
    await flushPromises()
    expect(state.running).toBe(false)
    expect(state.stopping).toBe(false)
    expect(wrapper.text()).toContain('检查磁盘')
    expect(wrapper.getComponent({ name: 'DiagnoseToolCard' }).props('tool').cancelled).toBe(true)

    wrapper.unmount()
  })

  it('AI 自审：中风险放行不能显示成低风险', async () => {
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: 2, messages: [{ role: 'user', content: '检查服务配置' }] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    emitReplayEnd(stream)
    fire(stream, 'Review', { callId: 'c1', command: 'systemctl reload nginx', risk: 'MEDIUM', allow: true, reason: '' })
    await flushPromises()
    expect(wrapper.text()).toContain('中风险 · 已放行')
    expect(wrapper.text()).not.toContain('低风险，放行')
    wrapper.unmount()
  })

  it('审批：批准调用 approve 并关窗；网络异常保留弹窗可重试', async () => {
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: 2, messages: [{ role: 'user', content: '改配置' }] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    emitReplayEnd(stream)
    const state = (wrapper.vm as any).$.setupState

    fire(stream, 'Review', { callId: 'another', command: 'other', risk: 'HIGH', allow: false, reason: '拒绝' })
    fire(stream, 'Review', { callId: 'c1', command: 'systemctl reload nginx', risk: 'MEDIUM', allow: false, reason: '需确认' })
    fire(stream, 'ApprovalNeeded', {
      callId: 'c1', toolName: 'exec_command', hostId: 2, hostName: '云靶机B',
      command: 'systemctl reload nginx', reason: '需要重启服务', purpose: '让配置生效',
    })
    await flushPromises()
    expect(state.approvalOpen).toBe(true)
    expect(state.approvalRisk).toBe('MEDIUM')

    await state.onApprove()
    await flushPromises()
    expect(approveMock).toHaveBeenCalledWith(9, 'c1', true)
    expect(state.approvalOpen).toBe(false)

    // 第二次审批：网络异常时弹窗必须保留
    approveMock.mockRejectedValueOnce(new Error('network'))
    fire(stream, 'ApprovalNeeded', {
      callId: 'c2', toolName: 'exec_command', hostId: 2, hostName: '云靶机B',
      command: 'systemctl reload nginx', reason: '需要重启服务', purpose: '让配置生效',
    })
    await flushPromises()
    await state.onApprove()
    await flushPromises()
    expect(state.approvalOpen).toBe(true)
    expect(state.approvalRisk).toBe('')

    wrapper.unmount()
  })

  it('子代理：相邻文本合并、步骤上限 200、usage 累计不丢', async () => {
    getSession.mockResolvedValue({
      code: 0,
      data: { id: 9, hostId: null, messages: [{ role: 'user', content: '排查' }] },
    })
    const { wrapper } = await mountViaRoute('/diagnose?session=9')
    const stream = FakeEventSource.instances[0]
    emitReplayEnd(stream)

    fire(stream, 'Subagent', {
      id: 's1', role: '系统方向', task: '查磁盘', status: 'STARTED',
      summary: null, error: null, durationMs: 0,
    })
    fire(stream, 'SubagentStep', {
      subagentId: 's1', kind: 'text', command: null, purpose: null,
      text: '第一段', ok: null, exitCode: null, durationMs: 0, hostId: null,
    })
    fire(stream, 'SubagentStep', {
      subagentId: 's1', kind: 'text', command: null, purpose: null,
      text: '第二段', ok: null, exitCode: null, durationMs: 0, hostId: null,
    })
    fire(stream, 'SubagentStep', {
      subagentId: 's1', kind: 'usage', command: null, purpose: null,
      text: '120', ok: null, exitCode: null, durationMs: 0, hostId: null,
    })
    for (let i = 0; i < 205; i += 1) {
      fire(stream, 'SubagentStep', {
        subagentId: 's1', kind: 'tool', command: `echo ${i}`, purpose: null,
        text: null, ok: true, exitCode: 0, durationMs: 1, hostId: null,
      })
    }
    await flushPromises()

    const agent = (wrapper.vm as any).$.setupState.subagents[0]
    expect(agent.steps.length, '步骤上限 200').toBe(200)
    expect(agent.steps[0].text, '相邻文本应合并').toBe('第一段第二段')
    expect(agent.tokens, 'usage 只累计不展示为步骤').toBe(120)

    wrapper.unmount()
  })
})

it('模型菜单协作开关对接SOLO/PANEL，并保留现有草稿', async () => {
  FakeEventSource.instances = []
  vi.stubGlobal('EventSource', FakeEventSource)
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  getSession.mockResolvedValue({ code: 0, data: { id: 9, hostId: 1, collabMode: 'SOLO', messages: [{ role: 'user', content: '历史问题' }] } })
  const { wrapper } = await mountViaRoute('/diagnose?session=9')
  await wrapper.get('textarea').setValue('需要保留的草稿')
  const state = (wrapper.vm as any).$.setupState
  await state.setCollaboration(true); await flushPromises()
  expect(state.collabMode).toBe('PANEL')
  expect(state.sessionId).toBeNull()
  expect(wrapper.get('textarea').element.value).toBe('需要保留的草稿')
  expect(wrapper.getComponent({ name: 'ModelPicker' }).props('collaborationEnabled')).toBe(true)
  await state.setCollaboration(false); await flushPromises()
  expect(state.collabMode).toBe('SOLO')
  expect(state.summonedKeys).toEqual([])
  wrapper.unmount()
  vi.unstubAllGlobals()
})
it('任务运行中禁止切换协作方式，录音回填过程中禁止发送半截问题', async () => {
  FakeEventSource.instances = []
  vi.stubGlobal('EventSource', FakeEventSource)
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  getSession.mockResolvedValue({ code: 0, data: { id: 9, hostId: 1, running: true, collabMode: 'SOLO', messages: [{ role: 'user', content: '历史问题' }] } })
  const { wrapper } = await mountViaRoute('/diagnose?session=9')
  const state = (wrapper.vm as any).$.setupState
  await state.setCollaboration(true)
  expect(state.collabMode).toBe('SOLO')
  expect(state.sessionId).toBe(9)
  expect(wrapper.getComponent({ name: 'ModelPicker' }).props('collaborationDisabled')).toBe(true)
  await wrapper.get('textarea').setValue('分段识别出的文字')
  wrapper.getComponent({ name: 'VoiceInput' }).vm.$emit('active', true)
  await flushPromises()
  expect(wrapper.get('[aria-label="发送消息"]').attributes('disabled')).toBeDefined()
  wrapper.getComponent({ name: 'VoiceInput' }).vm.$emit('active', false)
  await flushPromises()
  expect(wrapper.get('[aria-label="发送消息"]').attributes('disabled')).toBeUndefined()
  wrapper.unmount()
  vi.unstubAllGlobals()
})

it('拖拽文件进入对话区显示上传遮罩动画，离开后自动收起，并支持同轮记忆提示去重', async () => {
  FakeEventSource.instances = []
  vi.stubGlobal('EventSource', FakeEventSource)
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  getSession.mockResolvedValue({
    code: 0,
    data: {
      id: 9,
      hostId: 1,
      messages: [{ role: 'user', content: '排查日志' }],
      events: [
        { id: 1, type: 'MemoryUsed', data: { count: 20 } },
        { id: 2, type: 'MemoryUsed', data: { count: 20 } },
      ],
    },
  })
  const { wrapper } = await mountViaRoute('/diagnose?session=9')
  try {
    expect(wrapper.findAll('.memory-pill')).toHaveLength(1)
    expect(wrapper.text()).toContain('已关联 20 条运维记忆')
    const page = wrapper.get('.diagnosis-workspace')
    await page.trigger('dragenter', { dataTransfer: { types: ['Files'] } })
    await flushPromises()
    expect(wrapper.find('.drop-overlay').exists()).toBe(true)
    expect(wrapper.text()).toContain('松开鼠标上传附件')
    await page.trigger('dragleave')
    await flushPromises()
    expect(wrapper.find('.drop-overlay').exists()).toBe(false)
  } finally {
    wrapper.unmount()
    vi.unstubAllGlobals()
  }
})

it('从总览发起全部主机 AI 诊断时，自动切到「全部主机」并预填集群诊断草稿', async () => {
  listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  const route = resourceChat({ allHosts: true }, '请对全部主机进行统一诊断', false) as { query: { resource: string } }
  const { wrapper } = await mountViaRoute('/diagnose?resource=' + route.query.resource)
  try {
    expect(wrapper.get('.tb-host').text()).toContain('全部主机')
    expect(wrapper.get('textarea').element.value).toBe('请对全部主机进行统一诊断')
  } finally {
    wrapper.unmount()
  }
})

import { mount, flushPromises } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import ReleaseView from '@/views/deploy/ReleaseView.vue'
import { bestCoveredProject } from './releasePresentation'
import { takeResourceChat } from '@/utils/resourceChat'
import { workspaceKey } from '@/utils/workspace'

const mock = vi.hoisted(() => ({
  load: vi.fn(),
  schedule: vi.fn(),
  action: vi.fn(),
  review: vi.fn(),
  sites: vi.fn(),
  hosts: vi.fn(), groups: vi.fn(), directory: vi.fn(), createProject: vi.fn(),
  push: vi.fn(),
  query: {} as Record<string, string>,
}))
vi.mock('@/api/host', () => ({
  listHosts: mock.hosts,
}))
vi.mock('@/api/hostGroup', () => ({ listHostGroups: mock.groups }))
vi.mock('@/api/websiteReleases', () => ({
  listWebsiteClusterDirectory: mock.directory,
  listWebsiteClusters: mock.sites, deployWebsiteCluster: vi.fn(), reconcileWebsiteCluster: vi.fn(),
  withdrawWebsiteCluster: vi.fn(), reviewWebsiteCluster: vi.fn(),
}))
vi.mock('@/api/releases', () => ({
  loadReleases: mock.load,
  scheduleRelease: mock.schedule,
  releaseAction: mock.action,
  reviewRelease: mock.review,
  archivePackage: vi.fn(),
  draftRelease: vi.fn(),
  releaseDifference: async () => ({ code: 0, data: '新增2项' }),
  createReleaseProject: mock.createProject,
  createReleaseTarget: vi.fn(),
}))
vi.mock('vue-router', async () => {
  const { reactive } = await import('vue')
  mock.query = reactive(mock.query)
  return {
  routerKey: Symbol(), useRoute: () => ({ name: 'releases', query: mock.query }),
  useRouter: () => ({ push: mock.push }),
  }
})

const info = {
  writable: true,
  projects: [{ id: 'p', name: '商城', kind: 'JAR', scopeKey: 'user:a' }],
  targets: [{ id: 't', projectId: 'p', name: '测试环境', hostId: 3, port: 8080, innerPort: 8080, healthPath: '/health', lastGood: null }],
  packages: [{ id: 'v', projectId: 'p', version: '1.0', filename: 'shop.jar', digest: '0123456789abcdef0123456789', sizeBytes: 2048, uploader: 'a', createdMs: 1730000000000, available: true }],
  runs: [],
  reviews: [],
}

const stubs = {
  'el-dialog': { props: ['modelValue', 'title'], template: '<div v-if="modelValue" class="stub-dialog"><h4>{{ title }}</h4><slot /></div>' },
  'el-button': { props: ['nativeType', 'disabled', 'type'], template: '<button :type="nativeType || \'button\'" :disabled="disabled"><slot /></button>' },
  RouterLink: { template: '<a><slot /></a>' },
}

beforeEach(() => {
  mock.load.mockReset()
  mock.schedule.mockReset()
  mock.action.mockReset()
  mock.review.mockReset()
  mock.sites.mockReset().mockResolvedValue({ code: 0, data: [] })
  mock.hosts.mockReset().mockResolvedValue({code:0,data:[{id:3,name:'测试机',createdBy:'a',teamId:7}]})
  mock.groups.mockReset().mockResolvedValue({code:0,data:[]})
  mock.directory.mockReset()
  mock.createProject.mockReset()
  Object.keys(mock.query).forEach(k => delete mock.query[k])
  mock.push.mockReset()
  localStorage.setItem(workspaceKey('aiops.username'), 'reviewer-b')
})

it('uses the chosen environment and a fixed Beijing instant for one timed release', async () => {
  mock.load.mockResolvedValue({ code: 0, data: info })
  mock.schedule.mockResolvedValue({ code: 0, data: 'run' })
  const w = mount(ReleaseView, { global: { stubs } })
  try {
    await flushPromises()
    await w.findAll('button').find((b) => b.text() === '创建发布计划')!.trigger('click')
    await w.get('input[value="timer"]').setValue()
    await w.get('input[type="datetime-local"]').setValue('2099-12-01T22:00')
    await w.get('form').trigger('submit')
    await flushPromises()
    expect(mock.schedule).toHaveBeenCalledWith({
      targetId: 't',
      packageId: 'v',
      scheduledMs: Date.UTC(2099, 11, 1, 14),
      recovery: false,
      requestId: expect.any(String),
    })
  } finally {
    w.unmount()
  }
})

it('carries the selected release into AI and restores the unsent timed plan', async () => {
  mock.schedule.mockClear()
  mock.load.mockResolvedValue({ code: 0, data: info })
  const w = mount(ReleaseView, { global: { stubs } })
  await flushPromises()
  await w.findAll('button').find((b) => b.text() === '创建发布计划')!.trigger('click')
  await w.get('input[value="timer"]').setValue()
  await w.get('input[type="datetime-local"]').setValue('2099-12-01T22:00')
  await w.findAll('button').find((b) => b.text() === 'AI 发布前检查')!.trigger('click')
  await flushPromises()
  const id = mock.push.mock.calls.at(-1)![0].query.resource
  const context = takeResourceChat(id)
  expect(context?.target).toEqual({ hostId: 3 })
  expect(context?.prompt).toContain('0123456789abcdef0123456789')
  expect(context?.prompt).toContain('新增2项')
  expect(context?.prompt).toContain('2099-12-01T22:00 北京时间')
  expect(context?.start).toBe(false)
  w.unmount()
  mock.query.resumeRelease = id
  const returned = mount(ReleaseView, { global: { stubs } })
  try {
    await flushPromises()
    expect(returned.get<HTMLInputElement>('input[type="datetime-local"]').element.value).toBe('2099-12-01T22:00')
    expect(mock.schedule).not.toHaveBeenCalled()
  } finally {
    delete mock.query.resumeRelease
    returned.unmount()
  }
})

it('guides personal project setup and validates upload package extension', async () => {
  mock.load.mockResolvedValue({
    code: 0,
    data: {
      writable: true,
      projects: [{ id: 'p-zip', name: '门户静态站', kind: 'ZIP', scopeKey: 'user:a' }],
      targets: [],
      packages: [],
      runs: [],
      reviews: [],
    },
  })
  const w = mount(ReleaseView, { global: { stubs } })
  try {
    await flushPromises()
    expect(w.text()).toContain('个人空间')
    expect(w.text()).toContain('发布准备进度')
    expect(w.text()).toContain('尚未配置发布环境')
    expect(w.text()).toContain('尚未上传可用业务包')

    await w.findAll('button').find((b) => b.text() === '上传业务包')!.trigger('click')
    expect(w.text()).toContain('点击选择文件，或将业务包拖拽到此处')
    expect(w.text()).toContain('index.html')

    const badFile = new File(['bad'], 'app.jar', { type: 'application/java-archive' })
    const input = w.get('input[type="file"]')
    Object.defineProperty(input.element, 'files', { value: [badFile], configurable: true })
    await input.trigger('change')
    expect(w.get('[role="alert"]').text()).toContain('.zip')
  } finally {
    w.unmount()
  }
})

it('从静态网站项目和团队复核入口均可找到集群申请，切换项目后移除网站集群页签', async () => {
  mock.load.mockResolvedValue({ code: 0, data: { ...info, projects: [
    { id: 'p', name: '网站', kind: 'ZIP', scopeKey: 'team:7' },
    { id: 'p2', name: '应用', kind: 'JAR', scopeKey: 'team:7' },
  ] } })
  mock.sites.mockResolvedValue({ code: 0, data: [{
    id: 's', projectId: 'p', groupId: 6, groupName: '网站服务集群', gatewayName: '网关', gatewayAddress: '192.0.2.1',
    packageId: 'v', activePackageId: null, listenPort: 80, operation: 'DEPLOY', status: 'REVIEW', actor: '申请人', nodes: [],
  }] })
  const w = mount(ReleaseView, { global: { stubs } })
  try {
    await flushPromises()
    expect(mock.sites).toHaveBeenCalledWith('p',3)
    expect(w.text()).toContain('有 1 条团队发布申请等待您复核')
    await w.findAll('button').find(b => b.text() === '立即复核')!.trigger('click')
    expect(w.text()).toContain('网站集群待复核')
    expect(w.text()).toContain('网站服务集群')
    await w.findAll('button').find(b => b.text() === '网站集群')!.trigger('click')
    expect(w.text()).toContain('部署网站集群')
    await w.get('select[aria-label="项目"]').setValue('p2')
    expect(w.findAll('button').some(b => b.text() === '网站集群')).toBe(false)
    expect(w.text()).not.toContain('部署网站集群')
  } finally { w.unmount() }
})

const groupFixture = {id:8,name:'业务集群',type:'CLUSTER',scopeKey:'team:7',hostId:3,hostIds:[3,9]}
it('集群覆盖只计不同的成员主机，忽略其它项目与组外主机，同分取首项', () => {
  const projects = ['a','b','c'].map(id => ({id, name:id, kind:'ZIP' as const, scopeKey:'team:7'}))
  const targets = ['a','a','a','c','c','b','b','other'].map((projectId,i) =>
    ({...info.targets[0],id:String(i),projectId,hostId:[3,3,22,3,9,9,3,9][i]}))
  expect(bestCoveredProject(projects,targets,[3,9])).toBe(projects[1])
  expect(bestCoveredProject(projects,targets,[])).toBe(projects[0])
  expect(bestCoveredProject(projects,[],[3,9])).toBe(projects[0])
  expect(bestCoveredProject([],targets,[3,9])).toBeUndefined()
})
function fromCluster() {
  Object.assign(mock.query,{tab:'sites',groupId:'8',host:'9'})
  mock.hosts.mockResolvedValue({code:0,data:[3,9].map(id=>({id,name:'节点'+id,createdBy:'a',teamId:7}))})
  mock.groups.mockResolvedValue({code:0,data:[groupFixture]})
  return {contexts:[{scopeKey:'team:7',hostId:3,writable:true}],projects:[],groups:[groupFixture],sites:[]}
}

it('接收集群来源后切到真实成员、选环境覆盖较全的 ZIP 项目并预选逻辑组', async () => {
  mock.directory.mockResolvedValue({code:0,data:fromCluster()})
  mock.load.mockResolvedValue({code:0,data:{...info,projects:[
    {...info.projects[0],id:'jar',kind:'JAR',scopeKey:'team:7'},
    {id:'blank',name:'空 ZIP',kind:'ZIP',scopeKey:'team:7'},
    {id:'p',name:'原站',kind:'ZIP',scopeKey:'team:7'},
  ]}})
  const w=mount(ReleaseView,{global:{stubs}})
  try {
    await flushPromises()
    expect(mock.load).toHaveBeenCalledWith(9)
    expect(w.get<HTMLSelectElement>('select[aria-label="项目"]').element.value).toBe('p')
    expect(w.get<HTMLSelectElement>('.wc-form select').element.value).toBe('8')
    expect(mock.schedule).not.toHaveBeenCalled()
    await w.get('select[aria-label="项目"]').setValue('blank');await flushPromises()
    expect(w.get<HTMLSelectElement>('.wc-form select').element.value).toBe('8')
  } finally { w.unmount() }
})

it('原空间只有 JAR 时创建 ZIP，创建后仍停在原集群，迟到的旧组读取不会覆盖新路由', async () => {
  const directory=fromCluster()
  let stale!: (result:unknown)=>void
  mock.directory.mockImplementationOnce(()=>new Promise(r=>{stale=r})).mockResolvedValue({code:0,data:directory})
  mock.load.mockResolvedValue({code:0,data:{...info,projects:[{id:'jar',name:'应用',kind:'JAR',scopeKey:'team:7'}]}})
  const w=mount(ReleaseView,{global:{stubs}})
  try {
    await flushPromises()
    mock.query.host='3'
    await flushPromises()
    stale({code:0,data:{...directory,groups:[]}});await flushPromises()
    expect(w.text()).toContain('该发布空间尚无静态 ZIP 项目')
    await w.findAll('button').find(b=>b.text()==='创建静态 ZIP 项目')!.trigger('click')
    await w.get('#rel-project-name').setValue('网站')
    mock.createProject.mockResolvedValue({code:0,data:'new-zip'})
    mock.load.mockResolvedValue({code:0,data:{...info,projects:[{id:'new-zip',name:'网站',kind:'ZIP',scopeKey:'team:7'}]}})
    await w.get('form').trigger('submit');await flushPromises()
    expect(mock.createProject).toHaveBeenCalledWith({hostId:3,name:'网站',kind:'ZIP'})
    expect(w.get<HTMLSelectElement>('.wc-form select').element.value).toBe('8')
    expect(mock.schedule).not.toHaveBeenCalled()
  } finally { w.unmount() }
})

it('原逻辑集群不可见时不加载其他空间的项目，也不提供创建动作', async () => {
  const directory=fromCluster()
  mock.directory.mockResolvedValue({code:0,data:{...directory,groups:[]}})
  const w=mount(ReleaseView,{global:{stubs}})
  try {
    await flushPromises()
    expect(w.get('[role="alert"]').text()).toContain('原逻辑集群不可用')
    expect(mock.load).not.toHaveBeenCalled()
    expect(w.findAll('button').some(b=>b.text()==='创建静态 ZIP 项目')).toBe(false)
  } finally { w.unmount() }
})

it('renders team review workflow banner, tab, and approval submission', async () => {
  mock.load.mockResolvedValue({
    code: 0,
    data: {
      writable: true,
      projects: [{ id: 'p-team', name: '支付网关', kind: 'DOCKER', scopeKey: 'team:7' }],
      targets: [{ id: 't-prod', projectId: 'p-team', name: '生产环境', hostId: 3, port: 9090, innerPort: 8080, healthPath: '/actuator/health', lastGood: 'v1' }],
      packages: [{ id: 'v1', projectId: 'p-team', version: '2.1.0', filename: 'pay-2.1.0.tar', digest: 'a'.repeat(64), sizeBytes: 10485760, uploader: 'alice', createdMs: 1730000000000, available: true }],
      runs: [{ id: 'r1', targetId: 't-prod', packageId: 'v1', actor: 'alice', scheduledMs: 1730001000000, startedMs: null, endedMs: null, status: 'REVIEW', stage: '待团队复核', detail: '', recovery: false }],
      reviews: [{ runId: 'r1', reviewer: null, note: null, reviewedMs: null, immediateRequest: true }],
    },
  })
  mock.review.mockResolvedValue({ code: 0, data: null })
  const w = mount(ReleaseView, { global: { stubs } })
  try {
    await flushPromises()
    expect(w.text()).toContain('团队空间 · 双人复核')
    expect(w.text()).toContain('有 1 条团队发布申请等待您复核')

    await w.findAll('button').find((b) => b.text() === '立即复核')!.trigger('click')
    expect(w.text()).toContain('团队发布复核')
    expect(w.text()).toContain('批准后立即执行')

    await w.get('#rel-review-note').setValue('已核对端口映射与镜像摘要')
    await w.get('form').trigger('submit')
    await flushPromises()
    expect(mock.review).toHaveBeenCalledWith('r1', true, '已核对端口映射与镜像摘要')
  } finally {
    w.unmount()
  }
})

it.each([
  [false, '当前实例未开启项目发布'],
  [true, '当前账号对所选主机只有查看权限'],
] as const)('空项目区能说明是否为实例开关限制 %s', async (releaseEnabled, message) => {
  mock.load.mockResolvedValue({code:0, data:{...info,projects:[],targets:[],packages:[],runs:[],releaseEnabled,writable:false}})
  const w=mount(ReleaseView,{global:{stubs}})
  try {
    await flushPromises()
    expect(w.get('.rel-muted-note').text()).toContain(message)
    expect(w.get('.rel-onboard-steps').element.nextElementSibling).toBe(w.get('.rel-muted-note').element)
    expect(w.findAll('button').find(b=>b.text().includes('新建项目'))!.attributes('disabled')).toBeDefined()
    expect(mock.createProject).not.toHaveBeenCalled()
  } finally { w.unmount() }
})

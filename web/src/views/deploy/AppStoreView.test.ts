import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
const mocks = vi.hoisted(() => ({ listHosts: vi.fn(), getApps: vi.fn(), installApp: vi.fn(), installProgress: vi.fn(), error: vi.fn(), push:vi.fn(), confirm:vi.fn(), control:vi.fn() }))
vi.mock('vue-router', () => ({ routerKey: Symbol(), useRoute: () => ({ query: {} }), useRouter:() => ({push:mocks.push}) }))
vi.mock('@/api/host', () => ({ listHosts: mocks.listHosts }))
vi.mock('@/api/appstore', () => ({ getApps: mocks.getApps, installApp: mocks.installApp, installProgress: mocks.installProgress, controlApp: mocks.control, uninstallApp: vi.fn() }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { error: mocks.error, warning: vi.fn(), success: vi.fn() }, ElMessageBox: { confirm: mocks.confirm } }))
import AppStoreView from '@/views/deploy/AppStoreView.vue'
import {takeResourceChat} from '@/utils/resourceChat'
import type {AppItem} from '@/api/appstore'

const app:AppItem = {key:'nginx',name:'Nginx',summary:'Web 服务',category:'WEB',categoryLabel:'网站',containerPort:'80',defaultPort:8080,
  note:null,versions:[{tag:'stable',label:'stable',note:null}],installed:false,running:false,hostPort:0,installedTag:null}
function page() { return shallowMount(AppStoreView, { global:{directives:{loading:{}}} }) }
function hostCatalog(item:AppItem, available=true) {
  mocks.listHosts.mockResolvedValue({code:0,data:[{id:1,name:'甲'},{id:2,name:'乙'}]})
  mocks.getApps.mockResolvedValue({code:0,data:{dockerAvailable:available,apps:[item]}})
}
type Workbench = {
  openInstall:(app:AppItem)=>void; submitInstall:()=>Promise<void>; openProgress:(app:AppItem)=>void;
  control:(app:AppItem,action:'stop')=>Promise<void>; selectHost:(id:number)=>Promise<void>;
  installStage:string; installHeadline:string; installOpen:boolean; installFailReason:string; installLog:string[]; diagnoseInstall:()=>void;
  view:string; keyword:string; shownApps:AppItem[]
}

describe('应用安装轮询生命周期', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    mocks.listHosts.mockResolvedValue({ code: 0, data: [] })
    mocks.getApps.mockResolvedValue({ code: 0, data: null })
  })
  afterEach(() => { vi.useRealTimers() })
  it('按默认端口和版本搜索，安装参数从目录读取', async () => {
    const item = { ...app, key:'postgres', defaultPort:5432, versions:[{tag:'16-alpine',label:'16',note:null}],
      envFields:[{key:'POSTGRES_PASSWORD',label:'管理员口令',required:true,secret:true,placeholder:null,defaultVal:null}] }
    hostCatalog(item)
    const w = page()
    await flushPromises()
    const vm = w.vm as unknown as Workbench & { installForm: { env:Record<string,string> } }
    vm.keyword = '5432'
    expect(vm.shownApps).toHaveLength(1)
    vm.keyword = '16-alpine'
    expect(vm.shownApps).toHaveLength(1)
    vm.openInstall(item)
    expect(vm.installForm.env).toEqual({POSTGRES_PASSWORD:''})
    await vm.submitInstall()
    expect(mocks.installApp).not.toHaveBeenCalled()
    w.unmount()
  })
  it('卸载后停止轮询，迟到的部署进度不会写入页面', async () => {
    let resolve!: (value: unknown) => void
    mocks.installProgress.mockReturnValue(new Promise(r => { resolve = r }))
    const wrapper = shallowMount(AppStoreView, { global: { directives: { loading: {} } } })
    await flushPromises()
    const vm = wrapper.vm as unknown as { startPolling: (host: number, key: string) => void; installLog: string[] }
    vm.startPolling(1, 'fixture')
    expect(mocks.installProgress).toHaveBeenCalledTimes(1)
    expect(vi.getTimerCount()).toBe(1)
    wrapper.unmount()
    expect(vi.getTimerCount()).toBe(0)
    resolve({ code: 0, data: { done: true, success: true, log: ['late'] } })
    await flushPromises()
    expect(vm.installLog).toEqual([])
    expect(mocks.getApps).not.toHaveBeenCalled()
  })
  it('提交安装后卸载，迟到的成功响应不会启动新轮询', async () => {
    let resolve!: (value: unknown) => void
    mocks.installApp.mockReturnValue(new Promise(r => { resolve = r }))
    hostCatalog(app)
    const wrapper = page()
    await flushPromises()
    const vm = wrapper.vm as unknown as Workbench
    vm.openInstall(app)
    const pending = vm.submitInstall()
    expect(mocks.installApp).toHaveBeenCalledTimes(1)
    wrapper.unmount()
    resolve({ code: 0, data: { runId: 'test' } })
    await pending
    expect(mocks.installProgress).not.toHaveBeenCalled()
    expect(vi.getTimerCount()).toBe(0)
  })
  it('关闭进度再打开，仍按同一 runId 查询且不会重复安装', async () => {
    const item = {...app,installState:'running' as const,runId:'7e7aa7ec-da11-4025-8a07-d36898a64ca1'}
    hostCatalog(item)
    mocks.installProgress.mockResolvedValue({code:0,data:{log:['进行中'],done:false}})
    const w = page(); await flushPromises()
    const vm = w.vm as unknown as Workbench
    vm.openProgress(item); await flushPromises()
    vm.installOpen = false
    await flushPromises()
    expect(vi.getTimerCount()).toBe(0)
    vm.view = 'deployments'; await flushPromises()
    vm.openProgress(vm.shownApps[0]!); await flushPromises()
    expect(mocks.installProgress.mock.calls).toEqual([[1,'nginx',item.runId],[1,'nginx',item.runId]])
    expect(mocks.installApp).not.toHaveBeenCalled()
    w.unmount()
  })
  it('反复读取失败达到时限后状态为待核对，AI 草稿不含原始错误或部署日志', async () => {
    const item = {...app,installState:'failed' as const, runId:'fe13891e-f205-46fd-a8e2-6bc802600c95'}
    hostCatalog(item); const now = vi.spyOn(Date,'now'); now.mockReturnValue(1000)
    mocks.installProgress.mockResolvedValue({code:500,message:'SENSITIVE_REMOTE_OUTPUT'})
    const w = page(); await flushPromises(); const vm=w.vm as unknown as Workbench
    vm.openProgress(item); await flushPromises()
    now.mockReturnValue(1000 + 35*60000)
    await vi.advanceTimersByTimeAsync(1300)
    expect(vm.installStage).toBe('unknown'); expect(vi.getTimerCount()).toBe(0)
    vm.diagnoseInstall()
    const request=takeResourceChat(mocks.push.mock.calls[0]![0].query.resource)
    expect(request).toMatchObject({target:{hostId:1},start:false})
    expect(request?.prompt).toContain('Nginx')
    expect(request?.prompt).not.toContain('SENSITIVE_REMOTE_OUTPUT')
    w.unmount(); now.mockRestore()
  })
  it('区分 HTTP 验收与只读到旧版安装命令退出', async () => {
    const item = {...app, installState:'done' as const, runId:'old'}
    hostCatalog(item)
    const w = page(); await flushPromises(); const vm = w.vm as unknown as Workbench
    mocks.installProgress.mockResolvedValue({code:0, data:{done:true,success:true,running:true,check:'http'}})
    vm.openProgress(item); await flushPromises()
    expect(vm.installHeadline).toContain('HTTP 已响应')
    vm.installOpen = false; await flushPromises()
    mocks.installProgress.mockResolvedValue({code:0, data:{done:true,success:true,running:false}})
    vm.openProgress(item); await flushPromises()
    expect(vm.installHeadline).toContain('旧记录仅确认安装命令结束，容器当前未运行')
    w.unmount()
  })
  it('Docker 不可用时保留可检索的目录，但不能打开安装操作',async()=>{
    hostCatalog(app,false);const w=page();await flushPromises();const vm=w.vm as unknown as Workbench
    vm.keyword='网站';expect(vm.shownApps.map(a=>a.key)).toEqual(['nginx'])
    vm.openInstall(app);expect(vm.installOpen).toBe(false)
    vm.keyword='unmatched';expect(vm.shownApps).toEqual([])
    w.unmount()
  })
  it('确认启停期间换过主机，即使回到原主机也不提交旧操作',async()=>{
    const item={...app,installed:true,running:true}
    hostCatalog(item);const w=page();await flushPromises();const vm=w.vm as unknown as Workbench
    let finish!:()=>void;mocks.confirm.mockReturnValueOnce(new Promise<void>(r=>{finish=r}))
    const pending=vm.control(item,'stop')
    await vm.selectHost(2);await vm.selectHost(1);finish();await pending
    expect(mocks.control).not.toHaveBeenCalled();w.unmount()
  })
})

describe('部署记录清空', () => {
  const done = {...app, installed:true, running:true, installState:'done' as const, runId:'run1'}
  beforeEach(() => {
    vi.clearAllMocks()
    localStorage.clear()
    localStorage.setItem('aiops.username', 'alice')
    hostCatalog(done)
  })
  afterEach(() => localStorage.clear())

  it('确认后只清空当前主机已结束的回执，清空跨刷新保留，重新部署后重新显示', async () => {
    const other = ['failed','running','unknown'].map((s,i)=>({...app,key:'other'+i,installState:s,runId:'r'+i}))
    mocks.getApps.mockResolvedValue({code:0,data:{dockerAvailable:true,apps:[done,...other]}})
    mocks.confirm.mockResolvedValueOnce('confirm')
    const w=page()
    await flushPromises()
    const vm=w.vm as unknown as Workbench & { receipts:AppItem[]; installedCount:number }
    vm.view='deployments'
    await flushPromises()
    await w.get('.as-clear').trigger('click')
    await flushPromises()
    expect(vm.receipts.map(a=>a.installState)).toEqual(['running','unknown'])
    expect(w.get('.as-clear').attributes('disabled')).toBeDefined()
    expect(vm.installedCount).toBe(1)
    expect(mocks.control).not.toHaveBeenCalled()
    await vm.selectHost(2)
    expect(vm.receipts).toHaveLength(4)
    await vm.selectHost(1)
    expect(vm.receipts).toHaveLength(2)
    w.unmount()
    const second=page()
    await flushPromises()
    const again=second.vm as unknown as typeof vm
    expect(again.receipts).toHaveLength(2)
    hostCatalog({...done,runId:'run2'})
    await again.selectHost(1)
    expect(again.receipts[0]?.runId).toBe('run2')
    localStorage.setItem('aiops.username','bob')
    hostCatalog(done)
    await again.selectHost(1)
    expect(again.receipts).toHaveLength(1)
    second.unmount()
  })
  it('取消或切换主机时不清空记录', async () => {
    const w=page()
    await flushPromises()
    const vm=w.vm as unknown as Workbench & {clearReceipts:()=>Promise<void>;receipts:AppItem[]}
    mocks.confirm.mockRejectedValueOnce('cancel')
    await vm.clearReceipts()
    expect(vm.receipts).toHaveLength(1)
    let go!:()=>void
    mocks.confirm.mockReturnValueOnce(new Promise<void>(r=>{go=r}))
    const pending=vm.clearReceipts()
    await vm.selectHost(2)
    await vm.selectHost(1)
    go()
    await pending
    expect(vm.receipts).toHaveLength(1)
    w.unmount()
  })
})

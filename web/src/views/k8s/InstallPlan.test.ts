import { mount, flushPromises } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import InstallPlan from './InstallPlan.vue'
import type { InstallJob } from '@/api/k8sInstall'

const api = vi.hoisted(() => ({
  listHosts: vi.fn(),
  readHostNetwork: vi.fn(),
  detectHostInstallation: vi.fn(),
  checkPlan: vi.fn(),
  installCluster: vi.fn(),
  joinNode: vi.fn(),
  checkJoin: vi.fn(),
}))
vi.mock('@/api/host', () => ({ listHosts: api.listHosts }))
vi.mock('@/api/k8sInstall', () => api)
const host1 = { id: 11, name: 'node-a', host: '10.0.0.11', canManage: true, teamId: 2 }
const host2 = { id: 12, name: 'node-b', host: '10.0.0.12', canManage: true, teamId: 2 }
const node = (h: typeof host1) => ({ hostId: h.id, nodeName: h.name, address: h.host })
const job: InstallJob = {
  id: 'job-1',
  teamId: 2,
  name: '测试集群',
  controllerId: 11,
  allowServerWorkloads: true,
  version: 'test',
  state: 'READY',
  nodes: [{ ...node(host1), role: 'SERVER', state: 'READY', message: '' }],
  createdAt: '2026-12-01T00:00:00Z',
}

async function page(existing?: InstallJob, teamFilter?: number | null) {
  const view = mount(InstallPlan, {
    props: { job: existing, teamFilter, version: 'test', enabled: true },
    global: { stubs: { RouterLink: true } },
  })
  await flushPromises()
  const button = (label: string) => view.findAll('button').find((b) => b.text() === label)!
  const add = async (id: number) => {
    await view.get('select').setValue(String(id))
    await flushPromises()
    await button('加入本次清单').trigger('click')
  }
  return { view, button, add }
}
beforeEach(() => {
  vi.resetAllMocks()
  api.detectHostInstallation.mockImplementation(async (hostId: number) => ({ hostId, state: 'NOT_INSTALLED', message: '未安装' }))
  api.listHosts.mockResolvedValue({ code: 0, data: [host1, host2, { id: 13, name: 'other', canManage: false }] })
  api.checkPlan.mockResolvedValue({
    ready: true,
    nodes: [
      { ...node(host1), role: 'AGENT', state: 'READY', message: '正常' },
      { ...node(host2), role: 'SERVER', state: 'READY', message: '正常' },
    ],
  })
})
describe('K3s 安装主机选择与确认', () => {
  it('个人主机从检测页带入后锁定个人范围，移出后恢复全部可管理的主机', async () => {
    const mine = { ...host1, id: 15, name: 'personal-node', teamId: null }
    const second = { ...host2, id: 16, name: 'personal-worker', teamId: null }
    api.listHosts.mockResolvedValue({ code: 0, data: [host1, mine, second, { ...host2, canManage: false }] })
    const v = mount(InstallPlan, { props: { initialHost: 15, version: 'test', enabled: true }, global: { stubs: { RouterLink: true } } })
    await flushPromises()
    expect(v.get('table').text()).toContain('personal-node')
    expect(v.get('select').text()).toContain('personal-worker')
    expect(v.get('select').text()).not.toContain('node-a')
    await v.findAll('button').find(b => b.text() === '移出清单')!.trigger('click')
    expect(v.get('select').text()).toContain('node-a')
    expect(v.get('select').text()).not.toContain('node-b')
    expect(api.installCluster).not.toHaveBeenCalled()
    v.unmount()
    const limited = await page(undefined, null)
    expect(limited.view.get('select').text()).toContain('personal-node')
    expect(limited.view.get('select').text()).not.toContain('node-a')
    limited.view.unmount()
  })
  it('限定团队时只显示本组主机；全部范围内选定第一台后锁定归属', async () => {
    const other = { ...host1, id: 14, name: 'team-three', teamId: 3 }
    const mine = { ...host1, id: 15, name: 'personal-node', teamId: null }
    api.listHosts.mockResolvedValue({ code: 0, data: [host1, host2, other, mine] })
    const limited = await page(undefined, 2)
    expect(limited.view.get('select').text()).not.toContain('team-three')
    expect(limited.view.get('select').text()).not.toContain('personal-node')
    limited.view.unmount()
    const all = await page()
    expect(all.view.get('select').text()).toContain('personal-node')
    await all.add(11)
    expect(all.view.get('select').text()).toContain('node-b')
    expect(all.view.get('select').text()).not.toContain('team-three')
    expect(all.view.get('select').text()).not.toContain('personal-node')
    all.view.unmount()
  })
  it('自选主节点，修改计划后须重新预检，确认前不安装', async () => {
    const { view, button, add } = await page()
    expect(view.get('select').text()).not.toContain('other')
    await view.get('input[maxlength="80"]').setValue('新的集群')
    await add(11)
    expect(button('检查主机条件').element.disabled).toBe(true)
    await add(12)
    await view.get('input[type=radio][value="12"]').setValue()
    await button('检查主机条件').trigger('click')
    await flushPromises()
    const plan = api.checkPlan.mock.calls[0]![0]
    expect(plan).toMatchObject({
      name: '新的集群',
      controllerId: 12,
      allowServerWorkloads: false,
      nodes: [node(host1), node(host2)],
    })
    expect(button('在所选主机安装 K3s')).toBeDefined()
    await view.get('input[aria-label="node-a 节点名"]').setValue('worker-one')
    expect(button('在所选主机安装 K3s').element.disabled).toBe(true)
    expect(api.installCluster).not.toHaveBeenCalled()
    await button('检查主机条件').trigger('click')
    await flushPromises()
    const revised = api.checkPlan.mock.calls[1]![0]
    expect(revised.requestId).not.toBe(plan.requestId)
    api.installCluster.mockResolvedValue(job)
    await button('在所选主机安装 K3s').trigger('click')
    await flushPromises()
    expect(api.installCluster).toHaveBeenCalledExactlyOnceWith(revised)
    expect(view.emitted('submitted')).toEqual([[job]])
    view.unmount()
  })
  it('托管关闭时仍可选主机，但不可预检或安装', async () => {
    const { view, button, add } = await page()
    await view.setProps({ enabled: false })
    await view.get('input[maxlength="80"]').setValue('单节点')
    await add(11)
    await view.get('input[type=checkbox]').setValue(true)
    expect(view.text()).toContain('aiops.managed.enabled=false')
    expect(view.text()).toContain('K3s 自带 containerd')
    expect(button('检查主机条件').element.disabled).toBe(true)
    expect(button('在所选主机安装 K3s').element.disabled).toBe(true)
    await button('检查主机条件').trigger('click')
    expect(api.checkPlan).not.toHaveBeenCalled()
    expect(api.installCluster).not.toHaveBeenCalled()
    view.unmount()
  })
  it('检测入口预选单主机方案，预检前仍不可安装', async () => {
    const v = mount(InstallPlan, { props: { initialHost: 11, teamFilter: 2, version: 'test', enabled: true }, global: { stubs: { RouterLink: true } } })
    await flushPromises()
    expect((v.get('input[type=radio]').element as HTMLInputElement).checked).toBe(true)
    expect((v.get('input[type=checkbox]').element as HTMLInputElement).checked).toBe(true)
    expect(v.text()).toContain('node-a')
    expect(v.findAll('button').find(b => b.text() === '在所选主机安装 K3s')!.element.disabled).toBe(true)
    expect(api.installCluster).not.toHaveBeenCalled()
    v.unmount()
  })
  it('候选主机已安装或检测失败时不能加入清单，重新检测成功后才可加入', async () => {
    const { view, button } = await page()
    api.detectHostInstallation.mockResolvedValueOnce({ hostId: 11, state: 'K3S_SERVER', message: '已有控制节点，请接入现有集群' })
    await view.get('select').setValue('11')
    await flushPromises()
    expect(view.text()).toContain('已有控制节点')
    expect(button('加入本次清单').element.disabled).toBe(true)
    api.detectHostInstallation.mockRejectedValueOnce(new Error('SSH 失败'))
    await button('重新检测').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('未能确认候选主机安装状态')
    expect(button('加入本次清单').element.disabled).toBe(true)
    await button('重试').trigger('click')
    await flushPromises()
    expect(button('加入本次清单').element.disabled).toBe(false)
    await button('加入本次清单').trigger('click')
    expect(view.findAll('input[type=radio]')).toHaveLength(1)
    expect(api.installCluster).not.toHaveBeenCalled()
    view.unmount()
  })
  it('加入工作节点时排除已加入主机，预检失败不能提交', async () => {
    const { view, button, add } = await page(job)
    expect(view.get('select').text()).not.toContain('node-a')
    await add(12)
    api.checkJoin.mockResolvedValueOnce({ ...node(host2), role: 'AGENT', state: 'FAILED', message: '端口已被占用' })
    await button('检查主机条件').trigger('click')
    await flushPromises()
    expect(view.text()).toContain('端口已被占用')
    expect(button('确认加入工作节点').element.disabled).toBe(true)
    api.checkJoin.mockResolvedValueOnce({ ...node(host2), role: 'AGENT', state: 'READY', message: '可加入' })
    await button('检查主机条件').trigger('click')
    await flushPromises()
    expect(api.joinNode).not.toHaveBeenCalled()
    api.joinNode.mockResolvedValue(job)
    await button('确认加入工作节点').trigger('click')
    await flushPromises()
    expect(api.joinNode).toHaveBeenCalledExactlyOnceWith(job.id, node(host2))
    view.unmount()
  })
})

describe('K3s 网络规划', () => {
  const inventory = (hostId: number, ip: string) => ({
    hostId, interfaces: [{ name: 'ens3', ipv4: ip, prefix: 24, up: true, mtu: 1500, usable: true, kind: 'LAN' }],
    wireguardSupport: 'SUPPORTED', externalSource: 'UNKNOWN', conflicts: [], warnings: [],
  })
  async function networkPage() {
    api.listHosts.mockResolvedValue({code:0, data: [host1,host2].map((h,i) => ({...h,host:'gateway.example.com',port:2200+100*i}))})
    const v = mount(InstallPlan,{props:{version:'test',enabled:true,networkModes:['PRIVATE','VPN','PUBLIC_WG']},global:{stubs:{RouterLink:true}}})
    const button=(label:string)=>v.findAll('button').find(b=>b.text()===label)!
    const add=async(id:number)=>{
      await v.get('.pick-host select').setValue(String(id))
      await flushPromises()
      await button('加入本次清单').trigger('click')
      await flushPromises()
    }
    await flushPromises()
    await v.get('input[maxlength="80"]').setValue('example')
    return {v,button,add}
  }

  it('同域名不同端口读取实际网卡，修改网络后清除已确认的预检', async () => {
    api.readHostNetwork.mockImplementation(async (id:number)=>inventory(id,'10.9.0.'+id))
    const {v,button,add}=await networkPage()
    expect(api.readHostNetwork).not.toHaveBeenCalled()
    await add(11)
    await add(12)
    expect(v.text()).toContain('建议私网互联')
    expect(v.text()).toContain('https://10.9.0.11:6443')
    api.checkPlan.mockResolvedValue({ready:true,canSubmit:true,precheckHash:'proof',nodes:[]})
    await button('检查主机条件').trigger('click')
    await flushPromises()
    expect(api.checkPlan.mock.calls[0]![0]).toMatchObject({networkMode:'PRIVATE',nodes:[
      {hostId:11,interfaceName:'ens3',address:'10.9.0.11'},{hostId:12,address:'10.9.0.12'},
    ]})
    expect(button('在所选主机安装 K3s').element.disabled).toBe(false)
    await button('公网加密').trigger('click')
    expect(button('在所选主机安装 K3s').element.disabled).toBe(true)
    expect(v.text()).toContain('公网地址未核实')
    expect(api.installCluster).not.toHaveBeenCalled()
    v.unmount()
  })
  it('重复地址可点击检查并定位原因，不请求服务端', async () => {
    api.readHostNetwork.mockImplementation(async (id:number)=>inventory(id,'10.9.0.1'))
    const {v,button,add}=await networkPage()
    await add(11)
    await add(12)
    expect(button('检查主机条件').element.disabled).toBe(false)
    await button('检查主机条件').trigger('click')
    await flushPromises()
    expect(v.text()).toContain('节点地址与 node-b 重复')
    expect(v.text()).toContain('请先处理以下问题')
    expect(api.checkPlan).not.toHaveBeenCalled()
    v.unmount()
  })
  it('重读保留手选地址，移除节点丢弃迟到的响应',async()=>{
    let resolve!:(value:unknown)=>void
    api.readHostNetwork.mockResolvedValueOnce(inventory(11,'10.9.0.11'))
      .mockResolvedValueOnce(inventory(11,'10.9.0.12'))
      .mockReturnValueOnce(new Promise(r=>{resolve=r}))
    const {v,button,add}=await networkPage()
    await add(11)
    await v.get('select[aria-label="node-a 网卡"]').setValue('-1')
    await v.get('input[aria-label="node-a 本机 IPv4"]').setValue('10.9.0.11')
    await button('重读网卡').trigger('click')
    await flushPromises()
    expect(v.text()).toContain('所选地址已失效')
    await button('重读网卡').trigger('click')
    await button('移出清单').trigger('click')
    expect(api.readHostNetwork.mock.calls[2]![1].aborted).toBe(true)
    resolve(inventory(11,'10.9.0.13'))
    await flushPromises()
    expect(v.find('table').exists()).toBe(false)
    v.unmount()
  })
  it('公网映射只接受管理员核实地址，缺少预检摘要时不能安装',async()=>{
    api.readHostNetwork.mockResolvedValue({...inventory(11,'10.9.0.11'),externalAddress:'11.12.13.14',externalSource:'ADMIN_MAPPING'})
    const {v,button,add}=await networkPage()
    await add(11)
    await v.get('input[type=checkbox]').setValue(true)
    await button('公网加密').trigger('click')
    await flushPromises()
    expect(v.text()).toContain('https://11.12.13.14:6443')
    await button('检查主机条件').trigger('click')
    await flushPromises()
    expect(api.checkPlan.mock.calls[0]![0].nodes[0].externalAddress).toBe('11.12.13.14')
    expect(button('在所选主机安装 K3s').element.disabled).toBe(true)
    await v.get('input[aria-label="node-a 公网 IPv4"]').setValue('11.12.13.16')
    expect(v.text()).toContain('公网地址未核实')
    v.unmount()
  })
})

import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { Host } from '@/api/host'
import type { ReleasePackage, ReleaseTarget } from '@/api/releases'
import type { WebsiteCluster } from '@/api/websiteReleases'
import WebsiteClusterPanel from './WebsiteClusterPanel.vue'

const api = vi.hoisted(() => ({ groups: vi.fn(), deploy: vi.fn(), withdraw: vi.fn(), review: vi.fn(), reconcile: vi.fn() }))
vi.mock('@/api/hostGroup', () => ({ listHostGroups: api.groups }))
vi.mock('@/api/websiteReleases', () => ({
  deployWebsiteCluster: api.deploy, withdrawWebsiteCluster: api.withdraw, reviewWebsiteCluster: api.review, reconcileWebsiteCluster: api.reconcile,
}))
const host = (id: number) => ({ id, name: `节点${id}`, host: `10.0.0.${id}` } as Host)
const target = (id: number) => ({ id: `t${id}`, projectId: 'p', hostId: id, name: `环境${id}`, port: 8100 + id } as ReleaseTarget)
const pack = (id: string) => ({ id, projectId: 'p', version: id, available: true } as ReleasePackage)
const site: WebsiteCluster = {
  id: 's', projectId: 'p', groupId: 3, groupName: '网站服务', gatewayHostId: 1, gatewayName: '入口节点', gatewayAddress: '10.0.0.1',
  listenPort: 8080, nodePort: 18089, domain: 'web.example.cn', packageId: 'v2', activePackageId: 'v1', requestId: 'req',
  operation: 'DEPLOY', status: 'REVIEW', actor: 'alice', detail: '正在复核', updatedMs: 123, nodes: [],
}
const base = {
  project: { id: 'p', name: '站点', kind: 'ZIP' as const, scopeKey: 'user:bob' },
  hosts: [host(1), host(2)], targets: [target(1), target(2)], packages: [pack('v2'),pack('v1')],
  sites: [] as WebsiteCluster[], writable: true, username: 'bob', reviewOnly: false, loading: false, error: '',
}
const stubs = {
  RouterLink: { template: '<a><slot /></a>' },
  ElDialog: { props: ['modelValue','title'], template: '<section v-if="modelValue" role="dialog"><h2>{{title}}</h2><slot/></section>' },
}
const setup = (attrs: Partial<typeof base> = {}) => mount(WebsiteClusterPanel, { props: { ...base, ...attrs }, global: { stubs } })
function select(w: ReturnType<typeof setup>, name: string) {
  const label = w.findAll('label').find(l => l.text().startsWith(name))
  expect(label).toBeDefined()
  return label!.get('select')
}
const ok = (data: unknown) => ({ code: 0, data })
beforeEach(() => {
  vi.resetAllMocks()
  api.groups.mockResolvedValue(ok([{ id: 3, type: 'CLUSTER', name: '网站服务', hostIds: [1,2] }]))
})

describe('网站集群发布', () => {
  it('只读用户只查看结果，集群加载错误与没有逻辑集群分别提示', async () => {
    const w = setup({ writable: false })
    await flushPromises()
    expect(w.find('form').exists()).toBe(false)
    expect(w.text()).toContain('当前账号只有查看权限')
    expect(api.groups).not.toHaveBeenCalled()
    api.groups.mockResolvedValueOnce({ code: 403, message: '没有读取集群权限' }).mockResolvedValueOnce(ok([]))
    await w.setProps({ writable: true }); await flushPromises()
    expect(w.get('[role="alert"]').text()).toContain('没有读取集群权限')
    await w.findAll('button').find(b => b.text() === '重试')!.trigger('click'); await flushPromises()
    expect(w.text()).toContain('暂无可用逻辑集群')
    expect(w.find('form').exists()).toBe(false)
    w.unmount()
  })
  it('首次申请已被驳回可改入口，有在线版本或回执待核实时仍锁定', async () => {
    const rejected: WebsiteCluster = { ...site, activePackageId: null, status: 'REJECTED' }
    const w = setup({ sites: [rejected] })
    await flushPromises()
    await select(w, '逻辑集群').setValue('3')
    expect(select(w, '入口主机').element.disabled).toBe(false)
    await w.setProps({ sites: [{ ...rejected, status: 'UNKNOWN' }] })
    expect(select(w, '入口主机').element.disabled).toBe(true)
    await w.setProps({ sites: [{ ...rejected, activePackageId: 'v1', status: 'FAILED' }] })
    expect(select(w, '入口主机').element.disabled).toBe(true)
    w.unmount()
  })
  it('只提交所选项目每个节点的环境，网络重试复用同一请求号', async () => {
    api.deploy.mockRejectedValueOnce(new Error('网络超时')).mockResolvedValueOnce(ok(site))
    const w = setup({ targets: [...base.targets,{ ...target(1), id: 'elsewhere', projectId: 'other' }] })
    await flushPromises()
    await select(w,'逻辑集群').setValue('3')
    await select(w,'业务包版本').setValue('v2')
    await select(w,'入口主机').setValue('1')
    expect(select(w,'节点1').findAll('option').map(o => o.element.value)).not.toContain('elsewhere')
    await w.get('form').trigger('submit'); await flushPromises()
    expect(w.get('[role="alert"]').text()).toContain('网络超时')
    await w.get('form').trigger('submit'); await flushPromises()
    const body = api.deploy.mock.calls[0]![1]
    expect(body).toEqual({ groupId: 3, gatewayHostId: 1, listenPort: 80, nodePort: 18089, domain: '', packageId: 'v2', targetIds: ['t1','t2'], requestId: expect.any(String) })
    expect(api.deploy.mock.calls[1]).toEqual(['p',body])
    expect(w.emitted('updated')?.[0]?.[0]).toMatchObject({ id: 's' })
    w.unmount()
  })

  it('端口冲突及重复成员地址阻止请求；节点没有环境时提供配置入口', async () => {
    const w = setup()
    await flushPromises()
    await select(w,'逻辑集群').setValue('3'); await select(w,'业务包版本').setValue('v2'); await select(w,'入口主机').setValue('1')
    await w.findAll('input[type=number]')[1]!.setValue(8101); await w.get('form').trigger('submit')
    await flushPromises(); expect(w.get('[role="alert"]').text()).toContain('端口重复')
    await w.findAll('input[type=number]')[1]!.setValue(18089)
    await w.setProps({ hosts: [host(1), { ...host(2), host: host(1).host }] })
    await w.get('form').trigger('submit'); await flushPromises()
    expect(w.get('[role="alert"]').text()).toContain('同一个资产地址')
    await w.setProps({ targets: [target(1)] })
    expect(w.get('button[type=submit]').attributes('disabled')).toBeDefined()
    await w.findAll('button').find(b => b.text()==='配置发布环境')!.trigger('click')
    expect(w.emitted('targets')).toBeTruthy(); expect(api.deploy).not.toHaveBeenCalled(); w.unmount()
  })

  it('保留最近确认版本，复核拒绝须理由，按打开时的请求号提交', async () => {
    api.review.mockResolvedValue(ok({ ...site, status:'REJECTED' }))
    const w = setup({ reviewOnly: true, sites: [site] })
    await flushPromises()
    expect(w.get('a').attributes('href')).toBe('http://web.example.cn:8080/')
    expect(w.text()).toContain('最近确认上线版本v1')
    await w.findAll('button').find(b => b.text()==='复核申请')!.trigger('click')
    await w.get('[role="dialog"]').findAll('button').find(b => b.text()==='驳回')!.trigger('click')
    await flushPromises(); expect(w.get('[role="alert"]').text()).toContain('填写驳回原因')
    await w.get('textarea').setValue('节点环境不一致')
    await w.get('[role="dialog"]').findAll('button').find(b => b.text()==='驳回')!.trigger('click')
    await flushPromises(); expect(api.review).toHaveBeenCalledWith('s','req',false,'节点环境不一致')
    await w.setProps({ username:'alice' }); expect(w.text()).toContain('等待其他成员复核')
    expect(w.findAll('button').some(b => b.text() === '复核申请')).toBe(false);w.unmount()
  })

  it('仅在手动确认后撤下，旧复核快照禁止复用，未知状态可核实', async () => {
    const w = setup({ sites: [{ ...site, status: 'LIVE' }] })
    api.withdraw.mockResolvedValue(ok({ ...site,status:'WITHDRAWN' }))
    api.reconcile.mockResolvedValue(ok({ ...site,status:'LIVE' }))
    await flushPromises();await w.findAll('button').find(b=>b.text()==='撤下入口')!.trigger('click')
    expect(api.withdraw).not.toHaveBeenCalled()
    await w.get('[role="dialog"]').findAll('button').find(b=>b.text()==='确认撤下')!.trigger('click')
    await flushPromises();expect(api.withdraw).toHaveBeenCalledWith('s',expect.any(String),'req')
    await w.setProps({ sites:[site], reviewOnly:true }); await w.findAll('button').find(b=>b.text()==='复核申请')!.trigger('click')
    await w.setProps({sites:[{...site, requestId:'new'}]})
    await w.get('[role="dialog"]').findAll('button').find(b=>b.text()==='批准')!.trigger('click')
    await flushPromises();expect(w.get('[role="alert"]').text()).toContain('状态已更新');expect(api.review).not.toHaveBeenCalled()
    await w.setProps({reviewOnly:false,sites:[{...site,status:'UNKNOWN'}]})
    await w.findAll('button').find(b=>b.text()==='核对实际状态')!.trigger('click')
    await flushPromises();expect(api.reconcile).toHaveBeenCalledWith('s','req');w.unmount()
  })
})

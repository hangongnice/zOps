import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import WebsiteClusterView from '@/views/deploy/WebsiteClusterView.vue'
import type { WebsiteCluster, WebsiteClusterDirectory } from '@/api/websiteReleases'

const mock=vi.hoisted(()=>({list:vi.fn(),review:vi.fn(),replace:vi.fn(),query:{} as Record<string,string>}))
vi.mock('vue-router',async()=>{
  const {reactive}=await import('vue')
  mock.query=reactive(mock.query)
  return {useRoute:()=>({name:'website-clusters',query:mock.query}),useRouter:()=>({replace:mock.replace})}
})
vi.mock('@/api/websiteReleases',()=>({listWebsiteClusterDirectory:mock.list,reviewWebsiteCluster:mock.review,
  deployWebsiteCluster:vi.fn(),reconcileWebsiteCluster:vi.fn(),withdrawWebsiteCluster:vi.fn()}))
const site:WebsiteCluster={id:'s',projectId:'p',groupId:8,groupName:'已部署组',gatewayHostId:4,gatewayName:'入口',gatewayAddress:'192.0.2.8',
  listenPort:8080,nodePort:18089,domain:null,requestId:'rq',packageId:'pack2',activePackageId:'pack1',actor:'owner',detail:'验收回执',status:'REVIEW',operation:'DEPLOY',
  updatedMs:1,nodes:[{targetId:'t',hostId:4,hostName:'节点A',port:8081,runId:'run',status:'VERIFIED',detail:'通过'}]}
const directory:WebsiteClusterDirectory={
  contexts:[{scopeKey:'team:7',hostId:4,hostName:'入口',writable:true},{scopeKey:'user:a',hostId:10,hostName:'个人机',writable:true}],
  projects:[{id:'p',name:'团队网站',scopeKey:'team:7',hostId:4,writable:true}],
  groups:[{id:8,name:'已部署组',hostIds:[4,6],scopeKey:'team:7',hostId:4},{id:9,name:'未发布组',hostIds:[10,11],scopeKey:'user:a',hostId:10}],
  sites:[{site,projectName:'团队网站',scopeKey:'team:7',hostId:4,writable:false,requestedVersion:'2.0',activeVersion:'1.0',targetNames:{t:'环境A'}}],
}
const setup=()=>mount(WebsiteClusterView,{global:{stubs:{RouterLink:RouterLinkStub,ElDialog:{template:'<div/>'}}}})
beforeEach(()=>{vi.clearAllMocks();Object.keys(mock.query).forEach(k=>delete mock.query[k]);mock.list.mockResolvedValue({code:0,data:directory})})

it('列出真实站点及确认版本，详情复用验收结果且按本站权限隐藏操作',async()=>{
  const w=setup()
  try {
    await flushPromises()
    expect(w.get('tbody').text()).toContain('团队网站')
    expect(w.get('tbody').text()).toContain('1.0')
    expect(w.find('a[href="http://192.0.2.8:8080/"]').exists()).toBe(true)
    await w.get('button[aria-label="查看团队网站 · 已部署组详情"]').trigger('click')
    expect(w.text()).toContain('节点验收通过')
    expect(w.text()).toContain('环境A')
    expect(w.findAll('button').some(b=>b.text()==='复核申请')).toBe(false)
    expect(mock.review).not.toHaveBeenCalled()
  } finally {w.unmount()}
})

it('从指定未发布组到自己空间的创建入口，切换到失效组不回退到全局数据',async()=>{
  Object.assign(mock.query,{groupId:'9',host:'11'})
  const w=setup()
  try {
    await flushPromises()
    const create=w.findAllComponents(RouterLinkStub).find(link=>link.text()==='创建静态 ZIP 项目')
    expect(create?.props('to')).toEqual({name:'releases',query:{tab:'sites',host:'11',groupId:'9',projectId:undefined}})
    expect(w.text()).not.toContain('团队网站')
    mock.query.groupId='998'
    await flushPromises()
    expect(w.text()).toContain('无法打开这个逻辑集群')
    expect(w.findAllComponents(RouterLinkStub).some(l=>l.text()==='创建静态 ZIP 项目')).toBe(false)
  } finally {w.unmount()}
})

it('目录请求失败后重试，空空间也可以找到逻辑集群管理入口',async()=>{
  mock.list.mockRejectedValueOnce(new Error('目录连接中断')).mockResolvedValueOnce({code:0,data:{contexts:[],projects:[],sites:[],groups:[]}})
  const w=setup()
  try {
    await flushPromises(); expect(w.get('[role="alert"]').text()).toContain('目录连接中断')
    await w.findAll('button').find(b=>b.text()==='重试')!.trigger('click');await flushPromises()
    expect(w.text()).toContain('当前账号没有可见的发布主机')
    expect(w.findAllComponents(RouterLinkStub).find(l=>l.text()==='管理逻辑集群')?.props('to')).toEqual({name:'groups'})
  } finally {w.unmount()}
})

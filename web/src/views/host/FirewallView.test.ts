import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { installElementPlus } from '@/plugins/element-plus'
import type { FirewallState } from '@/api/firewall'

const api = vi.hoisted(() => ({
  listHosts: vi.fn(), getFirewallRules: vi.fn(), addFirewallRule: vi.fn(),
  addPortForward: vi.fn(), deleteFirewallRule: vi.fn(), deletePortForward: vi.fn(),
  setFirewallIcmp: vi.fn(), confirm: vi.fn(),
}))
vi.mock('@/api/host', () => ({ listHosts: api.listHosts }))
vi.mock('@/api/firewall', () => api)
vi.mock('@/plugins/element-plus', async (original) => ({
  ...await original<typeof import('@/plugins/element-plus')>(),
  ElMessage: { success: vi.fn(), error: vi.fn(), warning: vi.fn() },
  ElMessageBox: { confirm: api.confirm },
}))
import FirewallView from '@/views/host/FirewallView.vue'

const state: FirewallState = {
  revision: 'revision-host-1',
  hostId: 1, hostName: 'Debian 13', engine: 'iptables', available: true, policy: 'ACCEPT',
  rules: [
    { num: 1, action: 'ACCEPT', protocol: 'tcp', source: '0.0.0.0/0', port: '22', comment: 'SSH', managed: false, spec: '' },
    { num: 2, action: 'DROP', protocol: 'tcp', source: '192.0.2.0/24', port: '8080', comment: 'aiops-managed', managed: true, spec: '' },
  ],
  forwards: [], ipForward: false, icmpDisabled: false, dockerPresent: false,
  ufwActive: false, note: '', dockerUserRules: [], publishedPorts: [],
}
let wrapper: VueWrapper
async function render(data = state, link?: string) {
  const {createRouter, createMemoryHistory} = await import('vue-router')
  const router = createRouter({history: createMemoryHistory(), routes: [{path:'/firewall',name:'firewall',component:FirewallView}]})
  if (link) await router.push(link)
  api.getFirewallRules.mockResolvedValue({ code: 0, data })
  wrapper = mount(FirewallView, {
    global: {
      plugins: [{ install: installElementPlus }, ...(link ? [router] : [])],
      stubs: { teleport: true, RouterLink: true, ElSelect: { name: 'ElSelect', template: '<div><slot /></div>' }, ElOption: true },
    },
  })
  await flushPromises()
  return router
}
beforeEach(() => {
  vi.clearAllMocks()
  api.listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: 'Debian 13' }] })
  api.confirm.mockResolvedValue('confirm')
  api.deleteFirewallRule.mockResolvedValue({ code: 0, data: { ...state, rules: [state.rules[0]] } })
})
afterEach(() => wrapper?.unmount())

describe('防火墙面板', () => {
  it('系统规则只有只读状态，平台规则仍需确认后删除', async () => {
    await render()
    const rows = wrapper.findAll('.el-table__body tr')
    expect(rows[0]!.text()).toContain('只读')
    expect(rows[0]!.find('button').exists()).toBe(false)
    await rows[1]!.get('button[aria-label="删除该规则"]').trigger('click')
    await flushPromises()
    expect(api.confirm).toHaveBeenCalledOnce()
    expect(api.deleteFirewallRule).toHaveBeenCalledExactlyOnceWith(1, state.rules[1], state.revision)
  })

  it('切换主机立即清空规则，旧主机弹出的确认不会提交到新主机', async () => {
    api.listHosts.mockResolvedValue({ code: 0, data: [{id:1,name:'A'}, {id:2,name:'B'}] })
    await render()
    let confirm!: () => void
    api.confirm.mockImplementationOnce(() => new Promise<void>(resolve => { confirm = resolve }))
    await wrapper.get('button[aria-label="删除该规则"]').trigger('click')
    let finish!: (value: unknown) => void
    api.getFirewallRules.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    await wrapper.get('select[aria-label="选择目标主机"]').setValue('2')
    await flushPromises()
    expect(wrapper.find('button[aria-label="删除该规则"]').exists()).toBe(false)
    confirm()
    await flushPromises()
    expect(api.deleteFirewallRule).not.toHaveBeenCalled()
    finish({code:0,data:{...state,hostId:2,revision:'revision-host-2'}})
    await flushPromises()
    expect(wrapper.find('button[aria-label="删除该规则"]').exists()).toBe(true)
  })

  it('搜索后显示匹配行及实际条数', async () => {
    await render()
    const input = wrapper.get('input[type="search"]')
    await input.setValue('8080')
    await input.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(wrapper.findAll('.el-table__body tr')).toHaveLength(1)
    expect(wrapper.get('.fw-total').text()).toBe('共 1 条')
  })

  it('ufw 管理时禁止创建，并保留可见只读状态', async () => {
    await render({ ...state, ufwActive: true })
    expect(wrapper.get('[aria-label="防火墙状态"]').text()).toContain('ufw 管理 · 只读')
    expect(wrapper.get('.p-card-leading button').attributes('disabled')).toBeDefined()
  })

  it('端口转发创建入口仍打开原表单，不直接写主机', async () => {
    await render()
    await wrapper.findAll('.p-tab').find(button => button.text() === '端口转发')!.trigger('click')
    await wrapper.get('.p-card-leading button').trigger('click')
    await flushPromises()
    expect(wrapper.get('.el-dialog__title').text()).toBe('新增端口转发')
    expect(api.addPortForward).not.toHaveBeenCalled()
  })

  it('容器端口保持 IPv6 与完整映射文本，规则列表保持原文', async () => {
    await render({ ...state, dockerPresent: true,
      publishedPorts: ['mysql 0.0.0.0:3306->3306/tcp, [::]:3306->3306/tcp, 33060/tcp'],
      dockerUserRules: ['-A DOCKER-USER -s 192.0.2.0/24 -j RETURN'] })
    await wrapper.findAll('.p-tab').find(button => button.text() === '容器端口防护')!.trigger('click')
    await flushPromises()
    expect(wrapper.get('.el-table').text()).toContain('[::]:3306->3306/tcp, 33060/tcp')
    expect(wrapper.find('pre').exists()).toBe(false)
    await wrapper.findAll('.p-card-leading button').find(button => button.text() === 'DOCKER-USER 规则')!.trigger('click')
    await flushPromises()
    expect(wrapper.get('.el-table').text()).toContain('-A DOCKER-USER -s 192.0.2.0/24 -j RETURN')
  })

  it('端口转发搜索只保留匹配项，计数只显示一处', async () => {
    await render({ ...state, forwards: [{ srcPort: 8080, protocol: 'tcp', destIp: '192.0.2.9', destPort: 80, preSpec: '', postSpec: '' }] })
    await wrapper.findAll('.p-tab').find(button => button.text() === '端口转发')!.trigger('click')
    const input = wrapper.get('input[type="search"]')
    await input.setValue('不存在')
    await input.trigger('keydown', { key: 'Enter' })
    await flushPromises()
    expect(wrapper.get('.fw-total').text()).toBe('共 0 条')
    expect(wrapper.text().match(/共 0 条/g)).toHaveLength(1)
  })

  it('ping 开关取消确认不写入，失败时不冒充开启成功', async () => {
    await render()
    await wrapper.findAll('.p-tab').find(button => button.text() === '设置')!.trigger('click')
    api.confirm.mockRejectedValueOnce('cancel')
    await wrapper.get('[role="switch"][aria-label="响应 ping"]').trigger('click')
    await flushPromises()
    expect(api.setFirewallIcmp).not.toHaveBeenCalled()
    api.setFirewallIcmp.mockResolvedValueOnce({ code: 403, message: '只有查看权限' })
    await wrapper.get('[role="switch"][aria-label="响应 ping"]').trigger('click')
    await flushPromises()
    expect(api.setFirewallIcmp).toHaveBeenCalledExactlyOnceWith(1, false)
    expect(wrapper.get('[role="switch"][aria-label="响应 ping"]').attributes('aria-checked')).toBe('true')
  })
})

it('详情页目标优先，冲突、数组、越权和非法链接不会请求第一台，手动重选同步链接', async () => {
  api.listHosts.mockResolvedValue({code:0,data:[{id:1,name:'A'},{id:2,name:'B'}]})
  const router = await render({...state,hostId:2}, '/firewall?host=2&hostId=2')
  expect(api.getFirewallRules).toHaveBeenCalledExactlyOnceWith(2)
  for (const query of ['host=9','host=1&hostId=2','host=2&host=1','host=bad','hostId=']) {
    await router.push('/firewall?'+query)
    await flushPromises()
    expect(api.getFirewallRules).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('请重新选择')
  }
  await wrapper.get('select[aria-label="选择目标主机"]').setValue('2')
  await flushPromises()
  expect(router.currentRoute.value.query).toEqual({hostId:'2'})
  expect(api.getFirewallRules).toHaveBeenCalledTimes(2)
})

it('切换团队后重新校验链接目标，移出范围的主机不能承接旧操作', async () => {
  const {setActiveTeam} = (await import('@/composables/useActiveTeam')).useActiveTeam()
  api.listHosts.mockResolvedValue({code:0,data:[{id:1,name:'A',teamId:11},{id:2,name:'B',teamId:12}]})
  try {
    setActiveTeam(12)
    await render({...state,hostId:2}, '/firewall?host=2')
    setActiveTeam(11)
    await flushPromises()
    expect(wrapper.text()).toContain('请重新选择')
    expect(api.getFirewallRules).toHaveBeenCalledExactlyOnceWith(2)
    expect(wrapper.find('button[aria-label="删除该规则"]').exists()).toBe(false)
  } finally {
    setActiveTeam(null)
    await flushPromises()
  }
})

it('固定页签重新激活校验新目标，在其他页面不探测主机', async () => {
  const { createRouter, createMemoryHistory, RouterView } = await import('vue-router')
  const router = createRouter({history:createMemoryHistory(),routes:[
    {path:'/firewall',name:'firewall',component:FirewallView},
    {path:'/other',name:'other',component:{template:'<p>其他页面</p>'}},
  ]})
  api.listHosts.mockResolvedValue({code:0,data:[{id:1,name:'A'},{id:2,name:'B'}]})
  api.getFirewallRules.mockImplementation(async (id:number) => ({code:0,data:{...state,hostId:id}}))
  await router.push('/firewall?hostId=2')
  wrapper = mount({ components:{RouterView},template:'<RouterView v-slot="{Component}"><KeepAlive><component :is="Component" /></KeepAlive></RouterView>' },{
    global:{plugins:[router,{install:installElementPlus}],stubs:{teleport:true,RouterLink:true}},
  })
  await flushPromises()
  await router.push('/other?host=1')
  await flushPromises()
  expect(api.getFirewallRules).toHaveBeenCalledExactlyOnceWith(2)
  await router.push('/firewall?host=1')
  await flushPromises()
  expect(api.getFirewallRules.mock.calls.map(c=>c[0])).toEqual([2,1])
})

it('托管写入关闭时保留规则读取，停用规则变更', async () => {
  api.listHosts.mockResolvedValue({code:0,data:[{id:1,name:'A',canWriteManaged:false}]})
  await render()
  expect(api.getFirewallRules).toHaveBeenCalledExactlyOnceWith(1)
  expect(wrapper.text()).toContain('托管写入已关闭')
  expect(wrapper.get('button[aria-label="删除该规则"]').attributes('disabled')).toBeDefined()
})

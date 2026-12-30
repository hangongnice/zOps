import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { shallowReactive } from 'vue'
import { useEdition } from '@/composables/useEdition'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { takeResourceChat } from '@/utils/resourceChat'
import { clearScheduleDraft, writeScheduleDraft, readScheduleDraft, visitHostEditor } from '@/utils/scheduleDraft'
import type { Host } from '@/api/host'
import { ElRadioGroup, ElRadioButton, ElCheckbox } from 'element-plus'

const mocks = vi.hoisted(() => ({
  route: { value: { name:'hosts', fullPath:'/hosts', query:{} as Record<string, string> } }, replace: vi.fn(),
  confirm: vi.fn(), reload: vi.fn(), push: vi.fn(), create: vi.fn(), update: vi.fn(), warning: vi.fn(), me: vi.fn(), teams: vi.fn(), defaultTeam: vi.fn(),
  guard: null as null | (() => Promise<boolean>),
  hosts: [] as Host[], groups: vi.fn(), test: vi.fn(), probe:vi.fn(), pin:vi.fn(), collect:vi.fn(),
}))
vi.mock('vue-router', () => ({
  useRouter: () => ({ push: mocks.push, replace: mocks.replace, currentRoute: mocks.route }),
  onBeforeRouteLeave: (guard: () => Promise<boolean>) => { mocks.guard = guard },
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { error: vi.fn(), success: vi.fn(), warning: mocks.warning },
  ElMessageBox: { confirm: mocks.confirm },
}))
vi.mock('@/api/metric', () => ({ collectHostMetrics: mocks.collect }))
vi.mock('@/api/host', () => ({ probeHostFingerprint:mocks.probe, saveHostFingerprint:mocks.pin, testHost: (...args: unknown[]) => mocks.test(...args) }))
vi.mock('@/api/hostGroup', () => ({ listHostGroups: () => mocks.groups() }))
vi.mock('@/api/collaboration', () => ({ getLocksBatch: async () => ({ code: 0, data: [] }) }))
vi.mock('@/api/team', () => ({
  getMyTeams: () => mocks.teams(),
  getDefaultTeam: () => mocks.defaultTeam(),
}))
vi.mock('@/api/user', () => ({ getMe: () => mocks.me() }))
vi.mock('@/stores/host', () => ({ useHostStore: vi.fn(() => ({
  hosts: mocks.hosts, loading: false, reload: mocks.reload, create: mocks.create, update: mocks.update, remove: vi.fn(),
})) }))

import HostListView from '@/views/host/HostListView.vue'
import { useHostStore } from '@/stores/host'

const stubs = {
  ElRadioGroup, ElRadioButton, ElCheckbox,
  ElDialog: { props: ['modelValue'], template: '<section v-if="modelValue"><slot/><slot name="footer"/></section>' },
  ElForm: { template: '<form><slot/></form>', methods: { validate: () => Promise.resolve() } },
  ElFormItem: { template: '<div><slot/></div>' },
  ElInput: { props: ['modelValue'], emits: ['update:modelValue'], template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
  ElInputNumber: { template: '<input />' },
  ElButton: { template: '<button type="button"><slot/></button>' },
  ElTable: { template: '<div />' },
  ElTableColumn: { template: '<div />' },
  ElTag: { template: '<span><slot/></span>' },
  ElTooltip: { template: '<span><slot/></span>' },
  RouterLink: RouterLinkStub,
}

beforeEach(() => { vi.resetAllMocks(); mocks.reload.mockResolvedValue(undefined); mocks.me.mockResolvedValue({ code: 0, data: { username: 'tester', admin: false } }); mocks.teams.mockResolvedValue({ code: 0, data: [] }); mocks.defaultTeam.mockResolvedValue({ code: 0, data: { teamId: null } }); mocks.guard = null })
afterEach(() => vi.clearAllMocks())
beforeEach(() => { mocks.hosts.length = 0; mocks.groups.mockResolvedValue({code:0,data:[]}) })
beforeEach(() => { mocks.route.value.query = {} })

describe('主机工作台', () => {
  const setup = () => {
    mocks.hosts.push(...[{id:1,name:'应用一号',host:'web-1',env:'prod',status:'online'}, {id:2,name:'数据库',host:'db-2',env:'prod',owner:'小陈',status:'offline'}].map(h => ({
      ...h, port:22, username:'fixture-login', hostKeyFp:'sample-fp', note:'非分享备注', createdBy:'tester',
    } as Host)))
    mocks.groups.mockResolvedValue({code:0,data:[{id:9,name:'线上服务',hostIds:[1,2]}]})
    return mount(HostListView, {global:{stubs,directives:{loading:{}}}})
  }
  it('新增无指纹主机先读取公钥，用户确认后才测试并采集新主机', async () => {
    const w=setup()
    await flushPromises()
    mocks.create.mockResolvedValue({code:0,data:{...mocks.hosts[0],id:37,hostKeyFp:null}})
    mocks.probe.mockResolvedValue({code:0,data:{ok:true,hostKeyType:'ssh-ed25519',hostKeyFp:'fixture'}})
    mocks.pin.mockResolvedValue({code:0})
    mocks.test.mockResolvedValue({code:0,data:{connected:true}})
    mocks.collect.mockResolvedValue({code:0,data:{}})
    await w.findAll('button').find(b=>b.text().includes('添加主机'))!.trigger('click')
    await w.findAll('button').find(b=>b.text()==='保存')!.trigger('click')
    await flushPromises()
    expect(mocks.probe).toHaveBeenCalledWith(37)
    expect(mocks.test).not.toHaveBeenCalled()
    expect(mocks.pin).not.toHaveBeenCalled()
    await w.get('.fp-confirm input').setValue(true)
    await w.get('.fp-body').element.closest('section')!.querySelector<HTMLButtonElement>('.sk-btn-primary')!.click()
    await flushPromises()
    expect(mocks.pin).toHaveBeenCalledWith(37,expect.objectContaining({hostKeyFp:'fixture',expectedPort:22}))
    expect(mocks.test).toHaveBeenCalledWith(37)
    expect(mocks.collect).toHaveBeenCalledWith(37)
    w.unmount()
  })
  it('主机页提供监控大屏入口', async () => {
    const w = setup(); await flushPromises()
    const link = w.findAllComponents(RouterLinkStub).find(item => item.text() === '主机监控大屏')
    expect(link?.props('to')).toEqual({ name: 'monitor-wall' })
    w.unmount()
  })
  it('上手指引只定位测试按钮，用户点击后才发起连通测试', async () => {
    mocks.route.value.query = { action:'test' }
    const w = setup(); await flushPromises()
    expect(mocks.test).not.toHaveBeenCalled()
    expect(mocks.replace).toHaveBeenCalledExactlyOnceWith({name:'hosts',query:{}})
    const b = w.findAll('button').find(b => b.text() === '测试连通')!
    await b.trigger('click'); await flushPromises()
    expect(mocks.test).toHaveBeenCalledWith(1)
    w.unmount()
  })
  it('团队上手入口不能因角色失效退回到添加个人主机', async () => {
    const previous = useEdition().edition.value
    useEdition().setPlatformMode('enterprise')
    useActiveTeam().setActiveTeam(23)
    mocks.route.value.query = { action:'add', scope:'team' }
    mocks.teams.mockResolvedValue({code:0,data:[{id:23,myRole:'READONLY'}]})
    const w = setup()
    try {
      await flushPromises()
      expect(mocks.warning).toHaveBeenCalledWith(expect.stringContaining('添加权限'))
      expect(w.find('form').exists()).toBe(false)
      expect(mocks.replace).toHaveBeenCalledWith({name:'hosts', query:{scope:'team'}})
    } finally {
      w.unmount()
      useActiveTeam().setActiveTeam(null)
      useEdition().setPlatformMode(previous)
    }
  })
  it('按负责人和连接状态查找，交接指定主机而非首台，清空结果可恢复目录', async () => {
    const w = setup(); await flushPromises()
    await w.get('input[aria-label="搜索主机"]').setValue('小陈')
    expect(w.findAll('.machine-row')).toHaveLength(1)
    await w.findAll('button').find(b => b.text() === 'AI 诊断')!.trigger('click')
    const route = mocks.push.mock.calls[0]![0]
    const handoff = takeResourceChat(route.query.resource)
    expect(handoff).toMatchObject({target:{hostId:2}, start:false})
    expect(handoff?.prompt).not.toMatch(/fixture-login|sample-fp|非分享备注/)
    await w.get('[aria-label="按连接状态筛选"] button:nth-child(2)').trigger('click')
    expect(w.text()).toContain('无匹配的主机')
    await w.findAll('button').find(b => b.text() === '清除筛选')!.trigger('click')
    expect(w.findAll('.machine-row')).toHaveLength(2); w.unmount()
  })
  it('仅完整可操作的资源组可联查，交接包含成员快照', async () => {
    const w = setup(); await flushPromises()
    await w.get('select[aria-label="筛选资源组"]').setValue('9')
    await w.get('.group-action').trigger('click')
    expect(takeResourceChat(mocks.push.mock.calls[0]![0].query.resource)).toMatchObject({target:{groupId:9,hostIds:[1,2]}, start:false})
    await w.get('input[aria-label="搜索主机"]').setValue('db-2')
    expect(w.find('.group-action').exists()).toBe(false); w.unmount()
  })
  it('切换到另一台主机时不接收旧连通测试结果', async () => {
    let finish!: (value: unknown) => void
    mocks.test.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    const w = setup(); await flushPromises()
    await w.findAll('button').find(b => b.text() === '测试连通')!.trigger('click')
    await w.findAll('.machine-row')[1]!.trigger('click')
    finish({code:0,data:{connected:false,durationMs:999,errorMessage:'只属于旧主机'}}); await flushPromises()
    expect(w.find('.asset-detail').text()).not.toContain('只属于旧主机'); w.unmount()
  })
})

describe('主机表单保护', () => {
  it('私钥新建提交认证字段，保存后清除秘密且不落入浏览器存储', async () => {
    const w = mount(HostListView, { global: { stubs, directives: { loading: {} } } })
    try {
      await flushPromises()
      const vm = w.vm as any
      vm.openCreate()
      expect(vm.form.authType).toBe('PASSWORD')
      vm.form.password = 'discarded-password'
      vm.form.authType = 'PRIVATE_KEY'
      await flushPromises()
      expect(vm.form.password).toBe('')
      expect(w.find('[aria-label="SSH 认证方式"]').exists()).toBe(true)
      await w.get('[placeholder="粘贴 SSH 私钥"]').setValue('private-key-fixture')
      await w.get('[placeholder="未加密可留空"]').setValue('key-passphrase-fixture')
      mocks.create.mockResolvedValueOnce({ code: 0, data: { id: 37 } })
      await vm.submit()
      expect(mocks.create).toHaveBeenCalledWith(expect.objectContaining({ authType: 'PRIVATE_KEY', privateKey: 'private-key-fixture', passphrase: 'key-passphrase-fixture' }))
      expect(mocks.create.mock.calls[0]![0]).not.toHaveProperty('password')
      expect(vm.form.privateKey).toBe('')
      expect(vm.form.passphrase).toBe('')
      expect(JSON.stringify(sessionStorage) + JSON.stringify(localStorage)).not.toMatch(/private-key-fixture|key-passphrase-fixture/)
    } finally { w.unmount() }
  })
  it('编辑私钥主机不回显秘密，留空保留原密钥，显式清除才提交口令清除标志', async () => {
    const h = { id: 7, authType: 'PRIVATE_KEY', hasPrivateKey: true, hasPassphrase: true } as Host
    mocks.hosts.push(h)
    const w = mount(HostListView, { global: { stubs, directives: { loading: {} } } })
    try {
      await flushPromises()
      const vm = w.vm as any
      vm.openEdit(h)
      expect(vm.form.authType).toBe('PRIVATE_KEY')
      expect(vm.form.privateKey).toBe('')
      expect(vm.form.passphrase).toBe('')
      mocks.update.mockResolvedValue({ code: 0, data: h })
      await vm.submit()
      const retained = mocks.update.mock.calls[0]![1]
      for (const field of ['password', 'privateKey', 'passphrase', 'clearPassphrase']) expect(retained).not.toHaveProperty(field)
      vm.openEdit(h)
      vm.form.passphrase = 'must-be-cleared'
      vm.form.clearPassphrase = true
      await flushPromises()
      expect(vm.form.passphrase).toBe('')
      await vm.submit()
      expect(mocks.update.mock.calls[1]![1]).toMatchObject({ authType: 'PRIVATE_KEY', clearPassphrase: true })
      expect(mocks.update.mock.calls[1]![1]).not.toHaveProperty('passphrase')
    } finally { w.unmount() }
  })
  it('切换认证、放弃修改和卸载都清理私钥与口令，保存失败允许原地重试', async () => {
    const w = mount(HostListView, { global: { stubs, directives: { loading: {} } } })
    const vm = w.vm as any
    try {
      await flushPromises(); vm.openCreate(); await flushPromises()
      vm.form.authType = 'PRIVATE_KEY'; await flushPromises()
      vm.form.privateKey = 'temporary-key'; vm.form.passphrase = 'temporary-phrase'
      mocks.create.mockResolvedValueOnce({ code: 400, message: '私钥格式不正确' })
      await vm.submit()
      expect(vm.form.privateKey).toBe('temporary-key')
      expect(vm.dialogVisible).toBe(true)
      vm.form.authType = 'PASSWORD'; await flushPromises()
      expect(vm.form.privateKey).toBe(''); expect(vm.form.passphrase).toBe('')
      vm.form.authType = 'PRIVATE_KEY'; await flushPromises()
      vm.form.privateKey = 'cancel-key'; vm.form.passphrase = 'cancel-phrase'
      mocks.confirm.mockResolvedValueOnce('confirm')
      await vm.closeEditor()
      expect(vm.form.privateKey).toBe(''); expect(vm.form.passphrase).toBe('')
      vm.openCreate(); await flushPromises()
      vm.form.privateKey = 'unmount-key'; vm.form.passphrase = 'unmount-phrase'
    } finally { w.unmount() }
    expect(vm.form.privateKey).toBe(''); expect(vm.form.passphrase).toBe('')
  })
  it.each(['保存并核验','保存后取消核验','取消'])('巡检交接返回原草稿，不把主机凭据写入存储；%s', async action => {
    const save = action !== '取消'
    localStorage.setItem('aiops.username','tester')
    localStorage.setItem('aiops.session','1')
    const d = writeScheduleDraft({name:'夜间巡检',cronExpr:'0 1 * * *',groupName:'',hostId:12,enabled:1,templateKey:'disk',customCommand:false},'')!
    visitHostEditor(d.id)
    mocks.route.value.query = {action:'add',draft:d.id}
    const wrapper = mount(HostListView, {global:{stubs,directives:{loading:{}}}})
    try {
      await flushPromises()
      await wrapper.get('input[placeholder="SSH 登录密码"]').setValue('secret-for-this-host')
      expect(JSON.stringify(sessionStorage)).not.toContain('secret-for-this-host')
      mocks.confirm.mockResolvedValue('confirm')
      mocks.create.mockResolvedValue({code:0,data:{id:37,host:'web',port:22,createdBy:'tester',hostKeyFp:null}})
      mocks.probe.mockResolvedValue({code:0,data:{ok:true,hostKeyFp:'fixture'}})
      mocks.pin.mockResolvedValue({code:0})
      mocks.test.mockResolvedValue({code:0,data:{connected:false}})
      await wrapper.findAll('button').find(b => b.text() === (save ? '保存并返回巡检' : '取消并返回'))!.trigger('click')
      await flushPromises()
      expect(mocks.create).toHaveBeenCalledTimes(save ? 1 : 0)
      if (save) {
        expect(mocks.replace).not.toHaveBeenCalled()
        expect(mocks.probe).toHaveBeenCalledWith(37)
        if (action === '保存并核验') {
          await wrapper.get('.fp-confirm input').setValue(true)
          await wrapper.get('.fp-body').element.closest('section')!.querySelector<HTMLButtonElement>('.sk-btn-primary')!.click()
        } else {
          await wrapper.findAll('button').find(b => b.text() === '取消')!.trigger('click')
        }
        await flushPromises()
      }
      expect(mocks.replace).toHaveBeenCalledExactlyOnceWith({name:'schedules',query:{draft:d.id}})
      expect(readScheduleDraft(d.id)).toMatchObject({stage:'editing',hostId:save ? 37 : 12,name:'夜间巡检'})
      expect(mocks.test).toHaveBeenCalledTimes(action === '保存并核验' ? 1 : 0)
    } finally {
      wrapper.unmount(); clearScheduleDraft()
      localStorage.removeItem('aiops.username'); localStorage.removeItem('aiops.session')
    }
  })
  it('读取账号期间卸载，不再发起团队请求', async () => {
    let resolve!: (value: unknown) => void
    mocks.me.mockReturnValueOnce(new Promise(r => { resolve = r }))
    useEdition().setPlatformMode('enterprise')
    const wrapper = mount(HostListView, { global: { stubs, directives: { loading: {} } } })
    await flushPromises(); wrapper.unmount()
    resolve({ code: 0, data: { username: 'old-account' } })
    await flushPromises()
    expect(mocks.teams).not.toHaveBeenCalled()
    expect(mocks.defaultTeam).not.toHaveBeenCalled()
    useEdition().setPlatformMode('personal')
  })
  it('保存成功但刷新失败时关闭表单并提示只重试刷新', async () => {
    mocks.create.mockResolvedValueOnce({ code: 0, data: {}, refreshFailed: true })
    const wrapper = mount(HostListView, { global: { stubs, directives: { loading: {} } } })
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text().includes('添加主机'))!.trigger('click')
    await wrapper.findAll('button').find(button => button.text() === '保存')!.trigger('click')
    await flushPromises()
    expect(mocks.create).toHaveBeenCalledTimes(1)
    expect(mocks.warning).toHaveBeenCalledWith('已保存，但主机列表刷新失败，请重试刷新')
    expect(wrapper.find('input[placeholder="例如 opsuser"]').exists()).toBe(false)
    wrapper.unmount()
  })
  it('团队共享后创建人也必须按当前团队角色操作', async () => {
    useEdition().setPlatformMode('enterprise')
    const wrapper = mount(HostListView, { global: { stubs, directives: { loading: {} } } })
    await flushPromises()
    const vm = wrapper.vm as unknown as {
      teams: Array<{ id: number; myRole: string }>
      canManage: (host: { createdBy: string; teamId: number | null }) => boolean
      canUse: (host: { createdBy: string; teamId: number | null }) => boolean
    }
    const shared = { createdBy: 'tester', teamId: 1 }
    vm.teams = [{ id: 1, myRole: 'OPERATOR' }]
    expect(vm.canManage(shared)).toBe(false)
    expect(vm.canUse(shared)).toBe(true)
    vm.teams = [{ id: 1, myRole: 'READONLY' }]
    expect(vm.canUse(shared)).toBe(false)
    vm.teams = [{ id: 1, myRole: 'ADMIN' }]
    expect(vm.canManage(shared)).toBe(true)
    expect(vm.canManage({ ...shared, teamId: null })).toBe(true)
    wrapper.unmount()
    useEdition().setPlatformMode('personal')
  })

  it('默认不使用 root，未保存的修改会保护刷新和关闭', async () => {
    const wrapper = mount(HostListView, { global: { stubs, directives: { loading: {} } } })
    await flushPromises()
    const add = wrapper.findAll('button').find((button) => button.text().includes('添加主机'))!
    await add.trigger('click')
    const username = wrapper.get('input[placeholder="例如 opsuser"]')
    for (const name of ['CPU 核数', '内存容量（MB）', '磁盘容量（GB）']) {
      expect(wrapper.find(`input[aria-label="${name}"]`).exists()).toBe(true)
    }
    expect((username.element as HTMLInputElement).value).toBe('')
    await username.setValue('opsuser')

    const event = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(event)
    expect(event.defaultPrevented).toBe(true)
    mocks.confirm.mockRejectedValueOnce('cancel')
    const cancel = wrapper.findAll('button').find((button) => button.text() === '取消')!
    await cancel.trigger('click')
    await flushPromises()
    expect(wrapper.find('input[placeholder="例如 opsuser"]').exists()).toBe(true)
    mocks.confirm.mockResolvedValueOnce('confirm')
    await cancel.trigger('click')
    await flushPromises()
    expect(wrapper.find('input[placeholder="例如 opsuser"]').exists()).toBe(false)
    wrapper.unmount()
  })
})

function fleet(count: number) {
  mocks.hosts.push(...Array.from({ length: count }, (_, i) => ({
    id: i + 1, name: `fleet-${i + 1}`, host: `node-${i + 1}`, port: 22, username: 'ops',
    createdBy: 'tester', status: 'online',
  } as Host)))
}
it('刷新保留首个可见主机与行内偏移，主动筛选回顶', async () => {
  fleet(120)
  const store = shallowReactive(useHostStore())
  vi.mocked(useHostStore).mockReturnValueOnce(store)
  const w = mount(HostListView, {global:{stubs,directives:{loading:{}}}})
  try {
    await flushPromises()
    const list = w.get('.directory').element as HTMLElement
    Object.defineProperty(list.querySelector('.directory-entry'), 'offsetHeight', { value: 60, configurable: true })
    list.scrollTop = 605
    store.hosts = mocks.hosts.map(h=>({...h}))
    await flushPromises()
    expect(list.scrollTop).toBe(605)
    store.hosts = mocks.hosts.slice(1)
    await flushPromises()
    expect(list.scrollTop).toBe(545)
    await w.get('input[aria-label="搜索主机"]').setValue('fleet-12')
    expect(list.scrollTop).toBe(0)
  } finally {w.unmount()}
})
it('120 台主机仅挂载滚动窗口，滚动合帧、选择和筛选保持有效', async () => {
  fleet(120)
  const w = mount(HostListView, { global: { stubs, directives: { loading: {} } } })
  try {
    await flushPromises()
    const initial = w.findAll('.machine-row')
    expect(initial.length).toBeGreaterThan(0)
    expect(initial.length).toBeLessThanOrEqual(16)
    expect(initial[0]!.text()).toContain('fleet-1')
    let frame!: FrameRequestCallback
    const request = vi.fn((cb: FrameRequestCallback) => { frame = cb; return 42 })
    vi.stubGlobal('requestAnimationFrame', request)
    vi.stubGlobal('cancelAnimationFrame', vi.fn())
    const list = w.get('.directory')
    list.element.scrollTop = 6400
    await list.trigger('scroll'); await list.trigger('scroll')
    expect(request).toHaveBeenCalledOnce()
    expect(w.findAll('.machine-row')[0]!.text()).toContain('fleet-1')
    frame(16); await w.vm.$nextTick()
    const windowRows = w.findAll('.machine-row')
    expect(windowRows.length).toBeLessThanOrEqual(16)
    expect(windowRows[0]!.attributes('data-host-id')).toBe('97')
    await windowRows[1]!.trigger('click')
    expect(w.get('.asset-detail').text()).toContain('fleet-98')
    await w.get('input[aria-label="搜索主机"]').setValue('fleet-120')
    expect(w.findAll('.machine-row')).toHaveLength(1)
    expect(w.find('.directory.is-virtual').exists()).toBe(false)
    expect(list.element.scrollTop).toBe(0)
    expect(w.get('.asset-detail').text()).toContain('fleet-120')
  } finally { w.unmount(); vi.unstubAllGlobals() }
})
it('虚拟窗口的键盘 End/Home、方向键和 Tab 边界可以访问窗口外主机', async () => {
  fleet(120)
  const w = mount(HostListView, { attachTo: document.body, global: { stubs, directives: { loading: {} } } })
  try {
    await flushPromises()
    await w.findAll('.machine-row')[0]!.trigger('keydown', { key: 'End' })
    await flushPromises()
    expect(document.activeElement?.getAttribute('data-host-id')).toBe('120')
    await w.get('[data-host-id="120"]').trigger('click')
    expect(w.get('.asset-detail').text()).toContain('fleet-120')
    await w.get('[data-host-id="120"]').trigger('keydown', { key: 'Home' })
    await flushPromises()
    expect(document.activeElement?.getAttribute('data-host-id')).toBe('1')
    await w.get('[data-host-id="1"]').trigger('keydown', { key: 'ArrowDown' })
    await flushPromises()
    expect(document.activeElement?.getAttribute('data-host-id')).toBe('2')
    const last = w.findAll('.machine-row').at(-1)!
    const next = Number(last.attributes('data-host-id')) + 1
    await last.trigger('keydown', { key: 'Tab' }); await flushPromises()
    expect(document.activeElement?.getAttribute('data-host-id')).toBe(String(next))
    const first = w.findAll('.machine-row')[0]!
    const previous = Number(first.attributes('data-host-id')) - 1
    await first.trigger('keydown', { key: 'Tab', shiftKey: true }); await flushPromises()
    expect(document.activeElement?.getAttribute('data-host-id')).toBe(String(previous))
  } finally { w.unmount() }
})
it('60 台主机直接渲染全部条目，无虚拟占位', async () => {
  fleet(60)
  const w = mount(HostListView, { global: { stubs, directives: { loading: {} } } })
  await flushPromises()
  expect(w.findAll('.machine-row')).toHaveLength(60)
  expect(w.find('.directory.is-virtual').exists()).toBe(false)
  w.unmount()
})

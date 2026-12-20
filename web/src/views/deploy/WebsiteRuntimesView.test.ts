import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { useActiveTeam } from '@/composables/useActiveTeam'
const api = vi.hoisted(() => ({ hosts: vi.fn(), probe: vi.fn(), list: vi.fn(), create: vi.fn(), install: vi.fn(), deps: vi.fn(), remove: vi.fn(), confirm: vi.fn(), prompt: vi.fn() }))
vi.mock('@/api/host', () => ({ listHosts: api.hosts }))
vi.mock('@/api/runtime', () => ({ probeRuntimes: api.probe, listRuntimeInstances: api.list, createRuntimeInstance: api.create, installRuntime: api.install, deleteRuntimeInstance: api.remove, installRuntimeDependency: api.deps }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { success: vi.fn(), error: vi.fn() }, ElMessageBox: { confirm: api.confirm, prompt: api.prompt } }))
import View from './WebsiteRuntimesView.vue'
const ElTable = defineComponent({ props: ['data'], setup(props, { slots }) { provide('rows', () => props.data); return () => h('div', slots.default?.()) } })
const ElTableColumn = defineComponent({ setup(_, { slots }) { const rows = inject<() => unknown[]>('rows')!; return () => h('div', rows().map(row => slots.default?.({ row }))) } })
function state(id: number, version = '8.3.2') { return { hostId: id, hostName: `主机${id}`, osName: 'Linux', types: [{ type: 'php', label: 'PHP', installed: true, version, path: '/usr/bin/php', installableVersions: ['8.3'] }] } }
function deferred<T>() { let resolve!: (value: T) => void; const promise = new Promise<T>(r => { resolve = r }); return { promise, resolve } }
async function mountPage(path = '/websites/runtimes') {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/websites/runtimes', component: View }] })
  await router.push(path)
  return mount(View, { global: { plugins: [router], stubs: {
  ModuleTabs: true, RouterLink: true, ElTable, ElTableColumn,
  TomcatPanel: { props: ['host'], template: '<div data-test="tomcat">Tomcat {{ host.name }}</div>' },
  ElSelect: { name: 'ElSelect', props: ['modelValue'], template: '<div><slot /></div>' }, ElOption: true, ElInput: true,
  ElDialog: { props: ['modelValue'], template: '<div v-if="modelValue"><slot /><slot name="footer" /></div>' }, ElForm: { template: '<div><slot /></div>' }, ElFormItem: { template: '<div><slot /></div>' }, ElButton: { template: '<button><slot /></button>' },
}, directives: { loading: () => {} } } }) }
beforeEach(() => {
  vi.resetAllMocks()
  useActiveTeam().setActiveTeam(null)
  api.hosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: '主机1' }, { id: 2, name: '主机2' }] })
  api.probe.mockImplementation(async id => state(id))
  api.list.mockResolvedValue([])
})
describe('运行环境主机隔离', () => {
  it('切换主机后丢弃旧响应', async () => {
    const old = deferred<ReturnType<typeof state>>()
    api.probe.mockImplementation(id => id === 1 ? old.promise : Promise.resolve(state(2, '8.3.9')))
    const page = await mountPage(); await flushPromises()
    await page.get('select[aria-label="选择目标主机"]').setValue('2'); await flushPromises()
    old.resolve(state(1)); await flushPromises()
    expect(page.text()).toContain('8.3.9'); expect(page.text()).not.toContain('8.3.2')
    page.unmount()
  })
  it('确认删除期间换主机不会向新主机发起旧实例操作', async () => {
    api.list.mockImplementation(async id => [{ id: 9, hostId: id, name: 'php-app', type: 'php', path: '/opt/aiops/runtimes/php-app', version: '8.3' }])
    const confirm = deferred<void>(); api.confirm.mockReturnValue(confirm.promise)
    const page = await mountPage(); await flushPromises()
    await page.findAll('button').find(b => b.text() === '删除')!.trigger('click')
    await page.get('select[aria-label="选择目标主机"]').setValue('2'); await flushPromises()
    confirm.resolve(); await flushPromises()
    expect(api.remove).not.toHaveBeenCalled(); page.unmount()
  })
  it('加载失败显示错误而非空列表', async () => {
    api.probe.mockRejectedValue(new Error('主机连接失败'))
    const page = await mountPage(); await flushPromises()
    expect(page.text()).toContain('主机连接失败'); expect(page.text()).not.toContain('创建实例'); page.unmount()
  })

  it('Tomcat 深链接选择指定主机，不额外检测语言环境', async () => {
    const page = await mountPage('/websites/runtimes?type=java&section=tomcat&host=2'); await flushPromises()
    expect(page.get('[data-test="tomcat"]').text()).toBe('Tomcat 主机2')
    expect(api.probe).not.toHaveBeenCalled()
    await page.get('select[aria-label="选择目标主机"]').setValue('1'); await flushPromises()
    expect(page.get('[data-test="tomcat"]').text()).toBe('Tomcat 主机1')
    expect(page.vm.$route.query.host).toBe('1')
    page.unmount()
  })

  it('深链接主机不存在时不会自动管理另一台主机', async () => {
    const page = await mountPage('/websites/runtimes?type=java&section=tomcat&host=99'); await flushPromises()
    expect(page.find('[data-test="tomcat"]').exists()).toBe(false)
    expect(page.text()).toContain('请选择可访问的主机')
    expect(api.probe).not.toHaveBeenCalled()
    page.unmount()
  })

  it('主机列表加载期间进入 Tomcat 深链接仍选择链接中的主机', async () => {
    const pending = deferred<{ code: number; data: { id: number; name: string }[] }>()
    api.hosts.mockReturnValue(pending.promise)
    const page = await mountPage()
    await page.vm.$router.push('/websites/runtimes?type=java&section=tomcat&host=2')
    pending.resolve({ code: 0, data: [{ id: 1, name: '主机1' }, { id: 2, name: '主机2' }] })
    await flushPromises()
    expect(page.get('[data-test="tomcat"]').text()).toBe('Tomcat 主机2')
    expect(api.probe).not.toHaveBeenCalled()
    page.unmount()
  })

  it('从 Tomcat 返回 Java 环境时加载数据，并支持浏览器回退', async () => {
    const page = await mountPage('/websites/runtimes?type=java&section=tomcat&host=2'); await flushPromises()
    page.findAllComponents({ name: 'ModuleTabs' })[1]!.vm.$emit('update:modelValue', 'environment'); await flushPromises()
    expect(page.find('[data-test="tomcat"]').exists()).toBe(false)
    expect(api.probe).toHaveBeenCalledWith(2)
    page.vm.$router.back(); await flushPromises()
    expect(page.get('[data-test="tomcat"]').text()).toBe('Tomcat 主机2')
    page.unmount()
  })
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'

const api = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  detail: vi.fn(),
  update: vi.fn(),
  remove: vi.fn(),
  enable: vi.fn(),
  disable: vi.fn(),
  logs: vi.fn(),
  cert: vi.fn(),
  certInfo: vi.fn(),
  importCert: vi.fn(),
  reload: vi.fn(),
}))

const hostsApi = vi.hoisted(() => ({ listHosts: vi.fn() }))
const confirmDialog = vi.hoisted(() => vi.fn(async () => {}))

vi.mock('@/api/host', () => ({ listHosts: hostsApi.listHosts }))

vi.mock('@/api/website', () => ({
  listWebsites: api.list,
  createWebsite: () => api.create(),
  getWebsite: api.detail,
  updateWebsite: () => api.update(),
  deleteWebsite: () => api.remove(),
  enableWebsite: () => api.enable(),
  disableWebsite: api.disable,
  getWebsiteLogs: api.logs,
  issueWebsiteCertificate: () => api.cert(),
  getWebsiteCertificate: api.certInfo,
  importWebsiteCertificate: api.importCert,
  reloadNginx: () => api.reload(),
}))

vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { error: vi.fn(), success: vi.fn(), warning: vi.fn(), info: vi.fn() },
  ElMessageBox: { confirm: confirmDialog },
}))

import WebsiteView from '@/views/deploy/WebsiteView.vue'

const mounted: ReturnType<typeof mount>[] = []

// el-table 在单测里走真实组件太重；这里用把每一行交给列插槽的替身，
// 操作列里的按钮（启停 / 详情 / 删除）才找得到。写法与 MonitorView.test.ts 一致。
const ElTable = defineComponent({
  props: { data: { type: Array, default: () => [] } },
  setup(props, { slots }) {
    provide('tableRows', () => props.data as unknown[])
    return () => h('div', slots.default?.())
  },
})

const ElTableColumn = defineComponent({
  setup(_, { slots }) {
    const rows = inject<() => unknown[]>('tableRows', () => [])
    return () =>
      h(
        'div',
        rows().map((row, index) =>
          h('div', { class: 'stub-cell' }, slots.default?.({ row, $index: index })),
        ),
      )
  },
})

const stubs = {
  ElTable,
  ElTableColumn,
  ElAlert: { props: ['title'], template: '<div class="stub-alert">{{ title }}</div>' },
  ElSelect: { name: 'ElSelect', props: ['modelValue'], template: '<div><slot /></div>' },
  ElOption: { props: ['label'], template: '<span />' },
  ElDialog: { name: 'ElDialog', props: ['modelValue', 'title'], template: '<div v-if="modelValue" class="stub-dialog"><slot /><slot name="footer" /></div>' },
  ElForm: { template: '<form><slot /></form>' },
  ElFormItem: { template: '<div><slot /></div>' },
  ElInput: { template: '<input />' },
  ElInputNumber: { template: '<input />' },
  ElButton: { template: '<button><slot /></button>' },
  RouterLink: { template: '<a><slot /></a>' },
}

function state(overrides: Record<string, unknown> = {}) {
  return {
    hostId: 1,
    hostName: 'web-01',
    nginxInstalled: true,
    nginxRunning: true,
    nginxVersion: 'nginx version: nginx/1.24.0',
    configDirPresent: true,
    sites: [
      {
        name: 'blog',
        domains: ['example.com', 'www.example.com'],
        type: 'static',
        rootPath: '/var/www/blog',
        upstream: '',
        port: 80,
        ssl: false,
        enabled: true,
        managed: true,
      },
      {
        name: 'api',
        domains: ['api.example.com'],
        type: 'proxy',
        rootPath: '',
        upstream: '127.0.0.1:8080',
        port: 8080,
        ssl: false,
        enabled: false,
        managed: true,
      },
    ],
    note: '',
    ...overrides,
  }
}

function page(section: 'sites' | 'certs' = 'sites') {
  const w = mount(WebsiteView, {
    props: { section },
    global: { stubs, directives: { loading: {} } },
  })
  mounted.push(w)
  return w
}

/**
 * 切到第二个页签。ModuleTabs 是真实组件，页内分区使用原生按钮组；
 * 文字里可能带角标数字（「站点 2」），所以按 key 顺序取第几个，而不是按文字匹配。
 */
async function openTab(w: ReturnType<typeof mount>, index: number) {
  const tabs = w.findAll('.p-tabs button')
  expect(tabs.length).toBeGreaterThan(index)
  await tabs[index]!.trigger('click')
  await flushPromises()
}

beforeEach(() => {
  Object.values(api).forEach((fn) => fn.mockReset())
  hostsApi.listHosts.mockReset()
  hostsApi.listHosts.mockResolvedValue({
    code: 0,
    data: [{ id: 1, name: 'web-01', host: '10.0.0.1' }],
  })
  api.list.mockResolvedValue({ code: 0, data: state() })
})

afterEach(() => mounted.splice(0).forEach((w) => w.unmount()))

describe('网站页', () => {
  it('独立证书页可以重试读取有效期，不把 HTTPS 一律标为自签', async () => {
    const certState = state(); certState.sites[0]!.ssl = true
    api.list.mockResolvedValue({ code: 0, data: certState })
    api.certInfo.mockResolvedValueOnce({ code: 500, message: '证书读取失败' }).mockResolvedValueOnce({ code: 0, data: {
      issuer: 'CN=Example CA', subject: 'CN=example.com', notBefore: '2026-01-01T00:00:00Z', notAfter: '2027-01-01T00:00:00Z', domains: ['example.com'], fingerprint: 'AB:CD', selfSigned: false,
    } })
    const w = page('certs'); await flushPromises()
    expect(w.text()).not.toContain('已签发自签证书')
    await w.findAll('button').find(b => b.text() === '证书详情')!.trigger('click'); await flushPromises()
    expect(api.certInfo).toHaveBeenCalledWith(1, 'blog')
    await w.findAll('[role="alert"] button').find(b => b.text() === '重试')!.trigger('click'); await flushPromises()
    expect(api.certInfo).toHaveBeenCalledTimes(2)
    expect(w.text()).toContain('外部签发证书'); expect(w.text()).toContain('CN=Example CA')
  })
  it('切换主机立即移除旧站点，旧写操作返回后仍显示新主机的同名站点', async () => {
    const a = state()
    const b = state({ hostId: 2, hostName: 'web-02', sites: [{ ...a.sites[0], domains: ['b.example.com'] }] })
    hostsApi.listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: 'web-01' }, { id: 2, name: 'web-02' }] })
    let finishRead!: (value: unknown) => void, finishWrite!: (value: unknown) => void
    api.list.mockResolvedValueOnce({ code: 0, data: a })
      .mockImplementationOnce(() => new Promise(resolve => { finishRead = resolve }))
    api.disable.mockImplementation(() => new Promise(resolve => { finishWrite = resolve }))
    const w = page()
    await flushPromises()
    await w.findAll('button').find(button => button.text() === '停用')!.trigger('click')
    await flushPromises()
    expect(api.disable).toHaveBeenCalledWith(1, 'blog')
    await w.get('select[aria-label="选择目标主机"]').setValue('2')
    await flushPromises()
    expect(api.list).toHaveBeenCalledWith(2)
    expect(w.text()).not.toContain('www.example.com')
    expect(w.findAll('button').some(button => button.text() === '停用')).toBe(false)
    finishRead({ code: 0, data: b })
    await flushPromises()
    finishWrite({ code: 0, data: a })
    await flushPromises()
    expect(w.text()).toContain('b.example.com')
    expect(w.text()).not.toContain('www.example.com')
    expect(api.disable).toHaveBeenCalledTimes(1)
  })

  it('关闭站点 A 并打开 B 后丢弃 A 的日志，保留 B 的访问日志', async () => {
    const [a, b] = state().sites
    api.detail.mockImplementation((_host: number, name: string) => Promise.resolve({
      code: 0, data: { site: name === 'blog' ? a : b, config: 'server {}', accessLog: [name + '-log'], errorLog: [] },
    }))
    let finishLogs!: (value: unknown) => void
    api.logs.mockImplementation(() => new Promise(resolve => { finishLogs = resolve }))
    const w = page()
    await flushPromises()
    const buttons = w.findAll('button').filter(button => button.text() === '详情')
    await buttons[0]!.trigger('click')
    await flushPromises()
    await w.findAll('button').find(button => button.text() === '刷新日志')!.trigger('click')
    expect(api.logs).toHaveBeenCalledWith(1, 'blog', 100)
    w.findAllComponents({ name: 'ElDialog' }).find(dialog => dialog.props('title') === '站点 blog')!.vm.$emit('update:modelValue', false)
    await buttons[1]!.trigger('click')
    await flushPromises()
    finishLogs({ code: 0, data: { access: ['old-blog-log'], error: [] } })
    await flushPromises()
    await w.findAll('button').find(button => button.text() === '访问日志')!.trigger('click')
    expect(w.text()).toContain('api-log')
    expect(w.text()).not.toContain('old-blog-log')
  })

  it('切走主机再切回后，原确认框仍不能提交操作', async () => {
    hostsApi.listHosts.mockResolvedValue({ code: 0, data: [{ id: 1 }, { id: 2 }] })
    api.list.mockImplementation((id: number) => ({ code: 0, data: state({ hostId: id }) }))
    let confirm!: () => void
    confirmDialog.mockImplementationOnce(() => new Promise<void>(resolve => { confirm = resolve }))
    const w = page()
    await flushPromises()
    await w.findAll('button').find(button => button.text() === '停用')!.trigger('click')
    const selector = w.get('select[aria-label="选择目标主机"]')
    await selector.setValue('2')
    await flushPromises()
    await selector.setValue('1')
    await flushPromises()
    confirm()
    await flushPromises()
    expect(api.disable).not.toHaveBeenCalled()
  })

  it('关闭后重开同名站点，第一次详情响应不能覆盖重新打开的结果', async () => {
    const site = state().sites[0]
    const result = (config: string) => ({ code: 0, data: { site, config, accessLog: [], errorLog: [] } })
    let finish!: (value: unknown) => void
    api.detail.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
      .mockResolvedValueOnce(result('current-config'))
    const w = page()
    await flushPromises()
    const open = w.findAll('button').find(button => button.text() === '详情')!
    await open.trigger('click')
    const dialog = w.findAllComponents({ name: 'ElDialog' }).find(item => item.props('modelValue'))!
    dialog.vm.$emit('update:modelValue', false)
    await open.trigger('click')
    await flushPromises()
    finish(result('previous-config'))
    await flushPromises()
    expect(w.text()).toContain('current-config')
    expect(w.text()).not.toContain('previous-config')
  })

  it('列出平台站点，并显示类型、监听与状态', async () => {
    const w = page()
    await flushPromises()
    const text = w.text()
    expect(text).toContain('blog')
    expect(text).toContain('example.com, www.example.com')
    expect(text).toContain('静态站点')
    expect(text).toContain('反向代理')
    expect(text).toContain('已启用')
    expect(text).toContain('已停用')
    // 反代站点展示上游地址，静态站点展示根目录
    expect(text).toContain('127.0.0.1:8080')
    expect(text).toContain('/var/www/blog')
  })

  it('创建网站按钮会先做表单校验，不通过不发请求', async () => {
    const w = page()
    await flushPromises()
    const createBtn = w.findAll('button').find((b) => b.text().includes('创建网站'))
    expect(createBtn).toBeTruthy()
    await createBtn!.trigger('click')

    const saveBtn = w.findAll('button').find((b) => b.text() === '保存')
    expect(saveBtn).toBeTruthy()
    await saveBtn!.trigger('click')

    const { ElMessage } = await import('@/plugins/element-plus')
    expect(ElMessage.warning).toHaveBeenCalled()
    expect(api.create).not.toHaveBeenCalled()
  })

  it('读取失败时显示错误态并可重试，而不是当成空列表', async () => {
    api.list.mockResolvedValueOnce({ code: 500, message: '连接主机失败' })
    const w = page()
    await flushPromises()
    expect(w.text()).toContain('连接主机失败')
    expect(w.find('[role="alert"]').exists()).toBe(true)

    api.list.mockResolvedValue({ code: 0, data: state() })
    await w.get('[role="alert"] button').trigger('click')
    await flushPromises()
    expect(w.text()).toContain('blog')
  })

  it('站点详情首次读取失败后，重试仍使用原站点名称', async () => {
    api.detail.mockResolvedValueOnce({ code: 500, message: '读取超时' })
    const w = page()
    await flushPromises()
    const detailBtn = w.findAll('button').find((b) => b.text() === '详情')
    expect(detailBtn).toBeTruthy()
    await detailBtn!.trigger('click')
    await flushPromises()
    expect(w.text()).toContain('读取超时')

    api.detail.mockResolvedValueOnce({ code: 0, data: {
      site: state().sites[0], config: 'server {}', accessLog: '', errorLog: '',
    } })
    const retry = w.findAll('[role="alert"] button').find((b) => b.text() === '重试')
    expect(retry).toBeTruthy()
    await retry!.trigger('click')
    await flushPromises()
    expect(api.detail).toHaveBeenCalledTimes(2)
    expect(w.text()).toContain('server {}')
  })

  it('整个主机没有主机时给空态和下一步', async () => {
    hostsApi.listHosts.mockResolvedValueOnce({ code: 0, data: [] })
    const w = page()
    await flushPromises()
    expect(w.text()).toContain('暂无可管理的主机')
  })

  it('未安装 nginx 时说明原因并给出安装提示，不显示建站入口', async () => {
    api.list.mockResolvedValue({
      code: 0,
      data: state({
        nginxInstalled: false,
        nginxRunning: false,
        nginxVersion: '',
        configDirPresent: false,
        sites: [],
        note: '未检测到 Nginx',
      }),
    })
    const w = page()
    await flushPromises()
    expect(w.text()).toContain('未检测到 Nginx')
    expect(w.text()).toContain('去应用商店安装')
    expect(w.text()).toContain('apt install nginx')
    expect(w.find('.stub-alert').exists()).toBe(false)
    expect(w.findAll('button').some((b) => b.text().includes('创建网站'))).toBe(false)
  })

  it('nginx 装了但没运行时给出警告条', async () => {
    api.list.mockResolvedValue({
      code: 0,
      data: state({ nginxRunning: false, note: 'Nginx 已安装但未运行' }),
    })
    const w = page()
    await flushPromises()
    expect(w.text()).toContain('Nginx 已安装但未运行')
  })

  it('概览页签显示 nginx 状态与统计', async () => {
    const w = page()
    await flushPromises()
    await openTab(w, 1)
    const text = w.text()
    expect(text).toContain('站点总数')
    expect(text).toContain('反向代理')
    expect(text).toContain('nginx version: nginx/1.24.0')
    expect(text).toContain('/etc/nginx/conf.d')
  })
})

it.each([0,65536])('拒绝越界的反向代理端口 %i', async port => {
  const w = page()
  await flushPromises()
  const vm = w.vm as unknown as {form: Record<string,unknown>,validateForm:()=>string}
  Object.assign(vm.form,{name:'test', domains:'example.org',type:'proxy',port:80,upstream:'127.0.0.1:'+port})
  expect(vm.validateForm()).toContain('上游端口')
})

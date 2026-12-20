import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'
import { takeResourceChat } from '@/utils/resourceChat'

const mocks = vi.hoisted(() => ({
  listHosts: vi.fn(),
  getContainers: vi.fn(),
  getContainerLogs: vi.fn(),
  controlContainer: vi.fn(),
  removeContainer: vi.fn(),
  createContainer: vi.fn(),
  pullContainerImage: vi.fn(),
  removeContainerImage: vi.fn(),
  pruneContainerImages: vi.fn(),
  renameContainer: vi.fn(),
  listComposeTemplates: vi.fn(),
  createComposeTemplate: vi.fn(),
  updateComposeTemplate: vi.fn(),
  deleteComposeTemplate: vi.fn(),
  getContainerRegistry: vi.fn(),
  getContainerSetting: vi.fn(),
  getContainerDaemonConfig: vi.fn(),
  getContainerDiagnostics: vi.fn(),
  getContainerRawOutput: vi.fn(),
  confirm: vi.fn(),
  prompt: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
  push: vi.fn(),
}))

vi.mock('vue-router', async (loadOriginal) => ({
  ...await loadOriginal<typeof import('vue-router')>(),
  useRouter: () => ({ push: mocks.push }),
}))

vi.mock('@/api/host', () => ({ listHosts: mocks.listHosts }))
vi.mock('@/api/container', () => ({
  getContainers: mocks.getContainers,
  getContainerLogs: mocks.getContainerLogs,
  controlContainer: mocks.controlContainer,
  removeContainer: mocks.removeContainer,
  createContainer: mocks.createContainer,
  pullContainerImage: mocks.pullContainerImage,
  removeContainerImage: mocks.removeContainerImage,
  pruneContainerImages: mocks.pruneContainerImages,
  renameContainer: mocks.renameContainer,
  listComposeTemplates: mocks.listComposeTemplates,
  createComposeTemplate: mocks.createComposeTemplate,
  updateComposeTemplate: mocks.updateComposeTemplate,
  deleteComposeTemplate: mocks.deleteComposeTemplate,
  getContainerRegistry: mocks.getContainerRegistry,
  getContainerSetting: mocks.getContainerSetting,
  getContainerDaemonConfig: mocks.getContainerDaemonConfig,
  getContainerDiagnostics: mocks.getContainerDiagnostics,
  getContainerRawOutput: mocks.getContainerRawOutput,
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { success: mocks.success, error: mocks.error, warning: mocks.warning },
  ElMessageBox: { confirm: mocks.confirm, prompt: mocks.prompt },
}))

import ContainerManageView from '@/views/deploy/ContainerManageView.vue'

const HOST = { id: 3, name: 'docker-host' }
const HOST_B = { id: 4, name: 'docker-host-b' }

function overview(over: Partial<Record<string, unknown>> = {}) {
  return {
    code: 0,
    data: {
      hostId: 3,
      hostName: 'docker-host',
      available: true,
      message: null,
      dockerVersion: '27.0.0',
      total: 1,
      running: 1,
      stopped: 0,
      networks: 1,
      volumes: 1,
      composeProjects: 0,
      disk: [],
      registryMirrors: 'null',
      containers: [
        { id: 'a1b2c3d4', name: 'web', image: 'nginx:1.27', state: 'running', status: 'Up', ports: '80:80' },
      ],
      images: [
        { id: 'sha256:aaa', repository: 'nginx', tag: '1.27', size: '190MB', createdSince: '1 day' },
      ],
      networkList: [],
      volumeList: [],
      composeList: [],
      ...over,
    },
  }
}

const stubs = {
  RouterLink: { template: '<a><slot /></a>' },
  ElSelect: {
    props: ['modelValue'],
    emits: ['update:modelValue', 'change'],
    template:
      '<select :value="modelValue" @change="const value = typeof modelValue === \'number\' ? Number($event.target.value) : $event.target.value; $emit(\'update:modelValue\', value); $emit(\'change\', value)"><slot /></select>',
  },
  ElOption: { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
  ElDialog: {
    props: ['modelValue'],
    template: '<section v-if="modelValue" class="dialog"><slot /><slot name="footer" /></section>',
  },
  // 新建 / 拉取 / 模板三处已改成居中弹窗，弹窗同样要渲染 footer，
  // 否则「确认」按钮点不到。class 统一成 dialog，测试按同一选择器定位。
  ElTable: defineComponent({
    props: { data: { type: Array, default: () => [] } },
    setup(props, { slots }) {
      provide('tableRows', () => props.data as unknown[])
      return () => h('div', slots.default?.())
    },
  }),
  ElTableColumn: defineComponent({
    setup(_, { slots }) {
      const rows = inject<() => unknown[]>('tableRows', () => [])
      return () =>
        h(
          'div',
          { class: 'stub-cell' },
          rows().map((row, index) => h('div', slots.default?.({ row, $index: index }))),
        )
    },
  }),
  ElCard: {
    props: ['shadow'],
    template: '<section class="card"><slot name="header" /><slot /></section>',
  },
  ElDropdown: { template: '<div><slot /><slot name="dropdown" /></div>' },
  ElDropdownMenu: { template: '<div><slot /></div>' },
  ElDropdownItem: {
    props: ['disabled'],
    emits: ['click'],
    template: '<button type="button" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>',
  },
  // 页面大量使用 el-button（含页签、行内动作、弹窗底部）：测试环境不装 Element Plus，
  // 不 stub 就会渲染成空壳，按钮文字与点击都拿不到。
  ElButton: {
    props: ['type', 'link', 'plain', 'disabled', 'size'],
    emits: ['click'],
    template: '<button type="button" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>',
  },
  // el-input 在弹窗表单里承载名字/镜像/端口等输入：必须渲染成原生控件，
  // 否则测试无法 setValue，也拿不到绑定值。
  ElInput: defineComponent({
    props: ['modelValue', 'type', 'rows', 'placeholder', 'disabled', 'maxlength'],
    emits: ['update:modelValue'],
    setup(props, { emit }) {
      return () => {
        const val = props.modelValue ?? ''
        const on = (e: Event) => emit('update:modelValue', (e.target as HTMLInputElement).value)
        return props.type === 'textarea'
          ? h('textarea', { value: val, placeholder: props.placeholder, disabled: props.disabled, onInput: on })
          : h('input', { value: val, placeholder: props.placeholder, disabled: props.disabled, onInput: on })
      }
    },
  }),
  ElDescriptions: { template: '<dl><slot /></dl>' },
  ElDescriptionsItem: { props: ['label'], template: '<div>{{ label }}<slot /></div>' },
  ElDivider: { template: '<span class="divider" />' },
  ElEmpty: { props: ['description'], template: '<div class="empty">{{ description }}</div>' },
  ElRadioGroup: defineComponent({
    props: ['modelValue'], emits: ['update:modelValue'],
    setup(_, { slots, emit }) {
      provide('pickRadio', (value: string) => emit('update:modelValue', value))
      return () => h('div', slots.default?.())
    },
  }),
  ElRadioButton: defineComponent({
    props: ['value'],
    setup(props, { slots }) {
      const pick = inject<(value: string) => void>('pickRadio')!
      return () => h('button', { type: 'button', onClick: () => pick(props.value) }, slots.default?.())
    },
  }),
  ElTag: { props: ['type', 'round', 'effect'], template: '<span class="tag"><slot /></span>' },
  ElTooltip: { template: '<span><slot /></span>' },
  ElPopover: { template: '<div><slot name="reference" /><slot /></div>' },
  StatRow: { template: '<div class="stat-row"><slot /></div>' },
  MetricCard: { props: ['label', 'value'], template: '<div>{{ label }}={{ value }}</div>' },
}

function mountPage() {
  return mount(ContainerManageView, {
    global: { stubs, directives: { loading: {} } },
  })
}

/**
 * 按可见文字找按钮。
 * 页签按钮在文字后还带一个条数角标（「容器 1」），所以先比完整文本，再退到前缀匹配，
 * 否则「容器」会先命中页签而不是行内动作。
 */
function button(wrapper: ReturnType<typeof mountPage>, text: string) {
  const all = wrapper.findAll('button')
  const normalized = (b: { text: () => string }) => b.text().replace(/\s+/g, ' ').trim()
  return (
    all.find((b) => normalized(b) === text)
    ?? all.find((b) => normalized(b).startsWith(text))
  )
}

/** 弹窗底部的同名按钮（「确认」）要和页面上的「创建」区分开 */
function dialogButton(wrapper: ReturnType<typeof mountPage>, text: string) {
  return wrapper
    .find('.dialog')
    .findAll('button')
    .find((b) => b.text().trim() === text)
}

/**
 * 列表默认使用表格，列插槽和更多菜单由上面的 stub 渲染。
 */
async function openContainersTab(wrapper: ReturnType<typeof mountPage>) {
  await button(wrapper, '容器')!.trigger('click')
  await flushPromises()
}

beforeEach(() => {
  localStorage.removeItem('CT-VIEW')
  vi.clearAllMocks()
  mocks.listHosts.mockResolvedValue({ code: 0, data: [HOST] })
  mocks.getContainers.mockImplementation(async (id: number) => overview({
    hostId: id, hostName: id === HOST_B.id ? HOST_B.name : HOST.name,
  }))
  mocks.listComposeTemplates.mockResolvedValue({ code: 0, data: [] })
  mocks.getContainerDaemonConfig.mockResolvedValue({ code: 0, data: {
    path: '/etc/docker/daemon.json', content: '{}', revision: 'a'.repeat(64),
    writable: true, pendingRestart: false, backupPath: '',
  } })
})

describe('容器页 · 工作台页头', () => {
  it('标题、引擎版本、当前主机与十个页签共用一个页头，切换时更新数据', async () => {
    mocks.listHosts.mockResolvedValueOnce({ code: 0, data: [HOST, HOST_B] })
    const wrapper = mountPage()
    await flushPromises()
    const head = wrapper.get('.container-page > .resource-heading.has-tabs')
    expect(head.get('h1').text()).toBe('容器管理')
    expect(head.get('.resource-version').text()).toBe('Docker 27.0.0')
    expect(head.get('.ct-runtime-summary').text()).toContain('1 / 1')
    expect(head.findAll('.resource-tabs .p-tab')).toHaveLength(10)
    expect(head.get('.p-tab[aria-pressed="true"]').text()).toBe('容器')
    await head.findAll('.p-tab')[3]!.trigger('click')
    await flushPromises()
    expect(head.get('.p-tab[aria-pressed="true"]').text()).toBe('镜像')
    mocks.getContainers.mockResolvedValueOnce(overview({
      hostId: HOST_B.id, dockerVersion: '28.1.0', total: 2, running: 0, images: [],
    }))
    await head.get('.resource-actions select').setValue(String(HOST_B.id))
    await flushPromises()
    expect(head.get('.resource-version').text()).toBe('Docker 28.1.0')
    expect(head.get('.ct-runtime-summary').text()).toContain('0 / 2')
    expect(head.get('.ct-runtime-summary').text()).toContain('镜像 0')
    expect(head.find('.ct-running.is-live').exists()).toBe(false)
    wrapper.unmount()
  })

  it('Docker 不可用时保留选择器和诊断入口，不展示过期的运行数字', async () => {
    mocks.getContainers.mockResolvedValueOnce(overview({ available: false }))
    const wrapper = mountPage()
    await flushPromises()
    const head = wrapper.get('.resource-heading')
    expect(head.find('.ct-runtime-summary').exists()).toBe(false)
    expect(head.find('.resource-version').exists()).toBe(false)
    expect(head.find('.host-select').exists()).toBe(true)
    expect(head.get('.resource-tabs').text()).toContain('诊断')
    wrapper.unmount()
  })
})

describe('容器页 · 列表交互', () => {
  it('预览只采用所选筛选行，长行限长，交接绑定宿主机且不自动发送', async () => {
    mocks.getContainerLogs.mockResolvedValue({code:0,data:{text:'INFO 未选择\nWARN 第一项\nWARN 第二项' + 'x'.repeat(6100) + '\nWARN 最后一项'}})
    const wrapper = mountPage(); await flushPromises()
    await wrapper.get('.ct-name').trigger('click'); await flushPromises()
    await wrapper.get('[aria-label="筛选日志行"]').setValue('WARN')
    await dialogButton(wrapper, 'AI 解读日志')!.trigger('click')
    await wrapper.get('#ct-log-first').setValue('2')
    await wrapper.get('#ct-log-last').setValue('2')
    const preview = wrapper.get('.ct-log-share pre').text()
    expect(preview).toHaveLength(6000)
    expect(preview).toMatch(/^WARN 第二项/)
    expect(mocks.push).not.toHaveBeenCalled()
    await dialogButton(wrapper, '带入 AI 对话')!.trigger('click'); await flushPromises()
    const route = mocks.push.mock.calls[0][0]
    expect(JSON.stringify(route)).not.toContain('WARN')
    const handoff = takeResourceChat(route.query.resource)!
    expect(handoff.target).toEqual({hostId:HOST.id})
    expect(handoff.start).toBe(false)
    expect(handoff.materialSource).toEqual({kind:'logs'})
    expect(handoff.prompt).toContain('web')
    expect(handoff.prompt).toContain('a1b2c3d4')
    expect(handoff.prompt.endsWith(preview)).toBe(true)
    expect(handoff.prompt).not.toMatch(/未选择|第一项|最后一项/)
    expect(mocks.getContainerLogs).toHaveBeenCalledOnce()
    wrapper.unmount()
  })

  it('拒绝越界或过长行范围，筛选没有结果时不能创建草稿', async () => {
    mocks.getContainerLogs.mockResolvedValue({code:0,data:{text:Array.from({length:45},(_,i)=>'line '+(i+1)).join('\n')}})
    const wrapper = mountPage(); await flushPromises()
    await wrapper.get('.ct-name').trigger('click'); await flushPromises()
    await dialogButton(wrapper, 'AI 解读日志')!.trigger('click')
    expect(wrapper.get('.ct-log-share pre').text().split('\n')[0]).toBe('line 16')
    await wrapper.get('#ct-log-first').setValue('1')
    expect(dialogButton(wrapper,'带入 AI 对话')!.attributes()).toHaveProperty('disabled')
    expect(wrapper.get('.ct-log-share [role=alert]').text()).toContain('最多选择 30 行')
    await wrapper.get('#ct-log-last').setValue('0')
    expect(dialogButton(wrapper,'带入 AI 对话')!.attributes()).toHaveProperty('disabled')
    await wrapper.get('[aria-label="筛选日志行"]').setValue('no matches')
    expect(wrapper.find('.ct-log-share').exists()).toBe(false)
    expect(dialogButton(wrapper,'AI 解读日志')!.attributes()).toHaveProperty('disabled')
    expect(mocks.push).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('切主机使日志弹窗和迟到的返回同时作废，失败结果不能带入对话', async () => {
    mocks.listHosts.mockResolvedValue({code:0,data:[HOST,HOST_B]})
    mocks.getContainers.mockImplementation(async (id:number)=>overview({hostId:id}))
    let finish!: (value:unknown)=>void
    mocks.getContainerLogs.mockImplementationOnce(()=>new Promise(resolve=>{finish=resolve}))
      .mockResolvedValueOnce({code:500,message:'日志服务不可用'})
    const wrapper=mountPage(); await flushPromises()
    await wrapper.get('.ct-name').trigger('click')
    expect(dialogButton(wrapper,'AI 解读日志')!.attributes()).toHaveProperty('disabled')
    await wrapper.get('select[aria-label="选择目标主机"]').setValue(String(HOST_B.id))
    await flushPromises()
    expect(wrapper.find('.logs-wrap').exists()).toBe(false)
    await wrapper.get('.ct-name').trigger('click'); await flushPromises()
    finish({code:0,data:{text:'旧主机私有输出'}}); await flushPromises()
    expect(wrapper.text()).not.toContain('旧主机私有输出')
    expect(wrapper.text()).toContain('日志服务不可用')
    expect(dialogButton(wrapper,'AI 解读日志')!.attributes()).toHaveProperty('disabled')
    wrapper.unmount()
  })
  it('按镜像精确定位容器，筛选已读取的日志不重复请求 SSH', async () => {
    mocks.getContainers.mockResolvedValue(overview({containers:[
      { id:'a12345678901', name:'gateway', image:'nginx', state:'running', ports:'' },
      { id:'a12345678902', name:'worker', image:'nginx:alpine', state:'running', ports:'' },
    ],images:[{id:'sha256:deadbeefdead',repository:'nginx',tag:'latest',size:'20MB',createdSince:''}]}))
    mocks.getContainerLogs.mockResolvedValue({code:0,data:{text:'ready\nWARN timeout\nready\n'}})
    const wrapper=mountPage(); await flushPromises()
    await button(wrapper,'镜像')!.trigger('click'); await flushPromises()
    await button(wrapper,'1 个匹配')!.trigger('click'); await flushPromises()
    expect(wrapper.findAll('.ct-name').map(n=>n.text())).toEqual(['gateway'])
    await wrapper.get('.ct-name').trigger('click'); await flushPromises()
    await wrapper.get('[aria-label="筛选日志行"]').setValue('warn')
    expect(wrapper.get('.logs').text()).toBe('WARN timeout')
    expect(mocks.getContainerLogs).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })
  it('分页后搜索回到第一页，匹配项不受当前页限制', async () => {
    const containers = Array.from({ length: 25 }, (_, i) => ({
      id: `id-${i}`, name: `web-${i}`, image: 'nginx:alpine', state: 'running', status: 'Up', ports: '',
    }))
    mocks.getContainers.mockResolvedValue(overview({ containers, total: 25 }))
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.findAll('.ct-name')).toHaveLength(20)
    await wrapper.get('button[aria-label="下一页"]').trigger('click')
    expect(wrapper.findAll('.ct-name')).toHaveLength(5)
    await wrapper.get('input[type="search"]').setValue('web-24')
    await wrapper.get('input[type="search"]').trigger('keydown.enter')
    expect(wrapper.findAll('.ct-name').map((item) => item.text())).toEqual(['web-24'])
    expect(wrapper.get('[aria-current="page"]').text()).toBe('1')
    wrapper.unmount()
  })

  it('筛选后的名称排序覆盖所有页', async () => {
    const containers = Array.from({ length: 25 }, (_, i) => ({
      id: `id-${i}`, name: `web-${String(i).padStart(2, '0')}`, image: 'nginx', state: 'running', status: 'Up', ports: '',
    }))
    mocks.getContainers.mockResolvedValue(overview({ containers, total: 25 }))
    const wrapper = mountPage()
    await flushPromises()
    wrapper.findComponent(stubs.ElTable).vm.$emit('sort-change', { order: 'descending' })
    await flushPromises()
    expect(wrapper.findAll('.ct-name')[0]!.text()).toBe('web-24')
    expect(wrapper.findAll('.ct-name')[19]!.text()).toBe('web-05')
    wrapper.unmount()
  })

  it('批量操作只处理选中项，发生错误后停止并刷新真实状态', async () => {
    mocks.confirm.mockResolvedValue('confirm')
    mocks.controlContainer.mockResolvedValueOnce({ code: 0 }).mockResolvedValueOnce({ code: 400, message: '权限不足' })
    const rows = ['first', 'second', 'third'].map(name => ({
      id: name, name, state: 'running', image: 'nginx', status: 'Up', ports: '',
    }))
    mocks.getContainers.mockResolvedValue(overview({ containers: rows, total: rows.length }))
    const wrapper = mountPage()
    await flushPromises()
    wrapper.findComponent(stubs.ElTable).vm.$emit('selection-change', rows)
    await flushPromises()
    await wrapper.get('select[aria-label="批量操作类型"]').setValue('stop')
    await button(wrapper, '批量操作')!.trigger('click')
    await flushPromises()
    expect(mocks.confirm).toHaveBeenCalledWith(expect.stringContaining('first、second、third'), '批量停止', expect.any(Object))
    expect(mocks.controlContainer.mock.calls).toEqual([[3, 'first', 'stop'], [3, 'second', 'stop']])
    expect(mocks.error).toHaveBeenCalledWith('second：权限不足')
    expect(mocks.getContainers).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('定时刷新保留列表且卸载后停止请求', async () => {
    const wrapper = mountPage()
    await flushPromises()
    let resolve!: (value: ReturnType<typeof overview>) => void
    mocks.getContainers.mockImplementationOnce(() => new Promise((done) => { resolve = done }))
    vi.useFakeTimers()
    try {
      await wrapper.get('select[aria-label="自动刷新间隔"]').setValue('30')
      await vi.advanceTimersByTimeAsync(30000)
      expect(mocks.getContainers).toHaveBeenCalledTimes(2)
      expect(wrapper.findAll('.ct-name')).toHaveLength(1)
      await vi.advanceTimersByTimeAsync(30000)
      expect(mocks.getContainers).toHaveBeenCalledTimes(2)
      resolve(overview())
      await flushPromises()
      wrapper.unmount()
      await vi.advanceTimersByTimeAsync(60000)
      expect(mocks.getContainers).toHaveBeenCalledTimes(2)
    } finally {
      vi.useRealTimers()
    }
  })

  it('确认批量操作期间切换主机，不对新主机提交旧容器', async () => {
    mocks.listHosts.mockResolvedValue({ code: 0, data: [HOST, HOST_B] })
    let confirm!: (value: string) => void
    mocks.confirm.mockImplementationOnce(() => new Promise((done) => { confirm = done }))
    const wrapper = mountPage()
    await flushPromises()
    wrapper.findComponent(stubs.ElTable).vm.$emit('selection-change', [{ id: 'a1b2c3d4', name: 'web' }])
    await flushPromises()
    await wrapper.get('select[aria-label="批量操作类型"]').setValue('stop')
    await button(wrapper, '批量操作')!.trigger('click')
    await wrapper.get('select[aria-label="选择目标主机"]').setValue('4')
    await flushPromises()
    confirm('confirm')
    await flushPromises()
    expect(mocks.controlContainer).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('长镜像和端口原文可读，健康状态与运行时间分行', async () => {
    const name = 'cluster-service-' + 'x'.repeat(34)
    const image = 'registry.example.invalid:5000/platform/worker:42'
    mocks.getContainers.mockResolvedValueOnce(overview({ containers: [
      { id: 'c1', name, image, state: 'running', status: 'Up 25 minutes (healthy)', ports: '0.0.0.0:21115-21119->21115-21119/tcp' },
    ] }))
    const view = mountPage()
    await flushPromises()
    expect(view.get('.ct-name').attributes('title')).toBe(name)
    expect(view.get('.ct-image-pill').text()).toBe(image)
    expect(view.get('.ct-runtime').element.textContent).toBe('已运行 25 分钟\n（健康）')
    expect(view.get('.port-pill').text()).toBe('21115-21119 → 21115-21119/TCP')
    view.unmount()
  })

  it('保留顶部十个功能页与卡片、列表两种操作入口', async () => {
    const wrapper = mountPage()
    await flushPromises()
    const tabs = wrapper.get('[aria-label="容器视图"]').findAll('button').map(tab => tab.text().replace('模版', '模板'))
    expect(tabs).toEqual(['概览', '容器', '编排', '镜像', '网络', '存储卷', '仓库', '编排模板', '配置', '诊断'])
    await wrapper.get('[aria-label="卡片视图"]').trigger('click')
    await flushPromises()
    expect(wrapper.findComponent(stubs.ElTable).exists()).toBe(false)
    expect(wrapper.get('.ct-card').text()).toContain('web')
    expect(button(wrapper, '日志')).toBeTruthy()
    await wrapper.get('[aria-label="列表视图"]').trigger('click')
    await flushPromises()
    expect(wrapper.findComponent(stubs.ElTable).exists()).toBe(true)
    expect(wrapper.get('.ct-name').text()).toBe('web')
    expect(button(wrapper, '日志')).toBeTruthy()
    wrapper.unmount()
  })

  it('批量工具只随本页可见选择出现，筛选、搜索与翻页均清除隐藏目标', async () => {
    const rows = Array.from({ length: 24 }, (_, i) => ({
      id: 'id-' + i, name: 'web-' + i, image: 'nginx', state: i === 1 ? 'exited' : 'running', status: '', ports: '',
    }))
    mocks.getContainers.mockResolvedValue(overview({ containers: rows, total: rows.length }))
    const wrapper = mountPage()
    await flushPromises()
    const batch = () => wrapper.find('[aria-label="批量操作类型"]')
    async function selectRows(indices: number[]) {
      wrapper.findComponent(stubs.ElTable).vm.$emit('selection-change', indices.map(i => rows[i]))
      await flushPromises()
    }
    expect(batch().exists()).toBe(false)
    await selectRows([0])
    expect(batch().exists()).toBe(true)
    const stopped = wrapper.get('[aria-label="容器状态筛选"]').findAll('button').find(b => b.text().includes('停止'))!
    await stopped.trigger('click')
    await flushPromises()
    expect(wrapper.findAll('.ct-name').map(b => b.text())).toEqual(['web-1'])
    expect(batch().exists()).toBe(false)
    await selectRows([0])
    expect(batch().exists()).toBe(false)
    await stopped.trigger('click')
    await flushPromises()
    await selectRows([0])
    const search = wrapper.get('input[type="search"]')
    await search.setValue('web-23')
    await search.trigger('keydown.enter')
    expect(batch().exists()).toBe(false)
    await search.setValue('')
    await search.trigger('keydown.enter')
    await selectRows([0])
    await wrapper.get('button[aria-label="下一页"]').trigger('click')
    expect(batch().exists()).toBe(false)
    await selectRows([0])
    expect(batch().exists()).toBe(false)
    expect(mocks.controlContainer).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('等待批量确认时筛选已隐藏容器，旧确认不能执行', async () => {
    const row = overview().data.containers[0]!
    let confirm!: () => void
    mocks.confirm.mockImplementationOnce(() => new Promise<void>(done => { confirm = done }))
    const wrapper = mountPage()
    await flushPromises()
    wrapper.findComponent(stubs.ElTable).vm.$emit('selection-change', [row])
    await flushPromises()
    await wrapper.get('[aria-label="批量操作类型"]').setValue('stop')
    await button(wrapper, '批量操作')!.trigger('click')
    const search = wrapper.get('input[type="search"]')
    await search.setValue('other-container')
    await search.trigger('keydown.enter')
    confirm()
    await flushPromises()
    expect(mocks.controlContainer).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('确认期间离开又回到同一主机，原来的删除确认失效', async () => {
    mocks.listHosts.mockResolvedValue({ code: 0, data: [HOST, HOST_B] })
    mocks.getContainers.mockImplementation(async (id: number) => overview({ hostId: id, hostName: 'docker-' + id }))
    let confirm!: () => void
    mocks.confirm.mockImplementationOnce(() => new Promise<void>(done => { confirm = done }))
    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '删除')!.trigger('click')
    await wrapper.get('[aria-label="选择目标主机"]').setValue(String(HOST_B.id))
    await flushPromises()
    await wrapper.get('[aria-label="选择目标主机"]').setValue(String(HOST.id))
    await flushPromises()
    confirm()
    await flushPromises()
    expect(mocks.removeContainer).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('主机响应身份不匹配时不展示容器，也不提供行操作', async () => {
    mocks.getContainers.mockResolvedValue(overview({ hostId: HOST_B.id, hostName: HOST_B.name }))
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toMatch(/主机/)
    expect(wrapper.find('.ct-name').exists()).toBe(false)
    expect(button(wrapper, '删除')).toBeUndefined()
    wrapper.unmount()
  })
})

describe('容器页 · 新增写能力', () => {
  it('创建表单保留自定义命令的具体风险提示', async () => {
    const wrapper = mountPage()
    await flushPromises()

    await openContainersTab(wrapper)

    const create = button(wrapper, '创建')
    expect(create).toBeTruthy()
    await create!.trigger('click')
    await flushPromises()

    const dialog = wrapper.find('.dialog')
    expect(dialog.exists()).toBe(true)
    expect(dialog.text()).toContain('自定义命令可修改容器及挂载目录')
    // 危险的 docker run 参数不提供界面开关，杜绝「点了才被后端拒」的假按钮
    expect(dialog.text()).not.toContain('--privileged')
    wrapper.unmount()
  })

  it('创建容器把表单拆成行数组交给接口', async () => {
    mocks.createContainer.mockResolvedValue({
      code: 0,
      data: { containerId: 'abc123', name: 'web2', image: 'nginx:1.27', command: "docker run -d 'x'", recorded: true },
    })
    const wrapper = mountPage()
    await flushPromises()
    await openContainersTab(wrapper)
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()

    await dialogButton(wrapper, '批量文本')!.trigger('click')
    await flushPromises()

    const inputs = wrapper.findAll('.dialog input')
    await inputs[0]!.setValue('web2')
    await inputs[1]!.setValue('nginx:1.27')
    const areas = wrapper.findAll('.dialog textarea')
    await areas[0]!.setValue('8080:80\n8443:443')
    await areas[1]!.setValue('/srv/web:/data')
    await areas[2]!.setValue('TZ=UTC\nA=1')
    await areas[3]!.setValue('nginx -g "daemon off;"')

    await dialogButton(wrapper, '创建容器')!.trigger('click')
    await flushPromises()

    expect(mocks.createContainer).toHaveBeenCalledWith(3, {
      name: 'web2',
      image: 'nginx:1.27',
      ports: ['8080:80', '8443:443'],
      volumes: ['/srv/web:/data'],
      env: ['TZ=UTC', 'A=1'],
      restart: 'no',
      command: 'nginx -g "daemon off;"',
      note: undefined,
    })
    wrapper.unmount()
  })

  it('创建容器结构化表单可动态添加端口、挂载与环境变量', async () => {
    mocks.createContainer.mockResolvedValue({
      code: 0,
      data: { containerId: 'def456', name: 'api', image: 'nginx:alpine', command: 'docker run -d', recorded: true },
    })
    const wrapper = mountPage()
    await flushPromises()
    await openContainersTab(wrapper)
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()

    await wrapper.get('#container-create-name').setValue('api')
    await wrapper.get('#container-create-image').setValue('nginx:alpine')
    await dialogButton(wrapper, '+ 添加端口')!.trigger('click')
    await wrapper.get('input[aria-label="宿主机端口"]').setValue('9090')
    await wrapper.get('input[aria-label="容器端口"]').setValue('80')
    await dialogButton(wrapper, '+ 添加挂载')!.trigger('click')
    await wrapper.get('input[aria-label="宿主机路径"]').setValue('/srv/api')
    await wrapper.get('input[aria-label="容器路径"]').setValue('/app')
    await dialogButton(wrapper, '环境变量')!.trigger('click')
    await dialogButton(wrapper, '+ 添加变量')!.trigger('click')
    await wrapper.get('input[aria-label="环境变量名"]').setValue('NODE_ENV')
    await wrapper.get('input[aria-label="环境变量值"]').setValue('production')

    await dialogButton(wrapper, '创建容器')!.trigger('click')
    await flushPromises()

    expect(mocks.createContainer).toHaveBeenCalledWith(3, {
      name: 'api',
      image: 'nginx:alpine',
      ports: ['9090:80'],
      volumes: ['/srv/api:/app'],
      env: ['NODE_ENV=production'],
      restart: 'no',
      command: undefined,
      note: undefined,
    })
    wrapper.unmount()
  })

  it('镜像页签有拉取与删除，删除悬空镜像用镜像 ID 而不是 <none>:<none>', async () => {
    mocks.getContainers.mockResolvedValue(overview({
      images: [
        { id: 'sha256:bbb', repository: '<none>', tag: '<none>', size: '10MB', createdSince: '2 days' },
      ],
    }))
    mocks.confirm.mockResolvedValue('confirm')
    mocks.removeContainerImage.mockResolvedValue({ code: 0, data: '' })

    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '镜像')!.trigger('click')
    await flushPromises()

    expect(button(wrapper, '拉取镜像')).toBeTruthy()
    await button(wrapper, '删除')!.trigger('click')
    await flushPromises()

    expect(mocks.removeContainerImage).toHaveBeenCalledWith(3, 'sha256:bbb', true)
    wrapper.unmount()
  })

  it('容器行有重命名，成功后刷新列表', async () => {
    mocks.prompt.mockResolvedValue({ value: 'web-new' })
    mocks.renameContainer.mockResolvedValue({ code: 0, data: '' })

    const wrapper = mountPage()
    await flushPromises()
    await openContainersTab(wrapper)

    await button(wrapper, '重命名')!.trigger('click')
    await flushPromises()

    expect(mocks.renameContainer).toHaveBeenCalledWith(3, 'a1b2c3d4', 'web-new')
    expect(mocks.getContainers).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('后端拒绝时如实展示原因，不当作成功', async () => {
    mocks.pullContainerImage.mockResolvedValue({ code: 400, message: '镜像名格式不对' })

    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '镜像')!.trigger('click')
    await flushPromises()
    await button(wrapper, '拉取镜像')!.trigger('click')
    await flushPromises()

    await wrapper.find('.dialog input').setValue('Nginx')
    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.error).toHaveBeenCalledWith('镜像名格式不对')
    wrapper.unmount()
  })
})

describe('容器页 · 切换主机不会串配置', () => {
  function runtimeVersion(wrapper: ReturnType<typeof mountPage>): string {
    return wrapper.get('.docker-config-runtime > div:last-child dd').text()
  }

  function deferred<T>() {
    let resolve!: (v: T) => void
    const promise = new Promise<T>((r) => {
      resolve = r
    })
    return { promise, resolve }
  }

  async function pickHost(wrapper: ReturnType<typeof mountPage>, id: number) {
    const select = wrapper.get('select')
    await select.setValue(String(id))
    await flushPromises()
  }

  beforeEach(() => {
    mocks.listHosts.mockResolvedValue({ code: 0, data: [HOST, HOST_B] })
    mocks.getContainerRegistry.mockResolvedValue({
      code: 0,
      data: { available: true, message: null, mirrors: ['https://mirror-a.example'], auths: [] },
    })
    mocks.getContainerSetting.mockResolvedValue({
      code: 0,
      data: {
        available: true,
        message: null,
        version: '27.0.0',
        storageDriver: 'overlay2',
        dataRoot: '/var/lib/docker',
        loggingDriver: 'json-file',
        cgroupDriver: 'systemd',
        ipv6: 'false',
        defaultRuntime: 'runc',
        mirrors: ['https://mirror-a.example'],
        disk: [],
        daemonJson: null,
        daemonJsonReason: null,
        iptables: true,
        liveRestore: false,
        socketPath: '/var/run/docker.sock',
        socketExists: true,
      },
    })
  })

  it('A 主机看过的仓库不会留在 B 主机页签里', async () => {
    mocks.getContainerRegistry.mockImplementation((id: number) =>
      Promise.resolve({
        code: 0,
        data: {
          available: true,
          message: null,
          mirrors: id === HOST.id ? ['https://mirror-a.example'] : ['https://mirror-b.example'],
          auths: [],
        },
      }),
    )

    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '仓库')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('mirror-a.example')

    // 只切主机：当前页签必须自己重新读取
    await pickHost(wrapper, HOST_B.id)

    expect(wrapper.text()).toContain('mirror-b.example')
    expect(wrapper.text()).not.toContain('mirror-a.example')
    wrapper.unmount()
  })

  it('旧主机的慢响应不能覆盖新主机，也不能把新请求的 loading 提前结束', async () => {
    const slowA = deferred<unknown>()
    const slowB = deferred<unknown>()
    mocks.getContainerRegistry.mockImplementation((id: number) =>
      id === HOST.id ? slowA.promise : slowB.promise,
    )

    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '仓库')!.trigger('click')
    await flushPromises()

    await pickHost(wrapper, HOST_B.id)

    // B 还没回来：A 的响应先到，不能写进 B 的页签
    slowA.resolve({ code: 0, data: { available: true, message: null, mirrors: ['https://stale-a'], auths: [] } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('stale-a')
    expect(wrapper.text()).toContain('正在读取 Docker 配置…')

    slowB.resolve({ code: 0, data: { available: true, message: null, mirrors: ['https://fresh-b'], auths: [] } })
    await flushPromises()
    expect(wrapper.text()).toContain('fresh-b')
    expect(wrapper.text()).not.toContain('正在读取 docker 配置…')
    wrapper.unmount()
  })

  it('切主机时旧的 setting 加载态不会挡住新主机重新读取', async () => {
    const slowA = deferred<unknown>()
    mocks.getContainerSetting.mockImplementationOnce(() => slowA.promise)

    const wrapper = mountPage()
    await flushPromises()
    // A 请求挂起时切主机：旧的 loading 与数据都必须作废，否则新主机的读取会被挡在入口
    await button(wrapper, '配置')!.trigger('click')
    await flushPromises()

    const settingForB = {
      code: 0,
      data: {
        available: true,
        message: null,
        version: '25.0.0',
        storageDriver: 'overlay2',
        dataRoot: '/var/lib/docker',
        mirrors: ['https://mirror-b.example'],
        loggingDriver: 'json-file-b',
        cgroupDriver: 'systemd',
        ipv6: 'false',
        defaultRuntime: 'runc',
        disk: [],
        daemonJson: null,
        daemonJsonReason: null,
        iptables: true,
        liveRestore: false,
        socketPath: '/var/run/docker.sock',
        socketExists: true,
      },
    }
    mocks.getContainerSetting.mockImplementation((id: number) =>
      id === HOST.id ? slowA.promise : Promise.resolve(settingForB),
    )
    // 只切主机：配置页签必须自己重新读取，且不能被 A 的在途请求挡住
    await pickHost(wrapper, HOST_B.id)
    expect(mocks.getContainerSetting).toHaveBeenLastCalledWith(HOST_B.id)
    // 配置页显示的是 B 自己的运行版本
    expect(runtimeVersion(wrapper)).toBe('25.0.0')

    slowA.resolve({
      code: 0,
      data: {
        available: true,
        message: null,
        version: '99.9.9',
        storageDriver: 'overlay2',
        dataRoot: '/var/lib/docker',
        mirrors: ['https://mirror-stale.example'],
        loggingDriver: 'json-file-stale',
        cgroupDriver: 'systemd',
        ipv6: 'false',
        defaultRuntime: 'runc',
        disk: [],
        daemonJson: null,
        daemonJsonReason: null,
        iptables: true,
        liveRestore: false,
        socketPath: '/var/run/docker.sock',
        socketExists: true,
      },
    })
    await flushPromises()
    expect(runtimeVersion(wrapper)).toBe('25.0.0')
    wrapper.unmount()
  })

  it('读取失败显示具体原因与重试，不装作空数据', async () => {
    mocks.getContainerRegistry.mockResolvedValue({ code: 500, message: 'docker 守护进程无响应' })
    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '仓库')!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('docker 守护进程无响应')
    expect(wrapper.text()).toContain('重试')

    mocks.getContainerRegistry.mockResolvedValue({
      code: 0,
      data: { available: true, message: null, mirrors: ['https://mirror-a.example'], auths: [] },
    })
    await button(wrapper, '重试')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).not.toContain('docker 守护进程无响应')
    expect(wrapper.text()).toContain('mirror-a.example')
    wrapper.unmount()
  })
})

it('从容器页打开应用商店时保留选中的主机编号', async () => {
  const wrapper = mountPage()
  await flushPromises()
  const vm = wrapper.vm as unknown as { goAppStore: () => void; hostId: number }
  vm.hostId = HOST.id
  vm.goAppStore()
  expect(mocks.push).toHaveBeenCalledWith({name:'apps',query:{hostId:String(HOST.id)}})
  wrapper.unmount()
})

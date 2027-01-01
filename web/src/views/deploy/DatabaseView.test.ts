import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter, RouterView } from 'vue-router'
import { queryDraft, takeResourceChat } from '@/utils/resourceChat'

const api = vi.hoisted(() => ({
  listHosts: vi.fn(),
  detectDatabases: vi.fn(),
  hostDbOverview: vi.fn(),
  hostDbStatus: vi.fn(),
  hostDbVariables: vi.fn(),
  hostDbSaveVariables: vi.fn(),
  hostDbReadConfig: vi.fn(),
  hostDbSaveConfig: vi.fn(),
  hostDbLogs: vi.fn(),
  hostDbSlowLogs: vi.fn(),
  hostDbUsers: vi.fn(),
  hostDbCreateUser: vi.fn(),
  hostDbUpdateUser: vi.fn(),
  hostDbDropUser: vi.fn(),
  hostDbAddGrant: vi.fn(),
  hostDbRevokeGrant: vi.fn(),
  hostDbCreateDatabase: vi.fn(),
  hostDbDropDatabase: vi.fn(),
  hostDbUpdateDescription: vi.fn(),
  hostDbRemoteAccess: vi.fn(),
  hostDbRootPassword: vi.fn(),
  hostDbControlService: vi.fn(),
  hostDbListBackups: vi.fn(),
  hostDbCreateBackup: vi.fn(),
  hostDbRestoreBackup: vi.fn(),
  hostDbDeleteBackup: vi.fn(),
  hostDbRedisExec: vi.fn(),
  hostDbTables: vi.fn(),
  hostDbQuery: vi.fn(),
  listDbInstances: vi.fn(),
  createDbInstance: vi.fn(),
  updateDbInstance: vi.fn(),
  deleteDbInstance: vi.fn(),
  testDbInstance: vi.fn(),
  listDatabases: vi.fn(),
  listTables: vi.fn(),
  runQuery: vi.fn(),
  getDbOverview: vi.fn(),
  listDbUsers: vi.fn(),
  listBackups: vi.fn(),
  createDatabase: vi.fn(),
  dropDatabase: vi.fn(),
  createDbUser: vi.fn(),
  dropDbUser: vi.fn(),
  createBackup: vi.fn(),
  restoreBackup: vi.fn(),
  deleteBackup: vi.fn(),
  getDbService: vi.fn(),
  updateDbDescription: vi.fn(),
  controlDbService: vi.fn(),
  prompt: vi.fn(),
  confirm: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
  info: vi.fn(),
}))

vi.mock('@/api/host', () => ({ listHosts: api.listHosts }))
vi.mock('@/api/terminal', () => ({ terminalTicket: vi.fn().mockResolvedValue({ code: 0, data: { ticket: 't', expiresIn: 60 } }) }))
vi.mock('@/api/database', () => ({
  detectDatabases: api.detectDatabases,
  hostDbOverview: api.hostDbOverview,
  hostDbStatus: api.hostDbStatus,
  hostDbVariables: api.hostDbVariables,
  hostDbSaveVariables: api.hostDbSaveVariables,
  hostDbReadConfig: api.hostDbReadConfig,
  hostDbSaveConfig: api.hostDbSaveConfig,
  hostDbLogs: api.hostDbLogs,
  hostDbSlowLogs: api.hostDbSlowLogs,
  hostDbUsers: api.hostDbUsers,
  hostDbCreateUser: api.hostDbCreateUser,
  hostDbUpdateUser: api.hostDbUpdateUser,
  hostDbDropUser: api.hostDbDropUser,
  hostDbAddGrant: api.hostDbAddGrant,
  hostDbRevokeGrant: api.hostDbRevokeGrant,
  hostDbCreateDatabase: api.hostDbCreateDatabase,
  hostDbDropDatabase: api.hostDbDropDatabase,
  hostDbUpdateDescription: api.hostDbUpdateDescription,
  hostDbRemoteAccess: api.hostDbRemoteAccess,
  hostDbRootPassword: api.hostDbRootPassword,
  hostDbControlService: api.hostDbControlService,
  hostDbListBackups: api.hostDbListBackups,
  hostDbCreateBackup: api.hostDbCreateBackup,
  hostDbRestoreBackup: api.hostDbRestoreBackup,
  hostDbDeleteBackup: api.hostDbDeleteBackup,
  hostDbRedisExec: api.hostDbRedisExec,
  hostDbTables: api.hostDbTables,
  hostDbQuery: api.hostDbQuery,
  listDbInstances: api.listDbInstances,
  createDbInstance: api.createDbInstance,
  updateDbInstance: api.updateDbInstance,
  deleteDbInstance: api.deleteDbInstance,
  testDbInstance: api.testDbInstance,
  listDatabases: api.listDatabases,
  listTables: api.listTables,
  runQuery: api.runQuery,
  getDbOverview: api.getDbOverview,
  listDbUsers: api.listDbUsers,
  listBackups: api.listBackups,
  createDatabase: api.createDatabase,
  dropDatabase: api.dropDatabase,
  createDbUser: api.createDbUser,
  dropDbUser: api.dropDbUser,
  createBackup: api.createBackup,
  restoreBackup: api.restoreBackup,
  deleteBackup: api.deleteBackup,
  getDbService: api.getDbService,
  controlDbService: api.controlDbService,
  updateDbDescription: api.updateDbDescription,
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { success: api.success, error: api.error, warning: api.warning, info: api.info },
  ElMessageBox: { confirm: api.confirm, prompt: api.prompt },
}))

import DatabaseView from '@/views/deploy/DatabaseView.vue'

const HOST = { id: 7, name: 'db-host', host: '10.0.0.7' }
const INSTANCE = {
  id: 11,
  name: '订单库',
  hostId: 7,
  hostName: 'db-host',
  engine: 'mysql',
  port: 3306,
  dbUser: 'reader',
  note: '生产',
  createdAt: '2026-11-09T00:00:00',
}

const INSTANCE_B = {
  id: 12,
  name: '用户库',
  hostId: 7,
  hostName: 'db-host',
  engine: 'mysql',
  port: 3307,
  dbUser: 'reader2',
  note: '',
  createdAt: '2026-11-09T00:00:00',
}

const stubs = {
  RouterLink: { template: '<a><slot /></a>' },
  ElDialog: {
    props: ['modelValue', 'title'],
    template: '<section v-if="modelValue" class="dialog"><header v-if="title">{{ title }}</header><slot name="header" /><slot /><slot name="footer" /></section>',
  },
  ElDrawer: {
    props: ['modelValue'],
    template: '<aside v-if="modelValue" class="drawer"><slot name="header" /><slot /><slot name="footer" /></aside>',
  },
  ElDropdown: {
    emits: ['command'],
    template: '<div class="dropdown"><slot /><slot name="dropdown" /></div>',
  },
  ElDropdownMenu: { template: '<div class="dropdown-menu"><slot /></div>' },
  ElDropdownItem: {
    props: ['command'],
    template: '<button type="button" class="dropdown-item" @click="$parent?.$parent?.$emit?.(\'command\', command)"><slot /></button>',
  },
  ElDivider: { template: '<span class="divider" />' },
  ElSwitch: {
    props: ['modelValue'],
    emits: ['update:modelValue', 'change'],
    template: '<input type="checkbox" :checked="modelValue" @change="$emit(\'update:modelValue\', $event.target.checked); $emit(\'change\', $event.target.checked)" />',
  },
  ElCheckbox: {
    props: ['modelValue'],
    emits: ['update:modelValue', 'change'],
    template: '<label><input type="checkbox" :checked="modelValue" @change="$emit(\'update:modelValue\', $event.target.checked); $emit(\'change\', $event.target.checked)" /><slot /></label>',
  },
  ElRadioGroup: {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<div class="radio-group"><slot /></div>',
  },
  ElRadioButton: { template: '<button type="button"><slot /></button>' },
  ElPopover: { template: '<span><slot name="reference" /><slot /></span>' },
  ElForm: { template: '<form><slot /></form>' },
  ElFormItem: { template: '<div><slot /></div>' },
  ElInput: {
    props: ['modelValue', 'type', 'placeholder'],
    emits: ['update:modelValue'],
    template:
      '<input :type="type || \'text\'" :placeholder="placeholder" :value="modelValue" ' +
      '@input="$emit(\'update:modelValue\', $event.target.value)" />',
  },
  ElInputNumber: {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input type="number" :value="modelValue" />',
  },
  ElSelect: {
    props: ['modelValue'],
    emits: ['update:modelValue', 'change'],
    template:
      '<select :value="modelValue" @change="const raw=$event.target.value; const val = raw !== \'\' && !isNaN(Number(raw)) ? Number(raw) : raw; $emit(\'update:modelValue\', val); $emit(\'change\', val)"><slot /></select>',
  },
  ElSelectV2: {
    props: ['modelValue', 'options', 'props'],
    emits: ['update:modelValue'],
    template: `<select :value="modelValue" @change="$emit('update:modelValue', $event.target.value)">
      <optgroup v-for="group in options" :key="group.name" :label="group[props.label]">
        <option v-for="opt in group.options" :key="opt.key" :value="opt[props.value]">{{ opt[props.label] }}</option>
      </optgroup>
    </select>`,
  },
  ElOption: {
    props: ['label', 'value'],
    template: '<option :value="value">{{ label }}</option>',
  },
  ElTable: {
    props: ['data'],
    provide(this: { data: unknown[] }): Record<string, unknown> {
      return { tableData: this.data }
    },
    template: '<div class="table"><slot /></div>',
  },
  ElTableColumn: {
    inject: ['tableData'],
    props: ['prop'],
    template:
      '<div class="column"><template v-for="(row, i) in tableData" :key="i">' +
      '<slot :row="row" :$index="i">{{ prop ? row[prop] : \'\' }}</slot></template></div>',
  },
  ElTag: { template: '<span><slot /></span>' },
  ElButton: {
    emits: ['click'],
    template: '<button type="button" @click="$emit(\'click\')"><slot /></button>',
  },
  DbTerminalDrawer: {
    props: ['modelValue'],
    template: '<div v-if="modelValue" class="term-drawer-stub">终端已打开</div>',
  },
}

function mountPage() {
  return mount(DatabaseView, {
    global: {
      stubs,
      directives: { loading: {} },
    },
  })
}

async function linkedPage(path = '/databases') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/databases', name: 'databases', component: DatabaseView },
      { path: '/diagnose', name: 'diagnose', component: { template: '<p>运维助手</p>' } },
    ],
  })
  await router.push(path)
  const page = mount(RouterView, { global: { plugins: [router], stubs, directives: { loading: {} } } })
  await flushPromises()
  return { page, router }
}

function button(wrapper: Pick<ReturnType<typeof mountPage>, 'findAll'>, text: string) {
  return wrapper.findAll('button').find((b) => b.text().includes(text))
}

beforeEach(() => {
  vi.clearAllMocks()
  api.listHosts.mockResolvedValue({ code: 0, data: [HOST] })
  api.detectDatabases.mockResolvedValue({ code: 0, data: { services: [], warnings: [] } })
  api.hostDbOverview.mockResolvedValue({
    code: 0,
    data: {
      connected: true,
      authRequired: false,
      authHint: '',
      version: '8.4.5',
      remoteAccess: true,
      hostAddress: '10.0.0.7',
      databases: [{ name: 'halo', tables: 12, users: ['halo@%'], description: null, createdAt: '2026-04-14T00:05:12Z' }],
    },
  })
  api.hostDbStatus.mockResolvedValue({
    code: 0,
    data: { engine: 'mysql', run: '2026-11-21 22:43:45', uptime: 1000, connections: 42, bytesSent: 1024, bytesReceived: 512, questions: 240, comCommit: 10, comRollback: 0, file: 'binlog.000105', position: '403905' },
  })
  api.hostDbLogs.mockResolvedValue({ code: 0, data: { source: 'docker', content: 'ready for connections' } })
  api.hostDbReadConfig.mockResolvedValue({ code: 0, data: { path: '/etc/mysql/my.cnf', content: '[mysqld]\nport=3306', writable: true, source: 'host' } })
  api.hostDbUsers.mockResolvedValue({ code: 0, data: [{ user: 'halo', host: '%', databases: ['halo'] }] })
  api.listDbInstances.mockResolvedValue({ code: 0, data: [INSTANCE] })
  api.createDbInstance.mockResolvedValue({ code: 0, data: INSTANCE })
  api.updateDbInstance.mockResolvedValue({ code: 0, data: INSTANCE })
  api.deleteDbInstance.mockResolvedValue({ code: 0, data: null })
  api.testDbInstance.mockResolvedValue({ code: 0, data: { ok: true, tookMs: 12 } })
  api.listDatabases.mockResolvedValue({ code: 0, data: ['app'] })
  api.listTables.mockResolvedValue({ code: 0, data: ['orders'] })
  api.runQuery.mockResolvedValue({
    code: 0,
    data: { engine: 'mysql', columns: [], rows: [], rowCount: 0, truncated: false, raw: '' },
  })
  api.getDbOverview.mockResolvedValue({
    code: 0,
    data: { version: '8.0.30', databases: [{ name: 'app', tables: 3, users: [] }] },
  })
  api.listDbUsers.mockResolvedValue({ code: 0, data: [] })
  api.listBackups.mockResolvedValue({ code: 0, data: [] })
  api.createDatabase.mockResolvedValue({ code: 0, data: null })
  api.dropDatabase.mockResolvedValue({ code: 0, data: null })
  api.updateDbDescription.mockImplementation((_id: number, _name: string, description: string) =>
    Promise.resolve({ code: 0, data: description }),
  )
  api.controlDbService.mockResolvedValue({
    code: 0,
    data: { mode: 'docker', name: 'mysql', status: 'Up' },
  })
  api.confirm.mockResolvedValue('confirm')
})

afterEach(() => vi.clearAllMocks())

describe('数据库页面 · 自动识别主机进程与管理视图', () => {
  it('选中主机后自动识别运行中的数据库进程，展示状态条并自动加载库列表', async () => {
    api.listDbInstances.mockResolvedValue({ code: 0, data: [] })
    api.detectDatabases.mockResolvedValue({
      code: 0,
      data: {
        services: [{
          engine: 'mysql',
          vendor: 'mysql',
          name: 'mysql',
          source: 'docker',
          port: 3306,
          internalPort: 3306,
          local: true,
          status: 'running',
          version: '8.4.5',
          containerName: 'mysql',
        }],
        warnings: [],
      },
    })

    const page = mountPage()
    await flushPromises()

    expect(page.text()).toContain('MySQL')
    expect(page.text()).toContain('已启动')
    expect(page.text()).toContain('版本 8.4.5')
    expect(page.text()).toContain('halo')
    expect(page.text()).toContain('1 个用户')
    expect(api.hostDbOverview).toHaveBeenCalledWith(
      HOST.id,
      expect.objectContaining({ engine: 'mysql', source: 'docker', name: 'mysql', port: 3306 }),
    )

    // 启停命令不能裸露在状态栏，原有动作仍可在两个分组中找到。
    expect(button(page, '服务操作')).toBeTruthy()
    expect(page.get('.db-status-ops .dropdown-menu').text()).toContain('停止服务')
    expect(page.get('.db-status-ops .dropdown-menu').text()).toContain('重启服务')
    expect(page.get('.db-main-card .dropdown-menu').text()).toContain('从服务器同步')
    expect(page.get('.db-main-card .dropdown-menu').text()).toContain('终端')
    expect(api.controlDbService).not.toHaveBeenCalled()

    // 点击「设置」进入设置子视图并加载当前状态
    await button(page, '设置')!.trigger('click')
    await flushPromises()
    expect(api.hostDbStatus).toHaveBeenCalled()
    expect(page.text()).toContain('基础参数')
    expect(page.text()).toContain('binlog.000105')
    page.unmount()
  })

  it('切换主机后忽略旧识别结果，自动识别新主机端口并支持补充凭据预填', async () => {
    let finish!: (value: unknown) => void
    api.listHosts.mockResolvedValue({ code: 0, data: [HOST, { id: 8, name: '第二台', host: '10.0.0.8' }] })
    api.listDbInstances.mockResolvedValue({ code: 0, data: [] })
    api.detectDatabases.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve }))
    const services = [{
      engine: 'mysql',
      vendor: 'mysql',
      name: 'custom-database',
      source: 'docker',
      port: 32769,
      internalPort: 3306,
      local: true,
      status: 'running',
      version: '8.4.5',
    }]
    api.detectDatabases.mockResolvedValueOnce({ code: 0, data: { services, warnings: [] } })
    api.hostDbOverview.mockResolvedValueOnce({
      code: 0,
      data: {
        connected: false,
        authRequired: true,
        authHint: 'Access denied',
        version: '8.4.5',
        remoteAccess: false,
        hostAddress: '10.0.0.8',
        databases: [],
      },
    })

    const page = mountPage()
    await flushPromises()
    await page.get('select[aria-label="按主机筛选"]').setValue('8')
    await flushPromises()
    finish({ code: 0, data: { services: [{ ...services[0], name: '旧主机' }], warnings: [] } })
    await flushPromises()

    expect(page.text()).toContain('32769')
    expect(page.text()).not.toContain('旧主机')
    await button(page, '补充连接凭据')!.trigger('click')
    expect(page.get<HTMLInputElement>('input[placeholder="例如：生产订单库"]').element.value).toBe('custom-database')
    expect(page.get<HTMLInputElement>('input[type="number"]').element.value).toBe('32769')
    expect(api.createDbInstance).not.toHaveBeenCalled()
    page.unmount()
  })
})

describe('数据库页面 · 业务码与表单', () => {
  it('拟稿只发送用户所选表与需求，返回原库后可还原离开前的手写 SQL', async () => {
    api.listTables.mockResolvedValue({ code: 0, data: ['orders', 'private_payroll'] })
    api.runQuery.mockResolvedValue({ code: 0, data: { engine: 'mysql', rows: [['私有结果样本']], columns: ['内容'], rowCount: 1 } })
    const { router, page } = await linkedPage()
    await page.get('.db-name').trigger('click'); await flushPromises()
    await page.get('#db-sql-input').setValue("SELECT '本机手写草稿'")
    await button(page, '执行')!.trigger('click'); await flushPromises()
    await button(page, 'AI 拟写 SQL')!.trigger('click')
    await page.get('#ai-query-table').setValue('orders')
    await page.get('#ai-query-request').setValue('预览前 20 行')
    await page.get('#ai-query-form').trigger('submit'); await flushPromises()
    expect(router.currentRoute.value.name).toBe('diagnose')
    const request = takeResourceChat(router.currentRoute.value.query.resource)!
    expect(request.start).toBe(false)
    expect(request.target).toEqual({ hostId: HOST.id })
    expect(request.prompt).toContain('orders')
    expect(request.prompt).toContain('预览前 20 行')
    for (const omitted of ['私有结果样本', '本机手写草稿', 'private_payroll', 'reader']) expect(request.prompt).not.toContain(omitted)
    const returned = queryDraft({ instanceId: INSTANCE.id, hostId: HOST.id, database: 'app', engine: 'mysql' }, 'SELECT * FROM orders LIMIT 20')
    await router.push(returned); await flushPromises()
    expect((page.get('#db-sql-input').element as HTMLInputElement).value).toBe('SELECT * FROM orders LIMIT 20')
    expect(api.runQuery).toHaveBeenCalledTimes(1)
    await button(page, '还原草稿')!.trigger('click')
    expect((page.get('#db-sql-input').element as HTMLInputElement).value).toBe("SELECT '本机手写草稿'")
    await router.push('/diagnose')
    await router.push(returned); await flushPromises()
    expect(page.get('.query-notice').text()).toContain('已使用或已过期')
    expect(api.runQuery).toHaveBeenCalledTimes(1)
    page.unmount()
  })

  it('原实例和库都须仍可访问，回填时不会降级至默认数据库', async () => {
    const { router, page } = await linkedPage()
    const scope = { instanceId: INSTANCE.id, hostId: HOST.id, database: '旧数据库', engine: 'mysql' as const }
    await router.push(queryDraft(scope, 'SELECT 405')); await flushPromises()
    expect(page.get('.query-notice').text()).toContain('原数据库无法核验')
    expect(page.find('#db-sql-input').exists()).toBe(false)
    await router.push(queryDraft({ ...scope, hostId: 89 }, 'SELECT 406')); await flushPromises()
    expect(page.get('.query-notice').text()).toContain('原实例或主机暂不可用')
    expect(api.runQuery).not.toHaveBeenCalled()
    page.unmount()
  })

  it('中途退出 AI 对话也可在原实例原库恢复手写 SQL', async () => {
    const { router, page } = await linkedPage()
    await page.get('.db-name').trigger('click'); await flushPromises()
    await page.get('#db-sql-input').setValue('SELECT 73001')
    await button(page, 'AI 拟写 SQL')!.trigger('click')
    await page.get('#ai-query-request').setValue('生成查询')
    await page.get('#ai-query-form').trigger('submit'); await flushPromises()
    expect(router.currentRoute.value.name).toBe('diagnose')
    await router.push('/databases'); await flushPromises()
    await page.get('.db-name').trigger('click'); await flushPromises()
    expect((page.get('#db-sql-input').element as HTMLInputElement).value).toBe('SELECT 73001')
    expect(api.runQuery).not.toHaveBeenCalled()
    page.unmount()
  })

  it('从不同实例返回到指定的非首选数据库', async () => {
    api.listDbInstances.mockResolvedValue({ code: 0, data: [INSTANCE, { ...INSTANCE_B, engine: 'postgres' }] })
    api.listDatabases.mockResolvedValue({ code: 0, data: ['first', 'second'] })
    const { router, page } = await linkedPage()
    await router.push(queryDraft({ instanceId: INSTANCE_B.id, hostId: HOST.id, database: 'second', engine: 'postgres' }, 'SELECT 7')); await flushPromises()
    expect((page.get('select[aria-label="选择数据库"]').element as HTMLSelectElement).value).toBe('second')
    expect((page.get('#db-sql-input').element as HTMLInputElement).value).toBe('SELECT 7')
    expect(api.listTables).toHaveBeenLastCalledWith(INSTANCE_B.id, 'second')
    expect(api.runQuery).not.toHaveBeenCalled()
    page.unmount()
  })

  it('第一条回填仍在读取库表时，第二次回填绑定新实例，迟到响应不覆盖新草稿', async () => {
    api.listDbInstances.mockResolvedValue({ code: 0, data: [INSTANCE, INSTANCE_B] })
    let resolveOld!: (value: unknown) => void
    api.listTables.mockImplementation((id: number) => id === INSTANCE.id
      ? new Promise((resolve) => { resolveOld = resolve })
      : Promise.resolve({ code: 0, data: ['fresh_table'] }))
    const { router, page } = await linkedPage()
    const scope = { hostId: HOST.id, database: 'app', engine: 'mysql' as const }
    await router.push(queryDraft({ ...scope, instanceId: INSTANCE.id }, 'SELECT 101')); await flushPromises()
    await router.push(queryDraft({ ...scope, instanceId: INSTANCE_B.id }, 'SELECT 202')); await flushPromises()
    resolveOld({ code: 0, data: ['old_table'] }); await flushPromises()
    expect((page.get('#db-sql-input').element as HTMLInputElement).value).toBe('SELECT 202')
    expect(page.get('.query-catalog').text()).not.toContain('old_table')
    expect(api.runQuery).not.toHaveBeenCalled()
    await button(page, '执行')!.trigger('click'); await flushPromises()
    expect(api.runQuery).toHaveBeenCalledExactlyOnceWith(INSTANCE_B.id, 'app', 'SELECT 202')
    page.unmount()
  })

  it('点击真实表名只生成只读草稿，保留标识符转义并支持还原', async () => {
    api.listTables.mockResolvedValue({ code: 0, data: ['order`items'] })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.get('.db-name').trigger('click'); await flushPromises()
    const calls = api.runQuery.mock.calls.length
    const input = wrapper.get('#db-sql-input')
    await input.setValue('SELECT 42')
    await wrapper.get('.query-tables .table-chip').trigger('click')
    expect((input.element as HTMLInputElement).value).toBe('SELECT * FROM `order``items` LIMIT 50')
    expect(api.runQuery.mock.calls).toHaveLength(calls)
    await button(wrapper, '还原草稿')!.trigger('click')
    expect((input.element as HTMLInputElement).value).toBe('SELECT 42')
    wrapper.unmount()
  })

  it('从 Redis 页登记时使用 Redis 默认端口并允许无口令连接', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, 'Redis')!.trigger('click')
    await button(wrapper, '登记实例')!.trigger('click')
    expect((wrapper.get('.dialog input[type="number"]').element as HTMLInputElement).value).toBe('6379')
    await wrapper.get('input[placeholder="例如：生产订单库"]').setValue('cache')
    await button(wrapper, '保存')!.trigger('click')
    await flushPromises()
    expect(api.createDbInstance).toHaveBeenCalledWith(expect.objectContaining({
      engine: 'redis', port: 6379, dbUser: '',
    }))
    expect(api.warning).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('保存返回 400 时不提示成功、不关闭表单', async () => {
    api.createDbInstance.mockResolvedValueOnce({ code: 400, message: '名称太长（最多 64 字）' })
    const wrapper = mountPage()
    await flushPromises()

    await button(wrapper, '远程服务器')!.trigger('click')
    await button(wrapper, '添加远程服务器')!.trigger('click')
    await wrapper.get('input[placeholder="例如：生产订单库"]').setValue('订单库')
    await wrapper.get('input[placeholder="建议使用只有查询权限的账号"]').setValue('reader')
    await wrapper.get('input[type="password"]').setValue('secret')
    await button(wrapper, '保存')!.trigger('click')
    await flushPromises()

    expect(api.success).not.toHaveBeenCalled()
    expect(api.error).toHaveBeenCalledWith('名称太长（最多 64 字）')
    expect(wrapper.find('input[placeholder="例如：生产订单库"]').exists()).toBe(true)
    wrapper.unmount()
  })

  it('编辑时口令留空不提交 password，保存成功后才关闭表单', async () => {
    const wrapper = mountPage()
    await flushPromises()

    await button(wrapper, '编辑')!.trigger('click')
    expect((wrapper.get('input[type="password"]').element as HTMLInputElement).value).toBe('')
    await button(wrapper, '保存')!.trigger('click')
    await flushPromises()

    expect(api.updateDbInstance).toHaveBeenCalled()
    const payload = api.updateDbInstance.mock.calls[0]![1] as Record<string, unknown>
    expect(payload.password).toBeUndefined()
    expect(api.success).toHaveBeenCalledWith('已保存')
    expect(wrapper.find('input[type="password"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('连接测试返回 400 时不提示“连接正常”', async () => {
    api.testDbInstance.mockResolvedValueOnce({ code: 400, message: '认证失败' })
    const wrapper = mountPage()
    await flushPromises()

    await button(wrapper, '测试连接')!.trigger('click')
    await flushPromises()

    expect(api.success).not.toHaveBeenCalled()
    expect(api.error).toHaveBeenCalledWith('认证失败')
    wrapper.unmount()
  })

  it('删除返回 409 时不提示成功', async () => {
    api.deleteDbInstance.mockResolvedValueOnce({ code: 409, message: '实例仍在使用' })
    const wrapper = mountPage()
    await flushPromises()

    await button(wrapper, '设置')!.trigger('click')
    await button(wrapper, '删除实例')!.trigger('click')
    await flushPromises()

    expect(api.success).not.toHaveBeenCalled()
    expect(api.error).toHaveBeenCalledWith('实例仍在使用')
    wrapper.unmount()
  })

  it('读取库列表失败时显示错误而不是“没有读到库”', async () => {
    api.listDatabases.mockResolvedValueOnce({ code: 500, message: 'SSH 连接失败' })
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.get('.db-name').trigger('click')
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('SSH 连接失败')
    expect(text).not.toContain('没有读到库')
    wrapper.unmount()
  })

  it('合法的零行查询仍然算成功', async () => {
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.get('.db-name').trigger('click')
    await flushPromises()
    await button(wrapper, '执行')!.trigger('click')
    await flushPromises()

    expect(api.runQuery).toHaveBeenCalled()
    expect(api.error).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('0 行')
    expect(wrapper.find('label[for="db-sql-input"]').exists()).toBe(true)
    expect(wrapper.find('#db-sql-input').exists()).toBe(true)
    wrapper.unmount()
  })

  it('名称超过 64 字时前端直接拦截，不发请求', async () => {
    const wrapper = mountPage()
    await flushPromises()

    await button(wrapper, '远程服务器')!.trigger('click')
    await button(wrapper, '添加远程服务器')!.trigger('click')
    await wrapper.get('input[placeholder="例如：生产订单库"]').setValue('名'.repeat(65))
    await wrapper.get('input[placeholder="建议使用只有查询权限的账号"]').setValue('reader')
    await wrapper.get('input[type="password"]').setValue('secret')
    await button(wrapper, '保存')!.trigger('click')
    await flushPromises()

    expect(api.createDbInstance).not.toHaveBeenCalled()
    expect(api.warning).toHaveBeenCalledWith('名称最多 64 个字符')
    wrapper.unmount()
  })

  it('快速切换库时旧表列表响应不能覆盖新库', async () => {
    let resolveSlow!: (value: unknown) => void
    const slow = new Promise((r) => { resolveSlow = r })
    api.listDatabases.mockResolvedValue({ code: 0, data: ['db1', 'db2'] })
    api.listTables.mockImplementation((_id: number, database: string) => {
      if (database === 'db1') return slow
      return Promise.resolve({ code: 0, data: ['from-db2'] })
    })

    const wrapper = mountPage()
    await flushPromises()
    await wrapper.get('.db-name').trigger('click')
    await flushPromises()

    await wrapper.get('select[aria-label="选择数据库"]').setValue('db2')
    await flushPromises()
    expect(wrapper.text()).toContain('from-db2')

    resolveSlow({ code: 0, data: ['from-db1'] })
    await flushPromises()
    expect(wrapper.text()).toContain('from-db2')
    expect(wrapper.text()).not.toContain('from-db1')
    wrapper.unmount()
  })

  it('查询返回 403 时显示错误且不显示结果', async () => {
    api.runQuery.mockResolvedValueOnce({ code: 403, message: '只能查询自己登记的实例' })
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.get('.db-name').trigger('click')
    await flushPromises()
    await button(wrapper, '执行')!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('只能查询自己登记的实例')
    expect(wrapper.find('.result-meta').exists()).toBe(false)
    wrapper.unmount()
  })
})

describe('数据库页面 · 切实例的过期响应', () => {
  async function selectInstance(wrapper: ReturnType<typeof mountPage>, id: number) {
    const select = wrapper.findAll('select').find((s) => s.attributes('aria-label') === '选择实例')!
    await select.setValue(`inst:${id}`)
    await flushPromises()
  }

  function deferred<T>() {
    let resolve!: (value: T) => void
    const promise = new Promise<T>((r) => { resolve = r })
    return { promise, resolve }
  }

  beforeEach(() => {
    api.listDbInstances.mockResolvedValue({ code: 0, data: [INSTANCE, INSTANCE_B] })
  })

  it('A→B→A 时，第一次 A 的慢响应不能覆盖第二次 A 的数据', async () => {
    const slowA = deferred<unknown>()
    let overviewCalls = 0
    api.getDbOverview.mockImplementation((id: number) => {
      if (id === INSTANCE.id) {
        overviewCalls += 1
        if (overviewCalls === 1) return slowA.promise
        return Promise.resolve({
          code: 0,
          data: { version: '8.0.30', databases: [{ name: 'fresh_a', tables: 1, users: [] }] },
        })
      }
      return Promise.resolve({
        code: 0,
        data: { version: '8.0.31', databases: [{ name: 'db_b', tables: 1, users: [] }] },
      })
    })

    const wrapper = mountPage()
    await flushPromises()

    await selectInstance(wrapper, INSTANCE_B.id)
    expect(wrapper.text()).toContain('db_b')

    await selectInstance(wrapper, INSTANCE.id)
    expect(wrapper.text()).toContain('fresh_a')

    slowA.resolve({
      code: 0,
      data: { version: 'stale', databases: [{ name: 'stale_a', tables: 1, users: [] }] },
    })
    await flushPromises()

    expect(wrapper.text()).toContain('fresh_a')
    expect(wrapper.text()).not.toContain('stale_a')
    wrapper.unmount()
  })

  it('旧实例的失败响应不能把新实例的用户抽屉写成错误', async () => {
    const slowFail = deferred<unknown>()
    api.listDbUsers.mockImplementation((id: number) => {
      if (id === INSTANCE.id) return slowFail.promise
      return Promise.resolve({ code: 0, data: [{ user: 'b_user', host: '%' }] })
    })

    const wrapper = mountPage()
    await flushPromises()

    await button(wrapper, '用户')!.trigger('click')
    await flushPromises()

    await selectInstance(wrapper, INSTANCE_B.id)
    expect(wrapper.text()).toContain('b_user')

    slowFail.resolve({ code: 500, message: 'A 实例账号读取失败' })
    await flushPromises()

    expect(wrapper.text()).not.toContain('A 实例账号读取失败')
    expect(wrapper.text()).toContain('b_user')
    wrapper.unmount()
  })

  it('删库确认框写明实例与库名，确认期间切换实例后仍删发起时的那个库', async () => {
    let resolvePrompt!: (v: unknown) => void
    api.prompt.mockReturnValue(new Promise((r) => { resolvePrompt = r }))

    const wrapper = mountPage()
    await flushPromises()

    await wrapper.findAll('button').find((b) => b.classes().includes('link-btn') && b.classes().includes('danger') && b.text() === '删除')!.trigger('click')
    await flushPromises()

    const message = String(api.prompt.mock.calls[0]![0])
    expect(message).toContain('订单库')
    expect(message).toContain('db-host:3306')
    expect(message).toContain('app')

    await selectInstance(wrapper, INSTANCE_B.id)
    resolvePrompt({ value: 'app' })
    await flushPromises()

    expect(api.dropDatabase).toHaveBeenCalledWith(INSTANCE.id, 'app')
    expect(api.dropDatabase).not.toHaveBeenCalledWith(INSTANCE_B.id, 'app')
    wrapper.unmount()
  })

  it('同一库的连续删除只打开一个确认框并提交一次，刷新期间保持按钮禁用', async () => {
    const prompt = deferred<unknown>()
    const refresh = deferred<unknown>()
    api.prompt.mockReturnValue(prompt.promise)
    const wrapper = mountPage()
    await flushPromises()

    const drop = wrapper.get('button.link-btn.danger')
    const click = () => drop.element.dispatchEvent(new MouseEvent('click'))
    click()
    click()
    await wrapper.vm.$nextTick()
    expect(api.prompt).toHaveBeenCalledTimes(1)
    expect(drop.attributes('disabled')).toBeDefined()
    api.getDbOverview.mockReturnValueOnce(refresh.promise)

    prompt.resolve({ value: 'app' })
    await flushPromises()
    expect(api.dropDatabase).toHaveBeenCalledExactlyOnceWith(INSTANCE.id, 'app')
    expect(drop.attributes('disabled')).toBeDefined()
    refresh.resolve({ code: 0, data: { databases: [{ name: 'app' }], users: [] } })
    await flushPromises()
    expect(drop.attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('切换实例会清掉上一台的账号列表', async () => {
    api.listDbUsers.mockResolvedValue({ code: 0, data: [{ user: 'only_a', host: '%' }] })
    const wrapper = mountPage()
    await flushPromises()

    await button(wrapper, '用户')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('only_a')

    api.listDbUsers.mockResolvedValue({ code: 0, data: [] })
    await selectInstance(wrapper, INSTANCE_B.id)
    await flushPromises()

    expect(wrapper.text()).not.toContain('only_a')
    wrapper.unmount()
  })

  it('库描述改动走真实接口，成功后回填并提示', async () => {
    api.updateDbDescription.mockResolvedValue({ code: 0, data: '订单主库' })
    const wrapper = mountPage()
    await flushPromises()

    const desc = wrapper.get('.db-desc')
    await desc.setValue('订单主库')
    await desc.trigger('change')
    await flushPromises()

    expect(api.updateDbDescription).toHaveBeenCalledWith(INSTANCE.id, 'app', '订单主库')
    expect(api.success).toHaveBeenCalledWith('描述已保存')
    wrapper.unmount()
  })

  it('描述保存被拒绝时显示后端原因，不提示成功', async () => {
    api.updateDbDescription.mockResolvedValue({ code: 400, message: '描述太长' })
    const wrapper = mountPage()
    await flushPromises()

    const desc = wrapper.get('.db-desc')
    await desc.setValue('很长的描述')
    await desc.trigger('change')
    await flushPromises()

    expect(api.error).toHaveBeenCalledWith('描述太长')
    expect(api.success).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})

describe('数据库目标隔离', () => {
  beforeEach(() => {
    api.listHosts.mockResolvedValue({code:0,data:[HOST,{...HOST,id:8,name:'B'}]})
    api.listDbInstances.mockResolvedValue({code:0,data:[]})
    api.detectDatabases.mockResolvedValue({code:0,data:{services:[
      {engine:'mysql',vendor:'mysql',name:'sample',source:'docker',port:3306,internalPort:3306,local:true,status:'running'}
    ],warnings:[]}})
    api.hostDbTables.mockResolvedValue({code:0,data:['orders']})
    api.hostDbQuery.mockResolvedValue({code:0,data:{columns:[],rows:[],rowCount:0,truncated:false}})
  })
  it('无效目标不探测默认主机，重新进入只探测显式目标', async () => {
    const {page,router} = await linkedPage('/databases?hostId=999')
    expect(api.detectDatabases).not.toHaveBeenCalled()
    await router.push('/databases?host=8')
    await flushPromises()
    expect(api.detectDatabases.mock.calls.map(c=>c[0])).toEqual([8])
    page.unmount()
  })
  it('未登记同名服务切主机后旧 SQL 不自动带入，返回原主机可恢复', async () => {
    const page = mountPage()
    await flushPromises()
    const open = async () => { await page.get('.db-name').trigger('click'); await flushPromises() }
    const change = async (id:string) => {
      await page.get('select[aria-label="按主机筛选"]').setValue(id)
      await flushPromises()
      expect(page.find('#db-sql-input').exists()).toBe(false)
    }
    await open()
    await page.get('#db-sql-input').setValue('SELECT 77')
    await change('8')
    expect(api.hostDbQuery).not.toHaveBeenCalled()
    await open()
    await button(page,'执行')!.trigger('click')
    await flushPromises()
    expect(api.hostDbQuery).toHaveBeenCalledExactlyOnceWith(8,expect.objectContaining({name:'sample'}),'halo','SELECT 1')
    await change('7')
    await open()
    expect((page.get('#db-sql-input').element as HTMLTextAreaElement).value).toBe('SELECT 77')
    page.unmount()
  })
  it('切主机时先卸载原本地配置面板', async () => {
    const page = mountPage()
    await flushPromises()
    await button(page,'设置')!.trigger('click')
    await flushPromises()
    const old = page.findComponent({name:'DbSettingPanel'}).vm
    expect(old).toBeTruthy()
    let finish!: (result:unknown) => void
    api.detectDatabases.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    await page.get('select[aria-label="按主机筛选"]').setValue('8')
    await flushPromises()
    expect(page.findComponent({name:'DbSettingPanel'}).exists()).toBe(false)
    finish({code:0,data:{services:[{engine:'mysql',name:'sample',source:'docker',port:3306,status:'running'}]}})
    await flushPromises()
    const next = page.findComponent({name:'DbSettingPanel'})
    if (next.exists()) expect(next.vm).not.toBe(old)
    page.unmount()
  })
})

it('全部主机只统计可见实例，同名数据库保留各自的主机信息', async () => {
  api.listHosts.mockResolvedValue({code:0,data:[HOST,{...HOST,id:8,name:'备用主机'}]})
  api.listDbInstances.mockResolvedValue({code:0,data:[
    INSTANCE,{...INSTANCE,id:88,hostId:8,hostName:''},{...INSTANCE,id:99,hostId:9},
  ]})
  const page = mountPage()
  try {
    await flushPromises()
    await page.get('select[aria-label="按主机筛选"]').setValue('')
    await flushPromises()
    const state = (page.vm as any).$.setupState
    expect(state.dbOptions.map((o:{hostName:string})=>o.hostName)).toEqual([HOST.name,'备用主机'])
    const options = page.findAll('select[aria-label="选择实例"] optgroup[label="远程"] option')
    expect(options.map(o => o.attributes('value'))).toEqual(['inst:11', 'inst:88'])
    expect(options.map(o => o.text())).toEqual([INSTANCE.name, INSTANCE.name])
    expect(state.engineTabs.find((t:{key:string})=>t.key==='mysql').count).toBe(2)
  } finally { page.unmount() }
})

it('已登记实例换到另一主机的同名实例后不执行原 SQL', async () => {
  api.listHosts.mockResolvedValue({code:0,data:[HOST,{...HOST,id:8,name:'备用主机'}]})
  api.listDbInstances.mockResolvedValue({code:0,data:[INSTANCE,{...INSTANCE,id:88,hostId:8}]})
  const page = mountPage()
  await flushPromises()
  await page.get('.db-name').trigger('click')
  await flushPromises()
  await page.get('#db-sql-input').setValue('SELECT 777')
  await page.get('select[aria-label="按主机筛选"]').setValue('8')
  await flushPromises()
  expect(api.runQuery).not.toHaveBeenCalled()
  await page.get('.db-name').trigger('click')
  await flushPromises()
  await button(page,'执行')!.trigger('click')
  await flushPromises()
  expect(api.runQuery).toHaveBeenCalledExactlyOnceWith(88,'app','SELECT 1')
  page.unmount()
})

import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { reactive, ref } from 'vue'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { ElButton, ElDialog, ElForm, ElFormItem, ElInput, ElInputNumber, ElTag, ElAlert, ElIcon, ElRadioGroup, ElRadioButton, ElCheckbox } from 'element-plus'
import HostListViewEnterprise from '@/views/host/HostListViewEnterprise.vue'
const state = vi.hoisted(() => ({ reload: vi.fn(), create: vi.fn(), update: vi.fn(), remove: vi.fn(), me: vi.fn(), test: vi.fn(), confirm: vi.fn(), success: vi.fn(), warning: vi.fn(), error: vi.fn(), push: vi.fn(), check: vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: state.push }) }))
vi.mock('@/api/user', () => ({ getMe: state.me }))
vi.mock('@/api/host', () => ({ testHost: state.test }))
vi.mock('@/stores/host', () => ({ useHostStore: () => store }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: state, ElMessageBox: state }))
vi.mock('@/composables/useDraftGuard', () => ({ useDraftGuard: () => ({ dirty, markSaved: vi.fn() }) }))
vi.mock('@/composables/useResourceLock', () => ({ useResourceLocks: () => ({ loading: locksLoading, getLockInfo: (id: number) => id === 1 ? { username: '小艾', action: '部署中' } : null, checkLocks: state.check }) }))
const host = (id: number, createdBy: string) => ({ id, createdBy, name: `host-${id}`, host: '10.0.0.1', port: 22, username: 'root', status: id === 1 ? 1 : 0, note: '', specCpu: null, specMemMb: null, specDiskGb: null })
const store = reactive({ hosts: [host(1, 'alice'), host(2, 'bob')], loading: false, ...state })
const dirty = ref(false), locksLoading = ref(false)
let page: VueWrapper | undefined
beforeEach(() => {
  vi.resetAllMocks(); dirty.value = false; locksLoading.value = false
  store.hosts = [host(1, 'alice'), host(2, 'bob')]; store.loading = false
  state.me.mockResolvedValue({ code: 0, data: { username: 'alice', admin: false } })
  state.reload.mockResolvedValue(undefined)
  for (const action of [state.create, state.update, state.remove]) action.mockResolvedValue({ code: 0 })
  state.confirm.mockResolvedValue('confirm')
  state.test.mockResolvedValue({ code: 0, data: { connected: true, durationMs: 12 } })
})
afterEach(() => { page?.unmount(); page = undefined })
async function view() {
  page = mount(HostListViewEnterprise, { global: {
    components: { ElButton, ElDialog, ElForm, ElFormItem, ElInput, ElInputNumber, ElTag, ElAlert, ElIcon, ElRadioGroup, ElRadioButton, ElCheckbox },
    stubs: { Plus: true, Teleport: true, Transition: false }, directives: { loading: () => {} },
  } }); await flushPromises(); return page
}
async function click(label: string, index = 0) {
  await page!.findAll('button').filter(b => b.text() === label)[index]!.trigger('click'); await flushPromises()
}
it('加载主机、在线状态与占用状态，列表变化重新查询资源锁', async () => {
  const w = await view()
  expect(state.reload).toHaveBeenCalledOnce()
  expect(w.text()).toContain('host-1'); expect(w.text()).toContain('在线'); expect(w.text()).toContain('离线')
  expect(w.text()).toContain('小艾 部署中'); expect(w.text()).toContain('空闲可用')
  state.check.mockClear(); store.hosts = [host(3, 'alice')]; await flushPromises()
  expect(state.check).toHaveBeenCalledOnce()
})
it('空列表显示空状态', async () => {
  store.hosts = []; const w = await view(); expect(w.find('.el-table__empty-block').exists()).toBe(true)
  expect(w.findAll('button').some(b => b.text() === '编辑')).toBe(false)
})
it('加载异常显示错误反馈', async () => {
  state.reload.mockRejectedValueOnce(new Error('主机加载失败')); await view()
  expect(state.error).toHaveBeenCalledWith('主机加载失败')
})
it.each([false, true])('管理员=%s：仅创建者或管理员可编辑删除', async admin => {
  state.me.mockResolvedValue({ code: 0, data: { username: 'alice', admin } }); const w = await view()
  for (const label of ['编辑', '删除']) expect(w.findAll('button').filter(b => b.text() === label)).toHaveLength(admin ? 2 : 1)
  expect(w.findAll('button').filter(b => b.text() === '测试连接')).toHaveLength(2)
})
it('资源锁查询中显示加载反馈', async () => {
  locksLoading.value = true; const w = await view()
  expect(w.text()).toContain('正在加载资源占用状态'); expect(w.text()).toContain('查询中…')
})
it('详情跳转与连接成功后刷新', async () => {
  await view(); await click('详情'); expect(state.push).toHaveBeenCalledExactlyOnceWith('/hosts/1')
  await click('测试连接'); expect(state.test).toHaveBeenCalledExactlyOnceWith(1)
  expect(state.success).toHaveBeenCalledWith('连接成功（12ms）'); expect(state.reload).toHaveBeenCalledTimes(2)
})
it.each(['disconnected', 'business', 'network'])('连接失败 %s 有反馈且不刷新', async kind => {
  if (kind === 'network') state.test.mockRejectedValueOnce(new Error('测试中断'))
  else state.test.mockResolvedValueOnce(kind === 'business' ? { code: 1, message: '无权测试' } : { code: 0, data: { connected: false } })
  await view(); await click('测试连接')
  if (kind === 'disconnected') expect(state.warning).toHaveBeenCalledWith('连接失败，详情见下方')
  else expect(state.error).toHaveBeenCalledWith(kind === 'network' ? '测试中断' : '无权测试')
  expect(state.reload).toHaveBeenCalledOnce()
})
it('删除先确认，取消不提交，确认才删除', async () => {
  state.confirm.mockRejectedValueOnce('cancel'); await view(); await click('删除')
  expect(state.remove).not.toHaveBeenCalled()
  await click('删除'); expect(state.remove).toHaveBeenCalledExactlyOnceWith(1)
  expect(state.confirm).toHaveBeenCalledWith(expect.stringContaining('host-1'), '删除主机', expect.objectContaining({ type: 'warning' }))
  expect(state.success).toHaveBeenCalledWith('已删除')
})
it('删除业务失败显示错误', async () => {
  state.remove.mockResolvedValue({ code: 1, message: '禁止删除' }); await view(); await click('删除')
  expect(state.error).toHaveBeenCalledWith('禁止删除')
})
it('新建私钥主机要求填写密钥，控件切换后只提交当前认证秘密', async () => {
  const w = await view(); await click('添加主机')
  for (const [placeholder, value] of [['请输入主机名称', 'key-host'], ['如 192.168.1.10 或 example.com', 'example.com'], ['SSH 登录用户名', 'ops']]) {
    await w.get(`input[placeholder="${placeholder}"]`).setValue(value)
  }
  const vm = w.vm as any
  expect(vm.form.authType).toBe('PASSWORD')
  await w.get('input[placeholder="SSH 登录密码"]').setValue('discarded-password')
  await w.get('input[type="radio"][value="PRIVATE_KEY"]').setValue()
  expect(vm.form.password).toBe('')
  await click('保存')
  expect(state.create).not.toHaveBeenCalled()
  await w.get('textarea[placeholder="粘贴 SSH 私钥"]').setValue('enterprise-key-fixture')
  await w.get('input[placeholder="未加密可留空"]').setValue('enterprise-phrase-fixture')
  await click('保存')
  expect(state.create).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ authType: 'PRIVATE_KEY', privateKey: 'enterprise-key-fixture', passphrase: 'enterprise-phrase-fixture' }))
  expect(state.create.mock.calls[0]![0]).not.toHaveProperty('password')
  expect(vm.form.privateKey).toBe(''); expect(vm.form.passphrase).toBe('')
})
it('编辑私钥主机留空保留秘密，可显式清除已存口令', async () => {
  Object.assign(store.hosts[0]!, { authType: 'PRIVATE_KEY', hasPrivateKey: true, hasPassphrase: true })
  const w = await view(); await click('编辑')
  const vm = w.vm as any
  expect(vm.form.authType).toBe('PRIVATE_KEY')
  await click('保存')
  const retained = state.update.mock.calls[0]![1]
  for (const field of ['password', 'privateKey', 'passphrase', 'clearPassphrase']) expect(retained).not.toHaveProperty(field)
  await click('编辑')
  vm.form.passphrase = 'discarded-phrase'
  await w.get('input[type="checkbox"]').setValue(true)
  expect(vm.form.passphrase).toBe('')
  await click('保存')
  expect(state.update.mock.calls[1]![1]).toMatchObject({ authType: 'PRIVATE_KEY', clearPassphrase: true })
  expect(state.update.mock.calls[1]![1]).not.toHaveProperty('passphrase')
})
it('切换到密码认证需要新密码，取消及卸载清除全部认证秘密', async () => {
  Object.assign(store.hosts[0]!, { authType: 'PRIVATE_KEY', hasPrivateKey: true })
  const w = await view(); await click('编辑')
  const vm = w.vm as any
  await w.get('input[type="radio"][value="PASSWORD"]').setValue()
  await click('保存')
  expect(state.update).not.toHaveBeenCalled()
  await w.get('input[placeholder="SSH 登录密码"]').setValue('new-password')
  await click('保存')
  expect(state.update.mock.calls[0]![1]).toMatchObject({ authType: 'PASSWORD', password: 'new-password' })
  expect(state.update.mock.calls[0]![1]).not.toHaveProperty('privateKey')
  await click('编辑')
  vm.form.privateKey = 'temporary-key'; vm.form.passphrase = 'temporary-phrase'
  dirty.value = true
  await click('取消')
  expect(vm.form.privateKey).toBe(''); expect(vm.form.passphrase).toBe('')
  vm.form.privateKey = 'unmount-key'; vm.form.passphrase = 'unmount-phrase'
  w.unmount(); page = undefined
  expect(vm.form.privateKey).toBe(''); expect(vm.form.passphrase).toBe('')
})
it('打开添加表单，填写后创建主机', async () => {
  const w = await view(); await click('添加主机')
  expect(w.findComponent(ElForm).props('rules')).toEqual(expect.objectContaining({ name: expect.arrayContaining([expect.objectContaining({ required: true })]) }))
  for (const [placeholder, value] of [['请输入主机名称', 'new-host'], ['如 192.168.1.10 或 example.com', 'example.com'], ['SSH 登录用户名', 'ops']]) {
    await w.get(`input[placeholder="${placeholder}"]`).setValue(value)
  }
  await w.get('input[placeholder="SSH 登录密码"]').setValue('new-host-password')
  await click('保存')
  expect(state.create).toHaveBeenCalledExactlyOnceWith(expect.objectContaining({ name: 'new-host', host: 'example.com', username: 'ops', port: 22 }))
  expect(state.create.mock.calls[0]![0]).not.toHaveProperty('expireAt')
  expect(state.success).toHaveBeenCalledWith('已添加主机')
})
it('编辑预填信息，空密码不覆盖原密码，保存调用 update', async () => {
  const w = await view(); await click('编辑')
  expect(w.get<HTMLInputElement>('input[placeholder="请输入主机名称"]').element.value).toBe('host-1')
  expect(w.find('input[placeholder="留空表示不修改密码"]').exists()).toBe(true); await click('保存')
  expect(state.update).toHaveBeenCalledExactlyOnceWith(1, expect.objectContaining({ name: 'host-1' }))
  expect(state.update.mock.calls[0]![1]).not.toHaveProperty('password')
})
it('未保存的编辑关闭前确认，取消确认保留编辑', async () => {
  const w = await view(); await click('编辑'); dirty.value = true
  state.confirm.mockRejectedValueOnce('cancel'); await click('取消')
  expect(w.get('.el-dialog').isVisible()).toBe(true)
  const done = vi.fn()
  await w.findComponent(ElDialog).props('beforeClose')!(done)
  expect(done).toHaveBeenCalledOnce(); expect(state.confirm).toHaveBeenCalledTimes(2)
  expect(state.update).not.toHaveBeenCalled()
})



it.each([false, true])('实际点击取消按钮安全关闭对话框（有修改=%s），清空密码', async changed => {
  const w = await view()
  await click('添加主机')
  await w.get('input[placeholder="SSH 登录密码"]').setValue('temporary-secret')
  dirty.value = changed
  const errors = vi.fn()
  w.vm.$.appContext.config.errorHandler = errors
  await click('取消')
  expect(w.findComponent(ElDialog).props('modelValue')).toBe(false)
  expect((w.vm as any).$.setupState.form.password).toBe('')
  expect(errors).not.toHaveBeenCalled()
  expect(state.confirm).toHaveBeenCalledTimes(changed ? 1 : 0)
  expect(state.create).not.toHaveBeenCalled()
})
it('120 台主机每页仅挂载 30 行，四页完整覆盖，列表缩短后回到有效页', async () => {
  store.hosts = Array.from({ length: 120 }, (_, i) => host(i + 1, 'alice'))
  const w = await view()
  const seen: string[] = []
  for (let index = 0; index < 4; index++) {
    const rows = w.findAll('.el-table__body-wrapper .el-table__row')
    expect(rows).toHaveLength(30)
    seen.push(...rows.map(row => row.find('td').text()))
    if (index < 3) await click('下一页')
  }
  expect(seen).toEqual(store.hosts.map(h => h.name))
  expect(w.get('[aria-label="主机分页"]').text()).toContain('第 4 / 4 页')
  store.hosts = store.hosts.slice(0, 61); await flushPromises()
  expect(w.get('[aria-label="主机分页"]').text()).toContain('第 3 / 3 页')
  expect(w.findAll('.el-table__body-wrapper .el-table__row')).toHaveLength(1)
  store.hosts = store.hosts.slice(0, 60); await flushPromises()
  expect(w.find('[aria-label="主机分页"]').exists()).toBe(false)
  expect(w.findAll('.el-table__body-wrapper .el-table__row')).toHaveLength(60)
})

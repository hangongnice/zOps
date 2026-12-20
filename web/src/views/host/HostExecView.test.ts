import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'

const mocks = vi.hoisted(() => ({
  getSetting: vi.fn(),
  listHosts: vi.fn(),
  listHostFiles: vi.fn(),
  previewHostFile: vi.fn(),
  listFileRemarks: vi.fn(),
  saveFileRemark: vi.fn(),
  listFileFavorites: vi.fn(),
  addFileFavorite: vi.fn(),
  removeFileFavorite: vi.fn(),
  compressHostFiles: vi.fn(),
  extractHostArchive: vi.fn(),
  moveHostPath: vi.fn(),
  deleteHostPath: vi.fn(),
  getHostDirSize: vi.fn(),
  prepareHostDownload: vi.fn(),
  hostDownloadStatus: vi.fn(),
  hostDownloadUrl: vi.fn(),
  pickSaveFile: vi.fn(),
  multiDownload: vi.fn(),
  prompt: vi.fn(),
  confirm: vi.fn(),
  messageError: vi.fn(),
  messageWarning: vi.fn(),
}))

vi.mock('vue-router', () => ({ useRoute: () => ({query:{}}) }))
vi.mock('@/api/setting', () => ({ getSetting: mocks.getSetting }))
vi.mock('@/api/host', () => ({ listHosts: mocks.listHosts }))
vi.mock('@/api/fileTransfer', () => ({
  compressHostFiles: mocks.compressHostFiles,
  extractHostArchive: mocks.extractHostArchive,
  moveHostPath: mocks.moveHostPath,
  deleteHostPath: mocks.deleteHostPath,
  getHostDirSize: mocks.getHostDirSize,
  prepareHostDownload: mocks.prepareHostDownload,
  hostDownloadStatus: mocks.hostDownloadStatus,
  hostDownloadUrl: mocks.hostDownloadUrl,
  listHostFiles: mocks.listHostFiles,
  previewHostFile: mocks.previewHostFile,
  listFileRemarks: mocks.listFileRemarks,
  saveFileRemark: mocks.saveFileRemark,
  listFileFavorites: mocks.listFileFavorites,
  addFileFavorite: mocks.addFileFavorite,
  removeFileFavorite: mocks.removeFileFavorite,
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { success: vi.fn(), error: mocks.messageError, warning: mocks.messageWarning, info: vi.fn(), closeAll: vi.fn() },
  ElMessageBox: { prompt: mocks.prompt, confirm: mocks.confirm },
}))

vi.mock('@/utils/multiDownload', () => ({
  pickSaveFile: mocks.pickSaveFile,
  multiDownload: mocks.multiDownload,
}))

import HostExecView from '@/views/host/HostExecView.vue'

/** 让 el-table 把每一行交给列插槽，测试里才能看到单元格内容。 */
const ElTable = defineComponent({
  props: { data: { type: Array, default: () => [] } },
  setup(props, { slots }) {
    provide('tableRows', () => props.data as unknown[])
    return () => h('div', slots.default?.())
  },
})

const ElTableColumn = defineComponent({
  props: { prop: { type: String, default: '' } },
  setup(props, { slots }) {
    const rows = inject<() => unknown[]>('tableRows', () => [])
    return () =>
      h(
        'div',
        [slots.header?.(), ...rows().map((row, index) =>
          h(
            'div',
            { class: 'stub-cell' },
            slots.default
              ? slots.default({ row, $index: index })
              : String((row as Record<string, unknown>)[props.prop] ?? ''),
          ),
        )],
      )
  },
})

/** 弹层在单测里用轻量替身：默认插槽与 footer 都要真的渲染。 */
const ElDialogStub = defineComponent({
  setup(_, { slots }) {
    return () => h('div', { class: 'stub-dialog' }, [slots.default?.(), slots.footer?.()])
  },
})

const ElInputStub = defineComponent({
  props: { modelValue: { type: String, default: '' } },
  emits: ['update:modelValue'],
  setup(props, { emit }) {
    return () =>
      h('textarea', {
        class: 'stub-input',
        value: props.modelValue,
        onInput: (e: Event) =>
          emit('update:modelValue', (e.target as HTMLTextAreaElement).value),
      })
  },
})

const ElDropdownStub = defineComponent({
  emits: ['command'],
  setup(_, { emit, slots }) {
    provide('dropdownCommand', (command: unknown) => emit('command', command))
    return () => h('div', { class: 'stub-dropdown' }, [slots.default?.(), slots.dropdown?.()])
  },
})
const ElDropdownItemStub = defineComponent({
  props: { command: { default: undefined }, disabled: Boolean },
  setup(props, { slots }) {
    const command = inject<(value: unknown) => void>('dropdownCommand', () => {})
    return () => h('button', { class: 'stub-menu-item', disabled: props.disabled,
      onClick: () => command(props.command) }, slots.default?.())
  },
})
const ElSelectStub = defineComponent({
  props: ['modelValue'], emits: ['update:modelValue'],
  setup(props, { emit, slots }) {
    return () => h('select', { value: props.modelValue, onChange: (event: Event) => {
      const value = (event.target as HTMLSelectElement).value
      emit('update:modelValue', /^\d+$/.test(value) ? Number(value) : value)
    } }, slots.default?.())
  },
})
const ElOptionStub = defineComponent({
  props: ['value', 'label'],
  setup(props) { return () => h('option', { value: props.value }, props.label) },
})

const stubs = {
  RouterLink: { template: '<a><slot /></a>' },
  'el-select': ElSelectStub,
  'el-option': ElOptionStub,
  'el-dropdown': ElDropdownStub,
  'el-dropdown-menu': { template: '<div><slot /></div>' },
  'el-dropdown-item': ElDropdownItemStub,
  ElTable,
  ElTableColumn,
  'el-dialog': ElDialogStub,
  'el-input': ElInputStub,
  'el-progress': true,
}

const create = () =>
  mount(HostExecView, { global: { stubs, directives: { loading: {} } } })

function entry(name: string, dir: boolean) {
  return { name, dir, size: dir ? 0 : 10, perms: 'rw-r--r--', mtime: 1_700_000_000 }
}

function setupEnabled() {
  mocks.getSetting.mockResolvedValue({ code: 0, data: { fortressSftp: true } })
  mocks.listHosts.mockResolvedValue({
    code: 0,
    data: [{ id: 1, name: '测试机', host: '10.0.0.1', port: 22 }],
  })
  mocks.listHostFiles.mockResolvedValue({
    code: 0,
    data: [entry('app.log', false), entry('proc', true)],
  })
  mocks.listFileRemarks.mockResolvedValue({ code: 0, data: { '/app.log': '日志' } })
  mocks.listFileFavorites.mockResolvedValue({ code: 0, data: [] })
}

beforeEach(() => {
  vi.resetAllMocks()
})

describe('file management capability states', () => {
  it('shows loading until configuration is available instead of claiming it is disabled', async () => {
    let resolve!: (value: unknown) => void
    mocks.getSetting.mockImplementationOnce(() => new Promise(r => { resolve = r }))
    const wrapper = create()
    expect(wrapper.text()).toContain('正在加载文件管理')
    expect(wrapper.text()).not.toContain('文件管理未开启')
    resolve({ code: 0, data: { fortressSftp: false } }); await flushPromises()
    expect(wrapper.text()).toContain('文件管理未开启')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    wrapper.unmount()
  })
  it('keeps errors distinct and allows a successful retry', async () => {
    mocks.getSetting.mockResolvedValueOnce({ code: 500, message: '配置服务暂不可用' })
    mocks.getSetting.mockResolvedValueOnce({ code: 0, data: { fortressSftp: false } })
    const wrapper = create(); await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('配置服务暂不可用')
    expect(wrapper.text()).not.toContain('文件管理未开启')
    await wrapper.get('[role="alert"] button').trigger('click'); await flushPromises()
    expect(wrapper.text()).toContain('文件管理未开启')
    wrapper.unmount()
  })
})

describe('file remarks', () => {
  it('loads remarks with the directory and saves an emptied remark as a delete', async () => {
    setupEnabled()
    mocks.saveFileRemark.mockResolvedValue({ code: 0, data: { path: '/app.log', remark: '' } })
    const wrapper = create(); await flushPromises()

    expect(mocks.listFileRemarks).toHaveBeenCalledWith(1)
    expect(wrapper.text()).toContain('日志')

    const cell = wrapper.findAll('.fm-remark').find(b => b.text() === '日志')!
    await cell.trigger('click'); await flushPromises()
    const input = wrapper.get('.fm-remark-input')
    expect((input.element as HTMLTextAreaElement).value).toBe('日志')

    await input.setValue('   ')
    const save = wrapper.findAll('.stub-dialog button').find(b => b.text() === '保存')!
    await save.trigger('click'); await flushPromises()
    expect(mocks.saveFileRemark).toHaveBeenCalledWith(1, '/app.log', '')
    expect(wrapper.get('.fm-table').findAll('button').filter(b => b.text() === '添加备注')).toHaveLength(1)
    wrapper.unmount()
  })

  it('does not offer remark editing for /proc, /sys, /dev or /run', async () => {
    setupEnabled()
    const wrapper = create(); await flushPromises()

    const editable = wrapper.findAll('.fm-remark').map(b => b.text())
    expect(editable).toEqual(['日志'])
    expect(wrapper.get('.fm-table tbody tr').findAll('button').some(b => b.text().includes('备注'))).toBe(false)
    wrapper.unmount()
  })
})

describe('favorites', () => {
  it('toggles the current directory with the star button', async () => {
    setupEnabled()
    mocks.listFileFavorites
      .mockResolvedValueOnce({ code: 0, data: [] })
      .mockResolvedValueOnce({
        code: 0,
        data: [{ id: 3, path: '/', name: '/', createdAt: '2026-11-13T09:00:00' }],
      })
    mocks.addFileFavorite.mockResolvedValue({ code: 0, data: { id: 3, path: '/', name: '/' } })
    mocks.removeFileFavorite.mockResolvedValue({ code: 0, data: { id: 3, deleted: true } })
    const wrapper = create(); await flushPromises()

    const star = wrapper.get('.fm-star')
    await star.trigger('click'); await flushPromises()
    expect(mocks.addFileFavorite).toHaveBeenCalledWith(1, '/')
    expect(star.classes()).toContain('is-on')

    await star.trigger('click'); await flushPromises()
    expect(mocks.removeFileFavorite).toHaveBeenCalledWith(3)
    expect(star.classes()).not.toContain('is-on')
    wrapper.unmount()
  })

  it('收藏夹弹窗可以打开或移除收藏', async () => {
    setupEnabled()
    mocks.listFileFavorites.mockResolvedValue({
      code: 0,
      data: [{ id: 9, path: '/var/log', name: 'log', createdAt: '2026-11-13T09:00:00' }],
    })
    mocks.removeFileFavorite.mockResolvedValue({ code: 0, data: { id: 9, deleted: true } })
    const wrapper = create(); await flushPromises()

    const drawerBtn = wrapper.get('button[aria-label="管理收藏夹"]')
    await drawerBtn.trigger('click'); await flushPromises()
    expect(mocks.listFileFavorites).toHaveBeenCalledTimes(2)

    const drawer = wrapper.findAll('.stub-dialog').find(d => d.findAll('button').some(b => b.text() === '移除'))!
    expect(drawer.text()).toContain('/var/log')

    const open = drawer.findAll('button').find(b => b.text() === '打开')!
    await open.trigger('click'); await flushPromises()
    expect(mocks.listHostFiles).toHaveBeenLastCalledWith(1, '/var/log')

    const remove = drawer.findAll('button').find(b => b.text() === '移除')!
    await remove.trigger('click'); await flushPromises()
    expect(mocks.removeFileFavorite).toHaveBeenCalledWith(9)
    wrapper.unmount()
  })
})


function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason: unknown) => void
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}

describe('file navigation and local pagination', () => {
  it('只全选当前可见的文件与目录，切换隐藏文件后清空选择', async () => {
    setupEnabled()
    mocks.listHostFiles.mockResolvedValue({ code: 0, data: [entry('.config', true), entry('.env', false), entry('public.txt', false)] })
    const wrapper = create()
    await flushPromises()
    const names = () => wrapper.findAll('.fm-name').map(el => el.text())
    expect(names()).toEqual(['public.txt'])
    await wrapper.get('[aria-label="全选当前页"]').setValue(true)
    expect(wrapper.get('[title="清除选择"]').text()).toContain('已选 1 项')
    await wrapper.get('[aria-label="显示隐藏文件"]').trigger('click')
    expect(names()).toEqual(['.config', '.env', 'public.txt'])
    expect(wrapper.find('[title="清除选择"]').exists()).toBe(false)
    await wrapper.get('[aria-label="全选当前页"]').setValue(true)
    expect(wrapper.get('[title="清除选择"]').text()).toContain('已选 3 项')
    await wrapper.get('[aria-label="不显示隐藏文件"]').trigger('click')
    expect(names()).toEqual(['public.txt'])
    expect(wrapper.find('[title="清除选择"]').exists()).toBe(false)
    wrapper.unmount()
  })
  it('sorts the entire directory by known size, filters by remark and ignores an old preview', async () => {
    setupEnabled()
    mocks.listHostFiles.mockResolvedValue({ code: 0, data: [entry('proc', true), entry('app.log', false), { ...entry('big.log', false), size: 4000 }] })
    const old = deferred<unknown>()
    mocks.previewHostFile.mockReturnValueOnce(old.promise).mockResolvedValueOnce({ code: 0, data: { text: '新预览', binary: false } })
    const wrapper = create(); await flushPromises()
    await wrapper.get('th.fm-size button').trigger('click')
    expect(wrapper.get('th.fm-size').attributes('aria-sort')).toBe('descending')
    expect(wrapper.findAll('.fm-name').map(el => el.text())).toEqual(['big.log', 'app.log', 'proc'])
    const names = wrapper.findAll('.fm-name')
    await names[0].trigger('click')
    await names[1].trigger('click'); await flushPromises()
    old.resolve({ code: 0, data: { text: '过期内容', binary: false } }); await flushPromises()
    expect(wrapper.get('.fm-preview').text()).toBe('新预览')
    await wrapper.get('input[type=search]').setValue('日志')
    expect(wrapper.findAll('.fm-name').map(el => el.text())).toEqual(['app.log'])
    expect(mocks.listHostFiles).toHaveBeenCalledOnce()
    wrapper.unmount()
  })
  it('paginates without rereading the host and returns to page one when searching', async () => {
    setupEnabled()
    mocks.listHostFiles.mockResolvedValue({ code: 0, data: Array.from({ length: 123 }, (_, i) => entry(`file-${String(i).padStart(3, '0')}.txt`, false)) })
    const wrapper = create(); await flushPromises()
    expect(wrapper.findAll('.fm-name')).toHaveLength(100)
    await wrapper.get('button[aria-label="下一页"]').trigger('click'); await flushPromises()
    expect(wrapper.findAll('.fm-name')).toHaveLength(23)
    expect(wrapper.findAll('.fm-name')[0].text()).toBe('file-100.txt')
    const search = wrapper.get('input[type="search"]')
    await search.setValue('file-001')
    await search.trigger('keydown', { key: 'Enter' }); await flushPromises()
    expect(wrapper.findAll('.fm-name').map(n => n.text())).toEqual(['file-001.txt'])
    expect(mocks.listHostFiles).toHaveBeenCalledTimes(1)
    expect(wrapper.get('[aria-current="page"]').text()).toBe('1')
    wrapper.unmount()
  })

  it('keeps a separate navigation history for each directory tab', async () => {
    setupEnabled()
    mocks.listHostFiles.mockImplementation(async (_host, path) => ({ code: 0,
      data: path === '/' ? [entry('var', true)] : path === '/var' ? [entry('log', true)] : [entry('service.log', false)] }))
    const wrapper = create(); await flushPromises()
    await wrapper.get('.fm-name').trigger('click'); await flushPromises()
    expect(mocks.listHostFiles).toHaveBeenLastCalledWith(1, '/var')
    await wrapper.get('[aria-label="新建目录标签"]').trigger('click'); await flushPromises()
    await wrapper.get('.fm-name').trigger('click'); await flushPromises()
    expect(mocks.listHostFiles).toHaveBeenLastCalledWith(1, '/var/log')
    await wrapper.findAll('.fm-tab > button[aria-pressed]')[0].trigger('click'); await flushPromises()
    expect(mocks.listHostFiles).toHaveBeenLastCalledWith(1, '/var')
    await wrapper.get('[aria-label="后退"]').trigger('click'); await flushPromises()
    expect(mocks.listHostFiles).toHaveBeenLastCalledWith(1, '/')
    await wrapper.findAll('.fm-tab > button[aria-pressed]')[1].trigger('click'); await flushPromises()
    expect(mocks.listHostFiles).toHaveBeenLastCalledWith(1, '/var/log')
    await wrapper.get('[aria-label="后退"]').trigger('click'); await flushPromises()
    expect(mocks.listHostFiles).toHaveBeenLastCalledWith(1, '/var')
    await wrapper.findAll('.fm-tab-close')[0].trigger('click'); await flushPromises()
    expect(wrapper.findAll('.fm-tab > button[aria-pressed]')).toHaveLength(1)
    expect(wrapper.find('.fm-tab-close').exists()).toBe(false)
    wrapper.unmount()
  })

  it.each(['success', 'error'])('ignores an old directory %s after a newer navigation completes', async outcome => {
    setupEnabled()
    const wrapper = create(); await flushPromises()
    const old = deferred<unknown>()
    mocks.listHostFiles.mockImplementationOnce(() => old.promise)
    await wrapper.findAll('.fm-name').find(n => n.text() === 'proc')!.trigger('click')
    await wrapper.get('[aria-label="根目录"]').trigger('click'); await flushPromises()
    if (outcome === 'success') old.resolve({ code: 0, data: [entry('wrong-directory', false)] })
    else old.reject(new Error('旧目录失败'))
    await flushPromises()
    expect(wrapper.findAll('.fm-name').map(n => n.text())).toEqual(['proc', 'app.log'])
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    expect(mocks.listHostFiles).toHaveBeenLastCalledWith(1, '/')
    wrapper.unmount()
  })

  it('ignores a previous host response after changing the selected host', async () => {
    setupEnabled()
    mocks.listHosts.mockResolvedValue({ code: 0, data: [
      { id: 1, name: '测试机', host: '10.0.0.1', port: 22 },
      { id: 2, name: '另一台', host: '10.0.0.2', port: 22 },
    ] })
    const wrapper = create(); await flushPromises()
    const old = deferred<unknown>()
    mocks.listHostFiles.mockImplementationOnce(() => old.promise)
    await wrapper.findAll('.fm-name').find(n => n.text() === 'proc')!.trigger('click')
    mocks.listHostFiles.mockResolvedValue({ code: 0, data: [entry('host-two.log', false)] })
    await wrapper.get('select[aria-label="选择主机"]').setValue('2'); await flushPromises()
    old.resolve({ code: 0, data: [entry('host-one.log', false)] }); await flushPromises()
    expect(wrapper.findAll('.fm-name').map(n => n.text())).toEqual(['host-two.log'])
    expect(mocks.listHostFiles).toHaveBeenLastCalledWith(2, '/')
    wrapper.unmount()
  })
})

describe('file selection and operation targets', () => {
  it('selects only the current page and compresses those paths after changing directories', async () => {
    setupEnabled()
    const rows = [entry('proc', true), ...Array.from({ length: 12 }, (_, i) => entry(`file-${String(i).padStart(2, '0')}.txt`, false))]
    mocks.listHostFiles.mockResolvedValue({ code: 0, data: rows })
    mocks.compressHostFiles.mockResolvedValue({ code: 0, data: { path: '/archive.tar.gz' } })
    const wrapper = create(); await flushPromises()
    await wrapper.get('.p-pager-size').setValue('10'); await flushPromises()
    await wrapper.get('[aria-label="全选当前页"]').setValue(true)
    await wrapper.findAll('.fm-acts-right button').find(b => b.text() === '压缩')!.trigger('click')
    await wrapper.findAll('.fm-name').find(n => n.text() === 'proc')!.trigger('click'); await flushPromises()
    await wrapper.findAll('.stub-dialog button').find(b => b.text() === '开始压缩')!.trigger('click'); await flushPromises()
    expect(mocks.compressHostFiles).toHaveBeenCalledWith(1, 'tar.gz', '/archive.tar.gz', ['/proc', ...Array.from({ length: 9 }, (_, i) => `/file-${String(i).padStart(2, '0')}.txt`)])
    wrapper.unmount()
  })

  it('stages a move across directory tabs and writes only after the destination is confirmed', async () => {
    setupEnabled()
    mocks.moveHostPath.mockResolvedValue({ code: 0, data: { path: '/logs/app.log' } })
    mocks.listHostFiles.mockResolvedValue({ code: 0, data: [entry('logs', true), entry('app.log', false)] })
    const wrapper = create(); await flushPromises()
    await wrapper.get('[aria-label="选择 app.log"]').setValue(true)
    await wrapper.findAll('.fm-acts-right button').find(b => b.text() === '移动')!.trigger('click')
    const paste = () => wrapper.findAll('.fm-tray button').find(b => b.text() === '移动到此处')!
    expect(paste().attributes('disabled')).toBeDefined()
    await wrapper.get('[aria-label="新建目录标签"]').trigger('click'); await flushPromises()
    await wrapper.findAll('.fm-name').find(n => n.text() === 'logs')!.trigger('click'); await flushPromises()
    expect(mocks.moveHostPath).not.toHaveBeenCalled()
    await paste().trigger('click'); await flushPromises()
    expect(mocks.moveHostPath).toHaveBeenCalledWith(1, '/app.log', '/logs/app.log', { copy: false })
    expect(wrapper.find('.fm-tray').exists()).toBe(false)
    wrapper.unmount()
  })
  
  it('retains only failed copies for retry and drops a pending transfer when switching hosts', async () => {
    setupEnabled()
    mocks.listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: 'A' }, { id: 2, name: 'B' }] })
    mocks.listHostFiles.mockResolvedValue({ code: 0, data: [entry('backup', true), entry('a', false), entry('b', false)] })
    mocks.moveHostPath.mockResolvedValueOnce({ code: 0 }).mockResolvedValueOnce({ code: 409, message: '同名文件已存在' })
    const wrapper = create(); await flushPromises()
    await wrapper.get('[aria-label="选择 a"]').setValue(true)
    await wrapper.get('[aria-label="选择 b"]').setValue(true)
    await wrapper.findAll('.fm-acts-right button').find(b => b.text() === '复制')!.trigger('click')
    await wrapper.findAll('.fm-name').find(b => b.text() === 'backup')!.trigger('click'); await flushPromises()
    await wrapper.get('.fm-tray-actions button').trigger('click'); await flushPromises()
    expect(mocks.moveHostPath.mock.calls).toEqual([[1, '/a', '/backup/a', { copy: true }], [1, '/b', '/backup/b', { copy: true }]])
    expect(wrapper.get('.fm-tray').text()).toContain('待复制 · 1 项')
    expect(wrapper.get('.fm-failures').text()).toContain('b · 同名文件已存在')
    await wrapper.get('select[aria-label="选择主机"]').setValue('2'); await flushPromises()
    expect(wrapper.find('.fm-tray').exists()).toBe(false)
    wrapper.unmount()
  })

  it('confirms a batch delete once, defaults to trash, and reports partial failure', async () => {
    setupEnabled()
    mocks.confirm.mockResolvedValue('confirm')
    mocks.deleteHostPath.mockResolvedValueOnce({ code: 0 }).mockResolvedValueOnce({ code: 403, message: '权限不足' })
    const wrapper = create(); await flushPromises()
    await wrapper.get('[aria-label="选择 app.log"]').setValue(true)
    await wrapper.get('[aria-label="选择 proc"]').setValue(true)
    await wrapper.findAll('.fm-acts-right button').find(b => b.text() === '删除')!.trigger('click'); await flushPromises()
    expect(mocks.confirm).toHaveBeenCalledTimes(1)
    expect(mocks.deleteHostPath.mock.calls).toEqual([[1, '/app.log', false], [1, '/proc', false]])
    expect(mocks.messageWarning).toHaveBeenCalledWith(expect.stringMatching(/已处理 1 项.*proc.*权限不足/))
    expect(mocks.listHostFiles).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('does not show a previous directory size after navigation', async () => {
    setupEnabled()
    const size = deferred<unknown>()
    mocks.getHostDirSize.mockReturnValue(size.promise)
    const wrapper = create(); await flushPromises()
    await wrapper.get('.fm-summary button').trigger('click')
    await wrapper.findAll('.fm-name').find(n => n.text() === 'proc')!.trigger('click'); await flushPromises()
    size.resolve({ code: 0, data: { bytes: 123456789, failed: false } }); await flushPromises()
    expect(wrapper.get('.fm-summary button').text()).toBe('计算')
    wrapper.unmount()
  })

  it('shows the directory failure reason and does not retain an old result', async () => {
    setupEnabled()
    mocks.getHostDirSize.mockResolvedValueOnce({ code: 0, data: { bytes: 2048, failed: false } })
    mocks.getHostDirSize.mockResolvedValueOnce({ code: 0, data: { bytes: -1, failed: true, message: '目录统计超时，请分别计算较小的子目录' } })
    const wrapper = create(); await flushPromises()
    await wrapper.get('.fm-summary button').trigger('click'); await flushPromises()
    expect(wrapper.get('.fm-summary button').text()).toBe('2.0 KB')
    await wrapper.get('.fm-summary button').trigger('click'); await flushPromises()
    expect(wrapper.get('.fm-summary button').text()).toBe('计算')
    expect(mocks.messageWarning).toHaveBeenCalledWith('目录统计超时，请分别计算较小的子目录')
    wrapper.unmount()
  })

  it('shows server errors for a row and the current directory', async () => {
    setupEnabled()
    mocks.getHostDirSize.mockResolvedValueOnce({ code: 0, data: { bytes: -1, failed: true, message: '目录访问受限' } })
    mocks.getHostDirSize.mockResolvedValueOnce({ code: 429, message: '这台主机正忙' })
    const wrapper = create(); await flushPromises()
    await wrapper.get('.fm-size .link-btn').trigger('click'); await flushPromises()
    expect(mocks.getHostDirSize).toHaveBeenCalledWith(1, '/proc')
    expect(mocks.messageWarning).toHaveBeenCalledWith('目录访问受限')
    await wrapper.get('.fm-summary button').trigger('click'); await flushPromises()
    expect(mocks.messageError).toHaveBeenCalledWith('这台主机正忙')
    wrapper.unmount()
  })

  it('ignores an old row size failure after navigation', async () => {
    setupEnabled()
    const size = deferred<unknown>()
    mocks.getHostDirSize.mockReturnValue(size.promise)
    const wrapper = create(); await flushPromises()
    await wrapper.get('.fm-size .link-btn').trigger('click')
    await wrapper.findAll('.fm-name').find(n => n.text() === 'proc')!.trigger('click'); await flushPromises()
    size.resolve({ code: 0, data: { bytes: -1, failed: true, message: '旧目录失败' } }); await flushPromises()
    expect(mocks.messageWarning).not.toHaveBeenCalled()
    expect(mocks.messageError).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})

describe('remote file download', () => {
  const fakeHandle = { createWritable: async () => ({}) } as unknown as never

  function downloadButton(wrapper: ReturnType<typeof create>) {
    return wrapper.findAll('.fm-link').find(b => b.text() === '下载')!
  }

  it('takes the save handle before preparing the remote download', async () => {
    setupEnabled()
    const order: string[] = []
    const pick = deferred<unknown>()
    mocks.pickSaveFile.mockImplementation(() => { order.push('pick'); return pick.promise })
    mocks.prepareHostDownload.mockImplementation(async () => {
      order.push('prepare')
      return { code: 0, data: { downloadId: 'd1', status: 'READY', size: 20 } }
    })
    mocks.multiDownload.mockResolvedValue('multi')
    const wrapper = create(); await flushPromises()

    await downloadButton(wrapper).trigger('click')
    expect(order).toEqual(['pick'])
    expect(mocks.prepareHostDownload).not.toHaveBeenCalled()

    pick.resolve(fakeHandle); await flushPromises()
    expect(order).toEqual(['pick', 'prepare'])
    expect(mocks.pickSaveFile).toHaveBeenCalledWith('app.log')
    expect(mocks.prepareHostDownload).toHaveBeenCalledWith(1, '/app.log')
    expect(mocks.multiDownload).toHaveBeenCalledWith(expect.objectContaining({
      fileName: 'app.log', size: 20, handle: fakeHandle,
    }))
    wrapper.unmount()
  })

  it('does not prepare anything when the user cancels the save dialog', async () => {
    setupEnabled()
    const abort = Object.assign(new Error('cancelled'), { name: 'AbortError' })
    mocks.pickSaveFile.mockRejectedValue(abort)
    const wrapper = create(); await flushPromises()

    await downloadButton(wrapper).trigger('click'); await flushPromises()
    expect(mocks.prepareHostDownload).not.toHaveBeenCalled()
    expect(mocks.multiDownload).not.toHaveBeenCalled()
    // 取消不算失败：既不报错，也能立刻再点一次
    expect(wrapper.findAll('.fm-link').find(b => b.text() === '下载')!.attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('keeps the original host and path while the save dialog is open', async () => {
    setupEnabled()
    mocks.listHosts.mockResolvedValue({ code: 0, data: [
      { id: 1, name: '测试机', host: '10.0.0.1', port: 22 },
      { id: 2, name: '另一台', host: '10.0.0.2', port: 22 },
    ] })
    const pick = deferred<unknown>()
    mocks.pickSaveFile.mockReturnValue(pick.promise)
    mocks.prepareHostDownload.mockResolvedValue({ code: 0, data: { downloadId: 'd1', status: 'READY', size: 20 } })
    mocks.multiDownload.mockResolvedValue('multi')
    const wrapper = create(); await flushPromises()

    await downloadButton(wrapper).trigger('click')
    mocks.listHostFiles.mockResolvedValue({ code: 0, data: [entry('other.log', false)] })
    await wrapper.get('select[aria-label="选择主机"]').setValue('2'); await flushPromises()

    pick.resolve(fakeHandle); await flushPromises()
    expect(mocks.prepareHostDownload).toHaveBeenCalledWith(1, '/app.log')
    expect(mocks.listHostFiles).toHaveBeenLastCalledWith(2, '/')
    wrapper.unmount()
  })

  it('离开文件页后，准备完成也不再轮询或触发下载', async () => {
    setupEnabled()
    const pending = deferred<unknown>()
    mocks.pickSaveFile.mockResolvedValue(fakeHandle)
    mocks.prepareHostDownload.mockReturnValue(pending.promise)
    const wrapper = create(); await flushPromises()
    await downloadButton(wrapper).trigger('click'); await flushPromises()
    expect(mocks.prepareHostDownload).toHaveBeenCalledTimes(1)
    wrapper.unmount()
    pending.resolve({ code: 0, data: { downloadId: 'd1', status: 'PREPARING', size: 20 } })
    await flushPromises()
    expect(mocks.hostDownloadStatus).not.toHaveBeenCalled()
    expect(mocks.multiDownload).not.toHaveBeenCalled()
  })

  it('ignores a second click while the save dialog is still open', async () => {
    setupEnabled()
    const pick = deferred<unknown>()
    mocks.pickSaveFile.mockReturnValue(pick.promise)
    mocks.prepareHostDownload.mockResolvedValue({ code: 0, data: { downloadId: 'd1', status: 'READY', size: 20 } })
    mocks.multiDownload.mockResolvedValue('multi')
    const wrapper = create(); await flushPromises()

    await downloadButton(wrapper).trigger('click')
    await wrapper.findAll('.fm-link').filter(b => b.text() === '下载')[0].trigger('click')
    expect(mocks.pickSaveFile).toHaveBeenCalledTimes(1)

    pick.resolve(fakeHandle); await flushPromises()
    expect(mocks.prepareHostDownload).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })
})

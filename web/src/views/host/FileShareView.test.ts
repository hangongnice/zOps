import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'

const mocks = vi.hoisted(() => ({
  installShareComponent: vi.fn(),
  getShareStatus: vi.fn(),
  listShareEntries: vi.fn(),
  createShareEntry: vi.fn(),
  deleteShareEntry: vi.fn(),
  shareService: vi.fn(),
  shareEntryService: vi.fn(),
  listHosts: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
  confirm: vi.fn(),
  push: vi.fn(),
}))

vi.mock('@/api/share', () => ({
  installShareComponent: mocks.installShareComponent,
  getShareStatus: mocks.getShareStatus,
  listShareEntries: mocks.listShareEntries,
  createShareEntry: mocks.createShareEntry,
  deleteShareEntry: mocks.deleteShareEntry,
  shareService: mocks.shareService,
  shareEntryService: mocks.shareEntryService,
}))
vi.mock('@/api/host', () => ({ listHosts: mocks.listHosts }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }), useRoute: () => undefined }))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: {
    success: mocks.success,
    error: mocks.error,
    warning: mocks.warning,
    info: vi.fn(),
  },
  ElMessageBox: { confirm: mocks.confirm },
}))

import FileShareView from '@/views/host/FileShareView.vue'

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
          h('div', { class: 'stub-cell' }, slots.default?.({ row, $index: index }))
        )
      )
  },
})

const ElSelect = {
  props: ['modelValue'],
  emits: ['update:modelValue', 'change'],
  template:
    '<select :value="modelValue" @change="$emit(\'change\', $event.target.value)"><slot /></select>',
}

const stubs = {
  RouterLink: { template: '<a><slot /></a>' },
  ElSelect,
  ElOption: {
    props: ['label', 'value'],
    template: '<option :value="value">{{ label }}</option>',
  },
  ElTable,
  ElTableColumn,
  ElInput: {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template:
      '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />',
  },
  ElInputNumber: {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template:
      '<input type="number" :value="modelValue" @input="$emit(\'update:modelValue\', Number($event.target.value))" />',
  },
  ElDialog: {
    props: ['modelValue', 'title'],
    template:
      '<section v-if="modelValue" class="stub-dialog"><h3>{{ title }}</h3><slot /><slot name="footer" /></section>',
  },
}

function mountPage() {
  return mount(FileShareView, {
    global: { stubs, directives: { loading: {} } },
  })
}

const status = {
  hostId: 1,
  hostName: 'lab-01',
  kinds: [
    {
      kind: 'SMB',
      label: 'SMB / Samba',
      installed: true,
      running: true,
      enabled: true,
      entryCount: 2,
      serviceName: 'smbd',
      note: '',
      installHint: 'apt install samba',
    },
    {
      kind: 'WEBDAV',
      label: 'WebDAV',
      installed: true,
      running: false,
      enabled: false,
      entryCount: 1,
      serviceName: 'aiops-managed-webdav',
      note: '用 rclone 起共享',
      installHint: 'apt install rclone',
    },
    {
      kind: 'FTP',
      label: 'FTP / vsftpd',
      installed: true,
      running: false,
      enabled: true,
      entryCount: 2,
      serviceName: 'vsftpd',
      note: 'FTP 只展示现有账号与名单',
      installHint: 'apt install vsftpd',
    },
  ],
}

const smbEntries = {
  kind: 'SMB',
  label: 'SMB / Samba',
  installed: true,
  running: true,
  mode: '托管区块',
  note: '',
  items: [
    {
      name: 'team',
      path: '/srv/team',
      readonly: true,
      account: 'alice',
      managed: true,
      state: '',
      note: '平台托管',
    },
    {
      name: 'public',
      path: '/srv/public',
      readonly: false,
      account: '',
      managed: false,
      state: '',
      note: '主机原有（只读展示）',
    },
  ],
}

const ftpEntries = {
  kind: 'FTP',
  label: 'FTP / vsftpd',
  installed: true,
  running: false,
  mode: '拒绝名单（userlist_deny=YES）',
  note: '',
  items: [
    {
      name: 'alice',
      path: '',
      readonly: null,
      account: '',
      managed: false,
      state: '',
      note: '拒绝名单 · 有同名登录账号',
    },
  ],
}

beforeEach(() => {
  vi.clearAllMocks()
  mocks.listHosts.mockResolvedValue({
    code: 0,
    data: [{ id: 1, name: 'lab-01', host: '10.0.0.1', port: 22 }],
  })
  mocks.getShareStatus.mockResolvedValue({ code: 0, data: status })
  mocks.listShareEntries.mockResolvedValue({ code: 0, data: smbEntries })
  mocks.confirm.mockResolvedValue(true)
})

describe('文件共享页', () => {
  it('列出三类共享的探活结果与 SMB 共享项', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const text = wrapper.text()
    expect(text).toContain('SMB / Samba')
    expect(text).toContain('WebDAV')
    expect(text).toContain('FTP / vsftpd')
    // 两类归属必须可区分：平台建的能删，主机原有的只能看
    expect(text).toContain('平台托管')
    expect(text).toContain('主机原有（只读展示）')
    expect(text).toContain('/srv/team')
    wrapper.unmount()
  })

  it('主机原有共享不出现删除入口', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const dangerButtons = wrapper.findAll('button.link-btn.danger')
    expect(dangerButtons).toHaveLength(1)
    expect(wrapper.findAll('.stub-cell').some((c) => c.text().includes('public'))).toBe(true)
    wrapper.unmount()
  })

  it('FTP 页签没有新建按钮，并说明为什么不支持', async () => {
    mocks.listShareEntries.mockResolvedValue({ code: 0, data: ftpEntries })
    const wrapper = mountPage()
    await flushPromises()

    const tabs = wrapper.findAll('.p-tab')
    const ftpTab = tabs.find((t) => t.text().includes('FTP'))
    expect(ftpTab).toBeTruthy()
    await ftpTab!.trigger('click')
    await flushPromises()

    expect(mocks.listShareEntries).toHaveBeenLastCalledWith(1, 'FTP')
    expect(wrapper.text()).toContain('FTP 名单由主机上的 vsftpd 配置管理')
    expect(wrapper.text()).toContain('拒绝名单')
    // 新建按钮必须消失，而不是灰着放那儿
    const createBtn = wrapper.findAll('button').find((b) => b.text().includes('新建共享'))
    expect(createBtn).toBeUndefined()
    wrapper.unmount()
  })

  it('SMB 页签有新建按钮，运行中仅显示重启和停止', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const createBtn = wrapper.findAll('button').find((b) => b.text().includes('新建共享'))
    expect(createBtn).toBeTruthy()
    expect(wrapper.findAll('button').some(b => b.text() === '启动服务')).toBe(false)
    expect(wrapper.findAll('button').some(b => b.text() === '重启')).toBe(true)
    wrapper.unmount()
  })

  it('删除前必须二次确认，取消时不发请求', async () => {
    mocks.confirm.mockRejectedValue(new Error('cancel'))
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.find('button.link-btn.danger').trigger('click')
    await flushPromises()

    expect(mocks.confirm).toHaveBeenCalled()
    expect(mocks.deleteShareEntry).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('删除成功后刷新列表', async () => {
    mocks.deleteShareEntry.mockResolvedValue({
      code: 0,
      data: { ...smbEntries, items: [smbEntries.items[1]] },
    })
    const wrapper = mountPage()
    await flushPromises()

    await wrapper.find('button.link-btn.danger').trigger('click')
    await flushPromises()

    expect(mocks.deleteShareEntry).toHaveBeenCalledWith(1, 'SMB', 'team')
    expect(mocks.success).toHaveBeenCalled()
    expect(wrapper.text()).toContain('等待 SMB 服务重启')
    wrapper.unmount()
  })

  it('服务停止需要确认，确认后调用服务接口', async () => {
    mocks.shareService.mockResolvedValue({ code: 0, data: smbEntries })
    const wrapper = mountPage()
    await flushPromises()

    const stopBtn = wrapper.findAll('button').find((b) => b.text() === '停止')
    expect(stopBtn).toBeTruthy()
    await stopBtn!.trigger('click')
    await flushPromises()

    expect(mocks.confirm).toHaveBeenCalled()
    expect(mocks.shareService).toHaveBeenCalledWith(1, 'SMB', 'stop')
    wrapper.unmount()
  })

  it('启动不弹确认：风险最低的一步不该多一次点击', async () => {
    mocks.getShareStatus.mockResolvedValue({ code: 0, data: {
      ...status, kinds: status.kinds.map(k => k.kind === 'SMB' ? { ...k, running: false } : k),
    } })
    mocks.shareService.mockResolvedValue({ code: 0, data: smbEntries })
    const wrapper = mountPage()
    await flushPromises()

    const startBtn = wrapper.findAll('button').find((b) => b.text() === '启动服务')
    await startBtn!.trigger('click')
    await flushPromises()

    expect(mocks.confirm).not.toHaveBeenCalled()
    expect(mocks.shareService).toHaveBeenCalledWith(1, 'SMB', 'start')
    wrapper.unmount()
  })

  it('新建共享会带上表单字段，成功后刷新状态', async () => {
    mocks.createShareEntry.mockResolvedValue({ code: 0, data: smbEntries })
    const wrapper = mountPage()
    await flushPromises()

    const createBtn = wrapper.findAll('button').find((b) => b.text().includes('新建共享'))
    await createBtn!.trigger('click')
    await flushPromises()

    const inputs = wrapper.findAll('.stub-dialog input')
    // 共享名、目录、账号三个输入框
    expect(inputs.length).toBeGreaterThanOrEqual(2)
    await inputs[0]!.setValue('team2')
    await inputs[1]!.setValue('/srv/team2')
    await flushPromises()

    const saveBtn = wrapper.findAll('.stub-dialog button').find((b) => b.text().includes('保存'))
    await saveBtn!.trigger('click')
    await flushPromises()

    expect(mocks.createShareEntry).toHaveBeenCalledWith(
      1,
      'SMB',
      expect.objectContaining({ name: 'team2', path: '/srv/team2', readonly: true }),
    )
    expect(mocks.success).toHaveBeenCalled()
    wrapper.unmount()
  })

  it('名字或目录为空时不发请求，只提示', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const createBtn = wrapper.findAll('button').find((b) => b.text().includes('新建共享'))
    await createBtn!.trigger('click')
    await flushPromises()

    const saveBtn = wrapper.findAll('.stub-dialog button').find((b) => b.text().includes('保存'))
    await saveBtn!.trigger('click')
    await flushPromises()

    expect(wrapper.get('[role="alert"]').text()).toContain('共享名须')
    expect(mocks.createShareEntry).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('没装对应软件时显示阻塞态与安装提示，而不是空表', async () => {
    mocks.getShareStatus.mockResolvedValue({
      code: 0,
      data: {
        ...status,
        kinds: status.kinds.map((k) =>
          k.kind === 'SMB'
            ? { ...k, installed: false, running: false, entryCount: 0, note: '未检测到 Samba 服务程序 smbd' }
            : k
        ),
      },
    })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('未检测到 Samba 服务程序 smbd')
    expect((wrapper.get('#share-install-command').element as HTMLInputElement).value).toBe('apt install samba')
    expect(mocks.listShareEntries).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('读取失败时展示错误态与重试，不把失败当成空数据', async () => {
    mocks.getShareStatus.mockResolvedValue({ code: 500, message: '连接主机失败' })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('读取共享状态失败')
    expect(wrapper.text()).toContain('连接主机失败')
    expect(wrapper.text()).not.toContain('暂无共享项')
    wrapper.unmount()
  })

  it('没有主机时提示先去添加主机', async () => {
    mocks.listHosts.mockResolvedValue({ code: 0, data: [] })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('暂无可管理的主机')
    expect(mocks.getShareStatus).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('搜索共享目录，清空搜索恢复列表', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.get('input[type="search"]').setValue('/srv/team')
    await wrapper.get('input[type="search"]').trigger('keydown', { key: 'Enter' })
    expect(wrapper.findAll('.share-name').map(row => row.text())).toEqual(['team'])
    await wrapper.get('input[type="search"]').setValue('missing')
    await wrapper.get('input[type="search"]').trigger('keydown', { key: 'Enter' })
    expect(wrapper.text()).toContain('无匹配的共享')
    await wrapper.findAll('button').find(b => b.text() === '清空搜索')!.trigger('click')
    expect(wrapper.findAll('.share-name')).toHaveLength(2)
    wrapper.unmount()
  })

  it('复制失败会选中安装命令，并能打开对应主机终端', async () => {
    vi.spyOn(navigator.clipboard, 'writeText').mockRejectedValueOnce(new Error('permission denied'))
    mocks.getShareStatus.mockResolvedValue({ code: 0, data: {
      ...status, kinds: status.kinds.map(k => ({ ...k, installed: false })),
    } })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '复制命令')!.trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="status"]').text()).toContain('命令已选中')
    const command = wrapper.get('#share-install-command').element as HTMLInputElement
    expect(command.selectionEnd).toBe(command.value.length)
    await wrapper.findAll('button').find(b => b.text() === '打开主机终端')!.trigger('click')
    expect(mocks.push).toHaveBeenCalledWith({ name: 'terminal', query: { host: '1' } })
    wrapper.unmount()
  })

  it('确认后只安装本机所选协议，重复提交复用同一次操作，通过复探再显示共享项', async () => {
    mocks.getShareStatus.mockResolvedValue({code:0,data:{...status,packageManager:'apt-get',kinds:status.kinds.map(k => ({...k,installed:false}))}})
    let finish!: (value:unknown) => void
    mocks.installShareComponent.mockImplementation(() => new Promise(resolve => { finish = resolve }))
    const wrapper = mountPage()
    await flushPromises()
    const install = wrapper.findAll('button').find(b => b.text() === '一键安装')!
    await install.trigger('click'); await flushPromises(); await install.trigger('click')
    expect(mocks.confirm).toHaveBeenCalledWith(expect.stringContaining('lab-01'), '确认安装共享组件', expect.anything())
    expect(mocks.installShareComponent.mock.calls).toEqual([[1,'SMB']])
    finish({code:0,data:status}); await flushPromises()
    expect(wrapper.findAll('.share-name')).toHaveLength(2)
    expect(wrapper.text()).not.toContain('一键安装')
    wrapper.unmount()
  })

  it('取消或宿主未确认安装时不报告成功', async () => {
    const missing={...status,packageManager:'dnf',kinds:status.kinds.map(k=>({...k,installed:false}))}
    mocks.getShareStatus.mockResolvedValue({code:0,data:missing})
    mocks.confirm.mockRejectedValueOnce(new Error('cancel'))
    mocks.installShareComponent.mockResolvedValue({code:0,data:missing})
    const wrapper=mountPage();await flushPromises()
    const install=wrapper.findAll('button').find(b=>b.text()==='一键安装')!
    await install.trigger('click');await flushPromises();expect(mocks.installShareComponent).not.toHaveBeenCalled()
    await install.trigger('click');await flushPromises();expect(wrapper.get('[role="alert"]').text()).toContain('重新探测')
    expect(mocks.success).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('共享保存失败在表单内保留具体原因与输入', async () => {
    mocks.createShareEntry.mockResolvedValue({ code: 500, message: '共享目录不存在' })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '新建共享')!.trigger('click')
    await wrapper.get('#share-name').setValue('team2')
    await wrapper.get('#share-path').setValue('/srv/team2')
    await wrapper.get('#share-create-form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('#share-form-error').text()).toBe('共享目录不存在')
    expect((wrapper.get('#share-name').element as HTMLInputElement).value).toBe('team2')
    wrapper.unmount()
  })

  it('列表请求未完成时切到未安装协议，旧响应不会锁住重新探测', async () => {
    let resolve!: (value: unknown) => void
    mocks.listShareEntries.mockReturnValue(new Promise(done => { resolve = done }))
    mocks.getShareStatus.mockResolvedValue({ code: 0, data: {
      ...status, kinds: status.kinds.map(k => k.kind === 'FTP' ? { ...k, installed: false } : k),
    } })
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.findAll('.p-tab').find(tab => tab.text().includes('FTP'))!.trigger('click')
    await flushPromises()
    expect(wrapper.findAll('button').find(button => button.text() === '重新探测')!.attributes('disabled')).toBeUndefined()
    resolve({ code: 0, data: smbEntries })
    await flushPromises()
    expect(wrapper.find('.share-name').exists()).toBe(false)
    expect((wrapper.get('#share-install-command').element as HTMLInputElement).value).toBe('apt install vsftpd')
    wrapper.unmount()
  })
})

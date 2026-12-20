import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { takeResourceChat } from '@/utils/resourceChat'

const mocks = vi.hoisted(() => ({
  listHosts: vi.fn(), getDevice: vi.fn(), setDns: vi.fn(), setHostname: vi.fn(),
  setTimeZone: vi.fn(), syncTime: vi.fn(), success: vi.fn(), error: vi.fn(),
  getTools: vi.fn(), operateTool: vi.fn(), getCleanup: vi.fn(), cleanTarget: vi.fn(),
  writeHosts: vi.fn(), confirm: vi.fn(), push: vi.fn(), warning:vi.fn(),
  setNtp: vi.fn(), changeSystemPassword: vi.fn(), getSwap: vi.fn(), setSwap: vi.fn(),
}))
vi.mock('@/api/host', () => ({ listHosts: mocks.listHosts }))
vi.mock('@/api/toolbox', () => ({
  getDevice: mocks.getDevice, setDns: mocks.setDns, setHostname: mocks.setHostname,
  setTimeZone: mocks.setTimeZone, syncTime: mocks.syncTime,
  getCleanup: mocks.getCleanup, cleanTarget: mocks.cleanTarget, getTools: mocks.getTools,
  operateTool: mocks.operateTool, writeHosts: mocks.writeHosts,
  setNtp: mocks.setNtp, changeSystemPassword: mocks.changeSystemPassword,
  getSwap: mocks.getSwap, setSwap: mocks.setSwap,
}))
vi.mock('@/plugins/element-plus', async (importOriginal) => ({
  ...await importOriginal<typeof import('@/plugins/element-plus')>(),
  ElMessage: { success: mocks.success, error: mocks.error, warning:mocks.warning },
  ElMessageBox: { confirm: mocks.confirm },
}))

vi.mock('vue-router',async original => ({...await original<typeof import('vue-router')>(), useRouter:()=>({push:mocks.push})}))
import ToolboxView from '@/views/deploy/ToolboxView.vue'
import { ElButton } from 'element-plus/es/components/button/index'
import { ElAlert } from 'element-plus/es/components/alert/index'
import { ElEmpty } from 'element-plus/es/components/empty/index'
import { ElDialog } from 'element-plus/es/components/dialog/index'
import { ElInput } from 'element-plus/es/components/input/index'
import { ElForm, ElFormItem } from 'element-plus/es/components/form/index'

const device = {
  dns: ['192.168.1.210'], hostsFile: '127.0.0.1 localhost', hostname: 'debian',
  swapBytes: 0, ntp: 'pool.ntp.org', timeZone: 'Asia/Shanghai', localTime: '2026-11-16 12:00:00',
}
let wrapper: VueWrapper
async function mountPage() {
  wrapper = mount(ToolboxView, {
    global: {
      components: { ElAlert, ElEmpty, ElButton, ElDialog, ElInput, ElForm, ElFormItem },
      directives: { loading: {} },
      stubs: {
        teleport: true,
        ModuleTabs: {
          props: ['tabs'], emits: ['update:modelValue'],
          template: `<div class="test-tabs"><button v-for="tab in tabs" :key="tab.key" @click="$emit('update:modelValue', tab.key)">{{ tab.label }}</button><slot name="actions" /></div>`,
        },
        ElSelect: { template: '<div />' },
        ElOption: true,
      },
    },
  })
  await flushPromises()
}
async function openTab(label: string) {
  await wrapper.findAll('.test-tabs > button').find(button => button.text() === label)!.trigger('click')
  await flushPromises()
}

beforeEach(() => {
  vi.clearAllMocks()
  mocks.listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: 'Debian 13', username: 'root' }] })
  mocks.getDevice.mockResolvedValue({ code: 0, data: device })
  mocks.setDns.mockResolvedValue({ code: 0 })
  mocks.setNtp.mockResolvedValue({ code: 0 })
  mocks.changeSystemPassword.mockResolvedValue({ code: 0 })
  mocks.setSwap.mockResolvedValue({ code: 0 })
  mocks.getSwap.mockResolvedValue({ code: 0, data: {
    totalBytes: 1024 ** 3, usedBytes: 0, freeBytes: 1024 ** 3, availableBytes: 10 * 1024 ** 3,
    managedPath: '/var/lib/opsmind/swapfile', managedSizeMb: 0,
    items: [{ path: '/dev/sda2', type: 'partition', sizeBytes: 1024 ** 3, usedBytes: 0, managed: false }],
  } })
  mocks.getTools.mockResolvedValue({ code: 0, data: [
    { unit: 'supervisor', label: '进程守护（Supervisor）', installed: false, running: false },
    { unit: 'vsftpd', label: 'FTP 服务（vsftpd）', installed: true, running: true },
  ] })
  mocks.operateTool.mockResolvedValue({ code: 0 })
  mocks.getCleanup.mockResolvedValue({ code: 0, data: [
    { name: 'journal', label: '系统日志', size: '1G', cleanable: true },
    { name: 'apt', label: '软件包缓存', size: '20M', cleanable: true },
    { name: 'tmp', label: '临时文件', size: '2M', cleanable: false },
  ] })
  mocks.cleanTarget.mockResolvedValue({ code: 0 })
})
afterEach(() => wrapper?.unmount())

describe('工具箱设置与单次校时', () => {
  it('DNS 使用统一弹窗，取消不提交', async () => {
    await mountPage()
    await wrapper.get('button[aria-label="设置 DNS"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('.el-dialog__title').text()).toBe('修改DNS')
    expect((wrapper.get('input[aria-label="DNS"]').element as HTMLInputElement).value).toBe('192.168.1.210')
    await wrapper.get('.el-dialog__footer button').trigger('click')
    expect(mocks.setDns).not.toHaveBeenCalled()
  })

  it('切换主机立即关闭密码和 hosts 草稿，过期的覆盖确认不写入另一台主机', async () => {
    mocks.listHosts.mockResolvedValue({code:0,data:[{id:1,name:'甲',username:'u1'},{id:2,name:'乙',username:'u2'}]})
    let accept!: () => void
    mocks.confirm.mockReturnValueOnce(new Promise<void>(yes => { accept = yes }))
    await mountPage()
    await wrapper.get('[aria-label="编辑 Hosts"]').trigger('click')
    await flushPromises()
    await wrapper.get('textarea[aria-label="Hosts 文件内容"]').setValue('192.0.2.90 private-A')
    await wrapper.get('.el-dialog__footer .el-button--primary').trigger('click')
    await wrapper.get('select[aria-label="选择目标主机"]').setValue('2')
    await flushPromises()
    accept()
    await flushPromises()
    expect(mocks.writeHosts).not.toHaveBeenCalled()
    await wrapper.get('[aria-label="设置系统密码"]').trigger('click'); await flushPromises()
    await wrapper.get('input[aria-label="新系统密码"]').setValue('previous-host-secret')
    await wrapper.get('select[aria-label="选择目标主机"]').setValue('1'); await flushPromises()
    await wrapper.get('[aria-label="设置系统密码"]').trigger('click'); await flushPromises()
    expect((wrapper.get('input[aria-label="新系统密码"]').element as HTMLInputElement).value).toBe('')
  })

  it('AI 仅预填所选主机设置摘要，DNS 地址、主机映射、NTP 源不随草稿发送', async () => {
    await mountPage()
    await wrapper.findAll('button').find(x => x.text()==='AI 核对系统设置')!.trigger('click')
    const route=mocks.push.mock.calls[0]![0]
    const handoff=takeResourceChat(route.query.resource)
    expect(handoff).toMatchObject({target:{hostId:1},start:false})
    expect(handoff?.prompt).toContain('Asia/Shanghai')
    for (const marker of ['192.168.1.210','127.0.0.1','localhost','pool.ntp.org']) expect(handoff?.prompt).not.toContain(marker)
    expect(mocks.setDns).not.toHaveBeenCalled()
  })

  it('写入成功而回读失败时保留实际错误并提供重试', async () => {
    await mountPage()
    await wrapper.get('button[aria-label="设置 DNS"]').trigger('click'); await flushPromises()
    mocks.getDevice.mockRejectedValueOnce(new Error('SSH 连接超时'))
    await wrapper.get('#toolbox-setting-form').trigger('submit'); await flushPromises()
    expect(mocks.success).not.toHaveBeenCalled()
    expect(mocks.warning).toHaveBeenCalledWith(expect.stringContaining('回读失败'))
    expect(wrapper.text()).toContain('SSH 连接超时')
  })
  it('保存 DNS 成功后关闭并重新读取设备信息', async () => {
    await mountPage()
    await wrapper.get('button[aria-label="设置 DNS"]').trigger('click')
    await flushPromises()
    await wrapper.get('input[aria-label="DNS"]').setValue('223.5.5.5,119.29.29.29')
    await wrapper.get('#toolbox-setting-form').trigger('submit')
    await flushPromises()
    expect(mocks.setDns).toHaveBeenCalledExactlyOnceWith(1, '223.5.5.5,119.29.29.29')
    expect(mocks.getDevice).toHaveBeenCalledTimes(2)
    expect(mocks.success).toHaveBeenCalledWith('DNS已修改')
  })

  it('后端拒绝设置时保留草稿并显示具体错误', async () => {
    mocks.setDns.mockResolvedValue({ code: 400, message: 'DNS 必须为 IP 地址' })
    await mountPage()
    await wrapper.get('button[aria-label="设置 DNS"]').trigger('click')
    await flushPromises()
    await wrapper.get('input[aria-label="DNS"]').setValue('invalid')
    await wrapper.get('#toolbox-setting-form').trigger('submit')
    await flushPromises()
    await vi.waitFor(() => expect(wrapper.get('.el-form-item__error').text()).toBe('DNS 必须为 IP 地址'))
    expect((wrapper.get('input[aria-label="DNS"]').element as HTMLInputElement).value).toBe('invalid')
    expect(mocks.success).not.toHaveBeenCalled()
  })

  it('非法主机名在弹窗中拦截，不发写请求', async () => {
    await mountPage()
    await wrapper.get('button[aria-label="设置主机名"]').trigger('click')
    await flushPromises()
    await wrapper.get('input[aria-label="主机名"]').setValue('bad;hostname')
    await wrapper.get('#toolbox-setting-form').trigger('submit')
    await flushPromises()
    await vi.waitFor(() => expect(wrapper.get('.el-form-item__error').text()).toContain('主机名须以'))
    expect(mocks.setHostname).not.toHaveBeenCalled()
  })

  it('单次同步期间显示加载并防重复，成功后刷新时间', async () => {
    let resolve!: (result: { code: number }) => void
    mocks.syncTime.mockReturnValue(new Promise(r => { resolve = r }))
    await mountPage()
    const sync = wrapper.findAll('.tb-form button').find(button => button.text() === '同步')!
    await sync.trigger('click')
    expect(sync.text()).toBe('同步中…')
    expect(sync.attributes('disabled')).toBeDefined()
    await sync.trigger('click')
    expect(mocks.syncTime).toHaveBeenCalledExactlyOnceWith(1)
    resolve({ code: 0 })
    await flushPromises()
    expect(mocks.getDevice).toHaveBeenCalledTimes(2)
    expect(mocks.success).toHaveBeenCalledExactlyOnceWith('时间同步成功')
    expect(wrapper.text()).not.toContain('已开启时间同步')
  })

  it('同步失败显示真实错误并恢复按钮，不提示成功', async () => {
    mocks.syncTime.mockResolvedValue({ code: 502, message: 'NTP 请求超时' })
    await mountPage()
    const sync = wrapper.findAll('.tb-form button').find(button => button.text() === '同步')!
    await sync.trigger('click')
    await flushPromises()
    expect(mocks.error).toHaveBeenCalledExactlyOnceWith('NTP 请求超时')
    expect(mocks.success).not.toHaveBeenCalled()
    expect(sync.text()).toBe('同步')
    expect(sync.attributes('disabled')).toBeUndefined()
  })

  it('服务安装先展示后果，取消不发请求', async () => {
    await mountPage()
    await openTab('进程守护')
    await wrapper.get('.tb-service-actions button').trigger('click')
    await flushPromises()
    const dialog = wrapper.get('[role="dialog"][aria-label="安装进程守护（Supervisor）"]')
    expect(dialog.text()).toContain('apt')
    expect(mocks.operateTool).not.toHaveBeenCalled()
    await dialog.get('.el-dialog__footer button').trigger('click')
    expect(mocks.operateTool).not.toHaveBeenCalled()
  })

  it('FTP 停止只提交当前主机和服务，完成后重新检测', async () => {
    await mountPage()
    await openTab('FTP')
    await wrapper.findAll('.tb-service-actions button').find(button => button.text() === '停止')!.trigger('click')
    await flushPromises()
    const dialog = wrapper.get('[role="dialog"][aria-label="停止FTP 服务（vsftpd）"]')
    await dialog.get('.el-dialog__footer button.el-button--primary').trigger('click')
    await flushPromises()
    expect(mocks.operateTool).toHaveBeenCalledExactlyOnceWith(1, 'vsftpd', 'stop')
    expect(mocks.getTools).toHaveBeenCalledTimes(2)
  })

  it('安装失败保留具体原因，不显示安装完成', async () => {
    mocks.operateTool.mockResolvedValue({ code: 403, message: '当前账号只有查看权限' })
    await mountPage()
    await openTab('进程守护')
    await wrapper.get('.tb-service-actions button').trigger('click')
    await flushPromises()
    const dialog = wrapper.get('[role="dialog"][aria-label="安装进程守护（Supervisor）"]')
    await dialog.get('.el-dialog__footer button.el-button--primary').trigger('click')
    await flushPromises()
    expect(mocks.operateTool).toHaveBeenCalledExactlyOnceWith(1, 'supervisor', 'install')
    expect(wrapper.get('[role="dialog"][aria-label="安装进程守护（Supervisor）"]').text()).toContain('当前账号只有查看权限')
    expect(mocks.success).not.toHaveBeenCalled()
  })

  it('清理先扫描，仅把勾选的可清理项目提交给固定主机', async () => {
    await mountPage()
    await openTab('缓存清理')
    expect(mocks.getCleanup).not.toHaveBeenCalled()
    await wrapper.findAll('button').find(button => button.text() === '开始扫描')!.trigger('click')
    await flushPromises()
    const rows = wrapper.findAll('.tb-scan-row')
    expect(rows).toHaveLength(3)
    await rows[0]!.get('input[type="checkbox"]').setValue(true)
    expect(rows[2]!.get('input[type="checkbox"]').attributes('disabled')).toBeDefined()
    await wrapper.findAll('button').find(button => button.text() === '清理所选')!.trigger('click')
    await flushPromises()
    const dialog = wrapper.get('[role="dialog"][aria-label="清理所选项目"]')
    expect(dialog.text()).toContain('保留最近 7 天')
    await dialog.get('.el-dialog__footer button.el-button--primary').trigger('click')
    await flushPromises()
    expect(mocks.cleanTarget).toHaveBeenCalledExactlyOnceWith(1, 'journal')
    expect(mocks.getCleanup).toHaveBeenCalledTimes(2)
  })

  it('NTP 设置只保存本主机校时源，不自动执行同步', async () => {
    await mountPage()
    await wrapper.get('button[aria-label="设置 NTP 服务器"]').trigger('click')
    await flushPromises()
    await wrapper.get('input[aria-label="NTP 服务器"]').setValue('ntp.aliyun.com')
    await wrapper.get('#toolbox-setting-form').trigger('submit')
    await flushPromises()
    expect(mocks.setNtp).toHaveBeenCalledExactlyOnceWith(1, 'ntp.aliyun.com')
    expect(mocks.syncTime).not.toHaveBeenCalled()
  })

  it('系统密码两次不一致时拦截，成功后清除密码草稿', async () => {
    await mountPage()
    await wrapper.get('button[aria-label="设置系统密码"]').trigger('click')
    await flushPromises()
    await wrapper.get('input[aria-label="新系统密码"]').setValue('new-Password$123')
    await wrapper.get('input[aria-label="确认新系统密码"]').setValue('different-Password')
    await wrapper.get('#toolbox-password-form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[role="dialog"][aria-label="修改系统密码"]').text()).toContain('两次输入的密码不一致')
    expect(mocks.changeSystemPassword).not.toHaveBeenCalled()
    await wrapper.get('input[aria-label="确认新系统密码"]').setValue('new-Password$123')
    await wrapper.get('#toolbox-password-form').trigger('submit')
    await flushPromises()
    expect(mocks.changeSystemPassword).toHaveBeenCalledExactlyOnceWith(1, 'root', 'new-Password$123')
    expect((wrapper.get('input[aria-label="新系统密码"]').element as HTMLInputElement).value).toBe('')
  })

  it('Swap 展示现有分区，仅提交平台 Swap 的整数容量', async () => {
    await mountPage()
    await wrapper.get('button[aria-label="设置 Swap"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="dialog"][aria-label="Swap 设置"]').text()).toContain('/dev/sda2')
    await wrapper.get('input[aria-label="平台 Swap 容量"]').setValue('1024.5')
    await wrapper.get('#toolbox-swap-form').trigger('submit')
    await flushPromises()
    expect(mocks.setSwap).not.toHaveBeenCalled()
    expect(wrapper.get('[role="dialog"][aria-label="Swap 设置"]').text()).toContain('整数')
    await wrapper.get('input[aria-label="平台 Swap 容量"]').setValue('1024')
    await wrapper.get('#toolbox-swap-form').trigger('submit')
    await flushPromises()
    expect(mocks.setSwap).toHaveBeenCalledExactlyOnceWith(1, 1024)
  })

  it('FTP 未安装时展示 Pure-FTPd 入口，安装目标与展示一致', async () => {
    mocks.getTools.mockResolvedValue({ code: 0, data: [
      { unit: 'pure-ftpd', label: 'FTP 服务（Pure-FTPd）', installed: false, running: false },
      { unit: 'vsftpd', label: 'FTP 服务（vsftpd）', installed: false, running: false },
    ] })
    await mountPage()
    await openTab('FTP')
    expect(wrapper.get('.tb-service-empty').text()).toContain('Pure-FTPd')
    await wrapper.get('.tb-service-actions button').trigger('click')
    await flushPromises()
    await wrapper.get('[role="dialog"][aria-label="安装FTP 服务（Pure-FTPd）"] .el-button--primary').trigger('click')
    await flushPromises()
    expect(mocks.operateTool).toHaveBeenCalledExactlyOnceWith(1, 'pure-ftpd', 'install')
  })

  it('后端暂只返回旧版 vsftpd 检测结果时仍可进入 FTP 页面', async () => {
    mocks.getTools.mockResolvedValue({ code: 0, data: [
      { unit: 'vsftpd', label: 'FTP 服务（vsftpd）', installed: false, running: false },
    ] })
    await mountPage()
    await openTab('FTP')
    expect(wrapper.get('.tb-service-empty').text()).toContain('vsftpd')
    expect(wrapper.text()).not.toContain('未读取到该服务的状态')
  })

  it('团队共享主机普通成员隐藏修改系统密码入口并展示只读提示', async () => {
    mocks.listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: '共享生产机', username: 'root', teamId: 9, canManage: false }] })
    await mountPage()
    expect(wrapper.find('button[aria-label="设置系统密码"]').exists()).toBe(false)
    expect(wrapper.text()).toContain('仅团队管理员可修改')
  })
})

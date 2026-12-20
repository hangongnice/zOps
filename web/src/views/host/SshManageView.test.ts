import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { installElementPlus } from '@/plugins/element-plus'
import { takeResourceChat } from '@/utils/resourceChat'

const api = vi.hoisted(() => ({
  listHosts: vi.fn(), getSshManagementState: vi.fn(), operateSshService: vi.fn(), updateSshSetting: vi.fn(),
  getSshConfig: vi.fn(), saveSshConfig: vi.fn(), listSshKeys: vi.fn(), createSshKey: vi.fn(), deleteSshKey: vi.fn(),
  getSshPrivateKey: vi.fn(), getSshAuthorizedKeys: vi.fn(), saveSshAuthorizedKeys: vi.fn(),
  listSshSessions: vi.fn(), disconnectSshSession: vi.fn(), getHostLogsParsed: vi.fn(),
  confirm: vi.fn(), success: vi.fn(), error: vi.fn(),
  push: vi.fn(),
}))
vi.mock('vue-router',async original => ({...await original<typeof import('vue-router')>(), useRouter:()=>({push:api.push})}))
vi.mock('@/api/host', () => ({ listHosts: api.listHosts }))
vi.mock('@/api/sshd', () => api)
vi.mock('@/api/hostlog', () => ({ getHostLogsParsed: api.getHostLogsParsed }))
vi.mock('@/plugins/element-plus', async original => ({
  ...await original<typeof import('@/plugins/element-plus')>(),
  ElMessage: { success: api.success, error: api.error }, ElMessageBox: { confirm: api.confirm },
}))
import SshManageView from '@/views/host/SshManageView.vue'

const state = { active: 'active', enabled: 'enabled', user: 'root', config: Object.entries({
  port: '22', listenaddress: '0.0.0.0:22', permitrootlogin: 'yes',
  passwordauthentication: 'yes', pubkeyauthentication: 'yes', usedns: 'no',
}).map(([key, value]) => ({ key, value })) }
const session = { user: 'ops', terminal: 'pts/1', address: '192.0.2.1', loginTime: '2026-11-16 12:00', pid: 123, identity: '98765' }
let wrapper: VueWrapper
async function render(link?: string) {
  const {createRouter, createMemoryHistory} = await import('vue-router')
  const router = createRouter({history:createMemoryHistory(), routes:[{path:'/ssh-management',name:'ssh-management',component:SshManageView}]})
  if (link) await router.push(link)
  wrapper = mount(SshManageView, { global: {
    plugins: [{ install: installElementPlus }, ...(link ? [router] : [])], stubs: { teleport: true, RouterLink: true,
      ElSelect: { name: 'ElSelect', props: ['modelValue'], emits: ['change'], template: '<div><slot /></div>' }, ElOption: true },
  } })
  await flushPromises()
  return router
}
async function click(label: string) {
  await wrapper.findAll('button').find(button => button.text() === label)!.trigger('click')
  await flushPromises()
}
beforeEach(() => {
  vi.clearAllMocks()
  api.listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: 'Debian 13' }, { id: 2, name: '第二台主机' }] })
  api.getSshManagementState.mockResolvedValue({ code: 0, data: state })
  api.operateSshService.mockResolvedValue({ code: 0, data: { scheduled: true } })
  api.updateSshSetting.mockResolvedValue({ code: 0, data: { needsReload: true } })
  api.getSshConfig.mockResolvedValue({ code: 0, data: { content: 'Port 22\n', revision: 'a'.repeat(64) } })
  api.saveSshConfig.mockResolvedValue({ code: 0, data: { needsReload: true } })
  api.listSshKeys.mockResolvedValue({ code: 0, data: { user: 'root', items: [] } })
  api.getSshAuthorizedKeys.mockResolvedValue({ code: 0, data: { content: '', revision: 'b'.repeat(64), user: 'root' } })
  api.listSshSessions.mockResolvedValue({ code: 0, data: { items: [session] } })
  api.disconnectSshSession.mockResolvedValue({ code: 0, data: { submitted: true } })
  api.getHostLogsParsed.mockResolvedValue({ code: 0, data: { items: [{ time: '12:00', service: 'sshd', message: 'Accepted publickey' }] } })
  api.confirm.mockResolvedValue('confirm')
})
afterEach(() => wrapper?.unmount())

describe('SSH 控制台配置与操作', () => {
  it('顶层分区与卡片按钮分层，初次访问不写入或提前读取密钥', async () => {
    await render()
    expect(wrapper.findAll('.p-tabs .p-tab').map(button => button.text())).toEqual(['配置', '会话', '登录日志'])
    expect(wrapper.findAll('.p-card-leading button').map(button => button.text())).toEqual(['基础配置', '全部配置', '密钥信息', '授权密钥'])
    expect(wrapper.findAll('.ssh-setting-row')).toHaveLength(6)
    expect(wrapper.get('[aria-label="SSH 服务状态"]').text()).not.toMatch(/SSH/)
    expect(wrapper.findAll('.config-group h2').map(h => h.text())).toEqual(['连接设置','身份认证'])
    expect(api.operateSshService).not.toHaveBeenCalled()
    expect(api.listSshKeys).not.toHaveBeenCalled()
  })

  it('主机凭据不可用时保留原来的修复入口', async () => {
    api.getSshManagementState.mockRejectedValueOnce(new Error('这台主机没有可用的登录口令'))
    await render()
    expect(wrapper.get('.cred-alert').text()).toContain('去主机管理修改')
    expect(wrapper.find('.ssh-base-form').exists()).toBe(false)
  })
  it('AI 核对只预填选定配置项，不拉取密钥、配置文件或登录记录', async () => {
    await render()
    await click('AI 核对配置')
    const draft=takeResourceChat(api.push.mock.calls[0]![0].query.resource)
    expect(draft).toMatchObject({target:{hostId:1},start:false})
    expect(draft?.prompt).toContain('密码认证')
    expect(api.getSshConfig).not.toHaveBeenCalled()
    expect(api.listSshKeys).not.toHaveBeenCalled()
    expect(api.getSshPrivateKey).not.toHaveBeenCalled()
    expect(api.getHostLogsParsed).not.toHaveBeenCalled()
  })

  it('取消关闭 SSH 不调用接口，确认后仅显示已提交', async () => {
    await render()
    api.confirm.mockRejectedValueOnce('cancel')
    await click('关闭')
    expect(api.operateSshService).not.toHaveBeenCalled()
    await click('关闭')
    expect(api.operateSshService).toHaveBeenCalledExactlyOnceWith(1, 'stop')
    expect(wrapper.get('[aria-label="SSH 服务状态"]').text()).toContain('已提交关闭')
    expect(api.success).not.toHaveBeenCalledWith('关闭成功')
  })

  it('端口编辑只提交当前字段，并保留独立重载动作', async () => {
    await render()
    await click('设置')
    await wrapper.get('.el-dialog input[aria-label="连接端口"]').setValue('2222')
    await click('保存')
    expect(api.updateSshSetting).toHaveBeenCalledExactlyOnceWith(1, 'port', '2222')
    expect(api.operateSshService).not.toHaveBeenCalled()
    expect(wrapper.get('.ssh-service-operations').text()).toContain('重载')
  })

  it('密码开关经过确认，取消时取值不变', async () => {
    await render()
    api.confirm.mockRejectedValueOnce('cancel')
    await wrapper.get('[role="switch"][aria-label="密码认证"]').trigger('click')
    await flushPromises()
    expect(api.updateSshSetting).not.toHaveBeenCalled()
    expect(wrapper.get('[role="switch"][aria-label="密码认证"]').attributes('aria-checked')).toBe('true')
  })

  it('全部配置保存携带原版本，服务端冲突原文保留', async () => {
    await render()
    await click('全部配置')
    await wrapper.get('textarea').setValue('Port 2222\n')
    api.saveSshConfig.mockRejectedValueOnce(new Error('配置已被其他操作修改，请重新读取后再保存'))
    await click('保存')
    expect(api.saveSshConfig).toHaveBeenCalledExactlyOnceWith(1, { content: 'Port 2222\n', revision: 'a'.repeat(64) })
    expect(api.error).toHaveBeenCalledWith('配置已被其他操作修改，请重新读取后再保存')
    expect((wrapper.get('textarea').element as HTMLTextAreaElement).value).toBe('Port 2222\n')
  })

  it('授权密钥读取失败时不能保存空内容', async () => {
    api.getSshAuthorizedKeys.mockRejectedValueOnce(new Error('无权读取 authorized_keys'))
    await render()
    await click('授权密钥')
    expect(wrapper.get('.el-dialog').text()).toContain('无权读取 authorized_keys')
    expect(wrapper.get('.el-dialog__footer .el-button--primary').attributes('disabled')).toBeDefined()
    expect(api.saveSshAuthorizedKeys).not.toHaveBeenCalled()
  })

  it('会话断开带进程身份，登录日志按 SSH 类型读取', async () => {
    await render()
    await click('会话')
    await click('断开')
    expect(api.disconnectSshSession).toHaveBeenCalledExactlyOnceWith(1, session)
    await click('登录日志')
    expect(api.getHostLogsParsed).toHaveBeenCalledExactlyOnceWith(1, { type: 'ssh', lines: 200 })
    expect(wrapper.text()).toContain('Accepted publickey')
  })

  it('切换主机后旧配置响应不能回填新主机', async () => {
    let resolve!: (value: unknown) => void
    api.getSshConfig.mockReturnValueOnce(new Promise(done => { resolve = done }))
    await render()
    await click('全部配置')
    await wrapper.get('select[aria-label="选择目标主机"]').setValue('2')
    await flushPromises()
    resolve({ code: 0, data: { content: '旧主机的秘密配置', revision: 'a'.repeat(64) } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('旧主机的秘密配置')
    expect(api.getSshManagementState).toHaveBeenLastCalledWith(2)
  })

  it('团队共享主机普通成员进入只读模式，隐藏配置修改、私钥导出与授权密钥保存', async () => {
    api.listHosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: '共享主机', teamId: 9, canManage: false }] })
    api.listSshKeys.mockResolvedValue({ code: 0, data: { user: 'root', items: [{ name: 'aiops-deploy', algorithm: 'ed25519', fingerprint: 'fp', publicKey: 'ssh-ed25519 AAA', managed: true }] } })
    await render()
    expect(wrapper.get('.ssh-readonly-banner').text()).toContain('仅团队管理员可修改')
    expect(wrapper.find('.ssh-service-operations').exists()).toBe(false)
    expect(wrapper.find('button[aria-label="设置连接端口"]').exists()).toBe(false)
    await click('密钥信息')
    expect(wrapper.findAll('button').some(b => b.text() === '创建')).toBe(false)
    expect(wrapper.findAll('button').some(b => b.text() === '私钥')).toBe(false)
    expect(wrapper.findAll('button').some(b => b.text() === '删除')).toBe(false)
    await click('授权密钥')
    expect(wrapper.find('.el-dialog__footer .el-button--primary').exists()).toBe(false)
    expect(api.saveSshAuthorizedKeys).not.toHaveBeenCalled()
    expect(api.getSshPrivateKey).not.toHaveBeenCalled()
  })
})

it('SSH 路由切换后旧确认失效，无效目标不读任何主机', async () => {
  const router = await render('/ssh-management?host=2')
  expect(api.getSshManagementState).toHaveBeenCalledExactlyOnceWith(2)
  let accept!: () => void
  api.confirm.mockImplementationOnce(() => new Promise<void>(resolve => { accept = resolve }))
  await click('关闭')
  await router.push('/ssh-management?host=99')
  await flushPromises()
  accept()
  await flushPromises()
  expect(api.operateSshService).not.toHaveBeenCalled()
  expect(api.getSshManagementState).toHaveBeenCalledTimes(1)
  await router.push('/ssh-management?hostId=1')
  await flushPromises()
  expect(api.getSshManagementState).toHaveBeenLastCalledWith(1)
})

import { describe, expect, it, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { ref } from 'vue'
const api = vi.hoisted(() => ({ get: vi.fn(), configure: vi.fn(), create: vi.fn(), restore: vi.fn(), retry: vi.fn(), acknowledge: vi.fn(), remove: vi.fn(), browse: vi.fn(), confirm: vi.fn(), message: vi.fn() }))
vi.mock('@/api/fileVersion', () => ({ getFileVersions: api.get, setFileVersionPolicy: api.configure, createFileVersion: api.create, restoreFileVersion: api.restore, retryFileRestoreAudit: api.retry, acknowledgeFileRestore: api.acknowledge, deleteFileVersion: api.remove }))
vi.mock('@/api/fileTransfer', () => ({ listHostFiles: api.browse }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { success: api.message }, ElMessageBox: { confirm: api.confirm } }))
vi.mock('@/composables/useHostSelector', () => ({ useHostSelector: (load: () => Promise<void>) => {
  const host = { id: 1, name: 'test' }
  void Promise.resolve().then(load)
  return { hosts: ref([host]), hostId: ref(1), currentHost: ref(host), hostsLoading: ref(false), hostsError: ref(''), selectHost: vi.fn(), reloadHosts: vi.fn() }
} }))
import FileVersionView from '@/views/agent/FileVersionView.vue'
const version = { id: 'one', createdAt: '2026-11-17T00:00:00Z', operator: 'tester', source: 'AI', note: 'AI 变更前', paths: ['/opt/test'], files: 1, bytes: 5, missing: [] }
function mountView() {
  return mount(FileVersionView, { global: {
    directives: { loading: () => {} },
    stubs: {
      ElDialog: { props: ['modelValue'], template: '<div v-if="modelValue"><slot /><slot name="footer" /></div>' },
      ElInput: { props: ['modelValue'], template: '<textarea :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
      ElSwitch: { props: ['modelValue'], template: '<input type="checkbox" :checked="modelValue" @change="$emit(\'update:modelValue\', $event.target.checked)" />' },
    },
  } })
}
beforeEach(() => {
  vi.resetAllMocks()
  api.get.mockResolvedValue({ code: 0, data: { canWrite: true, policy: { enabled: true, paths: ['/opt/test'] }, versions: [version] } })
})
describe('文件版本恢复', () => {
  it('取消恢复时不发送变更请求', async () => {
    api.confirm.mockRejectedValue('cancel')
    const wrapper = mountView(); await flushPromises()
    await wrapper.findAll('el-button').find(button => button.text() === '恢复文件')!.trigger('click'); await flushPromises()
    expect(api.restore).not.toHaveBeenCalled(); wrapper.unmount()
  })
  it('恢复失败显示服务端错误，不宣称恢复成功', async () => {
    api.confirm.mockResolvedValue('confirm')
    api.restore.mockResolvedValue({ code: 409, message: '版本副本校验失败，不能恢复' })
    const wrapper = mountView(); await flushPromises()
    await wrapper.findAll('el-button').find(button => button.text() === '恢复文件')!.trigger('click'); await flushPromises()
    expect(api.restore).toHaveBeenCalledWith(1, 'one')
    expect(wrapper.findAll('el-alert').some(alert => alert.attributes('title')?.includes('校验失败'))).toBe(true)
    expect(api.message).not.toHaveBeenCalled(); wrapper.unmount()
  })
  it('恢复超时提示结果未确认，不建议直接重试', async () => {
    api.confirm.mockResolvedValue('confirm')
    api.restore.mockRejectedValue(new Error('请求超时，请稍后重试'))
    const wrapper = mountView(); await flushPromises()
    await wrapper.findAll('el-button').find(button => button.text() === '恢复文件')!.trigger('click'); await flushPromises()
    expect(wrapper.findAll('el-alert').some(alert => alert.attributes('title')?.includes('恢复结果未确认'))).toBe(true)
    expect(api.message).not.toHaveBeenCalled(); wrapper.unmount()
  })
  it('恢复确认后审计失败只允许补记', async () => {
    const state = { canWrite: true, policy: { enabled: true, paths: ['/opt/test'] }, versions: [version] }
    api.get.mockResolvedValueOnce({ code: 0, data: state })
      .mockResolvedValueOnce({ code: 0, data: { ...state, pendingRestoreAuditId: version.id } })
      .mockResolvedValueOnce({ code: 0, data: state })
    api.confirm.mockResolvedValue('confirm')
    api.restore.mockResolvedValue({ code: 0, message: '文件已恢复，恢复审计待补记', data: version })
    api.retry.mockResolvedValue({ code: 0, message: 'ok' })
    const wrapper = mountView(); await flushPromises()
    const find = (label: string) => wrapper.findAll('el-button').find(button => button.text() === label)!
    await find('恢复文件').trigger('click'); await flushPromises()
    expect(api.message).toHaveBeenCalledWith('文件已恢复，恢复审计待补记')
    expect(find('恢复文件').attributes('disabled')).toBe('true')
    await find('补记审计').trigger('click'); await flushPromises()
    expect(api.retry).toHaveBeenCalledWith(1, version.id)
    expect(api.restore).toHaveBeenCalledTimes(1)
    expect(find('恢复文件').attributes('disabled')).toBe('false')
    wrapper.unmount()
  })
  it('坏归档显示状态并禁止恢复和导出', async () => {
    api.get.mockResolvedValue({ code: 0, data: { canWrite: true, policy: { enabled: true, paths: ['/opt/test'] }, versions: [version], versionStatuses: { one: 'DAMAGED_ARCHIVE' } } })
    const wrapper = mountView(); await flushPromises()
    expect(wrapper.text()).toContain('归档校验失败')
    expect(wrapper.findAll('el-button').find(button => button.text() === '恢复文件')!.attributes()).toHaveProperty('disabled')
    expect(wrapper.findAll('el-button').find(button => button.text() === '导出')!.attributes()).toHaveProperty('disabled')
    wrapper.unmount()
  })
})

it('首次配置能从主机目录选路径，启用时提交并展示返回的首份备份', async () => {
  api.get.mockResolvedValue({ code: 0, data: { canWrite: true, policy: { enabled: false, paths: [] }, versions: [] } })
  api.browse.mockResolvedValueOnce({ code: 0, data: [{ name: 'etc', dir: true }] })
    .mockResolvedValueOnce({ code: 0, data: [{ name: 'hosts', dir: false }] })
  api.configure.mockResolvedValue({ code: 0, data: { canWrite: true, policy: { enabled: true, paths: ['/etc/hosts'] }, versions: [{ ...version, source: 'BASELINE', paths: ['/etc/hosts'] }] } })
  const wrapper = mountView(); await flushPromises()
  const click = (label: string) => wrapper.findAll('el-button').find(button => button.text() === label)!.trigger('click')
  await click('添加备份路径')
  await flushPromises()
  await wrapper.get('.dir-name').trigger('click'); await flushPromises()
  await wrapper.get('[aria-label="选择文件 hosts"]').trigger('click')
  await wrapper.get('input[type="checkbox"]').setValue(true)
  expect(wrapper.text()).toContain('保存设置并备份')
  await wrapper.get('form').trigger('submit'); await flushPromises()
  expect(api.configure).toHaveBeenCalledWith(1, { enabled: true, paths: ['/etc/hosts'] })
  expect(api.get).toHaveBeenCalledTimes(1)
  expect(wrapper.text()).toContain('自动备份基线')
  wrapper.unmount()
})

it('路径重叠和服务端拒绝都留在设置表单内', async () => {
  api.configure.mockResolvedValue({ code: 400, message: '不能备份敏感路径' })
  const wrapper = mountView(); await flushPromises()
  await wrapper.findAll('el-button').find(button => button.text() === '编辑备份设置')!.trigger('click')
  await wrapper.get('.picker-tabs button:nth-child(2)').trigger('click')
  const input = wrapper.get('textarea')
  await input.setValue('/opt/test\n/opt//test/config')
  await wrapper.get('form').trigger('submit')
  expect(wrapper.get('#file-version-policy-error').text()).toContain('路径重复')
  expect(api.configure).not.toHaveBeenCalled()
  await input.setValue('/etc/shadow')
  await wrapper.get('form').trigger('submit'); await flushPromises()
  expect(wrapper.get('#file-version-policy-error').text()).toBe('不能备份敏感路径')
  expect(input.element.value).toBe('/etc/shadow')
  wrapper.unmount()
})

it('不能整目录备份的项目仍可浏览，基线失败保留选择并可逐项移除', async () => {
  api.get.mockResolvedValue({code:0,data:{canWrite:true,policy:{enabled:false,paths:[]},versions:[]}})
  api.browse.mockResolvedValueOnce({code:0,data:[{name:'etc',dir:true,backupIssue:'不能保护整个 /etc'}]})
    .mockResolvedValueOnce({code:0,data:[{name:'nginx',dir:true}]})
  api.configure.mockResolvedValue({code:409,message:'保护范围内无可备份的文件'})
  const w=mountView(); await flushPromises()
  await w.findAll('el-button').find(b=>b.text()==='添加备份路径')!.trigger('click'); await flushPromises()
  expect(w.get('[aria-label="选择目录 etc"]').attributes()).toHaveProperty('disabled')
  await w.get('.dir-name').trigger('click'); await flushPromises()
  await w.get('[aria-label="选择目录 nginx"]').trigger('click')
  await w.get('input[type=checkbox]').setValue(true)
  await w.get('form').trigger('submit'); await flushPromises()
  expect(w.get('#file-version-policy-error').text()).toContain('设置未保存')
  expect(w.get('.picked').text()).toContain('/etc/nginx')
  await w.get('[aria-label="移除 /etc/nginx"]').trigger('click')
  expect(w.get('.picked').text()).toContain('0 / 8')
  w.unmount()
})

it('从自动备份入口预选开关，未选路径前无法提交', async () => {
  api.get.mockResolvedValue({ code: 0, data: { canWrite: true, policy: { enabled:false, paths:[] }, versions:[] } })
  api.browse.mockResolvedValue({code:0,data:[]})
  const w = mountView()
  await flushPromises()
  await w.findAll('el-button').find(b => b.text() === '开启自动备份')!.trigger('click')
  expect(w.get<HTMLInputElement>('input[type=checkbox]').element.checked).toBe(true)
  await w.get('form').trigger('submit')
  await flushPromises()
  expect(w.text()).toContain('请先添加至少一个备份路径')
  expect(api.configure).not.toHaveBeenCalled()
  w.unmount()
})

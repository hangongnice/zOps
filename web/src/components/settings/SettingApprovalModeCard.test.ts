import { defineComponent, h } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import SettingApprovalModeCard from './SettingApprovalModeCard.vue'
import { useSettingsApprovalMode } from '@/composables/useSettingsApprovalMode'

const api = vi.hoisted(() => ({
  checkFileProtection: vi.fn(), getMySetting: vi.fn(), updateMyApprovalMode: vi.fn(),
  submitFullAutoAccessRequest: vi.fn(), cancelFullAutoAccessRequest: vi.fn(),
  confirm: vi.fn(), prompt: vi.fn(), error: vi.fn(), success: vi.fn(),
}))
vi.mock('@/api/setting', () => api)
vi.mock('@/plugins/element-plus', () => ({
  ElMessageBox: { confirm: api.confirm, prompt: api.prompt },
  ElMessage: { error: api.error, success: api.success },
}))

const approvalModes = [
  { value: 'default', label: '默认', desc: '常规变更', risk: '低', recommended: 'true' },
  { value: 'plan', label: '只读规划', desc: '只读', risk: '低' },
  { value: 'dontAsk', label: '不打扰', desc: '不弹窗', risk: '中' },
  { value: 'auto', label: '自动 + AI 自审', desc: '评估风险', risk: '中' },
  { value: 'fullAuto', label: '全自动完全放行', desc: '无需确认', risk: '极高' },
]
const settings = { approvalMode: 'default', approvalModes }
beforeEach(() => {
  vi.resetAllMocks()
  api.checkFileProtection.mockResolvedValue({ code: 0, data: { ready: true } })
  api.getMySetting.mockResolvedValue({ code: 0, data: settings })
})

function mountCard(reloadTwice = false) {
  return mount(defineComponent({
    setup() {
      const approval = useSettingsApprovalMode()
      void approval.reloadMyMode()
      if (reloadTwice) void approval.reloadMyMode()
      return () => h(SettingApprovalModeCard, { approval })
    },
  }), { global: { stubs: { MdContent: true } } })
}

it('取消自动模式、服务端拒绝或收紧模式后均按实际生效值选择', async () => {
  const w = mountCard()
  await flushPromises()
  api.confirm.mockRejectedValueOnce('cancel')
  await w.get('#policy-auto').setValue(true)
  await flushPromises()
  expect(api.updateMyApprovalMode).not.toHaveBeenCalled()
  expect(w.get<HTMLInputElement>('#policy-default').element.checked).toBe(true)
  api.updateMyApprovalMode.mockResolvedValueOnce({ code: 403, message: '无此权限' })
  await w.get('#policy-plan').setValue(true)
  await flushPromises()
  expect(api.error).toHaveBeenCalledWith('无此权限')
  expect(w.get<HTMLInputElement>('#policy-default').element.checked).toBe(true)
  api.confirm.mockResolvedValueOnce('confirm')
  api.updateMyApprovalMode.mockResolvedValueOnce({ code: 0, data: { ...settings, approvalMode: 'plan' } })
  await w.get('#policy-auto').setValue(true)
  await flushPromises()
  expect(api.updateMyApprovalMode).toHaveBeenLastCalledWith('auto')
  expect(w.get<HTMLInputElement>('#policy-plan').element.checked).toBe(true)
  expect(w.get('.selected b').text()).toBe('只读规划')
  w.unmount()
})

it('审批清单首次尚在读取时重复进入仅发一次请求', async () => {
  let finish!: (r: unknown) => void
  api.getMySetting.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  const w = mountCard(true)
  expect(api.getMySetting).toHaveBeenCalledTimes(1)
  expect(w.get('[role="status"]').text()).toContain('正在读取审批模式')
  finish({ code: 0, data: { approvalMode: 'plan', approvalModes: [approvalModes[1]] } })
  await flushPromises()
  expect(w.get<HTMLInputElement>('#policy-plan').element.checked).toBe(true)
  expect(w.findAll('input')).toHaveLength(1)
  w.unmount()
})

it('读取出错时可以重试，恢复后显示风险等级和场景限制', async () => {
  api.getMySetting.mockResolvedValueOnce({ code: 503, message: '暂时无法连接' })
  const w = mountCard()
  await flushPromises()
  expect(w.get('[role="alert"]').text()).toContain('暂时无法连接')
  expect(w.find('fieldset').exists()).toBe(false)
  await w.get('button').trigger('click')
  await flushPromises()
  expect(w.text()).toContain('排查会话只读')
  expect(w.text()).toContain('永不执行')
  expect(w.findAll('.risk').map(tag => tag.text())).toEqual(['低风险', '低风险', '中风险', '中风险', '极高风险'])
  expect(w.get('#policy-write-fullAuto').text()).toContain('危险变更')
  expect(w.get('#policy-rules-fullAuto').text()).toContain('「文件版本」自动保护')
  expect(w.get('#policy-fullAuto').attributes('aria-describedby')).toContain('policy-risk-fullAuto')
  expect(w.get('#policy-rules-dontAsk').text()).toContain('直接拒绝')
  w.unmount()
})

it('保存过程中保留原来的选中项并锁定选择，服务端确认后再更新', async () => {
  let finish!: (r: unknown) => void
  api.updateMyApprovalMode.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  const w = mountCard()
  await flushPromises()
  await w.get('#policy-plan').setValue(true)
  expect(w.get('[role="status"]').text()).toContain('正在保存')
  expect(w.get<HTMLFieldSetElement>('fieldset').element.disabled).toBe(true)
  expect(w.get<HTMLInputElement>('#policy-default').element.checked).toBe(true)
  expect(w.get<HTMLInputElement>('#policy-plan').element.checked).toBe(false)
  finish({ code: 0, data: { ...settings, approvalMode: 'plan' } })
  await flushPromises()
  expect(w.get<HTMLFieldSetElement>('fieldset').element.disabled).toBe(false)
  expect(w.get('.selected b').text()).toBe('只读规划')
  expect(w.get('[role="status"]').text()).toContain('选择后自动保存')
  w.unmount()
})

it('团队版申请、撤回全自动权限时不修改审批模式，等权限刷新后再允许操作', async () => {
  const access = { personalMode: false, teamEnabled: true, allowed: false }
  const pendingRequest = { id: 12, reason: '测试' }
  let refresh!: (r: unknown) => void
  api.getMySetting
    .mockResolvedValueOnce({ code: 0, data: { ...settings, fullAutoAccess: access } })
    .mockImplementationOnce(() => new Promise(resolve => { refresh = resolve }))
    .mockResolvedValueOnce({ code: 0, data: { ...settings, fullAutoAccess: access } })
  api.prompt.mockResolvedValueOnce({ value: '测试' })
  api.submitFullAutoAccessRequest.mockResolvedValueOnce({ code: 0 })
  api.confirm.mockResolvedValueOnce('confirm')
  api.cancelFullAutoAccessRequest.mockResolvedValueOnce({ code: 0 })
  const w = mountCard()
  await flushPromises()
  expect(w.get('#policy-note-fullAuto').text()).toBe('需管理员审批')
  await w.get('#policy-fullAuto').setValue(true)
  await flushPromises()
  expect(api.submitFullAutoAccessRequest).toHaveBeenCalledWith('测试')
  expect(w.get<HTMLFieldSetElement>('fieldset').element.disabled).toBe(true)
  refresh({ code: 0, data: { ...settings, fullAutoAccess: { ...access, pendingRequest } } })
  await flushPromises()
  expect(w.get('#policy-note-fullAuto').text()).toBe('审批中')
  await w.get('#policy-fullAuto').setValue(true)
  await flushPromises()
  expect(api.cancelFullAutoAccessRequest).toHaveBeenCalledWith(12)
  expect(w.get('#policy-note-fullAuto').text()).toBe('需管理员审批')
  expect(api.updateMyApprovalMode).not.toHaveBeenCalled()
  expect(w.get<HTMLInputElement>('#policy-default').element.checked).toBe(true)
  w.unmount()
})

it('已有全自动权限仍要确认风险，取消后保持原模式', async () => {
  api.getMySetting.mockResolvedValueOnce({
    code: 0, data: { ...settings, fullAutoAccess: { personalMode: true, allowed: true } },
  })
  api.confirm.mockRejectedValueOnce('cancel')
  const w = mountCard()
  await flushPromises()
  await w.get('#policy-fullAuto').setValue(true)
  await flushPromises()
  expect(api.confirm.mock.calls[0]?.[0]).toContain('文件版本')
  expect(api.updateMyApprovalMode).not.toHaveBeenCalled()
  expect(w.get<HTMLInputElement>('#policy-default').element.checked).toBe(true)
  w.unmount()
})

it('没有自动备份时保留原选择，不显示放行确认也不发送保存请求', async () => {
  api.checkFileProtection.mockResolvedValueOnce({ code: 0, data: { ready: false, hostId: 4, message: '主机未备份' } })
  const w = mountCard()
  await flushPromises()
  await w.get('#policy-fullAuto').setValue(true)
  await flushPromises()
  expect(w.text()).toContain('主机未备份')
  expect(w.get<HTMLInputElement>('#policy-default').element.checked).toBe(true)
  expect(api.confirm).not.toHaveBeenCalled()
  expect(api.updateMyApprovalMode).not.toHaveBeenCalled()
  w.unmount()
})

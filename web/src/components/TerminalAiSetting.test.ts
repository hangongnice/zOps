import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const api = vi.hoisted(() => ({ load: vi.fn(), save: vi.fn(), error: vi.fn(), success: vi.fn() }))
vi.mock('@/api/terminal', () => ({ getTerminalAiSettings: api.load, saveTerminalAiSettings: api.save }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { error: api.error, success: api.success } }))
import TerminalAiSetting from './TerminalAiSetting.vue'

const data = { enabled: true, prefix: '@ai', riskCommands: ['example'], defaultRiskCommands: ['default'], prefixes: ['@ai'] }
const stubs = {
  ElDialog: { template: '<div><slot /><slot name="footer" /></div>' },
  ElForm: { template: '<div><slot /></div>' },
  ElFormItem: { template: '<div><slot name="label" /><slot /></div>' },
  ElSwitch: { props: ['disabled'], template: '<input type="checkbox" :disabled="disabled">' },
  ElSelect: { props: ['disabled'], template: '<select :disabled="disabled"><slot /></select>' },
  ElOption: true,
  ElButton: { props: ['disabled'], template: '<button :disabled="disabled"><slot /></button>' },
}
async function openWith(canEdit: boolean) {
  api.load.mockResolvedValue({ code: 0, data: { ...data, canEdit } })
  const wrapper = mount(TerminalAiSetting, { props: { modelValue: false }, global: { stubs, directives: { loading: () => {} } } })
  await wrapper.setProps({ modelValue: true }); await flushPromises()
  return wrapper
}

beforeEach(() => vi.resetAllMocks())

describe('终端 AI 共享设置', () => {
  it('普通账号可读取但不能编辑或保存', async () => {
    const w = await openWith(false)
    expect((w.get('textarea').element as HTMLTextAreaElement).value).toBe('example')
    expect(w.get('textarea').attributes('readonly')).toBeDefined()
    expect(w.get('select').attributes('disabled')).toBeDefined()
    expect(w.text()).not.toContain('确认')
    expect(api.save).not.toHaveBeenCalled()
    w.unmount()
  })
  it('可信账号可以编辑保存', async () => {
    const w = await openWith(true)
    api.save.mockResolvedValue({ code: 0, data: { ...data, canEdit: true } })
    await w.get('textarea').setValue('new-risk')
    await w.findAll('button').find(button => button.text() === '确认')!.trigger('click')
    await flushPromises()
    expect(api.save).toHaveBeenCalledWith({ enabled: true, prefix: '@ai', riskCommands: ['new-risk'] })
    w.unmount()
  })
  it('重新打开时读取失败不会沿用上次的写权限', async () => {
    const w = await openWith(true)
    await w.setProps({ modelValue: false })
    api.load.mockRejectedValueOnce(new Error('网络错误'))
    await w.setProps({ modelValue: true }); await flushPromises()
    expect(w.text()).not.toContain('确认')
    expect(w.get('textarea').attributes('readonly')).toBeDefined()
    expect(api.save).not.toHaveBeenCalled()
    w.unmount()
  })
})

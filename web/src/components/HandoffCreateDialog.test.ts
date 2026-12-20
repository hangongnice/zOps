import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const api = vi.hoisted(() => ({ options: vi.fn(), create: vi.fn(), success: vi.fn(), error: vi.fn(), warning: vi.fn() }))
vi.mock('@/api/handoff', () => ({ handoffOptions: api.options, createHandoff: api.create }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { success: api.success, error: api.error, warning: api.warning } }))

import HandoffCreateDialog from './HandoffCreateDialog.vue'

const stubs = {
  ElDialog: { props: ['modelValue'], template: '<section v-if="modelValue"><slot /><slot name="footer" /></section>' },
  ElButton: { props: ['disabled'], emits: ['click'], template: '<button :disabled="disabled" @click="$emit(\'click\')"><slot /></button>' },
  ElSelect: { template: '<div><slot /></div>' }, ElOption: true,
  ElInput: { props: ['modelValue'], emits: ['update:modelValue'], template: '<textarea :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
}

beforeEach(() => {
  vi.clearAllMocks()
  api.options.mockResolvedValue({ code: 0, data: {
    hostName: '主机甲', rootCause: '磁盘不足', recipients: [{ id: 2, username: 'bob', nickname: null }],
    evidence: [{ callId: 'call-1', command: 'df -h', stdout: '99%', stderr: '' }],
  } })
  api.create.mockResolvedValue({ code: 0, data: { id: 8 } })
})

describe('诊断交接', () => {
  it('提交报告和证据标识，不提交浏览器中的证据正文', async () => {
    const wrapper = mount(HandoffCreateDialog, { props: { modelValue: true, sessionId: 4, reportId: 9 }, global: { stubs } })
    await flushPromises()
    expect(wrapper.text()).toContain('模型推断，未独立核实')
    await wrapper.get('input[type=checkbox]').setValue(true)
    await wrapper.get('textarea').setValue('检查剩余空间')
    ;(wrapper.vm as unknown as { recipientId: number }).recipientId = 2
    await wrapper.findAll('button').find((button) => button.text() === '交接')!.trigger('click')
    await flushPromises()
    expect(api.create).toHaveBeenCalledWith({ sessionId: 4, reportId: 9, recipientId: 2,
      evidenceCallIds: ['call-1'], nextStep: '检查剩余空间' })
    expect(JSON.stringify(api.create.mock.calls)).not.toContain('99%')
    wrapper.unmount()
  })
})

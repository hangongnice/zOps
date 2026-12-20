import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const api = vi.hoisted(() => ({
  updateSetting: vi.fn(),
  confirm: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
}))

vi.mock('@/api/setting', () => ({ updateSetting: api.updateSetting }))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { success: api.success, error: api.error },
  ElMessageBox: { confirm: api.confirm },
}))

import SettingGlobalApprovalCard from './SettingGlobalApprovalCard.vue'

const MODES = [
  { value: 'default', label: '默认', desc: '默认模式', risk: '低', recommended: 'true' },
  { value: 'plan', label: '只读规划', desc: '只读', risk: '低', recommended: 'false' },
  { value: 'dontAsk', label: '不打扰', desc: '预放行', risk: '中', recommended: 'false' },
  { value: 'auto', label: '自动 + AI 自审', desc: 'AI 自审', risk: '中', recommended: 'false' },
  { value: 'fullAuto', label: '全自动完全放行', desc: '跳过自审与弹窗', risk: '极高', recommended: 'false' },
]

describe('SettingGlobalApprovalCard · 全自动完全放行模式', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    api.updateSetting.mockResolvedValue({ code: 0, data: {} })
  })

  it('展示全自动完全放行选项与极高风险标识，确认后提交保存', async () => {
    api.confirm.mockResolvedValueOnce('confirm')
    const wrapper = mount(SettingGlobalApprovalCard, {
      props: { modes: MODES, modelValue: 'default' },
      global: { stubs: { MdContent: { props: ['text'], template: '<div>{{ text }}</div>' } } },
    })

    expect(wrapper.text()).toContain('全自动完全放行')
    expect(wrapper.text()).toContain('极高风险')

    const fullAutoRadio = wrapper.get('input[type="radio"][value="fullAuto"]')
    await fullAutoRadio.trigger('change')
    await flushPromises()

    expect(api.confirm).toHaveBeenCalledTimes(1)
    expect(api.updateSetting).toHaveBeenCalledWith({ approvalMode: 'fullAuto' })
    expect(wrapper.emitted('update:modelValue')).toEqual([['fullAuto']])
    wrapper.unmount()
  })

  it('取消确认时不会保存全自动模式', async () => {
    api.confirm.mockRejectedValueOnce('cancel')
    const wrapper = mount(SettingGlobalApprovalCard, {
      props: { modes: MODES, modelValue: 'default' },
      global: { stubs: { MdContent: { props: ['text'], template: '<div>{{ text }}</div>' } } },
    })

    await wrapper.get('input[type="radio"][value="fullAuto"]').trigger('change')
    await flushPromises()

    expect(api.updateSetting).not.toHaveBeenCalled()
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
    wrapper.unmount()
  })
})

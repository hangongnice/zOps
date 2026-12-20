import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'

const { saveMock } = vi.hoisted(() => ({
  saveMock: vi.fn(async () => ({ code: 0, data: { mode: 'enterprise', admin: true } })),
}))
vi.mock('@/api/system', () => ({ saveDeploymentMode: saveMock }))

import ModeSetupDialog from './ModeSetupDialog.vue'

const stubs = {
  ElDialog: {
    props: ['modelValue'],
    template: '<div v-if="modelValue" class="dlg"><slot name="header" /><slot /><slot name="footer" /></div>',
  },
  ElButton: {
    props: ['disabled'],
    template: '<button :disabled="disabled" @click="$emit(\'click\')"><slot /></button>',
  },
}

function mountDialog(open = true) {
  return mount(ModeSetupDialog, {
    props: { modelValue: open },
    global: { stubs },
  })
}

describe('首次登录选择运行模式', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('展示两种用途，未选时不能确认', () => {
    const wrapper = mountDialog()

    expect(wrapper.text()).toContain('个人用途')
    expect(wrapper.text()).toContain('企业用途')
    const confirm = wrapper.findAll('button').find((b) => b.text() === '确认')!
    expect(confirm.attributes('disabled')).toBeDefined()
  })

  it('选中企业用途后确认，调用接口并上报选择', async () => {
    const wrapper = mountDialog()

    await wrapper.findAll('.ms-card')[1].trigger('click')
    const confirm = wrapper.findAll('button').find((b) => b.text() === '确认')!
    expect(confirm.attributes('disabled')).toBeUndefined()

    await confirm.trigger('click')
    await Promise.resolve()

    expect(saveMock).toHaveBeenCalledWith('enterprise')
    expect(wrapper.emitted('chosen')?.[0]).toEqual(['enterprise'])
  })
})

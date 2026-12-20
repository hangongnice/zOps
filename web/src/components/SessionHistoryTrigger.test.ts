import { mount } from '@vue/test-utils'
import { computed, ref } from 'vue'
import { describe, expect, it, vi } from 'vitest'
import { sessionHistoryKey } from '@/composables/sessionHistory'
import SessionHistoryTrigger from './SessionHistoryTrigger.vue'

describe('历史会话入口', () => {
  it('不可用时不渲染入口', () => {
    const wrapper = mount(SessionHistoryTrigger, {
      global: { provide: { [sessionHistoryKey as symbol]: {
        enabled: computed(() => false), open: ref(false), count: ref(0), toggle: vi.fn(),
      } } },
    })
    expect(wrapper.find('button').exists()).toBe(false)
  })

  it('点击时传入真实锚点，并反映展开状态和数量', async () => {
    const open = ref(false)
    const toggle = vi.fn()
    const wrapper = mount(SessionHistoryTrigger, {
      global: { provide: { [sessionHistoryKey as symbol]: {
        enabled: computed(() => true), open, count: ref(3), toggle,
      } } },
    })
    const button = wrapper.get('button')
    expect(button.attributes('type')).toBe('button')
    expect(button.attributes('aria-expanded')).toBe('false')
    expect(button.text()).toContain('3')
    await button.trigger('click')
    expect(toggle).toHaveBeenCalledWith(wrapper.element)
    open.value = true
    await wrapper.vm.$nextTick()
    expect(button.attributes('aria-expanded')).toBe('true')
  })
})

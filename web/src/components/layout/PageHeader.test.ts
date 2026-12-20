import { mount } from '@vue/test-utils'
import { h } from 'vue'
import { expect, it, vi } from 'vitest'
import PageHeader from './PageHeader.vue'

it('移除功能介绍卡片后保留页面语义标题和可用操作', async () => {
  const action = vi.fn()
  const wrapper = mount(PageHeader, {
    props: { title: '主机管理', desc: '不应再出现在界面的功能介绍' },
    slots: { actions: () => h('button', { onClick: action }, '创建主机') },
  })
  expect(wrapper.get('h1').text()).toBe('主机管理')
  expect(wrapper.text()).not.toContain('不应再出现在界面的功能介绍')
  await wrapper.get('button').trigger('click')
  expect(action).toHaveBeenCalledOnce()
  wrapper.unmount()
})

import { describe, it, expect } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import HostTargetPicker from './HostTargetPicker.vue'

/**
 * 首次使用引导：没有主机时不能只显示一句“还没有接入任何主机”，
 * 主路径上必须有一个能直接去添加的入口。
 */
describe('HostTargetPicker', () => {
  it('菜单内部滚动保持展开，外部滚动才关闭', async () => {
    const wrapper = mount(HostTargetPicker, { attachTo: document.body,
      props: { hosts: [], hostId: null, allHosts: false }, global: { stubs: { Teleport: true } } })
    await wrapper.find('.host-tag').trigger('click')
    await flushPromises()
    wrapper.get('.tm').element.dispatchEvent(new Event('scroll'))
    await flushPromises()
    expect(wrapper.find('.tm').exists()).toBe(true)
    document.documentElement.dispatchEvent(new Event('scroll'))
    await flushPromises()
    expect(wrapper.find('.tm').exists()).toBe(false)
    wrapper.unmount()
  })
  it('没有主机时给出「去添加主机」入口', async () => {
    const wrapper = mount(HostTargetPicker, {
      props: { hosts: [], hostId: null, allHosts: false },
      global: { stubs: { Teleport: true } },
    })

    await wrapper.find('.host-tag').trigger('click')

    const add = wrapper.find('.tm-add')
    expect(add.exists(), '空态应有一个「去添加主机」按钮').toBe(true)

    await add.trigger('click')
    expect(wrapper.emitted('add-host')).toHaveLength(1)
  })

  it('有主机时不显示添加入口', async () => {
    const wrapper = mount(HostTargetPicker, {
      props: {
        hosts: [{
          id: 1,
          name: '云靶机A',
          host: 'a.example.com',
          port: 22,
          username: 'root',
          osDesc: null,
          hostKeyType: null,
          hostKeyFp: null,
          note: null,
          createdBy: 'admin',
          createdAt: '2026-10-17T00:00:00',
          updatedAt: '2026-10-17T00:00:00',
          env: null,
          room: null,
          tags: null,
          owner: null,
          specCpu: null,
          specMemMb: null,
          specDiskGb: null,
          expireAt: null,
          status: 'unknown',
          lastCheckAt: null,
          lastCheckError: null,
          teamId: null,
        }],
        hostId: 1,
        allHosts: false,
      },
      global: { stubs: { Teleport: true } },
    })

    await wrapper.find('.host-tag').trigger('click')

    expect(wrapper.find('.tm-add').exists()).toBe(false)
  })
})

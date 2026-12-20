import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import HostSelect from './HostSelect.vue'

const hosts = [
  { id: 1, name: 'Debian 12-1', host: '10.0.0.1', status: 'online' },
  { id: 2, name: 'Debian 12-2', host: '10.0.0.2', status: 'offline' },
]

describe('HostSelect', () => {
  it('展示统一主机下拉并按选中主机切换状态点与回传数值 ID', async () => {
    const w = mount(HostSelect, {
      props: { modelValue: 1, hosts, showHostIp: true },
    })
    expect(w.find('.host-select-dot.is-online').exists()).toBe(true)
    const select = w.get('select[aria-label="选择目标主机"]')
    expect(select.text()).toContain('Debian 12-1 · 10.0.0.1')

    await select.setValue('2')
    expect(w.emitted('update:modelValue')).toEqual([[2]])
    expect(w.emitted('change')).toEqual([[2]])

    await w.setProps({ modelValue: 2 })
    expect(w.find('.host-select-dot.is-offline').exists()).toBe(true)
  })

  it('列表为空或加载中时禁用下拉并显示占位文案', () => {
    const w = mount(HostSelect, {
      props: { modelValue: null, hosts: [], loading: true },
    })
    expect(w.find('.host-select-dot.is-idle').exists()).toBe(true)
    expect(w.get('select').attributes('disabled')).toBeDefined()
    expect(w.text()).toContain('加载主机中')
  })

  it('支持「全部主机」选项并区分 select-all 与单机切换事件', async () => {
    const w = mount(HostSelect, {
      props: {
        modelValue: 'all',
        hosts,
        ariaLabel: '选择趋势主机',
        allOption: '全部主机（2 台）',
        allValue: 'all',
      },
    })
    expect(w.find('.host-select-dot.is-all').exists()).toBe(true)
    const select = w.get('select[aria-label="选择趋势主机"]')
    expect(select.text()).toContain('全部主机（2 台）')

    await select.setValue('1')
    expect(w.emitted('change')).toEqual([[1]])

    await select.setValue('all')
    expect(w.emitted('select-all')).toHaveLength(1)
  })
})

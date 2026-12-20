import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import AuditTime from './AuditTime.vue'

describe('主机与 SSH 日志时间', () => {
  it('保留原始精度和主机时区，原值可核对', () => {
    const value = '2026-08-31T23:59:59.012345+08:00'
    const t = mount(AuditTime, { props: { value } }).get('time')
    expect(t.attributes('datetime')).toBe(value)
    expect(t.attributes('title')).toBe(value)
    expect(t.text()).toBe('2026-08-31 23:59:59.012345 +08:00')
  })
  it('原样显示文本时间，缺值使用占位符', async () => {
    const t = mount(AuditTime, { props: { value: 'Dec  5 08:14:20' } })
    expect(t.text()).toBe('Dec  5 08:14:20')
    await t.setProps({ value: null })
    expect(t.text()).toBe('—')
    expect(t.find('time').exists()).toBe(false)
  })
})

import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import DiagnoseToolCard from './DiagnoseToolCard.vue'

describe('工具执行状态', () => {
  it('标准视图折叠成功回显，详细视图展开并保留同一份输出', async () => {
    const wrapper = mount(DiagnoseToolCard, { props: { tool: {
      callId: '4', name: 'exec', done: true, ok: true, stdout: 'available: 8G',
    } } })
    const details = wrapper.get('details').element as HTMLDetailsElement
    expect(details.open).toBe(false)
    await wrapper.setProps({ detailed: true })
    expect(details.open).toBe(true)
    expect(wrapper.get('.tool-out').text()).toBe('available: 8G')
  })

  it('缺少执行元数据时不把未知状态显示为成功', () => {
    const wrapper = mount(DiagnoseToolCard, { props: { tool: { callId: '1', name: 'exec', done: true } } })
    expect(wrapper.text()).toContain('状态待核对')
    expect(wrapper.text()).not.toContain('退出码')
    expect(wrapper.text()).not.toContain('ms')
    expect(wrapper.find('.tdot.unknown').exists()).toBe(true)
  })

  it('非零退出码优先于成功标志，错误回显仍然可见', () => {
    const wrapper = mount(DiagnoseToolCard, { props: { tool: {
      callId: '2', name: 'exec', done: true, ok: true, exitCode: 1, execMs: 0, stderr: 'permission denied',
    } } })
    expect(wrapper.text()).toContain('执行失败')
    expect(wrapper.text()).toContain('退出码 1')
    expect(wrapper.text()).toContain('0ms')
    expect(wrapper.find('details').attributes('open')).toBeDefined()
    expect(wrapper.find('.tool-out.err').text()).toBe('permission denied')
  })

  it('流式回显更新不替换证据容器', async () => {
    const tool = { callId: '3', name: 'exec', done: false, stdout: 'first' }
    const wrapper = mount(DiagnoseToolCard, { props: { tool } })
    const details = wrapper.find('details').element as HTMLDetailsElement
    details.open = false
    await wrapper.setProps({ tool: { ...tool, done: true, exitCode: 0, stdout: 'first\nsecond' } })
    expect(wrapper.find('details').element).toBe(details)
    expect(details.open).toBe(false)
    expect(wrapper.text()).toContain('second')
    expect(wrapper.text()).toContain('执行完成')
  })
})

describe('只读 / 写操作标记', () => {
  const base = {
    callId: 'c1',
    name: 'exec_command',
    command: 'df -h',
    done: true,
    ok: true,
    exitCode: 0,
  }

  it('写操作命令打「写操作」标记，不能显示成只读', () => {
    const w = mount(DiagnoseToolCard, { props: { tool: { ...base, readOnly: false } } })
    expect(w.text()).toContain('写操作')
    expect(w.text()).not.toContain('只读')
  })

  it('只读命令打「只读」标记', () => {
    const w = mount(DiagnoseToolCard, { props: { tool: { ...base, command: 'systemctl restart nginx', readOnly: true } } })
    expect(w.text()).toContain('只读')
    expect(w.text()).not.toContain('写操作')
  })

  it('没有这个字段（老会话 / 人工审批路径）时不显示任何标记', () => {
    const w = mount(DiagnoseToolCard, { props: { tool: base } })
    expect(w.text()).not.toContain('写操作')
    expect(w.text()).not.toContain('只读')
  })
})
it('主动停止的工具显示已停止，而不是执行失败或仍在运行', () => {
  const view = mount(DiagnoseToolCard, { props: { tool: { callId: 'cancelled', name: 'exec_command', done: true, cancelled: true, ok: false, errorMessage: '执行结果未确认' } } })
  expect(view.get('.result').text()).toBe('已停止')
  expect(view.find('.tdot.pulse').exists()).toBe(false)
  expect(view.find('.failed').exists()).toBe(false)
  view.unmount()
})

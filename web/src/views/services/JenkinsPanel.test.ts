import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import JenkinsPanel from './JenkinsPanel.vue'
import type { Host } from '@/api/host'
const mocks = vi.hoisted(() => ({ request: vi.fn() }))
vi.mock('@/api/jenkins', () => ({ jenkinsRequest: mocks.request }))
vi.mock('@/api/http', () => ({ toUserMessage: (e: Error) => e.message }))
const host = { id: 1, name: '主机甲', hostKeyFp: 'SHA256:a' } as Host
beforeEach(() => {
  vi.clearAllMocks()
})
describe('Jenkins 手动管理', () => {
  it('API Token 不声明为当前网站登录密码，仍保留掩码和必填校验', () => {
    const w = mount(JenkinsPanel, { props: { host } })
    expect(w.get('form').attributes('autocomplete')).toBe('off')
    expect(w.get('#jenkins-user').attributes('autocomplete')).toBe('off')
    const token = w.get('#jenkins-token')
    expect(token.attributes('autocomplete')).toBe('new-password')
    expect(token.attributes('type')).toBe('password')
    expect(token.attributes('required')).toBeDefined()
    w.unmount()
  })
  it('未连接时保留任务区与明确的空状态', () => {
    const w = mount(JenkinsPanel, { props: { host } })
    expect(w.text()).toContain('构建任务')
    expect(w.text()).toContain('尚未连接 Jenkins')
    expect(w.get('.connection-settings').attributes('open')).toBeDefined()
    expect(w.get('.advanced-settings').attributes('open')).toBeUndefined()
    expect(mocks.request).not.toHaveBeenCalled()
    w.unmount()
  })

  it('连接成功收起设置，修改账号后清除旧任务和授权状态', async () => {
    mocks.request.mockResolvedValue({ code: 0, data: { canBuild: true, jobs: [{ name: 'demo', buildable: true }] } })
    const w = mount(JenkinsPanel, { props: { host } })
    await w.get('#jenkins-user').setValue('alice')
    await w.get('#jenkins-token').setValue('0123456789abcdef')
    await w.get('form').trigger('submit'); await flushPromises()
    expect(w.get('.connection-settings').attributes('open')).toBeUndefined()
    expect(w.text()).toContain('demo')
    await w.get('#jenkins-user').setValue('bob')
    expect(w.text()).not.toContain('demo')
    expect(w.text()).toContain('尚未连接 Jenkins')
    w.unmount()
  })

  it('连接失败展示原因，成功但无任务展示独立空状态', async () => {
    mocks.request.mockRejectedValueOnce(new Error('Token 无效')).mockResolvedValueOnce({ code: 0, data: { canBuild: true, jobs: [] } })
    const w = mount(JenkinsPanel, { props: { host } })
    await w.get('form').trigger('submit'); await flushPromises()
    expect(w.text()).toContain('Token 无效')
    expect(w.text()).toContain('暂时无法读取构建任务')
    await w.get('form').trigger('submit'); await flushPromises()
    expect(w.text()).toContain('当前账号没有可见任务')
    expect(w.text()).not.toContain('Token 无效')
    w.unmount()
  })

  it('切换主机清空凭据并丢弃旧响应', async () => {
    let resolve!: (r: unknown) => void
    mocks.request.mockImplementation(
      () =>
        new Promise((r) => {
          resolve = r
        }),
    )
    const w = mount(JenkinsPanel, { props: { host } })
    await w.get('#jenkins-user').setValue('alice')
    await w.get('#jenkins-token').setValue('0123456789abcdef')
    await w.get('form').trigger('submit')
    await w.setProps({ host: { ...host, id: 2, name: '主机乙' } })
    expect((w.get('#jenkins-token').element as HTMLInputElement).value).toBe('')
    resolve({ code: 0, data: { connected: true, jobs: [{ name: '旧任务' }] } })
    await flushPromises()
    expect(w.text()).not.toContain('旧任务')
  })
  it('先确认、只发送一次触发，失败后不自动重放', async () => {
    mocks.request.mockResolvedValueOnce({
      code: 0,
      data: { canBuild: true, jobs: [{ name: 'demo', buildable: true, lastBuild: null }] },
    })
    const w = mount(JenkinsPanel, { props: { host } })
    await w.get('#jenkins-user').setValue('alice')
    await w.get('#jenkins-token').setValue('0123456789abcdef')
    await w.get('form').trigger('submit')
    await flushPromises()
    await w.get('tbody button').trigger('click')
    expect(mocks.request).toHaveBeenCalledTimes(1)
    mocks.request.mockRejectedValueOnce(new Error('网络中断'))
    await w.get('.confirm .sk-btn-primary').trigger('click')
    await flushPromises()
    expect(mocks.request).toHaveBeenCalledTimes(2)
    expect(mocks.request.mock.calls[1][1]).toBe('trigger')
    expect(w.text()).toContain('结果待核对')
    expect(w.text()).toContain('不会自动重发')
  })
  it('只读连接仍显示任务与原因，但禁止触发', async () => {
    mocks.request.mockResolvedValueOnce({
      code: 0,
      data: {
        canBuild: false,
        cannotBuildReason: '托管写开关关闭',
        jobs: [{ name: 'demo', buildable: true, lastBuild: null }],
      },
    })
    const w = mount(JenkinsPanel, { props: { host } })
    await w.get('#jenkins-user').setValue('alice')
    await w.get('#jenkins-token').setValue('0123456789abcdef')
    await w.get('#jenkins-port').setValue('18080')
    await w.get('#jenkins-context').setValue('/jenkins')
    await w.get('form').trigger('submit')
    await flushPromises()
    expect(w.text()).toContain('只读连接')
    expect(w.text()).toContain('托管写开关关闭')
    expect(w.text()).toContain('demo')
    expect((w.get('tbody button').element as HTMLButtonElement).disabled).toBe(true)
    expect(mocks.request.mock.calls[0][2]).toMatchObject({ port: 18080, contextPath: '/jenkins' })
  })
})

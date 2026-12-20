import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import CaddyPanel from './CaddyPanel.vue'
import type { Host } from '@/api/host'
const mocks = vi.hoisted(() => ({ state: vi.fn(), save: vi.fn(), remove: vi.fn(), push: vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }) }))
vi.mock('@/api/caddy', () => ({ caddyState: mocks.state, saveCaddy: mocks.save, deleteCaddy: mocks.remove }))
vi.mock('@/api/http', () => ({ toUserMessage: (e: Error) => e.message }))
const host = (id: number) => ({ id, name: `主机${id}`, host: `10.0.0.${id}` }) as Host
const state = (domain = 'app.example.com') => ({
  installed: true,
  version: 'v2.9.0',
  active: 'active',
  ready: true,
  reason: '',
  canWrite: true,
  unknownFiles: 0,
  sites: [{ name: 'demo', domain, upstream: 'http://127.0.0.1:8080', scheme: 'https', revision: 'a'.repeat(64) }],
})
beforeEach(() => {
  vi.resetAllMocks()
  mocks.state.mockResolvedValue(state())
  mocks.save.mockResolvedValue(state())
})
describe('Caddy平台代理', () => {
  it('未安装 Caddy 时展示与 Nginx 对齐的浮层引导并携带主机跳转应用商店', async () => {
    mocks.state.mockResolvedValue({
      installed: false,
      version: '',
      active: 'inactive',
      ready: false,
      reason: '此主机未安装Caddy，请先安装后刷新',
      canWrite: true,
      unknownFiles: 0,
      sites: [],
    })
    const wrapper = mount(CaddyPanel, { props: { host: host(3) } })
    await flushPromises()
    expect(wrapper.text()).toContain('未检测到 Caddy，请进入应用商店点击安装！')
    expect(wrapper.text()).toContain('apt install caddy')
    expect(wrapper.findAll('button').some((b) => b.text() === '新增反向代理')).toBe(false)

    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('去应用商店安装'))!
      .trigger('click')
    expect(mocks.push).toHaveBeenCalledWith({ name: 'apps', query: { hostId: '3' } })

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '重新检测')!
      .trigger('click')
    await flushPromises()
    expect(mocks.state).toHaveBeenCalledTimes(2)
  })
  it('没有导入授权时说明原因并禁用写入口', async () => {
    mocks.state.mockResolvedValue({ ...state(), ready: false, reason: '尚未授权平台代理目录' })
    const wrapper = mount(CaddyPanel, { props: { host: host(1) } })
    await flushPromises()
    expect(wrapper.text()).toContain('尚未授权平台代理目录')
    expect(
      wrapper
        .findAll('button')
        .find((b) => b.text() === '新增反向代理')
        ?.attributes('disabled'),
    ).toBeDefined()
    expect(mocks.save).not.toHaveBeenCalled()
  })
  it('编辑保留配置版本并使用指定主机执行', async () => {
    const wrapper = mount(CaddyPanel, { props: { host: host(1) } })
    await flushPromises()
    await wrapper
      .findAll('button')
      .find((b) => b.text() === '编辑')!
      .trigger('click')
    await wrapper.find('input[name="upstream"]').setValue('http://127.0.0.1:9090')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(mocks.save).toHaveBeenCalledWith(
      1,
      expect.objectContaining({ name: 'demo', revision: 'a'.repeat(64), upstream: 'http://127.0.0.1:9090' }),
      true,
    )
    expect(wrapper.text()).toContain('配置校验通过并已重载Caddy')
  })
  it('切换主机后拒绝旧主机迟到状态', async () => {
    let resolve!: (v: unknown) => void
    mocks.state.mockImplementationOnce(
      () =>
        new Promise((r) => {
          resolve = r
        }),
    )
    const wrapper = mount(CaddyPanel, { props: { host: host(1) } })
    await wrapper.setProps({ host: host(2) })
    await flushPromises()
    resolve(state('old.example.com'))
    await flushPromises()
    expect(wrapper.text()).toContain('app.example.com')
    expect(wrapper.text()).not.toContain('old.example.com')
  })
  it('写入未确认时保留表单并展示具体错误', async () => {
    mocks.save.mockRejectedValue(new Error('变更失败，已恢复原配置并重载'))
    const wrapper = mount(CaddyPanel, { props: { host: host(1) } })
    await flushPromises()
    await wrapper
      .findAll('button')
      .find((b) => b.text() === '编辑')!
      .trigger('click')
    await wrapper.find('form').trigger('submit')
    await flushPromises()
    expect(wrapper.find('form').exists()).toBe(true)
    expect(wrapper.get('[role="alert"]').text()).toContain('已恢复原配置')
  })
  it('删除先确认并绑定所选主机与配置版本', async () => {
    mocks.remove.mockResolvedValue({ ...state(), sites: [] })
    const w = mount(CaddyPanel, { props: { host: host(1) } })
    await flushPromises()
    await w
      .findAll('button')
      .find((b) => b.text() === '删除')!
      .trigger('click')
    expect(mocks.remove).not.toHaveBeenCalled()
    expect(w.get('[aria-label="删除站点确认"]').text()).toContain('app.example.com')
    await w
      .findAll('button')
      .find((b) => b.text() === '确认删除并重载')!
      .trigger('click')
    await flushPromises()
    expect(mocks.remove).toHaveBeenCalledWith(1, expect.objectContaining({ name: 'demo', revision: 'a'.repeat(64) }))
    expect(w.text()).toContain('平台代理站点已撤下')
    expect(w.find('.caddy-site').exists()).toBe(false)
  })
  it('删除失败保留确认内容，取消或切换主机不会删除', async () => {
    mocks.remove.mockRejectedValue(new Error('删除失败，已恢复原配置并重载'))
    const w = mount(CaddyPanel, { props: { host: host(1) } })
    await flushPromises()
    await w
      .findAll('button')
      .find((b) => b.text() === '删除')!
      .trigger('click')
    await w
      .findAll('button')
      .find((b) => b.text() === '确认删除并重载')!
      .trigger('click')
    await flushPromises()
    expect(w.get('[role="alert"]').text()).toContain('已恢复原配置')
    expect(w.find('.caddy-site').exists()).toBe(true)
    await w.setProps({ host: host(2) })
    await flushPromises()
    expect(w.find('[aria-label="删除站点确认"]').exists()).toBe(false)
    expect(mocks.remove).toHaveBeenCalledTimes(1)
  })
  it('取消删除不发请求，删除迟到结果不会覆盖新主机', async () => {
    let resolve!: (v: unknown) => void
    mocks.remove.mockImplementationOnce(
      () =>
        new Promise((r) => {
          resolve = r
        }),
    )
    const w = mount(CaddyPanel, { props: { host: host(1) } })
    await flushPromises()
    await w
      .findAll('button')
      .find((b) => b.text() === '删除')!
      .trigger('click')
    await w
      .get('[aria-label="删除站点确认"]')
      .findAll('button')
      .find((b) => b.text() === '取消')!
      .trigger('click')
    expect(mocks.remove).not.toHaveBeenCalled()
    await w
      .findAll('button')
      .find((b) => b.text() === '删除')!
      .trigger('click')
    await w
      .findAll('button')
      .find((b) => b.text() === '确认删除并重载')!
      .trigger('click')
    await w.setProps({ host: host(2) })
    await flushPromises()
    resolve({ ...state(), sites: [] })
    await flushPromises()
    expect(w.text()).toContain('app.example.com')
    expect(w.text()).not.toContain('平台代理站点已撤下')
  })
})

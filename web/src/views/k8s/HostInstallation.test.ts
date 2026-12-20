import { mount, flushPromises } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'
import HostInstallation from './HostInstallation.vue'
const api = vi.hoisted(() => ({ listHosts: vi.fn(), detectHostInstallation: vi.fn() }))
vi.mock('@/api/host', () => ({ listHosts: api.listHosts }))
vi.mock('@/api/k8sInstall', () => ({ detectHostInstallation: api.detectHostInstallation }))
const hosts = [{ id: 1, name: 'clean-host', host: '10.0.0.1', teamId: 2, canManage: true }, { id: 2, name: 'worker', host: '10.0.0.2', teamId: 2, canManage: true }]
async function page(scope?: string) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/k8s', name: 'k8s', component: HostInstallation }],
  })
  await router.push({ name: 'k8s', query: { scope } })
  const view = mount(HostInstallation, { global: { plugins: [router], stubs: { RouterLink: true } } })
  await flushPromises()
  return view
}
beforeEach(() => {
  vi.resetAllMocks()
  useEdition().setPlatformMode('enterprise')
  useActiveTeam().setActiveTeam(2)
  api.listHosts.mockResolvedValue({ code: 0, data: hosts })
  api.detectHostInstallation.mockResolvedValue({ hostId: 1, state: 'NOT_INSTALLED', message: '未发现安装' })
})
afterEach(() => {
  useActiveTeam().setActiveTeam(null)
  useEdition().setPlatformMode('')
})
describe('主机只读安装检测', () => {
  it('默认显示全部三台，按归属切换时复用已授权列表并清除检测结果', async () => {
    api.listHosts.mockResolvedValue({ code: 0, data: [
      hosts[0],
      { ...hosts[1], teamId: null, port: 2200 },
      { ...hosts[1], id: 3, teamId: null, port: 2300, canManage: false },
    ] })
    const v = await page()
    const tabs = v.findAll('.resource-scope button')
    const ids = () => v.findAll('option').map(o => o.element.value)
    expect(tabs.map(b => b.text().replace(/\s/g, ''))).toEqual(['全部可见3', '当前团队1', '个人资源2'])
    expect(tabs[0]!.attributes('aria-pressed')).toBe('true')
    expect(ids()).toEqual(['0', '1', '2', '3'])
    expect(v.get('select').text()).toContain(':2200')
    expect(v.get('select').text()).toContain(':2300')
    expect(api.detectHostInstallation).not.toHaveBeenCalled()
    await v.get('select').setValue('1')
    await flushPromises()
    expect(v.text()).toContain('在这台主机安装 K3s')
    await tabs[2]!.trigger('click')
    await flushPromises()
    expect(ids()).toEqual(['0', '2', '3'])
    expect(v.get('select').element.value).toBe('0')
    expect(v.text()).not.toContain('在这台主机安装 K3s')
    await tabs[1]!.trigger('click')
    await flushPromises()
    expect(ids()).toEqual(['0', '1'])
    await tabs[0]!.trigger('click')
    await flushPromises()
    expect(ids()).toEqual(['0', '1', '2', '3'])
    expect(api.listHosts).toHaveBeenCalledTimes(1)
    expect(api.detectHostInstallation).toHaveBeenCalledTimes(1)
    v.unmount()
  })
  it('切换到空范围后不显示其他团队的主机，迟到的检测结果无效', async () => {
    let finish!: (result: unknown) => void
    api.detectHostInstallation.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    const v = await page('team')
    await v.get('select').setValue('1')
    await v.findAll('.resource-scope button')[2]!.trigger('click')
    await flushPromises()
    expect(api.detectHostInstallation.mock.calls[0]![1].aborted).toBe(true)
    finish({ hostId: 1, state: 'NOT_INSTALLED', message: '旧结果' })
    await flushPromises()
    expect(v.text()).toContain('暂无个人主机')
    expect(v.text()).not.toContain('旧结果')
    expect(v.find('select').exists()).toBe(false)
    v.unmount()
  })
  it('没有当前团队时禁用团队范围，个人版忽略团队参数', async () => {
    useActiveTeam().setActiveTeam(null)
    const v = await page('team')
    expect(v.findAll<HTMLButtonElement>('.resource-scope button')[1]!.element.disabled).toBe(true)
    expect(v.text()).toContain('请先选择团队')
    expect(v.find('select').exists()).toBe(false)
    useEdition().setPlatformMode('personal')
    await flushPromises()
    expect(v.find('.resource-scope').exists()).toBe(false)
    expect(v.findAll('option')).toHaveLength(3)
    v.unmount()
  })
  it('选择主机自动检测，未安装时只跳转向导，不执行安装', async () => {
    const v = await page()
    expect(api.detectHostInstallation).not.toHaveBeenCalled()
    await v.get('select').setValue('1')
    await flushPromises()
    expect(api.detectHostInstallation).toHaveBeenCalledWith(1, expect.any(AbortSignal))
    await v.findAll('button').find(b => b.text() === '在这台主机安装 K3s')!.trigger('click')
    expect(v.emitted('install')).toEqual([[1]])
    v.unmount()
  })
  it('读取失败不能判为未安装，可重试；工作节点不给覆盖安装入口', async () => {
    api.detectHostInstallation.mockRejectedValueOnce(new Error('SSH timeout'))
    const v = await page()
    await v.get('select').setValue('1')
    await flushPromises()
    expect(v.text()).toContain('未能确认安装状态')
    expect(v.text()).not.toContain('在这台主机安装 K3s')
    api.detectHostInstallation.mockResolvedValue({ hostId: 1, state: 'K3S_AGENT', message: '已有 agent' })
    await v.findAll('button').find(b => b.text() === '重试')!.trigger('click')
    await flushPromises()
    expect(v.text()).toContain('此主机是工作节点')
    expect(v.text()).not.toContain('在这台主机安装 K3s')
    v.unmount()
  })
  it('可见但不可管理的主机仍按后端权限检测，不显示安装入口', async () => {
    api.listHosts.mockResolvedValue({ code: 0, data: [{ ...hosts[0], canManage: false }] })
    const v = await page()
    await v.get('select').setValue('1')
    await flushPromises()
    expect(api.detectHostInstallation).toHaveBeenCalled()
    expect(v.text()).toContain('当前账号无权在此主机安装')
    expect(v.text()).not.toContain('在这台主机安装 K3s')
    api.detectHostInstallation.mockResolvedValue({ hostId: 1, state: 'FORBIDDEN', message: '无只读 SSH 权限' })
    await v.findAll('button').find(b => b.text() === '重新检测')!.trigger('click')
    await flushPromises()
    expect(v.text()).toContain('无权检测此主机')
    v.unmount()
  })
  it('切换主机及团队后丢弃旧检测结果', async () => {
    let finish!: (value: unknown) => void
    api.detectHostInstallation.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    const v = await page()
    await v.get('select').setValue('1')
    await v.get('select').setValue('2')
    await flushPromises()
    finish({ hostId: 1, state: 'K3S_SERVER', message: '旧控制节点' })
    await flushPromises()
    expect(v.text()).not.toContain('旧控制节点')
    useActiveTeam().setActiveTeam(3)
    await flushPromises()
    expect(v.get('select').element.value).toBe('0')
    expect(v.text()).not.toContain('在这台主机安装 K3s')
    v.unmount()
  })
})


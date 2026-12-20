import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createMemoryHistory } from 'vue-router'
import { describe, it, vi, beforeEach } from 'vitest'
import { expect } from 'vitest'
import ClusterInstall from './ClusterInstall.vue'
import InstallPlan from './InstallPlan.vue'
import type { InstallJob } from '@/api/k8sInstall'
const api = vi.hoisted(() => ({
  getJob: vi.fn(),
  listJobs: vi.fn(),
  installOptions: vi.fn(),
  cancelJob: vi.fn(),
  confirm: vi.fn(),
}))
vi.mock('@/api/k8sInstall', () => api)
vi.mock('@/plugins/element-plus', () => ({ ElMessageBox: { confirm: api.confirm } }))
const job: InstallJob = {
  id: 'id42',
  teamId: 2,
  name: '主机安装验收',
  version: 'fixture',
  state: 'FAILED',
  controllerId: 1,
  allowServerWorkloads: false,
  createdAt: '2026-12-10T06:00:00Z',
  nodes: [
    { hostId: 1, nodeName: 'cp', address: '10.0.0.1', role: 'SERVER', state: 'UNKNOWN', message: '需核实' },
    {
      hostId: 2,
      nodeName: 'agent',
      address: '10.0.0.2',
      role: 'AGENT',
      state: 'BLOCKED',
      message: '需先恢复控制平面',
    },
  ],
}
beforeEach(() => {
  vi.resetAllMocks()
  api.getJob.mockResolvedValue(job)
  api.listJobs.mockResolvedValue([job])
  api.installOptions.mockResolvedValue({ enabled: true, version: 'fixture' })
  api.confirm.mockResolvedValue(undefined)
})
async function page(team: number | null | undefined, query: Record<string, string> = { tab: 'install', job: 'id42' }) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/k8s', name: 'k8s', component: ClusterInstall }],
  })
  await router.push({ name: 'k8s', query })
  const view = mount(ClusterInstall, { props: { teamFilter: team }, global: { plugins: [router], stubs: { InstallPlan: true } } })
  await flushPromises()
  return view
}
describe('安装任务范围和停止调度', () => {
  it('个人范围不会列出团队任务或打开团队任务详情', async () => {
    const v = await page(null, { tab: 'install', scope: 'private' })
    expect(v.text()).not.toContain(job.name)
    await v.vm.$router.push({ name: 'k8s', query: { tab: 'install', job: job.id, scope: 'private' } })
    await flushPromises()
    expect(v.text()).toContain('该任务不属于个人资源')
    expect(v.text()).not.toContain(job.name)
    v.unmount()
  })
  it('从全部可见创建个人任务，提交后可在个人范围查看进度', async () => {
    const v = await page(undefined, { tab: 'install', new: '1', stage: 'select' })
    const mine = { ...job, teamId: null }
    api.getJob.mockResolvedValue(mine)
    v.getComponent(InstallPlan).vm.$emit('submitted', mine)
    await flushPromises()
    expect(v.vm.$router.currentRoute.value.query).toMatchObject({ scope: 'private', job: mine.id })
    expect(v.text()).toContain(mine.name)
    v.unmount()
  })
  it('打开其他团队的任务链接不会显示节点或操作', async () => {
    const v = await page(3)
    expect(v.text()).toContain('该任务不在当前团队范围内')
    expect(v.text()).not.toContain('10.0.0.1')
    expect(v.text()).not.toContain('停止后续安装')
    v.unmount()
  })
  it('控制面失败使工作节点阻塞时也可以停止后续安装', async () => {
    const v = await page(2)
    const cancel = v.findAll('button').find((b) => b.text() === '停止后续安装')!
    expect(cancel.exists()).toBe(true)
    api.cancelJob.mockResolvedValue({ ...job, state: 'CANCELLED' })
    await cancel.trigger('click')
    await flushPromises()
    expect(api.confirm).toHaveBeenCalled()
    expect(api.cancelJob).toHaveBeenCalledExactlyOnceWith(job.id)
    v.unmount()
  })
})

describe('创建入口与安装任务分流', () => {
  it('创建配置读取失败保留创建页，重试后显示禁用向导，可返回任务列表', async () => {
    api.installOptions.mockRejectedValueOnce(new Error('无权读取安装配置'))
    const v = await page(2, { tab: 'install', new: '1', stage: 'select' })
    expect(v.text()).toContain('创建集群 · 无法读取安装配置')
    expect(v.text()).not.toContain('主机安装验收')
    api.installOptions.mockResolvedValue({ enabled: false, version: 'fixture' })
    await v.findAll('button').find(b => b.text() === '重试')!.trigger('click')
    await flushPromises()
    expect(v.get('install-plan-stub').attributes('enabled')).toBe('false')
    await v.findAll('button').find(b => b.text().includes('‹ 安装任务'))!.trigger('click')
    await flushPromises()
    expect(v.find('install-plan-stub').exists()).toBe(false)
    expect(v.text()).toContain('主机安装验收')
    v.unmount()
  })
  it('配置加载期间创建入口不显示任务列表', async () => {
    api.installOptions.mockReturnValue(new Promise(() => {}))
    const v = await page(2, { tab: 'install', new: '1' })
    expect(v.text()).toContain('创建集群 · 正在读取安装配置')
    expect(v.text()).not.toContain('主机安装验收')
    v.unmount()
  })
})

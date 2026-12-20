import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ClusterChanges from './ClusterChanges.vue'
import type { Cluster, Scale } from '@/api/k8s'

const api = vi.hoisted(() => ({
  listScales: vi.fn(),
  setPermissions: vi.fn(),
  requestScale: vi.fn(),
  actOnScale: vi.fn(),
  resources: vi.fn(),
  confirm: vi.fn(),
}))
vi.mock('@/api/k8s', () => api)
vi.mock('@/plugins/element-plus', () => ({ ElMessageBox: { confirm: api.confirm } }))

const cluster: Cluster = {
  id: 3,
  teamId: 2,
  name: '测试集群',
  endpoint: 'https://control.test',
  namespaces: ['orders'],
  canManage: true,
  canViewNodes: false,
  canWrite: true,
  logsEnabled: false,
  managedEnabled: true,
}
const previous: Scale = {
  id: 8,
  namespace: 'orders',
  name: 'checkout',
  uid: 'u1',
  base: 2,
  desired: 4,
  current: 5,
  reason: '调整容量',
  operator: 'alice',
  approver: null,
  previousId: null,
  resourceVersion: '11',
  detail: '审批期间资源已变化',
  status: 'CONFLICT',
  createdAt: '2026-12-09T10:00:00Z',
  canCancel: false,
  canApprove: false,
  canReapply: true,
}

async function page(query: Record<string, string>) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/k8s', name: 'k8s', component: ClusterChanges }],
  })
  await router.push({ name: 'k8s', query: { cluster: '3', ns: 'orders', tab: 'audit', ...query } })
  const wrapper = mount(ClusterChanges, {
    props: {
      cluster,
      tab: 'audit',
      namespace: 'orders',
      permissions: [{ namespace: 'orders', canWrite: true, logsEnabled: false }],
    },
    global: { plugins: [router] },
  })
  await flushPromises()
  return { wrapper, router, button: (label: string) => wrapper.findAll('button').find((b) => b.text() === label)! }
}
beforeEach(() => {
  vi.resetAllMocks()
  api.confirm.mockResolvedValue(undefined)
  api.listScales.mockResolvedValue([previous])
  api.resources.mockResolvedValue([
    {
      metadata: { uid: 'u1', name: 'checkout', resourceVersion: '17' },
      spec: { replicas: 5 },
      status: { readyReplicas: 3 },
    },
  ])
})
describe('审批期间工作负载变化', () => {
  it('审批发现冲突后显示新读数，审批人不能替申请人重提', async () => {
    const pending = { ...previous, current: null, status: 'PENDING', canApprove: true, canReapply: false }
    const conflict = { ...previous, canReapply: false }
    api.listScales.mockResolvedValueOnce([pending]).mockResolvedValue([conflict])
    api.actOnScale.mockResolvedValue(conflict)
    const { wrapper, button } = await page({ record: '8' })
    await button('同意并执行').trigger('click')
    await flushPromises()
    expect(api.actOnScale).toHaveBeenCalledExactlyOnceWith(3, 8, 'approve')
    expect(wrapper.text()).toContain('最近读取到 5 个副本')
    expect(button('同意并执行')).toBeUndefined()
    expect(button('读取当前值并重新确认')).toBeUndefined()
    expect(api.requestScale).not.toHaveBeenCalled()
    wrapper.unmount()
  })
  it('由原申请人读取新版本、核对缩容方向，再以新编号提交', async () => {
    const { wrapper, button, router } = await page({ record: '8' })
    await button('读取当前值并重新确认').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('从 2 个副本调整到 4 个')
    expect(wrapper.text()).toContain('集群当前有 5 个副本')
    expect(wrapper.text()).toContain('本次将减少 1 个副本')
    await wrapper.get('input[type=number]').setValue(5)
    expect(button('按当前副本数重新提交').element.disabled).toBe(true)
    await wrapper.get('input[type=number]').setValue(6)
    expect(wrapper.text()).toContain('本次将增加 1 个副本')
    expect(api.requestScale).not.toHaveBeenCalled()
    api.requestScale.mockResolvedValue({ ...previous, id: 9, previousId: 8, status: 'PENDING' })
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(api.requestScale).toHaveBeenCalledExactlyOnceWith(3, {
      namespace: 'orders',
      name: 'checkout',
      uid: 'u1',
      resourceVersion: '17',
      base: 5,
      desired: 6,
      reason: '调整容量',
      previousId: 8,
      requestId: expect.any(String),
    })
    expect(router.currentRoute.value.query.record).toBe('9')
    wrapper.unmount()
  })
  it('直接打开他人的重提链接也没有提交表单', async () => {
    api.listScales.mockResolvedValue([{ ...previous, canReapply: false }])
    const { wrapper } = await page({ record: '8', previousId: '8', scale: 'u1' })
    expect(wrapper.find('form').exists()).toBe(false)
    expect(wrapper.text()).toContain('请由原申请人')
    wrapper.unmount()
  })
})


describe('命名空间镜像目录', () => {
  it('管理者可按行维护目录并保留已有资源权限', async () => {
    api.setPermissions.mockResolvedValue([])
    const { wrapper } = await page({})
    await wrapper.setProps({ tab: 'permissions', permissions: [{ namespace: 'orders', canWrite: true, logsEnabled: false, canCreateWorkloads: true, allowedImages: ['app:1'] }] })
    const catalog = wrapper.get('textarea[name="images-orders"]')
    expect((catalog.element as HTMLTextAreaElement).value).toBe('app:1')
    await catalog.setValue('app:1\nregistry.example.com/reports:2.4')
    await wrapper.findAll('button').find(button => button.text() === '保存权限')!.trigger('click')
    await flushPromises()
    expect(api.setPermissions).toHaveBeenCalledWith(3, [{ namespace: 'orders', canWrite: true, logsEnabled: false, canCreateWorkloads: true, allowedImages: ['app:1', 'registry.example.com/reports:2.4'] }])
  })
  it('非管理者只能查看目录', async () => {
    const { wrapper } = await page({})
    await wrapper.setProps({ tab: 'permissions', cluster: { ...cluster, canManage: false } })
    expect(wrapper.get('textarea').attributes('disabled')).toBeDefined()
    expect(wrapper.findAll('button').some(button => button.text() === '保存权限')).toBe(false)
  })
})

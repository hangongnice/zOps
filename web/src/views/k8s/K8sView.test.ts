import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import K8sView from './K8sView.vue'
import ClusterInstall from './ClusterInstall.vue'
import HostInstallation from './HostInstallation.vue'
import ClusterDirectory from './ClusterDirectory.vue'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'
import { listClusters, getPermissions } from '@/api/k8s'
import { k8sGuidePage, k8sGuides } from '@/config/k8sGuides'
import { podsFor, sliceEndpoints } from './kubeObjects'
import type { KubeObject } from '@/api/k8s'
vi.mock('@/api/k8s', async (original) => ({
  ...(await original<typeof import('@/api/k8s')>()),
  listClusters: vi.fn(),
  getPermissions: vi.fn(),
}))
vi.mock('@/plugins/element-plus', () => ({ ElMessageBox: {} }))

const baseCluster = {
  id: 1,
  name: '业务集群',
  endpoint: 'https://a.invalid',
  teamId: 2,
  namespaces: ['orders'],
  managedEnabled: true,
  canViewNodes: true,
  canWrite: true,
  canManage: false,
  logsEnabled: false,
}

async function page(query: Record<string, string>) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ name: 'k8s', path: '/k8s', component: K8sView }],
  })
  await router.push({ name: 'k8s', query })
  const wrapper = mount(K8sView, {
    global: {
      plugins: [router],
      stubs: {
        ClusterDirectory: true,
        HostInstallation: true,
        ClusterCases: true,
        ClusterChanges: true,
        ClusterResources: true,
        WorkloadAiPanel: true,
        ClusterInstall: true,
      },
    },
  })
  await flushPromises()
  return { wrapper, router }
}
beforeEach(() => {
  vi.clearAllMocks()
  vi.mocked(listClusters).mockResolvedValue([
    baseCluster,
    { ...baseCluster, id: 9, teamId: 99, name: '其他团队集群' },
  ])
  vi.mocked(getPermissions).mockResolvedValue([])
  useEdition().setPlatformMode('enterprise')
  useActiveTeam().setActiveTeam(2)
})
afterEach(() => useActiveTeam().setActiveTeam(null))
describe('K8s 页面资源范围与指引', () => {
  it.each([
    ['all', undefined],
    ['private', null],
    ['team', 2],
  ] as const)('从 %s 范围带入检测主机，保留创建范围和原集群可见性', async (scope, expected) => {
    const { wrapper, router } = await page(scope === 'all' ? {} : { scope })
    expect(wrapper.getComponent(ClusterDirectory).props('clusters').map(c => c.id)).toEqual([1])
    wrapper.getComponent(HostInstallation).vm.$emit('install', 15)
    await flushPromises()
    expect(router.currentRoute.value.query.host).toBe('15')
    expect(wrapper.getComponent(ClusterInstall).props('teamFilter')).toBe(expected)
    await wrapper.findAll('button').find(b => b.text() === '返回集群列表')!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.scope ?? 'all').toBe(scope)
    wrapper.unmount()
  })
  it('默认显示全部候选主机时，既有任务链接仍限定当前团队', async () => {
    const { wrapper } = await page({ tab: 'install', job: 'example' })
    expect(wrapper.getComponent(ClusterInstall).props('teamFilter')).toBe(2)
    wrapper.unmount()
  })
  it('团队范围未选组时，创建入口不回退到个人或全部主机', async () => {
    useActiveTeam().setActiveTeam(null)
    const { wrapper } = await page({ tab: 'install', new: '1', scope: 'team' })
    expect(wrapper.findComponent(ClusterInstall).exists()).toBe(false)
    expect(wrapper.text()).toContain('请先选择团队')
    wrapper.unmount()
  })
  it('切换团队会卸载旧集群的资源页', async () => {
    const { wrapper } = await page({ cluster: '1', tab: 'workloads', ns: 'orders' })
    expect(wrapper.find('cluster-resources-stub').exists()).toBe(true)
    expect(wrapper.find('workload-ai-panel-stub').exists()).toBe(true)
    useActiveTeam().setActiveTeam(99)
    await flushPromises()
    expect(wrapper.find('cluster-resources-stub').exists()).toBe(false)
    expect(wrapper.find('workload-ai-panel-stub').exists()).toBe(false)
    expect(wrapper.text()).toContain('当前账号无法访问')
    wrapper.unmount()
  })
  it('过期链接的命名空间不可见时，先选择可见范围再加载资源', async () => {
    const { wrapper } = await page({ cluster: '1', tab: 'workloads', ns: 'unavailable' })
    expect(wrapper.find('cluster-resources-stub').exists()).toBe(false)
    expect(wrapper.text()).toContain('这个命名空间已移除或未获授权')
    await wrapper.get('select[aria-label="切换命名空间"]').setValue('orders')
    await flushPromises()
    expect(wrapper.find('cluster-resources-stub').attributes('namespace')).toBe('orders')
    wrapper.unmount()
  })
  it('审批重提、主机预检和日志详情各对应当前步骤的指引', () => {
    for (const [query, key] of [
      [{ cluster: '1', tab: 'audit', record: '7', previousId: '7', scale: 'uid' }, 'k8s-reapply'],
      [{ tab: 'install', new: '1', stage: 'precheck' }, 'k8s-precheck'],
      [{ cluster: '1', tab: 'workloads', uid: 'u', pod: 'p', detail: 'logs' }, 'k8s-logs'],
    ] as const) {
      expect(k8sGuidePage(query)).toBe(key)
      expect(k8sGuides[key]).toHaveLength(3)
    }
  })
})
describe('资源归属', () => {
  const item = (uid: string, name: string, ownerUid?: string, controller = true): KubeObject => ({
    metadata: {
      name,
      uid,
      resourceVersion: '1',
      ownerReferences: ownerUid ? [{ name: 'owner', uid: ownerUid, kind: 'ReplicaSet', controller }] : [],
    },
  })
  it('工作负载的 Pod 勿与同名旧控制器或普通引用混淆', () => {
    const deployment = item('work', 'checkout')
    const sets = [item('set', 'v2', 'work'), item('oldset', 'v1', 'oldwork')]
    const pods = [item('p1', 'active', 'set'), item('p2', 'retired', 'oldset'), item('p3', 'external', 'set', false)]
    expect(podsFor({ kind: 'deployments', object: deployment }, sets, pods).map((p) => p.metadata.name)).toEqual([
      'active',
    ])
  })
  it('旧服务的 EndpointSlice 不计入当前同名服务', () => {
    const svc = item('current-svc', 'orders')
    const slice = (id: string) => ({
      ...item(id + '-slice', 'slice', id),
      metadata: { ...item(id + '-slice', 'slice', id).metadata, labels: { 'kubernetes.io/service-name': 'orders' } },
      endpoints: [{ addresses: ['10.0.0.1'] }],
    })
    expect(sliceEndpoints(svc, [slice('current-svc'), slice('old-svc')])).toHaveLength(1)
  })
})

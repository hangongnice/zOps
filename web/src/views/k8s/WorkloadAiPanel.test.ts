import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createRouter, createMemoryHistory } from 'vue-router'
import WorkloadAiPanel from './WorkloadAiPanel.vue'
import * as api from '@/api/k8sWorkloads'
vi.mock('@/api/k8sWorkloads', () => ({
  listWorkloads: vi.fn(),
  workloadPolicy: vi.fn(),
  workloadDraft: vi.fn(),
  requestWorkload: vi.fn(),
  actWorkload: vi.fn(),
}))
const cluster = {
  id: 1,
  name: '测试',
  endpoint: '',
  teamId: 2,
  namespaces: ['default'],
  managedEnabled: true,
  canCreateWorkloads: true,
  canViewNodes: true,
  canWrite: true,
  canManage: false,
  logsEnabled: true,
}
const node = {
  metadata: { name: 'worker', uid: 'node-uid', resourceVersion: '1', labels: { 'kubernetes.io/hostname': 'worker' } },
}
const request = {
  namespace: 'default',
  name: 'web',
  kind: 'Deployment' as const,
  image: 'nginx:1',
  replicas: 1,
  cpuMillis: 100,
  memoryMi: 128,
  nodeName: 'worker',
  nodeUid: 'node-uid',
  nodeLabelKey: 'kubernetes.io/hostname',
  nodeLabelValue: 'worker',
  reason: '运行服务',
  requestId: 'r',
}
async function page(query = { deploy: '1' }, create = true) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ name: 'k8s', path: '/k8s', component: { template: '<div />' } }],
  })
  await router.push({ name: 'k8s', query })
  const wrapper = mount(WorkloadAiPanel, {
    props: {
      cluster,
      namespace: 'default',
      permission: { namespace: 'default', canWrite: true, canCreateWorkloads: create, logsEnabled: true },
    },
    global: { plugins: [router], stubs: { PodDetail: true, AddEvidence: true } },
  })
  await flushPromises()
  return { wrapper, router }
}
beforeEach(() => {
  vi.clearAllMocks()
  vi.mocked(api.listWorkloads).mockResolvedValue([])
  vi.mocked(api.workloadPolicy).mockResolvedValue({ allowedImages: ['nginx:1'], nodes: [node] })
})
describe('AI 工作负载部署', () => {
  it('缩放权限不能代替创建权限', async () => {
    const { wrapper } = await page({ deploy: '1' }, false)
    expect(wrapper.text()).toContain('没有当前命名空间的创建权限')
    expect(api.workloadPolicy).not.toHaveBeenCalled()
    expect(wrapper.find('textarea').exists()).toBe(false)
    wrapper.unmount()
  })
  it('AI 追问保留对话，编辑确认后只提交申请且绑定真实节点 UID', async () => {
    vi.mocked(api.workloadDraft).mockResolvedValue({
      clusterId: 1,
      namespace: 'default',
      kind: 'Deployment',
      name: 'web',
      image: 'nginx:1',
      nodeName: 'worker',
      ready: true,
      questions: [],
      reply: '请确认部署配置',
    })
    vi.mocked(api.requestWorkload).mockResolvedValue({
      id: 4,
      request,
      status: 'PENDING',
      detail: '',
      operator: 'a',
      approver: null,
      createdAt: '',
      resourceUid: '',
      canApprove: false,
      canCancel: true,
      pods: [],
      events: [],
    })
    const { wrapper, router } = await page()
    await wrapper.get('textarea[name="message"]').setValue('运行服务')
    await wrapper.get('form[aria-label="部署需求"]').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).toContain('请确认部署配置')
    await wrapper.get('input[name="name"]').setValue('edited')
    await wrapper.get('form[aria-label="结构化部署确认"]').trigger('submit')
    await flushPromises()
    expect(api.requestWorkload).toHaveBeenCalledWith(
      1,
      expect.objectContaining({ name: 'edited', nodeUid: 'node-uid', nodeLabelValue: 'worker' }),
    )
    expect(api.actWorkload).not.toHaveBeenCalled()
    expect(router.currentRoute.value.query.workload).toBe('4')
    wrapper.unmount()
  })
  it('切换范围后丢弃迟到的 AI 回复', async () => {
    let resolve!: (v: api.DraftReply) => void
    vi.mocked(api.workloadDraft).mockReturnValue(
      new Promise((r) => {
        resolve = r
      }),
    )
    const { wrapper } = await page()
    await wrapper.get('textarea[name="message"]').setValue('运行服务')
    await wrapper.get('form').trigger('submit')
    await wrapper.setProps({ namespace: 'other' })
    resolve({
      clusterId: 1,
      namespace: 'default',
      name: 'wrong-target',
      ready: true,
      questions: [],
      reply: '旧目标回复',
    })
    await flushPromises()
    expect(wrapper.text()).not.toContain('旧目标回复')
    expect(wrapper.find('input[name="name"]').exists()).toBe(false)
    wrapper.unmount()
  })
  it('个人确认并创建先保留可恢复记录，执行失败后不自动重放', async () => {
    const record = {
      id: 8,
      request,
      status: 'PENDING',
      detail: '',
      operator: 'a',
      approver: null,
      createdAt: '',
      resourceUid: '',
      canApprove: true,
      canCancel: true,
      pods: [],
      events: [],
    }
    vi.mocked(api.workloadDraft).mockResolvedValue({
      clusterId: 1,
      namespace: 'default',
      kind: 'Deployment',
      name: 'web',
      image: 'nginx:1',
      nodeName: 'worker',
      ready: true,
      questions: [],
      reply: '请确认',
    })
    vi.mocked(api.requestWorkload).mockImplementation(async () => {
      vi.mocked(api.listWorkloads).mockResolvedValue([record])
      return record
    })
    vi.mocked(api.actWorkload).mockRejectedValue(Error('执行响应超时，请核实记录'))
    const { wrapper, router } = await page()
    await wrapper.setProps({ cluster: { ...cluster, teamId: null } })
    await wrapper.get('textarea[name="message"]').setValue('运行服务')
    await wrapper.get('form[aria-label="部署需求"]').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).toContain('确认并创建')
    await wrapper.get('form[aria-label="结构化部署确认"]').trigger('submit')
    await flushPromises()
    expect(router.currentRoute.value.query.workload).toBe('8')
    expect(api.actWorkload).toHaveBeenCalledExactlyOnceWith(1, 8, 'approve')
    expect(wrapper.text()).toContain('执行响应超时，请核实记录')
    expect(wrapper.text()).toContain('#8')
    wrapper.unmount()
  })
})

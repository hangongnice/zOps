import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import type { PanelRole } from '@/api/panel'
import { PRIMARY_EXPERT_KEYS } from '@/config/expertCatalog'

const mocks = vi.hoisted(() => ({ push: vi.fn(), list: vi.fn(), error: vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }) }))
vi.mock('@/api/panel', () => ({ listPanelRoles: () => mocks.list() }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { error: mocks.error } }))
import ExpertsView from '@/views/agent/ExpertsView.vue'

const roles: PanelRole[] = [...PRIMARY_EXPERT_KEYS, 'product'].map((key) => ({
  key, name: `专家-${key}`, description: `职责-${key}`,
  taskMode: key.startsWith('deploy-') || key === 'architect' ? 'DEPLOY' : 'DIAGNOSE',
  color: '#2563eb', model: '', maxTurns: 2, tools: ['check'], disallowedTools: [], prompt: '',
}))
const button = (page: ReturnType<typeof mount>, text: string) => page.findAll('button').find((b) => b.text().includes(text))!

/** 单测不装 Element Plus：页签按标签渲染成按钮，卡片只铺插槽。 */
const stubs = {
  ModuleTabs: {
    props: ['tabs', 'modelValue'],
    emits: ['update:modelValue'],
    template:
      '<div><button v-for="t in tabs" :key="t.key" @click="$emit(\'update:modelValue\', t.key)">{{ t.label }}</button></div>',
  },
  PanelCard: { template: '<section><slot name="leading" /><slot name="actions" /><slot /></section>' },
  ElSelect: { template: '<div><slot /></div>' },
  ElOption: { template: '<div />' },
  ElDialog: { props: ['modelValue','title'], emits: ['update:modelValue'], template: '<aside v-if="modelValue" role="dialog"><h2>{{ title }}</h2><button @click="$emit(\'update:modelValue\', false)">关闭</button><slot /><slot name="footer" /></aside>' },
}
const mountPage = () => mount(ExpertsView, { global: { stubs } })

describe('专家工作台', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.list.mockResolvedValue({ code: 0, data: roles })
  })

  it('连续尺寸通知只在下一帧调整一次分页，卸载时取消未完成的调整', async () => {
    let resize!: () => void
    const disconnect = vi.fn()
    const frames: FrameRequestCallback[] = []
    const cancel = vi.fn()
    vi.stubGlobal('ResizeObserver', class {
      constructor(callback: () => void) { resize = callback }
      observe() {}
      disconnect = disconnect
    })
    vi.stubGlobal('requestAnimationFrame', (cb: FrameRequestCallback) => frames.push(cb))
    vi.stubGlobal('cancelAnimationFrame', cancel)
    try {
      const wrapper = mount(ExpertsView, { attachTo: document.body, global: { stubs } })
      await flushPromises()
      const pane = wrapper.get<HTMLElement>('.directory-results').element
      const count = () => wrapper.findAll('.ex-card').length
      expect(count()).toBe(8)
      resize()
      pane.style.setProperty('--experts-per-page', '9')
      resize()
      await wrapper.vm.$nextTick()
      expect(count()).toBe(8)
      expect(frames).toHaveLength(1)
      frames[0]!(0)
      await wrapper.vm.$nextTick()
      expect(count()).toBe(9)
      resize()
      wrapper.unmount()
      expect(disconnect).toHaveBeenCalledOnce()
      expect(cancel).toHaveBeenCalledWith(2)
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('领域与任务类型共同筛选，部署方向不混入只读专家', async () => {
    const page = mountPage(); await flushPromises()
    await button(page, '网络与接入').trigger('click')
    await page.get('select[aria-label="任务类型"]').setValue('DEPLOY')
    expect(page.findAll('.ex-card')).toHaveLength(2)
    expect(page.findAll('.ex-card-mode').every(c => c.text().includes('授权'))).toBe(true)
  })

  it('专家职责在弹窗内打开与关闭，不拉长卡片列表', async () => {
    const page = mountPage(); await flushPromises()
    await page.find('.ex-detail-link').trigger('click')
    expect(page.get('[role="dialog"]').text()).toContain('专家-system')
    await button(page, '关闭').trigger('click')
    expect(page.find('[role="dialog"]').exists()).toBe(false)
  })

  it('默认精简列表，可显式展开其他专家；诊断与部署专家合并在同一列表', async () => {
    const page = mountPage()
    await flushPromises()
    expect(page.findAll('.ex-card')).toHaveLength(8)
    await page.get('select[aria-label="任务类型"]').setValue('DEPLOY')
    expect(page.text()).toContain('专家-deploy-ops')
    await page.get('select[aria-label="任务类型"]').setValue('ALL')
    await page.get('.ex-extended input').setValue(true)
    expect(page.findAll('.ex-card')).toHaveLength(8)
  })

  it('召唤团队只提交页面显示的真实成员和正确模式', async () => {
    const page = mountPage()
    await flushPromises()
    await button(page, '专家团').trigger('click')
    await page.get('select[aria-label="任务类型"]').setValue('DEPLOY')
    const card = page.findAll('.ex-team-card').find((c) => c.text().includes('上线方案评审团'))!
    expect(card.findAll('.ex-member')).toHaveLength(4)
    await card.get('.ex-cta').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith(expect.objectContaining({
      name: 'diagnose', query: expect.objectContaining({ mode: 'DEPLOY',
        expertKeys: 'deploy-ops,architect,deploy-security,deploy-container' }),
    }))
  })

  it('支持技能搜索，并明确区分错误与空列表', async () => {
    const page = mountPage()
    await flushPromises()
    const search = page.get('input[aria-label="搜索专家、技能或任务"]')
    await search.setValue('Kubernetes')
    await search.trigger('keydown.enter')
    expect(page.findAll('.ex-name').map(n => n.text())).toEqual([
      '专家-container', '专家-k8s-workload', '专家-k8s-service', '专家-k8s-node',
    ])
    page.unmount()
    mocks.list.mockResolvedValue({ code: 403, message: '没有访问权限' })
    const failed = mountPage()
    await flushPromises()
    expect(failed.get('[role="alert"]').text()).toContain('没有访问权限')
    expect(failed.findAll('.ex-card')).toHaveLength(0)
  })
  it('K8s 卡片不提供问题快捷入口，正常选择专家不预填问题，并保留团队成员与诊断入口', async () => {
    const page = mountPage(); await flushPromises()
    await button(page, 'K8s 集群').trigger('click')
    expect(page.find('.issue-link').exists()).toBe(false)
    expect(page.find('button[aria-label^="按问题排查"]').exists()).toBe(false)
    await page.findAll('.ex-card').find(c => c.text().includes('专家-k8s-service'))!.get('.ex-cta').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith(expect.objectContaining({
      query: expect.objectContaining({ expertKey: 'k8s-service', mode: 'DIAGNOSE' }),
    }))
    expect(mocks.push.mock.calls.at(-1)![0].query).not.toHaveProperty('q')
    await button(page, '专家团').trigger('click')
    expect(page.findAll('.ex-team-card')).toHaveLength(1)
    await page.get('button[aria-label="查看专家-k8s-node的职责"]').trigger('click')
    expect(page.get('[role="dialog"]').text()).toContain('专家-k8s-node')
    await button(page, '关闭').trigger('click')
    await button(page, '启用专家团').trigger('click')
    expect(mocks.push).toHaveBeenCalledWith(expect.objectContaining({
      query: expect.objectContaining({ team: 'k8s-diagnosis-team', expertKeys: 'k8s-workload,k8s-service,k8s-node,app' }),
    }))
  })
  it('只在扩展方向命中时可直接展开该结果，保留关键词', async () => {
    const page = mountPage()
    await flushPromises()
    const search = page.get('input[aria-label="搜索专家、技能或任务"]')
    await search.setValue('专家-product')
    await search.trigger('keydown.enter')
    expect(page.findAll('.ex-card')).toHaveLength(0)
    await button(page,'查看扩展方向的 1 位专家').trigger('click')
    expect(page.findAll('.ex-name').map(n=>n.text())).toEqual(['专家-product'])
    expect(page.get<HTMLInputElement>('input[type=search]').element.value).toBe('专家-product')
    page.unmount()
  })
})

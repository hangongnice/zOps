import { describe, it, expect, vi } from 'vitest'
import { mount, flushPromises, RouterLinkStub } from '@vue/test-utils'

vi.mock('@/api/hostGroup', () => ({
  listHostGroups: vi.fn(async () => ({
    code: 0,
    data: [
      {
        id: 1,
        name: '官网系统',
        description: '业务对象',
        type: 'GROUP',
        hosts: [],
        hostIds: [],
        createdAt: '2026-10-19T00:00:00Z',
        updatedAt: '2026-10-19T00:00:00Z',
      },
      {
        id: 2,
        name: '生产集群',
        description: '三台 Web',
        type: 'CLUSTER',
        hosts: [
          { id: 10, name: 'node-1', host: '10.0.0.1', port: 22 },
          { id: 11, name: 'node-2', host: '10.0.0.2', port: 22 },
        ],
        hostIds: [10, 11],
        createdAt: '2026-10-19T00:00:00Z',
        updatedAt: '2026-10-19T00:00:00Z',
      },
    ],
  })),
  createHostGroup: vi.fn(async () => ({ code: 0, data: {} })),
  updateHostGroup: async () => ({ code: 0, data: {} }),
  deleteHostGroup: async () => ({ code: 0, data: null }),
}))

vi.mock('@/api/collaboration', () => ({ getLocksBatch: vi.fn(async () => ({ code: 0, data: [] })) }))
vi.mock('@/api/host', () => ({
  listHosts: vi.fn(async () => ({ code: 0, data: [{id:11,name:'node-2'}] })),
}))

import HostGroupView from '@/views/host/HostGroupView.vue'

function mountPage() {
  return mount(HostGroupView, {
    global: {
      directives: { loading: {} },
      stubs: {
        Teleport: true,
        'el-dialog': { template: '<div><slot/><slot name="footer"/></div>' },
        RouterLink: RouterLinkStub,
        'el-drawer': { template: '<div><slot /></div>' },
        'el-button': { template: '<button><slot /></button>' },
        'el-select': { template: '<div><slot /></div>' },
        'el-option': { template: '<div><slot /></div>' },
      },
    },
  })
}

describe('资源对象页 · 类型筛选', () => {
  it('勾选、取消再勾选仍按选择顺序提交唯一主机编号数组', async () => {
    const { listHosts } = await import('@/api/host')
    const { createHostGroup } = await import('@/api/hostGroup')
    vi.mocked(listHosts).mockResolvedValueOnce({ code: 0, data: [11, 12, 13].map(id => ({ id, name: 'node-' + id })) } as Awaited<ReturnType<typeof listHosts>>)
    const page = mountPage()
    try {
      await flushPromises()
      await page.findAll('button').find(b => b.text().includes('新建分组'))!.trigger('click')
      await page.get('#hostgroupview-field-1').setValue('次序测试')
      const boxes = page.findAll('.host-pick-row input')
      for (const i of [2, 0, 1, 0, 0]) await boxes[i].setValue(!(boxes[i].element as HTMLInputElement).checked)
      expect(page.findAll('.host-pick-row.on')).toHaveLength(3)
      await page.findAll('button').find(b => b.text() === '保存')!.trigger('click')
      await flushPromises()
      expect(createHostGroup).toHaveBeenCalledWith(expect.objectContaining({ hostIds: [13, 12, 11] }))
    } finally { page.unmount() }
  })

  it.each(['资源对象', '可选主机'])('%s 读取失败提供重试，并且不显示伪空状态', async (target) => {
    if (target === '资源对象') {
      const { listHostGroups } = await import('@/api/hostGroup')
      vi.mocked(listHostGroups).mockRejectedValueOnce(new Error('读取资源对象失败'))
    } else {
      const { listHosts } = await import('@/api/host')
      vi.mocked(listHosts).mockResolvedValueOnce({ code: 403, message: '读取可选主机失败', data: [] })
    }
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('读取' + target + '失败')
    expect(wrapper.text()).not.toContain('暂无资源对象')
    await wrapper.get('[role="alert"] button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('生产集群')
    wrapper.unmount()
  })
  it('默认同时展示业务对象与集群', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const { getLocksBatch } = await import('@/api/collaboration')
    expect(getLocksBatch).toHaveBeenCalledWith('GROUP', [1, 2])
    expect(wrapper.text()).toContain('官网系统')
    expect(wrapper.text()).toContain('生产集群')
    const cards = wrapper.findAll('.group-card')
    expect(cards[0]!.findComponent(RouterLinkStub).exists()).toBe(false)
    expect(cards[1]!.getComponent(RouterLinkStub).props('to')).toEqual({name:'website-clusters',query:{groupId:'2',host:'11'}})

    wrapper.unmount()
  })

  it('切到「集群」只留集群 —— 不再另开一个集群管理页', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const chips = wrapper.findAll('.filter-chip')
    const clusterChip = chips.find((c) => c.text().includes('集群'))
    expect(clusterChip, '应有类型筛选 chip').toBeTruthy()
    await clusterChip!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('生产集群')
    expect(wrapper.text()).not.toContain('官网系统')

    wrapper.unmount()
  })

  it('切到「业务对象」只留业务对象', async () => {
    const wrapper = mountPage()
    await flushPromises()

    const chips = wrapper.findAll('.filter-chip')
    const groupChip = chips.find((c) => c.text().includes('业务对象'))
    await groupChip!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('官网系统')
    expect(wrapper.text()).not.toContain('生产集群')

    wrapper.unmount()
  })
})

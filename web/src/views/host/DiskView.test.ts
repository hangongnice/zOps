import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter, RouterView } from 'vue-router'
import { takeResourceChat } from '@/utils/resourceChat'
import type { DiskList } from '@/api/hostinfo'
import DiskView from '@/views/host/DiskView.vue'

const api = vi.hoisted(() => ({ hosts: vi.fn(), disks: vi.fn() }))
vi.mock('@/api/host', () => ({ listHosts: api.hosts }))
vi.mock('@/api/hostinfo', () => ({ getDisks: api.disks }))
enableAutoUnmount(afterEach)

const hosts = [{ id: 1, name: '主机甲' }, { id: 2, name: '主机乙' }, { id: 3, name: '主机丙' }]
function sample(id: number) {
  const partitions = [['vda1', '/private-root'], ['vdb1', '/archive']].map(([name, path], index) => ({
    filesystem: '/dev/' + name, mountedOn: path!, fsType: 'xfs', size: '50G', used: '30G', avail: '20G',
    usePercent: index ? 90 : 60,
  }))
  const data: DiskList = {
    hostId: id, hostName: hosts.find(h => h.id === id)!.name, partitions,
    devices: ['vda', 'vdb'].map(name => ({ name, type: 'disk', size: '60G', model: 'disk-' + id + '-' + name })),
  }
  return { code: 0, message: '', data }
}

async function openPage(url = '/disks') {
  const blank = { template: '<div />' }
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { name: 'disks', path: '/disks', component: DiskView },
    { name: 'hosts', path: '/hosts', component: blank },
    { name: 'diagnose', path: '/diagnose', component: blank },
  ] })
  await router.push(url)
  const wrapper = mount(RouterView, { global: { plugins: [router] } })
  await flushPromises()
  return { router, wrapper }
}

beforeEach(() => {
  api.hosts.mockReset().mockResolvedValue({ code: 0, data: hosts })
  api.disks.mockReset().mockImplementation(async (id: number) => sample(id))
})

describe('磁盘管理', () => {
  it('切换到第二台的非默认设备，只把这一盘存为待发送草稿，返回时定位原主机原设备', async () => {
    const { router, wrapper } = await openPage()
    await wrapper.get('select[aria-label="选择目标主机"]').setValue('2')
    await flushPromises()
    const diskButton = wrapper.findAll('nav[aria-label="设备目录"] button').find(b => b.text().includes('vdb'))!
    await diskButton.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ hostId: '2', device: 'vdb' })
    expect(wrapper.get('[aria-label="磁盘详情"] h2').text()).toBe('vdb')
    await wrapper.findAll('button').find(b => b.text() === 'AI 解读磁盘')!.trigger('click')
    await flushPromises()
    const route = router.currentRoute.value
    expect(route.name).toBe('diagnose')
    expect(Object.keys(route.query)).toEqual(['resource'])
    const handoff = takeResourceChat(route.query.resource)
    expect(handoff).toMatchObject({ target: { hostId: 2 }, start: false, materialSource: { kind: 'disk', hostId: 2, device: 'vdb' } })
    expect(handoff!.prompt).toContain('/archive')
    expect(handoff!.prompt).not.toContain('/private-root')
    expect(handoff!.prompt).not.toContain('vda')
    expect(takeResourceChat(route.query.resource)).toBeNull()
    api.disks.mockClear()
    await router.push('/disks?hostId=2&device=vdb')
    await flushPromises()
    expect(api.disks.mock.calls).toEqual([[2]])
    expect(wrapper.get('[aria-label="磁盘详情"]').text()).toContain('disk-2-vdb')
  })

  it('直达不可访问的主机不会改读首台，设备消失时不会将默认设备拿去分析', async () => {
    const { router, wrapper } = await openPage('/disks?hostId=99&device=vdb')
    expect(wrapper.text()).toContain('原主机已移除或无权访问')
    expect(api.disks).not.toHaveBeenCalled()
    await router.push('/disks?hostId=2&device=removed')
    await flushPromises()
    expect(api.disks.mock.calls).toEqual([[2]])
    expect(wrapper.get('[role="alert"]').text()).toContain('未找到原设备')
    expect(wrapper.text()).not.toContain('AI 解读磁盘')
  })

  it('旧主机的慢响应不能覆盖新选择', async () => {
    let finish!: (value: ReturnType<typeof sample>) => void
    api.disks.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    const { wrapper } = await openPage('/disks?hostId=1')
    await wrapper.get('select[aria-label="选择目标主机"]').setValue('2')
    await flushPromises()
    finish(sample(1))
    await flushPromises()
    expect(wrapper.get('[aria-label="磁盘详情"]').text()).toContain('disk-2-vda')
    expect(wrapper.text()).not.toContain('disk-1-vda')
  })

  it('原主机是最后一台可见主机时，回到原设备仍提示来源不可用', async () => {
    api.hosts.mockResolvedValue({ code: 0, data: [] })
    const { wrapper } = await openPage('/disks?hostId=2&device=vdb')
    expect(wrapper.text()).toContain('原主机已移除或无权访问')
    expect(wrapper.text()).not.toContain('尚未添加主机')
    expect(api.disks).not.toHaveBeenCalled()
  })

  it('只读取勾选主机，按主机展示失败原因，重试只重读失败主机', async () => {
    const { wrapper, router } = await openPage()
    const reading = sample(1)
    reading.data.devices.push({ name: 'sr0', type: 'rom', size: '1G', model: '' })
    reading.data.partitions.push({ filesystem: '/dev/sr0', mountedOn: '/readonly-image', fsType: 'iso9660',
      size: '1G', used: '1G', avail: '0', usePercent: 100 })
    reading.data.partitions.push({ filesystem: '/dev/loop9', mountedOn: '/snap/image', fsType: 'squashfs',
      size: '1G', used: '1G', avail: '0', usePercent: 100 })
    api.disks.mockClear().mockImplementation(async (id: number) =>
      id === 2 ? { code: 502, message: '主机乙连接超时' } : reading)
    await wrapper.findAll('button').find(b => b.text() === '多机对比')!.trigger('click')
    await wrapper.get('input[type="checkbox"][value="2"]').setValue(true)
    await wrapper.findAll('button').find(b => b.text() === '读取对比')!.trigger('click')
    await flushPromises()
    expect(api.disks.mock.calls).toEqual([[1], [2]])
    const results = wrapper.get('[aria-label="主机磁盘对比结果"]')
    const rows = results.findAll('.reading')
    expect(rows[0]!.text()).toContain('已读取')
    expect(rows[0]!.text()).toContain('/archive')
    expect(rows[0]!.text()).not.toContain('/readonly-image')
    expect(rows[0]!.text()).not.toContain('/snap/image')
    expect(rows[1]!.text()).toContain('读取失败')
    expect(rows[1]!.text()).toContain('主机乙连接超时')
    expect(results.text()).not.toContain('主机丙')
    api.disks.mockClear().mockResolvedValue(sample(2))
    await rows[1]!.findAll('button').find(b => b.text() === '重试')!.trigger('click')
    await flushPromises()
    expect(api.disks.mock.calls).toEqual([[2]])
    expect(rows[1]!.text()).toContain('已读取')
    await rows[1]!.findAll('button').find(b => b.text() === '查看磁盘')!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ hostId: '2', device: 'vdb' })
    expect(wrapper.get('[aria-label="磁盘详情"]').text()).toContain('disk-2-vdb')
    api.disks.mockClear()
    await wrapper.findAll('button').find(b => b.text() === '多机对比')!.trigger('click')
    await flushPromises()
    const retained = wrapper.get('[aria-label="主机磁盘对比结果"]')
    expect(retained.findAll('.reading')).toHaveLength(2)
    expect(retained.findAll('.reading').every(row => row.text().includes('已读取'))).toBe(true)
    expect(api.disks).not.toHaveBeenCalled()
  })
})

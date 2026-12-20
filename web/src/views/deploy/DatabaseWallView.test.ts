import { enableAutoUnmount, flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import DatabaseWallView from '@/views/deploy/DatabaseWallView.vue'

const mocks = vi.hoisted(() => ({ hosts: vi.fn(), list: vi.fn(), detect: vi.fn(), load: vi.fn() }))
vi.mock('@/api/host', () => ({ listHosts: mocks.hosts }))
vi.mock('@/api/database', () => ({ listDbInstances: mocks.list, detectDatabases: mocks.detect, databaseLoads: mocks.load }))
const ok = (data: unknown) => ({ code: 0, data })
const instance = (id: number, hostId = id) => ({ id, name: '实例-' + id, hostName: '宿主-' + hostId, hostId, engine: 'mysql', port: 3306 })
const wall = () => mount(DatabaseWallView, { global: { stubs: { RouterLink: RouterLinkStub } } })
const batch = (databases: object[], seconds = 0) => ok({sampledAt:new Date(1_780_000_000_000 + seconds*1000).toISOString(), databases})
enableAutoUnmount(afterEach)
beforeEach(() => {
  vi.useFakeTimers({ toFake:['setInterval','clearInterval'] })
  mocks.hosts.mockReset().mockResolvedValue(ok([]))
  mocks.list.mockReset().mockResolvedValue(ok([instance(1)]))
  mocks.detect.mockReset().mockResolvedValue(ok({services:[],warnings:[]}))
  mocks.load.mockReset()
})
afterEach(() => vi.useRealTimers())

describe('业务库分屏', () => {
  it('同实例两个库独立计算速率，消失的库移除', async () => {
    mocks.load.mockResolvedValueOnce(batch([{name:'halo',total:0},{name:'idle',total:10}]))
      .mockResolvedValueOnce(batch([{name:'halo',total:60},{name:'idle',total:10}],15))
      .mockResolvedValueOnce(batch([{name:'halo',total:1}],30))
    const w = wall()
    await flushPromises()
    expect(w.findAll('h2').map(c => c.text())).toEqual(['halo','idle'])
    await vi.advanceTimersByTimeAsync(15000)
    expect(w.findAll('.wall-tile').map(c => c.findAll('strong')[1]!.text())).toEqual(['4','0'])
    expect(mocks.load).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(15000)
    expect(w.findAll('h2')).toHaveLength(1)
    expect(w.text()).toContain('等待第二次采样')
  })
  it('跨实例同名库有独立卡片，Redis 数据缺失不当成零', async () => {
    mocks.list.mockResolvedValue(ok([1,2].map(i=>({...instance(i),engine:'redis'}))))
    mocks.load.mockResolvedValue(batch([{name:'db0',keys:4,expires:0}]))
    const w=wall()
    await flushPromises()
    expect(w.findAll('h2').map(c=>c.text())).toEqual(['db0','db0'])
    expect(w.findAll('.wall-tile')[0]!.findAll('strong').map(c=>c.text())).toEqual(['4','0','—'])
    expect(w.text()).not.toContain('命令/秒')
  })
  it('读取失败后撤下旧样本并给出具体原因', async () => {
    mocks.load.mockResolvedValueOnce(batch([{name:'halo',total:3}])).mockResolvedValueOnce({code:403,message:'缺少读取权限'})
    const w=wall()
    await flushPromises()
    await vi.advanceTimersByTimeAsync(15000)
    expect(w.findAll('h2')).toHaveLength(0)
    expect(w.text()).toContain('缺少读取权限')
  })
})

import { enableAutoUnmount, flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { h, KeepAlive, nextTick, ref } from 'vue'
import type { HostSummary } from '@/api/monitor'
import MonitorWallView from '@/views/host/MonitorWallView.vue'

const summary = vi.hoisted(() => vi.fn())
const history = vi.hoisted(() => vi.fn())
vi.mock('@/api/monitor', () => ({ getMonitorSummary: summary }))
vi.mock('@/api/metric', () => ({ getHostMetrics: history }))

function host(id: number, overrides: Partial<HostSummary> = {}) {
  return {
    hostId: id, name: `node-${String(id).padStart(3, '0')}`, address: `10.0.0.${id}:22`,
    status: 'online', stale: false, collectedAt: new Date().toISOString(),
    lastCheckAt: new Date().toISOString(), cpu: 18, mem: 32, disk: 40, load1: 0.3,
    openAlerts: 0, ...overrides,
  }
}

function response(hosts: ReturnType<typeof host>[]) {
  return {
    code: 0, data: {
      total: hosts.length, online: hosts.filter(h => h.status === 'online').length,
      offline: hosts.filter(h => h.status === 'offline').length,
      unknown: hosts.filter(h => h.status === 'unknown').length, openAlerts: 0, hosts,
    },
  }
}

const page = () => mount(MonitorWallView, { global: { stubs: { RouterLink: RouterLinkStub } } })
const density = 'select[aria-label="每屏主机数"]'
const tiles = '.wall-tile'
enableAutoUnmount(afterEach)
beforeEach(() => {
  summary.mockReset()
  history.mockReset().mockResolvedValue({ code: 0, data: { points: [] } })
})
afterEach(() => vi.useRealTimers())

describe('多主机监控大屏', () => {
  it.each([[3, 4], [8, 9], [37, 16]])('为 %i 台主机选择每屏 %i 台', async (count, size) => {
    summary.mockResolvedValue(response(Array.from({ length: count }, (_, i) => host(i + 1))))
    const wall = page()
    await flushPromises()
    expect(wall.get<HTMLSelectElement>(density).element.value).toBe(String(size))
    expect(wall.findAll(tiles)).toHaveLength(Math.min(count, size))
    expect(history).toHaveBeenCalledTimes(size === 4 ? count : 0)
  })

  it('37 台主机切换到每屏 25 台后，两屏完整显示且只读取一次摘要', async () => {
    const hosts = Array.from({ length: 37 }, (_, i) => host(i + 1))
    summary.mockResolvedValue(response(hosts))
    const wall = page()
    await flushPromises()
    await wall.get(density).setValue('25')
    const first = wall.findAll(tiles)
    expect(first).toHaveLength(25)
    const firstNames = first.map(tile => tile.text().match(/node-\d{3}/)?.[0])
    await wall.get('button[aria-label="下一屏"]').trigger('click')
    const last = wall.findAll(tiles)
    expect(last).toHaveLength(12)
    const lastNames = last.map(tile => tile.text().match(/node-\d{3}/)?.[0])
    expect([...firstNames, ...lastNames].sort()).toEqual(hosts.map(h => h.name))
    expect(summary).toHaveBeenCalledTimes(1)
  })

  it('零占用有数值，过期和缺失指标留空，探测过期仍可显示新采样', async () => {
    const missing = { cpu: null, mem: null, disk: null, load1: null }
    summary.mockResolvedValue(response([
      host(1, { cpu: 0, mem: null }),
      host(2, { status: 'offline', stale: true, ...missing }),
      host(3, { status: 'unknown', stale: true, cpu: 87 }),
      host(4, { status: 'unknown', collectedAt: null, ...missing }),
    ]))
    const wall = page()
    await flushPromises()
    const tile = (id: string) => wall.findAll(tiles).find(row => row.text().includes(id))!.text()
    expect(tile('node-001')).toMatch(/\b0(?:\.0)?\s*%/)
    expect(tile('node-001')).toContain('—')
    expect(tile('node-002')).toContain('离线')
    expect(tile('node-002')).toContain('采样过期')
    expect(tile('node-002')).toContain('—')
    expect(tile('node-002')).not.toMatch(/\d\s*%/)
    expect(tile('node-003')).toMatch(/87(?:\.0)?\s*%/)
    expect(tile('node-003')).not.toContain('采样过期')
    expect(tile('node-004')).toContain('暂无采样')
  })

  it('摘要刷新失败显示具体错误，手动重试读取最新主机', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'setTimeout', 'clearTimeout'] })
    summary.mockResolvedValueOnce(response([host(1)]))
      .mockResolvedValueOnce({ code: 503, message: '监控服务暂时不可用' })
      .mockResolvedValueOnce(response([host(2)]))
    const wall = page()
    await flushPromises()
    expect(wall.get(tiles).text()).toContain('node-001')
    await vi.advanceTimersByTimeAsync(10_000)
    await flushPromises()
    expect(wall.text()).toContain('监控服务暂时不可用')
    expect(wall.text()).toContain('上次成功采样')
    expect(wall.get(tiles).text()).toContain('node-001')
    await wall.findAll('button').find(button => button.text().includes('重试'))!.trigger('click')
    await flushPromises()
    expect(wall.get(tiles).text()).toContain('node-002')
    expect(wall.text()).not.toContain('监控服务暂时不可用')
    expect(summary).toHaveBeenCalledTimes(3)
    wall.unmount()
    await vi.advanceTimersByTimeAsync(30_000)
    expect(summary).toHaveBeenCalledTimes(3)
  })

  it('锁定标签切走后停止轮询，返回时只启动一份轮询', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    summary.mockResolvedValue(response([]))
    const shown = ref(true)
    mount({ render: () => h(KeepAlive, null, () => shown.value ? h(MonitorWallView) : null) }, {
      global: { stubs: { RouterLink: RouterLinkStub } },
    })
    await flushPromises()
    expect(summary).toHaveBeenCalledTimes(1)
    shown.value = false
    await nextTick()
    await vi.advanceTimersByTimeAsync(30_000)
    expect(summary).toHaveBeenCalledTimes(1)
    shown.value = true
    await nextTick()
    await flushPromises()
    expect(summary).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(10_000)
    expect(summary).toHaveBeenCalledTimes(3)
  })

  it('浏览器切到后台即停止轮询，回来后忽略切走前的慢响应', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible')
    try {
      let finish!: (value: ReturnType<typeof response>) => void
      summary.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
        .mockResolvedValue(response([host(2)]))
      const wall = page()
      await flushPromises()
      visibility.mockReturnValue('hidden')
      document.dispatchEvent(new Event('visibilitychange'))
      await vi.advanceTimersByTimeAsync(30_000)
      expect(summary).toHaveBeenCalledTimes(1)
      visibility.mockReturnValue('visible')
      document.dispatchEvent(new Event('visibilitychange'))
      await flushPromises()
      expect(wall.get(tiles).text()).toContain('node-002')
      finish(response([host(1)]))
      await flushPromises()
      expect(wall.get(tiles).text()).toContain('node-002')
      expect(summary).toHaveBeenCalledTimes(2)
    } finally {
      visibility.mockRestore()
    }
  })
})

it.each([16, 25])('120 台监控主机每屏最多 %i 块，翻屏完整覆盖全部主机', async pageSize => {
  const hosts = Array.from({ length: 120 }, (_, i) => host(i + 1))
  summary.mockResolvedValue(response(hosts))
  const wall = page()
  await flushPromises()
  await wall.get(density).setValue(String(pageSize))
  const seen: string[] = []
  for (let index = 0; index < Math.ceil(120 / pageSize); index++) {
    const visible = wall.findAll(tiles)
    expect(visible).toHaveLength(Math.min(pageSize, 120 - index * pageSize))
    seen.push(...visible.map(tile => tile.text().match(/node-\d{3}/)![0]))
    if (index < Math.ceil(120 / pageSize) - 1) await wall.get('button[aria-label="下一屏"]').trigger('click')
  }
  expect(seen).toEqual(hosts.map(h => h.name))
  expect(summary).toHaveBeenCalledOnce()
  expect(history).not.toHaveBeenCalled()
})

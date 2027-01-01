import { h, nextTick, ref } from 'vue'
import { mount, flushPromises } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useLiveFleet } from './useLiveFleet'

const request = vi.hoisted(() => vi.fn())
vi.mock('@/api/monitor', () => ({getLiveSnapshot: request}))
function success(cpu: number) {
  const at = '2026-12-12T23:12:12Z'
  const sample = {hostId: 1, cpu, mem: 50, disk: 31, at}
  return {code: 0, data: {start: at, end: at, summary: {total: 1, hosts:[{...sample,collectedAt:at}]}, samples:[sample]}}
}
function setup() {
  const paused = ref(false)
  const wrapper = mount({setup() {
    const live = useLiveFleet(paused)
    return () => h('p', live.error.value || [live.trend.value[0]?.cpu,live.summary.value?.hosts[0]?.cpu].join('/'))
  }})
  return {wrapper, paused}
}

describe('总览自动刷新', () => {
  beforeEach(() => { vi.useFakeTimers(); request.mockReset() })
  afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks() })
  it('超大列表取最近有效时间，个别坏时间戳不影响其他主机', async () => {
    const snapshot = success(1)
    const host = snapshot.data.summary.hosts[0]
    snapshot.data.summary.hosts = Array(200_000).fill(host)
    snapshot.data.summary.hosts[0] = {...host, collectedAt:'2026-12-12T23:13:59Z'}
    snapshot.data.summary.hosts[1] = {...host, collectedAt:'invalid'}
    request.mockResolvedValueOnce(snapshot)
    const wrapper = mount({setup() {
      const live = useLiveFleet(ref(false))
      return () => h('p', live.stamp.value)
    }})
    try {
      await flushPromises()
      expect(wrapper.text()).toBe(new Date(snapshot.data.summary.hosts[0].collectedAt)
        .toLocaleTimeString('zh-CN', {hour12:false}))
    } finally { wrapper.unmount() }
  })
  it('按服务端时间拉取增量，后台停止，恢复后重新读取全窗',async()=>{
    const hidden = vi.spyOn(document,'hidden','get').mockReturnValue(false)
    request.mockResolvedValueOnce(success(3)).mockResolvedValue(success(5))
    const {wrapper} = setup()
    await flushPromises()
    expect(wrapper.text()).toBe('3/3')
    await vi.advanceTimersByTimeAsync(2000)
    expect(request.mock.calls[1][0]).toBe(Date.parse(success(5).data.end))
    expect(wrapper.text()).toBe('5/5')
    hidden.mockReturnValue(true)
    document.dispatchEvent(new Event('visibilitychange'))
    await vi.advanceTimersByTimeAsync(10000)
    expect(request).toHaveBeenCalledTimes(2)
    hidden.mockReturnValue(false)
    document.dispatchEvent(new Event('visibilitychange'))
    await flushPromises()
    expect(request.mock.calls[2][0]).toBe(0)
    wrapper.unmount()
    await vi.advanceTimersByTimeAsync(10000)
    expect(request).toHaveBeenCalledTimes(3)
  })
  it('慢请求不重入，迟到的响应不会覆盖恢复后的新结果', async()=>{
    let finish!: (s:unknown)=>void
    request.mockImplementationOnce(()=>new Promise(r=>{finish=r})).mockResolvedValue(success(20))
    const {wrapper,paused}=setup()
    await vi.advanceTimersByTimeAsync(6000)
    expect(request).toHaveBeenCalledTimes(1)
    paused.value=true
    await nextTick()
    expect(request.mock.calls[0][1].aborted).toBe(true)
    paused.value=false
    await flushPromises()
    finish(success(7))
    await flushPromises()
    expect(wrapper.text()).toBe('20/20')
    wrapper.unmount()
  })
  it('读取失败不保留旧指标冒充实时值，重试后恢复',async()=>{
    request.mockResolvedValueOnce(success(3)).mockRejectedValueOnce(new Error('读取失败')).mockResolvedValue(success(40))
    const {wrapper} = setup()
    await flushPromises()
    await vi.advanceTimersByTimeAsync(2000)
    expect(wrapper.text()).toContain('读取失败')
    await vi.advanceTimersByTimeAsync(5000)
    expect(wrapper.text()).toBe('40/40')
    wrapper.unmount()
  })
})

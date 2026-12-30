import { mount, flushPromises } from '@vue/test-utils'
import { it, expect, vi } from 'vitest'
import Trend from './Trend.vue'

const history = vi.hoisted(() => vi.fn())
vi.mock('@/api/http', () => ({
  http: { get: history }, unwrapResult: (p: unknown) => p, toErrorText: () => '读取失败'
}))
const at = (s: number) => new Date(1700000000000 + s * 1000).toISOString()
const live = [0, 12, 74, 86].map(s => ({at: at(s), cpu: s, mem: 45, hosts: 3}))

it('按实际采样覆盖标记部分主机缺测，用不同线型区分指标，保留零值', async()=>{
  const t=mount(Trend,{props:{refresh:0,live:live.map(p=>({...p,disk:0})),current:true,total:5}})
  expect(t.get('.sample-coverage.partial').text()).toBe('3 / 5 台采样')
  expect(t.get('.rz-leg').text()).toContain('0.0%')
  expect(new Set(t.findAll('polyline').map(line=>line.attributes('stroke-dasharray'))).size).toBe(3)
  await t.setProps({total:3})
  expect(t.find('.sample-coverage.partial').exists()).toBe(false)
  t.unmount()
})

it('实时模式按采集间隔断线，失去新鲜度时移除实时标记', async () => {
  const t = mount(Trend, {props: {refresh: 0, live, current: true}})
  expect(t.findAll('polyline')).toHaveLength(4)
  expect(t.findAll('.live-point')).toHaveLength(2)
  await t.setProps({ current: false })
  expect(t.findAll('.live-point')).toHaveLength(0)
  expect(t.text()).toContain('等待新采样')
  expect(history).not.toHaveBeenCalled()
  t.unmount()
})

it('切回实时后不受迟到的历史响应影响', async () => {
  let finish!: (p: unknown) => void
  history.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
  const t = mount(Trend, {props: {refresh: 1, live, current: true}})
  const buttons = t.findAll('.rz-seg button')
  await buttons[1].trigger('click')
  expect(history.mock.calls[0][1].params.hours).toBe(1)
  await buttons[0].trigger('click')
  expect(history.mock.calls[0][1].signal.aborted).toBe(true)
  finish({points: []})
  await flushPromises()
  expect(t.get('.rz-leg').text()).toContain('86.0%')
  expect(t.find('.rz-plot').exists()).toBe(true)
  t.unmount()
})

it('实时缺口明确说明时长，光标在空档中不显示邻近的采样值，退出后恢复', async () => {
  const t = mount(Trend, { props:{refresh:0,live,current:true} })
  expect(t.findAll('.sample-gap')).toHaveLength(1)
  expect(t.get('.sample-gap').text()).toContain('1 分 2 秒')
  const plot=t.get('.rz-plot')
  vi.spyOn(plot.element,'getBoundingClientRect').mockReturnValue(new DOMRect(0,0,860,200))
  await plot.trigger('pointermove',{clientX:400})
  expect(t.find('.rz-cursor').exists()).toBe(false)
  expect(t.get('.gap-detail').text()).toContain('暂无采样')
  expect(t.get('.gap-detail span').text()).toContain(' – ')
  expect(plot.attributes('aria-description')).toContain('1 分 2 秒')
  await plot.trigger('pointermove',{clientX:120})
  expect(t.find('.gap-detail').exists()).toBe(false)
  expect(t.get('.rz-cursor').text()).toContain('12.0%')
  await plot.trigger('pointermove',{clientX:400})
  await plot.trigger('keydown',{key:'End'})
  expect(t.get('.rz-cursor').text()).toContain('86.0%')
  expect(plot.attributes('aria-valuetext')).toContain('CPU 86.0%')
  expect(plot.attributes('aria-valuetext')).toContain('3 台采样')
  await plot.trigger('pointermove',{clientX:400})
  await t.setProps({live:live.slice(2)})
  expect(t.find('.gap-detail').exists()).toBe(false)
  expect(t.find('.sample-gap').exists()).toBe(false)
  t.unmount()
})

it('恰好 30 秒不标缺口，多个长间隔分别标记，历史汇总不套用实时阈值',async()=>{
  const points=[0,30,90,128].map(s=>({at:at(s),cpu:0,mem:40,disk:30}))
  const t=mount(Trend,{props:{refresh:0,live:points,current:true}})
  expect(t.findAll('.sample-gap').map(g=>g.text())).toEqual(['暂无采样间隔 1 分','暂无采样间隔 38 秒'])
  history.mockResolvedValueOnce({points})
  await t.findAll('.rz-seg button')[1].trigger('click')
  await flushPromises()
  expect(t.find('.sample-gap').exists()).toBe(false)
  expect(t.findAll('polyline')).toHaveLength(3)
  t.unmount()
})

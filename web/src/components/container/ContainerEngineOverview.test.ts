import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import type { ContainerOverview } from '@/api/container'
import ContainerEngineOverview from './ContainerEngineOverview.vue'

function page(rows: ContainerOverview['disk']) {
  const snapshot = { hostName: '网关', total:4, running:3, dockerVersion:'27.5', disk:rows,
    images:[], composeList:[], networkList:[], volumeList:[] } as unknown as ContainerOverview
  return mount(ContainerEngineOverview,{props:{snapshot, attention:1, mirrors:'未配置', loading:false}})
}
describe('Docker 运行概况', () => {
  it('比较容量时换算单位，0B、未知值保留不同含义', () => {
    const w = page([{type:'Images',size:'2GB',reclaimable:'1GB (50%)'}, {type:'Containers',size:'500MB',reclaimable:'0B'}, {type:'Build Cache',size:'N/A',reclaimable:'N/A'}])
    const bars = w.findAll('.gauge')
    expect(bars[0]?.get('i').attributes('style')).toContain('100%')
    expect(bars[1]?.get('i').attributes('style')).toContain('25%')
    expect(bars[2]?.find('i').exists()).toBe(false)
    expect(w.text()).toContain('0B')
    expect(w.text()).toContain('构建缓存')
    expect(w.text()).toContain('未知')
  })
  it('需关注进入相应筛选、资源索引能定位五个功能域', async () => {
    const w = page([])
    expect(w.text()).toContain('未能读取空间用量')
    await w.findAll('button').find(b => b.text().includes('需关注'))!.trigger('click')
    expect(w.emitted('filter')).toEqual([['attention']])
    const buttons = w.findAll('nav button')
    expect(buttons).toHaveLength(5)
    for (const b of buttons) await b.trigger('click')
    expect(w.emitted('navigate')).toEqual([['compose'],['images'],['networks'],['volumes']])
    expect(w.emitted('filter')).toContainEqual([''])
  })
})

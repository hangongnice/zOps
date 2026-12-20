import { computed, ref } from 'vue'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { mount, RouterLinkStub } from '@vue/test-utils'
import type { HostSummary } from '@/api/monitor'
import FleetLeaders from './FleetLeaders.vue'
import Trend from './Trend.vue'
import type { Destination } from './navigation'
import { useShortcuts } from './shortcuts'
import { liveTrend } from './live'

const global = {stubs:{RouterLink:RouterLinkStub}}
const host = (id:number, name:string, extra:Partial<HostSummary>={}) => ({
  hostId:id, name, stale:false, status:'online', cpu:0, mem:null, disk:null, ...extra
} as HostSummary)

describe('总览资源比较',()=>{
 it('分别比较，不把失联、过期或缺测数据当成可用值',()=>{
   const w=mount(FleetLeaders,{global,props:{hosts:[
    host(1,'A',{disk:22}),host(2,'B',{mem:32,cpu:0,disk:41}),
    host(3,'Old',{stale:true,cpu:99,disk:98}),host(4,'Down',{status:'offline',mem:99})
   ]}})
   const links=w.findAllComponents(RouterLinkStub)
   expect(links.map(b=>b.get('strong').text())).toEqual(['A','B','B'])
   expect(links.map(b=>b.get('b').text())).toEqual(['0.0%','32.0%','41.0%'])
   expect(links[1].props('to')).toEqual({name:'host-detail',params:{id:2}})
   w.unmount()
 })
 it('暂无数据时提供接入入口，已有主机则提示等待',async()=>{
   const w=mount(FleetLeaders,{global,props:{hosts:[]}})
   expect(w.getComponent(RouterLinkStub).props('to')).toBe('/hosts')
   await w.setProps({hosts:[host(1,'A',{cpu:null})]})
   expect(w.text()).toContain('等待在线主机')
   expect(w.find('.leader').exists()).toBe(false)
   w.unmount()
 })
 it('可单看任一指标，再点击最后一个已选指标可恢复全部',async()=>{
   const live=liveTrend([1,2].map(id=>({hostId:id,at:new Date(1700000000000).toISOString(),cpu:2,mem:11,disk:id===1?40:60})))
   expect(live[0].disk).toBe(50)
   const w=mount(Trend,{props:{live,current:true,refresh:0}})
   const controls=w.findAll('.rz-leg button')
   expect(controls).toHaveLength(3)
   await controls[0].trigger('click')
   await controls[1].trigger('click')
   expect(w.findAll('.live-point')).toHaveLength(1)
   expect(controls[2].text()).toContain('50.0%')
   await controls[2].trigger('click')
   expect(w.findAll('.live-point')).toHaveLength(3)
   w.unmount()
 })
})
describe('常用入口',()=>{
 const key='ridge.quick.summit_test'
 afterEach(()=>{ vi.unstubAllGlobals();vi.restoreAllMocks();localStorage.removeItem(key) })
 it('按当前账号、当前可见功能恢复，支持取消固定',()=>{
  const list=ref<Destination[]>([{key:'monitor',title:'资源监控',icon:'activity'}])
  const pages=computed(()=>list.value)
  const a=useShortcuts('summit_test',pages)
  a.toggle('unknown')
  a.toggle('monitor')
  const b=useShortcuts('summit_test',pages)
  expect(b.shortcuts.value.map(i=>i.key)).toEqual(['monitor'])
  expect(useShortcuts('another_test',pages).shortcuts.value).toEqual([])
  list.value=[]
  expect(a.shortcuts.value).toEqual([])
  list.value=[{key:'monitor',title:'资源监控',icon:'activity'}]
  b.toggle('monitor')
  expect(useShortcuts('summit_test',pages).shortcuts.value).toEqual([])
 })
 it('存储不可用时保留本地会话选择',()=>{
  const a=useShortcuts('summit_test',computed(()=>[{key:'monitor',title:'资源监控',icon:'activity'}]))
  vi.stubGlobal('localStorage', { setItem: () => { throw new Error('denied') } })
  a.toggle('monitor')
  expect(a.persisted.value).toBe(false)
  expect(a.shortcuts.value).toHaveLength(1)
 })
})

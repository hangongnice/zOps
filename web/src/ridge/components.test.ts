import { describe,it,expect } from 'vitest'
import { mount } from '@vue/test-utils'
import { compareHosts,cycle,searchScope,type SortRule } from './ordering'
import PanelPager from '@/components/panel/PanelPager.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import type {HostSummary} from '@/api/monitor'

describe('运行版组件交互',()=>{
 it('对相同数值使用上一排序字段，未采集的主机放在最后',()=>{
   const rows=[{name:'b',cpu:46},{name:'a',cpu:46},{name:'c',cpu:null},{name:'d',cpu:74}] as HostSummary[]
   let by:SortRule[]=cycle(cycle([],'name'),'cpu')
   const ordered=()=>[...rows].sort((a,b)=>compareHosts(a,b,by)).map(x=>x.name).join('')
   expect(ordered()).toBe('dabc')
   by=cycle(by,'cpu')
   expect(ordered()).toBe('abdc')
   by=cycle(by,'cpu')
   expect(ordered()).toBe('abcd')
   by=cycle(cycle(by,'name'),'name')
   expect(ordered()).toBe('bacd')
 })
 it('中文英文搜索前缀及全角冒号只匹配已知范围',()=>{
   expect(searchScope('HOST: app')).toEqual({scope:2,text:'app'})
   expect(searchScope('主机：')).toEqual({scope:2,text:''})
   expect(searchScope('功能: 证书')).toEqual({scope:1,text:'证书'})
   expect(searchScope('page:K8s')).toEqual({scope:1,text:'K8s'})
   expect(searchScope('host-01:22')).toBeNull()
 })
 it('省略按钮给出实际区间并跳至区间内的页',async()=>{
   const view=mount(PanelPager,{props:{page:10,pageSize:10,total:300,pagerCount:7}})
   const gaps=view.findAll('.p-pager-gap')
   expect(gaps.length).toBe(2)
   for (const [i,gap] of gaps.entries()){
     const match=gap.attributes('aria-label')!.match(/\d+/g)!.map(Number)
     expect(match[2]).toBeGreaterThanOrEqual(match[0])
     expect(match[2]).toBeLessThanOrEqual(match[1])
     await gap.trigger('click')
     expect(view.emitted('update:page')![i]).toEqual([match[2]-1])
   }
   view.unmount()
 })
 it('方向键跳过不可用页签，只移动焦点，不意外触发操作',async()=>{
   const v=mount(ModuleTabs,{attachTo:document.body,props:{modelValue:'a',tabs:[{key:'a',label:'列表'},{key:'b',label:'受限',disabled:true},{key:'c',label:'记录'}]}})
   const tabs=v.findAll('button')
   await tabs[0].trigger('keydown',{key:'ArrowRight'})
   expect(document.activeElement).toBe(tabs[2].element)
   expect(v.emitted('update:modelValue')).toBeUndefined()
   await tabs[2].trigger('click')
   expect(v.emitted('update:modelValue')).toEqual([['c']])
   v.unmount()
 })
})

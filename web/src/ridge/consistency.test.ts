import {afterEach,describe,expect,it,vi} from 'vitest'
import {mount,RouterLinkStub} from '@vue/test-utils'
import {nextTick} from 'vue'
import RidgeNav from './RidgeNav.vue'
import Fleet from './Fleet.vue'
import HostSetupLink from '@/components/HostSetupLink.vue'
import EmptyState from '@/components/EmptyState.vue'
import {useEdition} from '@/composables/useEdition'
import type {HostSummary} from '@/api/monitor'

vi.mock('@/stores/auth',()=>({useAuthStore:()=>({username:'ui_test'})}))
vi.mock('vue-router',async orig=>({...await orig<typeof import('vue-router')>(),
 useRoute:()=>({name:'groups',query:{},fullPath:'/groups'}),useRouter:()=>({push:vi.fn()})}))
const global={stubs:{RouterLink:RouterLinkStub}}
const groups=[{title:'功能',items:[['hosts','主机管理'],['experts','专家团'],['monitor','监控'],['terminal','终端']]}]
afterEach(()=>{vi.useRealTimers();vi.unstubAllGlobals()})
describe('分组导航与状态入口',()=>{
 it('从当前路由进入时不撑高导航；点击、Esc、键盘和选择后关闭均可用', async()=>{
  vi.stubGlobal('innerWidth',1224)
  const w=mount(RidgeNav,{props:{groups}})
  const btn=w.get('[aria-label="主机与系统"]')
  expect(document.querySelector('#zops-flyout')).toBeNull()
  await btn.trigger('click')
  await nextTick()
  expect(w.find('.fly-list').exists()).toBe(false)
  expect(document.querySelector('.fly-option[aria-current=page]')?.textContent).toContain('主机分组')
  document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape'}))
  await nextTick()
  expect(document.querySelector('#zops-flyout')).toBeNull()
  await btn.trigger('keydown',{key:'ArrowRight'})
  await nextTick()
  await nextTick()
  const choice=document.querySelector<HTMLButtonElement>('.fly-option')
  expect(document.activeElement).toBe(choice)
  choice?.click()
  await nextTick()
  expect(w.emitted('navigate')).toEqual([['groups']])
  expect(document.querySelector('#zops-flyout')).toBeNull()
  w.unmount()
 })
 it('鼠标经过不打开或切换分组，重复点击、点外部可收起',async()=>{
  vi.useFakeTimers()
  vi.stubGlobal('innerWidth',1224)
  const w=mount(RidgeNav,{props:{groups,collapsed:true},attachTo:document.body})
  const ai=w.get('[aria-label="AI 运维"]')
  const hosts=w.get('[aria-label="主机与系统"]')
  const over=async(el:Element)=>{
    el.dispatchEvent(new PointerEvent('pointerenter',{pointerType:'mouse'}))
    await vi.advanceTimersByTimeAsync(400)
  }
  await over(ai.element)
  expect(document.querySelector('#zops-flyout')).toBeNull()
  await ai.trigger('click')
  await over(hosts.element)
  expect(ai.attributes('aria-expanded')).toBe('true')
  await hosts.trigger('click')
  expect(hosts.attributes('aria-expanded')).toBe('true')
  await hosts.trigger('click')
  expect(document.querySelector('#zops-flyout')).toBeNull()
  await ai.trigger('click')
  document.body.dispatchEvent(new PointerEvent('pointerdown',{bubbles:true}))
  await nextTick()
  expect(document.querySelector('#zops-flyout')).toBeNull()
  w.unmount()
 })
 it('个人版打开新增表单，团队版仅显示管理和团队入口',()=>{
  const edition=useEdition()
  edition.setPlatformMode('personal')
  const solo=mount(HostSetupLink,{global})
  expect(solo.getComponent(RouterLinkStub).props('to')).toEqual({name:'hosts',query:{action:'add'}})
  solo.unmount()
  edition.setPlatformMode('enterprise')
  const team=mount(HostSetupLink,{global})
  expect(team.findAllComponents(RouterLinkStub).map(c=>c.props('to'))).toEqual([{name:'hosts'},'/teams'])
  team.unmount()
  edition.setPlatformMode('')
 })
 it('共享空状态保留标题、用途和操作区',()=>{
  const e=mount(EmptyState,{props:{title:'暂无主机分组',sub:'将同一业务的主机加入分组。',icon:'folder-tree'},slots:{default:'<button>新建分组</button>'}})
  expect(e.get('.sk-empty-title').text()).toBe('暂无主机分组')
  expect(e.get('.empty-actions').text()).toBe('新建分组')
  e.unmount()
 })
 it('只对有管理权的主机显示编辑，端口不能与地址一起被截断',async()=>{
  const rows=[1,2].map((hostId)=>({hostId,name:'host'+hostId,status:'online',address:'example.invalid:'+(2200+hostId),openAlerts:1})) as HostSummary[]
  const w=mount(Fleet,{props:{rows,canEdit:id=>id===2},global})
  expect(w.findAll('.edit-host')).toHaveLength(1)
  await w.get('.edit-host').trigger('click')
  expect(w.emitted('edit')).toEqual([[2]])
  expect(w.get('.fleet-endpoint span:last-child').text()).toBe(':2201')
  expect(w.get('.host-health').text()).toContain('在线')
  await w.setProps({assets:[{id:1} as import('@/api/host').Host]})
  expect(w.get('.host-health').text()).toContain('待确认指纹')
  expect(w.get('.host-health .host-warning').text()).toBe('告警 1')
  w.unmount()
 })
})

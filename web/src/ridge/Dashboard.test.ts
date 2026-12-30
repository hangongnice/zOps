import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { shallowRef, ref } from 'vue'
import Dashboard from './Dashboard.vue'

const calls = vi.hoisted(() => ({ push:vi.fn(), fetch:vi.fn(), ack:vi.fn(), sync:vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push:calls.push }) }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ username:'overview-test' }) }))
vi.mock('@/api/alert', () => ({ overviewAlerts:calls.fetch, ackAlert:calls.ack }))
vi.mock('@/api/agent', () => ({
  todayDiagnoses:async()=>({code:0,data:3}),
  listSessions:async()=>({code:0,data:[{id:18,title:'检查磁盘空间',updatedAt:'2026-12-26T10:20:00+08:00'}]}),
}))
vi.mock('@/api/inspection', () => ({ listLatestRuns:async()=>({code:0,data:[]}) }))
vi.mock('./useLiveFleet', () => ({ useLiveFleet:()=>({
  summary:shallowRef({total:3,online:1,offline:1,unknown:1,openAlerts:2,hosts:[]}),
  current:ref(false), stamp:ref('10:20:00'), trend:ref([]), history:ref(new Map()), error:ref(''), sync:calls.sync,
}) }))
enableAutoUnmount(afterEach)
const at='2026-12-26T10:20:00+08:00'
const first={id:12,hostId:7,hostName:'数据库',ruleName:'磁盘使用率高',metric:'disk',level:'warning',
  threshold:85,value:91,firstAt:at,lastAt:at,fireCount:3,status:'open',canOperate:true}
const second={...first,id:13,ruleName:'CPU 负载',status:'ack',ackBy:'值班员'}
beforeEach(()=>{
  vi.resetAllMocks()
  calls.fetch.mockResolvedValue({code:0,data:[first,second]})
})
async function openPage(){
  const page=mount(Dashboard,{global:{stubs:{
    RouterLink:RouterLinkStub,
    ElDrawer:{props:['modelValue'],template:'<section v-if="modelValue"><slot/></section>'},
  }}})
  await flushPromises()
  return page
}
it('在线、离线、未知分别进入对应主机筛选，今日排查定位最近记录',async()=>{
  const page=await openPage()
  for(const [label,state] of [['在线主机','online'],['离线','offline'],['未知','unknown']]){
    await page.findAll('.summit-banner button').find(b=>b.text().startsWith(label))!.trigger('click')
    expect(calls.push).toHaveBeenLastCalledWith({name:'hosts',query:{state}})
  }
  await page.get('.diagnose').trigger('click')
  expect(page.get('.rz-rec').text()).toContain('检查磁盘空间')
})
it('仅看待确认可以取消，已确认告警保留触发时间与确认人',async()=>{
  const page=await openPage()
  const filter=page.get('.pending-filter')
  await filter.trigger('click')
  expect(page.findAll('.rz-issue')).toHaveLength(1)
  expect(filter.attributes('aria-pressed')).toBe('true')
  await filter.trigger('click')
  const acked=page.findAll('.rz-issue')[1]!
  expect(acked.get('time').attributes('datetime')).toBe(at)
  await acked.trigger('click')
  expect(page.get('.alert-detail').text()).toContain('值班员')
  expect(page.get('.alert-detail').text()).not.toContain('确认告警')
})
it('确认后不再出现在待确认列表，原告警仍可查看',async()=>{
  const page=await openPage()
  await page.get('.pending-filter').trigger('click')
  await page.get('.rz-issue').trigger('click')
  calls.ack.mockResolvedValue({code:0,data:{...first,status:'ack'}})
  calls.fetch.mockResolvedValue({code:0,data:[{...first,status:'ack'},second]})
  await page.findAll('.alert-detail button').find(b=>b.text()==='确认告警')!.trigger('click')
  await flushPromises()
  expect(calls.ack).toHaveBeenCalledExactlyOnceWith(12)
  expect(page.find('.alert-detail').exists()).toBe(false)
  expect(page.text()).toContain('总览中暂无待确认告警')
  await page.get('.rz-empty button').trigger('click')
  expect(page.findAll('.rz-issue')).toHaveLength(2)
})
it('无操作权限时仍能读详情，不提供确认与 AI 排查',async()=>{
  calls.fetch.mockResolvedValue({code:0,data:[{...first,canOperate:false}]})
  const page=await openPage()
  await page.get('.rz-issue').trigger('click')
  expect(page.get('.alert-detail').text()).toContain('91.0%')
  expect(page.findAll('.alert-detail button')).toHaveLength(0)
  expect(calls.ack).not.toHaveBeenCalled()
})
it('读取告警失败不伪装成无告警，重试可恢复',async()=>{
  calls.fetch.mockResolvedValueOnce({code:1,message:'模拟超时'})
  const page=await openPage()
  expect(page.get('.rz-warning').text()).toContain('模拟超时')
  expect(page.text()).not.toContain('暂无活跃告警')
  await page.get('.rz-warning button').trigger('click')
  await flushPromises()
  expect(page.findAll('.rz-issue')).toHaveLength(2)
})

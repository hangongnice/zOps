import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { readFileSync } from 'node:fs'
import { enableAutoUnmount, flushPromises, mount, RouterLinkStub } from '@vue/test-utils'
import { shallowRef, ref } from 'vue'
import Dashboard from './Dashboard.vue'
import {useActiveTeam} from '@/composables/useActiveTeam'
import {onAuthRevoked} from '@/stores/auth'

const calls = vi.hoisted(() => ({ push:vi.fn(), fetch:vi.fn(), ack:vi.fn(), sync:vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push:calls.push }) }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ username:'overview-test',loggedIn:true }),onAuthRevoked:vi.fn() }))
vi.mock('@/api/alert', () => ({ overviewAlerts:calls.fetch, ackAlert:calls.ack }))
vi.mock('@/api/agent', () => ({
  todayDiagnoses:async()=>({code:0,data:3}),
  listSessions:async()=>({code:0,data:[{id:18,title:'检查磁盘空间',updatedAt:'2026-12-26T10:20:00+08:00'}]}),
}))
vi.mock('@/api/inspection', () => ({ listLatestRuns:async()=>({code:0,data:[]}) }))
vi.mock('./useLiveFleet', () => ({ useLiveFleet:()=>({
  summary:shallowRef({total:12,online:10,offline:1,unknown:1,openAlerts:2,
    hosts:Array.from({length:12},(_,i)=>({
      hostId:i+1,name:'server-'+(i+1),address:'[2001:db8::1]:2222',status:i===0?'offline':i===1?'unknown':'online',
      openAlerts:i===0?2:0,cpu:i===0?null:i,mem:90,disk:32,stale:i===0,collectedAt:at,
    }))}),
  current:ref(false), stamp:ref('10:20:00'), trend:ref([]), history:ref(new Map()), error:ref(''), sync:calls.sync,
}) }))
enableAutoUnmount(afterEach)
const at='2026-12-26T10:20:00+08:00'
const first={id:12,hostId:7,hostName:'数据库',ruleName:'磁盘使用率高',metric:'disk',level:'warning',
  threshold:85,value:91,firstAt:at,lastAt:at,fireCount:3,status:'open',canOperate:true}
const second={...first,id:13,ruleName:'CPU 负载',status:'ack',ackBy:'值班员'}
beforeEach(()=>{
  vi.resetAllMocks()
  useActiveTeam().activeTeamId.value=null
  calls.fetch.mockResolvedValue({code:0,data:[first,second]})
})
async function openPage(){
  const page=mount(Dashboard,{attachTo:document.body,global:{stubs:{
    RouterLink:RouterLinkStub,
    ElDrawer:{name:'ElDrawer',props:['modelValue'],emits:['close','closed'],template:'<section v-if="modelValue"><slot/></section>'},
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

async function refresh(){
  document.dispatchEvent(new Event('visibilitychange'))
  await flushPromises()
}
it('真实总览入口展示全部记录、过期提示与可辨识的详情入口',async()=>{
  const page=await openPage()
  const table=page.get('.overview-screen .rz-fleet.short .fleet-table')
  expect(table.findAll('.record')).toHaveLength(12)
  expect(table.get('.record time').text()).toContain('数据过期')
  expect(table.get('.record .cpu .metric-number').text()).toBe('—')
  expect(table.get('.record .mem.hot').text()).toContain('90.0%')
  expect(table.get('.record .fleet-actions button').attributes('aria-label')).toBe('server-1 主机详情')
})
it('短表的表头、行高和五行上限共用变量，父级不再另设行高',()=>{
  const css=readFileSync('src/styles/pages/fleet.css','utf8')
  expect(css).toContain('max-height:calc(var(--heading-height) + 5 * var(--row-height))')
  expect(css).toContain('.fleet-table .rz-hrow.record{min-height:var(--row-height)}')
  expect(css).toContain('.fleet-table .heading{position:sticky;top:0')
  expect(readFileSync('src/ridge/Dashboard.vue','utf8')).not.toMatch(/\.rz-hrow\.record[^{}]*\{[^}]*min-height/)
})
it('确认请求失权后清空，旧刷新不能恢复权限',async()=>{
  const page=await openPage()
  await page.get('.rz-issue').trigger('click')
  let finish!:(result:unknown)=>void
  calls.fetch.mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
  await refresh()
  calls.ack.mockResolvedValueOnce({code:403,message:'不能确认'})
  await page.findAll('.alert-detail button').find(b=>b.text()==='确认告警')!.trigger('click')
  await flushPromises()
  finish({code:0,data:[first]})
  await flushPromises()
  expect(page.find('.alert-detail').exists()).toBe(false)
  expect(page.find('.rz-issue').exists()).toBe(false)
  expect(page.get('.rz-warning').text()).toContain('不能确认')
})
it('503 和退出前三分别提示，只读快照重新命中后更新',async()=>{
  const page=await openPage()
  await page.get('.rz-issue').trigger('click')
  calls.fetch.mockResolvedValueOnce({code:503,message:'暂不可用'})
  await refresh()
  expect(page.get('.snapshot-notice').text()).toContain('刷新失败')
  expect(page.get('.alert-detail').text()).toContain('91.0%')
  expect(page.findAll('.alert-detail .rz-actions button')).toHaveLength(0)
  calls.fetch.mockResolvedValueOnce({code:0,data:[second,{...second,id:14},{...second,id:15}]})
  await page.get('.snapshot-notice button').trigger('click')
  await flushPromises()
  expect(page.get('.snapshot-notice').text()).toContain('未列入')
  expect(page.get('.alert-detail').text()).not.toContain('已恢复')
  expect(page.findAll('.alert-detail .rz-actions button')).toHaveLength(0)
  calls.fetch.mockResolvedValueOnce({code:0,data:[{...first,value:96}]})
  await refresh()
  expect(page.find('.snapshot-notice').exists()).toBe(false)
  expect(page.get('.alert-detail').text()).toContain('96.0%')
  expect(page.get('.alert-detail').text()).toContain('确认告警')
})
it.each([401,403])('明确失权 %i 时清除详情和列表',async code=>{
  const page=await openPage()
  await page.get('.rz-issue').trigger('click')
  calls.fetch.mockResolvedValueOnce({code,message:'访问被拒绝'})
  await refresh()
  expect(page.find('.alert-detail').exists()).toBe(false)
  expect(page.find('.rz-issue').exists()).toBe(false)
})
it('会话撤销时立即清除只读快照',async()=>{
  const page=await openPage()
  await page.get('.rz-issue').trigger('click')
  calls.fetch.mockRejectedValueOnce(new Error('读取超时'))
  await refresh()
  expect(page.get('.alert-detail').text()).toContain('上次状态')
  vi.mocked(onAuthRevoked).mock.calls[0]![0]('remote-logout')
  await flushPromises()
  expect(page.find('.alert-detail').exists()).toBe(false)
  expect(page.find('.rz-issue').exists()).toBe(false)
})
it('工作区切换后丢弃之前的请求结果',async()=>{
  const page=await openPage()
  await page.get('.rz-issue').trigger('click')
  let finish!:(result:unknown)=>void
  calls.fetch.mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
  await refresh()
  calls.fetch.mockResolvedValueOnce({code:0,data:[second]})
  useActiveTeam().activeTeamId.value=42
  finish({code:0,data:[first]})
  await flushPromises()
  expect(page.find('.alert-detail').exists()).toBe(false)
  expect(page.get('.rz-issue').text()).toContain(second.ruleName)
})
it.each([true,false])('关闭后恢复焦点，原触发项存在 %s',async present=>{
  const page=await openPage()
  const button=page.get('.rz-issue')
  await button.trigger('click')
  if(!present){
    calls.fetch.mockResolvedValueOnce({code:0,data:[second]})
    await refresh()
  }
  const drawer=page.getComponent({name:'ElDrawer'})
  drawer.vm.$emit('close')
  await flushPromises()
  drawer.vm.$emit('closed')
  expect(document.activeElement).toBe(present?button.element:page.get('.rz-alerts h2').element)
  await refresh()
  expect(page.find('.alert-detail').exists()).toBe(false)
})

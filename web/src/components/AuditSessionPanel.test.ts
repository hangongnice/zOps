import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import type { AuditSessionRow } from '@/api/audit'
import AuditSessionPanel from './AuditSessionPanel.vue'
import { useEdition } from '@/composables/useEdition'

const api=vi.hoisted(() => ({list:vi.fn(), detail:vi.fn(), hosts:vi.fn()}))
vi.mock('@/api/audit', () => ({listAuditSessions:api.list, auditSessionDetail:api.detail, listAuditHosts:api.hosts}))
const base:AuditSessionRow={id:1,title:'检查磁盘',createdBy:'alice',nickname:'小林',hostId:2,hostName:'主机甲',roundCount:0,modelUsed:'',status:'ACTIVE',running:false,groupId:null,taskMode:'DIAGNOSE',createdAt:'2026-11-21T10:00:00Z',updatedAt:'2026-11-21T10:00:00Z'}
function page(rows:AuditSessionRow[],total=rows.length) {return {code:0,data:{items:rows,total,page:0,size:20}}}
let w:VueWrapper
async function render() {
  w=mount(AuditSessionPanel,{global:{stubs:{
    ElDialog:{props:['modelValue','title'],template:'<section v-if="modelValue" role="dialog"><h2>{{title}}</h2><slot/></section>'},
    MdContent:{props:['text','interactive'],template:'<div :data-interactive="interactive">{{text}}</div>'},
  }}})
  await flushPromises()
}
beforeEach(()=>{
  vi.resetAllMocks()
  useEdition().setPlatformMode('personal')
  api.hosts.mockResolvedValue({code:0,data:[{id:2,name:'主机甲'}]})
  api.list.mockResolvedValue(page([base]))
})
afterEach(()=>{w?.unmount();useEdition().setPlatformMode('')})
describe('会话审计',()=>{
  it('零轮开放会话不会呈现为正在执行，组目标与归档能独立辨认',async()=>{
    api.list.mockResolvedValue(page([base,{...base,id:2,groupId:7,hostId:null,running:true},
      {...base,id:3,hostId:null,status:'ARCHIVED'}]))
    await render()
    const rows=w.findAll('tbody tr')
    expect(rows[0]!.text()).toContain('0 轮')
    expect(rows[0]!.text()).toContain('可继续')
    expect(rows[1]!.text()).toContain('资源组 #7')
    expect(rows[1]!.text()).toContain('正在执行')
    expect(rows[2]!.text()).toContain('全部主机')
    expect(rows[2]!.text()).toContain('已归档')
    await w.get('[aria-controls="audit-session-more"]').trigger('click')
    expect(w.find('input[placeholder="完整登录账号"]').exists()).toBe(false)
  })
  it('个人账号只看本人，管理员可以组合用户与日期筛选，旧请求不能覆盖新查询',async()=>{
    useEdition().setPlatformMode('enterprise')
    await render()
    await w.get('[aria-controls="audit-session-more"]').trigger('click')
    await w.get('input[placeholder="完整登录账号"]').setValue(' alice ')
    await w.get('input[type="date"]').setValue('2026-11-20')
    let resolve!:(x:ReturnType<typeof page>)=>void
    api.list.mockImplementationOnce(()=>new Promise(done=>{resolve=done}))
    await w.get('form').trigger('submit')
    await w.get('input[type="search"]').setValue('磁盘')
    api.list.mockResolvedValue(page([]))
    await w.get('form').trigger('submit');await flushPromises()
    const params=new URLSearchParams(api.list.mock.calls.at(-1)![0])
    expect(params.get('keyword')).toBe('磁盘');expect(params.get('operator')).toBe('alice')
    expect(params.get('from')).toBe('2026-11-20')
    resolve(page([base]));await flushPromises()
    expect(w.text()).toContain('无符合条件的会话')
    expect(w.find('table').exists()).toBe(false)
  })
  it('回放核对 ID，失败可重试；按顺序显示用户、只读 AI 和工具记录',async()=>{
    api.detail.mockResolvedValueOnce({code:0,data:{...base,id:77,messages:[{role:'user',content:'别的会话'}]}})
    await render();await w.get('.subject').trigger('click');await flushPromises()
    expect(w.text()).toContain('记录与所选会话不一致')
    expect(w.text()).not.toContain('别的会话')
    api.detail.mockResolvedValue({code:0,data:{...base,messages:[{role:'system',content:'内部提示'},{role:'user',content:'检查磁盘'},{role:'assistant',content:'使用率已核对'},{role:'tool',content:'42%'}]}})
    await w.get('[role="alert"] button').trigger('click');await flushPromises()
    const replay=w.get('[role="dialog"]')
    expect(replay.text()).not.toContain('内部提示')
    expect(replay.findAll('.turn > strong').map(t=>t.text())).toEqual(['用户','AI 助手','工具结果'])
    expect(replay.findAll('[data-interactive="false"]')).toHaveLength(2)
    expect(replay.text()).toContain('42%')
  })
})

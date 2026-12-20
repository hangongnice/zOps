import { describe, it, vi, expect, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import AutomationRuns from './AutomationRunsView.vue'

const api = vi.hoisted(() => ({
  recent:vi.fn(), runs:vi.fn(), audits:vi.fn(), detail:vi.fn(), policies:vi.fn(), hosts:vi.fn()
}))
vi.mock('@/api/schedule',()=>({listRecentScheduleRuns:api.recent}))
vi.mock('@/api/host',()=>({listHosts:api.hosts}))
vi.mock('@/api/inspection',()=>({listRuns:api.runs,listPolicies:api.policies}))
vi.mock('@/api/audit',()=>({listAudits:api.audits,auditDetail:api.detail}))
const page=()=>mount(AutomationRuns,{global:{stubs:{
  ModuleTabs:true,PanelPager:true,RouterLink:true,
  ElDialog:{props:['modelValue'],template:'<div v-if="modelValue" role="dialog"><slot/></div>'}
}}})
beforeEach(()=>{
  vi.clearAllMocks()
  api.hosts.mockResolvedValue({code:0,data:[{id:3,name:'Debian'}]})
  api.policies.mockResolvedValue({code:0,data:[{id:1,name:'磁盘检查'}]})
  api.recent.mockResolvedValue({code:0,data:[{taskName:'定期查询',currentHostId:3,run:{id:1,state:'SUCCESS',startedAt:'2026-12-01',trigger:'SCHEDULED'}}]})
  api.runs.mockResolvedValue({code:0,data:[{id:1,hostId:3,policyId:1,status:'ABNORMAL',summary:'空间不足',startedAt:'2026-12-03'}]})
  api.audits.mockResolvedValue({code:0,data:{items:[{id:1,hostId:3,command:'df -h',source:'SCRIPT',allowed:true,exitCode:0,createdAt:'2026-12-02'}]}})
})
describe('执行记录',()=>{
  it('合并排序三种记录，按状态和主机筛选，按需读取脚本输出',async()=>{
    const w=page()
    await flushPromises()
    expect(w.findAll('article strong').map(x=>x.text())).toEqual(['磁盘检查','df -h','定期查询'])
    expect(api.detail).not.toHaveBeenCalled()
    await w.get('select[aria-label="执行状态"]').setValue('ABNORMAL')
    await w.get('input').setValue('Debian')
    expect(w.findAll('article')).toHaveLength(1)
    await w.get('article button').trigger('click')
    expect(w.get('pre').text()).toBe('空间不足')
    await w.get('select[aria-label="执行状态"]').setValue('')
    await w.get('select[aria-label="执行来源"]').setValue('script')
    api.detail.mockResolvedValue({code:0,data:{stdout:'test output'}})
    await w.get('article button').trigger('click')
    await flushPromises()
    expect(api.detail).toHaveBeenCalledWith(1)
    expect(w.get('pre').text()).toBe('test output')
    w.unmount()
  })
  it('单个来源读取失败时保留其他记录',async()=>{
    api.runs.mockRejectedValueOnce(new Error('请求失败'))
    const w=page()
    await flushPromises()
    expect(w.get('[role=alert]').text()).toContain('巡检记录加载失败')
    expect(w.findAll('article')).toHaveLength(2)
    w.unmount()
  })
})

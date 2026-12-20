import { describe, expect, it } from 'vitest'
import { menuGroups } from './navigation'

describe('新版工作台导航', () => {
  it('只从当前身份可见的菜单生成快捷入口', () => {
    const all=menuGroups([{title:'AI 运维',items:[['diagnose','运维助手']]},{title:'',items:[['hosts','主机管理']]}],[['overview','总览']])
    const keys=all.flatMap(s=>s.items.map(i=>i.key))
    expect(keys).toEqual(expect.arrayContaining(['overview','diagnose','hosts','groups','monitor-wall']))
    expect(keys).not.toContain('memory')
    expect(keys).not.toContain('users')
    expect(keys).not.toContain('approvals')
  })
  it('处理团队版嵌套菜单，保留团队入口与平台权限', () => {
    const tree=menuGroups([{title:'团队版',items:[['teams','团队管理'],['users','账号管理']]},
      {title:'通用功能',items:[],children:[{title:'',items:[['overview','总览'],['schedules','计划任务']]}]}])
    const items=tree.flatMap(s=>s.items.map(i=>i.key))
    expect(items).toEqual(expect.arrayContaining(['overview','teams','users','schedules','script-library']))
    expect(tree.find(s => s.name === '自动化')?.items.map(i=>i.key)).toEqual(['schedules','script-library','inspection','automation-runs'])
    expect(new Set(items).size).toEqual(items.length)
  })
})


import { describe, it, expect } from 'vitest'
import { resourceChat, takeResourceChat, libraryDraft, takeLibraryDraft, queryDraft, takeQueryDraft, restoreMaterialSource, type SqlContext } from './resourceChat'
import { workspaceKey } from './workspace'

describe('对象与对话交接', () => {
  it('脚本对话只恢复无主机的材料来源', () => {
    const event = [{type:'MaterialSource', data:{kind:'script', hostId:null}}]
    expect(restoreMaterialSource(event, null)).toEqual({kind:'script'})
    expect(restoreMaterialSource(event, 1)).toBeNull()
  })
  it('组范围和文本只在当前窗口交接一次，刷新或旧链接不能重放任务', () => {
    const target = { groupId: 7, hostIds: [4, 9] }
    const route = resourceChat(target, '仅供当前会话的内容', true) as {query: Record<string,string>}
    expect(JSON.stringify(route)).not.toContain('仅供')
    expect(takeResourceChat('过期')).toBeNull()
    expect(takeResourceChat(route.query?.resource)).toEqual(expect.objectContaining({target, start:true}))
    expect(takeResourceChat(route.query?.resource)).toBeNull()
  })
  it('保存草稿链接不携带脚本文本，旧链接不能拿走新草稿', () => {
    const old = libraryDraft('uptime') as {query: Record<string,string>}
    const latest = libraryDraft('df -h') as {query: Record<string,string>}
    expect(takeLibraryDraft(old.query?.draft)).toBeNull()
    expect(takeLibraryDraft(latest.query?.draft)).toBe('df -h')
    expect(takeLibraryDraft(latest.query?.draft)).toBeNull()
  })
})

describe('材料和查询草稿的一次性交接', () => {
  const scope: SqlContext = { hostId: 13, instanceId: 19, database: 'private_catalog', engine: 'mysql' }
  type Link = { name: string; query: Record<string, string> }

  it('日志、SQL 来源及返回正文只存于当前窗口，材料入口一律等待用户发送', () => {
    const logs = resourceChat({hostId:13}, 'LOG_PRIVATE_53', true, undefined, true) as Link
    expect(logs).toEqual({ name: 'diagnose', query: { resource: expect.any(String) } })
    expect(JSON.stringify(logs)).not.toContain('LOG_PRIVATE_53')
    expect(takeResourceChat(logs.query.resource)).toMatchObject({start:false, materialSource:{kind:'logs'}, prompt:'LOG_PRIVATE_53'})
    const sql = resourceChat({hostId:13}, 'SQL_PRIVATE_TASK', true, scope) as Link
    expect(JSON.stringify(sql)).not.toMatch(/SQL_PRIVATE_TASK|private_catalog/)
    expect(takeResourceChat(sql.query.resource)).toMatchObject({start:false, materialSource:{kind:'sql', ...scope}})
    const returned = queryDraft(scope, "SELECT 'ROW_PRIVATE_71'") as Link
    expect(returned).toEqual({ name:'databases', query: {draft:expect.any(String)} })
    expect(JSON.stringify(returned)).not.toMatch(/ROW_PRIVATE_71|private_catalog/)
    expect(takeQueryDraft(returned.query.draft)).toEqual({context:scope, text:"SELECT 'ROW_PRIVATE_71'"})
    expect(takeQueryDraft(returned.query.draft)).toBeNull()
  })

  it('新草稿替代旧草稿，换账号不能领取原账号的输入或返回草稿', () => {
    const key = workspaceKey('aiops.username')
    const previous = localStorage.getItem(key)
    try {
      localStorage.setItem(key,'material_a')
      const inChat = resourceChat({hostId:13}, '仅甲可见', false, scope) as Link
      const old = queryDraft(scope,'SELECT 1') as Link
      const latest = queryDraft(scope,'SELECT 2') as Link
      expect(takeQueryDraft(old.query.draft)).toBeNull()
      localStorage.setItem(key,'material_b')
      expect(takeResourceChat(inChat.query.resource)).toBeNull()
      expect(takeQueryDraft(latest.query.draft)).toBeNull()
      localStorage.setItem(key,'material_a')
      expect(takeQueryDraft(latest.query.draft)).toBeNull()
      expect(takeResourceChat(inChat.query.resource)).toBeNull()
    } finally {
      if (previous == null) localStorage.removeItem(key)
      else localStorage.setItem(key,previous)
    }
  })

  it('会话回放只信任绑定当前主机的来源事件', () => {
    const sql = {type:'MaterialSource', data:{kind:'sql', ...scope, note:'不读取该字段'}}
    const logs = {type:'MaterialSource', data:{kind:'logs', hostId:13}}
    expect(restoreMaterialSource([sql],13)).toEqual({kind:'sql',...scope})
    expect(restoreMaterialSource([logs],13)).toEqual({kind:'logs'})
    expect(restoreMaterialSource([sql],14)).toBeNull()
    expect(restoreMaterialSource([logs],null)).toBeNull()
    expect(restoreMaterialSource([{...sql,type:'UserMessage'}],13)).toBeNull()
    for (const invalid of [{instanceId:0},{instanceId:'19'},{database:''},{engine:'redis'},{hostId:'13'}]) {
      expect(restoreMaterialSource([{...sql,data:{...sql.data,...invalid}}],13)).toBeNull()
    }
  })
  it('磁盘交接不自动发送，只恢复原主机上的有效设备名', () => {
    const source = {kind:'disk' as const, hostId:13, device:'cciss!c0d0'}
    const link = resourceChat({hostId:13}, '磁盘采样内容', true, source) as Link
    expect(link).toEqual({name:'diagnose', query:{resource:expect.any(String)}})
    expect(takeResourceChat(link.query.resource)).toMatchObject({start:false, materialSource:source})
    const event = {type:'MaterialSource', data:{...source}}
    expect(restoreMaterialSource([event], 13)).toEqual(source)
    expect(restoreMaterialSource([event], 14)).toBeNull()
    for (const device of ['../sda', '/dev/sda', 'sda\nsdb', 'x'.repeat(256)]) {
      expect(restoreMaterialSource([{...event, data:{...source, device}}], 13)).toBeNull()
    }
  })
})

it('错误团队不能查看或消耗脚本草稿', () => {
  localStorage.setItem('aiops.activeTeamId','7')
  const key = (libraryDraft('uptime') as {query: Record<string,string>}).query.draft
  localStorage.setItem('aiops.activeTeamId','9')
  expect(takeLibraryDraft(key)).toBeNull()
  localStorage.setItem('aiops.activeTeamId','7')
  expect(takeLibraryDraft(key)).toBe('uptime')
  localStorage.removeItem('aiops.activeTeamId')
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { clearScheduleDraft, draftCommand, readScheduleDraft, returnToSchedule, visitHostEditor, writeScheduleDraft } from './scheduleDraft'

const fields = { name: '夜班巡检', groupName: '日常', cronExpr: '30 2 * * *', enabled: 1, hostId: 12, templateKey: null, customCommand: true }
beforeEach(() => {
  localStorage.setItem('aiops.username', 'operator')
  localStorage.setItem('aiops.session', '1')
  localStorage.setItem('aiops.authGen', 'login-a')
})
afterEach(() => { clearScheduleDraft(); localStorage.clear() })

describe('巡检草稿归属及跨页返回', () => {
  it('整页刷新恢复任务名、周期和模板标识，自定义命令仅保留在原页面内存', async () => {
    const d = writeScheduleDraft({ ...fields, templateKey: 'disk', customCommand: false }, 'df -h')!
    visitHostEditor(d.id)
    vi.resetModules()
    const refreshed = await import('./scheduleDraft')
    expect(refreshed.readScheduleDraft(d.id)).toMatchObject({ stage:'host', name: fields.name, cronExpr: fields.cronExpr, templateKey:'disk' })
    expect(refreshed.draftCommand(d.id)).toBeUndefined()
    expect(refreshed.returnToSchedule(d.id, 37)?.hostId).toBe(37)
  })
  it('仅保存任务字段，添加、取消都保留原稿，旧链接不能重放', () => {
    const d = writeScheduleDraft(fields, 'private-command')!
    expect(draftCommand(d.id)).toBe('private-command')
    expect(JSON.stringify(sessionStorage)).not.toContain('private-command')
    visitHostEditor(d.id)
    expect(returnToSchedule(d.id)).toMatchObject({ hostId: 12, returned: 'cancelled' })
    expect(returnToSchedule(d.id, 888)).toBeNull()
    visitHostEditor(d.id)
    expect(returnToSchedule(d.id, 37)).toMatchObject({ hostId: 37, name: fields.name, cronExpr: fields.cronExpr })
    const next = writeScheduleDraft(fields, '')!
    expect(readScheduleDraft(d.id)).toBeNull()
    expect(readScheduleDraft(next.id)).not.toBeNull()
  })
  it.each([['aiops.username', 'other'], ['aiops.authGen', 'login-b'], ['aiops.activeTeamId', '5'], ['aiops.mode', 'personal'], ['aiops.session', '0']])(
    '%s 切换后不能读取或覆盖旧草稿', (key, value) => {
      const { id } = writeScheduleDraft(fields, 'transient')!
      visitHostEditor(id)
      localStorage.setItem(key, value)
      expect(returnToSchedule(id, 4)).toBeNull()
      expect(writeScheduleDraft(fields, 'leak', id)).toBeNull()
      expect(draftCommand(id)).toBeUndefined()
    })
})

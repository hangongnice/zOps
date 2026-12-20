import { flushPromises, mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import DbBackupDrawer from './DbBackupDrawer.vue'
import { ElMessageBox, installElementPlus } from '@/plugins/element-plus'
import * as database from '@/api/database'

vi.mock('@/api/database', async (original) => ({
  ...(await original<typeof import('@/api/database')>()),
  hostDbListBackups: vi.fn(),
  hostDbRestoreBackup: vi.fn(),
}))

describe('同库恢复确认', () => {
  it('PostgreSQL 容器只提供 SQL 导出与记录管理', async () => {
    vi.mocked(database.hostDbListBackups).mockResolvedValue({ code: 0, message: '', data: [{ name: 'app-20261202-010100.sql', size: 50, mtime: 1 }] })
    const wrapper = mount(DbBackupDrawer, {
      props: { mode: 'postgres-export', modelValue: false, hostId: 5, target: { engine: 'postgres', source: 'docker', name: 'db' }, database: 'app', databases: ['app'] },
      global: { plugins: [{ install: installElementPlus }], stubs: { teleport: true } },
    })
    await wrapper.setProps({ modelValue: true })
    await flushPromises()
    expect(wrapper.findAll('button').some(b => b.text() === '导出 SQL')).toBe(true)
    expect(wrapper.findAll('button').some(b => b.text() === '恢复')).toBe(false)
    wrapper.unmount()
  })
  it('明确显示原库；打开确认后切换主机不会把备份导入新主机', async () => {
    const row = { name: 'app-db-20261202-123000-abcdef123456.sql', size: 121, mtime: 1 }
    vi.mocked(database.hostDbListBackups).mockResolvedValue({ code: 0, message: '', data: [row] })
    let confirm!: () => void
    const dialog = vi.spyOn(ElMessageBox, 'confirm').mockImplementation(() => new Promise(resolve => {
      confirm = () => resolve(Object.assign('confirm' as const, { action: 'confirm' as const, value: '' }))
    }))
    const target = { source: 'docker' as const, engine: 'mysql' as const, name: 'mysql' }
    const wrapper = mount(DbBackupDrawer, {
      props: { mode: 'mysql', modelValue: false, hostId: 7, target, database: 'app-db', databases: ['app-db'] },
      global: { plugins: [{ install: installElementPlus }], stubs: { teleport: true } },
    })
    try {
      await wrapper.setProps({ modelValue: true })
      await flushPromises()
      const restore = wrapper.findAll('button').find(b => b.text() === '恢复')
      expect(restore).toBeDefined()
      await restore!.trigger('click')
      expect(dialog).toHaveBeenCalledWith(expect.stringContaining('恢复到数据库 app-db，'), '恢复备份', expect.any(Object))
      await wrapper.setProps({ hostId: 8 })
      confirm()
      await flushPromises()
      expect(database.hostDbRestoreBackup).not.toHaveBeenCalled()
    } finally {
      wrapper.unmount()
      dialog.mockRestore()
    }
  })
})

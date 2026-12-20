import { mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import SessionHistoryPanel from './SessionHistoryPanel.vue'

it('每个历史会话提供可聚焦的独立操作按钮', async () => {
  const openMenu = vi.fn()
  const session = { id: 1, title: '测试会话', running: false, updatedAt: '' }
  const sidebar = { visibleSessions: [session], sessions: [session], selectMode: false,
    selectedIds: new Set(), relTime: () => '', openMenu, selectSession: vi.fn() }
  const wrapper = mount(SessionHistoryPanel, { props: { open: true, sidebar: sidebar as never,
    currentPage: 'overview', activeSessionId: null, panelStyle: {} } })
  const trigger = wrapper.get('button[aria-haspopup="menu"]')
  expect(trigger.attributes('aria-label')).toContain('测试会话')
  await trigger.trigger('click')
  expect(openMenu).toHaveBeenCalledWith(expect.any(MouseEvent), session, true)
  expect(sidebar.selectSession).not.toHaveBeenCalled()
  wrapper.unmount()
})

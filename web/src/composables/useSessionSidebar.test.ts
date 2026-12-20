import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ref } from 'vue'
import type { Router } from 'vue-router'

const spies = vi.hoisted(() => ({
  confirm: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
  error: vi.fn(),
}))

vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { success: spies.success, warning: spies.warning, error: spies.error },
  ElMessageBox: { confirm: spies.confirm },
}))

vi.mock('@/api/agent', () => ({
  listSessions: vi.fn(),
  deleteSession: vi.fn(),
  deleteSessions: vi.fn(),
}))

import { deleteSession, deleteSessions, listSessions, type AgentSession } from '@/api/agent'
import { useSessionSidebar } from './useSessionSidebar'

function session(id: number, title = `会话${id}`): AgentSession {
  return { id, title, updatedAt: new Date().toISOString(), roundCount: 2 } as AgentSession
}

function setup(activeId: number | null) {
  const router = { push: vi.fn() } as unknown as Router
  const historyOpen = ref(false)
  const sidebar = useSessionSidebar({
    router,
    activeSessionId: () => activeId,
    historyOpen,
  })
  return { router, historyOpen, sidebar }
}

describe('useSessionSidebar', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    spies.confirm.mockResolvedValue(undefined)
    vi.mocked(listSessions).mockResolvedValue({ code: 0, message: 'ok', data: [] })
  })

  it('删除当前会话后跳到新诊断', async () => {
    vi.mocked(deleteSession).mockResolvedValue({ code: 0, message: 'ok', data: null })
    const { router, sidebar } = setup(5)

    await sidebar.deleteOne(session(5))

    expect(vi.mocked(deleteSession)).toHaveBeenCalledWith(5)
    expect(router.push).toHaveBeenCalledTimes(1)
    expect(router.push).toHaveBeenCalledWith({
      name: 'diagnose',
      query: { new: expect.any(String) },
    })
  })

  it('删除非当前会话不跳转', async () => {
    vi.mocked(deleteSession).mockResolvedValue({ code: 0, message: 'ok', data: null })
    const { router, sidebar } = setup(7)

    await sidebar.deleteOne(session(5))

    expect(router.push).not.toHaveBeenCalled()
  })

  it('批量删除保留 deleted/skipped 计数并清空选择', async () => {
    vi.mocked(deleteSessions).mockResolvedValue({
      code: 0,
      message: 'ok',
      data: { deleted: 1, skipped: 1 },
    })
    const { router, sidebar } = setup(5)
    sidebar.selectedIds = new Set([5, 6])
    sidebar.selectMode = true

    await sidebar.doBatchDelete()

    expect(vi.mocked(deleteSessions)).toHaveBeenCalledWith([5, 6])
    expect(spies.warning).toHaveBeenCalledWith('已删除 1 个，1 个未能删除')
    expect(router.push).toHaveBeenCalledTimes(1)
    expect(sidebar.selectMode).toBe(false)
    expect(sidebar.selectedIds.size).toBe(0)
  })

  it('批量请求跳过当前会话时，保留当前页面', async () => {
    vi.mocked(deleteSessions).mockResolvedValue({ code: 0, message: 'ok', data: { deleted: 1, skipped: 1 } })
    vi.mocked(listSessions).mockResolvedValue({ code: 0, message: 'ok', data: [session(5)] })
    const { router, sidebar } = setup(5)
    sidebar.selectedIds = new Set([5, 6])

    await sidebar.doBatchDelete()

    expect(router.push).not.toHaveBeenCalled()
    expect(sidebar.sessions.map(s => s.id)).toEqual([5])
  })

  it('加载时过滤 roundCount 为 0 或空的会话', async () => {
    vi.mocked(listSessions).mockResolvedValue({
      code: 0,
      message: 'ok',
      data: [
        { id: 1, title: '有轮次', updatedAt: '', roundCount: 3 } as AgentSession,
        { id: 2, title: '零轮次', updatedAt: '', roundCount: 0 } as AgentSession,
        { id: 3, title: '空轮次', updatedAt: '', roundCount: null } as unknown as AgentSession,
      ],
    })
    const { sidebar } = setup(null)

    await sidebar.loadSessions()

    expect(sidebar.sessions.map((s) => s.id)).toEqual([1])
  })
})

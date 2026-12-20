import { describe, expect, it, vi } from 'vitest'
const api = vi.hoisted(() => ({ approve: vi.fn(), pending: vi.fn() }))
vi.mock('@/api/agent', () => ({ approve: api.approve, getPendingApproval: api.pending }))
import { useDiagnoseApproval } from './useDiagnoseApproval'

describe('命令审批拒绝理由', () => {
  it('重连后恢复原有待确认命令，不自动批准，也不重复添加提示', async () => {
    const push = vi.fn()
    const pending = { callId: 'pending-1', toolName: 'exec_command', hostId: 1, hostName: 'test', command: 'rm test-only', reason: '需确认', purpose: '验收' }
    api.pending.mockResolvedValue({ code: 0, data: pending })
    const approval = useDiagnoseApproval({ sessionId: () => 11, push, scrollToBottom: vi.fn(), isReplaying: () => false })
    await approval.recover(); await approval.recover()
    expect(approval.approvalOpen.value).toBe(true)
    expect(approval.approvalCommand.value).toBe('rm test-only')
    expect(push).toHaveBeenCalledTimes(1)
  })
  it('切换会话或收到结束信号后，不用旧请求重新打开审批', async () => {
    let resolve!: (value: unknown) => void
    api.pending.mockReturnValue(new Promise(done => { resolve = done }))
    let sid = 11
    const approval = useDiagnoseApproval({ sessionId: () => sid, push: vi.fn(), scrollToBottom: vi.fn(), isReplaying: () => false })
    const recovering = approval.recover()
    sid = 12; approval.reset()
    resolve({ code: 0, data: { callId: 'old' } }); await recovering
    expect(approval.approvalOpen.value).toBe(false)
  })
  it('将用户输入的理由发送给后端，回执成功后关闭弹窗', async () => {
    api.approve.mockResolvedValue({ code: 0 })
    const push = vi.fn()
    const approval = useDiagnoseApproval({ sessionId: () => 11, push, scrollToBottom: vi.fn(), isReplaying: () => false })
    approval.present({ callId: 'call-1', toolName: 'exec_command', hostId: 1, hostName: 'test', command: 'cp source target', reason: '需确认', purpose: '备份' })
    await approval.onReject('只在应用目录备份，不写 /root')
    expect(api.approve).toHaveBeenCalledWith(11, 'call-1', false, '只在应用目录备份，不写 /root')
    expect(approval.approvalOpen.value).toBe(false)
  })
})

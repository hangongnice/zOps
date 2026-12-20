import { ref } from 'vue'
import { toErrorText } from '@/api/http'
import { approve, getPendingApproval } from '@/api/agent'

/** 审批弹窗状态与批准/拒绝。ApprovalNeeded 只由 present 处理。 */
export function useDiagnoseApproval(ctx: {
  sessionId: () => number | null
  push: (m: { kind: 'sys' | 'error'; text: string }) => void
  scrollToBottom: () => void
  isReplaying: () => boolean
}) {
  const approvalOpen = ref(false)
  const approvalCallId = ref('')
  const approvalTarget = ref('')
  const approvalTool = ref('')
  const approvalTitle = ref('')
  const approvalCommand = ref('')
  const approvalReason = ref('')
  const approvalWarning = ref('')
  const pendingApprovalCallId = ref<string | null>(null)
  /** 审批请求在途：禁用弹窗按钮，避免重复提交同一次审批 */
  const approving = ref(false)
  let recoverySequence = 0

  function present(p: {
    callId: string
    toolName: string
    hostId: number | null
    hostName: string
    command: string
    reason: string
    purpose: string
  }) {
    if (ctx.isReplaying()) return
    if (pendingApprovalCallId.value === p.callId) return
    approvalCallId.value = p.callId
    approvalCommand.value = p.command
    approvalReason.value = p.reason
    approvalWarning.value = p.purpose ? `AI 的目的：${p.purpose}` : ''
    approvalTarget.value = p.hostName || (p.hostId ? '主机 #' + p.hostId : '目标未提供')
    approvalTool.value = p.toolName
    approvalTitle.value = '确认执行系统变更'
    pendingApprovalCallId.value = p.callId
    approvalOpen.value = true
    ctx.push({ kind: 'sys', text: '⚠ AI 请求执行需要审批的操作，正在等待您的决定…' })
    ctx.scrollToBottom()
  }

  /**
   * 只有后端明确给出结论（同意 / 已失效 / 已处理）才关；
   * 断网、超时时必须留着，否则用户再也找不到这次审批的入口。
   */
  function close() {
    recoverySequence++
    approvalOpen.value = false
    pendingApprovalCallId.value = null
  }

  /** Final/Failed/新建会话时复位审批字段；running 的赋值留在调用方。 */
  function reset() {
    recoverySequence++
    pendingApprovalCallId.value = null
    approvalOpen.value = false
  }

  function reopen() {
    approvalOpen.value = true
  }

  async function recover() {
    const sid = ctx.sessionId()
    if (!sid || approving.value) return
    const sequence = ++recoverySequence
    try {
      const response = await getPendingApproval(sid)
      if (sequence !== recoverySequence || sid !== ctx.sessionId() || approving.value) return
      if (response.code !== 0) throw new Error(response.message || '读取待确认操作失败')
      if (response.data) present(response.data)
      else if (pendingApprovalCallId.value) reset()
    } catch (e) {
      if (sequence === recoverySequence && sid === ctx.sessionId()) ctx.push({ kind: 'error', text: toErrorText(e, '待确认操作状态读取失败，请重新连接后再确认') })
    }
  }

  async function onApprove() {
    const callId = approvalCallId.value
    const sid = ctx.sessionId()
    if (!sid || !callId || approving.value) return
    approving.value = true
    try {
      const resp = await approve(sid, callId, true)
      if (resp.code === 0) {
        close()
        ctx.push({ kind: 'sys', text: '已批准执行。' })
        return
      }
      // 后端已给出明确结论（多半是超时或已在别处处理），留着弹窗只会误导
      close()
      ctx.push({ kind: 'sys', text: `审批未生效：${resp.message || '请重新发起这一次操作'}` })
    } catch (e) {
      ctx.push({ kind: 'error', text: toErrorText(e, '审批请求未送达，可再次点击批准') })
    } finally {
      approving.value = false
    }
  }

  async function onReject(reason: string) {
    const callId = approvalCallId.value
    const sid = ctx.sessionId()
    if (!sid || !callId || approving.value) return
    approving.value = true
    try {
      const resp = await approve(sid, callId, false, reason)
      if (resp.code === 0) {
        close()
        ctx.push({
          kind: 'sys',
          text: reason ? `已拒绝执行（理由：${reason}）` : '已拒绝执行。',
        })
        return
      }
      close()
      ctx.push({ kind: 'sys', text: `审批未生效：${resp.message || '请重新发起这一次操作'}` })
    } catch (e) {
      ctx.push({ kind: 'error', text: toErrorText(e, '审批请求未送达，可再次点击拒绝') })
    } finally {
      approving.value = false
    }
  }

  return {
    approvalOpen,
    approvalCallId,
    approvalTitle,
    approvalTarget,
    approvalTool,
    approvalCommand,
    approvalReason,
    approvalWarning,
    pendingApprovalCallId,
    approving,
    present,
    recover,
    close,
    reopen,
    reset,
    onApprove,
    onReject,
  }
}

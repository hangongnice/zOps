import { ref } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { approvePlan, remediateReport } from '@/api/agent'
import type { StoredRemediation } from '@/utils/sessionHistory'

export interface RemediationMessage {
  reportId?: number
  remediation?: StoredRemediation
  fixExecuted: boolean
  fixOutcome?: { stage: string; text: string }
}

/** 结论卡「执行修复并复查」与部署计划批准。 */
export function useDiagnoseRemediation(ctx: {
  hostId: () => number | null
  running: () => boolean
  sessionId: () => number | null
}) {
  /** 一键修复执行中：从确认、执行到复查结束都挡住重复提交 */
  const remediating = ref(false)

  /** 批准本轮部署计划：计划内的普通写操作不再逐条弹审批。 */
  async function onApprovePlan(m: { approved: boolean }) {
    const sid = ctx.sessionId()
    if (!sid || m.approved) return
    try {
      const r = await approvePlan(sid)
      if (r.code !== 0) {
        ElMessage.error(r.message)
        return
      }
      m.approved = true
      ElMessage.success('已批准计划；执行仍需符合权限和护栏，未知脚本需单独确认')
    } catch (e) {
      ElMessage.error(toErrorText(e, '批准失败'))
    }
  }

  /**
   * 结论卡「执行修复并复查」。
   * 复用主机执行接口：护栏判定、权限模式、审计留痕都在那一层。
   */
  async function onRemediate(
    payload: { command: string; verify: string },
    msg?: RemediationMessage,
  ) {
    const id = ctx.hostId()
    if (!id) {
      ElMessage.warning('当前会话未绑定主机，无法执行修复')
      return
    }
    if (ctx.running()) {
      ElMessage.warning('AI 诊断进行中，请待本轮完成后执行')
      return
    }
    // 确认框弹出期间也要挡住：连点两次会跑两遍写命令。
    if (remediating.value) return
    remediating.value = true
    try {
      await remediateOnHost(ctx.sessionId(), payload, msg)
    } catch (e) {
      ElMessage.error('网络异常，无法确认修复是否已执行。请先在审计页确认该命令是否已执行，请勿重复点击。')
      console.error('remediate failed', e)
    } finally {
      remediating.value = false
    }
  }

  async function remediateOnHost(
    sid: number | null,
    payload: { command: string; verify: string },
    msg?: RemediationMessage,
  ) {
    try {
      await ElMessageBox.confirm(
        `即将执行修复命令：\n\n${payload.command}\n\n执行后会自动运行复查命令。确定继续？`,
        '执行修复',
        { type: 'warning', confirmButtonText: '执行', cancelButtonText: '取消' },
      )
    } catch {
      return
    }

    if (sid !== ctx.sessionId()) return
    if (!sid || !msg?.reportId) {
      ElMessage.warning('该历史结论缺少修复任务标识，请重新诊断后执行。')
      return
    }
    let result = await remediateReport(sid, msg.reportId)
    if (result.code !== 0) { ElMessage.error(result.message || '执行失败'); return }
    if (result.data.stage === 'NEEDS_APPROVAL') {
      try {
        await ElMessageBox.confirm(result.data.message + '\n\n确认执行此变更？', '执行确认',
          { type: 'warning', confirmButtonText: '确认执行', cancelButtonText: '取消' })
      } catch { return }
      result = await remediateReport(sid, msg.reportId, true)
      if (result.code !== 0) { ElMessage.error(result.message || '执行失败'); return }
    }
    const task = result.data
    msg.remediation = task
    msg.fixExecuted = !['NEEDS_APPROVAL', 'BLOCKED'].includes(task.stage)
    msg.fixOutcome = { stage: task.stage.toLowerCase(), text: task.message }
    const output = [task.message, ...[task.fix, task.verify].filter(Boolean).map((part) =>
      '退出码：' + (part?.exitCode ?? '未知') + '\n' +
      ([part?.stdout, part?.stderr, part?.errorMessage].filter(Boolean).join('\n') || '（无输出）').slice(0, 4000))]
    await ElMessageBox.alert(output.join('\n\n'), '修复执行结果', { confirmButtonText: '关闭' })
  }

  return { remediating, onRemediate, onApprovePlan }
}

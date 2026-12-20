import { onScopeDispose, ref } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { autoChoose } from '@/api/agent'
import type { DiagnosisReport } from '@/utils/report'

/**
 * 结论卡出现后的自动选择：倒计时结束按「推荐项 → 模型判断 → 继续等」三级处理。
 */
export function useAutoChoose(options: { send: (text: string) => void }) {
  const enabled = ref(false)
  const seconds = ref(60)
  const remaining = ref(0)

  let timer: ReturnType<typeof setInterval> | null = null
  let report: DiagnosisReport | null = null
  // 取消代次：问模型是异步的（最长 70 秒窗口），期间用户可能切会话、新建会话或
  // 自己发了消息。cancel() 只清定时器拦不住已经发出的请求，结果回来时必须凭
  // 代次作废，否则会把用户没打过的内容发进另一个会话。
  let gen = 0

  function cancel() {
    gen++
    if (timer != null) {
      clearInterval(timer)
      timer = null
    }
    remaining.value = 0
    report = null
  }
  onScopeDispose(cancel, true)

  /** 结论卡出现后开始倒计时；没有多个方案或功能关闭时什么都不做。 */
  function start(next: DiagnosisReport) {
    cancel()
    if (!enabled.value) return
    const opts = (next.options || []).filter((o) => o && o.trim())
    if (opts.length < 2) return

    report = next
    remaining.value = seconds.value
    timer = setInterval(() => {
      remaining.value = Math.max(0, remaining.value - 1)
      if (remaining.value === 0) {
        if (timer != null) {
          clearInterval(timer)
          timer = null
        }
        void perform()
      }
    }, 1000)
  }

  async function perform() {
    const target = report
    report = null
    remaining.value = 0
    if (!target) return

    const opts = (target.options || []).map((o) => o.trim()).filter(Boolean)
    if (opts.length < 2) return

    // 1. 推荐项优先，不花模型调用
    const recommend = (target.recommend || '').trim()
    if (recommend && opts.includes(recommend)) {
      ElMessage.info(`已自动选择推荐方案：${recommend}`)
      options.send(recommend)
      return
    }

    // 2. 没有可用推荐项才问模型；模型判断不了就继续等
    const myGen = gen
    try {
      const resp = await autoChoose({
        context: [target.rootCause, target.evidence].filter(Boolean).join('\n'),
        options: opts,
        recommend,
      })
      // 等待期间被取消（切会话 / 新建会话 / 手动发送）→ 结果作废，连提示也不弹。
      if (myGen !== gen) return
      const chosen = resp.code === 0 ? (resp.data.chosen || '').trim() : ''
      if (chosen && opts.includes(chosen)) {
        ElMessage.info(`已自动选择：${chosen}`)
        options.send(chosen)
      } else {
        ElMessage.info('未能自动选择，请手动确认')
      }
    } catch {
      if (myGen !== gen) return
      ElMessage.info('未能自动选择，请手动确认')
    }
  }

  return { enabled, seconds, remaining, start, cancel }
}

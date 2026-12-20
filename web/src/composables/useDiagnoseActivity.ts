import { computed, onScopeDispose, ref, watch, type Ref } from 'vue'
import type { Msg } from './diagnoseTypes'

export function useDiagnoseActivity(messages: Ref<Msg[]>, sessionId: Ref<number | null>,
  running: Ref<boolean>, stopping: Ref<boolean>, visible: Ref<boolean>, mode: Ref<'DIAGNOSE' | 'DEPLOY'>) {
  const result = ref<'done' | 'error' | null>(null)
  let timer: ReturnType<typeof setTimeout> | undefined
  function reset() {
    clearTimeout(timer)
    result.value = null
  }
  watch([sessionId, visible], reset, { flush: 'sync' })
  watch(running, active => { if (active) reset() }, { flush: 'sync' })
  onScopeDispose(reset)

  // 只有当前一轮的实时终止事件能产生短暂反馈，回放与主动取消直接收起。
  function finish(outcome: 'done' | 'error', replay: boolean) {
    if (replay || !running.value || !visible.value || stopping.value) return
    reset()
    result.value = outcome
    timer = setTimeout(reset, 720)
  }
  const activity = computed(() => {
    if (!visible.value) return null
    if (result.value === 'done') return { state: 'done', text: '本轮已结束' } as const
    if (result.value === 'error') return { state: 'error', text: '任务失败' } as const
    if (!running.value) return null
    if (stopping.value) return { state: 'idle', text: '正在停止任务…' } as const
    for (let i = messages.value.length - 1; i >= 0; i--) {
      const m = messages.value[i]
      if (m.kind === 'me' || m.kind === 'stats' || m.kind === 'error') break
      if (m.kind !== 'tool' || m.done) continue
      if (m.name === 'web_search') return { state: 'searching', text: '正在检索资料' } as const
      if (m.name === 'search_memory') return { state: 'searching', text: '正在查找历史经验' } as const
    }
    return { state: 'thinking', text: mode.value === 'DEPLOY' ? '正在执行部署任务' : '正在分析与排查' } as const
  })
  return { activity, finish }
}

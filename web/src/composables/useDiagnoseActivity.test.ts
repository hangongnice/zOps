import { expect, it, vi } from 'vitest'
import { effectScope, ref } from 'vue'
import { useDiagnoseActivity } from './useDiagnoseActivity'
import type { Msg } from './diagnoseTypes'

it('搜索只跟随未结束的工具，区分停止、历史回放和真正完成，切会话清除动画', () => {
  vi.useFakeTimers()
  const scope = effectScope()
  try {
    const sid = ref(1)
    const messages = ref<Msg[]>([])
    const running = ref(true)
    const stopping = ref(false)
    const { activity, finish } = scope.run(() => useDiagnoseActivity(messages, sid, running, stopping, ref(true), ref('DIAGNOSE')))!
    expect(activity.value?.state).toBe('thinking')
    messages.value.push({ id:'a',kind:'tool',callId:'1',name:'web_search',command:'',purpose:'',
      done:false,ok:false,exitCode:null,execMs:0,stdout:'',stderr:'',errorMessage:'' })
    expect(activity.value?.state).toBe('searching')
    const tool = messages.value[0]
    if (tool.kind === 'tool') tool.done = true
    expect(activity.value?.state).toBe('thinking')
    stopping.value = true
    expect(activity.value?.text).toContain('停止')
    stopping.value = false
    finish('error', true)
    running.value = false
    expect(activity.value).toBeNull()
    running.value = true
    finish('done', false)
    running.value = false
    expect(activity.value?.state).toBe('done')
    vi.advanceTimersByTime(800)
    expect(activity.value).toBeNull()
    running.value = true
    finish('error', false)
    running.value = false
    expect(activity.value?.state).toBe('error')
    sid.value = 2
    expect(activity.value).toBeNull()
    expect(vi.getTimerCount()).toBe(0)
  } finally {
    scope.stop()
    vi.useRealTimers()
  }
})

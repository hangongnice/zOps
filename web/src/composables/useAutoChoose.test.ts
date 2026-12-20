import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { useAutoChoose } from '@/composables/useAutoChoose'
import { autoChoose } from '@/api/agent'
import type { DiagnosisReport } from '@/utils/report'

vi.mock('@/api/agent', () => ({ autoChoose: vi.fn() }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { info: vi.fn() } }))

/** 两个方案且没有推荐项 —— 这种情况才会走「问模型」的分支。 */
const report: DiagnosisReport = {
  severity: 'high',
  rootCause: '磁盘写满',
  evidence: 'df -h 显示 100%',
  fixCommand: '',
  verify: '',
  options: ['清理日志', '扩容磁盘'],
  recommend: '',
}

describe('useAutoChoose', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
    vi.clearAllMocks()
  })

  function make(autoChooseImpl: () => Promise<unknown>) {
    const send = vi.fn()
    const ac = useAutoChoose({ send })
    ac.enabled.value = true
    ac.seconds.value = 1
    vi.mocked(autoChoose).mockImplementation(autoChooseImpl as never)
    return { send, ac }
  }

  it('倒计时结束后问模型，结果回来就发送', async () => {
    const { send, ac } = make(async () => ({ code: 0, data: { chosen: '清理日志' } }))
    ac.start(report)
    await vi.advanceTimersByTimeAsync(1000)
    expect(send).toHaveBeenCalledWith('清理日志')
  })

  it('等待模型期间被取消（切会话/手动发送），结果作废且不发送', async () => {
    let resolveChoose: (v: unknown) => void = () => {}
    const { send, ac } = make(
      () => new Promise((resolve) => { resolveChoose = resolve }) as never,
    )
    ac.start(report)

    // 倒计时归零 → perform() 发出请求并挂起
    await vi.advanceTimersByTimeAsync(1000)
    expect(autoChoose).toHaveBeenCalled()

    // 用户在模型返回前切走 / 自己发了消息
    ac.cancel()

    // 模型这时才返回"清理日志"
    resolveChoose({ code: 0, data: { chosen: '清理日志' } })
    await vi.advanceTimersByTimeAsync(0)

    expect(send).not.toHaveBeenCalled()
  })

  it('推荐项在选项里时直接发送，不调用模型', async () => {
    const { send, ac } = make(async () => ({ code: 0, data: { chosen: '' } }))
    ac.start({ ...report, recommend: '扩容磁盘' })
    await vi.advanceTimersByTimeAsync(1000)
    expect(send).toHaveBeenCalledWith('扩容磁盘')
    expect(autoChoose).not.toHaveBeenCalled()
  })
})

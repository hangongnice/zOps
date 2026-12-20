import { preserveIds } from '@/utils/entityId'
import { workspacePath } from '@/utils/workspace'
import type { Ref } from 'vue'
import type { MsgPayload } from '@/utils/sessionHistory'
import { createSseGate } from '@/utils/sseGate'
import { streamTicket } from '@/api/agent'

/**
 * 诊断页 SSE 连接与去重门。
 * 事件处理逻辑仍由页面通过 subscribe 的 wire 回调注册，模块只负责连接生命周期。
 */
export function useDiagnoseStream(ctx: {
  running: Ref<boolean>
  push: (m: MsgPayload) => void
  cancelAutoChoose: () => void
  onSwitched: () => void
  sessionId: () => number | null
  onAccessDenied?: (id: number, message: string) => boolean
}) {
  let es: EventSource | null = null
  let gate = createSseGate()
  let streamOpened = false
  // 订阅代次：换票是异步的，回来时如果已经换了会话 / 离开页面，
  // 这条连接就不能再建（否则会留下一条永不关闭的 EventSource）
  let streamGen = 0
  let reconnectHinted = false
  let reconnectTimer: number | null = null
  let wireFn: ((stream: EventSource, id: number) => void) | null = null

  /** SSE 编号是十进制文本，转换成 Number 会丢掉相邻的大编号。 */
  function admit(name: string, e: Event): string | null {
    if (!(e instanceof MessageEvent) || !gate.admit(name, e.lastEventId)) return null
    return typeof e.data === 'string' ? preserveIds(e.data) : e.data
  }

  function close() {
    if (es) {
      es.close()
      es = null
    }
  }

  function invalidate() {
    streamGen++
  }

  function endReplay() {
    gate.endReplay()
  }

  function noteTerminal() {
    reconnectHinted = false
  }

  function isReplaying(): boolean {
    return gate.replaying
  }

  /** 是否还在补发阶段：期间收到的事件都是历史内容，不该触发任何副作用。 */
  function isCatchUp(): boolean {
    return gate.catchUp
  }

  function subscribe(
    id: number,
    expectReplay = false,
    replayMayRender = false,
    wire?: (stream: EventSource, id: number) => void,
    retry = 0,
  ) {
    if (wire) wireFn = wire
    ctx.cancelAutoChoose()
    dispose()

    const myGen = streamGen

    if (gate.prepare(id, expectReplay, replayMayRender)) {
      ctx.onSwitched()
    }

    streamOpened = false
    if (!retry) reconnectHinted = false

    // SSE 建流改用一次性 ticket（60 秒过期、只能用一次）：
    // 先带 Bearer 头换票，再拼 ?ticket= 建 EventSource。
    // EventSource 断线自动重连会带同一张废票（401），所以关掉内建重连，
    // onError 里自己换票重建——等于把「自动重连」显式化为「重新 subscribe」。
    streamTicket(id)
      .then((resp) => {
        // 换票期间换了会话 / 离开页面：直接丢弃，不建连接
        if (myGen !== streamGen || ctx.sessionId() !== id) {
          return
        }
        if (resp.code !== 0) {
          // 换票失败（403 / 429 / 会话已不存在）：必须收尾，
          // 否则界面永远停在「正在思考」，只有 catch 分支才会解除
          if ([403, 404, 409].includes(resp.code) && ctx.onAccessDenied?.(id, resp.message)) return
          ctx.push({ kind: 'error', text: resp.message || '无法建立实时连接，请重试。' })
          ctx.running.value = false
          gate.endReplay()
          return
        }
        const stream = new EventSource(
          workspacePath(`/api/agent/sessions/${id}/stream?ticket=${encodeURIComponent(resp.data.ticket)}`),
        )
        es = stream
        wireFn?.(stream, id)
        attach(stream, id, retry)
      })
      .catch(() => {
        if (myGen !== streamGen || ctx.sessionId() !== id) return
        if (ctx.running.value && !streamOpened) {
          ctx.push({ kind: 'error', text: '无法建立实时连接，请检查网络与登录状态；如持续失败，请联系管理员。' })
          ctx.running.value = false
        }
        if (!streamOpened) {
          gate.endReplay()
        }
      })
  }

  function attach(stream: EventSource, id: number, retry: number) {
    stream.onopen = () => {
      if (!isCurrent(stream, id)) return
      retry = 0
      streamOpened = true
    }

    stream.onerror = () => {
      // ticket 是一次性的：EventSource 内建重连带废票必 401，所以直接关掉、
      // 由这里显式换票重订（补发门在重订的 gate.prepare 里保持关闭，旧事件继续被挡）。
      stream.close()
      if (!isCurrent(stream, id)) return
      if (es === stream) {
        es = null
      }

      if (!streamOpened && (!retry || retry >= 3) && ctx.running.value) {
        ctx.push({
          kind: 'error',
          text: '无法建立实时连接，请检查网络与登录状态；如持续失败，请联系管理员。',
        })
        ctx.running.value = false
        gate.endReplay()
        return
      }

      if (ctx.running.value) {
        if (!reconnectHinted) {
          reconnectHinted = true
          ctx.push({ kind: 'sys', text: '实时连接中断，正在自动重连…' })
        }
        // 稍等片刻再换票重订，避免后端重启窗口期的密集空转。
        // 句柄必须留着：离开页面后这个定时器仍会触发 subscribe()，
        // 于是后台多出一条永不关闭的 SSE 连接 —— 每断一次线泄漏一条。
        reconnectTimer = window.setTimeout(() => {
          reconnectTimer = null
          if (ctx.running.value && ctx.sessionId() === id) {
            // 必须带上 expectReplay：重连后服务端会重推历史 + 可能补发结束信号，
            // 门要知道「这是重连」才能按断线位置区分「已渲染过的」和「新产生的」。
            subscribe(id, true, false, undefined, retry + 1)
          }
        }, 1500)
      } else {
        // 没有进行中的诊断就没有重连必要；真断开时放开补发门（原语义保留）
        if (es == null) {
          gate.endReplay()
        }
      }
    }
  }

  function isCurrent(stream: EventSource, id: number): boolean {
    return es === stream && ctx.sessionId() === id
  }

  /**
   * 事件流当前是否真的连着。
   *
   * <p>空闲期（后端重启、换票失败、网络瞬断）断掉的连接不会自己恢复：onerror 的
   * 重连分支只在 running 时走，没在跑诊断时只放开补发门就结束。而 send() 仍然会
   * 正常 POST /chat，任务在后台真跑，前端却收不到任何 ToolCall/Final ——
   * 界面永远停在「正在思考」。所以发消息前必须自愈检查一次。
   */
  function isConnected(): boolean {
    return es != null && es.readyState === 1 // 1 = EventSource.OPEN
  }

  /** 离开页面时先让未返回的换票作废，再关连接、清重连定时器。 */
  function dispose() {
    streamGen++
    close()
    if (reconnectTimer != null) {
      clearTimeout(reconnectTimer)
      reconnectTimer = null
    }
  }

  return {
    subscribe,
    admit,
    close,
    invalidate,
    endReplay,
    noteTerminal,
    isReplaying,
    isCatchUp,
    isConnected,
    isCurrent,
    dispose,
    resetReplay: () => { gate = createSseGate() },
  }
}

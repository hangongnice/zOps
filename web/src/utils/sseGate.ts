
// SSE 去重游标 + 补发门。诊断台（DiagnoseView）的订阅统一走这里。
//
// ⚠ 不要在补发期间「丢弃时回退游标」：切换会话后 renderedSeq 归零，
//   补发事件 id 全大于 -1、会被当成新内容，导致 AI 回复/工具卡/结论卡重复渲染。
export interface SseGate {
  /**
   * @param sessionId      目标会话
   * @param expectReplay   服务端会补发历史
   * @param replayMayRender 补发内容要不要渲染。会话**还在跑**时必须为 true：
   *   进行中的内容尚未落库（REST 拉不到），补发是它唯一来源，不渲染就是内容黑洞。
   *   已结束的会话为 false：REST 已把全部历史渲染过，补发再渲染就是「多显示一份」。
   */
  prepare(sessionId: number, expectReplay: boolean, replayMayRender?: boolean): boolean

  admit(eventName: string, rawId: string | null | undefined): boolean

  readonly replaying: boolean

  /**
   * 是否还在补发阶段（从 {@link prepare} 到 {@link endReplay}）。
   *
   * <p>和 {@link replaying} 不是一回事：`replaying` 管「这批内容要不要渲染」，
   * `catchUp` 管「这批内容是不是历史」。**运行中**的会话补发时 `replaying` 为 false
   * （内容没落库，必须渲染），但补发的结论卡仍然属于历史，不该产生副作用。
   */
  readonly catchUp: boolean

  endReplay(): void
}

const CONTROL_EVENTS = new Set(['ReplayEnd'])

/**
 * 「解除进行中」的事件。
 *
 * <p>它们的内容（结论文本、用量）重连后会被跳过，但**状态副作用必须生效** ——
 * 其中 Final 是把界面从「正在思考」切回来的唯一信号。跳过它，界面会一直停留在思考状态。
 */
const STATE_EVENTS = new Set(['Final', 'Failed', 'Cancelled'])

export function createSseGate(): SseGate {
  let renderedSeq = -1n

  let currentSessionId: number | null = null

  let replaying = false

  /**
   * 补发窗口是否还开着。与 replaying 分开：见 {@link SseGate.catchUp} 的说明。
   */
  let catchingUp = false

  /**
   * 断线重连前界面已经渲染到哪儿。
   *
   * <p>重连后服务端会把整段 history 重推一遍。seq ≤ 它的内容已经在界面气泡里了，
   * 再渲染一次就是「点开历史会话内容多显示一份」；但 seq 更大的（断线期间新产生的）
   * 此前一个都没收到，必须补上 —— 重连不重新拉 REST，补发是唯一的内容来源。
   */
  let resumeFrom = -1n

  return {
    prepare(sessionId: number, expectReplay: boolean, replayMayRender = false): boolean {
      const switched = currentSessionId !== sessionId
      if (switched) {
        renderedSeq = -1n
        // 上一个会话的补发游标必须一起清掉。
        // 否则「会话 A 重连到一半就切到会话 B」时，B 的补发事件 id 全小于 A 的游标，
        // 会被当成已渲染而整段吞掉（进行中的内容只存在于补发里）。
        resumeFrom = -1n
        currentSessionId = sessionId
      } else if (expectReplay) {
        // 同会话重订：记下断线前的位置，让补发能「跳过旧的、补上新的」
        resumeFrom = renderedSeq
      }
      // 渲染门只在「换会话进入、且会话已结束」时关闭：只有那种情况 REST 已经把
      // 历史渲染过一遍，补发再渲染就是「多显示一份」。其余情况（同会话重连、以及切进
      // 一个**还在跑**的会话）补发都是内容唯一来源 —— 进行中的内容没落库，REST 拉不到，
      // 不渲染会导致内容缺失、文字断段。
      replaying = expectReplay && switched && !replayMayRender
      // 只要服务端会补发，从这一刻到 ReplayEnd 之间的内容都是历史。
      // 注意这里不能用 replaying：运行中的会话 replaying 为 false，但补发的结论卡
      // 一样是旧的 —— 拿它当「新结论」会武装自动选择倒计时。见 startAutoChoose 的调用点。
      catchingUp = expectReplay
      return switched
    },
    admit(eventName: string, rawId: string | null | undefined): boolean {
      // 补发期间（replaying 且不渲染）先不追加：等收到 ReplayEnd 再一次性放行，
      // 免得刚收到的内容被 REST 拉来的同一批覆盖掉。渲染游标照常推进，新事件不受影响。
      if (CONTROL_EVENTS.has(eventName)) {
        return true
      }
      if (rawId && /^\d+$/.test(rawId)) {
        const seq = BigInt(rawId)
        if (seq <= resumeFrom) {
          // 重连补发的旧事件：内容已经渲染过，但结束信号要放行（否则永远卡在「正在思考」）
          return STATE_EVENTS.has(eventName)
        }
        if (seq <= renderedSeq) {
          return false
        }
        renderedSeq = seq
      }
      return true
    },
    get replaying(): boolean {
      return replaying
    },
    get catchUp(): boolean {
      return catchingUp
    },
    endReplay(): void {
      replaying = false
      // ReplayEnd 之后收到的事件都是实时产生的，补发窗口正式关闭。
      catchingUp = false
      resumeFrom = -1n
    },
  }
}

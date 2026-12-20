import { describe, it, expect } from 'vitest'
import { createSseGate } from './sseGate'

/**
 * SSE 事件门控的状态机测试。
 *
 * <p>前端有两条渲染来源（REST 拉历史 + SSE 补发历史），靠「已渲染的最大事件 id」去重。
 * 换会话时游标归零，补发的事件不能被当成新内容重复渲染；
 * 后端补发完成后发送 ReplayEnd，前端收到它之前不追加内容。
 */
describe('createSseGate', () => {
  it('重连补发时保留停止状态，普通旧正文仍被去重', () => {
    const gate = createSseGate()
    gate.prepare(1, false)
    gate.admit('AssistantText', '8')
    gate.admit('Cancelled', '9')
    gate.prepare(1, true)
    expect(gate.admit('AssistantText', '8')).toBe(false)
    expect(gate.admit('Cancelled', '9')).toBe(true)
  })
  it('首个事件放行，游标随之前进', () => {
    const gate = createSseGate()
    gate.prepare(1, false)

    expect(gate.admit('AssistantText', '0')).toBe(true)
    expect(gate.admit('AssistantText', '1')).toBe(true)
  })

  it('同一个 id 再来一次被拒——补发两遍只渲染一遍', () => {
    const gate = createSseGate()
    gate.prepare(1, false)

    expect(gate.admit('AssistantText', '5')).toBe(true)
    expect(gate.admit('AssistantText', '5')).toBe(false)
  })

  it('更旧的 id 被拒——重连时后端补发历史，不能重复渲染', () => {
    const gate = createSseGate()
    gate.prepare(1, false)
    gate.admit('AssistantText', '9')

    expect(gate.admit('AssistantText', '0')).toBe(false)
    expect(gate.admit('AssistantText', '8')).toBe(false)
    expect(gate.admit('AssistantText', '10')).toBe(true)
  })

  /**
   * 补发窗口（catchUp）与渲染门（replaying）必须分开：
   * 运行中的会话 replaying 为 false（内容要渲染），但它补发的结论卡仍是历史，
   * 不能用来武装「结论超时自动选择」的倒计时 —— 否则用户打开历史看一眼，
   * 60 秒后就会凭空多出一条自动发出的消息。
   */
  it('catchUp 覆盖整个补发窗口，与 replaying 的判断条件不同', () => {
    const gate = createSseGate()
    expect(gate.catchUp).toBe(false)

    // 运行中的会话：replayMayRender=true → 不挡渲染，但仍属补发
    gate.prepare(1, true, true)
    expect(gate.replaying).toBe(false)
    expect(gate.catchUp).toBe(true)

    gate.endReplay()
    expect(gate.catchUp).toBe(false)
  })

  it('不补发的订阅不进入 catchUp', () => {
    const gate = createSseGate()
    gate.prepare(1, false)
    expect(gate.catchUp).toBe(false)
  })

  it('没有 id 的事件照常放行，且不推进游标（ReplayEnd 就没有 id）', () => {
    const gate = createSseGate()
    gate.prepare(1, true)
    gate.admit('AssistantText', '3')

    expect(gate.admit('AssistantText', '')).toBe(true)
    expect(gate.admit('AssistantText', null)).toBe(true)
    // 游标没被无 id 事件动过：id=3 仍算旧事件
    expect(gate.admit('AssistantText', '3')).toBe(false)
  })

  it('非法 id 不参与去重（放行）', () => {
    const gate = createSseGate()
    gate.prepare(1, false)

    expect(gate.admit('AssistantText', 'abc')).toBe(true)
    expect(gate.admit('AssistantText', 'abc')).toBe(true)
  })

  it('换会话：游标归零，新会话的首个事件（id=0）应当放行', () => {
    const gate = createSseGate()
    gate.prepare(1, false)
    gate.admit('AssistantText', '42')

    const switched = gate.prepare(2, true)

    expect(switched).toBe(true)
    expect(gate.admit('AssistantText', '0')).toBe(true)
  })

  it('同一会话重新订阅：游标不归零——重连补发的旧事件必须继续被挡', () => {
    const gate = createSseGate()
    gate.prepare(1, false)
    gate.admit('AssistantText', '42')

    const switched = gate.prepare(1, true)

    expect(switched).toBe(false)
    expect(gate.admit('AssistantText', '0')).toBe(false)
    expect(gate.admit('AssistantText', '42')).toBe(false)
    expect(gate.admit('AssistantText', '43')).toBe(true)
  })

  describe('补发门（replaying）', () => {
    it('prepare 的第二个参数决定是否处于补发态', () => {
      const gate = createSseGate()
      gate.prepare(1, true)
      expect(gate.replaying).toBe(true)

      gate.prepare(2, false)
      expect(gate.replaying).toBe(false)
    })

    it('补发期间：内容丢弃，但游标照常推进（后端锁保证不会因此丢新事件）', () => {
      const gate = createSseGate()
      gate.prepare(1, true)

      // 历史事件：游标推进（这样 REST 已渲染过的、id 更小的补发事件不会重复）
      expect(gate.admit('AssistantText', '7')).toBe(true)
      expect(gate.replaying).toBe(true) // 但内容仍被丢弃

      // 补发结束：内容恢复追加
      gate.endReplay()
      expect(gate.replaying).toBe(false)
      expect(gate.admit('AssistantText', '8')).toBe(true)
    })

    it('endReplay 可重复调用（ReplayEnd 与"永久失败"两条路径都会调它）', () => {
      const gate = createSseGate()
      gate.prepare(1, true)

      gate.endReplay()
      gate.endReplay()

      expect(gate.replaying).toBe(false)
    })

    it('永久失败（服务端拒绝、不会重连）也要能放开补发门，否则内容被永久吞掉', () => {
      const gate = createSseGate()
      gate.prepare(1, true)

      // 后端返回非 2xx（如 token 过期）→ EventSource 不重连 → 永远等不到 ReplayEnd
      gate.endReplay()

      expect(gate.replaying).toBe(false)
    })
  })

  it('ReplayEnd 即使继承了上一个事件的 lastEventId，也必须放行', () => {
    // ReplayEnd 不带 id，浏览器会把上一个事件的 lastEventId 沿用它。
    // 此时游标可能已被最后一个补发事件推到相同值；若按去重规则拒绝，
    // 补发门将无法结束，后续内容会被静默吞掉。
    const gate = createSseGate()
    gate.prepare(1, true)                       // 打开历史会话：预期有补发
    expect(gate.admit('Final', '6')).toBe(true) // 补发到最后一个事件

    // 关键断言：它带着"继承来的 id"，但必须放行 —— 否则门永远关着
    expect(gate.admit('ReplayEnd', '6')).toBe(true)

    // 而且它不该推进游标（它不是一个历史事件）
    expect(gate.admit('AssistantText', '6')).toBe(false)
    expect(gate.admit('AssistantText', '7')).toBe(true)
  })

  it('断线重连：旧内容不重复渲染，但结束信号必须放行（否则界面永远卡在「正在思考」）', () => {
    // Final 是解除「正在思考」的唯一信号，它和正文共用同一个去重游标。
    // 重连后服务端会重推整段 history，Final 的 seq 小于游标，
    // 若随正文一起被当成旧事件丢弃，界面会一直停在思考状态。
    //
    // 只把游标归零不够：已渲染过的正文会再渲染一遍。
    // 重连不重新拉 REST，补发是断线期间新内容的唯一来源。
    // 因此旧的跳过、结束信号放行、新的补上。
    const gate = createSseGate()

    gate.prepare(1, false)                  // 正常进入会话（预期没有补发）
    for (let seq = 0; seq <= 500; seq++) {  // 收到一整轮几百片流式正文
      expect(gate.admit('AssistantText', String(seq))).toBe(true)
    }

    gate.prepare(1, true) // 连接断了，换票重订：同一个会话
    for (let seq = 0; seq <= 500; seq++) {
      expect(
        gate.admit('AssistantText', String(seq)),
        `已渲染过的 seq=${seq} 不该再渲染一次`
      ).toBe(false)
    }

    // 断线期间新产生的内容此前一个都没收到（重连不重新拉 REST），必须补上
    expect(gate.admit('AssistantText', '501')).toBe(true)
    expect(gate.admit('AssistantText', '502')).toBe(true)

    // 最关键：结束信号必须放行，否则「正在思考」永远不解除
    expect(gate.admit('Final', '503')).toBe(true)
  })

  it('重连补发期间照常渲染（重连不重新拉 REST，补发是唯一内容来源）', () => {
    const gate = createSseGate()
    gate.prepare(1, false)
    gate.admit('AssistantText', '0')

    gate.prepare(1, true)
    expect(
      gate.replaying,
      '同会话重连时不能关渲染门，否则断线期间产生的内容会永久丢失'
    ).toBe(false)

    gate.endReplay()
  })

  it('换会话时仍然要关渲染门（那种情况 REST 已经渲染过一遍了）', () => {
    const gate = createSseGate()
    gate.prepare(1, false)
    gate.admit('AssistantText', '0')

    expect(gate.prepare(2, true)).toBe(true)
    expect(gate.replaying, '换会话的重放不该再渲染一遍').toBe(true)
  })

  it('切进一个还在跑的会话：补发必须渲染（进行中的内容只存在于补发里）', () => {
    // 进行中的会话内容尚未落库，REST 拉到的是空的，
    // 唯一有内容的是 SSE 补发。若此时关闭渲染门，回复会缺段。
    // 「REST 已渲染过历史」的假设只对已结束的会话成立。
    const gate = createSseGate()

    gate.prepare(9, true, true) // 切进会话 + 服务端会补发 + 会话还在跑

    expect(
      gate.replaying,
      '门关着的话，补发的内容会整段消失 —— 正是实际界面里缺段与残字的成因'
    ).toBe(false)
  })

  it('切换会话时必须清掉上一个会话留下的补发游标', () => {
    // 会话 A 断线重连留下 resumeFrom=42，未等到 ReplayEnd 就切到会话 B。
    // 若游标不清零，B 的 seq<=42 的补发会被当成已渲染而吞掉，
    // 进行中的内容只存在于补发里，界面会缺段。
    const gate = createSseGate()

    gate.prepare(1, false)
    gate.admit('AssistantText', '42')
    gate.prepare(1, true) // 同会话重连：resumeFrom = 42

    expect(gate.prepare(2, true), '应识别为切换会话').toBe(true)
    expect(
      gate.admit('AssistantText', '10'),
      '会话 B 的补发不能被会话 A 的游标吞掉'
    ).toBe(true)
  })

  it('切进已结束的会话：补发照旧不渲染（防「历史会话多显示一份」）', () => {
    const gate = createSseGate()

    gate.prepare(9, true, false)

    expect(gate.replaying).toBe(true)
  })
})

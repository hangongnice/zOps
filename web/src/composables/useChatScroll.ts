import { nextTick, ref, watch } from 'vue'

/** 对话滚动状态属于当前视图，保持流式追加前的阅读位置。 */
export function useChatScroll() {
  const chatBox = ref<HTMLElement | null>(null)
  /**
   * 此刻视口是否贴着底部 —— 即「用户是否正在跟着 AI 输出看」。
   *
   * 必须在内容入 DOM **之前**调用。若放进 nextTick 里判定，量到的将是
   *   「刚追加内容的高度」而非「追加前的距底距离」：一条超过 140px 的长回复
   *   就会让判定失败、自动滚动被跳过（长回复不跟随、短回复正常）。
   */
  function nearBottomNow(): boolean {
    const el = chatBox.value
    if (!el) return true
    return el.scrollHeight - el.scrollTop - el.clientHeight < 140
  }

  /**
   * 是否跟随最新消息（粘底）。
   *
   * <p>用滚动位置判断，而不是每次追加前现取样：流式输出一帧可能长出几百像素，
   * 现取样会把"还在底部"误判成"用户已经上滚了"，于是一停止就再也不跟随。
   * 只有在用户**主动向上滚**时才关掉，滚回底部自动恢复。
   */
  const autoFollow = ref(true)
  const hasNewMessages = ref(false)
  const showJump = ref(false)

  // 键盘和多行草稿都会改变消息区高度；只让原本在底部的人继续跟随。
  watch(chatBox, (box, _, onCleanup) => {
    if (!box || typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(() => {
      if (autoFollow.value) box.scrollTop = box.scrollHeight
    })
    observer.observe(box)
    onCleanup(() => observer.disconnect())
  })

  function onChatScroll() {
    const box = chatBox.value
    showJump.value = !!box && box.scrollHeight - box.clientHeight - box.scrollTop > 240
    autoFollow.value = nearBottomNow()
    if (autoFollow.value) hasNewMessages.value = false
  }

  /**
   * @param force    无视「用户是否在跟随」，强制回底部（发消息、结束、失败等）
   * @param nearBefore 追加内容**之前**取样的跟随状态；不传则在 nextTick 内现取
   *                   （适用于没有追加内容、只是内容就地更新的场景）
   */
  function scrollToBottom(force = false, nearBefore?: boolean) {
    if (force) { autoFollow.value = true; hasNewMessages.value = false }
    nextTick(() => {
      const el = chatBox.value
      if (!el) return

      const near = nearBefore !== undefined ? nearBefore : autoFollow.value
      if (force || near) {
        el.scrollTop = el.scrollHeight
      }
    })
  }

  function beforeAppend() {
    const near = autoFollow.value && nearBottomNow()
    if (!near) { autoFollow.value = false; hasNewMessages.value = true }
    return near
  }

  return { chatBox, autoFollow, showJump, hasNewMessages, onChatScroll, beforeAppend, scrollToBottom }
}

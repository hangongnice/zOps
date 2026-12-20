import { effectScope, nextTick } from 'vue'
import { expect, it } from 'vitest'
import { useChatScroll } from './useChatScroll'

it('翻阅历史时保留原位，只有确实收到新内容才显示未读提示', async () => {
  const scope = effectScope()
  const scroll = scope.run(useChatScroll)!
  try {
    const box = document.createElement('div')
    Object.defineProperties(box, {scrollHeight: { value:1000 }, clientHeight: { value:300 }})
    scroll.chatBox.value = box
    box.scrollTop = 350
    scroll.onChatScroll()
    expect(scroll.showJump.value).toBe(true)
    expect(scroll.hasNewMessages.value).toBe(false)
    scroll.scrollToBottom(false, scroll.beforeAppend())
    await nextTick()
    expect(scroll.hasNewMessages.value).toBe(true)
    expect(box.scrollTop).toBe(350)
    scroll.scrollToBottom(true)
    await nextTick()
    expect(box.scrollTop).toBeGreaterThanOrEqual(700)
    expect(scroll.autoFollow.value).toBe(true)
    expect(scroll.hasNewMessages.value).toBe(false)
  } finally { scope.stop() }
})

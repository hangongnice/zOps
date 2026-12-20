/**
 * 输入框的 Enter 发送判定。
 *
 * <p>中文输入法组词时按 Enter 是「确认候选词」，不是「发送」。只判断 key 与修饰键
 * 会把半句话直接发出去；旧版输入法不设 isComposing 时用 keyCode 229 表示组词中。
 */
export function isImeComposing(e: Pick<KeyboardEvent, 'isComposing'> & { keyCode?: number }): boolean {
  return e.isComposing || e.keyCode === 229
}

/** Enter 发送、Shift+Enter 换行，组词期间一律不发送。 */
export function shouldSendOnEnter(e: KeyboardEvent): boolean {
  if (e.key !== 'Enter' || e.shiftKey) {
    return false
  }
  return !isImeComposing(e)
}

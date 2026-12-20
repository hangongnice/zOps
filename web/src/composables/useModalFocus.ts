import { nextTick, onBeforeUnmount, watch, type Ref } from 'vue'

const stack: symbol[] = []
const focusable = 'button:not([disabled]), a[href], input:not([disabled]):not([type="hidden"]), select:not([disabled]), textarea:not([disabled]), [contenteditable="true"], [tabindex]:not([tabindex="-1"])'

/** Shared keyboard behavior for custom modals, including nested modal restoration. */
export function useModalFocus(open: () => boolean, dialog: Ref<HTMLElement | null>, close: () => void) {
  const id = Symbol('modal')
  let previous: HTMLElement | null = null
  let generation = 0
  const isTop = () => stack.at(-1) === id
  const focusRoot = () => dialog.value?.focus({ preventScroll: true })

  function onFocus(event: FocusEvent) {
    if (open() && isTop() && event.target instanceof Node && !dialog.value?.contains(event.target)) focusRoot()
  }
  function onKey(event: KeyboardEvent) {
    if (!open() || !isTop()) return
    if (event.key === 'Escape') {
      event.preventDefault()
      event.stopPropagation()
      close()
      return
    }
    if (event.key !== 'Tab') return
    const root = dialog.value
    if (!root) return
    const items = [...root.querySelectorAll<HTMLElement>(focusable)].filter((el) =>
      !el.closest('[hidden], [inert]') && getComputedStyle(el).display !== 'none' && getComputedStyle(el).visibility !== 'hidden')
    const first = items[0]
    const last = items.at(-1)
    if (!first || !last) { event.preventDefault(); focusRoot(); return }
    if (!root.contains(document.activeElement) || document.activeElement === root) {
      event.preventDefault(); (event.shiftKey ? last : first).focus(); return
    }
    if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last.focus() }
    else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first.focus() }
  }
  function release() {
    generation++
    const wasTop = isTop()
    const index = stack.indexOf(id)
    if (index >= 0) stack.splice(index, 1)
    document.removeEventListener('keydown', onKey, true)
    document.removeEventListener('focusin', onFocus)
    if (wasTop && previous?.isConnected) previous.focus({ preventScroll: true })
    previous = null
  }
  watch(open, async (value) => {
    if (!value) { release(); return }
    previous = document.activeElement instanceof HTMLElement ? document.activeElement : null
    if (!stack.includes(id)) stack.push(id)
    document.addEventListener('keydown', onKey, true)
    document.addEventListener('focusin', onFocus)
    const version = ++generation
    await nextTick()
    if (version === generation && open() && isTop()) focusRoot()
  }, { immediate: true })
  onBeforeUnmount(release)
}

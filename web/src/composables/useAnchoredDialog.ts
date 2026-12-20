import { nextTick, onBeforeUnmount, ref, watch, type CSSProperties, type Ref } from 'vue'

const VIEWPORT_MARGIN = 12

const ANCHOR_GAP = 8

export const MEASURE_STYLE: CSSProperties = { visibility: 'hidden', left: '0px', top: '0px' }

export function panelStyleOf(position: Ref<CSSProperties | null>): CSSProperties {
  const p = position.value
  if (p) return p
  return MEASURE_STYLE
}

export interface AnchoredDialog {
  open: Ref<boolean>

  toggle: () => void

  position: Ref<CSSProperties | null>
}

export function useAnchoredDialog(
  rootRef: Ref<HTMLElement | null>,
  panelRef: Ref<HTMLElement | null>,
  options: { alignEndTo?: () => Element | null | undefined; preferBelow?: boolean } = {},
): AnchoredDialog {
  const open = ref(false)
  const position = ref<CSSProperties | null>(null)
  let resizeObserver: ResizeObserver | null = null
  let resizeFrame: number | null = null
  function stopObserving() {
    resizeObserver?.disconnect()
    resizeObserver = null
    if (resizeFrame != null) cancelAnimationFrame(resizeFrame)
    resizeFrame = null
  }

  function place(): void {
    const anchor = rootRef.value
    const panel = panelRef.value
    if (!anchor || !panel) return

    const a = anchor.getBoundingClientRect()
    const viewport = window.visualViewport
    const width = viewport?.width || window.innerWidth
    const height = viewport?.height || window.innerHeight
    const x = viewport?.offsetLeft || 0
    const y = viewport?.offsetTop || 0
    const availableWidth = Math.max(0, width - VIEWPORT_MARGIN * 2)
    panel.style.maxWidth = `${availableWidth}px`
    panel.style.minWidth = `${Math.min(220, availableWidth)}px`
    // offset/scroll sizes exclude the pop-in transform, unlike getBoundingClientRect.
    const naturalHeight = panel.scrollHeight + panel.offsetHeight - panel.clientHeight
    const above = Math.max(0, a.top - y - ANCHOR_GAP - VIEWPORT_MARGIN)
    const below = Math.max(0, y + height - a.bottom - ANCHOR_GAP - VIEWPORT_MARGIN)
    const upwards = options.preferBelow
      ? naturalHeight > below && above > below
      : naturalHeight <= above || above >= below
    const maxHeight = Math.max(0, Math.min(height - VIEWPORT_MARGIN * 2, upwards ? above : below))
    const renderedHeight = Math.min(naturalHeight, maxHeight)
    const edge = options.alignEndTo?.()?.getBoundingClientRect().right
    const desiredLeft = edge == null ? a.left : edge - panel.offsetWidth
    const left = Math.max(x + VIEWPORT_MARGIN, Math.min(desiredLeft, x + width - panel.offsetWidth - VIEWPORT_MARGIN))
    const candidate = upwards ? a.top - ANCHOR_GAP - renderedHeight : a.bottom + ANCHOR_GAP
    const top = Math.max(y + VIEWPORT_MARGIN, Math.min(candidate, y + height - renderedHeight - VIEWPORT_MARGIN))
    position.value = { left: `${Math.round(left)}px`, top: `${Math.round(top)}px`, maxWidth: `${availableWidth}px`,
      minWidth: `${Math.min(220, availableWidth)}px`, maxHeight: `${Math.floor(maxHeight)}px`, overflowY: 'auto',
      overscrollBehavior: 'contain', transformOrigin: (upwards ? 'bottom ' : 'top ') + (edge == null ? 'left' : 'right') }
  }

  function close(): void {
    open.value = false
  }

  function onPointerDown(e: PointerEvent): void {
    const target = e.target
    if (!(target instanceof Node)) return

    const root = rootRef.value
    const panel = panelRef.value
    if (root && root.contains(target)) return
    if (panel && panel.contains(target)) return
    close()
  }

  function onKeyDown(e: KeyboardEvent): void {
    if (e.key === 'Escape') { e.preventDefault(); close(); rootRef.value?.querySelector('button')?.focus(); return }
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) return
    if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement || e.target instanceof HTMLSelectElement) return
    const items = [...(panelRef.value?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]:not(:disabled)') || [])]
    if (!items.length) return
    e.preventDefault()
    const index = items.indexOf(document.activeElement as HTMLButtonElement)
    const next = e.key === 'Home' ? 0 : e.key === 'End' ? items.length - 1
      : e.key === 'ArrowDown' ? (index + 1) % items.length : (index - 1 + items.length) % items.length
    items[next]?.focus()
  }

  function onResize(): void {
    place()
  }

  function onScroll(event: Event): void {
    if (event.target instanceof Node && panelRef.value?.contains(event.target)) return
    close()
  }

  watch(open, async (isOpen) => {
    if (!isOpen) {
      stopObserving()
      if (panelRef.value?.contains(document.activeElement)) rootRef.value?.querySelector('button')?.focus()
      position.value = null
      return
    }

    await nextTick()
    if (!open.value) return
    place()
    if (typeof ResizeObserver !== 'undefined' && panelRef.value) {
      resizeObserver?.disconnect()
      resizeObserver = new ResizeObserver(() => {
        // Never write layout in the ResizeObserver delivery phase itself.
        if (!open.value || resizeFrame != null) return
        resizeFrame = requestAnimationFrame(() => {
          resizeFrame = null
          if (open.value) place()
        })
      })
      resizeObserver.observe(panelRef.value)
      const alignTo = options.alignEndTo?.()
      if (alignTo) resizeObserver.observe(alignTo)
    }
    const firstControl = panelRef.value?.querySelector<HTMLButtonElement>('[role="menuitem"]:not(:disabled), button:not(:disabled)')
    firstControl?.focus({ preventScroll: true })
  })

  watch(
    open,
    (isOpen) => {
      if (isOpen) {
        document.addEventListener('pointerdown', onPointerDown, true)
        document.addEventListener('keydown', onKeyDown)
        window.addEventListener('resize', onResize)
        window.visualViewport?.addEventListener('resize', onResize)

        window.addEventListener('scroll', onScroll, true)
      } else {
        document.removeEventListener('pointerdown', onPointerDown, true)
        document.removeEventListener('keydown', onKeyDown)
        window.removeEventListener('resize', onResize)
        window.visualViewport?.removeEventListener('resize', onResize)
        window.removeEventListener('scroll', onScroll, true)
      }
    },
    { immediate: true }
  )

  onBeforeUnmount(() => {
    stopObserving()
    document.removeEventListener('pointerdown', onPointerDown, true)
    document.removeEventListener('keydown', onKeyDown)
    window.removeEventListener('resize', onResize)
    window.visualViewport?.removeEventListener('resize', onResize)
    window.removeEventListener('scroll', onScroll, true)
  })

  return {
    open,
    toggle: () => {
      open.value = !open.value
    },
    position,
  }
}

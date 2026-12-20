<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch, type CSSProperties } from 'vue'

export interface MenuItem {
  key: string
  label: string

  danger?: boolean
}

const props = defineProps<{
  open: boolean

  x: number
  y: number
  items: MenuItem[]
  teleportTarget?: string
}>()

const emit = defineEmits<{
  (e: 'select', key: string): void
  (e: 'close'): void
}>()

const VIEWPORT_MARGIN = 8

const menuRef = ref<HTMLElement | null>(null)
let returnFocus: HTMLElement | null = null
let active = true

const position = ref<CSSProperties | null>(null)

function place() {
  const el = menuRef.value
  if (!el) return
  const maxWidth = Math.max(0, window.innerWidth - VIEWPORT_MARGIN * 2)
  const maxHeight = Math.max(0, window.innerHeight - VIEWPORT_MARGIN * 2)
  el.style.maxWidth = `${maxWidth}px`
  el.style.minWidth = `${Math.min(148, maxWidth)}px`
  const width = el.offsetWidth
  const height = Math.min(el.scrollHeight + el.offsetHeight - el.clientHeight, maxHeight)

  const left = Math.max(VIEWPORT_MARGIN, Math.min(
    Math.max(VIEWPORT_MARGIN, props.x),
    window.innerWidth - width - VIEWPORT_MARGIN
  ))
  const top = Math.max(VIEWPORT_MARGIN, Math.min(
    Math.max(VIEWPORT_MARGIN, props.y),
    window.innerHeight - height - VIEWPORT_MARGIN
  ))
  position.value = { left: `${Math.round(left)}px`, top: `${Math.round(top)}px`, maxHeight: `${maxHeight}px`, maxWidth: `${maxWidth}px`, overflowY: 'auto', overscrollBehavior: 'contain' }
}

const HIDDEN_STYLE: CSSProperties = { visibility: 'hidden', left: '0px', top: '0px' }

function menuStyle() {
  if (position.value) return position.value
  return HIDDEN_STYLE
}

function onPointerDown(e: PointerEvent) {
  const target = e.target
  const el = menuRef.value
  if (target instanceof Node && el && el.contains(target)) return

  emit('close')
}

function restoreFocus() {
  if (returnFocus?.isConnected) returnFocus.focus({ preventScroll: true })
}

function onKeyDown(e: KeyboardEvent) {
  if (e.key === 'Escape') {
    e.preventDefault()
    e.stopPropagation()
    restoreFocus()
    emit('close')
    return
  }
  const menu = menuRef.value
  if (!menu?.contains(document.activeElement)) return
  if (e.key === 'Tab') { emit('close'); return }
  const buttons = [...menu.querySelectorAll<HTMLButtonElement>('[role="menuitem"]:not(:disabled)')]
  if (!buttons.length || !['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) return
  e.preventDefault()
  e.stopPropagation()
  const current = buttons.indexOf(document.activeElement as HTMLButtonElement)
  const index = e.key === 'Home' ? 0 : e.key === 'End' ? buttons.length - 1
    : e.key === 'ArrowDown' ? (current + 1) % buttons.length : (current - 1 + buttons.length) % buttons.length
  buttons[index]?.focus()
}

async function select(key: string) {
  const containingDialog = menuRef.value?.closest<HTMLElement>('[role="dialog"]')
  restoreFocus()
  emit('select', key)
  await nextTick()
  if (!returnFocus?.isConnected) containingDialog?.querySelector<HTMLButtonElement>('button:not(:disabled)')?.focus()
}

function onScroll(event: Event) {
  if (event.target instanceof Node && menuRef.value?.contains(event.target)) return
  emit('close')
}

function bind() {
  document.addEventListener('pointerdown', onPointerDown, true)
  window.addEventListener('resize', onScroll)
  window.addEventListener('blur', onScroll)

  window.addEventListener('scroll', onScroll, true)
}

function unbind() {
  document.removeEventListener('pointerdown', onPointerDown, true)
  window.removeEventListener('resize', onScroll)
  window.removeEventListener('blur', onScroll)
  window.removeEventListener('scroll', onScroll, true)
}

watch(
  () => props.open,
  async (open) => {
    if (!open) {
      position.value = null
      unbind()
      return
    }

    returnFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
    await nextTick()
    if (!active || !props.open) return
    place()
    bind()
    await nextTick()
    if (active && props.open) menuRef.value?.querySelector<HTMLButtonElement>('[role="menuitem"]')?.focus({ preventScroll: true })
  }
)

onBeforeUnmount(() => { active = false; unbind() })
</script>

<template>
  <Teleport v-if="open" :to="teleportTarget || 'body'">
    <div
      v-if="open"
      ref="menuRef"
      class="ctx-menu pop-in"
      role="menu"
      :style="menuStyle()"
      @contextmenu.prevent
      @keydown="onKeyDown"
    >
      <button
        v-for="item in items"
        :key="item.key"
        type="button"
        role="menuitem"
        class="ctx-item"
        :class="{ danger: item.danger }"
        @click="select(item.key)"
      >
        {{ item.label }}
      </button>
    </div>
  </Teleport>
</template>

<style scoped>
.ctx-menu {
  position: fixed;
  z-index: 1200;
  min-width: 148px;
  padding: 4px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-input);
  box-shadow: 0 8px 28px rgba(16, 24, 40, 0.12);
  cursor: default;
  /* pop-in 的 origin 默认在底边（贴按钮的浮层用），右键菜单改从点击点展开 */
  transform-origin: 0 0;
}

.ctx-item {
  display: block;
  width: 100%;
  padding: 7px 10px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text);
  font: inherit;
  font-size: var(--fs-sm);
  text-align: left;
  white-space: nowrap;
  cursor: pointer;
  transition: background-color var(--dur-fast) var(--ease-out);
}

.ctx-item:hover {
  background: var(--bg-hover);
}

.ctx-item.danger {
  color: var(--danger);
}

.ctx-item.danger:hover {
  background: var(--danger-soft);
}
</style>

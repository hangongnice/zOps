<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onDeactivated, ref, shallowRef, useId, watch } from 'vue'
import { useEdition } from '@/composables/useEdition'
import { operationGuides } from '@/config/operationGuides'
import RIcon from '@/ridge/RIcon.vue'

const props = defineProps<{ page: string; title?: string }>()
const { enterprise } = useEdition()
const id = useId()
const trigger = ref<HTMLButtonElement>()
const panel = ref<HTMLElement>()
const ring = ref<HTMLElement>()
const target = shallowRef<HTMLElement>()
const open = ref(false)
const assets = ref(false)
const steps = computed(() => {
  if (props.page === 'hosts' && assets.value) return operationGuides['hosts-assets']
  if (props.page === 'notices' && enterprise?.value) return operationGuides['team-notices']
  return operationGuides[props.page] ?? []
})
const index = ref(0)
const step = computed(() => steps.value[index.value])
const available = ref(false)
const shortcut = computed(() => props.page === 'hosts' ? target.value?.dataset.guideAction : undefined)
const onScreen = ref(false)

function findControl(label: string) {
  const main = trigger.value?.closest('main')
  if (!main) return
  const visible = (el: HTMLElement) => el.getClientRects().length && getComputedStyle(el).visibility !== 'hidden'
    && !el.closest('.workspace-toolbar,.guide-trigger,[inert],[aria-hidden="true"]')
  const anchor = Array.from(main.querySelectorAll<HTMLElement>('[data-guide]'))
    .find(el => el.dataset.guide === label && visible(el))
  if (anchor) return anchor
  const candidates = main.querySelectorAll<HTMLElement>('button,a,input,select,textarea,h1,h2,h3,th,label,summary,strong,.el-select__placeholder')
  let partial: HTMLElement | undefined
  for (const el of candidates) {
    if (!visible(el)) continue
    const labels = [el.innerText?.trim(), el.title, el.getAttribute('aria-label'), el.getAttribute('placeholder')]
    if (labels.includes(label)) return el
    if (!partial && labels.some(text => text?.startsWith(label) && /^[\s（(·:：0-9]/.test(text.slice(label.length)))) partial = el
  }
  return partial
}

let frame = 0
let size: ResizeObserver | undefined
let changes: MutationObserver | undefined
function queuePosition() {
  if (!frame) frame = requestAnimationFrame(position)
}
function position() {
  frame = 0
  const card = panel.value
  if (!open.value || !card || !ring.value) return
  if (target.value && !target.value.getClientRects().length) bindTarget()
  const node = target.value
  const r = node?.getBoundingClientRect()
  const vw = document.documentElement.clientWidth
  const vh = window.innerHeight
  const pad = 12, gap = 20
  const w = card.offsetWidth
  const horizontal = r && Math.max(r.left, vw - r.right) >= w + gap + pad
  const room = r && !horizontal ? Math.floor(Math.max(vh - r.bottom, r.top) - gap - pad) : vh
  card.style.setProperty('--room', Math.max(200, room) + 'px')
  const h = card.offsetHeight
  const clamp = (n: number, max: number) => Math.max(pad, Math.min(n, max - pad))
  let left = vw - w - pad, top = clamp((trigger.value?.getBoundingClientRect().bottom || 56) + 12, vh - h)
  let side = ''
  available.value = !!node && !node.matches(':disabled,[aria-disabled=true]')
  onScreen.value = false
  if (r && r.width && r.height && r.bottom > 0 && r.top < vh && r.right > 0 && r.left < vw) {
    const cx = r.left + r.width / 2, cy = r.top + r.height / 2
    const under = vh - r.bottom, above = r.top
    const vertical = Math.max(under, above) >= h + gap + pad
    if (vertical || !horizontal) {
      const below = under >= h + gap + pad || under >= above
      left = clamp(cx - w / 2, vw - w)
      top = clamp(below ? r.bottom + gap : r.top - h - gap, vh - h)
      side = below ? 'top' : 'bottom'
      card.style.setProperty('--tip', Math.max(22, Math.min(w - 22, cx - left)) + 'px')
    } else {
      const right = vw - r.right > r.left
      left = right ? r.right + gap : r.left - w - gap
      top = clamp(cy - h / 2, vh - h)
      side = right ? 'left' : 'right'
      card.style.setProperty('--tip', Math.max(22, Math.min(h - 22, cy - top)) + 'px')
    }
    Object.assign(ring.value.style, {
      left: r.left - 5 + 'px', top: r.top - 5 + 'px', width: r.width + 10 + 'px', height: r.height + 10 + 'px',
    })
    onScreen.value = vertical || !!horizontal
  }
  if (!onScreen.value) {
    side = ''
    if (vw < 600) top = vh - h - pad
  }
  card.dataset.side = side
  card.style.left = left + 'px'
  card.style.top = top + 'px'
  card.style.visibility = 'visible'
}
function bindTarget() {
  const next = findControl(step.value[0])
  if (target.value === next) return
  if (target.value) size?.unobserve(target.value)
  target.value = next
  if (next) size?.observe(next)
}
async function select(i: number) {
  index.value = i
  await nextTick()
  if (!open.value || !panel.value) return
  bindTarget()
  target.value?.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: 'instant' })
  cancelAnimationFrame(frame)
  position()
  panel.value.querySelector<HTMLButtonElement>('[aria-current=step]')?.focus({ preventScroll: true })
  panel.value.querySelector<HTMLElement>('.step-body')?.scrollIntoView({ block: 'nearest', behavior: 'instant' })
}
function close(restore = true) {
  if (!open.value) return
  open.value = false
  window.removeEventListener('scroll', queuePosition, true)
  window.removeEventListener('resize', queuePosition)
  document.removeEventListener('pointerdown', outside, true)
  document.removeEventListener('focusin', outside)
  changes?.disconnect()
  size?.disconnect()
  cancelAnimationFrame(frame)
  frame = 0
  target.value = undefined
  onScreen.value = false
  if (restore) {
    const button = trigger.value
    const fallback = button?.closest('.pt-tools')?.querySelector<HTMLButtonElement>('.pt-more')
    const control = button?.getClientRects().length ? button : fallback
    control?.focus({ preventScroll: true })
  }
}
function outside(e: Event) {
  if (!panel.value?.contains(e.target as Node) && !trigger.value?.contains(e.target as Node)) close(false)
}
async function start() {
  if (open.value) return close()
  const main = trigger.value?.closest('main')
  assets.value = !!main?.querySelector('[data-host-view="assets"] .asset-workspace')
  index.value = 0
  open.value = true
  await nextTick()
  if (!panel.value) return
  size = new ResizeObserver(queuePosition)
  size.observe(panel.value)
  if (main) {
    changes = new MutationObserver(() => {
      if (!target.value) bindTarget()
      queuePosition()
    })
    changes.observe(main, { childList: true, subtree: true })
  }
  window.addEventListener('scroll', queuePosition, true)
  window.addEventListener('resize', queuePosition)
  document.addEventListener('pointerdown', outside, true)
  document.addEventListener('focusin', outside)
  await select(0)
}
async function locate() {
  bindTarget()
  const node = target.value
  if (!node || node.matches(':disabled,[aria-disabled=true]')) return queuePosition()
  // Only explicitly marked navigation controls can be activated from the guide.
  if (shortcut.value === 'add') {
    close()
    node.click()
    return
  }
  if (shortcut.value === 'assets') {
    node.click()
    await nextTick()
    if (!open.value) return
    assets.value = true
    return select(0)
  }
  node.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'instant' })
  const input = node.matches('button,a[href],input,textarea,select,summary,[tabindex]') ? node :
    node.querySelector<HTMLElement>('input,select,textarea')
  if (input) {
    close(false)
    input.focus({ preventScroll: true })
  } else queuePosition()
}
watch(() => props.page, () => close(false))
onDeactivated(() => close(false))
onBeforeUnmount(() => close(false))
</script>

<template>
  <button v-if="steps.length" ref="trigger" type="button" class="guide-trigger" aria-haspopup="dialog"
    :aria-expanded="open" :aria-controls="open ? id : undefined" @click="start">
    <RIcon name="book-open" :size="16"/>操作指引
  </button>
  <Teleport to="body">
    <div v-if="open && step" class="operation-tour">
      <div v-show="onScreen" ref="ring" class="guide-ring" aria-hidden="true" />
      <section :id="id" ref="panel" role="dialog" :aria-label="(title || '') + '操作指引'" class="guide-panel"
        @keydown.esc.prevent.stop="close()" @keydown.left.prevent.stop="select(Math.max(0,index-1))"
        @keydown.right.prevent.stop="select(Math.min(steps.length-1,index+1))">
        <header>
          <span class="guide-symbol"><RIcon name="book-open" :size="18"/></span>
          <strong>{{ title || '本页' }}</strong><span>操作指引</span>
          <button type="button" class="dismiss" aria-label="关闭指引" title="关闭指引 (Esc)" @click="close()"><RIcon name="x" /></button>
        </header>
        <ol>
          <li v-for="([label,heading,body,note],i) in steps" :key="i" :class="{ active:i===index }">
            <button type="button" class="step-title" :aria-current="i===index?'step':undefined"
              :aria-expanded="i===index" @click="select(i)">
              <span class="number">{{ i+1 }}</span>{{ heading }}
            </button>
            <div v-if="i===index" class="step-body">
              <p>{{ body }}{{ enterprise ? note : '' }}</p>
              <button v-if="target && available" type="button" class="locate" @click="locate">
                <template v-if="shortcut==='add'"><RIcon name="plus" :size="15"/>打开添加主机表单</template>
                <template v-else-if="shortcut==='assets'"><RIcon name="arrow-right" :size="15"/>切换到资产管理并继续</template>
                <template v-else><RIcon name="scan-search" :size="15"/>定位「{{ label }}」</template>
              </button>
              <span v-else class="hint"><RIcon name="info" :size="15"/>{{ label }}{{ target ? '暂不可用' : '当前未显示' }}</span>
            </div>
          </li>
        </ol>
        <footer>
          <small aria-live="polite">第 {{ index+1 }} / {{ steps.length }} 步</small>
          <button type="button" class="sk-btn" :disabled="!index" @click="select(index-1)">上一步</button>
          <button type="button" class="sk-btn sk-btn-primary" @click="index===steps.length-1 ? close() : select(index+1)">
            {{ index===steps.length-1 ? '结束指引' : '下一步' }}
            <RIcon v-if="index<steps.length-1" name="arrow-right" :size="15"/>
          </button>
        </footer>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.guide-trigger { display:inline-flex; align-items:center; gap:6px; min-height:32px; white-space:nowrap; font:inherit; font-size:13px; color:var(--accent); background:none; border:0; border-radius:8px; cursor:pointer; }
.guide-trigger[aria-expanded=true] { color:var(--accent); background:var(--accent-soft); }
.operation-tour { position:fixed; inset:0; z-index:2100; pointer-events:none; color:var(--text); font-size:14px; line-height:1.55; }
.guide-ring { position:fixed; border-radius:12px; border:2px solid var(--accent); box-shadow:0 0 0 4px var(--accent-soft),0 0 0 150vmax rgb(12 26 50 / 14%); }
.guide-panel { position:fixed; visibility:hidden; pointer-events:auto; box-sizing:border-box; width:min(362px,100vw - 24px); max-height:min(var(--room,100dvh),100dvh - 24px); display:flex; flex-direction:column; border:1px solid var(--border); border-radius:16px; background:var(--bg-card); box-shadow:0 16px 44px rgb(14 34 66 / 18%),0 3px 8px rgb(14 34 66 / 8%); }
.guide-panel:not([data-side=""])::before { content:''; position:absolute; width:12px; height:12px; background:var(--bg-card); border:solid var(--border); border-width:1px 0 0 1px; }
[data-side=top]::before { top:-7px; left:var(--tip); transform:translateX(-50%) rotate(45deg); }
[data-side=bottom]::before { bottom:-7px; left:var(--tip); transform:translateX(-50%) rotate(225deg); }
[data-side=left]::before { left:-7px; top:var(--tip); transform:translateY(-50%) rotate(-45deg); }
[data-side=right]::before { right:-7px; top:var(--tip); transform:translateY(-50%) rotate(135deg); }
header,footer,.dismiss,.guide-symbol,.locate,.hint,.step-title,.number { display:flex; align-items:center; gap:8px; }
header,footer { flex:none; margin:0 18px; padding:12px 0; color:var(--text-muted); font-size:13px; }
header { border-bottom:1px solid var(--border); }
strong { color:var(--text); font-size:16px; font-weight:620; }
.guide-symbol,.dismiss { justify-content:center; width:32px; height:32px; border-radius:9px; }
.guide-symbol { background:var(--accent-soft); color:var(--accent); }
button:not(.sk-btn) { border:0; font:inherit; cursor:pointer; }
.dismiss { margin-left:auto; margin-right:-6px; color:inherit; background:none; }
.dismiss:hover,.step-title:hover { background:var(--bg-hover); color:var(--accent); }
.guide-panel button:focus-visible { outline:2px solid var(--accent); outline-offset:-2px; }
ol { margin:0; padding:10px 14px; list-style:none; overflow:auto; overscroll-behavior:contain; }
li { position:relative; color:var(--text-muted); }
li:not(:last-child)::before { content:''; position:absolute; top:34px; bottom:-9px; left:17px; border-left:1px solid var(--border); }
button.step-title { width:100%; position:relative; min-height:42px; gap:12px; padding:6px; border-radius:9px; background:none; color:inherit; text-align:left; font-weight:520; }
.number { width:24px; height:24px; box-sizing:border-box; justify-content:center; flex:none; border-radius:50%; background:var(--bg-subtle); border:1px solid var(--border); font-weight:600; font-size:12px; font-variant-numeric:tabular-nums; }
.active .number { background:var(--inverse-bg); color:var(--inverse-fg); border-color:transparent; }
.active .step-title { color:var(--text); font-size:16px; font-weight:620; }
.step-body { margin:0 6px 4px 42px; color:var(--text-muted); animation:reveal .18s ease-out; }
p { margin:0; line-height:1.7; }
button.locate,.hint { min-height:32px; margin:3px 0 0; padding:0; background:none; font-size:13px; gap:5px; }
.locate { color:var(--accent); }
.locate:hover { text-decoration:underline; text-underline-offset:3px; }
footer { border-top:1px solid var(--border); }
footer small { margin-right:auto; font-size:13px; font-variant-numeric:tabular-nums; }
footer .sk-btn { min-height:34px; gap:6px; }
@keyframes reveal { from { opacity:.45; transform:translateY(3px) } }
@media (max-width:600px) {
  header,footer { padding:8px 0; margin:0 12px; }
  .guide-panel { width:calc(100vw - 24px); max-height:min(var(--room,56dvh),56dvh,430px); }
  ol { padding:6px 10px; }
  .dismiss,footer .sk-btn { min-height:40px; }
}
</style>

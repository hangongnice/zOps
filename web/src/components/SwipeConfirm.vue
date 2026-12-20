<script setup lang="ts">
import { computed, ref, onMounted, useId } from 'vue'

const props = defineProps<{ label: string; focusOnMount?: boolean }>()
const emit = defineEmits<{ confirm: [] }>()
const track = ref<HTMLElement>()
onMounted(() => {
  if (props.focusOnMount) track.value?.querySelector<HTMLElement>('[role=slider]')?.focus()
})
const progress = ref(0)
const completed = ref(false)
const hint = useId()
const usingKeys = ref(false)
const dragging = ref(false)
const distance = computed(() => Math.round(100 * progress.value))
let pointer: number | undefined
let origin = 0
let travel = 1
function begin(e: PointerEvent) {
  if (completed.value || pointer !== undefined || e.button !== 0 || !track.value) return
  const knob = e.currentTarget as HTMLElement
  travel = track.value.clientWidth - knob.offsetWidth - 8
  if (travel < 20) return
  progress.value = 0
  usingKeys.value = false
  knob.setPointerCapture(e.pointerId)
  dragging.value = true
  pointer = e.pointerId
  origin = e.clientX
}
function move(e: PointerEvent) {
  if (pointer === undefined || e.pointerId !== pointer) return
  progress.value = Math.max(0, Math.min(1, (e.clientX - origin) / travel))
}
function finish() {
  if (completed.value) return
  progress.value = 1
  completed.value = true
  emit('confirm')
}
function release(e: PointerEvent) {
  if (pointer === undefined || pointer !== e.pointerId) return
  move(e)
  dragging.value = false
  pointer = undefined
  if (progress.value >= .96) finish()
  else progress.value = 0
}
function cancel(e: PointerEvent) {
  if (pointer === undefined || pointer !== e.pointerId) return
  dragging.value = false
  pointer = undefined
  progress.value = 0
}
function keyboard(e: KeyboardEvent) {
  if (completed.value || pointer !== undefined) return
  if (!['Enter',' ','Home','End','ArrowLeft','ArrowDown','ArrowRight','ArrowUp'].includes(e.key)) return
  usingKeys.value = true
  e.preventDefault()
  e.stopPropagation()
  if (e.key === 'Enter' || e.key === ' ') {
    if (progress.value === 1 && !e.repeat) finish()
  } else if (e.key === 'Home') progress.value = 0
  else if (e.key === 'End') progress.value = 1
  else progress.value = Math.max(0,Math.min(1,progress.value+(['ArrowRight','ArrowUp'].includes(e.key) ? 0.25 : -0.25)))
}
</script>

<template>
  <div ref="track" class="swipe-confirm" :class="{ done:completed, usingKeys, dragging }" :style="{ '--step':progress }">
    <div class="swipe-fill" aria-hidden="true"></div>
    <span class="swipe-title" aria-hidden="true">{{ completed ? '已确认' : distance===100 ? '松开或按回车确认' : label }}</span>
    <div class="swipe-knob" title="向右拖动，或按 End 再按回车" role="slider" :tabindex="completed ? -1 : 0" :aria-label="label"
      :aria-describedby="hint" :aria-disabled="completed" aria-valuemin="0" aria-valuemax="100"
      :aria-valuenow="distance" :aria-valuetext="completed ? '已确认' : distance+'%'"
      @pointerdown="begin" @pointermove="move" @pointerup="release" @pointercancel="cancel" @lostpointercapture="cancel" @keydown="keyboard">
      <svg viewBox="0 0 24 24" width="19" height="19" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path :d="completed ? 'M5 12l5 5 9-10' : 'M5 12h14m-6-6 6 6-6 6'" />
      </svg>
    </div>
    <span class="swipe-hint" :id="hint">向右拖到底松开，或按 End 再按回车</span>
  </div>
</template>

<style scoped>
.swipe-confirm {
  --tint:var(--accent);--size:36px;
  user-select:none;position:relative;height:46px;min-width:0;width:100%;display:grid;place-items:center;
  background:color-mix(in srgb,var(--tint) 7%,var(--bg-card));color:var(--tint);
  border-radius:99px;border:1px solid color-mix(in srgb,var(--tint) 22%,var(--bg-card));
  font:550 13px/1.35 var(--font-sans);box-sizing:border-box;isolation:isolate;
}
.swipe-fill{position:absolute;inset:0 auto 0 0;width:calc(22px + (100% - 44px)*var(--step));border-radius:99px 0 0 99px;background:var(--tint);opacity:calc(var(--step)*.25);z-index:-1}
.swipe-title{pointer-events:none;white-space:nowrap}
.swipe-knob{display:grid;place-items:center;position:absolute;top:4px;left:calc(4px + (100% - var(--size) - 8px)*var(--step));width:var(--size);height:var(--size);cursor:grab;touch-action:none;background:var(--tint);border-radius:50%;color:var(--bg-card);box-shadow:0 2px 7px #20375c20}
.swipe-knob:active{cursor:grabbing}
.swipe-knob:focus-visible{outline:2px solid var(--tint);outline-offset:2px}
.swipe-hint{position:absolute;clip-path:inset(50%);height:1px;width:1px;white-space:nowrap;overflow:hidden}
.swipe-confirm.usingKeys:not(.done) .swipe-title{font-size:0}
.swipe-confirm.usingKeys:not(.done) .swipe-title:after{content:"按 End 再按回车";font-size:13px}
.swipe-confirm.done{--tint:var(--rz-green)}
.done .swipe-fill{width:100%;border-radius:99px;opacity:.06}
.done .swipe-knob{cursor:default}
[data-motion=comfort] .swipe-confirm:not(.dragging) :is(.swipe-knob,.swipe-fill){transition:left .2s ease,width .2s ease,background .22s ease}
</style>

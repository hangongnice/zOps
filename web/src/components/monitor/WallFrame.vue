<script setup lang="ts" generic="T, K extends string | number">
import '@/styles/pages/monitor-wall.css'
import { computed, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import RIcon from '@/ridge/RIcon.vue'

const props = defineProps<{
  title: string; icon: string; items?: T[]; itemKey: (item: T) => K
  error: string; updated: number; active: boolean; unit: string; emptyText: string; densityLabel: string
}>()
const emit = defineEmits<{ retry: []; visible: [ids: K[]] }>()
const clock = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false })
const wall = ref<HTMLElement>()
const pageSize = ref(16)
const manualSize = ref(false)
const page = ref(1)
const pages = computed(() => Math.max(1, Math.ceil((props.items?.length ?? 0) / pageSize.value)))
const visible = computed(() => props.items?.slice((page.value - 1) * pageSize.value, page.value * pageSize.value) ?? [])
const side = computed(() => Math.sqrt(pageSize.value))
const rotating = ref(false)
const fullscreen = ref(false)
const expanded = ref(false)

function turn(target: number) {
  page.value = target
  wall.value?.querySelector('.tile-field')?.scrollTo?.(0, 0)
}
watch(() => props.items?.length, count => {
  if (!manualSize.value && count) pageSize.value = count <= 4 ? 4 : count <= 9 ? 9 : 16
  if (count !== undefined) {
    page.value = Math.min(page.value, pages.value)
    if (pages.value === 1) rotating.value = false
  }
}, { immediate: true })
watch(pageSize, () => turn(1), { flush: 'sync' })
watch(() => visible.value.map(props.itemKey), (ids, previous) => {
  if (!previous || ids.length !== previous.length || ids.some((id, i) => id !== previous[i])) emit('visible', ids)
}, { immediate: true })
watch([rotating, page, () => props.active, pages], (_, __, cleanup) => {
  if (!rotating.value || !props.active || pages.value < 2) return
  const timer = window.setTimeout(() => turn(page.value % pages.value + 1), 20_000)
  cleanup(() => window.clearTimeout(timer))
})

function fullscreenChanged() { fullscreen.value = !!wall.value && document.fullscreenElement === wall.value }
function escape(event: KeyboardEvent) { if (event.key === 'Escape') expanded.value = false }
async function toggleFullscreen() {
  if (expanded.value) { expanded.value = false; return }
  if (fullscreen.value) { await document.exitFullscreen(); return }
  try {
    if (!wall.value?.requestFullscreen) { expanded.value = true; return }
    await wall.value.requestFullscreen()
  } catch { expanded.value = true }
}
onDeactivated(() => { expanded.value = false })
onMounted(() => {
  document.addEventListener('fullscreenchange', fullscreenChanged)
  document.addEventListener('keydown', escape)
})
onBeforeUnmount(() => {
  document.removeEventListener('fullscreenchange', fullscreenChanged)
  document.removeEventListener('keydown', escape)
})
</script>

<template>
  <section ref="wall" class="monitor-wall" :class="{ expanded }" :data-size="pageSize" :aria-label="title">
    <header class="wall-head">
      <div class="wall-brand"><span class="view-mark"><RIcon :name="icon==='database'?'database':'monitor-play'" :size="21" /></span><h1>{{ title }}</h1></div>
      <div v-if="$slots.counts" class="fleet-counts"><slot name="counts" /></div>
      <div class="wall-tools">
        <select v-model.number="pageSize" :aria-label="densityLabel" @change="manualSize = true">
          <option v-for="size in [4, 9, 16, 25]" :key="size" :value="size">{{ size }} 分屏</option>
        </select>
        <button type="button" class="full-btn" @click="toggleFullscreen">
          <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true"><path :d="fullscreen || expanded ? 'M9 2v7H2m20 0h-7V2M2 15h7v7m6 0v-7h7' : 'M3 9V3h6m6 0h6v6M3 15v6h6m6 0h6v-6'" /></svg>
          {{ fullscreen || expanded ? '退出全屏' : '全屏' }}
        </button>
      </div>
    </header>
    <slot name="notice" />

    <div v-if="error && !items?.length" class="wall-state" role="alert"><p>{{ error }}</p><button type="button" @click="emit('retry')">重试</button></div>
    <div v-else-if="!items" class="wall-state" role="status">正在加载…</div>
    <div v-else-if="!items.length" class="wall-state"><RIcon name="activity" :size="33"/><p>{{ emptyText }}</p><slot name="emptyAction" /></div>
    <div v-else class="tile-field" :style="{ '--side': side }">
      <article v-for="item in visible" :key="itemKey(item)" class="wall-tile">
        <slot name="tile" :item="item" :size="pageSize" />
      </article>
    </div>

    <footer class="wall-foot">
      <span v-if="error && items?.length" role="alert">{{ error }} <button type="button" @click="emit('retry')">重试</button></span>
      <span v-if="items">共 <b>{{ items.length }}</b> {{ unit }} <span v-if="updated" class="update-at">· 更新于 {{ clock.format(updated) }}</span></span>
      <div v-if="items && pages > 1" class="pagination">
        <button type="button" class="rotate-btn" :aria-pressed="rotating" @click="rotating = !rotating">{{ rotating ? '暂停轮播' : '自动轮播' }} <small>20 秒</small></button>
        <button type="button" aria-label="上一屏" :disabled="page === 1" @click="turn(page - 1)">‹</button>
        <span>{{ page }} / {{ pages }} 屏</span>
        <button type="button" aria-label="下一屏" :disabled="page === pages" @click="turn(page + 1)">›</button>
      </div>
    </footer>
  </section>
</template>

<style>
.monitor-wall { --muted: #a2b3c4; --rule: #304151; --cyan: #68dbd4; flex: 1; min-height: 0; display: flex; flex-direction: column; container: wall / inline-size; box-sizing: border-box; background: #101822; color: #eff5fa; color-scheme: dark; font-family: inherit; font-variant-numeric: tabular-nums; }
.monitor-wall.expanded { position: fixed; inset: 0; z-index: 2000; }
.monitor-wall:fullscreen { width: 100%; height: 100%; }
.monitor-wall .wall-head, .monitor-wall .wall-foot { display: flex; flex-wrap: wrap; align-items: center; gap: 12px 24px; flex: none; padding: 14px 20px; background: #131e29; }
.monitor-wall .wall-head { border-bottom: 1px solid var(--rule); }
.monitor-wall .wall-brand, .monitor-wall .fleet-counts, .monitor-wall .fleet-counts > span, .monitor-wall .wall-tools, .monitor-wall .full-btn, .monitor-wall .host-status, .monitor-wall .pagination { display: flex; align-items: center; }
.monitor-wall .wall-brand { gap: 10px; color: var(--cyan); }
.monitor-wall .wall-brand h1 { margin: 0; color: #eff5fa; font-size: 21px; line-height: 1.3; font-weight: 650; }
.monitor-wall .fleet-counts { gap: 16px; border-inline-start: 1px solid var(--rule); padding-inline-start: 22px; }
.monitor-wall .fleet-counts > span { gap: 5px; font-size: 13px; color: var(--muted); }
.monitor-wall .fleet-counts b { color: #eff5fa; font-size: 15px; }
.monitor-wall .dot { display: inline-block; flex: none; width: 6px; height: 6px; border-radius: 50%; background: #a3b0bd; }
.monitor-wall .dot.online { background: #66d8b4; } .monitor-wall .dot.offline { background: #ff9395; }
.monitor-wall .wall-tools { margin-inline-start: auto; gap: 8px; }
.monitor-wall :is(button, select) { border: 1px solid #405262; border-radius: 5px; background: #1c2a38; color: #e8f2f6; font: inherit; font-size: 13px; padding: 5px 10px; min-height: 32px; cursor: pointer; }
.monitor-wall :is(button, select):hover { border-color: #749299; }
.monitor-wall button:disabled { opacity: .4; cursor: default; }
.monitor-wall :is(button, select, a):focus-visible { outline: 2px solid var(--cyan); outline-offset: 2px; }
.monitor-wall .full-btn { gap: 6px; }
.monitor-wall .tile-field { flex: 1; min-height: 0; display: grid; overflow: auto; align-content: stretch; grid-template-columns: repeat(var(--side), minmax(0, 1fr)); grid-template-rows: repeat(var(--side), minmax(min-content, 1fr)); padding: 12px; gap: 9px; }
.monitor-wall .wall-tile { display: flex; flex-direction: column; min-width: 0; gap: 12px; padding: 14px; border: 1px solid var(--rule); border-radius: 6px; background: #17232f; }
.monitor-wall .tile-head, .monitor-wall .tile-foot { display: flex; justify-content: space-between; align-items: flex-start; gap: 8px; }
.monitor-wall .tile-id { min-width: 0; }
.monitor-wall .tile-id h2 { font-size: 17px; line-height: 1.25; font-weight: 620; margin: 0 0 3px; }
.monitor-wall .tile-id :is(a, span) { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.monitor-wall .tile-id a { color: inherit; text-decoration: none; } .monitor-wall .tile-id a:hover { color: var(--cyan); text-decoration: underline; }
.monitor-wall .tile-id > span { font: 12px/1.35 ui-monospace, Consolas, monospace; color: var(--muted); }
.monitor-wall .host-status { gap: 5px; flex: none; color: var(--muted); font-size: 12px; }
.monitor-wall .host-status.online { color: #84e1c2; } .monitor-wall .host-status.offline { color: #ffa3a4; }
.monitor-wall .readings { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; flex: 1; align-content: center; }
.monitor-wall .reading { min-width: 0; } .monitor-wall .reading > span { display: block; color: var(--muted); font-size: 12px; }
.monitor-wall .reading strong { display: block; font: 550 clamp(18px, 1.8cqi, 30px)/1.25 ui-monospace, Consolas, monospace; letter-spacing: -.04em; }
.monitor-wall .reading small { font: 12px/1 system-ui, sans-serif; color: var(--muted); margin-left: 2px; }
.monitor-wall .track, .monitor-wall .track > i { display: block; height: 3px; border-radius: 2px; background: #344456; }
.monitor-wall .track { margin-top: 5px; } .monitor-wall .cpu .track > i { background: var(--cyan); } .monitor-wall .mem .track > i { background: #93adff; } .monitor-wall .disk .track > i { background: #e5b773; }
.monitor-wall .tile-foot { flex-wrap: wrap; align-items: center; color: var(--muted); font-size: 12px; line-height: 1.25; }
.monitor-wall .tile-foot b { font-weight: 550; color: #d0dae5; }
.monitor-wall[data-size="4"] .wall-tile { padding: clamp(14px, 1.4cqi, 24px); gap: 16px; }
.monitor-wall[data-size="4"] .readings { flex: none; gap: 22px; }
.monitor-wall[data-size="4"] .reading strong { font-size: clamp(24px, 2.6cqi, 42px); }
.monitor-wall[data-size="4"] h2 { font-size: 21px; }
.monitor-wall[data-size="25"] .wall-tile { gap: 8px; padding: 9px 12px; }
.monitor-wall[data-size="25"] .reading strong { font-size: clamp(17px, 1.5cqi, 24px); }
.monitor-wall[data-size="25"] .tile-id h2 { font-size: 15px; }
.monitor-wall .wall-foot { justify-content: space-between; padding: 7px 16px; min-height: 32px; box-sizing: border-box; border-top: 1px solid var(--rule); color: var(--muted); font-size: 12px; }
.monitor-wall .wall-foot > span b { color: #e2eaf1; }
.monitor-wall .pagination { gap: 10px; }
.monitor-wall .pagination button { min-height: 27px; padding: 2px 8px; }
.monitor-wall .pagination button[aria-label] { font-size: 20px; line-height: 1; }
.monitor-wall .rotate-btn small { color: var(--muted); } .monitor-wall .rotate-btn[aria-pressed=true] { border-color: var(--cyan); }
.monitor-wall .wall-state { flex: 1; display: grid; align-content: center; justify-items: center; gap: 12px; color: var(--muted); }
.monitor-wall .wall-state p { margin: 0; } .monitor-wall .wall-state a { color: var(--cyan); }
@media (max-height: 850px) {
  .monitor-wall[data-size="25"] .tile-field { gap: 5px; padding: 6px; }
  .monitor-wall[data-size="25"] .wall-tile { gap: 3px; padding: 5px 9px; }
  .monitor-wall[data-size="25"] .reading > span { line-height: 1.15; }
  .monitor-wall[data-size="25"] .reading strong { line-height: 1.1; }
  .monitor-wall[data-size="25"] .track { margin-top: 2px; }
}
@container wall (max-width: 1100px) {
  .monitor-wall .tile-field { grid-template-columns: repeat(auto-fit, minmax(min(208px, 100%), 1fr)); grid-template-rows: none; grid-auto-rows: minmax(min-content, 1fr); }
  .monitor-wall[data-size="4"] .tile-field { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@container wall (max-width: 580px) {
  .monitor-wall .wall-head { padding: 10px 12px; gap: 8px; }
  .monitor-wall .wall-brand { gap: 6px; } .monitor-wall .wall-brand h1 { font-size: 17px; }
  .monitor-wall .fleet-counts { order: 1; width: 100%; border: 0; padding: 0; }
  .monitor-wall .tile-field, .monitor-wall[data-size="4"] .tile-field { grid-template-columns: minmax(0, 1fr); grid-template-rows: none; grid-auto-rows: max-content; align-content: start; padding: 8px; gap: 8px; }
  .monitor-wall[data-size="4"] .cpu-trend { min-height: 72px; }
  .monitor-wall .wall-foot { padding: 6px 10px; gap: 6px; }
  .monitor-wall .pagination { gap: 5px; }
}
@container wall (max-width: 335px) {
  .monitor-wall .fleet-counts, .monitor-wall .pagination { flex-wrap: wrap; gap: 4px 8px; }
  .monitor-wall .fleet-counts > span { white-space: nowrap; gap: 3px; }
  .monitor-wall[data-size] .readings { grid-template-columns: 1fr; gap: 4px; }
  .monitor-wall .reading { display: grid; grid-template-columns: 2rem 1fr auto; align-items: center; gap: 6px; }
  .monitor-wall[data-size] .reading strong { grid-column: 3; grid-row: 1; font-size: 17px; }
  .monitor-wall[data-size] .reading .track { grid-column: 2; grid-row: 1; margin: 0; }
}
</style>

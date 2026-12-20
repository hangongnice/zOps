<script setup lang="ts">
import { onBeforeUnmount, watch, type ObjectDirective } from 'vue'
import type { ComposerAttachment } from '@/composables/useAttachments'
import { useTheme } from '@/composables/useTheme'
import RIcon from '@/ridge/RIcon.vue'
import { createUploadTile, type UploadTile } from './UploadTrayEngine.js'
import { useParticleMotion } from '../useParticleMotion'

defineProps<{ files: ComposerAttachment[] }>()
defineEmits<{ remove: [index: number] }>()
const animate = useParticleMotion()
const { currentTheme: theme } = useTheme()
const tiles = new Map<HTMLCanvasElement, UploadTile>()
const leaving = new Set<() => void>()
type Paint = { progress: number; motion: boolean; theme: string; failed: boolean }
const vTile: ObjectDirective<HTMLCanvasElement, Paint> = {
  mounted(el, { value }) {
    if (typeof Path2D === 'undefined') return
    const tile = createUploadTile(el)
    if (!tile) return
    tiles.set(el, tile)
    el.classList.add('ready')
    tile.update(value.progress, getComputedStyle(el).color, value.motion)
  },
  updated(el, { value, oldValue }) {
    if (oldValue && value.motion === oldValue.motion && value.progress === oldValue.progress &&
      value.theme === oldValue.theme && value.failed === oldValue.failed) return
    tiles.get(el)?.update(value.progress, getComputedStyle(el).color, value.motion)
  },
}
function failed(file: ComposerAttachment) {
  return !file.uploading && (!file.attachmentId || file.parseStatus === 'FAILED')
}
// 删除立即取消分片请求并从待发列表移除。这里只处理离场的 DOM。
function leave(el: Element, done: () => void) {
  const canvas = el.querySelector('canvas')!
  const tile = tiles.get(canvas)
  const finish = () => {
    tile?.destroy()
    tiles.delete(canvas)
    leaving.delete(finish)
    done()
  }
  if (!animate.value || !tile) return finish()
  leaving.add(finish)
  el.setAttribute('inert', '')
  tile.leave(finish)
}
watch(animate, enabled => { if (!enabled) leaving.forEach(finish => finish()) })
onBeforeUnmount(() => {
  leaving.forEach(finish => finish())
  tiles.forEach(tile => tile.destroy())
  tiles.clear()
})
</script>

<template>
  <TransitionGroup name="chip-pop" tag="div" class="attach-row" :class="{ 'no-motion': !animate }" @leave="leave">
    <span v-for="(file, i) in files" :key="file.localId" class="attach-chip"
      :class="{ 'is-uploading': file.uploading, 'is-failed': failed(file) }">
      <span class="tile-face" aria-hidden="true">
        <canvas v-tile="{ progress: file.uploading && animate ? (file.progress || 0) / 100 : 1,
          motion: animate, theme, failed: failed(file) }" />
        <RIcon name="file-text" :size="20" />
        <img v-if="file.image" :src="file.image" alt="" class="attach-thumb" />
      </span>
      <span class="attach-name" :title="file.name">{{ file.name }}</span>
      <em v-if="file.uploading" class="attach-progress">{{ file.progress || 0 }}%</em>
      <em v-else-if="file.note" class="attach-note" :title="file.note">{{ file.note }}</em>
      <button type="button" class="attach-x" title="移除" :aria-label="'移除附件 ' + file.name" @click="$emit('remove', i)">
        <RIcon name="x" :size="14" />
      </button>
      <span v-if="file.uploading" class="attach-bar" :style="{ width: (file.progress || 0) + '%' }" aria-hidden="true" />
    </span>
  </TransitionGroup>
</template>

<style scoped>
.attach-row { display:flex; flex-wrap:wrap; gap:8px; padding:12px 16px 0 }
.attach-row:empty { display:none }
.attach-chip {
  display:inline-flex; position:relative; overflow:hidden; min-width:0; max-width:min(300px,100%);
  align-items:center; gap:6px; padding:3px 5px; border:1px solid var(--border);
  border-radius:10px; background:var(--bg-subtle); color:var(--text); font-size:12px;
}
.is-uploading { border-color:var(--accent-border) }
.attach-bar { position:absolute; inset:auto auto 0 0; height:2px; background:var(--accent); transition:width .18s ease-out }
.tile-face { display:grid; width:32px; height:32px; flex:none; place-items:center; color:var(--accent) }
.tile-face > * { grid-area:1/1 }
.tile-face canvas { width:32px; height:32px; color:inherit }
.tile-face .ready + svg { display:none }
.tile-face:has(img) canvas { visibility:hidden }
.attach-thumb { width:26px; height:26px; object-fit:cover; border-radius:6px }
.attach-name { min-width:0; overflow:hidden; text-overflow:ellipsis; white-space:nowrap }
.attach-progress,.attach-note { font-style:normal; font-size:12px; color:var(--text-muted); max-width:55%; overflow-wrap:anywhere }
.attach-progress { color:var(--accent); font-variant-numeric:tabular-nums; flex:none }
.is-failed { border-color:var(--danger-border) }
.is-failed :is(.attach-note,.tile-face) { color:var(--danger) }
.attach-x { display:grid; place-items:center; flex:none; width:28px; height:28px; padding:0; border:0; border-radius:7px; background:none; color:var(--text-muted); cursor:pointer }
.attach-x:hover { color:var(--danger); background:var(--danger-soft) }
.chip-pop-enter-active { transition:opacity .18s,transform .18s }
.chip-pop-enter-from { opacity:0; transform:translateY(3px) }
.chip-pop-leave-active { pointer-events:none; transition:opacity .26s ease-in }
.chip-pop-leave-active .attach-thumb { display:none }
.chip-pop-leave-active .tile-face canvas { visibility:visible }
.chip-pop-leave-to { opacity:0 }
.attach-row.no-motion :is(.chip-pop-enter-active, .chip-pop-leave-active, .attach-bar) { transition:none }
</style>

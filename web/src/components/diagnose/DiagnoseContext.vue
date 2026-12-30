<script setup lang="ts">
import { computed, ref } from 'vue'
import { panelStyleOf, useAnchoredDialog } from '@/composables/useAnchoredDialog'
import { toolOutcome, toolOutcomeLabels as labels, type ToolMsg } from '@/composables/diagnoseTypes'

defineProps<{ steps: ToolMsg[] }>()
const emit = defineEmits<{ locate: [messageId: string] }>()
const anchor = ref<HTMLElement | null>(null)
const panel = ref<HTMLElement | null>(null)
const { open, toggle, position } = useAnchoredDialog(anchor, panel)
const style = computed(() => panelStyleOf(position))

function locate(messageId: string) {
  open.value = false
  emit('locate', messageId)
}
</script>

<template>
  <div ref="anchor">
    <button type="button" class="record-trigger" :aria-expanded="open" aria-haspopup="menu" aria-label="执行记录" @click="toggle">
      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true"><path d="M5 6h2m3 0h9M5 12h2m3 0h9M5 18h2m3 0h9"/></svg>
      执行记录<span class="count">{{ steps.length }}</span>
    </button>
    <Teleport to="body">
      <div v-if="open" ref="panel" class="records" role="menu" aria-label="定位执行步骤" :style="style">
        <button v-for="(step, i) in steps" :key="step.id" type="button" role="menuitem" @click="locate(step.id)">
          <span class="index">{{ i + 1 }}</span>
          <span class="purpose">{{ step.purpose || step.command || step.name }}</span>
          <span class="outcome" :class="toolOutcome(step)">{{ labels[toolOutcome(step)] }}</span>
        </button>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.record-trigger, .records button { display: flex; align-items: center; gap: 6px; border: 0; background: transparent; color: var(--text-muted); font: inherit; font-size: var(--fs-sm); cursor: pointer; }
.record-trigger { min-height: 34px; padding: 0 8px; white-space: nowrap; border-radius: 8px; }
.record-trigger:hover, .record-trigger[aria-expanded="true"], .records button:hover { background: var(--bg-hover); color: var(--text); }
.count, .index { font-variant-numeric: tabular-nums; color: var(--text-muted); font-size: var(--fs-xs); }
.records { position: fixed; z-index: 1200; width: min(380px, 94vw); padding: 6px; box-sizing: border-box; border: 1px solid var(--border); border-radius: 12px; background: var(--bg-card); box-shadow: var(--shadow-lift); }
.records button { width: 100%; padding: 9px 8px; border-radius: 7px; gap: 10px; text-align: left; }
.index { flex: none; width: 20px; text-align: center; }
.purpose { flex: 1; min-width: 0; color: var(--text); overflow-wrap: anywhere; }
.outcome { flex: none; font-size: var(--fs-xs); }
.outcome.failed { color: var(--danger); }
.outcome.running { color: var(--accent); }
.record-trigger:focus-visible, .records button:focus-visible { outline: 2px solid var(--accent); outline-offset: -2px; }
</style>

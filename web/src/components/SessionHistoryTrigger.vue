<script setup lang="ts">
import { inject, ref } from 'vue'
import { sessionHistoryKey } from '@/composables/sessionHistory'
const history = inject(sessionHistoryKey, null)
const anchor = ref<HTMLElement | null>(null)
</script>
<template>
  <span v-if="history?.enabled.value" ref="anchor" class="history-anchor">
    <button type="button" class="topbar-action history-trigger" aria-label="历史会话" title="历史会话" aria-haspopup="dialog" :aria-expanded="history.open.value" aria-controls="session-history-panel" @click="anchor && history.toggle(anchor)">
      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 11a9 9 0 1 1 2 7M3 5v6h6M12 7v5l3 2"/></svg>
      <span>历史会话</span><span v-if="history.count.value" class="history-count">{{ history.count.value }}</span>
      <svg class="history-chevron" width="12" height="12" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m4 6 4 4 4-4"/></svg>
    </button>
  </span>
</template>
<style scoped>
.history-anchor { display:inline-flex; flex:none; }
.history-count { display:inline-flex; align-items:center; justify-content:center; min-width:20px; height:20px; padding:0 4px; box-sizing:border-box; border-radius:4px; background:var(--bg-hover); color:var(--text-muted); font-size:12px; font-variant-numeric:tabular-nums; }
.history-chevron { flex:none; color:var(--text-faint); }
.history-trigger[aria-expanded="true"] .history-chevron { transform:rotate(180deg); }
</style>

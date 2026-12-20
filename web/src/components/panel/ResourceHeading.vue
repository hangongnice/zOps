<script setup lang="ts">
import '@/styles/pages/panel.css'
import PageMark from '@/ridge/PageMark.vue'
defineProps<{ title: string }>()
</script>
<template>
  <header class="resource-heading" :class="{ 'has-tabs': !!$slots.tabs || !!$slots.body }">
    <div class="resource-head-row">
      <div class="resource-identity"><PageMark/><div class="resource-name">
        <div class="resource-title-line">
          <h1>{{ title }}</h1>
          <slot name="badge" />
        </div>
        <div v-if="$slots.meta" class="resource-meta"><slot name="meta" /></div>
      </div>
      </div>
      <div v-if="$slots.actions" class="resource-actions"><slot name="actions" /></div>
    </div>
    <div v-if="$slots.body" class="resource-body"><slot name="body" /></div>
    <div v-if="$slots.tabs" class="resource-tabs"><slot name="tabs" /></div>
  </header>
</template>
<style scoped>
.resource-heading{display:grid;gap:14px;min-width:0;width:100%;box-sizing:border-box;grid-template-columns:minmax(0,1fr)}
.resource-head-row,.resource-identity,.resource-title-line,.resource-actions,.resource-meta{display:flex;align-items:center;min-width:0;gap:10px}
.resource-head-row,.resource-title-line,.resource-actions,.resource-meta{flex-wrap:wrap}
.resource-head-row{justify-content:space-between;gap:16px}
.resource-identity{gap:14px;flex:1 1 265px}
.resource-name,.resource-tabs,.resource-body{min-width:0}
.resource-title-line h1{font-size:24px;font-weight:650;color:var(--text);margin:0;letter-spacing:-.5px;line-height:1.35}
.resource-meta{margin-top:4px;color:var(--text-muted);font-size:13px;line-height:1.55;overflow-wrap:anywhere}
.resource-actions{justify-content:flex-end;gap:8px;max-width:100%;margin-left:auto}
.resource-actions :deep(.el-select){max-width:100%}
@media(max-width:767px){.resource-actions{width:100%;justify-content:flex-start}.resource-head-row{gap:12px}}
.resource-title-line :slotted(.resource-version) {
  max-width: 100%;
  padding: 2px 8px;
  border-radius: 7px;
  background: var(--accent-soft);
  color: var(--accent);
  font-size: 12px;
  line-height: 1.6;
  font-weight: 550;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
</style>

<script setup lang="ts">
import { useDelayedLoading } from '@/composables/useDelayedLoading'
const props = defineProps<{ pending: boolean; inline?: boolean }>()
const visible = useDelayedLoading(() => props.pending)
</script>

<template>
  <div v-if="visible" class="refresh-progress" :class="{ inline }" role="status">正在刷新…</div>
</template>

<style scoped>
.refresh-progress {
  position: absolute;
  z-index: 2;
  top: 0;
  left: 50%;
  transform: translateX(-50%);
  pointer-events: none;
  font-size: 12px;
  color: var(--accent);
  background: var(--bg-card);
  padding: 2px 10px;
  border-radius: 0 0 8px 8px;
  border-top: 2px solid currentColor;
  box-shadow: var(--rz-shadow);
}
.refresh-progress.inline {
  position:static;
  transform:none;
  padding:0;
  background:none;
  border:0;
  box-shadow:none;
}
</style>

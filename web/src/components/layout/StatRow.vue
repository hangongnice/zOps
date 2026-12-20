<script setup lang="ts">
/** 指标卡片行：把若干 {@link StatCard} 排成等宽网格，窄屏自动降列。 */
withDefaults(defineProps<{ columns?: number }>(), { columns: 4 })
</script>

<template>
  <div class="stat-row" :style="{ '--stat-cols': columns }">
    <slot />
  </div>
</template>

<style scoped>
.stat-row {
  display: grid;
  grid-template-columns: repeat(var(--stat-cols), minmax(0, 1fr));
  gap: 12px;
}

@media (max-width: 1100px) {
  .stat-row {
    grid-template-columns: repeat(min(var(--stat-cols), 3), minmax(0, 1fr));
  }
}
</style>

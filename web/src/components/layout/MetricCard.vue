<script setup lang="ts">
/**
 * 指标卡片：一行数值 + 一句解释。
 *
 * <p>概览信息先给一眼能看懂的四个数，细节留给下面的表格。
 * {@code tone} 只影响数值颜色，不加背景色，避免满屏彩色块。
 */
withDefaults(defineProps<{
  label: string
  value: string | number
  hint?: string
  tone?: 'default' | 'danger' | 'success' | 'warning'
  small?: boolean
}>(), {
  tone: 'default',
  small: false,
})
</script>

<template>
  <div class="stat-card">
    <div class="stat-label">{{ label }}</div>
    <div :class="['stat-value', `tone-${tone}`, { 'stat-value--sm': small }]">{{ value }}</div>
    <div v-if="hint" class="stat-hint">{{ hint }}</div>
  </div>
</template>

<style scoped>
.stat-card {
  padding: 14px 16px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  min-width: 0;
}

.stat-label {
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.stat-value {
  margin-top: 6px;
  font-size: 26px;
  font-weight: 600;
  line-height: 1.1;
  /* 与 StatCard 保持同一套数字字形：对齐靠 tabular-nums，不必换等宽字体，
     否则同为「指标卡」的两个组件在同一页上数字字体不一致。 */
  font-family: var(--font-sans);
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stat-value--sm {
  font-size: 18px;
  padding-top: 6px;
}

.tone-danger {
  color: var(--danger-text, var(--danger));
}

.tone-success {
  color: var(--success-text, var(--success));
}

.tone-warning {
  color: var(--warn-text, var(--warn));
}

.stat-hint {
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>

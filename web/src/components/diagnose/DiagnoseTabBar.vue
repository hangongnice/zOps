<script setup lang="ts">
defineProps<{
  tabs: Array<{ id: number; title: string }>
  activeId: number | null
  running: Record<number, boolean>
  sessionLoading: boolean
}>()

const emit = defineEmits<{
  (e: 'switch', id: number): void
  (e: 'close', id: number): void
}>()
</script>

<template>
  <nav v-if="tabs.length" class="tab-bar" aria-label="打开的会话">
    <div
      v-for="t in tabs"
      :key="t.id"
      class="tab"
      :class="{ on: t.id === activeId }"
      :title="t.title"
    >
      <button type="button" class="tab-select" :aria-current="t.id === activeId ? 'page' : undefined"
        @click="emit('switch', t.id)">
        <span v-if="running[t.id]" class="tab-dot" aria-label="运行中" />
        <span class="tab-title">{{ t.title }}</span>
      </button>
      <button type="button" class="tab-close" :disabled="sessionLoading" :aria-label="`关闭会话标签：${t.title}`" @click="emit('close', t.id)">×</button>
    </div>
  </nav>
</template>

<style scoped>
.tab-bar {
  display: flex;
  flex: none;
  gap: 4px;
  padding: 4px 12px 0;
  overflow-x: auto;
  background: var(--bg-card);
  border-bottom: 1px solid var(--border);
}

.tab {
  display: flex;
  align-items: center;
  max-width: 200px;
  flex: none;
  padding: 0 4px;
  border-bottom: 2px solid transparent;
  color: var(--text-muted);
  font-size: var(--fs-xs);
  white-space: nowrap;
}

.tab.on {
  border-color: var(--accent);
  color: var(--accent);
}

.tab-select {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  padding: 6px;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  cursor: pointer;
}

.tab-dot {
  width: 6px;
  height: 6px;
  flex: none;
  border-radius: 50%;
  background: var(--green-500);
}

.tab-title {
  overflow: hidden;
  text-overflow: ellipsis;
}

.tab-close {
  border: 0;
  background: transparent;
  color: inherit;
  cursor: pointer;
  font-size: 14px;
  line-height: 1;
  padding: 0 2px;
  opacity: 0.6;
}

.tab-close:hover {
  opacity: 1;
}
</style>

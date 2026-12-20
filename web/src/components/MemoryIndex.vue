<script setup lang="ts">
import { computed } from 'vue'
import { memoryStatus, type FaultMemory } from '@/api/memory'
const props = defineProps<{ memories: FaultMemory[]; items: FaultMemory[]; filter: string; source: 'all' | 'auto' | 'manual'; selectedId?: number; hosts: Array<{hostId:number; name:string}> }>()
defineEmits<{ filter: [value:string]; source: [value:'all' | 'auto' | 'manual']; select: [id:number]; reset: [] }>()
const states = computed(() => ['全部','可复用','待复核'].map(label => ({ label, count: label === '全部' ? props.memories.length : props.memories.filter(m => memoryStatus(m) === label).length })))
function scope(m: FaultMemory) { return m.hostId == null ? '通用' : props.hosts.find(h => h.hostId === m.hostId)?.name ?? `主机 #${m.hostId}` }
</script>
<template>
  <aside class="memory-index">
    <header class="index-head">
      <div v-if="memories.length" class="status-filter" role="group" aria-label="按状态筛选经验">
        <button v-for="state in states" :key="state.label" type="button" :aria-pressed="filter === state.label" :disabled="!state.count && filter !== state.label" @click="$emit('filter',filter === state.label ? '全部' : state.label)">{{ state.label }} <b>{{ state.count }}</b></button>
      </div>
      <select :value="source" aria-label="经验来源" @change="$emit('source',($event.target as HTMLSelectElement).value as 'all' | 'auto' | 'manual')"><option value="all">全部来源</option><option value="auto">会话复盘</option><option value="manual">人工录入</option></select>
    </header>
    <ul v-if="items.length" class="experience-list" aria-label="运维经验">
      <li v-for="m in items" :key="m.id">
        <button type="button" :class="{ready:m.verified && m.enabled, pending:!m.verified}" :aria-pressed="selectedId === m.id" @click="$emit('select',m.id)">
          <span class="entry-top"><span class="status">{{ memoryStatus(m) }}</span><span>v{{ m.revision || 1 }}</span></span>
          <strong :title="m.symptom">{{ m.symptom }}</strong>
          <span class="entry-meta"><span>{{ scope(m) }}</span><span>引用 {{ m.hitCount || 0 }}</span><span>{{ m.sourceSessionId == null ? '人工录入' : '会话复盘' }}</span></span>
        </button>
      </li>
    </ul>
    <div v-else class="filter-empty"><p>当前筛选下没有经验</p><button type="button" @click="$emit('reset')">查看全部</button></div>
  </aside>
</template>
<style scoped>
.memory-index {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--bg-subtle);
  border-inline-end: 1px solid var(--border);
}

.index-head {
  box-sizing: border-box;
  flex: none;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  border-bottom: 1px solid var(--border);
  background: var(--bg-subtle);
}

.status-filter {
  display: flex;
  flex-wrap: nowrap;
  overflow-x: auto;
  scrollbar-width: none;
  gap: 2px;
  padding: 2px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-inset);
}

.status-filter::-webkit-scrollbar {
  display: none;
}

.status-filter button {
  flex: 1 0 auto;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  height: 28px;
  padding: 0 8px;
  border: 0;
  border-radius: calc(var(--r-sm) - 2px);
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-2xs);
  font-weight: var(--fw-medium);
  cursor: pointer;
  white-space: nowrap;
  transition: background-color var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

.status-filter button:hover:not(:disabled):not([aria-pressed='true']) {
  color: var(--text);
}

b {
  font-weight: var(--fw-strong);
  font-variant-numeric: tabular-nums;
}

.status-filter button[aria-pressed='true'] {
  color: var(--accent);
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
}

button:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

select {
  width: 100%;
  height: 30px;
  padding: 0 28px 0 10px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  color: var(--text-muted);
  background: var(--bg-card);
  font: inherit;
  font-size: var(--fs-2xs);
}

.experience-list {
  padding: 8px;
  margin: 0;
  list-style: none;
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  scrollbar-gutter: stable;
  overscroll-behavior: contain;
}

li + li {
  margin-top: 6px;
}

.experience-list button {
  position: relative;
  display: grid;
  gap: 6px;
  width: 100%;
  padding: 10px 12px 10px 14px;
  border: 1px solid transparent;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text);
  text-align: left;
  font: inherit;
  cursor: pointer;
  transition: background-color var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out), box-shadow var(--dur-fast) var(--ease-out);
}

.experience-list button::before {
  content: '';
  position: absolute;
  inset-inline-start: 0;
  top: 10px;
  bottom: 10px;
  width: 3px;
  border-radius: 0 var(--r-pill) var(--r-pill) 0;
  background: transparent;
  transition: background-color var(--dur-fast) var(--ease-out);
}

.experience-list button:hover {
  background: var(--bg-card);
  border-color: var(--border);
}

.experience-list button[aria-pressed='true'] {
  background: var(--bg-card);
  border-color: var(--card-border);
  box-shadow: var(--shadow-card);
}

.experience-list button[aria-pressed='true']::before {
  background: var(--accent);
}

.entry-top,
.entry-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 10px;
  color: var(--text-faint);
  font-size: var(--fs-2xs);
}

.entry-top > span:last-child {
  margin-inline-start: auto;
  font-variant-numeric: tabular-nums;
}

.status {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-weight: var(--fw-medium);
  color: var(--text-muted);
}

.status::before {
  content: '';
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--border-strong);
  flex: none;
}

.ready .status {
  color: var(--success-text, var(--success));
}

.ready .status::before {
  background: var(--success);
}

.pending .status {
  color: var(--warn-text, var(--warn));
}

.pending .status::before {
  background: var(--warn);
}

strong {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  overflow: hidden;
  overflow-wrap: anywhere;
  font-size: var(--fs-sm);
  font-weight: var(--fw-strong);
  line-height: 1.5;
  color: var(--text);
}

.entry-meta {
  overflow-wrap: anywhere;
}

.filter-empty {
  padding: 36px 16px;
  text-align: center;
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.filter-empty button {
  margin-top: 8px;
  padding: 6px 12px;
  border: 1px solid var(--accent-border);
  border-radius: var(--r-sm);
  background: var(--accent-soft);
  color: var(--accent);
  font: inherit;
  cursor: pointer;
}

button:focus-visible,
select:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -2px;
}

@container memory-page (max-width: 980px) {
  .memory-index {
    border-inline-end: 0;
    border-bottom: 1px solid var(--border);
  }
  .experience-list {
    max-height: 280px;
  }
}


</style>

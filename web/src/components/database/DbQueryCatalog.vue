<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import PanelState from '@/components/panel/PanelState.vue'

const props = defineProps<{
  databases: string[]
  currentDb: string
  tables: string[]
  tablesLoading: boolean
  tablesError: string
  querying: boolean
}>()
const emit = defineEmits<{ select: [database: string]; preview: [table: string] }>()
const tableSearch = ref('')
const visibleTables = computed(() => {
  const term = tableSearch.value.trim().toLowerCase()
  return props.tables.filter(table => table.toLowerCase().includes(term))
})
watch(() => props.currentDb, () => { tableSearch.value = '' })
</script>

<template>
  <aside class="query-catalog">
    <label v-if="databases.length" class="catalog-database">
      <span>数据库</span>
      <select :value="currentDb" aria-label="选择数据库" @change="emit('select', ($event.target as HTMLSelectElement).value)">
        <option v-for="d in databases" :key="d" :value="d">{{ d }}</option>
      </select>
    </label>
    <p v-else class="muted">该实例暂无数据库</p>

    <p v-if="tablesLoading" class="muted">正在读取表…</p>
    <PanelState v-else-if="tablesError" kind="error" title="读取表列表失败" :message="tablesError" @retry="emit('select', currentDb)" />
    <div v-else class="query-tables" aria-label="表列表">
      <div class="catalog-head"><span>数据表</span><small>{{ visibleTables.length }} 张</small></div>
      <input v-model="tableSearch" type="search" aria-label="搜索数据表" placeholder="筛选表名…" />
      <div class="table-chip-list">
        <button
          v-for="t in visibleTables"
          :key="t"
          type="button"
          class="table-chip"
          :disabled="querying"
          @click="emit('preview', t)"
        >
          <span>{{ t }}</span>
          <span class="chip-arrow" aria-hidden="true">↗</span>
        </button>
      </div>
      <span v-if="currentDb && !visibleTables.length" class="muted">{{ tableSearch ? '无匹配的表' : '该数据库暂无数据表' }}</span>
    </div>
  </aside>
</template>

<style scoped>
.query-catalog { padding: 12px; border: 1px solid var(--card-border); border-radius: 6px; background: var(--bg-subtle); display: flex; flex-direction: column; gap: 10px; }
.catalog-database { display: grid; gap: 5px; color: var(--text-muted); font-size: 12.5px; font-weight: 500; }
.catalog-database select { width: 100%; height: 32px; padding: 0 8px; font: inherit; color: var(--text); background: var(--bg-card); border: 1px solid var(--border-strong); border-radius: 4px; }
.catalog-head { display: flex; justify-content: space-between; font-size: 12px; color: var(--text-muted); font-weight: 500; }
.query-tables { display: flex; flex-direction: column; gap: 6px; }
.query-tables input { width: 100%; box-sizing: border-box; height: 30px; padding: 0 8px; background: var(--bg-card); color: var(--text); border: 1px solid var(--border-strong); border-radius: 4px; font: inherit; font-size: 12.5px; }
.table-chip-list { display: grid; gap: 3px; max-height: 330px; overflow: auto; }
.query-tables .table-chip { display: flex; align-items: center; justify-content: space-between; text-align: start; border: 1px solid transparent; border-radius: 5px; background: transparent; color: var(--text); font-family: var(--font-mono); font-size: 12.5px; padding: 6px 8px; cursor: pointer; }
.query-tables .table-chip:hover { background: var(--bg-card); border-color: var(--accent-border); color: var(--accent); }
.chip-arrow { color: var(--text-faint); font-size: 11px; }
.muted { margin: 0; color: var(--text-muted); font-size: 12.5px; line-height: 1.6; }
</style>

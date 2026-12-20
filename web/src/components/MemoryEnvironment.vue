<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { getMemoryEnvironment, type UserMemoryItem } from '@/api/memory'
import { toErrorText } from '@/api/http'
import LoadNotice from './LoadNotice.vue'
type EnvironmentHost = { hostId: number; name: string; os: string | null }
const props = defineProps<{ teamId?: EntityId | null; selected: number | null; items: UserMemoryItem[]; personal: boolean }>()
const emit = defineEmits<{ select: [id: number | null]; loaded: [hosts: EnvironmentHost[]] }>()
const hosts = ref<EnvironmentHost[]>([])
const search = ref('')
const filtered = computed(() => hosts.value.filter(h => (h.name + ' ' + (h.os ?? '')).toLowerCase().includes(search.value.trim().toLowerCase())))
const error = ref('')
const loading = ref(false)
function count(id: number | null) { return props.items.filter(m => (m.hostId ?? null) === id).length }
let sequence = 0
async function load() {
  const request = ++sequence
  loading.value = true
  try {
    const response = await getMemoryEnvironment(props.teamId)
    if (request !== sequence) return
    if (response.code !== 0) throw new Error(response.message || '主机环境读取失败')
    hosts.value = response.data || []; error.value = ''
    emit('loaded', hosts.value)
    if (props.selected != null && !hosts.value.some(h => h.hostId === props.selected)) emit('select', null)
  } catch (e) { if (request === sequence) error.value = toErrorText(e, '主机环境读取失败') }
  finally { if (request === sequence) loading.value = false }
}
watch(() => props.teamId, () => { hosts.value = []; void load() }, { immediate: true })
onBeforeUnmount(() => { sequence++ })
</script>
<template>
  <section class="environment">
    <h2>适用范围 <small>{{ hosts.length }} 台主机</small></h2>
    <input v-if="hosts.length" v-model="search" type="search" placeholder="搜索主机或系统" aria-label="搜索主机或系统" />
    <button class="scope-item" :aria-pressed="selected == null" @click="emit('select', null)"><b>{{ personal ? '通用偏好' : '通用规范' }}</b><small class="rule-count">{{ count(null) }}</small><span>所有主机自动生效</span></button>
    <LoadNotice :error="error" :loading="loading" @retry="load" />
    <p v-if="loading" role="status">正在读取主机环境…</p>
    <p v-else-if="!error && !hosts.length">暂无可见主机</p>
    <ul v-if="hosts.length">
      <li v-for="host in filtered" :key="host.hostId">
        <button class="scope-item" :aria-pressed="selected === host.hostId" @click="emit('select', host.hostId)">
          <b>{{ host.name }}</b><small class="rule-count">{{ count(host.hostId) }}</small><span>{{ host.os || '系统尚未探测' }}</span>
        </button>
      </li>
    </ul>
    <p v-if="search && !filtered.length">无匹配的主机</p>
  </section>
</template>
<style scoped>
.environment {
  display: flex;
  flex-direction: column;
  flex: 1;
  height: 100%;
  min-height: 0;
  padding: 12px 12px;
  color: var(--text);
  font-size: var(--fs-sm);
}

h2 {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin: 0 4px 12px;
  font-size: var(--fs-sm);
  font-weight: var(--fw-strong);
  color: var(--text);
}

h2 small {
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  font-weight: var(--fw-body);
  font-variant-numeric: tabular-nums;
}

input {
  width: 100%;
  box-sizing: border-box;
  height: 32px;
  padding: 0 10px;
  margin-bottom: 10px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--bg-card);
  color: var(--text);
  font: inherit;
  font-size: var(--fs-xs);
}

ul {
  list-style: none;
  margin: 8px 0 0;
  padding: 8px 0 0;
  border-top: 1px solid var(--border);
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  scrollbar-gutter: stable;
  overscroll-behavior: contain;
}

li + li {
  margin-top: 4px;
}

.scope-item {
  position: relative;
  width: 100%;
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  gap: 3px 8px;
  padding: 9px 10px 9px 12px;
  border: 1px solid transparent;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text);
  text-align: left;
  font: inherit;
  cursor: pointer;
  overflow-wrap: anywhere;
  transition: background-color var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out), box-shadow var(--dur-fast) var(--ease-out);
}

.scope-item::before {
  content: '';
  position: absolute;
  inset-inline-start: 0;
  top: 8px;
  bottom: 8px;
  width: 3px;
  border-radius: 0 var(--r-pill) var(--r-pill) 0;
  background: transparent;
}

.scope-item b {
  font-size: var(--fs-sm);
  font-weight: var(--fw-medium);
}

.scope-item span {
  grid-column: 1 / -1;
  font-size: var(--fs-2xs);
  color: var(--text-faint);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.scope-item:hover {
  background: var(--bg-card);
  border-color: var(--border);
}

.scope-item[aria-pressed='true'] {
  background: var(--bg-card);
  border-color: var(--card-border);
  box-shadow: var(--shadow-card);
}

.scope-item[aria-pressed='true']::before {
  background: var(--accent);
}

.scope-item[aria-pressed='true'] b {
  color: var(--accent);
  font-weight: var(--fw-strong);
}

.rule-count {
  padding: 1px 7px;
  border-radius: var(--r-pill);
  background: var(--bg-inset);
  color: var(--text-muted);
  font-size: var(--fs-2xs);
  font-variant-numeric: tabular-nums;
}

.scope-item[aria-pressed='true'] .rule-count {
  background: var(--accent-soft);
  color: var(--accent);
}

p {
  color: var(--text-muted);
  font-size: var(--fs-xs);
  line-height: 1.6;
  margin: 10px 4px;
}

button:focus-visible,
input:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -2px;
}


</style>

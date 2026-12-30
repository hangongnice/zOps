<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { hosts } from '../lib/state'
import type { EntityId } from '../lib/entityId'
import I from './I.vue'

const props = defineProps<{ modelValue: EntityId[]; label: string }>()
const emit = defineEmits<{ 'update:modelValue': [ids: string[]] }>()
const query = ref(''), limit = ref(40), onlySelected = ref(false)
const selected = computed(() => new Set(props.modelValue.map(String)))
const rows = computed(() => {
  const q = query.value.trim().toLowerCase()
  return hosts.value.filter(h => (!onlySelected.value || selected.value.has(String(h.id))) &&
    (!q || [h.name, h.host, h.env].some(v => v?.toLowerCase().includes(q))))
})
watch([query, onlySelected], () => { limit.value = 40 })
function toggle(id: EntityId) {
  const next = new Set(selected.value)
  const key = String(id)
  if (!next.delete(key)) next.add(key)
  emit('update:modelValue', [...next])
}
</script>

<template>
  <div class="member-filter">
    <div class="search">
      <I name="search" :n="16" />
      <input type="search" v-model="query" :aria-label="label" placeholder="主机名、地址或环境" />
    </div>
    <button type="button" class="link" :aria-pressed="onlySelected" @click="onlySelected = !onlySelected">
      {{ onlySelected ? '显示全部' : '仅看已选' }}
    </button>
  </div>
  <div class="selection">
    <label class="check" :class="{ chosen: selected.has(String(h.id)) }" v-for="h in rows.slice(0, limit)" :key="h.id">
      <input type="checkbox" :checked="selected.has(String(h.id))" @change="toggle(h.id)" />
      <span class="grow"><b>{{ h.name }}</b><small class="block">{{ [h.env || '未标环境', h.host, '#' + h.id].filter(Boolean).join(' · ') }}</small></span>
    </label>
    <p v-if="!rows.length" class="empty">没有匹配的主机</p>
    <button v-if="rows.length > limit" type="button" class="link full" @click="limit += 40">
      加载更多成员（{{ limit }} / {{ rows.length }}）
    </button>
  </div>
</template>

<style scoped>
.member-filter { display: flex; gap: 10px; align-items: center; margin: 10px 0 4px; }
.member-filter .search { min-width: 0; flex: 1; }
.member-filter .link { flex: none; }
.check { padding: 9px 8px; border-radius: 9px; }
.check.chosen { color:var(--accent); background:var(--soft); }
.selection { padding-block:4px; }
.check + .check { border-top: 1px solid var(--line); }
.check small { font-weight: 400; }
</style>

<script setup lang="ts">
import '@/styles/pages/panel.css'
import { computed } from 'vue'

export interface HostOption {
  id: number
  name: string
  host?: string | null
  status?: string | null
}

const props = withDefaults(
  defineProps<{
    modelValue?: number | string | null
    hosts: HostOption[]
    disabled?: boolean
    loading?: boolean
    placeholder?: string
    ariaLabel?: string
    showHostIp?: boolean
    allOption?: boolean | string
    allValue?: string
  }>(),
  {
    modelValue: null,
    disabled: false,
    loading: false,
    placeholder: '选择主机',
    ariaLabel: '选择目标主机',
    showHostIp: false,
    allOption: false,
    allValue: '',
  },
)

const emit = defineEmits<{
  'update:modelValue': [value: number]
  change: [value: number]
  'select-all': []
}>()

const allOptionLabel = computed(() => {
  if (!props.allOption) return ''
  return typeof props.allOption === 'string' ? props.allOption : '全部主机'
})

const isAllSelected = computed(() => {
  if (!allOptionLabel.value) return false
  if (props.modelValue === props.allValue) return true
  return props.allValue === '' && (props.modelValue == null || props.modelValue === '')
})

const selectValue = computed(() => {
  if (isAllSelected.value) return props.allValue
  return props.modelValue ?? ''
})

const selectedHost = computed(() => {
  if (isAllSelected.value || props.modelValue == null || props.modelValue === '') return null
  const num = Number(props.modelValue)
  return Number.isFinite(num) ? props.hosts.find((h) => h.id === num) ?? null : null
})

const statusTone = computed<'online' | 'offline' | 'all' | 'idle'>(() => {
  if (isAllSelected.value) return 'all'
  if (!selectedHost.value) return 'idle'
  const raw = (selectedHost.value.status ?? '').toLowerCase()
  if (raw === 'offline' || raw === 'down' || raw === 'error') return 'offline'
  return raw === 'online' || raw === 'up' ? 'online' : 'idle'
})

function onChange(event: Event) {
  const raw = (event.target as HTMLSelectElement).value
  if (allOptionLabel.value && raw === props.allValue) {
    emit('select-all')
    return
  }
  if (!raw) return
  const id = Number(raw)
  if (!Number.isFinite(id)) return
  emit('update:modelValue', id)
  emit('change', id)
}
</script>

<template>
  <span class="host-select" :class="{ 'is-disabled': disabled || loading }">
    <span class="host-select-dot" :class="`is-${statusTone}`" aria-hidden="true" />
    <select
      class="host-select-control"
      :aria-label="ariaLabel"
      :value="selectValue"
      :title="selectedHost ? [selectedHost.name,selectedHost.host,statusTone==='online'?'在线':statusTone==='offline'?'离线':'状态未知'].filter(Boolean).join(' · ') : undefined"
      :disabled="disabled || loading || (!hosts.length && !allOptionLabel)"
      @change="onChange"
    >
      <option v-if="allOptionLabel" :value="allValue">{{ allOptionLabel }}</option>
      <option v-if="!allOptionLabel || allValue !== ''" value="" disabled>
        {{ loading ? '加载主机中…' : placeholder }}
      </option>
      <option v-for="h in hosts" :key="h.id" :value="h.id">
        {{ showHostIp && h.host ? `${h.name} · ${h.host}` : h.name }}
      </option>
    </select>
  </span>
</template>

<style scoped>
.host-select {
  position: relative;
  display: inline-flex;
  align-items: center;
  min-width: 170px;
  max-width: 100%;
  height: 32px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--bg-input);
  color: var(--text);
  transition: border-color var(--dur-fast) var(--ease-out), box-shadow var(--dur-fast) var(--ease-out);
}
.host-select:hover:not(.is-disabled) {
  border-color: var(--accent-border);
}
.host-select:focus-within {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px var(--accent-soft);
}
.host-select.is-disabled {
  opacity: 0.6;
}
.host-select-dot {
  position: absolute;
  left: 10px;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  pointer-events: none;
  z-index: 1;
}
.host-select-dot.is-online {
  background: var(--success);
}
.host-select-dot.is-offline {
  background: var(--danger);
}
.host-select-dot.is-all {
  background: var(--accent);
}
.host-select-dot.is-idle {
  background: var(--border-strong);
}
.host-select-control {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  height: 100%;
  padding: 0 30px 0 24px;
  border: 0;
  border-radius: inherit;
  background-color: transparent;
  color: inherit;
  font: inherit;
  font-size: var(--fs-sm);
  line-height: 1.2;
  cursor: pointer;
}
.host-select-control:focus,
.host-select-control:focus-visible {
  outline: none;
  box-shadow: none;
}
.host-select-control:disabled {
  cursor: not-allowed;
}
@media (max-width: 600px) {
  .host-select {
    width: 100%;
    min-height: 40px;
    height: 40px;
  }
}
</style>

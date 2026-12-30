<script setup lang="ts">
import { computed, ref } from 'vue'
import { panelStyleOf, useAnchoredDialog } from '@/composables/useAnchoredDialog'
import type { Host } from '@/api/host'
import type { HostGroup } from '@/api/hostGroup'

const props = defineProps<{
  hosts: Host[]

  hostId: number | null

  allHosts: boolean

  groups?: HostGroup[]

  groupId?: number | null
}>()

const emit = defineEmits<{
  (e: 'pick', id: number | null): void
  (e: 'pick-group', id: number): void
  (e: 'add-host'): void
}>()

const rootRef = ref<HTMLElement | null>(null)
const panelRef = ref<HTMLElement | null>(null)
const { open, toggle, position } = useAnchoredDialog(rootRef, panelRef)
const panelStyle = computed(() => panelStyleOf(position))

const current = computed(() => {
  const hit = props.hosts.find((h) => h.id === props.hostId)
  return hit || null
})

const currentGroup = computed(() => {
  if (props.groupId == null) return null
  return (props.groups || []).find((g) => g.id === props.groupId) || null
})

const label = computed(() => {
  if (props.groupId != null) {
    return currentGroup.value ? currentGroup.value.name : '已选资源对象'
  }
  if (props.allHosts) return '全部主机'
  const host = current.value
  if (host && host.name) return host.name
  return '未选主机'
})

const title = computed(() => {
  if (props.groupId != null) {
    const g = currentGroup.value
    return g
      ? `资源对象「${g.name}」：只能在这 ${g.hosts.length} 台主机内诊断`
      : '已选资源对象：只能在该对象的主机范围内诊断'
  }
  if (props.allHosts) {
    return '任务范围为全部主机。执行操作遵循当前任务类型、审批模式及安全规则；部署授权不代表每条命令都会再次询问。'
  }
  return current.value ? `${current.value.host}:${current.value.port}` : '选择目标主机'
})

function pick(id: number | null) {
  open.value = false
  emit('pick', id)
}

function pickGroup(id: number) {
  open.value = false
  emit('pick-group', id)
}

function addHost() {
  open.value = false
  emit('add-host')
}

function openPicker() {
  if (!open.value) toggle()
}

defineExpose({ openPicker })
</script>

<template>
  <span ref="rootRef" class="picker">
    <button
      type="button"
      class="host-tag"
      :class="{ all: allHosts }"
      :title="current && !allHosts && groupId == null ? label + ' · ' + title : title"
      aria-haspopup="menu"
      :aria-label="`选择任务目标，当前为${label}`"
      :aria-expanded="open"
      @click="toggle()"
    >
      <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor"
        stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <rect x="3" y="4" width="18" height="7" rx="2" />
        <rect x="3" y="13" width="18" height="7" rx="2" /><path d="M7 7.5h.01M7 16.5h.01" />
      </svg>
      <span class="host-name">{{ label }}</span><span class="caret" aria-hidden="true">▾</span>
    </button>

    <Teleport to="body">
      <div v-if="open" ref="panelRef" class="tm pop-in" role="menu" aria-label="选择任务目标" :style="panelStyle">
        <div v-if="current || allHosts || groupId != null" class="tm-current" role="presentation">
          <span>当前目标</span>
          <strong>{{ label }}</strong>
          <span v-if="current && !allHosts && groupId == null" class="mono">{{ title }}</span>
        </div>
        <button
          type="button"
          role="menuitem"
          class="tm-item"
          :class="{ on: allHosts }"
          @click="pick(null)"
        >
          <span class="tm-name">全部主机</span>
          <span class="tm-hint">改系统需授权</span>
        </button>

        <div class="tm-sep" />

        <template v-if="groups && groups.length">
          <div class="tm-section">资源对象</div>
          <button
            v-for="g in groups"
            :key="'g' + g.id"
            type="button"
            role="menuitem"
            class="tm-item"
            :class="{ on: groupId === g.id }"
            @click="pickGroup(g.id)"
          >
            <span class="tm-name">{{ g.name }}</span>
            <span class="tm-hint">
              {{ g.type === 'CLUSTER' ? '集群 · ' : '' }}{{ g.hosts.length }} 台
            </span>
          </button>
          <div class="tm-sep" />
        </template>

        <button
          v-for="h in hosts"
          :key="h.id"
          type="button"
          role="menuitem"
          class="tm-item tm-host"
          :class="{ on: !allHosts && groupId == null && hostId === h.id }"
          :aria-current="!allHosts && groupId == null && hostId === h.id ? 'true' : undefined"
          @click="pick(h.id)"
        >
          <span class="tm-name">{{ h.name }}</span>
          <span class="tm-hint mono">{{ h.host }}:{{ h.port }}</span>
        </button>

        <div v-if="!hosts.length" class="tm-empty">
          <p class="tm-empty-text">暂无接入任何主机</p>
          <button type="button" class="tm-add" @click="addHost">去添加主机</button>
        </div>
      </div>
    </Teleport>
  </span>
</template>

<style scoped>
.picker {
  display: inline-flex;
  flex: 0 1 auto;
  min-width: 0;
  max-width: 100%;
}

.host-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 26px;
  padding: 0 8px 0 10px;
  border: 0;
  border-radius: var(--r-pill);
  background: var(--bg-subtle);
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-xs);
  white-space: nowrap;
  max-width: min(200px, 100%);
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

.host-tag:hover {
  background: var(--bg-hover);
  color: var(--text);
}

.host-tag.all {
  background: var(--bg-active);
  color: var(--text);
}

.host-name { overflow: hidden; text-overflow: ellipsis; }
.host-tag svg, .host-tag .caret { flex: none; }

.caret {
  margin-left: 1px;
  font-size: 10px;
  color: var(--text-faint);
  display: inline-block;
  transition: transform var(--dur-fast) var(--ease-out);
}

.host-tag[aria-expanded='true'] .caret {
  transform: rotate(180deg);
}

.tm {
  position: fixed;
  z-index: 1200;
  min-width: 220px;
  width: 340px;
  padding: 4px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-input);
  box-shadow: 0 8px 28px rgba(16, 24, 40, 0.12);
  text-align: left;
}

.tm-current {
  display: grid;
  gap: 3px;
  padding: 10px;
  margin-bottom: 4px;
  border-bottom: 1px solid var(--border);
  font-size: var(--fs-xs);
  color: var(--text-muted);
  overflow-wrap: anywhere;
}
.tm-current strong { color:var(--text); font-size:var(--fs-sm); }
.tm-item {
  display: flex;
  align-items: baseline;
  gap: 8px;
  width: 100%;
  padding: 7px 10px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text);
  font: inherit;
  font-size: var(--fs-sm);
  text-align: left;
  cursor: pointer;
}

.tm-host {
  display: grid;
  grid-template-columns: minmax(0,1fr);
  gap: 2px;
}
.tm-host .tm-name, .tm-host .mono {
  white-space: normal;
  overflow-wrap: anywhere;
}
.tm-item .mono { color:var(--text-muted); }
.tm-item:focus-visible { outline:2px solid var(--accent); outline-offset:-2px; }
.tm-item:hover {
  background: var(--bg-hover);
}

.tm-item.on {
  background: var(--bg-active);
}

.tm-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tm-hint {
  flex: none;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.tm-sep {
  height: 1px;
  margin: 4px 6px;
  background: var(--border);
}

.tm-section {
  padding: 6px 10px 4px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.tm-empty {
  margin: 6px 10px 8px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.tm-empty-text {
  margin: 0 0 6px;
}

.tm-add {
  width: 100%;
  padding: 5px 8px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-input);
  color: var(--text);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
}

.tm-add:hover {
  background: var(--bg-hover);
}
</style>


<script setup lang="ts">
import type { ResourceScope } from '@/composables/useResourceScope'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'
defineProps<{
  scope: ResourceScope
  builtins?: boolean
  count: number | Record<'all' | 'team' | 'private', number>
  targets?: boolean
}>()
defineEmits<{ change: [scope: ResourceScope] }>()
const { activeTeamId } = useActiveTeam()
const { personal } = useEdition()
</script>
<template>
  <div v-if="!personal" class="resource-scope" role="group" :aria-label="targets ? '按目标主机归属筛选' : '按资源归属筛选'">
    <button type="button" :aria-pressed="scope==='all'" @click="$emit('change','all')">
      全部可见<small v-if="typeof count !== 'number'">{{ count.all }}</small>
    </button>
    <button type="button" :aria-pressed="scope==='team'" :disabled="activeTeamId == null" @click="$emit('change','team')">
      {{ targets ? '本组主机' : '当前团队' }}<small v-if="typeof count !== 'number'">{{ count.team }}</small>
    </button>
    <button type="button" :aria-pressed="scope==='private'" @click="$emit('change','private')">
      {{ targets ? '个人主机' : '个人资源' }}<small v-if="typeof count !== 'number'">{{ count.private }}</small>
    </button>
    <button v-if="builtins" type="button" :aria-pressed="scope==='builtin'" @click="$emit('change','builtin')">系统内置</button>
    <span v-if="scope==='team' && !activeTeamId" role="status">请先选择团队</span>
    <span v-else-if="typeof count === 'number'" role="status">共 {{ count }} 项</span>
    <span v-if="targets && scope==='team'">仅列出目标全部属于本组的任务</span>
    <slot/>
  </div>
</template>
<style scoped>
.resource-scope{display:flex;align-items:center;gap:5px;flex-wrap:wrap;min-width:0;color:var(--text-muted);font-size:12px}
.resource-scope button{font:inherit;font-size:13px;cursor:pointer;color:var(--text-muted);border:1px solid transparent;border-radius:9px;background:transparent;min-height:34px;padding:5px 13px}
.resource-scope button:disabled{opacity:.55;cursor:default}
.resource-scope button[aria-pressed=true],.resource-scope button:enabled:hover{background:var(--accent-soft);color:var(--accent);border-color:var(--accent-border)}
.resource-scope span{margin-inline:8px}
.resource-scope small{margin-inline-start:6px;font-size:inherit;font-variant-numeric:tabular-nums}
</style>

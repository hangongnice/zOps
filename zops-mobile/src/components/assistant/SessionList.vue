<script setup lang="ts">
import type { AgentSession } from '../../lib/models'
import { same, when } from '../../lib/rules'
import { hostName } from '../../lib/state'
import I from '../I.vue'
import type { EntityId } from '../../lib/entityId'
defineProps<{ sessions: AgentSession[]; current: EntityId | null }>()
defineEmits<{ pick: [s: AgentSession] }>()
</script>
<template>
  <button
    class="session-row"
    v-for="s in sessions"
    :key="s.id"
    @click="$emit('pick', s)"
    :class="{ active: same(s.id, current) }"
  >
    <I name="message-square-text" :n="17" />
    <span class="grow"
      ><b class="cut">{{ s.title || '未命名会话' }}</b>
      <small class="cut"
        >{{ when(s.updatedAt) }} ·
        {{ s.hostId ? hostName(s.hostId) : s.groupId ? '主机分组' : '多机任务' }}</small
      ></span
    >
    <small v-if="s.running" class="green">进行中</small><I v-else name="chevron-right" :n="14" />
  </button>
</template>

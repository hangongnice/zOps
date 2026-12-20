<script setup lang="ts">
import { useRouter } from 'vue-router'
import { hostName } from '../lib/state'
import { sessions } from '../lib/terminals'
import I from './I.vue'
defineProps<{ current?: string }>()
const router = useRouter()
function activate(id: string, current?: string) {
  if (current === id) return
  if (current) router.replace('/terminal/' + id)
  else router.push('/terminal/' + id)
}
</script>
<template>
  <div v-if="sessions.size && (!current || sessions.size > 1)" class="session-bar">
    <button
      v-for="[id, state] of sessions"
      :key="id"
      :aria-pressed="id === current"
      :class="{ picked: id === current }"
      @click="activate(id, current)"
    >
      <I name="square-terminal" :n="16" /><b class="cut">{{ hostName(id) }}</b>
      <small :class="{ green: state === 'ready' }">{{
        state === 'ready' ? '已连接' : state === 'closed' ? '已断开' : '连接中…'
      }}</small>
    </button>
  </div>
</template>
<style scoped>
.session-bar {
  display: flex;
  overflow-x: auto;
  gap: 7px;
  flex: none;
  scrollbar-width: thin;
}
button {
  flex: none;
  display: flex;
  align-items: center;
  gap: 6px;
  border-radius: 10px;
  padding: 6px 10px;
  color: var(--ink);
  border: 1px solid var(--line);
  font-size: 13px;
}
b {
  max-width: 144px;
}
button:not(.picked) {
  background: var(--paper);
}
</style>

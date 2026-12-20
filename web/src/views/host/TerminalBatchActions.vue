<script setup lang="ts">
import type { Host } from '@/api/host'
import type { HostGroup } from '@/api/hostGroup'
import RIcon from '@/ridge/RIcon.vue'

const props = defineProps<{ hosts: Host[]; groups: HostGroup[]; blocked: boolean; error: string }>()
const emit = defineEmits<{ connect: [targets: Host[]]; choose: [targets: Host[]] }>()

function connectGroup(group: HostGroup) {
  const ids = new Set(group.hostIds)
  emit('connect', props.hosts.filter(h => ids.has(h.id)))
}
</script>

<template>
  <div class="batch-actions">
    <span v-if="blocked" role="status">当前团队暂无终端操作权限，请联系组长</span>
    <template v-else>
      <button class="connect-all" @click="emit('connect', hosts)">
        <RIcon name="layers" :size="16" />连接全部 · {{ hosts.length }} 台
      </button>
      <button class="choose-hosts" @click="emit('choose', hosts)">自选主机</button>
      <div v-if="groups.length" class="group-list" role="group" aria-label="按资源组连接">
        <button v-for="g in groups" :key="g.id" class="connect-group"
          :title="'连接' + g.name + ' · ' + g.hosts.map(h => h.name).join('、')" @click="connectGroup(g)">
          <RIcon :name="g.type === 'CLUSTER' ? 'network' : 'folder'" :size="15" />
          <span>{{ g.name }}</span>{{ g.hostIds.length }} 台
        </button>
      </div>
      <small v-if="error" role="status">{{ error }}</small>
    </template>
  </div>
</template>

<style scoped>
.batch-actions,.group-list {
  display:flex; align-items:center; justify-content:center; flex-wrap:wrap; gap:8px;
  width:100%; max-width:664px; flex:none; color:#b9cce5; font-size:13px;
}
.batch-actions { margin-top:8px }
.batch-actions button {
  display:inline-flex; align-items:center; justify-content:center; gap:7px;
  max-width:100%; min-height:35px; padding:6px 15px; border-radius:9px;
  color:#dceaff; border:1px solid #486183; background:#223956; font:inherit; cursor:pointer;
}
.batch-actions button:hover { background:#2d4c73; border-color:#83b7ff }
.batch-actions .connect-all { background:#2460ce; border-color:#548bfa; color:white; font-weight:600 }
.batch-actions .connect-all:hover { background:#296dde }
.group-list { margin-top:4px }
.group-list .connect-group { font-size:12px; min-height:30px; color:#bfd9ff; background:transparent; padding:4px 10px }
.connect-group span { overflow:hidden; white-space:nowrap; text-overflow:ellipsis; min-width:0; max-width:14em }
.connect-group { white-space:nowrap }
</style>

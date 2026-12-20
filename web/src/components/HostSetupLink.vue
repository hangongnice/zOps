<script setup lang="ts">
import RIcon from '@/ridge/RIcon.vue'
import { useEdition } from '@/composables/useEdition'

const { personal, edition } = useEdition()
</script>

<template>
  <div class="host-setup-links">
    <button v-if="edition===''" class="sk-btn sk-btn-primary" disabled>读取权限中…</button>
    <RouterLink v-else :to="personal ? { name: 'hosts', query: { action: 'add' } } : { name: 'hosts' }" class="sk-btn sk-btn-primary"><RIcon :name="personal?'plus':'server'" :size="16"/>{{ personal ? '添加主机' : '主机管理' }}</RouterLink>
    <RouterLink v-if="!personal && edition!==''"  to="/teams" class="sk-btn">查看我的团队</RouterLink>
  </div>
</template>

<style scoped>
.host-setup-links { display:flex; flex-wrap:wrap; justify-content:center; gap:8px; margin:0; }
</style>

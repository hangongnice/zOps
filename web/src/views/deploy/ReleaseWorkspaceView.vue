<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import ManagedServiceView from '@/views/services/ManagedServiceView.vue'
import ReleaseView from './ReleaseView.vue'

const route = useRoute()
const router = useRouter()
const section = computed(() => route.query.tab === 'jenkins' ? 'jenkins' : 'releases')
const tabs = [{ key: 'releases', label: '部署与版本' }, { key: 'jenkins', label: 'Jenkins 构建' }]
function navigate(tab: string, hostId?: number | null) {
  const host = hostId ? String(hostId) : route.query.host ?? route.query.hostId
  void router.push({ name: 'releases', query: { ...(host ? { host } : {}), ...(tab === 'jenkins' ? { tab } : {}) } })
}
</script>

<template>
  <ManagedServiceView v-if="section === 'jenkins'" service="jenkins">
    <template #tabs="{ hostId }">
      <ModuleTabs :model-value="section" :tabs="tabs" aria-label="项目发布分区" @update:model-value="navigate($event, hostId)" />
    </template>
  </ManagedServiceView>
  <ReleaseView v-else>
    <template #tabs="{ hostId }">
      <ModuleTabs :model-value="section" :tabs="tabs" aria-label="项目发布分区" @update:model-value="navigate($event, hostId)" />
    </template>
  </ReleaseView>
</template>

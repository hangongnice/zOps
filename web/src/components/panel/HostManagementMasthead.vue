<script setup lang="ts">
import HostManagementTabs from './HostManagementTabs.vue'
import ResourceHeading from './ResourceHeading.vue'

withDefaults(
  defineProps<{
    title?: string
    subtitle?: string
  }>(),
  {
    title: '主机管理',
    subtitle: '',
  },
)
</script>

<template>
  <ResourceHeading :title="title">
    <template v-if="subtitle" #meta>{{ subtitle }}</template>
    <template v-if="$slots.actions" #actions><slot name="actions" /></template>
    <template #tabs><HostManagementTabs /></template>
  </ResourceHeading>
</template>

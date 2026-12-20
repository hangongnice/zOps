<script setup lang="ts">
import ModuleTabs from './ModuleTabs.vue'

const tabs = [
  { key: 'hosts', label: '主机' },
  { key: 'groups', label: '主机分组' },
  { key: 'website-clusters', label: '网站集群' },
]
const routes = { hosts: 'hosts', groups: 'groups', 'website-clusters': 'website-clusters' }
</script>

<template>
  <ModuleTabs :tabs="tabs" :route-map="routes" aria-label="主机管理" />
</template>

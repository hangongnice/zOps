<script setup lang="ts">
import { defineAsyncComponent } from 'vue'
import { useEdition } from '@/composables/useEdition'
const { enterprise, personal } = useEdition()
const PersonalInbox = defineAsyncComponent(() => import('./NoticesView.vue'))
const TeamInbox = defineAsyncComponent(() => import('./NotificationCenterView.vue'))
</script>

<template>
  <TeamInbox v-if="enterprise" />
  <PersonalInbox v-else-if="personal" />
</template>

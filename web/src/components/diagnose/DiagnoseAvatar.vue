<script setup lang="ts">
import ExpertBadge from '@/components/ExpertBadge.vue'
import BrandMark from '@/components/BrandMark.vue'

export interface AvatarExecutor {
  key: string
  name: string
  color: string
}

defineProps<{
  executor?: AvatarExecutor | null
}>()
</script>

<template>
  <div
    class="avatar"
    :class="{ executor: !!executor }"
    :title="executor ? `${executor.name} 正在执行` : undefined"
  >
    <ExpertBadge v-if="executor" :name="executor.key" :color="executor.color" :size="26" />
    <BrandMark v-else :size="28" />
  </div>
</template>

<style scoped>
.avatar {
  width: 28px;
  height: 28px;
  border-radius: var(--r-sm);
  flex: none;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--fs-xs);
  font-weight: 700;
  background: transparent;
}
.avatar.executor { width: 26px; height: 26px; background: transparent; }
</style>

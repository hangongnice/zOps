<script setup lang="ts">
import { computed } from 'vue'
import type { ResourceLock } from '@/api/collaboration'

interface Props {
  lock: ResourceLock | null
  loading?: boolean
  size?: 'small' | 'default' | 'large'
}

const props = withDefaults(defineProps<Props>(), {
  loading: false,
  size: 'default',
})

const isLocked = computed(() => props.lock !== null)
const lockedBy = computed(() => props.lock?.username || '')
const action = computed(() => props.lock?.action || '使用中')

const badgeType = computed(() => {
  return isLocked.value ? 'warning' : 'success'
})

const badgeText = computed(() => {
  if (props.loading) return '查询中…'
  if (isLocked.value) return `${lockedBy.value} ${action.value}`
  return '空闲可用'
})
</script>

<template>
  <el-tag :type="badgeType" :size="size" :class="{ 'lock-badge': true, 'is-locked': isLocked }">
    <span class="lock-text">{{ badgeText }}</span>
  </el-tag>
</template>

<style scoped>
.lock-badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.lock-text {
  white-space: nowrap;
}

.lock-badge.is-locked {
  cursor: help;
}
</style>

<script setup lang="ts">
defineProps<{ error: string; stale?: boolean; updatedAt?: string; loading?: boolean }>()
defineEmits<{ (e: 'retry'): void }>()
</script>

<template>
  <div v-if="error" class="load-notice" :class="{ stale }" role="alert">
    <div><strong>{{ stale ? '数据更新失败，当前显示上次成功加载的内容' : '暂时无法加载数据' }}</strong>
      <p>{{ error }}<span v-if="stale && updatedAt"> · 上次更新 {{ updatedAt }}</span></p>
    </div>
    <button :disabled="loading" class="sk-btn sk-btn-ghost" @click="$emit('retry')">{{ loading ? '重试中…' : '重试' }}</button>
  </div>
</template>

<style scoped>
.load-notice { display: flex; align-items: center; justify-content: space-between; gap: 16px; margin: 0 auto 18px; max-width: var(--page-max); padding: 14px 16px; border: 1px solid var(--danger-border); border-radius: var(--r-md); background: var(--danger-soft); color: var(--danger-text, var(--danger)); font-size: var(--fs-sm); }
.load-notice.stale { color: var(--warn-text, var(--warn)); background: var(--warn-soft); border-color: var(--warn-border); }
.load-notice p { margin: 4px 0 0; font-size: var(--fs-xs); line-height: 1.6; overflow-wrap: anywhere; }
.load-notice button { flex: none; min-height: 40px; }
</style>

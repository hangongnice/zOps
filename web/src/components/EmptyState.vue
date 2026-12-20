<script setup lang="ts">
import RIcon from '@/ridge/RIcon.vue'
// 全站统一的空状态：图标 → 标题 → 一句解释 →（可选）入口
// 样式在 theme.css 的 .sk-empty 一组，页面无需重复定义
withDefaults(
  defineProps<{
    title?: string
    sub?: string
    compact?: boolean
    icon?: string
  }>(),
  { title: '暂无内容', sub: '', compact: false }
)
</script>

<template>
  <div class="sk-empty ridge-empty" :class="{ compact }">
    <div class="empty-halo" aria-hidden="true">
      <svg class="empty-traces" viewBox="0 0 146 82" fill="none" stroke="currentColor">
        <ellipse cx="73" cy="42" rx="71" ry="19" transform="rotate(-12 73 42)" stroke-dasharray="3 4" />
        <ellipse cx="73" cy="42" rx="52" ry="26" transform="rotate(20 73 42)" opacity=".48"/>
        <path d="M24 9v9m-4.5-4.5h9M116 61v8m-4-4h8M12 34v6m-3-3h6" stroke-width="1.6" stroke-linecap="round"/>
        <circle cx="132" cy="22" r="3.3" fill="var(--bg-card)" stroke-width="1.7"/>
        <circle cx="32" cy="65" r="2.6" fill="currentColor"/>
      </svg>
      <div class="sk-empty-ico">
      <slot name="icon"><RIcon :name="icon || 'server'" :size="25" /></slot>
      </div>
    </div>
    <h3 class="sk-empty-title">{{ title }}</h3>
    <p v-if="sub" class="sk-empty-sub">{{ sub }}</p>
    <div v-if="$slots.default" class="empty-actions"><slot /></div>
  </div>
</template>

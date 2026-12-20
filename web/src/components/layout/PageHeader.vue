<script setup lang="ts">
import ResourceHeading from '@/components/panel/ResourceHeading.vue'

/**
 * 全站统一页面主标题卡：直接复用 ResourceHeading，消除双胞胎页头实现差异。
 * 兼容原 desc 属性；支持 meta / actions / tabs 三个统一插槽。
 */
defineProps<{
  title: string
  /** 兼容历史调用；功能介绍不再作为冗余卡片渲染。 */
  desc?: string
}>()
</script>

<template>
  <ResourceHeading :title="title">
    <template v-if="$slots.meta" #meta><slot name="meta" /></template>
    <template v-if="$slots.actions" #actions>
      <div class="page-toolbar-actions" role="group" :aria-label="`${title}操作`">
        <slot name="actions" />
      </div>
    </template>
    <template v-if="$slots.tabs" #tabs><slot name="tabs" /></template>
  </ResourceHeading>
</template>

<style scoped>
.page-toolbar-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  min-width: 0;
  max-width: 100%;
}
</style>

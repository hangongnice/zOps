<script setup lang="ts">
defineOptions({inheritAttrs:false})
defineProps<{visible:boolean;caption:string;busy:boolean}>()
defineEmits<{dismiss:[];'after-leave':[]}>()
</script>

<template>
  <slot name="reference" />
  <el-drawer :model-value="visible" append-to-body destroy-on-close class="host-status-sheet"
    :title="caption" size="min(480px,100vw)" :close-on-click-modal="!busy" :close-on-press-escape="!busy"
    :show-close="!busy" :before-close="() => $emit('dismiss')" @closed="$emit('after-leave')">
    <slot />
  </el-drawer>
</template>

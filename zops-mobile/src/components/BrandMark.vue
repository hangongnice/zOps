<script setup lang="ts">
withDefaults(defineProps<{ size?: number }>(), { size: 24 })
</script>

<template>
  <img src="../assets/brand.svg" :width="size" :height="size" class="brand-mark-svg" alt="" />
</template>

<style scoped>
.brand-mark-svg {
  display: block;
  flex: none;
}
</style>

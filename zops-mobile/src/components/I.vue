<script setup lang="ts">
defineProps<{ name: string; n?: number }>()
</script>
<template>
  <svg
    aria-hidden="true"
    :width="n || 20"
    :height="n || 20"
    fill="none"
    stroke="currentColor"
    stroke-width="1.85"
    stroke-linecap="round"
    stroke-linejoin="round"
  >
    <use :href="'#i-' + name" />
  </svg>
</template>

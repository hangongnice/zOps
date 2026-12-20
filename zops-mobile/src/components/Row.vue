<script setup lang="ts">
import I from './I.vue'
defineProps<{ icon?: string; title: string; sub?: string; tone?: string }>()
</script>
<template>
  <button class="row">
    <span v-if="icon" class="iconbox" :class="tone"><I :name="icon" /></span>
    <span class="grow"
      ><strong class="block">{{ title }}</strong
      ><small v-if="sub" class="block">{{ sub }}</small></span
    >
    <slot /><I name="chevron-right" :n="16" />
  </button>
</template>

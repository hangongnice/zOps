<script setup lang="ts">
import I from './I.vue'
withDefaults(defineProps<{ icon?: string; title: string; sub?: string; tone?: string; expanded?: boolean }>(), { expanded: undefined })
</script>
<template>
  <button class="row" :aria-expanded="expanded">
    <span v-if="icon" class="iconbox" :class="tone"><I :name="icon" /></span>
    <span class="grow"
      ><strong class="block">{{ title }}</strong
      ><small v-if="sub" class="block">{{ sub }}</small></span
    >
    <slot /><I :name="expanded == null ? 'chevron-right' : expanded ? 'chevron-up' : 'chevron-down'" :n="16" />
  </button>
</template>

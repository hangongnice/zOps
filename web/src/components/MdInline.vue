<script setup lang="ts">
import type { Inline } from '@/utils/markdown'

defineProps<{ segs: Inline[] }>()
</script>

<template>
  <template v-for="(seg, si) in segs" :key="si">
    <code v-if="seg.t === 'code'" class="md-code">{{ seg.v }}</code>
    <a
      v-else-if="seg.t === 'a'"
      class="md-a"
      :href="seg.href"
      target="_blank"
      rel="noopener noreferrer"
    >{{ seg.v }}</a>
    <strong v-else-if="seg.t === 'b'">{{ seg.v }}</strong>
    <em v-else-if="seg.t === 'i'">{{ seg.v }}</em>
    <span v-else>{{ seg.v }}</span>
  </template>
</template>

<style scoped>

.md-code {
  font-family: var(--font-mono);
  font-size: 0.88em;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  border-radius: 5px;
  padding: 1px 5px;
}

.md-a {
  color: var(--text);
  text-decoration: underline;
  text-underline-offset: 3px;
}
</style>

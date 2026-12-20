<script setup lang="ts">
import { computed } from 'vue'
import { EXPERT_GLYPHS, FALLBACK_EXPERT_GLYPH } from './expertGlyphs'

const props = withDefaults(
  defineProps<{
    name: string
    color?: string
    size?: number
  }>(),
  { color: '#2563eb', size: 24 }
)
const glyph = computed(() => Object.hasOwn(EXPERT_GLYPHS, props.name) ? EXPERT_GLYPHS[props.name] : FALLBACK_EXPERT_GLYPH)
</script>

<template>
  <svg
    :width="size"
    :height="size"
    viewBox="0 0 24 24"
    fill="none"
    :stroke="color"
    stroke-width="1.55"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
  >
    <path
      v-for="(d, i) in glyph.surfaces"
      :key="`surface-${i}`"
      :d="d"
      :fill="color"
      fill-opacity=".15"
      stroke="none"
    />
    <path v-for="(d, i) in glyph.lines" :key="`line-${i}`" :d="d" />
  </svg>
</template>

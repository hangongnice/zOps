<script lang="ts">
const inline = new Set(Array.from(document.querySelectorAll('#login-icons symbol'), el => el.id))
</script>
<script setup lang="ts">
import icons from '../icons.svg?no-inline'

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
    <use :href="(inline.has('i-' + name) ? '' : icons) + '#i-' + name" />
  </svg>
</template>

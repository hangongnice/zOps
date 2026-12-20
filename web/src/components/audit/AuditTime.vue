<script setup lang="ts">
import { computed } from 'vue'
const props = defineProps<{ value?: string | null }>()
// 日志时间来自被管主机。保留原时区和精度，不按浏览器时区重算。
const iso = computed(() => props.value?.match(/^(\d{4}-\d\d-\d\d)[T ](\d\d:\d\d:\d\d(?:\.\d+)?)(Z|[+-]\d\d:?\d\d)?$/))
</script>

<template>
  <time v-if="iso" class="audit-time" :datetime="value || undefined" :title="value || undefined">{{ iso[1] }} {{ iso[2] }}<span v-if="iso[3]">{{ ' ' + iso[3] }}</span></time>
  <span v-else class="audit-time">{{ value || '—' }}</span>
</template>

<style scoped>
.audit-time { display: block; font-variant-numeric: tabular-nums; white-space: normal; overflow-wrap: anywhere; word-break: normal; }
.audit-time span { color: var(--text-muted); white-space: nowrap; font-size: .92em; }
</style>

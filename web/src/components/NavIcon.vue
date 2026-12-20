<script setup lang="ts">
import { computed } from 'vue'
import { NAV_ICONS } from './navIcons'

/** 侧栏分组图标：填充风格图形，颜色跟随所在文字（currentColor）。 */
const props = withDefaults(defineProps<{ name: string; size?: number }>(), { size: 18 })
const paths = computed(() => NAV_ICONS[props.name] ?? NAV_ICONS.appstore ?? [])
</script>

<template>
  <svg
    :width="size"
    :height="size"
    viewBox="0 0 1024 1024"
    fill="currentColor"
    aria-hidden="true"
    class="nav-icon"
  >
    <path v-for="(d, i) in paths" :key="i" :d="d" />
  </svg>
</template>

<style scoped>
.nav-icon {
  flex: none;
  display: block;
}
</style>

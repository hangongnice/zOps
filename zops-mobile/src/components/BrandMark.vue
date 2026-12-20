<script setup lang="ts">
import { useId } from 'vue'

withDefaults(defineProps<{ size?: number }>(), { size: 24 })

// 每个实例一个唯一渐变 id，避免同页多个 Logo 互相覆盖
const gradientId = `zops-g-${useId().replace(/[^a-zA-Z0-9_-]/g, '')}`
</script>

<template>
  <!--
    zOps 标志：圆角方块 + 白色 Z + 右上圆孔。

    按位图重绘成 SVG。形状要点（原图看得很清楚）：
      · 上横与下横都是「粗圆角横条」
      · 中间是一道宽的斜条，把上横右端连到下横左端
      · 上横右端内部有一个**镂空圆孔**（不是外置圆点）
    三者拼起来才像 Z；画成细折线会失掉原图那种厚重感。

    笔画宽度按原图量取：总量 64 网格里白区 x 11.9~54.2、y 14~51，
    横条厚约 10，斜条宽约 13。
  -->
  <svg :width="size" :height="size" viewBox="0 0 64 64" class="brand-mark-svg" aria-hidden="true">
    <defs>
      <linearGradient :id="gradientId" x1="6" y1="4" x2="58" y2="60" gradientUnits="userSpaceOnUse">
        <stop offset="0" stop-color="var(--brand-1)" />
        <stop offset=".55" stop-color="var(--brand-2)" />
        <stop offset="1" stop-color="var(--brand-3)" />
      </linearGradient>
      <!--
        用「白 Z 减去圆孔」的裁切方式，而不是把圆孔画成蓝色：
        蓝底在四个主题里不一定是同一个蓝，画成固定蓝会在切主题时露馅。
      -->
      <mask :id="`${gradientId}-mask`">
        <rect x="0" y="0" width="64" height="64" fill="black" />
        <path
          d="M18 19 H48 L19 44 H48.5"
          fill="none"
          stroke="white"
          stroke-width="11"
          stroke-linecap="round"
          stroke-linejoin="round"
        />
        <circle cx="48" cy="19" r="3.6" fill="black" />
      </mask>
    </defs>
    <rect x="1.5" y="1.5" width="61" height="61" rx="15.5" :fill="`url(#${gradientId})`" />
    <rect
      x="1.5"
      y="1.5"
      width="61"
      height="61"
      rx="15.5"
      fill="var(--brand-on)"
      :mask="`url(#${gradientId}-mask)`"
    />
  </svg>
</template>

<style scoped>
.brand-mark-svg {
  display: block;
  flex: none;
}
</style>

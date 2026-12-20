<script setup lang="ts">
import { useId } from 'vue'
const uid = 'ridge-' + useId().replace(/[^a-z0-9]/gi, '')
// 每一层都描绘同一组山峰，峰高和相位随远近变化。
const lines = Array.from({ length: 26 }, (_, i) => {
  const k = i / 25
  const wave = (x: number, center: number, width: number) => Math.exp(-Math.pow((x - center) / width, 2))
  let d = ''
  for (let x = 0; x <= 560; x += 4) {
    const y =
      103 +
      k * 47 -
      (20 + 18 * k) * wave(x, 136 + 90 * k, 54) -
      (18 + 69 * k) * wave(x, 230 + 138 * k, 66 - 24 * k) -
      (56 - 24 * k) * wave(x, 368 - 101 * k, 58) -
      (48 + 18 * k) * wave(x, 505 + 44 * k, 65) +
      3 * Math.sin(x / 22 + 6 * k)
    d += (x === 0 ? 'M' : 'L') + x + ' ' + y.toFixed(1)
  }
  return d
})
</script>
<template>
  <svg class="signal-art" viewBox="0 0 560 162" preserveAspectRatio="none" fill="none" aria-hidden="true">
    <defs>
      <linearGradient :id="uid + '-ink'" x1="0" y1="0" x2="1" y2=".35">
        <stop stop-color="var(--accent)" stop-opacity="0" />
        <stop offset=".48" stop-color="var(--rz-blue)" stop-opacity=".54" />
        <stop offset=".79" stop-color="var(--rz-blue)" stop-opacity=".82" />
        <stop offset="1" stop-color="var(--rz-teal)" stop-opacity=".45" />
      </linearGradient>
      <linearGradient :id="uid + '-mist'" x1="0" y1="0" x2="0" y2="1">
        <stop stop-color="var(--rz-blue)" stop-opacity=".14" />
        <stop offset="1" stop-color="var(--rz-blue)" stop-opacity="0" />
      </linearGradient>
    </defs>
    <path :d="lines[0] + ' V162 H0Z'" :fill="'url(#' + uid + '-mist)'" />
    <g :stroke="'url(#' + uid + '-ink)'" stroke-width=".9">
      <path v-for="(d, i) in lines" :key="i" :d="d" :opacity="0.48 + i / 60" />
    </g>
    <g
      v-for="[x, y] in [
        [231, 83],
        [369, 45],
        [478, 88]
      ]"
      :key="x"
      :transform="'translate(' + x + ' ' + y + ')'"
    >
      <circle r="7" fill="var(--rz-blue)" opacity=".13" />
      <circle r="3.7" fill="var(--bg-card)" stroke="var(--rz-blue)" stroke-width="1.6" />
    </g>
  </svg>
</template>

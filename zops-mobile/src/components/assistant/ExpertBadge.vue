<script setup lang="ts">
import { computed } from 'vue'
import ExpertIcon from './ExpertIcon.vue'

const props = withDefaults(
  defineProps<{
    name: string
    color?: string
    size?: number
    team?: boolean
  }>(),
  { color: '#2563eb', size: 52, team: false }
)
const badgeColor = computed(() =>
  ['#f59e0b', '#eab308', '#f97316'].includes(props.color.toLowerCase()) ? 'var(--muted)' : props.color
)
</script>

<template>
  <span
    class="expert-badge"
    :class="{ 'is-team': team, compact: size < 32 }"
    :style="{ '--badge-color': badgeColor, '--badge-size': `${size}px` }"
    aria-hidden="true"
  >
    <span class="badge-face">
      <ExpertIcon
        :name="name"
        color="var(--badge-glyph, var(--badge-color))"
        :size="Math.round(size * (team ? 0.48 : 0.52))"
      />
      <span v-if="team" class="badge-team"><i /><i /><i /></span>
    </span>
  </span>
</template>

<style scoped>
.expert-badge {
  display: inline-flex;
  flex: none;
  width: var(--badge-size);
  height: var(--badge-size);
}
.badge-face {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  border: 1px solid var(--card-border);
  border-radius: 10px;
  background: var(--bg-subtle);
}
.is-team .badge-face > svg {
  transform: translateY(-8%);
}
.badge-team {
  position: absolute;
  bottom: 10%;
  display: flex;
  gap: 3px;
}
.badge-team i {
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: var(--badge-color);
  opacity: 0.55;
}
.badge-team i:nth-child(2) {
  opacity: 1;
}
.compact .badge-face {
  border-radius: 6px;
}
</style>

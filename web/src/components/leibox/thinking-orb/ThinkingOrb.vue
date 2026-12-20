<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { mountThinkingOrb, type ThinkingOrbOptions } from './ThinkingOrbEngine.js'
import { useParticleMotion } from '../useParticleMotion'

const props = withDefaults(defineProps<{
  state: ThinkingOrbOptions['state']
  size?: number
  level?: { value: number }
}>(), { size: 26 })
const host = ref<HTMLElement>()
const animate = useParticleMotion()
const options = computed(() => ({
  state: props.state, size: props.size, level: props.level,
  dots: 54, dotSize: 1.65, haptics: false,
}))
let controller: ReturnType<typeof mountThinkingOrb> | undefined
function release() {
  controller?.destroy()
  controller = undefined
}
watch([host, animate, options], ([el, enabled, value]) => {
  if (!el || !enabled) return release()
  if (controller) return controller.update(value)
  if (typeof IntersectionObserver !== 'undefined' && document.createElement('canvas').getContext('2d')) {
    controller = mountThinkingOrb(el, value)
  }
}, { flush: 'post' })
onBeforeUnmount(release)
</script>

<template>
  <span ref="host" class="orb" :style="{ width: size+'px', height: size+'px' }" :data-state="state" aria-hidden="true" />
</template>

<style scoped>
.orb {
  --dissolve-foreground: var(--accent);
  --dissolve-success: var(--success);
  --dissolve-danger: var(--danger);
  display: inline-grid;
  place-items: center;
  flex: none;
  pointer-events: none;
}
.orb[data-state=listening], .orb[data-state=error] { --dissolve-foreground: var(--danger); }
.orb:empty::before {
  content: '';
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: var(--dissolve-foreground);
}
.orb[data-state=done]:empty::before { background: var(--success); }
</style>

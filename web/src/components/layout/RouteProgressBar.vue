<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'

/**
 * 顶部轻量路由进度条（零外部依赖）。
 * 切换侧栏页面或顶部页签时给出即时的顶部进度反馈。
 */
const router = useRouter()
const visible = ref(false)
const progress = ref(0)

let trickleTimer: number | null = null
let hideTimer: number | null = null
let removeBefore: (() => void) | undefined
let removeAfter: (() => void) | undefined
let removeError: (() => void) | undefined

function clearTimers() {
  if (trickleTimer != null) {
    window.clearInterval(trickleTimer)
    trickleTimer = null
  }
  if (hideTimer != null) {
    window.clearTimeout(hideTimer)
    hideTimer = null
  }
}

function start() {
  clearTimers()
  visible.value = true
  progress.value = 18
  trickleTimer = window.setInterval(() => {
    if (progress.value < 84) {
      progress.value = Math.min(84, progress.value + (88 - progress.value) * 0.22)
    }
  }, 140)
}

function finish() {
  if (!visible.value) return
  if (trickleTimer != null) {
    window.clearInterval(trickleTimer)
    trickleTimer = null
  }
  progress.value = 100
  hideTimer = window.setTimeout(() => {
    visible.value = false
    progress.value = 0
  }, 220)
}

onMounted(() => {
  removeBefore = router.beforeEach((to, from) => {
    if (to.path !== from.path) start()
  })
  removeAfter = router.afterEach(() => {
    finish()
  })
  removeError = router.onError(() => {
    finish()
  })
})

onBeforeUnmount(() => {
  clearTimers()
  removeBefore?.()
  removeAfter?.()
  removeError?.()
})
</script>

<template>
  <div class="route-progress" :class="{ active: visible }" aria-hidden="true">
    <div class="route-progress-bar" :style="{ transform: `scaleX(${progress / 100})` }" />
  </div>
</template>

<style scoped>
.route-progress {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  height: 2.5px;
  z-index: 4000;
  pointer-events: none;
  opacity: 0;
  transition: opacity 180ms ease;
}

.route-progress.active {
  opacity: 1;
}

.route-progress-bar {
  position: relative;
  width: 100%;
  height: 100%;
  transform-origin: 0 50%;
  background: linear-gradient(90deg, var(--accent) 0%, var(--accent-hover, var(--accent)) 100%);
  box-shadow: 0 0 8px var(--accent), 0 0 3px var(--accent);
  transition: transform 200ms cubic-bezier(0.22, 1, 0.36, 1);
}
</style>

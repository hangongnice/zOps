<script lang="ts">
// 路由切换会重建底栏，只保留上次选中的位置用于过渡。
let previousTab = -1
</script>

<script setup lang="ts">
import { useRouter, useRoute } from 'vue-router'
import I from './I.vue'
import SkinPicker from './SkinPicker.vue'
import BrandMark from './BrandMark.vue'
import { dark, unread, pending, hostScroll, epoch } from '../lib/state'
import { inject, watch, onBeforeUnmount, ref } from 'vue'
import { listPosition } from '../lib/listState'
import { touch } from '../lib/touch'
const props = defineProps<{
  title: string
  assistant?: boolean
  tab?: string
  restoring?: boolean
  loading?: boolean
  error?: string
  refresh?: () => unknown
  back?: () => void
}>()
const route = useRoute(),
  router = useRouter()
const tabs = [
  ['/', 'layout-dashboard', '值班'],
  ['/hosts', 'server', '主机'],
  ['/ai', 'sparkles', 'AI 排查'],
  ['/inbox', 'clipboard-list', '待办'],
  ['/tools', 'layout-grid', '工具']
]
const tabIndex = tabs.findIndex(([path]) => path === props.tab)
const shift = previousTab < 0 ? 0 : previousTab - tabIndex
const account = epoch.value
onBeforeUnmount(() => { previousTab = account === epoch.value ? tabIndex : -1 })
const main = ref<HTMLElement>()
const initial = route.fullPath
const pull = ref<HTMLElement>()
let start: Touch | undefined, ready = false
function pullStart(e: TouchEvent) {
  if (start) resetPull()
  if (!pull.value || props.loading || e.touches.length !== 1 || main.value?.scrollTop !== 0) return
  if ((e.target as Element).closest('input,select,textarea,pre,[contenteditable],.tabs,.session-bar')) return
  start = e.touches[0]
}
function pullMove(e: TouchEvent) {
  if (!start || !pull.value) return
  if (e.touches.length !== 1) return resetPull()
  const dy = e.touches[0].clientY - start.clientY
  if (props.loading || main.value?.scrollTop || dy < -3 ||
      Math.abs(e.touches[0].clientX - start.clientX) > Math.max(10, dy)) return resetPull()
  const distance = Math.max(0, Math.min(1, (dy - 12) / 68))
  ready = distance === 1
  pull.value.style.setProperty('--pull', String(distance))
  pull.value.classList.toggle('armed', ready)
}
function resetPull() {
  if (!start) return
  start = undefined
  ready = false
  pull.value?.style.removeProperty('--pull')
  pull.value?.classList.remove('armed')
}
function pullEnd() {
  const run = ready && !props.loading && !document.hidden && !main.value?.scrollTop
  resetPull()
  if (run) reload()
}
function reload() {
  if (!props.refresh || props.loading) return
  touch('select')
  props.refresh()
}
const position = inject(listPosition, null)
if (props.tab === '/hosts' || position) {
  const current = epoch.value
  const restore = watch([main, () => position ? props.loading : props.restoring], ([el, waiting]) => {
    if (!el || waiting) return
    el.scrollTop = position ? position.top : hostScroll.value
    restore()
  }, { flush: 'post' })
  onBeforeUnmount(() => {
    if (!main.value || epoch.value !== current) return
    if (position) position.top = main.value.scrollTop
    else hostScroll.value = main.value.scrollTop
  })
}
function root(path: string) {
  touch('select')
  if (initial === path || props.tab === path)
    main.value?.scrollTo({ top: 0, behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' })
  else router.replace(path)
}
</script>

<template>
  <header class="bar" :class="{ workspace: tab }">
    <button v-if="!tab" class="back" aria-label="返回" @click="back ? back() : router.back()">
      <I name="arrow-left" />
    </button>
    <div class="barTitle">
      <span class="ai-mark" v-if="assistant"><I name="sparkles" :n="19"/></span>
      <BrandMark v-if="tab === '/'" :size="27" /><b>{{ title }}</b>
    </div>
    <slot name="right" />
    <button v-if="refresh" class="back reload" :disabled="loading" aria-label="刷新" @click="reload">
      <I name="refresh-cw" />
    </button>
    <SkinPicker v-if="tab === '/'" />
    <button v-if="tab === '/' || tab === '/tools'" class="back" aria-label="切换明暗" @click="dark = !dark">
      <I :name="dark ? 'sun' : 'moon'" />
    </button>
    <button
      v-if="!assistant && tab && tab !== '/inbox'"
      class="back"
      aria-label="消息通知"
      @click="root('/inbox?tab=messages')"
    >
      <I name="bell" /><b v-if="unread" class="alertDot">{{ unread > 99 ? '99+' : unread }}</b>
    </button>
    <span v-if="tab && !assistant && refresh" ref="pull" class="pull-cue" aria-hidden="true">
      <I name="arrow-down" :n="16" />
    </span>
  </header>
  <main class="enter" ref="main" :aria-busy="loading"
    @touchstart.passive="pullStart" @touchmove.passive="pullMove"
    @touchend.passive="pullEnd" @touchcancel.passive="resetPull">
    <div role="alert" v-if="error" class="chip bad">
      <span class="grow">{{ error }}</span
      ><button v-if="refresh" @click="refresh()" class="link" :disabled="loading">重试</button>
    </div>
    <div v-if="loading" class="loading" role="status" aria-label="正在读取"></div>
    <slot />
  </main>
  <footer v-if="tab" v-memo="[tab, pending]" id="bottom" class="dock" :class="{ switching: shift }"
    :style="{ '--slide': shift * 100 + '%' }" role="navigation" aria-label="主要功能">
    <button
      v-for="[path, icon, label] in tabs"
      :key="path"
      class="nav-btn"
      :class="{ selected: tab === path }"
      :aria-current="tab === path ? 'page' : undefined"
      @click="root(path)"
    >
      <span class="nav-glyph"><I :name="icon" :n="21" /></span>{{ label }}
      <b v-if="path === '/inbox' && pending" class="alertDot" :aria-label="pending + ' 项待审批'">
        {{ pending > 99 ? '99+' : pending }}
      </b>
    </button>
  </footer>
  <footer v-else-if="$slots.bottom" id="bottom">
    <div class="actions"><slot name="bottom" /></div>
  </footer>
</template>

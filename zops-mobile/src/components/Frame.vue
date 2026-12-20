<script setup lang="ts">
import { useRouter, useRoute } from 'vue-router'
import I from './I.vue'
import SkinPicker from './SkinPicker.vue'
import BrandMark from './BrandMark.vue'
import { dark, unread, pending, hostScroll } from '../lib/state'
import { onMounted, onBeforeUnmount, ref } from 'vue'
const props = defineProps<{
  title: string
  assistant?: boolean
  tab?: string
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
const main = ref<HTMLElement>()
let initial = route.fullPath
onMounted(() => {
  if (main.value && props.tab === '/hosts') main.value.scrollTop = hostScroll.value
})
onBeforeUnmount(() => {
  if (props.tab === '/hosts' && main.value) hostScroll.value = main.value.scrollTop
})
function root(path: string) {
  if (initial === path) main.value?.scrollTo(0, 0)
  else router.replace(path)
}
</script>

<template>
  <header class="bar">
    <button v-if="!tab" class="back" aria-label="返回" @click="back ? back() : router.back()">
      <I name="arrow-left" />
    </button>
    <div class="barTitle">
      <span class="ai-mark" v-if="assistant"><I name="sparkles" :n="19"/></span>
      <BrandMark v-if="tab === '/'" :size="27" /><b>{{ title }}</b>
    </div>
    <slot name="right" />
    <button v-if="refresh" class="back" :disabled="loading" aria-label="刷新" @click="refresh()">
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
  </header>
  <main class="enter" ref="main" :aria-busy="loading">
    <div role="alert" v-if="error" class="chip bad">
      <span class="grow">{{ error }}</span
      ><button v-if="refresh" @click="refresh()" class="link" :disabled="loading">重试</button>
    </div>
    <div v-if="loading" class="sub loading" role="status">正在读取…</div>
    <slot />
  </main>
  <footer v-if="tab" id="bottom">
    <button
      v-for="[path, icon, label] in tabs"
      :key="path"
      class="nav-btn"
      :class="{ selected: tab === path }"
      :aria-current="tab === path ? 'page' : undefined"
      @click="root(path)"
    >
      <I :name="icon" :n="21" />{{ label
      }}<b v-if="path === '/inbox' && pending" class="alertDot">{{ pending > 99 ? '99+' : pending }}</b>
    </button>
  </footer>
  <footer v-else-if="$slots.bottom" id="bottom">
    <div class="actions"><slot name="bottom" /></div>
  </footer>
</template>

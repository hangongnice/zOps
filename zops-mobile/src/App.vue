<script setup lang="ts">
import { nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { App as NativeApp } from '@capacitor/app'
import { Capacitor } from '@capacitor/core'
import { StatusBar, Style } from '@capacitor/status-bar'
import { Keyboard } from '@capacitor/keyboard'
import UpdateDialog from './components/UpdateDialog.vue'
import { androidUpdates, checkUpdate, latest, updateOpen } from './lib/updates'
import Login from './pages/Login.vue'
import { phone } from './lib/loginFields'
import { auth, dark, skin, epoch, toast, resumed, sync, reset, tell } from './lib/state'
import { observeInbox, readDuty } from './lib/notifications'
import { sessions } from './lib/terminals'
import { question, decide } from './lib/ui'
import { ApiError } from './lib/api'
import { touch } from './lib/touch'
import I from './components/I.vue'
const route = useRoute(),
  router = useRouter(),
  dialog = ref<HTMLDialogElement>()
observeInbox()
watch(auth, (a) => {
  if (a) void checkUpdate()
})
const terminal = () => route.path.startsWith('/terminal/')
watch([dark, auth, terminal], ([night, account, inTerminal]) => {
  phone.classList.toggle('night', night)
  phone.classList.toggle('term', !!account && inTerminal)
}, { immediate: true })
watch(question, async (q) => {
  await nextTick()
  if (q) dialog.value?.showModal()
  else dialog.value?.close()
})
watch(
  () => route.fullPath,
  () => {
    toast.value = ''
  }
)
watch(epoch, () => {
  sessions.clear()
  decide(false)
  router.replace('/')
})
function confirmAction() {
  touch('confirm')
  decide(true)
}
function back() {
  if (question.value) return decide(false)
  const d = document.querySelector<HTMLDialogElement>('dialog[open]')
  if (d) {
    d.dispatchEvent(new Event('cancel', { cancelable: true }))
    return
  }
  if (!auth.value || route.path === '/') {
    if (Capacitor.isNativePlatform()) void NativeApp.minimizeApp()
    return
  }
  if (['/ai', '/tools', '/hosts', '/inbox'].includes(route.path) && !route.query.pick && !route.query.host)
    router.replace('/')
  else router.back()
}
onMounted(() => {
  window.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && !terminal() && !document.querySelector('dialog[open]')) back()
  })
  if (!Capacitor.isNativePlatform()) return
  void NativeApp.addListener('backButton', back)
  void NativeApp.addListener('appStateChange', async ({ isActive }) => {
    if (isActive) void checkUpdate()
    const a = auth.value
    if (!isActive || !a) return
    try {
      const me = await a.client.identity({ id: String(a.me.id), username: a.me.username })
      if (a !== auth.value) return
      a.me = me
      void readDuty().catch(() => {})
      await sync()
      if (a === auth.value && !document.hidden) resumed.value++
    } catch (e) {
      if (a !== auth.value) return
      if (e instanceof ApiError && (e.code === 401 || e.code === 403)) {
        reset()
        tell('账号状态已变化，请重新登录')
      } else tell('身份核验失败，请检查连接后重试')
    }
  })
  // 返回和前后台监听必须立即就绪。其余桥接调用与首屏挂载分开。
  setTimeout(() => {
    void Keyboard.addListener('keyboardDidHide', () => window.dispatchEvent(new Event('resize')))
    void Keyboard.addListener('keyboardDidShow', () => {
      window.dispatchEvent(new Event('resize'))
      const input = document.activeElement
      if (!terminal() && input?.matches('input,textarea,[contenteditable=true]'))
        requestAnimationFrame(() => input.scrollIntoView({ block: 'nearest' }))
    })
    void checkUpdate()
  }, 0)
  void StatusBar.setOverlaysWebView({ overlay: false }).catch(() => {})
  watch(
    [dark, skin, terminal],
    ([night, , isTerminal], _, cleanup) => {
      const frame = requestAnimationFrame(() => {
        void StatusBar.setStyle({ style: night || isTerminal ? Style.Dark : Style.Light }).catch(() => {})
        const color = isTerminal
          ? '#0d1728'
          : getComputedStyle(document.documentElement).getPropertyValue('--app-bg').trim()
        void StatusBar.setBackgroundColor({ color }).catch(() => {})
      })
      cleanup(() => cancelAnimationFrame(frame))
    },
    { immediate: true, flush: 'post' }
  )
})
</script>
<template>
    <UpdateDialog v-if="updateOpen" />
    <button
      v-if="androidUpdates && auth && latest?.available && route.path === '/'"
      class="between chip update-hint"
      style="margin: 8px 14px 0; flex: none"
      @click="checkUpdate(true)"
    >
      发现 zOps {{ latest.version }} 新版本 <strong>查看更新 →</strong>
    </button>
    <Login v-if="!auth" />
    <RouterView v-else v-slot="{ Component }">
      <component v-if="!terminal()" :is="Component" :key="epoch + '-' + route.fullPath" />
      <KeepAlive v-for="id in Array.from(sessions.keys())" :key="id">
        <component :is="Component" v-if="terminal() && String(route.params.id) === id" :key="id" />
      </KeepAlive>
    </RouterView>
    <dialog ref="dialog" class="confirm-sheet" @cancel.prevent="decide(false)" aria-labelledby="qtitle" aria-describedby="qdesc">
      <template v-if="question"
        ><h2 id="qtitle" class="flex">
          <span class="iconbox" :class="{ red: question.danger }">
            <I :name="question.danger ? 'shield-alert' : 'shield-check'" />
          </span>
          {{ question.title }}
        </h2>
        <p class="wrap" id="qdesc">{{ question.text }}</p>
        <div class="actions">
          <button class="btn" autofocus @click="decide(false)">取消</button
          ><button class="btn wide" :class="question.danger ? 'danger' : 'primary'" @click="confirmAction">
            {{ question.button }}
          </button>
        </div>
      </template>
    </dialog>
    <div id="banner" role="status">{{ toast }}</div>
</template>

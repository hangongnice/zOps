<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import RIcon from './RIcon.vue'

defineProps<{ account: string; avatar?: string | null }>()
const emit = defineEmits<{ logout: [] }>()
const route = useRoute()
const options = [
  {key:'account',label:'账号安全',icon:'user-round'},
  {key:'appearance',label:'外观与动效',icon:'sliders-horizontal'},
]
const opened = ref(false)
const root = ref<HTMLElement>()
const trigger = ref<HTMLButtonElement>()
const list = ref<HTMLElement>()

function close(restore = false) {
  opened.value = false
  if (restore) void nextTick(() => trigger.value?.focus({preventScroll:true}))
}
function focus(index: number) {
  const items = list.value?.querySelectorAll<HTMLElement>('[role=menuitem]')
  if (items?.length) items[(index + items.length) % items.length]?.focus()
}
function show(index = 0) {
  opened.value = true
  void nextTick(() => focus(index))
}
function keys(e: KeyboardEvent) {
  if (e.key==='Tab') {
    close()
    return
  }
  if (e.key === 'Escape') {
    e.preventDefault()
    e.stopPropagation()
    close(true)
    return
  }
  if (!['Home','End','ArrowDown','ArrowUp'].includes(e.key)) return
  e.preventDefault()
  const items = Array.from(list.value?.querySelectorAll<HTMLElement>('[role=menuitem]') ?? [])
  const index = items.indexOf(e.target as HTMLElement)
  focus(e.key === 'Home' ? 0 : e.key === 'End' ? -1 : index + (e.key === 'ArrowDown' ? 1 : -1))
}
function outside(e: Event) {
  if (!root.value?.contains(e.target as Node)) close()
}
function listen(add: boolean) {
  for (const name of ['pointerdown','focusin']) {
    if (add) document.addEventListener(name, outside, true)
    else document.removeEventListener(name, outside, true)
  }
}
watch(opened, listen, {flush:'sync'})
watch(() => route.fullPath, () => close())
onBeforeUnmount(() => listen(false))
</script>
<template>
  <div ref="root" class="account-actions">
    <RouterLink class="rz-profile" :to="{name:'settings',query:{section:'account'}}" :aria-label="'个人设置 · '+account" title="账号安全" @click="close()">
      <img v-if="avatar" :src="avatar" alt=""><b v-else>{{ Array.from(account || '用')[0].toUpperCase() }}</b><span>{{account}}</span>
    </RouterLink>
    <button type="button" ref="trigger" class="account-trigger" aria-label="账号菜单" title="账号菜单" aria-haspopup="menu"
      :aria-expanded="opened" :aria-controls="opened?'account-links':undefined"
      @click="opened ? close() : show()" @keydown.down.prevent="show()" @keydown.up.prevent="show(-1)" @keydown.esc.stop="close(true)">
      <RIcon name="chevron-down" :size="15"/><RIcon name="circle-user-round" :size="19"/>
    </button>
    <Transition name="account-drop">
      <section v-if="opened" id="account-links" ref="list" class="account-links" role="menu" aria-label="账号操作" @keydown="keys">
        <div class="account-identity"><b>{{account}}</b></div>
        <RouterLink v-for="option in options"
          :key="option.key" :to="{name:'settings',query:{section:option.key}}" role="menuitem" tabindex="-1" @click="close()">
          <RIcon :name="option.icon" :size="16"/>{{option.label}}
        </RouterLink>
        <hr>
        <button type="button" role="menuitem" tabindex="-1" @click="close();emit('logout')"><RIcon name="log-out" :size="16"/>退出登录</button>
      </section>
    </Transition>
  </div>
</template>
<style scoped>
.account-actions{position:relative;display:flex;align-items:center;gap:4px;min-width:0}
.account-trigger{display:grid;place-items:center;width:36px;height:36px;padding:0;border:0;border-radius:8px;background:transparent;color:var(--text-muted);cursor:pointer}
.account-trigger .rz-i:last-child{display:none}
.account-trigger[aria-expanded=true],.account-trigger:hover{background:var(--bg-hover);color:var(--accent)}
.account-trigger[aria-expanded=true] .rz-i:first-child{transform:rotate(180deg)}
.account-links{position:absolute;top:calc(100% + 12px);right:0;z-index:150;width:min(212px,calc(100vw - 32px));border-radius:14px;padding:6px;background:var(--bg-card);border:1px solid var(--border);box-shadow:var(--ui-lift);transform-origin:right top;max-height:calc(100dvh - 84px);overflow-y:auto}
.account-identity{padding:8px 12px 12px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:13px;color:var(--text-muted)}
.account-identity b{font-weight:550}
.account-links [role=menuitem]{display:flex;width:100%;height:40px;gap:12px;align-items:center;padding:0 12px;border:none;border-radius:8px;background:transparent;color:var(--text);font:500 14px/1.4 var(--font-sans);text-decoration:none;cursor:pointer}
.account-links [role=menuitem]:is(:hover,:focus-visible){background:var(--bg-hover);color:var(--accent);outline-offset:-2px}
.account-links button[role=menuitem]:is(:hover,:focus-visible){color:var(--rz-red);background:var(--ui-danger)}
.account-links hr{margin:5px 6px;border:0;border-top:1px solid var(--border)}
.account-drop-enter-active,.account-drop-leave-active{transition:opacity .15s ease,transform .24s var(--ui-ease)}
.account-drop-leave-active{pointer-events:none;transition-duration:.12s}
.account-drop-enter-from,.account-drop-leave-to{opacity:0;transform:translateY(-5px) scale(.975)}
@media(max-width:900px){.account-actions{gap:1px}}
@media(max-width:760px){.account-actions .rz-profile{display:none}.account-trigger .rz-i:first-child{display:none}.account-trigger .rz-i:last-child{display:block}.account-links [role=menuitem]{height:44px}}
@media(pointer:coarse){.account-trigger{width:44px;height:44px}}
</style>

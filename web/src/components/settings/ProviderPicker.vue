<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onDeactivated, ref, useId, watch, type CSSProperties } from 'vue'
import { useModalFocus } from '@/composables/useModalFocus'
import RIcon from '@/ridge/RIcon.vue'
import './providerPicker.css'

// 可选厂商由服务器下发。图标和搜索别名不参与接口地址、密钥或模型的选择。
const icons = import.meta.glob<string>('@/assets/providers/*.svg', {
  query: '?url', eager: true, import: 'default',
})
const catalog: Record<string, [string, string, string]> = {
  deepseek: ['deepseek-color', '深度求索', 'deepseek'],
  openai: ['openai', '官方 API 平台', 'chatgpt gpt'],
  grok: ['grok', 'xAI 开发者 API', 'grok xai x.ai'],
  gemini: ['gemini-color', 'Google AI Studio', '谷歌 双子座'],
  bailian: ['bailian-color', '通义千问 · Qwen', '阿里云 aliyun alibaba dashscope'],
  mimo: ['xiaomimimo', 'Xiaomi MiMo 开放平台', '小米'],
  kimi: ['kimi-color', '月之暗面 · Moonshot AI', 'moonshot'],
  minimax: ['minimax-color', '稀宇科技', '海螺'],
  volcengine: ['volcengine-color', '豆包 · 火山引擎', '字节跳动 doubao ark'],
  zhipu: ['zhipu-color', '智谱开放平台', 'bigmodel'],
  'opencode-go': ['opencode', 'OpenCode 订阅', 'opencode go'],
  custom: ['', '手动填写接口地址', '自定义 openai 兼容 compatible 代理'],
}
type Item = {id: string; displayName: string; saved: boolean; unreadable: boolean; usable: boolean}
const props = defineProps<{
  modelValue: string
  providers: Item[]
  activeId?: string
  disabled: boolean
}>()
const emit = defineEmits<{ change: [provider: string] }>()
const trigger = ref<HTMLButtonElement | null>(null)
const panel = ref<HTMLElement | null>(null)
const search = ref<HTMLInputElement | null>(null)
const scroller = ref<HTMLElement | null>(null)
const menuId = useId()
const open = ref(false)
const query = ref('')
const savedOnly = ref(false)
const focused = ref(-1)
const mobile = ref(false)
const slim = ref(false)
const tight = ref(false)
const room = ref(0)
const up = ref(false)
const position = ref<CSSProperties>({})
const items = computed(() => props.providers.map(p => {
  const [file, description, aliases] = catalog[p.id] ?? ['', p.displayName, '']
  return { ...p, description, icon: icons['/src/assets/providers/' + file + '.svg'],
    terms: [p.id, p.displayName, description, aliases].join(' ').toLowerCase() }
}))
const selected = computed(() => items.value.find(p => p.id === props.modelValue))
const matches = computed(() => {
  const terms = query.value.trim().toLowerCase().split(/\s+/)
  const filtered = items.value.filter(p => (!savedOnly.value || p.saved) && terms.every(t => p.terms.includes(t)))
  return [...filtered.filter(p => p.id !== 'custom'), ...filtered.filter(p => p.id === 'custom')]
})
function close() { open.value = false }
function select(id: string) {
  if (props.disabled) return
  if (id !== props.modelValue) emit('change', id)
  close()
}
function reset() {
  query.value = ''
  savedOnly.value = false
  search.value?.focus({preventScroll:true})
}
function place() {
  const anchor = trigger.value, sheet = panel.value
  if (!anchor || !sheet || !open.value) return
  const r = anchor.getBoundingClientRect()
  const v = window.visualViewport
  const w = v?.width || window.innerWidth, h = v?.height || window.innerHeight
  const x = v?.offsetLeft || 0, y = v?.offsetTop || 0
  mobile.value = w < 660
  slim.value = mobile.value || r.width < 424
  tight.value = !mobile.value && r.width < 550
  const below = y + h - r.bottom - 20, above = r.top - y - 20
  up.value = !mobile.value && below < 310 && above > below + 60
  room.value = Math.max(100, up.value ? above : below)
  const width = Math.min(w - 20, r.width)
  const height = Math.min(h - 14, 770)
  position.value = mobile.value
    ? { width:w+'px', left:x+'px', top:y+h-height+'px', height:height+'px', maxHeight:height+'px' }
    : { width:width+'px', maxHeight:room.value+'px',
        left:Math.max(x+10, Math.min(r.left, x+w-width-10))+'px',
        top:up.value ? 'auto' : r.bottom+8+'px',
        bottom:up.value ? window.innerHeight-r.top+8+'px' : 'auto' }
}
function show(keyboard = false) {
  if (props.disabled || !items.value.length) return
  query.value = ''
  savedOnly.value = false
  focused.value = -1
  mobile.value = window.innerWidth < 660
  open.value = true
  nextTick(() => {
    place()
    if (keyboard || !mobile.value) nextTick(() => search.value?.focus({preventScroll:true}))
    panel.value?.querySelector('[aria-selected=true]')?.scrollIntoView?.({block:'nearest'})
  })
}
function move(index: number) {
  const size = matches.value.length
  if (!size) return
  focused.value = (index + size) % size
  const id = menuId + '-' + focused.value
  document.getElementById(id)?.scrollIntoView?.({ block:'nearest' })
}
function keys(e: KeyboardEvent) {
  if (e.isComposing) return
  const count = matches.value.length
  const i = focused.value
  const columns = slim.value ? 1 : 2
  if (e.key === 'Enter') {
    e.preventDefault()
    const option = i >= 0 ? matches.value[i] : matches.value.find(item => item.id === props.modelValue) ?? matches.value[0]
    if (option) select(option.id)
    return
  }
  if (!count) return
  if (e.key === 'ArrowDown') move(i < 0 || i === count-1 ? 0 : Math.min(i+columns,count-1))
  else if (e.key === 'ArrowUp') move(i <= 0 ? count-1 : Math.max(0,i-columns))
  else if (i >= 0 && e.key === 'ArrowRight') move(i+1)
  else if (i >= 0 && e.key === 'ArrowLeft') move(i-1)
  else return
  e.preventDefault()
}
useModalFocus(() => open.value, panel, close)
watch(matches, () => {
  focused.value = -1
  if (scroller.value) scroller.value.scrollTop = 0
})
watch(() => props.disabled, disabled => { if (disabled) close() })
watch(open, (visible, _, cleanup) => {
  if (!visible) return
  function outside(e: Event) {
    if (e.target instanceof Node && !trigger.value?.contains(e.target) && !panel.value?.contains(e.target)) close()
  }
  function scrolled(e: Event) {
    if (!mobile.value && e.target instanceof Node && !panel.value?.contains(e.target)) close()
  }
  const resize = typeof ResizeObserver === 'function' ? new ResizeObserver(place) : undefined
  if (trigger.value) resize?.observe(trigger.value)
  document.addEventListener('pointerdown',outside,true)
  window.addEventListener('resize',place)
  window.addEventListener('scroll',scrolled,true)
  window.visualViewport?.addEventListener('resize',place)
  window.visualViewport?.addEventListener('scroll',place)
  cleanup(() => {
    resize?.disconnect()
    document.removeEventListener('pointerdown',outside,true)
    window.removeEventListener('resize',place)
    window.removeEventListener('scroll',scrolled,true)
    window.visualViewport?.removeEventListener('resize',place)
    window.visualViewport?.removeEventListener('scroll',place)
  })
})
onBeforeUnmount(close)
onDeactivated(close)
</script>

<template>
  <button id="model-provider" ref="trigger" type="button" class="p-trigger" aria-haspopup="dialog"
    :aria-label="'模型厂商，' + (selected?.displayName || '请选择')" :aria-expanded="open"
    :aria-controls="open ? menuId : undefined" :disabled="disabled || !items.length"
    @click="open ? close() : show($event.detail === 0)" @keydown.down.prevent="show(true)">
    <span class="p-icon" :class="selected?.id" aria-hidden="true">
      <img v-if="selected?.icon" :src="selected.icon" alt=""><RIcon v-else name="link-2" :size="18"/>
    </span>
    <span class="p-title">{{ selected?.displayName || '请选择厂商' }}</span>
    <span class="p-save-info">{{ selected?.saved ? '已存密钥' : '' }}</span>
    <RIcon class="p-arr" name="chevron-down" :size="16"/>
  </button>
  <Teleport to="body">
    <div v-if="open && mobile" class="p-backdrop" aria-hidden="true" />
    <section v-if="open" :id="menuId" ref="panel" role="dialog" :aria-modal="mobile" tabindex="-1"
      aria-label="选择模型厂商" class="vendor-picker" :style="position"
      :class="{mobile, slim, tight, 'from-above':up, compact:!mobile && room<452, short:!mobile && room<415}">
      <div class="p-top"><b>模型厂商</b><button type="button" aria-label="关闭厂商选择" @click="close"><RIcon name="x"/></button></div>
      <div class="p-tools">
        <div class="p-searchbox">
          <RIcon name="search" :size="16"/>
          <input ref="search" v-model="query" type="search" role="combobox" autocomplete="off"
            :placeholder="slim || tight ? '搜索厂商或模型' : '搜索厂商或模型，例如 Gemini、千问'"
            aria-label="搜索厂商或模型" aria-autocomplete="list" aria-expanded="true"
            :aria-controls="menuId+'-list'" :aria-activedescendant="focused>=0 ? menuId+'-'+focused : undefined"
            @keydown="keys">
          <button v-if="query" type="button" class="p-clear" aria-label="清空搜索" @click="query='';search?.focus()"><RIcon name="x" :size="14"/></button>
        </div>
        <div role="group" class="p-filters" aria-label="筛选厂商">
          <button type="button" :aria-pressed="!savedOnly" @click="savedOnly=false;search?.focus()">全部</button>
          <button type="button" :aria-pressed="savedOnly" @click="savedOnly=true;search?.focus()">已存密钥</button>
        </div>
      </div>
      <div ref="scroller" class="p-body">
        <div :id="menuId+'-list'" class="p-grid" role="listbox" aria-label="可选厂商" @pointermove="focused=-1">
          <div v-for="(item,i) in matches" :id="menuId+'-'+i" :key="item.id" :data-provider="item.id"
            role="option" class="p-option" :class="{ hotkey:i===focused, 'p-manual':item.id==='custom' }"
            :aria-selected="item.id===modelValue" @mousedown.prevent @click="select(item.id)">
            <span class="p-icon" :class="item.id" aria-hidden="true">
              <img v-if="item.icon" :src="item.icon" alt=""><RIcon v-else name="link-2" :size="20"/>
            </span>
            <span class="p-info">
              <strong>{{ item.displayName }}</strong>
              <small v-if="item.unreadable" class="p-problem">密钥无法解密</small>
              <small v-else-if="item.id===activeId || item.saved" class="p-live"><i/>
                {{ [item.id===activeId ? '当前使用' : '',item.saved ? '已存密钥' : ''].filter(Boolean).join(' · ') }}
              </small>
              <small v-else>{{ !item.usable && item.id!=='custom' ? '未配置地址' : item.description }}</small>
            </span>
            <span v-if="item.id === modelValue || item.id === 'custom'" class="p-indicator" aria-hidden="true">
              <RIcon v-if="item.id===modelValue" name="check" :size="14"/>
              <RIcon v-else-if="item.id==='custom'" name="chevron-right" :size="16"/>
            </span>
          </div>
        </div>
        <div v-if="!matches.length" class="p-empty" role="status">没有匹配的厂商<button type="button" @click="reset">查看全部厂商</button></div>
      </div>
    </section>
  </Teleport>
</template>

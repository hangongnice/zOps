<script setup lang="ts">
import '@/styles/pages/panel.css'
/**
 * 模块内页签。
 *
 * <p>一张卡片里放一排页签按钮：每项 `min-width: 100px`、`border: 2px solid transparent`，
 * 选中项换成白底 + 主色 2px 描边 + 主色文字；未选中是透明底 + 常规文字色。
 *
 * <p>两种用法（页面不用改）：
 *   - 页内切状态：`:tabs` + `v-model`
 *   - 跨路由切页：`:tabs` + `:route-map`（key → 路由 name），用 RouterLink 跳转
 */
import { computed, nextTick, onMounted, onBeforeUnmount,ref,watch } from 'vue'
import { useRoute } from 'vue-router'
import type { ModuleTab } from './moduleTab'

const props = withDefaults(
  defineProps<{
    tabs: ModuleTab[]
    modelValue?: string
    routeMap?: Record<string, string>
    ariaLabel?: string
    vertical?: boolean
  }>(),
  { ariaLabel: '分区切换' },
)

const emit = defineEmits<{ (e: 'update:modelValue', v: string): void }>()

// 单测里挂载页面时不一定装了 router，拿不到 route 不能让整页崩掉。
let route: { name?: unknown } | undefined
try {
  route = useRoute()
} catch {
  route = undefined
}
const routeName = computed(() => String(route?.name ?? ''))

const active = computed(() => {
  if (!props.routeMap) return props.modelValue
  const hit = Object.entries(props.routeMap).find(([, name]) => name === routeName.value)
  return hit?.[0] ?? props.tabs[0]?.key ?? ''
})

const rail=ref<HTMLElement>()
let observer:ResizeObserver|undefined
let frame=0
function place(){
 const strip=rail.value
 if(!strip)return
 const target=strip.querySelector<HTMLElement>('.p-tab.is-on')
 if(!target||!target.offsetWidth){strip.classList.remove('has-marker');return}
 if(props.vertical){
    const y=target.offsetTop
    strip.style.setProperty('--marker-y',y+'px')
    strip.style.setProperty('--marker-height',target.offsetHeight+'px')
    strip.classList.add('has-marker')
    if(y<strip.scrollTop || y+target.offsetHeight>strip.scrollTop+strip.clientHeight)
      strip.scrollTop=Math.max(0,y-(strip.clientHeight-target.offsetHeight)/2)
    return
 }
 const x=target.getBoundingClientRect().left-strip.getBoundingClientRect().left+strip.scrollLeft
 strip.style.setProperty('--marker-x',x+'px')
 strip.style.setProperty('--marker-width',target.offsetWidth+'px')
 strip.classList.add('has-marker')
 if(x<strip.scrollLeft||x+target.offsetWidth>strip.scrollLeft+strip.clientWidth)
    strip.scrollLeft=Math.max(0,x+(target.offsetWidth-strip.clientWidth)/2)
}
function sync(){
 if(typeof requestAnimationFrame==='undefined')return
 if(frame)cancelAnimationFrame(frame)
 frame=requestAnimationFrame(()=>{frame=0;place()})
}
function arrow(e:KeyboardEvent){
 if(!(e.target as HTMLElement)?.classList?.contains('p-tab')||!rail.value)return
 const [prev,next]=props.vertical?['ArrowUp','ArrowDown']:['ArrowLeft','ArrowRight']
 if(![prev,next,'Home','End'].includes(e.key))return
 const items=Array.from(rail.value.querySelectorAll<HTMLElement>('.p-tab:not([disabled])'))
 const now=items.indexOf(e.target as HTMLElement)
 if(now<0)return
 e.preventDefault()
 const n=e.key==='Home'?0:e.key==='End'?items.length-1:(now+(e.key===prev?-1:1)+items.length)%items.length
 items[n]?.focus()
}
watch([active,()=>props.vertical,()=>props.tabs.map(tab=>[tab.key,tab.count,tab.label]).join('|')],()=>nextTick(sync))
onMounted(()=>{
 if(rail.value&&typeof ResizeObserver!=='undefined'){
  observer=new ResizeObserver(sync);observer.observe(rail.value)
  rail.value.querySelectorAll('.p-tab').forEach(el=>observer?.observe(el))
 }
 sync()
})
onBeforeUnmount(()=>{observer?.disconnect();if(frame)cancelAnimationFrame(frame)})

function pick(t: ModuleTab) {
  if (t.disabled || props.routeMap) return
  emit('update:modelValue', t.key)
}
</script>

<template>
  <component ref="rail" @keydown="arrow" :is="routeMap ? 'nav' : 'div'" class="p-tabs" :class="{ 'has-actions': !!$slots.actions }" :role="routeMap ? undefined : 'group'" :aria-label="ariaLabel">
    <template v-for="t in tabs" :key="t.key">
      <RouterLink
        v-if="routeMap && routeMap[t.key] && !t.disabled"
        :to="{ name: routeMap[t.key] }"
        class="p-tab"
        :class="{ 'is-on': active === t.key }"
        :aria-current="active === t.key ? 'page' : undefined"
      >
        <slot name="icon" :tab="t" />{{ t.label }}
        <span v-if="t.count" class="p-tab-count">{{ t.count }}</span>
      </RouterLink>
      <button
        v-else
        type="button"
        class="p-tab"
        :class="{ 'is-on': active === t.key, 'is-off': t.disabled }"
        :aria-pressed="active === t.key"
        :disabled="t.disabled"
        @click="pick(t)"
      >
        <slot name="icon" :tab="t" />{{ t.label }}
        <span v-if="t.count" class="p-tab-count">{{ t.count }}</span>
      </button>
    </template>
    <div v-if="$slots.actions" class="p-tabs-actions"><slot name="actions" /></div>
  </component>
</template>

<style scoped>
/* 页签条：白底浅边卡片 + 底部 2px 品牌蓝指示线，与全站一体式页头规范对齐 */
.p-tabs {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 20px;
  padding: 0 20px;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: var(--r-md, 6px);
  box-shadow: var(--shadow-card);
}

.p-tabs.has-actions {
  flex-wrap: wrap;
  overflow: visible;
}

.p-tabs-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
  padding: 6px 0;
}

.p-tab {
  box-sizing: border-box;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  flex: none;
  min-width: auto;
  height: 40px;
  padding: 0 4px;
  border: 0;
  border-bottom: 2px solid transparent;
  border-radius: 0;
  background: transparent;
  color: var(--text-muted);
  font-family: inherit;
  font-size: var(--fs-sm);
  font-weight: var(--fw-medium);
  line-height: 1;
  text-decoration: none;
  white-space: nowrap;
  cursor: pointer;
  transition:
    color var(--dur-fast) var(--ease-out),
    border-color var(--dur-fast) var(--ease-out);
}

.p-tab:hover:not(.is-on):not(.is-off) {
  background: transparent;
  color: var(--text);
}

.p-tab.is-on {
  border-bottom-color: var(--accent);
  background: transparent;
  color: var(--accent);
  font-weight: var(--fw-strong);
  box-shadow: none;
}

.p-tab:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -2px;
}

.p-tab.is-off {
  opacity: 0.5;
  cursor: not-allowed;
}

/* 条数角标：未选中中性柔和，选中时跟随品牌浅蓝 */
.p-tab-count {
  padding: 0 6px;
  border-radius: 999px;
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-size: 11px;
  font-weight: var(--fw-medium);
  font-variant-numeric: tabular-nums;
  line-height: 18px;
  transition: background-color var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

.p-tab.is-on .p-tab-count {
  background: var(--accent-soft);
  color: var(--accent);
}
</style>

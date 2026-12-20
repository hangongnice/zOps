<script setup lang="ts">
import { computed, ref, useId } from 'vue'
import { useAnchoredDialog, panelStyleOf } from '@/composables/useAnchoredDialog'
import { useTheme } from '@/composables/useTheme'
import RIcon from '@/ridge/RIcon.vue'
const props = defineProps<{ expanded?: boolean; skinPicker?: boolean }>()
const { currentTheme, themes, setTheme, currentSkin, skins, setSkin } = useTheme()
const options = computed(() => props.skinPicker ? skins : themes)
const current = computed(() => props.skinPicker ? currentSkin.value : currentTheme.value)
const label = computed(() => props.skinPicker ? '界面皮肤' : '界面主题')
const anchor = ref<HTMLElement | null>(null)
const panel = ref<HTMLElement | null>(null)
const { open, toggle, position } = useAnchoredDialog(anchor, panel)
const menuId = useId()
const menuStyle = computed(() => panelStyleOf(position))
const selected = computed(() => options.value.find(t => t.id === current.value)!)
function choose(id: string, event: MouseEvent) {
  open.value = false
  anchor.value?.querySelector('button')?.focus()
  if (props.skinPicker) setSkin(id, event)
  else setTheme(id, event)
}
</script>

<template>
  <div v-if="expanded" class="theme-grid" role="group" :aria-label="label">
    <button v-for="theme in options" :key="theme.id" class="theme-option" type="button"
      :aria-pressed="current === theme.id" @click="choose(theme.id, $event)">
      <span class="swatches" aria-hidden="true"><i v-for="color in theme.colors" :key="color" :style="{ background: color }" /></span>
      <strong>{{ theme.name }} <span v-if="current === theme.id" aria-hidden="true">✓</span></strong>
      <small>{{ theme.description }}</small>
    </button>
  </div>
  <div v-else ref="anchor" class="theme-select">
    <button class="theme-trigger" type="button" :class="{ 'skin-trigger': skinPicker }" :aria-label="'切换'+label" :title="'切换'+label+'，当前'+selected.name" aria-haspopup="menu" :aria-expanded="open" :aria-controls="open ? menuId : undefined" @click="toggle" @keydown.down.prevent="open = true">
      <RIcon v-if="skinPicker" name="swatch-book" :size="17" />
      <template v-else><span class="theme-label">主题</span><span class="current-swatch" :style="{ background: selected.colors[1] }" aria-hidden="true" /></template>
      <strong>{{ selected.name }}</strong><RIcon name="chevron-down" :size="14" class="chevron" :class="{ opened: open }" />
    </button>
    <Teleport to="body">
      <div v-if="open" :id="menuId" ref="panel" class="theme-menu" role="menu" :aria-label="'选择'+label" :style="menuStyle" @keydown.tab="open = false">
        <button v-for="theme in options" :key="theme.id" type="button" role="menuitem" class="theme-menu-item" :aria-current="current === theme.id ? 'true' : undefined" @click="choose(theme.id, $event)">
          <span class="swatches" aria-hidden="true"><i v-for="color in theme.colors" :key="color" :style="{ background: color }" /></span>
          <span class="theme-copy"><strong>{{ theme.name }}</strong><small>{{ theme.description }}</small></span>
          <span class="theme-check" aria-hidden="true">{{ current === theme.id ? '✓' : '' }}</span>
        </button>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.theme-select { min-width:0; }
.theme-select:has(.skin-trigger) { flex:none; }
.theme-trigger.skin-trigger { min-height:34px; padding:0 10px; gap:7px; color:var(--accent); background:var(--accent-soft); border:0; white-space:nowrap; }
.skin-trigger strong { font-size:13px; font-weight:570; }
.skin-trigger:hover,.skin-trigger[aria-expanded=true] { box-shadow:inset 0 0 0 1px var(--accent-border); }
@media(max-width:1280px) {
  .theme-trigger.skin-trigger { width:32px; padding:0; justify-content:center; }
  .skin-trigger strong,.skin-trigger .chevron { display:none; }
}
.theme-trigger { display:flex; align-items:center; gap:9px; width:100%; min-height:40px; padding:8px 12px; border:1px solid var(--border-strong); border-radius:var(--r-md); color:var(--text); background:var(--bg-card); font:inherit; font-size:var(--fs-xs); cursor:pointer; }
.theme-label { color:var(--text-muted); }.current-swatch { width:12px;height:12px;border-radius:50%; }.chevron { margin-left:auto; transition:transform var(--dur-fast); }.chevron.opened { transform:rotate(180deg); }
.theme-menu { position:fixed; z-index:3000; width:280px; box-sizing:border-box; padding:6px; background:var(--bg-card); color:var(--text); border:1px solid var(--border-strong); border-radius:var(--r-md); box-shadow:var(--shadow-lift); }
.theme-menu-item { display:flex;align-items:center;gap:12px;width:100%;padding:12px 10px;border:0;border-radius:var(--r-sm);background:transparent;color:var(--text);text-align:left;cursor:pointer;font:inherit; }
.theme-menu-item:hover,.theme-menu-item:focus-visible,.theme-menu-item[aria-current=true] { background:var(--accent-soft); }
.theme-menu-item:focus-visible { outline:2px solid var(--accent); outline-offset:-2px; }
.theme-copy {display:flex;flex-direction:column;gap:3px;}.theme-copy small {font-size: var(--fs-2xs);color:var(--text-muted);}.theme-check{margin-left:auto;color:var(--accent);}.theme-menu .swatches{gap:0;}.theme-menu .swatches i{width:15px;height:24px;border-radius:3px;margin-right:-3px;}
.theme-grid { display:grid; grid-template-columns:repeat(auto-fit,minmax(180px,1fr)); gap:12px; }
.theme-option { display:flex; flex-direction:column; gap:8px; text-align:left; color:var(--text); background:var(--bg-card); padding:16px; border:1px solid var(--border-strong); border-radius:var(--r-md); cursor:pointer; font:inherit; }
.theme-option[aria-pressed=true] { border-color:var(--accent); box-shadow:0 0 0 1px var(--accent); background:var(--accent-soft); }
.theme-option small { color:var(--text-muted); font-size:var(--fs-xs); }
.swatches { display:flex; gap:5px; }.swatches i { width:21px; height:21px; border-radius:50%; border:1px solid var(--border-strong); }
</style>

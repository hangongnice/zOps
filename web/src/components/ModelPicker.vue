<script setup lang="ts">
import { computed, ref, useId } from 'vue'
import RIcon from '@/ridge/RIcon.vue'
import { panelStyleOf, useAnchoredDialog } from '@/composables/useAnchoredDialog'
import type { DisplayMode } from '@/composables/useDiagnosePreferences'


/**
 * 会话框旁的模型切换器。
 *
 * <p>所有用户都可以切换模型，只写入自己的个人配置（后端 `/api/llm/my`），
 * 不影响其他用户。
 *
 * <p>`models` 为空时不展示任何选项（不假装有列表），只给一句提示。
 */
const props = defineProps<{
  model: string
  models: string[]
  loading?: boolean
  error?: string
  /** 当前思考强度档位下标与可选项（与会话框共用一份状态） */
  thinkingIndex: number
  thinkingOptions: ReadonlyArray<{ value: string; label: string }>
  /** 输出显示档位：简洁 / 标准 / 详细 */
  displayMode: DisplayMode
  /** 智能体团队协作开关的当前状态（由上层会话状态传入） */
  collaborationEnabled?: boolean
  /** 上层不允许切换时禁用开关（例如会话进行中） */
  collaborationDisabled?: boolean
}>()

const emit = defineEmits<{
  (e: 'retry'): void
  (e: 'pick', model: string): void
  (e: 'think', index: number): void
  (e: 'display', mode: DisplayMode): void
  (e: 'collaboration', enabled: boolean): void
}>()

const DISPLAY_MODES = [
  { value: 'compact', label: '简洁' },
  { value: 'standard', label: '标准' },
  { value: 'detailed', label: '详细' },
] as const

const thinkLabel = computed(
  () => props.thinkingOptions[props.thinkingIndex]?.label || '默认',
)
const rootRef = ref<HTMLElement | null>(null)
const panelRef = ref<HTMLElement | null>(null)
const { open, toggle, position } = useAnchoredDialog(rootRef, panelRef, {
  alignEndTo: () => rootRef.value?.closest('.cb-right') ?? rootRef.value,
  preferBelow: true,
})
const panelStyle = computed(() => panelStyleOf(position))

const label = computed(() => props.model || '选择模型')

const COLLAB_TIP = '由专家团协同分析复杂任务，可能增加 Token 消耗。'
const collabTipId = useId()

const hint = computed(() => {
  if (props.loading) return '正在获取可用模型…'
  if (props.error) return props.error
  if (!props.models.length) return '暂无可选模型，请前往模型设置配置连接'
  return '调整模型、思考强度和会话偏好'
})

function pick(m: string) {
  if (m === props.model) {
    open.value = false
    return
  }
  open.value = false
  emit('pick', m)
}

// 只上报意图，真实状态由上层业务决定；切换开关不关闭菜单。
function toggleCollaboration() {
  if (props.collaborationDisabled) return
  emit('collaboration', !props.collaborationEnabled)
}
const oneModel = computed(() => props.models.length === 1 && props.models[0] === props.model)
const progress = computed(() => props.thinkingIndex / Math.max(props.thinkingOptions.length - 1, 1))
</script>

<template>
  <span ref="rootRef" class="mpicker">
    <button class="model-tag" type="button" :title="hint" aria-haspopup="dialog" :aria-expanded="open"
      :aria-label="'模型与会话偏好，' + label + '，思考强度' + thinkLabel" @click="toggle">
      <RIcon name="layers" :size="16" />
      <span class="model-name">{{ label }}</span>
      <span class="intensity"><span v-if="thinkingOptions.length" class="level" aria-hidden="true"><i v-for="n in thinkingOptions.length" :key="n" :class="{lit:n <= thinkingIndex+1}" /></span>思考 · {{ thinkLabel }}</span>
      <RIcon name="chevron-down" class="twist" :size="14"/>
    </button>
    <Teleport to="body">
      <Transition name="preference">
        <section v-if="open" ref="panelRef" class="model-panel assistant-prefs" role="dialog" aria-label="模型与会话偏好" :style="panelStyle">
          <header>
            <span class="pref-symbol"><RIcon :name="oneModel ? 'layers' : 'sliders-horizontal'" :size="18"/></span>
            <div class="pref-head">
              <h2>{{ oneModel && !error && !loading ? label : '会话偏好' }}</h2>
              <span v-if="oneModel && !error && !loading">当前模型</span>
            </div>
            <button type="button" aria-label="关闭会话偏好" class="pref-x" @click="open=false"><RIcon name="x" :size="16"/></button>
          </header>
          <div v-if="loading || error || !oneModel" class="zone pick-zone">
            <h3>会话模型</h3>
            <p v-if="loading" role="status">{{ hint }}</p>
            <p v-else-if="error" role="alert">{{ error }} <button type="button" @click="emit('retry')">重试</button></p>
            <p v-else-if="!models.length" role="status">暂无可选模型。<RouterLink :to="{name:'model-settings'}">打开模型设置</RouterLink></p>
            <div v-else class="model-list">
              <button v-for="m in models" :key="m" type="button" class="model-option" :aria-pressed="m===model" @click="pick(m)">
                <RIcon name="layers" :size="15"/><span>{{ m }}</span><RIcon v-if="m===model" name="check" :size="16"/>
              </button>
            </div>
          </div>
          <div class="zone effort-area">
            <h3 class="effort-title">思考强度 <kbd>Ctrl + .</kbd></h3>
            <template v-if="thinkingOptions.length">
              <div class="effort-slider" :style="{ '--ratio':progress }">
                <div class="effort-track" aria-hidden="true">
                  <div class="effort-fill"/>
                  <i v-for="(option,i) in thinkingOptions" :key="option.value" :class="{passed:i<=thinkingIndex}" />
                  <span class="effort-handle"/>
                </div>
                <input type="range" min="0" :max="thinkingOptions.length-1" step="1" :value="thinkingIndex"
                  aria-label="思考强度" :aria-valuetext="thinkLabel" :disabled="thinkingOptions.length<2"
                  @input="emit('think',($event.target as HTMLInputElement).valueAsNumber)">
              </div>
              <div class="effort-labels">
                <button v-for="(option,i) in thinkingOptions" :key="option.value" type="button"
                  :aria-pressed="i===thinkingIndex" @click="emit('think',i)">{{option.label}}</button>
              </div>
            </template>
            <p v-else>当前模型使用默认强度</p>
          </div>
          <div class="zone display-zone">
            <h3>对话显示</h3>
            <div class="segments glide" role="group" aria-label="对话显示"
              :style="{'--columns':DISPLAY_MODES.length,'--chosen':DISPLAY_MODES.findIndex(d=>d.value===displayMode)}">
              <button v-for="d in DISPLAY_MODES" :key="d.value" type="button"
                :aria-pressed="d.value===displayMode" @click="emit('display',d.value)">{{d.label}}</button>
            </div>
          </div>
          <div class="zone collab-zone">
            <div class="collab-row">
              <span class="team-name">专家团协作</span>
              <button type="button" class="collab-help" tabindex="0" aria-label="智能体团队协作说明" :aria-describedby="collabTipId">
                <RIcon name="info" :size="14"/>
                <span :id="collabTipId" class="collab-tip" role="tooltip">{{ COLLAB_TIP }}</span>
              </button>
              <button type="button" role="switch" class="collab-switch" aria-label="启用智能体团队协作"
                :aria-checked="collaborationEnabled ? 'true':'false'" :disabled="collaborationDisabled"
                :aria-describedby="collabTipId+'-note'" @click="toggleCollaboration">
                <span class="collab-track" aria-hidden="true"><span class="collab-knob"/></span>
              </button>
            </div>
            <p :id="collabTipId+'-note'">{{ collaborationDisabled ? '当前会话暂时无法切换协作方式。' : '已有对话时，切换将另开会话并保留草稿。' }}</p>
          </div>
        </section>
      </Transition>
    </Teleport>
  </span>
</template>
<style scoped>
.mpicker,.model-tag,.intensity,.level { display:inline-flex; align-items:center; min-width:0 }
.model-tag { max-width:100%; cursor:pointer; gap:7px; color:var(--text); font:inherit; font-weight:550; padding:5px 8px; background:none; border:0 }
.model-tag>.rz-i:first-child{color:var(--accent)}
.model-name{white-space:nowrap;text-overflow:ellipsis;overflow:hidden;min-width:0}
.intensity{gap:6px;flex:none;white-space:nowrap;color:var(--text-secondary);font-size:12px;font-weight:500}
.level{gap:2px;height:14px;align-items:flex-end;margin:-2px 0 0 2px}
.level i{height:4px;width:2.5px;border-radius:4px;background:var(--border-strong)}
.level i:nth-child(2){height:7px}.level i:nth-child(3){height:10px}.level i:nth-child(4){height:13px}
.level .lit{background:var(--accent)}
.twist{color:var(--text-muted);transition:transform var(--dur-base) var(--ease-out)}
[aria-expanded=true] .twist{transform:rotate(180deg)}
section.assistant-prefs.model-panel{
  position:fixed; z-index:1200; box-sizing:border-box; width:min(336px,calc(100vw - 24px));
  color:var(--text);font:14px/1.48 var(--font-sans);border-radius:17px;background:var(--bg-card);
  border:1px solid var(--border);box-shadow:0 2px 5px rgba(var(--shadow-color),.045),0 14px 38px -8px rgba(var(--shadow-color),.19);
  padding:0 18px; animation:none
}
.assistant-prefs button {cursor:pointer; color:inherit; font:inherit; background:none;border:0; padding:0; border-radius:7px}
.assistant-prefs button:focus-visible,.model-tag:focus-visible {outline:2px solid var(--accent);outline-offset:2px}
.assistant-prefs button:disabled{opacity:.5;cursor:not-allowed}
.assistant-prefs header {display:flex;align-items:center;gap:10px;background:transparent; padding:15px 0;border-bottom:1px solid var(--border-faint);border-radius:0}
.pref-head {display:flex;align-items:center;gap:9px;min-width:0;flex:1}
.pref-head h2 {font-size:15px;font-weight:630;line-height:1.35;margin:0;letter-spacing:-.02em;overflow-wrap:anywhere}
.pref-head span {font-size:11.5px;color:var(--text-muted);white-space:nowrap}
.pref-symbol,.pref-x{display:grid;place-items:center;width:30px;height:30px;flex:none}
.pref-symbol{color:var(--accent);border-radius:9px;background:var(--accent-soft)}
.assistant-prefs .pref-x{color:var(--text-muted);margin-right:-5px}
.pref-x:hover,.model-option:hover{background:var(--bg-hover);color:var(--text)}
.zone{padding:14px 0}
.zone h3,.team-name{margin:0;font-size:13.5px;font-weight:600;display:flex;align-items:center}
.zone p{margin:4px 0 0;color:var(--text-muted);font-size:12px}
.pick-zone{border-bottom:1px solid var(--border-faint)}
.pick-zone p button{color:var(--accent)}
.model-list{margin:7px -6px 0;max-height:130px;overflow:auto}
.assistant-prefs .model-option{width:100%;display:flex;align-items:center;gap:9px;padding:8px 7px;text-align:left;font-size:13px}
.model-option span{flex:1;overflow-wrap:anywhere}
.assistant-prefs .model-option[aria-pressed=true]{color:var(--accent);background:var(--accent-soft)}
.effort-title kbd{margin-left:auto;font:500 11.5px/1.35 var(--font-sans);color:var(--text-muted);border-radius:5px;background:var(--bg-subtle);padding:2px 6px;border:1px solid var(--border-faint)}
.effort-area{padding-bottom:6px}
.effort-area {
  --knob:28px;
  --rail:color-mix(in srgb,var(--text) 10%,var(--bg-card));
  --progress-blue:#087fff;
}
[data-theme=night] .effort-area {
  --rail:var(--bg-inset);
  --progress-blue:#318dff;
}
.effort-slider {
  position:relative;
  display:flex;
  align-items:center;
  height:44px;
  margin-top:3px;
  border-radius:999px;
}
/* 原生 range 的有效行程是总宽减去一个滑块宽度，刻度和填充共用这段距离。 */
.effort-track {
  position:relative;
  display:flex;
  align-items:center;
  justify-content:space-between;
  flex:1;
  margin-inline:calc(var(--knob) / 2);
  height:24px;
  pointer-events:none;
}
.effort-track::before {
  content:"";
  position:absolute;
  inset:0 calc(var(--knob) / -2);
  border-radius:999px;
  background:var(--rail);
  box-shadow:inset 0 1px 2px rgb(0 0 0 / 6%);
}
.effort-fill {
  position:absolute;
  left:calc(var(--knob) / -2);
  width:calc(var(--ratio) * 100% + var(--knob) / 2);
  height:100%;
  border-radius:999px 0 0 999px;
  background:var(--progress-blue);
}
.effort-track i {
  position:relative;
  width:0;
  display:grid;
  place-content:center;
}
.effort-track i::after {
  content:"";
  border-radius:50%;
  width:5px;
  height:5px;
  background:color-mix(in srgb,var(--text) 32%,transparent);
}
.effort-track i.passed::after { background:rgb(255 255 255 / 42%); }
.effort-handle {
  position:absolute;
  left:calc(var(--ratio) * 100%);
  transform:translateX(-50%);
  width:var(--knob);
  height:var(--knob);
  border-radius:50%;
  background:#fff;
  box-shadow:0 0 0 1px rgb(0 0 0 / 6%),0 2px 5px rgb(0 0 0 / 18%);
}
.effort-slider input {
  cursor:pointer;
  position:absolute;
  inset:0;
  opacity:0;
  width:100%;
  height:100%;
  padding:0;
  border:0;
  margin:0;
  appearance:none;
  touch-action:pan-y;
}
.effort-slider input:disabled { cursor:default; }
.effort-slider input::-webkit-slider-thumb { appearance:none;width:var(--knob);height:var(--knob); }
.effort-slider input::-moz-range-thumb { border:none;width:var(--knob);height:var(--knob); }
.effort-slider:has(:focus-visible) .effort-track::before { outline:2px solid var(--accent);outline-offset:4px; }
@media (forced-colors:active) {
  .effort-track { visibility:hidden; }
  .effort-slider input { opacity:1;appearance:auto; }
  .effort-slider input::-webkit-slider-thumb { appearance:auto; }
}
.effort-labels{display:flex;justify-content:space-between;margin-top:-2px}
.effort-labels button{width:var(--knob);line-height:28px;color:var(--text-muted);font-size:12.5px}
.effort-labels button:hover{background:var(--bg-hover)}
.effort-labels button[aria-pressed=true],.segments button[aria-pressed=true]{font-weight:650;color:var(--accent)}
.display-zone{display:flex;justify-content:space-between;align-items:center;gap:8px;padding:9px 0 16px}
.display-zone .segments{flex:1;max-width:194px}
.collab-zone{border-top:1px solid var(--border-faint);padding:12px 0 17px}
.collab-row{display:flex;align-items:center;gap:3px}
.collab-row .collab-help{display:grid;place-items:center;width:23px;height:25px;color:var(--text-muted);position:relative}
.collab-tip{position:absolute;width:210px;max-width:calc(100vw - 75px);left:-60px;bottom:calc(100% + 6px);padding:9px 12px;color:var(--text);font-size:12px;text-align:left;line-height:1.55;opacity:0;pointer-events:none;background:var(--bg-card);box-shadow:var(--shadow-lift);border:1px solid var(--border);border-radius:10px}
.collab-help:hover .collab-tip,.collab-help:focus .collab-tip{opacity:1}
.collab-row button.collab-switch{margin-left:auto;display:grid;place-items:center;height:32px;padding:0}
.collab-track,.collab-knob{display:block;border-radius:99px;box-sizing:border-box}
.collab-track{background:var(--border-strong);width:34px;height:20px;padding:3px}
.collab-knob{width:14px;height:14px;background:var(--brand-on);box-shadow:0 1px 3px rgba(var(--shadow-color),.18)}
[aria-checked=true] .collab-track {background:var(--accent)}
[aria-checked=true] .collab-knob{transform:translateX(14px)}
.collab-zone p{margin-top:1px}
@media(max-width:360px){.pref-head span{display:none}.display-zone{flex-wrap:wrap}.display-zone .segments{flex-basis:100%;max-width:100%}}
[data-motion=comfort] .effort-fill,[data-motion=comfort] .effort-handle,[data-motion=comfort] .collab-knob,[data-motion=comfort] .collab-track,[data-motion=comfort] .level i{transition:width var(--dur-base) var(--ease-out),left var(--dur-base) var(--ease-out),transform var(--dur-base) var(--ease-out),background var(--dur-fast)}
[data-motion=comfort] .preference-enter-active {transition:opacity var(--dur-fast),transform var(--dur-base) var(--ease-return)}
[data-motion=comfort] .preference-leave-active {transition:opacity 115ms,transform 135ms var(--ease-away)}
[data-motion=comfort] .effort-slider:has(input:active) :is(.effort-fill,.effort-handle) {transition-duration:55ms}
[data-motion=comfort] .effort-slider:has(input:enabled:active) .effort-handle {transform:translateX(-50%) scale(1.07)}
[data-motion=comfort] .preference-enter-from,[data-motion=comfort] .preference-leave-to{opacity:0;transform:scale(.975)}
.preference-leave-active{pointer-events:none}
</style>

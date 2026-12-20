<script setup lang="ts">
import { computed, inject, nextTick, ref, useId, watch, type CSSProperties } from 'vue'
import { useRouter } from 'vue-router'
import ContextMeter from '@/components/ContextMeter.vue'
import VoiceInput from './VoiceInput.vue'
import UploadTray from '@/components/leibox/upload-tile/UploadTray.vue'
import ModelPicker from '@/components/ModelPicker.vue'
import PermissionModePicker from '@/components/PermissionModePicker.vue'
import ExpertBadge from '@/components/ExpertBadge.vue'
import { DIAGNOSE_CTX } from '@/composables/diagnoseContext'
import { shouldSendOnEnter } from '@/utils/composerKey'

const props = defineProps<{
  /** hero = 空状态首屏（输入框更高、有增强按钮）；chat = 消息流底部 */
  mode: 'hero' | 'chat'
  materialOnly?: boolean
}>()

const router = useRouter()
const searchSettingsHref = router.resolve({ name: 'model-settings', query: { tab: 'model' }, hash: '#web-search' }).href
const searchHelpId = useId()
const searchHelpOpen = ref(false)
const searchTrigger = ref<HTMLButtonElement | null>(null)
const searchFlyout = ref<HTMLElement | null>(null)
const voiceSettingsHref = router.resolve({ name: 'model-settings', query: { tab: 'voice' } }).href
const ctx = inject(DIAGNOSE_CTX)
if (!ctx) {
  throw new Error('DiagnoseComposer 必须在 DiagnoseView 内使用')
}

const {
  input,
  attachments,
  hasTarget,
  slashOpen,
  slashItems,
  displayMode,
  currentScene,
  pickScene,
  approvalMode,
  permissionModes,
  fullAutoAccess,
  currentModel,
  modelList,
  modelListLoading,
  modelLoadError,
  modelIssue,
  loadModelSettings,
  speechEnabled, speechScope, searchEnabled, searchSaving, searchBlockedReason, toggleSearch,
  showPlusMenu,
  menuSection,
  expertQuery,
  expertResults,
  summonedExpert,
  collabMode,
  collaborationChanging,
  setCollaboration,
  liveUsage,
  enhancing,
  enhancedOriginal,
  running,
  sessionLoading,
  sendBusy,
  stopping,
  inputRef,
  removeAttachment,
  onComposerInput,
  onComposerKeydown,
  pickSlash,
  setDisplayMode,
  pickPermissionMode,
  pickModel,
  pickFile,
  addFiles,
  summonExpert,
  goExperts,
  clearSummon,
  enhance,
  undoEnhance,
  send,
  stopRun,
  thinkingIndex,
  thinkingOptions,
  setThinkingIndex,
} = ctx
const voiceBusy = ref(false)
const composerDragDepth = ref(0)
const composerDropActive = computed(() => !props.materialOnly && hasTarget.value && composerDragDepth.value > 0)

function hasDraggedFiles(event: DragEvent): boolean {
  const types = event.dataTransfer?.types
  if (!types) return false
  return Array.from(types).includes('Files')
}

function onComposerDragEnter(event: DragEvent) {
  if (props.materialOnly || !hasTarget.value || !hasDraggedFiles(event)) return
  event.preventDefault()
  composerDragDepth.value += 1
}

function onComposerDragOver(event: DragEvent) {
  if (props.materialOnly || !hasTarget.value || !hasDraggedFiles(event)) return
  event.preventDefault()
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'copy'
}

function onComposerDragLeave(event: DragEvent) {
  if (composerDragDepth.value <= 0) return
  event.preventDefault()
  composerDragDepth.value = Math.max(0, composerDragDepth.value - 1)
}

function onComposerDrop(event: DragEvent) {
  composerDragDepth.value = 0
  if (props.materialOnly || !hasTarget.value) return
  const files = event.dataTransfer?.files
  if (!files?.length) return
  event.preventDefault()
  event.stopPropagation()
  void addFiles(files)
}

function onComposerPaste(event: ClipboardEvent) {
  if (props.materialOnly || !hasTarget.value) return
  const files = event.clipboardData?.files
  if (!files?.length) return
  event.preventDefault()
  void addFiles(files)
}

function composerKeydown(event: KeyboardEvent) {
  if ((voiceBusy.value || stopping.value) && shouldSendOnEnter(event)) { event.preventDefault(); return }
  onComposerKeydown(event)
}

async function openSearchHelp() {
  searchHelpOpen.value = true
  await nextTick()
  const flyout = searchFlyout.value
  const trigger = searchTrigger.value
  if (!flyout || !trigger) return
  const anchor = trigger.getBoundingClientRect()
  const width = flyout.offsetWidth
  const left = Math.max(8, Math.min(anchor.left + (anchor.width - width) / 2, document.documentElement.clientWidth - width - 8))
  flyout.style.left = (left - anchor.left) + 'px'
}

function leaveSearchHelp(event: FocusEvent) {
  if (!(event.currentTarget as HTMLElement).contains(event.relatedTarget as Node | null)) searchHelpOpen.value = false
}

function dismissSearchHelp() {
  searchTrigger.value?.focus({ preventScroll: true })
  searchHelpOpen.value = false
}

/** 模板 ref 写入页面提供的 ref，主文件靠它自动聚焦输入框。 */
function setInputRef(el: unknown) {
  inputRef.value = (el as HTMLTextAreaElement | null) ?? null
}

const placeholder = computed(() => {
  if (props.materialOnly) return '输入问题或补充说明…'
  if (!hasTarget.value) return '请先选择目标主机'
  if (props.mode === 'hero') return currentScene.value === 'DEPLOY'
    ? '填写部署目标、版本和验收要求'
    : '描述故障，或拖入日志和配置文件'
  if (currentScene.value === 'DEPLOY') return running.value ? '补充要求，将在当前步骤后生效…' : '输入发布指令或补充要求…'
  return running.value ? '补充信息，将在当前步骤后生效…' : '输入后续问题，或拖入日志文件…'
})

const selectedExpert = computed(() => summonedExpert.value || (collabMode.value === 'PANEL' ? '专家团' : ''))
const expertMenuId = `expert-menu-${useId()}`
const expertButton = ref<HTMLButtonElement | null>(null)
const expertPanel = ref<HTMLElement | null>(null)
const expertPosition = ref<CSSProperties>({ visibility: 'hidden' })
const expertOpen = computed(() => showPlusMenu.value && menuSection.value === 'expert')

function placeExpertPanel() {
  const panel = expertPanel.value
  const button = expertButton.value
  if (!panel || !button || !expertOpen.value) return
  const viewport = window.visualViewport
  const x = viewport?.offsetLeft || 0
  const y = viewport?.offsetTop || 0
  const width = viewport?.width || window.innerWidth
  const height = viewport?.height || window.innerHeight
  const page = button.closest('.page')?.getBoundingClientRect()
  const leftEdge = Math.max(x + 12, page?.width ? page.left + 8 : x + 12)
  const rightEdge = Math.min(x + width - 12, page?.width ? page.right - 8 : x + width - 12)
  const topEdge = Math.max(y + 12, page?.height ? page.top + 8 : y + 12)
  const bottomEdge = Math.min(y + height - 12, page?.height ? page.bottom - 8 : y + height - 12)
  const panelWidth = Math.max(0, Math.min(280, rightEdge - leftEdge))
  const maxHeight = Math.max(0, Math.min(360, bottomEdge - topEdge))
  panel.style.width = `${panelWidth}px`
  panel.style.minWidth = '0px'
  panel.style.maxHeight = `${maxHeight}px`
  const anchor = button.getBoundingClientRect()
  const parent = button.parentElement!.getBoundingClientRect()
  const panelHeight = Math.min(panel.offsetHeight, maxHeight)
  const left = Math.max(leftEdge, Math.min(anchor.left, rightEdge - panelWidth))
  const preferredTop = anchor.top - panelHeight - 6 >= topEdge
    ? anchor.top - panelHeight - 6
    : anchor.bottom + 6
  const top = Math.max(topEdge, Math.min(preferredTop, bottomEdge - panelHeight))
  expertPosition.value = { visibility: 'visible', left: `${left - parent.left}px`, top: `${top - parent.top}px`,
    width: `${panelWidth}px`, minWidth: '0px', maxHeight: `${maxHeight}px` }
}

watch(expertOpen, async (opened, _previous, onCleanup) => {
  let current = true
  let frame: number | undefined
  const reposition = (event: Event) => {
    if (event.target instanceof Node && expertPanel.value?.contains(event.target)) return
    if (frame !== undefined) cancelAnimationFrame(frame)
    frame = requestAnimationFrame(() => { frame = undefined; placeExpertPanel() })
  }
  onCleanup(() => {
    current = false
    if (frame !== undefined) cancelAnimationFrame(frame)
    window.removeEventListener('resize', reposition)
    window.removeEventListener('scroll', reposition, true)
    window.visualViewport?.removeEventListener('resize', reposition)
    window.visualViewport?.removeEventListener('scroll', reposition)
  })
  expertPosition.value = { visibility: 'hidden' }
  if (!opened) return
  await nextTick()
  if (!current || !expertPanel.value) return
  placeExpertPanel()
  window.addEventListener('resize', reposition)
  window.addEventListener('scroll', reposition, { capture: true, passive: true })
  window.visualViewport?.addEventListener('resize', reposition)
  window.visualViewport?.addEventListener('scroll', reposition)
}, { flush: 'post' })
watch(expertResults, async () => { await nextTick(); placeExpertPanel() })

function closeExpertMenu() {
  showPlusMenu.value = false
  menuSection.value = null
}

function toggleExpertMenu() {
  if (expertOpen.value) {
    closeExpertMenu()
  } else {
    showPlusMenu.value = true
    menuSection.value = 'expert'
  }
}

async function openExpertWithKeyboard(event: KeyboardEvent) {
  event.preventDefault()
  showPlusMenu.value = true
  menuSection.value = 'expert'
  await nextTick()
  expertPanel.value?.querySelector<HTMLInputElement>('input')?.focus()
}

function onExpertPanelKeydown(event: KeyboardEvent) {
  if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return
  const controls = [...(expertPanel.value?.querySelectorAll<HTMLElement>('input, button:not(:disabled)') || [])]
  if (!controls.length) return
  const index = controls.indexOf(event.target as HTMLElement)
  const next = event.key === 'ArrowDown' ? Math.min(index + 1, controls.length - 1) : Math.max(index - 1, 0)
  event.preventDefault()
  controls[next]?.focus()
}

async function closeMenuFromKeyboard(event: KeyboardEvent) {
  event.preventDefault()
  event.stopPropagation()
  closeExpertMenu()
  await nextTick()
  expertButton.value?.focus()
}

</script>

<template>
  <div
    class="composer diagnose-composer"
    :class="[`composer--${mode}`, { 'can-deploy': currentScene === 'DEPLOY' && !materialOnly, disabled: !hasTarget, 'is-voice-busy': voiceBusy, 'is-drop-over': composerDropActive }]"
    @dragenter="onComposerDragEnter"
    @dragover="onComposerDragOver"
    @dragleave="onComposerDragLeave"
    @drop="onComposerDrop"
  >
    <Transition name="composer-drop">
      <div v-if="composerDropActive" class="composer-drop-hint" aria-live="polite">
        <span class="drop-badge-ico" aria-hidden="true">
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round">
            <path d="M12 16V4m0 0-4 4m4-4 4 4" />
            <path d="M4 16v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2" />
          </svg>
        </span>
        <strong>松开鼠标添加附件</strong>
        <span>支持日志、配置、代码、文档及图片</span>
      </div>
    </Transition>
    <UploadTray :files="attachments" @remove="removeAttachment" />
    <div v-if="modelIssue" class="model-readiness" role="status">
      <span>{{ modelIssue }}</span>
      <button type="button" class="sk-btn sk-btn-quiet" @click="router.push({ name: 'model-settings' })">配置模型</button>
    </div>
    <textarea
      :ref="setInputRef"
      v-model="input"
      class="composer-input"
      :rows="mode === 'hero' ? 2 : 1"
      :placeholder="placeholder"
      :aria-label="materialOnly ? '输入问题或补充说明' : '描述问题或部署需求'"
      :disabled="!hasTarget"
      @input="!materialOnly && onComposerInput()"
      @paste="onComposerPaste"
      @keydown.esc="slashOpen = false"
      @keydown.enter.exact="composerKeydown"
    />
    <div v-if="!materialOnly && slashOpen && slashItems.length" class="slash-panel">
      <div class="slash-head">快捷指令</div>
      <button
        v-for="s in slashItems"
        :key="s.label"
        class="slash-item"
        @click="pickSlash(s)"
      >
        <span class="slash-title">{{ s.label }}</span>
        <span class="slash-desc">{{ s.prompt }}</span>
      </button>
    </div>
    <div class="composer-bar">
      <div class="cb-left">
        <span v-if="materialOnly" class="material-mode">
          <svg viewBox="0 0 16 16" width="13" height="13" fill="none" stroke="currentColor" stroke-width="1.6" aria-hidden="true">
            <path d="M4 2.5h5.2L12.5 5.8V13a.8.8 0 0 1-.8.8H4a.8.8 0 0 1-.8-.8V3.3a.8.8 0 0 1 .8-.8z" />
            <path d="M9 2.5V6h3.5" />
          </svg>
          只读解读
        </span>
        <template v-else>
          <button
            type="button"
            class="composer-tool attach-trigger"
            aria-label="添加附件"
            title="添加附件（支持日志、配置、代码、文档及图片）"
            @click="pickFile"
          >
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M21 12.5l-8.5 8.5a5 5 0 0 1-7-7L14 5.5a3.5 3.5 0 0 1 5 5L10.5 19" />
            </svg>
            <span>附件</span>
          </button>
          <div class="expert-wrap" :class="{ chosen: selectedExpert }">
            <button
              ref="expertButton"
              type="button"
              class="composer-tool expert-trigger"
              :class="{ on: expertOpen || !!summonedExpert || collabMode === 'PANEL' }"
               :title="selectedExpert ? '切换专家 · ' + selectedExpert : '切换运维专家或专家团'"
              :aria-label="selectedExpert ? '切换专家，当前为' + selectedExpert : '选择专家'"
              aria-haspopup="dialog"
              :aria-expanded="expertOpen"
              :aria-controls="expertMenuId"
              @click="toggleExpertMenu"
              @keydown.down="openExpertWithKeyboard"
              @keydown.esc="closeMenuFromKeyboard"
            >
              <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <circle cx="12" cy="8" r="3.5" />
                <path d="M5 20a7 7 0 0 1 14 0" />
              </svg>
              <span class="chip-text">{{ selectedExpert || '专家' }}</span>
              <svg class="trigger-caret" :class="{ open: expertOpen }" viewBox="0 0 16 16" width="12" height="12" fill="none" stroke="currentColor" stroke-width="1.6" aria-hidden="true">
                <path d="m4 6 4 4 4-4" />
              </svg>
            </button>
            <button v-if="selectedExpert" class="expert-chip" type="button"
              :aria-label="'取消已选择的' + selectedExpert" :title="'取消选择 · ' + selectedExpert"
              @click="clearSummon(); expertButton?.focus()">
              <svg aria-hidden="true" width="13" height="13" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"><path d="m4 4 8 8M4 12l8-8"/></svg>
            </button>
            <div v-if="expertOpen" class="plus-mask" @click="closeExpertMenu" />
            <div
              v-if="expertOpen"
              :id="expertMenuId"
              ref="expertPanel"
              class="sub-menu expert-panel"
              :style="expertPosition"
              @keydown.esc="closeMenuFromKeyboard"
              @keydown="onExpertPanelKeydown"
            >
              <input
                v-model="expertQuery"
                class="expert-search"
                placeholder="搜索专家"
              />
              <p v-if="collabMode !== 'PANEL'" class="expert-note">选择专家会启用协作。在已有对话中选择会另开会话。</p>
              <p v-else-if="currentScene !== 'DEPLOY' && expertResults.some(r => r.taskMode === 'DEPLOY')" class="expert-note">选择部署专家会切换到部署模式，已有对话将另开会话。</p>
              <div class="expert-list">
                <button
                  v-for="r in expertResults"
                  :key="r.key"
                  class="expert-item"
                  :title="r.name"
                  @click="summonExpert(r)"
                >
                  <ExpertBadge :name="r.key" :color="r.color" :size="28" />
                  <span class="expert-name">{{ r.name }}</span>
                  <span v-if="r.taskMode === 'DEPLOY'" class="expert-mode">{{ r.canLead === false ? '部署评审' : currentScene === 'DEPLOY' ? '部署' : '切换到部署' }}</span>
                  <span v-if="summonedExpert === r.name" class="expert-check">✓</span>
                </button>
                <div v-if="!expertResults.length" class="expert-empty">暂无匹配的专家</div>
              </div>
              <button class="sub-item" @click="goExperts">
                <span>查看专家与专家团</span>
                <span class="sub-hint">→</span>
              </button>
            </div>
          </div>
          <span class="tool-divider" aria-hidden="true"></span>
        </template>

          <PermissionModePicker
            v-if="!materialOnly"
            class="execution-mode"
            :model-value="approvalMode"
            :modes="permissionModes"
            :full-auto-access="fullAutoAccess"
            :locked="currentScene === 'DIAGNOSE'"
            @pick="pickPermissionMode"
            @locked-click="pickScene('DEPLOY')"
            @diagnose="pickScene('DIAGNOSE')"
          />

        <span v-if="!materialOnly" class="search-control" @mouseenter="openSearchHelp" @mouseleave="searchHelpOpen = false"
          @focusin="openSearchHelp" @focusout="leaveSearchHelp" @keydown.esc.stop.prevent="dismissSearchHelp">
          <button ref="searchTrigger" type="button" class="search-chip" aria-label="智能搜索" :aria-pressed="searchEnabled"
            :aria-disabled="!!searchBlockedReason || searchSaving || modelListLoading"
            :aria-controls="searchHelpOpen ? searchHelpId : undefined" :aria-expanded="searchHelpOpen"
            :aria-describedby="searchHelpOpen && searchBlockedReason ? searchHelpId + '-reason' : undefined"
            @click="openSearchHelp(); toggleSearch()">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65" aria-hidden="true"><circle cx="12" cy="12" r="9"/><ellipse cx="12" cy="12" rx="4" ry="9"/><path d="M3 12h18"/></svg>
            <span><span class="search-full">智能</span>搜索</span>
          </button>
          <span v-if="searchHelpOpen" :id="searchHelpId" ref="searchFlyout" class="search-flyout">
            <span class="search-help">
              <span v-if="searchBlockedReason" :id="searchHelpId + '-reason'">{{ searchBlockedReason }}</span>
              <a :href="searchSettingsHref" target="_blank" rel="noopener" aria-label="前往模型设置（新标签页）">
                前往模型设置 <span aria-hidden="true">↗</span>
              </a>
            </span>
          </span>
        </span>
        <ContextMeter :usage="liveUsage" />
      </div>
      <div class="cb-right" :class="{ 'is-running': mode === 'chat' && running }">
        <ModelPicker
          :model="currentModel"
          :models="modelList"
          :loading="modelListLoading"
          :error="modelLoadError"
          @retry="loadModelSettings"
          :thinking-index="thinkingIndex"
          :thinking-options="thinkingOptions"
          :display-mode="displayMode"
          :collaboration-enabled="collabMode === 'PANEL'"
          :collaboration-disabled="materialOnly || running || collaborationChanging || voiceBusy || sessionLoading"
          @pick="pickModel"
          @think="setThinkingIndex"
          @display="setDisplayMode"
          @collaboration="setCollaboration"
        />

        <button
          v-if="!materialOnly && mode === 'hero'"
          class="ic-btn enhance-action"
          :class="{ on: enhancing }"
          :disabled="enhancing || !input.trim() || voiceBusy || stopping"
          aria-label="润色问题描述"
          title="润色问题描述"
          @click="enhance"
        >
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"
            stroke-linecap="round" stroke-linejoin="round">
            <path d="M12 3l1.8 4.7 4.7 1.8-4.7 1.8L12 16l-1.8-4.7L5.5 9.5l4.7-1.8L12 3z" />
            <path d="M18.5 15.5l.9 2.1 2.1.9-2.1.9-.9 2.1-.9-2.1-2.1-.9 2.1-.9.9-2.1z" />
          </svg>
        </button>
        <button
          v-if="!materialOnly && mode === 'hero' && enhancedOriginal !== null"
          class="undo-enhance"
          title="撤销增强，恢复成原来的描述"
          @click="undoEnhance"
        >
          撤销
        </button>
        <button
          v-if="mode === 'chat' && running"
          class="stop-btn"
          :disabled="stopping || sessionLoading"
          :aria-label="stopping ? '正在停止当前任务' : '停止当前任务'"
          :aria-busy="stopping"
          title="中止当前模型请求与任务"
          @click="stopRun"
        >
          <span class="stop-label">{{ stopping ? '正在停止…' : '停止' }}</span>
        </button>
        <VoiceInput :key="speechScope" :enabled="speechEnabled && hasTarget" :settings-href="voiceSettingsHref"
          :loading="(modelListLoading && !speechEnabled) || (speechEnabled && !hasTarget)"
          @active="voiceBusy = $event"
          @transcript="text => { input += (input && !/\s$/.test(input) ? ' ' : '') + text }" />
        <button
          class="send-btn"
          aria-label="发送消息"
          :disabled="!hasTarget || !input.trim() || voiceBusy || stopping || sendBusy || modelListLoading || !!modelIssue"
          :title="'Enter 发送，Shift + Enter 换行'"
          @click="send()"
        >
          <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor"
            stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M12 19V5m-6 6 6-6 6 6" />
          </svg>
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.model-readiness { display:flex; align-items:center; justify-content:space-between; flex-wrap:wrap; gap:8px; margin:10px 14px 0; padding:8px 10px; border:1px solid var(--border); border-radius:6px; background:var(--bg-subtle); color:var(--text-muted); font-size:13px; }
.material-mode {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 10px;
  border-radius: 999px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 12px;
  font-weight: 600;
}
.composer-tool {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  height: 30px;
  padding: 0 10px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
  color: var(--text);
  font: inherit;
  font-size: var(--fs-xs);
  font-weight: 500;
  line-height: 1;
  cursor: pointer;
  white-space: nowrap;
  transition: background var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}
.composer-tool:hover {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}
.composer-tool.on {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}
.composer-tool:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 1px;
}
.trigger-caret {
  color: var(--text-faint);
  transition: transform var(--dur-fast) var(--ease-out);
}
.trigger-caret.open {
  transform: rotate(180deg);
  color: var(--accent);
}
.slash-panel {
  position: absolute;
  z-index: 6;
  left: 0;
  right: 0;
  max-height: min(250px, 35vh);
  overflow-y: auto;
  padding: 6px;
  border: 1px solid var(--card-border);
  border-radius: 12px;
  background: var(--bg-card);
  box-shadow: var(--shadow-lift);
}
.composer--hero .slash-panel { top: calc(100% + 4px); }
.composer--chat .slash-panel { bottom: calc(100% + 4px); }

.composer-drop-hint {
  position: absolute;
  inset: 6px;
  z-index: 12;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  border-radius: 15px;
  border: 2px dashed var(--accent);
  background: color-mix(in srgb, var(--bg-card) 92%, var(--accent-soft));
  backdrop-filter: blur(6px);
  color: var(--accent);
  pointer-events: none;
}
.composer-drop-hint strong {
  font-size: 14px;
  font-weight: 700;
}
.composer-drop-hint span {
  font-size: 12px;
  color: var(--text-muted);
}
.drop-badge-ico {
  display: grid;
  place-items: center;
  width: 34px;
  height: 34px;
  border-radius: 10px;
  background: var(--accent-soft);
  color: var(--accent);
  animation: composerDropFloat 1.1s ease-in-out infinite;
}
@keyframes composerDropFloat {
  0%, 100% { transform: translateY(0); }
  50% { transform: translateY(-4px); }
}
.composer-drop-enter-active,
.composer-drop-leave-active {
  transition: opacity 180ms ease, transform 180ms cubic-bezier(0.22, 1, 0.36, 1);
}
.composer-drop-enter-from,
.composer-drop-leave-to {
  opacity: 0;
  transform: scale(0.97);
}

.slash-head {
  padding: 6px 8px;
  font-size: var(--fs-3xs);
  color: var(--text-muted);
}

.slash-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
  width: 100%;
  padding: 8px 10px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--text);
  font-family: inherit;
  text-align: left;
  cursor: pointer;
}

.slash-item:hover {
  background: var(--bg-hover);
}

.slash-title {
  font-size: 13px;
  font-weight: 500;
}

.slash-desc {
  font-size: var(--fs-2xs);
  color: var(--text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.expert-wrap { position:relative;flex:none;display:inline-flex; align-items:center; max-width:100%; }
.chip-text { overflow:hidden; text-overflow:ellipsis; min-width:0; max-width:min(14em,40vw); }
.expert-wrap.chosen { border-radius:9px; color:var(--accent); background:var(--accent-soft); box-shadow:inset 0 0 0 1px var(--accent-border); }
.chosen .expert-trigger { border:0; color:inherit; background:transparent; min-width:0; padding-inline:10px 7px; }
.chosen .expert-trigger:hover, .expert-chip:hover { background:color-mix(in srgb,var(--accent) 9%,transparent) }
.chosen .expert-trigger svg { flex:none }
.expert-chip {
 display:grid;place-items:center;position:relative;padding:0;flex:none;border:0;background:transparent;
 color:inherit;width:29px;height:32px;border-radius:0 9px 9px 0;cursor:pointer
}
.expert-chip::before { content:'';position:absolute;left:0;height:14px;width:1px;background:var(--accent-border) }
.expert-chip:focus-visible { outline:2px solid var(--accent);outline-offset:2px }
@container (max-width: 530px) {
 .chip-text { max-width:10em }
 .cb-left { gap:6px }
 .cb-right { margin-top:2px }
}

.plus-mask {
  position: fixed;
  inset: 0;
  z-index: 40;
}

.sub-menu {
  position: absolute;
  left: calc(100% + 6px);
  top: 0;
  z-index: 42;
  min-width: 220px;
  max-height: min(360px, 60vh);
  overflow: auto;
  box-sizing: border-box;
  padding: 8px;
  border: 1px solid var(--border);
  border-radius: 12px;
  background: var(--bg-card);
  box-shadow: var(--shadow-lift);
}

.sub-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
  padding: 9px 10px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--text);
  font-family: inherit;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}

.sub-item:hover {
  background: var(--bg-hover);
}

.sub-item.on {
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.sub-hint {
  font-size: var(--fs-3xs);
  color: var(--text-muted);
  font-weight: 400;
}

.expert-panel {
  display: flex;
  flex-direction: column;
  min-width: 240px;
}
.expert-panel > .sub-item { flex: none; }

.expert-search {
  flex: none;
  box-sizing: border-box;
  width: 100%;
  height: 32px;
  margin-bottom: 6px;
  padding: 0 10px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--bg-input);
  color: var(--text);
  font-family: inherit;
  font-size: 13px;
}

.expert-search:focus {
  outline: none;
  border-color: var(--accent);
}

.expert-list {
  flex: 1 1 auto;
  min-height: 0;
  max-height: 180px;
  overflow: auto;
}

.expert-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 7px 8px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--text);
  font-family: inherit;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}

.expert-item:hover {
  background: var(--bg-hover);
}

.expert-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.expert-check {
  color: var(--accent);
  font-weight: 700;
}

/* 专家菜单里的任务标记：单独入口合并后，用一个小标签说明这位专家使用部署模式 */
.expert-mode {
  flex: none;
  padding: 0 5px;
  border: 1px solid var(--border);
  border-radius: 3px;
  color: var(--text-muted);
  font-size: var(--fs-2xs);
  line-height: 18px;
}

.expert-empty {
  padding: 12px 8px;
  font-size: var(--fs-2xs);
  color: var(--text-muted);
}

.composer {
  position: relative;
  z-index: 5;
  border: 1px solid var(--border-strong);
  border-radius: 12px;
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
  text-align: left;
  transition: border-color var(--dur-fast) var(--ease-out), box-shadow var(--dur-fast) var(--ease-out), transform var(--dur-fast) var(--ease-out);
}
.composer:focus-within {
  border-color: var(--accent);
  box-shadow: 0 8px 28px color-mix(in srgb, var(--accent) 12%, transparent), 0 0 0 3px var(--accent-soft);
}
.composer.is-drop-over {
  border-color: var(--accent);
  box-shadow: 0 0 0 4px color-mix(in srgb, var(--accent) 18%, transparent);
  transform: scale(1.005);
}
.composer-input {
  display: block;
  box-sizing: border-box;
  width: 100%;
  min-height: 52px;
  max-height: 150px;
  field-sizing: content;
  padding: 16px 18px 10px;
  border: 0;
  border-radius: 14px 14px 0 0;
  background: transparent;
  resize: none;
  outline: none;
  color: var(--text);
  font: inherit;
  font-size: var(--fs-base);
  line-height: 1.7;
}
.composer--hero .composer-input { min-height: clamp(104px, 14vh, 150px); }
.composer-input::placeholder { color: var(--text-muted); }
.composer-bar, .cb-left, .cb-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  min-width: 0;
  gap: 6px;
}
.composer-bar {
  justify-content: space-between;
  gap: 8px 12px;
  margin: 0 14px;
  padding: 8px 0 10px;

}
.cb-right { margin-left: auto; }
.cb-right :deep(.mpicker) { min-width: 0; }
.cb-right :deep(.model-tag) { max-width: min(225px, 40vw); }
@container (max-width: 600px) {
  .composer-bar { margin-inline: 10px; gap: 6px; }
  .cb-left, .cb-right { gap: 4px; }
  .composer--hero .composer-input { min-height: 72px; }
  .composer-input { padding: 12px 14px 8px; font-size: 16px; }
}

.ic-btn {
display: grid;
place-items: center;
width: 26px;
height: 26px;
border: 0;
border-radius: 50%;
background: transparent;
color: var(--text-muted);
cursor: pointer;
transition: background var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

.ic-btn:hover:not(:disabled) {
background: var(--bg-hover);
color: var(--text);
}

.undo-enhance {
flex: none;
height: 22px;
padding: 0 8px;
border: 1px solid var(--border);
border-radius: 11px;
background: transparent;
color: var(--text-muted);
font-size: var(--fs-2xs);
line-height: 1;
cursor: pointer;
transition: background var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

.undo-enhance:hover {
background: var(--bg-hover);
color: var(--text);
}

.ic-btn.on {
background: var(--accent-soft);
color: var(--accent);
}

.ic-btn:disabled {
opacity: 0.5;
cursor: default;
}

.ic-btn svg {
width: 16px;
height: 16px;
}

.search-chip {
  display: inline-flex; align-items: center; justify-content: center; gap: 6px;
  height: 30px; min-height: 30px; padding: 0 10px;
  background: transparent; color: var(--text-muted); border: 1px solid var(--border-strong);
  border-radius: var(--r-sm); cursor: pointer; font: inherit; font-size: var(--fs-xs);
  transition: background var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}
.search-control { position: relative; display: inline-flex; }
.search-flyout { position: absolute; z-index: 8; bottom: 100%; left: 0; width: max-content; max-width: min(224px, calc(100vw - 16px)); padding-bottom: 6px; }
.search-help { display: grid; gap: 6px; padding: 10px 12px; border: 1px solid var(--border); border-radius: var(--r-md); background: var(--bg-card); box-shadow: var(--shadow-lift); color: var(--text-muted); font-size: var(--fs-xs); line-height: 1.6; }
.search-help a { color: var(--accent); text-decoration: none; }
.search-help a:hover, .search-help a:focus-visible { text-decoration: underline; }
.search-chip[aria-disabled="true"] { color: var(--text-muted); cursor: not-allowed; }
.search-chip[aria-pressed="true"] { color: var(--accent); border-color: var(--accent-border); background: var(--accent-soft); }
.search-chip:hover:not([aria-disabled="true"]) { color: var(--accent); border-color: var(--accent-border); background: var(--accent-soft); }
.search-chip:focus-visible { outline: 2px solid var(--accent); }
.send-btn {
  display: grid;
  place-items: center;
  flex: none;
  width: 32px;
  height: 32px;
  border: 0;
  border-radius: var(--r-sm);
  background: var(--brand-solid);
  color: var(--brand-on);
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out), transform var(--dur-fast) var(--ease-out);
}
.send-btn:hover:not(:disabled) {
background: var(--brand-solid-hover);
transform: translateY(-1px);
box-shadow: 0 4px 12px rgb(var(--shadow-color) / 0.16);
}

.send-btn:not(:disabled):active {
transform: scale(0.92);
box-shadow: none;
}

.send-btn:disabled {
background: var(--accent-soft);
color: var(--accent);
opacity: 0.7;
cursor: not-allowed;
}

.stop-btn {
height: 30px;
padding: 0 12px;
white-space: nowrap;
flex: none;
border: 1px solid var(--danger-border);
border-radius: var(--r-sm);
background: transparent;
color: var(--danger);
font-size: var(--fs-xs);
font-family: inherit;
cursor: pointer;
transition: background var(--dur-fast) var(--ease-out);
}

.stop-btn:hover {
background: var(--danger-soft);
}

</style>

<style scoped>
.diagnose-composer.can-deploy { outline:2px solid color-mix(in srgb,var(--warn) 75%,transparent); outline-offset:-2px; }
</style>

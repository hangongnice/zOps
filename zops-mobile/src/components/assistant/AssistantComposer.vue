<script setup lang="ts">
import { computed, ref, nextTick, watch } from 'vue'
import { shouldSendOnEnter } from '../../lib/assistant/composerKey'
import SpeechInput from './SpeechInput.vue'
import { Keyboard } from '@capacitor/keyboard'
import { Capacitor } from '@capacitor/core'
import I from '../I.vue'
import { opsShortcuts } from '../../lib/assistant/scenarios'
import { attachmentStatus, type Attachment, type Panel } from '../../lib/assistant/runtime'
import { tell } from '../../lib/state'

const p = defineProps<{
  speech: boolean
  loadingSpeech: boolean
  chat: boolean
  running: boolean
  sending: boolean
  mode: string
  model: string
  level: string
  expert: string
  files: Attachment[]
  progress: string
  blocked: boolean
  disabled: boolean
  search: boolean
  enhancing: boolean
  undo: boolean
  usage: string
}>()
const text = defineModel<string>({ required: true })
const emit = defineEmits<{
  show: [panel: Panel]
  send: []
  stop: []
  enhance: []
  remove: [index: number]
  retryParsing: []
  scene: [s: (typeof opsShortcuts)[number]]
}>()
const input = ref<HTMLTextAreaElement>()
const slash = computed(() =>
  text.value.startsWith('/') && !text.value.includes('\n')
    ? opsShortcuts.filter((s) => s.label.includes(text.value.slice(1).trim()))
    : []
)
if (!CSS.supports('field-sizing', 'content')) {
  watch([input, text], ([el]) => {
    if (!el) return
    el.style.height = 'auto'
    el.style.height = Math.min(el.scrollHeight, p.chat ? 126 : 170) + 'px'
  }, { flush: 'post' })
}
defineExpose({
  focus: () => input.value?.focus({ preventScroll: true }),
  focused: () => document.activeElement === input.value
})
const phone = Capacitor.isNativePlatform()

const listening = ref(false)
const canSend = computed(
  () => !p.blocked && !p.disabled && !p.running && !listening.value && !!text.value.trim()
)
const composing = ref(false)
let manualBreak = false
function keydown(e: KeyboardEvent) {
  manualBreak = e.key === 'Enter' && e.shiftKey
  if (composing.value || !shouldSendOnEnter(e)) return
  e.preventDefault()
  if (!e.repeat && canSend.value) emit('send')
}
function resetInput() {
  manualBreak = false
  composing.value = false
  keyboardHint.value = ''
}
function beforeInput(e: InputEvent) {
  // 手机输入法可能只产生 beforeinput，没有 Enter 键事件。
  if (composing.value || e.isComposing || manualBreak) return
  if (p.sending && !p.chat) {
    e.preventDefault()
    return
  }
  if (e.inputType !== 'insertLineBreak' && e.inputType !== 'insertParagraph') return
  e.preventDefault()
  if (canSend.value) emit('send')
}
const keyboardHint = ref('')
async function keyboard(reason: string) {
  await nextTick()
  if (!input.value || input.value.disabled) return
  input.value.focus()
  keyboardHint.value = reason
  void Keyboard.show().catch(() => {})
}
function append(transcript: string) {
  if (text.value.length + transcript.length > 20000) return tell('草稿长度将超过上限，请先缩短内容')
  text.value += transcript
}
</script>
<template>
  <div class="ask-box" :class="{ chat, writing: !!text.trim() }">
    <div class="file-pills" v-if="files.length || progress">
      <button
        v-for="(f, i) in files"
        :key="f.id"
        :disabled="disabled"
        @click="emit('remove', i)"
        :aria-label="'移除 ' + f.fileName"
      >
        <span class="cut">{{ f.fileName }}</span
        ><small>{{ attachmentStatus(f.parseStatus) }}</small
        ><I name="x" :n="14" />
      </button>
      <small v-if="progress">{{ progress }}</small>
    </div>
    <div v-if="files.some(f => f.parseStatus === 'UNKNOWN')" class="between parse-recovery">
      <small role="status">附件解析状态待核对</small>
      <button class="text-link" :disabled="disabled" @click="emit('retryParsing')">重新核对</button>
    </div>
    <div v-if="slash.length" class="slash">
      <button v-for="s in slash" :key="s.label" @click="emit('scene', s)">
        <b>{{ s.label }}</b
        ><small>{{ s.detail }}</small>
      </button>
    </div>
    <textarea
      ref="input"
      aria-label="排查问题"
      v-model="text"
      :rows="chat ? 2 : 3"
      maxlength="20000"
      enterkeyhint="send"
      :disabled="enhancing || listening"
      :placeholder="
        running
          ? '任务进行中，可先写下后续问题…'
          : mode === 'DEPLOY'
            ? '填写部署目标、版本和验收要求'
            : chat
              ? '输入后续问题，或添加日志文件…'
              : '描述故障，或添加日志和配置文件'
      "
      @compositionstart="composing = true"
      @compositionend="composing = false"
      @input="keyboardHint = ''"
      @keydown="keydown"
      @keyup="manualBreak = false"
      @blur="resetInput"
      @beforeinput="beforeInput"
    />
    <div class="composer-tools">
      <div class="small-buttons">
        <button aria-label="添加附件" @click="emit('show', 'files')" :disabled="disabled || !!progress">
          <svg
            width="18"
            height="18"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="1.7"
            stroke-linecap="round"
          >
            <path d="M21 12.5l-8.5 8.5a5 5 0 0 1-7-7L14 5.5a3.5 3.5 0 0 1 5 5L10.5 19" /></svg
          ><span>附件</span>
        </button>
        <button
          aria-label="选择专家"
          :class="{ chosen: expert }"
          :disabled="disabled || running"
          @click="emit('show', 'expert')"
        >
          <I name="user-round" :n="16" /><span class="cut">{{ expert || '专家' }}</span
          ><I name="chevron-down" :n="11" />
        </button>
        <button
          :class="{ chosen: search }"
          :aria-pressed="search"
          aria-label="智能搜索"
          @click="emit('show', 'search')"
          :disabled="disabled || running"
        >
          <I name="globe" :n="16" /><span>智能搜索</span>
        </button>
        <button v-if="usage" aria-label="上下文用量" class="ctx-num" @click="emit('show', 'context')">
          {{ usage }}
        </button>
      </div>
      <div class="small-buttons model-row">
        <button aria-label="模型设置" class="ai-model" @click="emit('show', 'model')" :disabled="disabled">
          <I name="layers" :n="16" /><span class="cut">{{ model || '选择模型' }}</span>
        </button>
        <button aria-label="思考强度" @click="emit('show', 'thinking')" :disabled="disabled">
          <svg width="14" height="15" viewBox="0 0 14 15" fill="currentColor">
            <rect x="0" y="10" width="2.5" height="4" rx=".7" />
            <rect x="4" y="7" width="2.5" height="7" rx=".7" />
            <rect x="8" y="4" width="2.5" height="10" rx=".7" />
            <rect x="12" y="1" width="2" height="13" rx=".7" opacity=".5" /></svg
          ><span>思考 · {{ level }}</span
          ><I name="chevron-down" :n="11" />
        </button>
        <button
          class="icon-tool"
          :disabled="!text.trim() || disabled || running"
          :aria-label="undo ? '撤销润色' : '润色问题描述'"
          @click="emit('enhance')"
        >
          <I :name="undo ? 'history' : 'sparkles'" :n="17" />
        </button>
        <SpeechInput
          v-if="phone"
          :speech="speech"
          :disabled="disabled || loadingSpeech"
          @active="listening = $event"
          @keyboard="keyboard"
          @transcript="append"
        />
        <button
          v-if="running"
          class="ai-send stop"
          :disabled="disabled"
          aria-label="请求停止"
          @click="emit('stop')"
        >
          <span />
        </button>
        <button
          v-else
          class="ai-send"
          :disabled="!canSend"
          @pointerdown.prevent
          aria-label="发送问题"
          @click="emit('send')"
        >
          <I :name="sending ? 'clock-3' : 'arrow-up'" :n="19" />
        </button>
      </div>
    </div>
    <div class="ask-state" role="status" v-if="enhancing || keyboardHint">
      {{ enhancing ? '正在润色…' : keyboardHint }}
    </div>
  </div>
</template>

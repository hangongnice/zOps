<script setup lang="ts">
import { ref } from 'vue'
import { formatBytes } from '@/composables/useChunkedUpload'

const props = defineProps<{
  picked: File | null
  busy: boolean
  accept: string
  rule: string
  shortLabel: string
}>()
const emit = defineEmits<{ select: [file: File | null] }>()
const dragOver = ref(false)
const dropError = ref('')
const fileInput = ref<HTMLInputElement | null>(null)

function pick(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (file && !props.busy) {
    dropError.value = ''
    emit('select', file)
  }
  input.value = ''
}
function clearPickedFile() {
  if (!props.busy) emit('select', null)
}
function triggerFileBrowse() {
  if (!props.busy) fileInput.value?.click()
}
function onDropFile(event: DragEvent) {
  dragOver.value = false
  if (props.busy) return
  const files = event.dataTransfer?.files
  if (files?.length !== 1) {
    dropError.value = files?.length ? '一次只能选择一个业务包，请重新拖入单个文件。' : '未读取到文件，请点击选择业务包。'
    return
  }
  dropError.value = ''
  emit('select', files[0])
}
</script>

<template>
  <input
    ref="fileInput"
    class="rel-sr-input"
    type="file"
    :accept="accept"
    :disabled="busy"
    @change="pick"
  />

  <div
    v-if="!picked"
    class="rel-dropzone"
    :class="{ 'is-dragover': dragOver, 'is-disabled': busy }"
    role="button"
    :tabindex="busy ? -1 : 0"
    :aria-disabled="busy"
    aria-label="选择或拖拽业务包文件"
    @click="triggerFileBrowse"
    @keydown.enter.prevent="triggerFileBrowse"
    @keydown.space.prevent="triggerFileBrowse"
    @dragover.prevent="dragOver = !busy"
    @dragleave.prevent="dragOver = false"
    @drop.prevent="onDropFile"
  >
    <div class="rel-dropzone-ico" aria-hidden="true">
      <svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
        <path d="M12 16V4" />
        <path d="m7 9 5-5 5 5" />
        <path d="M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2" />
      </svg>
    </div>
    <p class="rel-dropzone-title">{{ dragOver ? '松开以选择一个业务包' : '点击选择文件，或将业务包拖拽到此处' }}</p>
    <p class="rel-dropzone-sub">{{ rule }}</p>
    <p v-if="dropError" class="rel-drop-error" role="alert">{{ dropError }}</p>
  </div>

  <div v-else class="rel-picked-file">
    <div class="rel-picked-badge">{{ shortLabel }}</div>
    <div class="rel-picked-info">
      <strong :title="picked.name">{{ picked.name }}</strong>
      <span>{{ formatBytes(picked.size) }} · 将在入库前自动校验包结构与 SHA-256</span>
    </div>
    <button
      v-if="!busy"
      type="button"
      class="link-btn"
      @click="triggerFileBrowse"
    >
      更换
    </button>
    <button
      v-if="!busy"
      type="button"
      class="link-btn danger"
      @click="clearPickedFile"
    >
      移除
    </button>
  </div>
</template>

<style scoped>
.rel-drop-error { color:var(--danger); margin:6px 0 0; font-size:var(--fs-sm); }
/* 拖拽上传区 */
.rel-sr-input {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

.rel-dropzone {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 28px 20px;
  border: 1.5px dashed var(--border-strong);
  border-radius: var(--r-md);
  background: var(--bg-subtle);
  text-align: center;
  cursor: pointer;
  transition:
    border-color var(--dur-fast) var(--ease-out),
    background-color var(--dur-fast) var(--ease-out);
}

.rel-dropzone:hover:not(.is-disabled),
.rel-dropzone.is-dragover {
  border-color: var(--accent);
  background: var(--accent-soft);
}

.rel-dropzone:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

.rel-dropzone-ico {
  display: grid;
  place-items: center;
  width: 44px;
  height: 44px;
  border-radius: var(--r-pill);
  background: var(--bg-card);
  border: 1px solid var(--border);
  color: var(--accent);
  box-shadow: var(--shadow-card);
}

.rel-dropzone-title {
  margin: 0;
  font-size: var(--fs-sm);
  font-weight: var(--fw-medium);
  color: var(--text);
}

.rel-dropzone-sub {
  margin: 0;
  max-width: 38ch;
  font-size: var(--fs-2xs);
  color: var(--text-muted);
  line-height: 1.55;
}

.rel-picked-file {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  border: 1px solid var(--accent-border);
  border-radius: var(--r-md);
  background: var(--accent-soft);
}

.rel-picked-badge {
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  flex: none;
  border-radius: var(--r-sm);
  background: var(--bg-card);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  font-weight: var(--fw-strong);
}

.rel-picked-info {
  min-width: 0;
  flex: 1;
}

.rel-picked-info strong {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: var(--fs-sm);
  color: var(--text);
}

.rel-picked-info span {
  display: block;
  margin-top: 2px;
  font-size: var(--fs-2xs);
  color: var(--text-muted);
}
</style>

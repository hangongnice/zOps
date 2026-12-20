<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { sanitizeHtml } from '@/utils/sanitizeHtml'
import { imagePreview } from '@/utils/imagePreview'

const props = defineProps<{ modelValue: string }>()
const emit = defineEmits<{ (e: 'update:modelValue', v: string): void }>()

const editor = ref<HTMLElement | null>(null)
const fileInput = ref<HTMLInputElement | null>(null)

onMounted(() => {
  if (editor.value) {
    editor.value.innerHTML = sanitizeHtml(props.modelValue)
  }
})

function sync() {
  emit('update:modelValue', sanitizeHtml(editor.value?.innerHTML))
}

function exec(command: string, value?: string) {
  editor.value?.focus()
  document.execCommand(command, false, value)
  sync()
}

function setColor(e: Event) {
  exec('foreColor', (e.target as HTMLInputElement).value)
}

function setSize(e: Event) {
  const size = (e.target as HTMLSelectElement).value
  const map: Record<string, string> = { s: '2', m: '3', l: '5' }
  exec('fontSize', map[size] || '3')
}

function pickImage() {
  fileInput.value?.click()
}

async function onImage(e: Event) {
  const el = e.target as HTMLInputElement
  const f = el.files?.[0]
  el.value = ''
  if (!f) {
    return
  }
  if (f.size > 8 * 1024 ** 2) {
    ElMessage.warning('图片大小不能超过 8 MiB')
    return
  }
  try { exec('insertImage', await imagePreview(f)) }
  catch { ElMessage.error('图片预览生成失败') }
}
</script>

<template>
  <div class="rte">
    <div class="rte-bar">
      <button type="button" title="加粗" @click="exec('bold')"><b>B</b></button>
      <button type="button" title="斜体" @click="exec('italic')"><i>I</i></button>
      <button type="button" title="下划线" @click="exec('underline')"><u>U</u></button>
      <span class="rte-sep" />
      <select class="rte-size" title="字号" @change="setSize">
        <option value="m">正文</option>
        <option value="s">小字</option>
        <option value="l">大字</option>
      </select>
      <label class="rte-color" title="文字颜色">
        颜色
        <input type="color" value="#2563eb" @input="setColor" />
      </label>
      <button type="button" title="插入图片" @click="pickImage">图片</button>
    </div>

    <div
      ref="editor"
      class="rte-body"
      contenteditable="true"
      role="textbox"
      aria-label="公告正文"
      aria-multiline="true"
      tabindex="0"
      data-placeholder="写公告内容，可以加粗、调颜色、插图片…"
      @paste.prevent="exec('insertText', $event.clipboardData?.getData('text/plain'))"
      @drop.prevent
      @input="sync" 
    />

    <input ref="fileInput" type="file" accept="image/*" hidden @change="onImage" />
  </div>
</template>

<style scoped>
.rte {
  border: 1px solid var(--border);
  border-radius: 10px;
  overflow: hidden;
  background: var(--bg-input);
}

.rte-bar {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 6px 8px;
  border-bottom: 1px solid var(--border);
  background: var(--bg-card);
}

.rte-bar button {
  min-width: 28px;
  height: 26px;
  padding: 0 8px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: transparent;
  color: var(--text);
  font-family: inherit;
  font-size: 12.5px;
  cursor: pointer;
}

.rte-bar button:hover {
  border-color: var(--accent);
  color: var(--accent);
}

.rte-sep {
  width: 1px;
  height: 18px;
  margin: 0 4px;
  background: var(--border);
}

.rte-size {
  height: 26px;
  padding: 0 6px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: transparent;
  color: var(--text);
  font-family: inherit;
  font-size: 12.5px;
}

.rte-color {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12.5px;
  color: var(--text-muted);
  cursor: pointer;
}

.rte-color input {
  width: 26px;
  height: 22px;
  padding: 0;
  border: 1px solid var(--border);
  border-radius: 5px;
  background: transparent;
  cursor: pointer;
}

.rte-body {
  min-height: 160px;
  max-height: 360px;
  overflow: auto;
  padding: 12px 14px;
  font-size: 14px;
  line-height: 1.7;
  color: var(--text);
  outline: none;
}

.rte-body:empty::before {
  content: attr(data-placeholder);
  color: var(--text-faint);
}

.rte-body :deep(img) {
  max-width: 100%;
  border-radius: 8px;
}
</style>

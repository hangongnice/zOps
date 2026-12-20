<script setup lang="ts">
import '@/styles/pages/panel.css'
/**
 * 表格工具条上的搜索框。
 *
 * <p>搜索是「回车或点放大镜才查」而不是边打字边发请求 —— 每敲一个字打一次
 * SSH 读一次目标机，代价太高。这里保持一致：回车提交，清空时立刻重置。
 *
 * <p>宽度交给调用的页面（表格工具条里通常 200~260px）。
 */
import { ref, watch } from 'vue'

const props = withDefaults(
  defineProps<{
    modelValue: string
    placeholder?: string
    disabled?: boolean
  }>(),
  { placeholder: '搜索', disabled: false },
)

const emit = defineEmits<{
  (e: 'update:modelValue', v: string): void
  (e: 'search'): void
}>()

const text = ref(props.modelValue)
let last = props.modelValue

watch(
  () => props.modelValue,
  (v) => {
    if (v !== text.value) {
      text.value = v
      last = v
    }
  },
)

function submit() {
  last = text.value
  emit('update:modelValue', text.value)
  emit('search')
}

function clear() {
  text.value = ''
  submit()
}

/** 失焦时只有内容变了才查，避免点一下别处也触发一次远端读取 */
function blurIfChanged() {
  if (text.value !== last) submit()
}
</script>

<template>
  <div class="p-search">
    <input
      v-model="text"
      type="search"
      class="p-search-input"
      :placeholder="placeholder"
      :disabled="disabled"
      :aria-label="placeholder"
      @keydown.enter.prevent="submit"
      @blur="blurIfChanged"
    >
    <button
      type="button"
      class="p-search-btn"
      :disabled="disabled"
      aria-label="搜索"
      @mousedown.prevent
      @click="submit"
    >
      <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor"
        stroke-width="2" stroke-linecap="round" aria-hidden="true">
        <circle cx="11" cy="11" r="6.5" />
        <path d="m16 16 4.5 4.5" />
      </svg>
    </button>
    <button
      v-if="text"
      type="button"
      class="p-search-clear"
      aria-label="清空搜索"
      @mousedown.prevent
      @click="clear"
    >×</button>
  </div>
</template>

<style scoped>
.p-search {
  position: relative;
  display: inline-flex;
  align-items: center;
  min-width: 160px;
}

.p-search-input {
  width: 100%;
  height: 32px;
  padding: 0 56px 0 11px;
  border: 1px solid var(--border-strong);
  border-radius: 4px;
  background: var(--bg-input);
  color: var(--text);
  font-family: inherit;
  font-size: 14px;
  outline: none;
  transition: border-color var(--dur-fast) var(--ease-out);
}

.p-search-input::placeholder {
  color: var(--text-faint);
}

.p-search-input:focus {
  border-color: var(--accent);
}

/* 原生 search 的清除按钮和自绘的重复，去掉 */
.p-search-input::-webkit-search-cancel-button {
  display: none;
}

.p-search-btn,
.p-search-clear {
  position: absolute;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  padding: 0;
  border: 0;
  border-radius: 3px;
  background: transparent;
  color: var(--text-muted);
  line-height: 1;
  cursor: pointer;
}

.p-search-btn {
  right: 6px;
}

.p-search-clear {
  right: 30px;
  font-size: 15px;
}

.p-search-btn:hover:not(:disabled),
.p-search-clear:hover {
  color: var(--accent);
}

.p-search-btn:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}
</style>

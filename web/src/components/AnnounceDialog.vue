<script setup lang="ts">
import { ref, useId, watch } from 'vue'
import { useDraftGuard } from '@/composables/useDraftGuard'
import { sanitizeHtml } from '@/utils/sanitizeHtml'
import RichTextEditor from './RichTextEditor.vue'
import { useModalFocus } from '@/composables/useModalFocus'

const props = defineProps<{ open: boolean; busy?: boolean }>()
const emit = defineEmits<{
  (e: 'close'): void
  (e: 'submit', payload: { title: string; content: string }): void
}>()

const title = ref('')
const content = ref('')
const error = ref('')
useDraftGuard({ notice: () => [title.value,content.value] }, () => props.open)
const dialog = ref<HTMLElement | null>(null)
const titleId = useId()
function close() { if (!props.busy) emit('close') }
useModalFocus(() => props.open, dialog, close)

watch(
  () => props.open,
  (v) => {
    if (v) {
      title.value = ''
      content.value = ''
      error.value = ''
    }
  },
)

function submit() {
  if (props.busy) return
  if (!title.value.trim()) {
    error.value = '请填写公告标题'
    return
  }
  const clean = sanitizeHtml(content.value)
  const html = document.createElement('template')
  html.innerHTML = clean
  if (!html.content.textContent?.replace(/[\s\u200b-\u200d\ufeff]/g, '') && !html.content.querySelector('img[src^="data:image/"]')) {
    error.value = '请填写公告正文'
    return
  }
  error.value = ''
  emit('submit', { title: title.value.trim(), content: clean })
}
</script>

<template>
  <Teleport to="body">
    <div v-if="open" class="an-mask" @click.self="close">
      <div ref="dialog" class="an-card" role="dialog" aria-modal="true" :aria-labelledby="titleId" tabindex="-1">
        <div class="an-head">
          <div>
            <h3 :id="titleId">发布公告</h3>
            <span class="an-scope">覆盖全员 · 支持撤回</span>
          </div>
          <button class="an-close" aria-label="关闭" :disabled="busy" @click="close">×</button>
        </div>

        <div class="an-body">
          <label class="an-field">
            <span>标题</span>
            <input v-model="title" maxlength="120" placeholder="例如：今晚 22:00 平台升级维护" />
          </label>

          <div class="an-field">
            <span>正文</span>
            <RichTextEditor v-model="content" />
          </div>

          <p v-if="error" class="an-error" role="alert">{{ error }}</p>
        </div>

        <div class="an-foot">
          <button class="an-btn ghost" :disabled="busy" @click="close">取消</button>
          <button class="an-btn primary" :disabled="busy" @click="submit">{{ busy ? '发布中…' : '发布给所有账号' }}</button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.an-mask { position: fixed; inset: 0; z-index: 2000; display: grid; place-items: center; padding: 24px; background: color-mix(in srgb, var(--term-bg) 60%, transparent); }
.an-card { box-sizing: border-box; display: flex; flex-direction: column; width: min(640px, 100%); max-height: calc(100dvh - 48px); border: 1px solid var(--card-border); border-radius: 12px; background: var(--bg-card); color: var(--text); box-shadow: var(--shadow-card); overflow: hidden; }
.an-head { display: flex; justify-content: space-between; align-items: center; gap: 12px; padding: 18px 22px; border-bottom: 1px solid var(--card-border); }
.an-head > div { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
.an-head h3 { margin: 0; font-size: 18px; font-weight: 600; }
.an-scope { padding: 3px 8px; border: 1px solid var(--accent-border); border-radius: var(--r-pill); background: var(--accent-soft); color: var(--accent); font-size: 12px; }
.an-close { flex: none; width: 28px; height: 28px; border: 0; border-radius: 6px; background: transparent; color: var(--text-muted); font-size: 20px; cursor: pointer; }
.an-close:hover:not(:disabled) { background: var(--bg-hover); color: var(--text); }
.an-body { min-height: 0; overflow: auto; padding: 20px 22px; display: flex; flex-direction: column; gap: 18px; }
.an-field { display: flex; flex-direction: column; gap: 8px; }
.an-field > span { font-size: 13px; font-weight: 500; color: var(--text-muted); }
.an-field > input { box-sizing: border-box; width: 100%; height: 36px; padding: 0 12px; border: 1px solid var(--border-strong); border-radius: 6px; background: var(--bg-card); color: var(--text); font: inherit; font-size: 13px; }
.an-field > input::placeholder { color: var(--text-faint); }
.an-body :deep(.rte) { border: 1px solid var(--border-strong); border-radius: 8px; background: var(--bg-card); }
.an-body :deep(.rte-bar) { flex-wrap: wrap; gap: 5px; padding: 8px 10px; background: var(--bg-subtle); border-bottom: 1px solid var(--border); }
.an-body :deep(.rte-bar button), .an-body :deep(.rte-size) { background: var(--bg-card); border-color: var(--border-strong); border-radius: 5px; color: var(--text-muted); }
.an-body :deep(.rte-bar button:hover) { background: var(--accent-soft); border-color: var(--accent-border); color: var(--accent); }
.an-body :deep(.rte-body) { min-height: 180px; max-height: 32dvh; padding: 14px 16px; background: var(--bg-card); color: var(--text); }
.an-error { margin: 0; color: var(--danger-text); font-size: 13px; }
.an-foot { display: flex; justify-content: flex-end; flex-wrap: wrap; gap: 8px; padding: 14px 22px; border-top: 1px solid var(--card-border); background: var(--bg-subtle); }
.an-btn { height: 34px; padding: 0 16px; border: 1px solid var(--border-strong); border-radius: 6px; background: var(--bg-card); color: var(--text-muted); font: inherit; font-size: 13px; cursor: pointer; }
.an-btn.primary { background: var(--accent-soft); border-color: var(--accent-border); color: var(--accent); font-weight: 600; }
.an-btn:hover:not(:disabled) { background: var(--bg-hover); border-color: var(--accent-border); }
.an-card button:disabled { opacity: .5; cursor: not-allowed; }
.an-card:focus { outline: none; }
.an-card :is(button, input, select, [contenteditable]):focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; box-shadow: none; }
.an-body :deep([contenteditable]:focus-visible), .an-body :deep(.rte-bar :is(button, select, input):focus-visible) { outline: 2px solid var(--accent); outline-offset: -2px; }
@media (max-width: 480px) {
  .an-mask { padding: 12px; }
  .an-card { max-height: calc(100dvh - 24px); }
  .an-head, .an-body, .an-foot { padding-inline: 16px; }
}
</style>

<script setup lang="ts">
import { libraryDraft, queryDraft, type SqlContext } from '@/utils/resourceChat'
import { websiteDraft } from '@/utils/websiteDraft'
import { ElMessage } from '@/plugins/element-plus'
import { useRouter } from 'vue-router'
import { computed, ref, type FunctionalComponent } from 'vue'
import { parseMarkdown } from '@/utils/markdown'
import MdInline from './MdInline.vue'
import GenUiBlock from './GenUiBlock.vue'
import InspectionDraftCard from './diagnose/InspectionDraftCard.vue'

const props = withDefaults(
  defineProps<{
    text: string
    /** 交互卡是否可点：专家发言等只读场景传 false */
    interactive?: boolean
    /** 正在流式输出：在末尾显示柔和流式光标与段落入场反馈 */
    streaming?: boolean
    sqlContext?: SqlContext
    materialOnly?: boolean
    scriptMaterial?: boolean
    websiteHost?: number
    inspectionContext?: { sessionId: number; hosts: ReadonlyArray<{ id: number; name: string }>; busy?: boolean }
  }>(),
  // 缺省的 Boolean prop 会被 Vue 当成 false，这里必须显式默认 true
  { interactive: true, streaming: false },
)

const emit = defineEmits<{
  (e: 'choose', text: string): void
}>()

const blocks = computed(() => parseMarkdown(props.text))
function openWebsiteDraft(lang: string, text: string) {
  if (!props.websiteHost) return
  try { void router.push(websiteDraft(props.websiteHost, lang, text)) }
  catch (e) { ElMessage.error(e instanceof Error ? e.message : '无法打开网站草稿') }
}
// 纯正文和纯交互卡沿用直接子节点，混排时才增加两栏容器。
const Plain: FunctionalComponent = (_, { slots }) => slots.default?.()
const sections = computed(() => {
  const prose = [], cards = []
  for (const block of blocks.value) {
    if (block.type === 'genui' || block.type === 'genui-pending') cards.push(block)
    else prose.push(block)
  }
  if (!prose.length || !cards.length) return [{ tag: Plain, attrs: {}, items: blocks.value }]
  return [
    { tag: 'div', attrs: { class: 'md-main' }, items: prose },
    { tag: 'aside', attrs: { class: 'md-aside', 'aria-label': '后续操作选项' }, items: cards },
  ]
})
const useSplit = computed(() => sections.value.length > 1)
const router = useRouter()
const copiedBlock = ref<number | null>(null)
let copyTimer: number | null = null

async function copyCode(text: string, idx: number) {
  try {
    await navigator.clipboard?.writeText(text)
    copiedBlock.value = idx
    if (copyTimer != null) clearTimeout(copyTimer)
    copyTimer = window.setTimeout(() => {
      if (copiedBlock.value === idx) copiedBlock.value = null
    }, 1800)
  } catch {
    /* 剪贴板不可用时静默忽略 */
  }
}
</script>

<template>
  <div class="md" :class="{ 'is-streaming': streaming, 'is-split': useSplit }">
    <component v-for="(section, index) in sections" :key="index" :is="section.tag" v-bind="section.attrs">
      <template v-for="(b, bi) in section.items" :key="bi">
        <p v-if="b.type === 'p'" class="md-p" :class="{ 'is-tail': streaming && bi === section.items.length - 1 }">
          <MdInline :segs="b.inlines" /><span v-if="streaming && bi === section.items.length - 1" class="stream-caret" aria-hidden="true" />
        </p>

        <component
          :is="b.type === 'ol' ? 'ol' : 'ul'"
          v-else-if="b.type === 'ul' || b.type === 'ol'"
          class="md-list"
        >
          <li v-for="(item, ii) in b.items" :key="ii">
            <MdInline :segs="item" /><span v-if="streaming && bi === section.items.length - 1 && ii === b.items.length - 1" class="stream-caret" aria-hidden="true" />
          </li>
        </component>

        <div v-else-if="b.type === 'code'" class="md-block">
          <div class="md-code-head">
            <span class="md-code-lang">{{ (b.lang || 'CODE').toUpperCase() }}</span>
            <div class="md-code-actions">
              <button
                v-if="interactive && materialOnly && sqlContext && !inspectionContext?.busy
                  && /^(sql|mysql|postgres|postgresql)$/i.test(b.lang) && /^\s*(select|show|desc|describe)\b/i.test(b.text)"
                type="button"
                class="code-pill code-pill-primary"
                @click="router.push(queryDraft(sqlContext, b.text))"
              >带回查询编辑器</button>
              <button
                v-if="interactive && (!materialOnly || scriptMaterial) && inspectionContext && !inspectionContext.busy && /^(bash|sh|shell|zsh)$/i.test(b.lang) && b.text.trim()"
                type="button"
                class="code-pill code-pill-primary"
                @click="router.push(libraryDraft(b.text))"
              >存为脚本</button>
              <button v-if="interactive && websiteHost && !streaming && /^(html|json)$/i.test(b.lang)"
                type="button" class="code-pill code-pill-primary" @click="openWebsiteDraft(b.lang,b.text)">
                {{ b.lang.toLowerCase() === 'html' ? '预览网页' : '带回建站表单' }}
              </button>
              <button type="button" class="code-pill" @click="copyCode(b.text, bi)">
                {{ copiedBlock === bi ? '已复制' : '复制' }}
              </button>
            </div>
          </div>
          <pre tabindex="0" role="region" aria-label="代码块"><code>{{ b.text }}</code></pre>
        </div>

        <blockquote v-else-if="b.type === 'quote'" class="md-quote">
          <MdInline :segs="b.inlines" />
        </blockquote>

        <p v-else-if="b.type === 'h'" class="md-h" :class="'l' + b.level">
          <MdInline :segs="b.inlines" /><span v-if="streaming && bi === section.items.length - 1" class="stream-caret" aria-hidden="true" />
        </p>

        <div v-else-if="b.type === 'table'" class="md-table-wrap" tabindex="0" role="region" aria-label="数据表格">
          <table class="md-table">
            <thead>
              <tr>
                <th v-for="(cell, ci) in b.header" :key="ci"><MdInline :segs="cell" /></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, ri) in b.rows" :key="ri">
                <td v-for="(cell, ci) in row" :key="ci"><MdInline :segs="cell" /></td>
              </tr>
            </tbody>
          </table>
        </div>

        <template v-else-if="b.type === 'genui'">
          <InspectionDraftCard
            v-if="b.spec.type === 'inspection'"
            :spec="b.spec"
            :context="interactive && !materialOnly ? inspectionContext : undefined"
          />
          <GenUiBlock v-else :spec="b.spec" :interactive="interactive && !materialOnly" @submit="(t) => emit('choose', t)" />
        </template>
        <div v-else-if="b.type === 'genui-pending'" class="md-genui-pending">
          <span class="pending-spinner" aria-hidden="true" />
          正在生成交互选项…
        </div>

        <hr v-else-if="b.type === 'hr'" class="md-hr" />
      </template>
    </component>
  </div>
</template>

<style scoped>
.md {
  font-size: 13.5px;
  line-height: 1.62;
  color: var(--text);
}

.md.is-split {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(276px, 344px);
  gap: 16px 22px;
  align-items: start;
}

.md-main {
  min-width: 0;
}

.md-main > *:first-child,
.md > *:first-child {
  margin-top: 0;
}

.md-main > *:last-child,
.md > *:last-child {
  margin-bottom: 0;
}

.md-aside {
  position: sticky;
  top: 10px;
  min-width: 0;
  padding-left: 18px;
  border-left: 1px solid var(--border);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.md-aside :deep(.genui) {
  margin: 0;
  padding: 12px 13px;
  background: var(--bg-subtle);
  border-color: var(--border);
  border-radius: 10px;
}

.md-aside :deep(.g-title) {
  font-size: 13.5px;
  line-height: 1.45;
}

.md-aside :deep(.g-desc) {
  font-size: 12px;
  line-height: 1.5;
}

.md-aside :deep(.g-options) {
  gap: 6px;
  margin-top: 9px;
}

.md-aside :deep(.g-opt) {
  padding: 8px 10px;
  gap: 8px;
}

.md-aside :deep(.g-opt-label) {
  font-size: 13px;
  line-height: 1.4;
}

.md-aside :deep(.g-opt-desc) {
  font-size: 11.5px;
  line-height: 1.45;
}

@container (max-width: 780px) {
  .md.is-split {
    grid-template-columns: minmax(0, 1fr);
    gap: 12px;
  }
  .md-aside {
    position: static;
    padding-left: 0;
    padding-top: 12px;
    border-left: 0;
    border-top: 1px solid var(--border);
  }
}

@media (max-width: 1080px) {
  .md.is-split {
    grid-template-columns: minmax(0, 1fr);
    gap: 12px;
  }
  .md-aside {
    position: static;
    padding-left: 0;
    padding-top: 12px;
    border-left: 0;
    border-top: 1px solid var(--border);
  }
}

.md.is-streaming > *,
.md.is-streaming .md-main > * {
  animation: mdReveal 220ms cubic-bezier(0.22, 1, 0.36, 1) both;
}

@keyframes mdReveal {
  from {
    opacity: 0.45;
    transform: translateY(3px);
  }
  to {
    opacity: 1;
    transform: translateY(0);
  }
}

.stream-caret {
  display: inline-block;
  width: 2.5px;
  height: 1.05em;
  margin-left: 3px;
  vertical-align: -0.16em;
  border-radius: 2px;
  background: var(--accent);
  box-shadow: 0 0 8px color-mix(in srgb, var(--accent) 55%, transparent);
  animation: caretPulse 0.9s cubic-bezier(0.4, 0, 0.2, 1) infinite;
}

@keyframes caretPulse {
  0%, 100% { opacity: 1; transform: scaleY(1); }
  50% { opacity: 0.25; transform: scaleY(0.86); }
}

.md-p {
  margin: 0 0 8px;
  white-space: pre-wrap;
}

.md-list {
  margin: 0 0 9px;
  padding-left: 20px;
}

.md-list li {
  margin: 2px 0;
}

.md-list li::marker {
  color: var(--accent);
  font-weight: 600;
}

.md-table-wrap {
  margin: 0 0 10px;
  max-width: 100%;
  min-width: 0;
  overflow-x: auto;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--bg-card);
}

.md-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
  line-height: 1.5;
}

.md-table th,
.md-table td {
  border-top: 1px solid var(--border);
  padding: 6px 10px;
  text-align: left;
  vertical-align: top;
  word-break: break-word;
}

.md-table thead th {
  border-top: 0;
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
}

.md-table tbody tr:hover {
  background: color-mix(in srgb, var(--accent) 3%, transparent);
}

.md-genui-pending {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin: 4px 0 14px;
  padding: 8px 12px;
  font-size: var(--fs-xs);
  color: var(--accent);
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  border-radius: 8px;
}

.pending-spinner {
  width: 12px;
  height: 12px;
  border: 2px solid color-mix(in srgb, var(--accent) 25%, transparent);
  border-top-color: var(--accent);
  border-radius: 50%;
  animation: mdSpin 0.8s linear infinite;
}

@keyframes mdSpin {
  to { transform: rotate(360deg); }
}

.md-block {
  margin: 0 0 10px;
  border: 1px solid var(--border);
  border-radius: 8px;
  overflow: hidden;
  background: var(--bg-subtle);
}

.md-code-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 10px 6px 12px;
  border-bottom: 1px solid var(--border);
  background: color-mix(in srgb, var(--bg-subtle) 84%, var(--bg-card));
}

.md-code-lang {
  font-family: var(--font-mono);
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--text-muted);
}

.md-code-actions {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.code-pill {
  height: 24px;
  padding: 0 9px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--bg-card);
  color: var(--text-muted);
  font: inherit;
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
  transition: color var(--dur-fast), background-color var(--dur-fast), border-color var(--dur-fast), transform var(--dur-fast);
}

.code-pill:hover {
  border-color: var(--accent-border);
  color: var(--accent);
  background: var(--accent-soft);
}

.code-pill-primary {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

.code-pill-primary:hover {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--bg-card);
}

.md-block pre {
  font-family: var(--font-mono);
  font-size: 12px;
  line-height: 1.55;
  background: transparent;
  border: 0;
  padding: 9px 12px;
  margin: 0;
  overflow-x: auto;
  white-space: pre;
  color: var(--text);
}

.md-quote {
  margin: 0 0 10px;
  padding: 6px 12px;
  border-left: 3px solid var(--accent);
  border-radius: 0 8px 8px 0;
  background: color-mix(in srgb, var(--accent) 4.5%, var(--bg-subtle));
  color: var(--text-muted);
}

.md-h {
  margin: 12px 0 5px;
  font-weight: 700;
  letter-spacing: -0.015em;
  color: var(--text);
}

.md-h.l1 { font-size: 15px; }
.md-h.l2 { font-size: 14px; }
.md-h.l3,
.md-h.l4 { font-size: 13.5px; color: var(--text); }

.md-hr {
  border: 0;
  border-top: 1px solid var(--border);
  margin: 10px 0;
}
</style>

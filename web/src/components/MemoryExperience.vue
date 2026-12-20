<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { listMemoryHistory, memoryStatus, type FaultMemory, type MemoryEvent } from '@/api/memory'
import { toErrorText } from '@/api/http'
import LoadNotice from './LoadNotice.vue'
import MemoryEventList from './MemoryEventList.vue'

const props = defineProps<{ memory: FaultMemory; teamId?: EntityId | null; scope: string }>()
const entries = ref<MemoryEvent[]>([])
const error = ref('')
const loading = ref(false)
const revisions = computed(() => entries.value.filter((e) => !['REFERENCED', 'MATCHED', 'EXCLUDED', 'UNDETERMINED', 'REVIEWED'].includes(e.action)))
const uses = computed(() => entries.value.filter((e) => ['REFERENCED', 'MATCHED', 'EXCLUDED', 'UNDETERMINED'].includes(e.action)))
let sequence = 0
async function load() {
  const request = ++sequence
  entries.value = []; error.value = ''; loading.value = true
  try {
    const response = await listMemoryHistory(props.memory.id, props.teamId)
    if (request !== sequence) return
    if (response.code !== 0) throw new Error(response.message || '记录加载失败')
    entries.value = response.data || []
  } catch (e) {
    if (request === sequence) error.value = toErrorText(e, '记录加载失败')
  } finally { if (request === sequence) loading.value = false }
}
watch(() => [props.memory.id, props.memory.revision, props.teamId], load, { immediate: true })
onBeforeUnmount(() => { sequence++ })
</script>

<template>
  <article class="experience">
    <header class="dossier-toolbar">
      <div class="dossier-meta">
        <span class="dossier-status" :class="{pending: !memory.verified, ready: memory.enabled && memory.verified}"><i aria-hidden="true" />{{ memoryStatus(memory) }}</span>
        <span class="meta-sep" aria-hidden="true" />
        <b class="meta-rev">v{{ memory.revision || 1 }}</b>
        <span class="scope">{{ scope }}</span>
        <span class="meta-origin">{{ memory.sourceSessionId == null ? '人工录入' : '会话复盘' }}</span>
      </div>
      <slot />
    </header>
    <div class="dossier-content">
      <h2>{{ memory.symptom }}</h2>
      <dl class="cause"><dt>历史根因</dt><dd>{{ memory.rootCause }}</dd></dl>
      <div class="fact-rows">
        <dl class="fact-block"><dt>适用范围</dt><dd>{{ memory.applicability || '尚未记录适用条件' }}</dd></dl>
        <dl class="fact-block"><dt>验证依据 / 证据</dt><dd>{{ memory.evidence || memory.verificationNote || '尚未记录现场证据' }}</dd>
          <template v-if="memory.evidence && memory.verificationNote && memory.evidence !== memory.verificationNote"><dt class="review-label">人工复核</dt><dd>{{ memory.verificationNote }}</dd></template>
        </dl>
      </div>
      <section v-if="memory.procedure" class="procedure"><h3>排查与处理步骤</h3><p class="steps">{{ memory.procedure }}</p></section>
      <div v-if="memory.verifyCommand || memory.fixCommand" class="terminals">
        <section v-if="memory.verifyCommand" class="terminal"><h3>复查命令</h3><pre>{{ memory.verifyCommand }}</pre></section>
        <section v-if="memory.fixCommand" class="terminal"><h3>曾用修复命令</h3><pre>{{ memory.fixCommand }}</pre></section>
      </div>
      <LoadNotice :error="error" :loading="loading" @retry="load" />
      <p v-if="loading" class="muted" role="status">记录加载中…</p>
      <div class="dossier-history">
        <details><summary>版本记录 <small v-if="!error && !loading">{{ revisions.length }}</small></summary>
          <div class="details-inner">
            <MemoryEventList :events="revisions" /><p v-if="!loading && !error && !revisions.length" class="muted">暂无版本记录</p>
          </div>
        </details>
        <details><summary>引用记录 <small v-if="!error && !loading">{{ uses.length }}</small></summary>
          <div class="details-inner">
            <MemoryEventList :events="uses" /><p v-if="!loading && !error && !uses.length" class="muted">暂无引用记录</p>
          </div>
        </details>
      </div>
    </div>
  </article>
</template>
<style scoped>
.experience {
  min-width: 0;
  color: var(--text);
  font-size: var(--fs-sm);
  line-height: 1.65;
}

.dossier-toolbar {
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  min-height: 44px;
  gap: 8px 16px;
  padding: 8px 20px;
  border-bottom: 1px solid var(--border);
  background: var(--bg-card);
}

.dossier-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.dossier-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 2px 9px;
  border: 1px solid var(--border);
  border-radius: var(--r-pill);
  background: var(--bg-subtle);
  font-size: var(--fs-2xs);
  font-weight: var(--fw-medium);
  line-height: 1.4;
}

.dossier-status i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--border-strong);
  flex: none;
}

.dossier-status.pending {
  color: var(--warn-text, var(--warn));
  background: var(--warn-soft);
  border-color: var(--warn-border);
}

.dossier-status.pending i {
  background: var(--warn);
}

.dossier-status.ready {
  color: var(--success-text, var(--success));
  background: var(--success-soft);
  border-color: var(--success-border);
}

.dossier-status.ready i {
  background: var(--success);
}

.meta-sep {
  width: 1px;
  height: 12px;
  background: var(--border-strong);
}

.meta-rev {
  color: var(--text);
  font-weight: var(--fw-strong);
  font-variant-numeric: tabular-nums;
}

.scope,
.meta-origin {
  color: var(--text-muted);
  overflow-wrap: anywhere;
}

.scope::before,
.meta-origin::before {
  content: '·';
  margin-inline-end: 8px;
  color: var(--text-faint);
}

.dossier-content {
  padding: 16px 20px 18px;
  max-width: min(1320px, 100%);
}

h2 {
  margin: 0 0 12px;
  font-size: var(--fs-xl);
  font-weight: var(--fw-strong);
  line-height: 1.45;
  letter-spacing: -0.01em;
  overflow-wrap: anywhere;
  text-wrap: balance;
}

h3,
dt {
  font-size: var(--fs-2xs);
  font-weight: var(--fw-strong);
  color: var(--text-muted);
}

h3 {
  margin: 0 0 8px;
}

dl {
  margin: 0;
}

.cause {
  padding: 10px 14px;
  border-inline-start: 3px solid var(--accent);
  border-radius: 0 var(--r-sm) var(--r-sm) 0;
  background: var(--bg-subtle);
}

.cause dt {
  color: var(--accent);
}

dd {
  margin: 6px 0 0;
  color: var(--text);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  line-height: 1.6;
}

.fact-rows {
  display: grid;
  gap: 10px;
  margin-block: 14px;
  padding-block: 12px;
  border-block: 1px solid var(--border);
}

.fact-block {
  display: grid;
  grid-template-columns: 112px minmax(0, 1fr);
  gap: 0 18px;
  align-items: start;
  min-width: 0;
}

.fact-block dt {
  padding-top: 3px;
}

.fact-block dd {
  margin: 0;
}

.fact-block + .fact-block {
  padding-top: 10px;
  border-top: 1px solid var(--border);
}

.fact-block dt.review-label {
  padding-top: 10px;
}

.fact-block dt.review-label + dd {
  padding-top: 10px;
}

.procedure {
  padding-bottom: 12px;
  margin-bottom: 12px;
  border-bottom: 1px solid var(--border);
}

.steps {
  margin: 0;
  color: var(--text);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  line-height: 1.6;
}

.terminals {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(420px, 100%), 1fr));
  gap: 10px;
  margin: 12px 0;
}

.terminal {
  display: flex;
  align-items: baseline;
  gap: 12px;
  margin: 0;
  padding: 8px 12px;
  background: var(--term-bg);
  color: var(--term-text);
  border: 1px solid var(--term-border);
  border-radius: var(--r-sm);
  overflow: hidden;
}

.terminal h3 {
  flex: none;
  margin: 0;
  padding: 0;
  border: 0;
  color: var(--term-dim, var(--term-text));
  font-size: var(--fs-2xs);
  font-weight: var(--fw-medium);
}

.terminal pre {
  flex: 1;
  min-width: 0;
  margin: 0;
  padding: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  font: var(--fs-xs)/1.5 var(--font-mono);
}

.dossier-history {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(260px, 100%), 1fr));
  gap: 0 28px;
  margin-top: 14px;
  padding-bottom: 10px;
  border-block: 1px solid var(--border);
}

.dossier-history details {
  min-width: 0;
  border-bottom: 0;
}

details {
  border-bottom: 1px solid var(--border);
}

summary {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 4px;
  list-style: none;
  cursor: pointer;
  color: var(--text);
  font-size: var(--fs-sm);
  font-weight: var(--fw-medium);
  transition: color var(--dur-fast) var(--ease-out);
}

summary::-webkit-details-marker,
summary::marker {
  display: none;
  content: '';
}

summary::before {
  content: '';
  width: 6px;
  height: 6px;
  border-inline-end: 1.6px solid var(--text-faint);
  border-bottom: 1.6px solid var(--text-faint);
  transform: rotate(-45deg);
  transition: transform var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out);
  flex: none;
}

details[open] > summary::before {
  transform: rotate(45deg);
  border-color: var(--accent);
}

summary:hover {
  color: var(--accent);
}

summary small {
  padding: 1px 7px;
  border-radius: var(--r-pill);
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-size: var(--fs-2xs);
  font-variant-numeric: tabular-nums;
}

.details-inner {
  padding: 4px 0 14px;
}

.muted {
  margin: 8px 4px;
  color: var(--text-faint);
  font-size: var(--fs-xs);
}

:deep(.memory-events) {
  padding: 4px 6px;
}

:deep(.memory-events details) {
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  margin-top: 8px;
}

:deep(.memory-events summary) {
  padding: 8px 10px;
  background: var(--bg-subtle);
  font-size: var(--fs-xs);
}

:deep(.memory-events .change) {
  margin: 8px;
  border-inline-start: 2px solid var(--accent);
  border-radius: var(--r-sm);
}

:deep(.memory-events .change dt) {
  padding: 2px 6px;
  border-radius: var(--r-sm);
  background: var(--accent-soft);
  color: var(--accent);
}

:deep(.memory-events .change dd) {
  overflow-wrap: anywhere;
}

summary:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -2px;
  border-radius: var(--r-sm);
}

@container memory-page (max-width: 720px) {
  .dossier-toolbar {
    padding: 10px 16px;
  }
  .dossier-content {
    padding: 18px 16px 22px;
  }
  .dossier-history {
    flex-direction: column;
  }
}

@container memory-page (max-width: 560px) {
  .fact-block {
    grid-template-columns: minmax(0, 1fr);
    gap: 2px;
  }
  .fact-block dt {
    padding-top: 0;
  }
  .terminal {
    flex-direction: column;
    align-items: stretch;
    gap: 4px;
  }
}


</style>

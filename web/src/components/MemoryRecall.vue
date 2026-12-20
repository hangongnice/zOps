<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { getMemoryEnvironment, previewMemoryRecall, type FaultMemory, type RecallMatch } from '@/api/memory'
import { toErrorText } from '@/api/http'

const props = defineProps<{ teamId?: EntityId | null; memories: FaultMemory[] }>()
type EnvironmentHost = { hostId: number; name: string; os: string | null }
const emit = defineEmits<{ select: [id: number]; denied: [message: string]; hosts: [list: EnvironmentHost[]] }>()
const question = ref('')
const hostId = ref<number | null>(null)
const hosts = ref<EnvironmentHost[]>([])
const scopeError = ref('')
const matches = ref<RecallMatch[] | null>(null)
const error = ref('')
const busy = ref(false)
let request = 0
let active = true

async function loadHosts() {
  try {
    const r = await getMemoryEnvironment(props.teamId)
    if (!active) return
    if (r.code === 403) { emit('denied', r.message); return }
    if (r.code !== 0) throw new Error(r.message)
    hosts.value = r.data || []
    emit('hosts', hosts.value)
    scopeError.value = ''
  } catch (e) {
    if (active) scopeError.value = toErrorText(e, '主机列表加载失败')
  }
}
watch([question, hostId, () => props.memories], () => {
  request++
  matches.value = null
  error.value = ''
  busy.value = false
}, { flush: 'sync' })
async function preview() {
  if (!question.value.trim() || busy.value) return
  const current = ++request
  busy.value = true
  matches.value = null
  error.value = ''
  try {
    const r = await previewMemoryRecall(question.value.trim(), hostId.value, props.teamId)
    if (current !== request) return
    if (r.code === 403) {
      if (hostId.value == null) { emit('denied', r.message); return }
      hostId.value = null
      error.value = r.message
      void loadHosts()
      return
    }
    if (r.code !== 0) throw new Error(r.message)
    matches.value = r.data || []
  } catch (e) {
    if (current === request) error.value = toErrorText(e, '召回失败，请重试')
  } finally { if (current === request) busy.value = false }
}
onMounted(loadHosts)
onBeforeUnmount(() => { active = false; request++ })
</script>

<template>
  <section class="recall-board" aria-labelledby="recall-title">
    <search class="recall-form">
      <h2 id="recall-title">AI 经验检索</h2>
      <form aria-labelledby="recall-title" method="post" @submit.prevent="preview">
        <label class="query-line">
          <svg aria-hidden="true" viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.7"><circle cx="10" cy="10" r="6.5"/><path d="m15 15 5 5"/></svg>
          <input v-model="question" type="search" name="symptom" aria-label="故障描述" placeholder="输入故障症状，例如网站返回 502" maxlength="2000" enterkeyhint="search" required>
        </label>
        <select v-model="hostId" aria-label="召回范围" name="host">
          <option :value="null">通用经验</option>
          <option v-for="host in hosts" :key="host.hostId" :value="host.hostId">{{ host.name }} + 通用经验</option>
        </select>
        <button class="sk-btn" type="submit" :disabled="busy || !question.trim()">{{ busy ? '正在查找…' : '查找经验' }}</button>
      </form>
      <p v-if="scopeError" class="recall-error" role="alert">{{ scopeError }} <button type="button" class="link-btn" @click="loadHosts">重试</button></p>
    </search>
    <div v-if="matches !== null || error" class="recall-results" :class="{hit: matches?.length}" aria-live="polite">
      <p v-if="error" class="recall-error" role="alert">{{ error }}</p>
      <template v-else-if="matches?.length">
        <h3>命中 {{ matches.length }} 条可复用经验</h3>
        <ul><li v-for="match in matches" :key="match.id">
          <button type="button" @click="emit('select', match.id)">
            <strong>{{ match.symptom }}</strong>
            <span>{{ match.matchSource === 'FULLTEXT' ? '症状全文匹配' : '匹配词 · ' + (match.matchedTerms || []).join('、') }}</span>
            <span class="result-scope">{{ match.hostId == null ? '通用' : hosts.find(h => h.hostId === match.hostId)?.name || '主机 #' + match.hostId }}</span>
            <span class="result-revision">v{{ match.revision }} ↗</span>
          </button>
        </li></ul>
      </template>
      <p v-else>未命中经验。请调整症状描述或选择其他主机范围。</p>
    </div>
  </section>
</template>

<style scoped>
.recall-board {
  min-width: 0;
  font-size: var(--fs-sm);
}

.recall-form {
  display: block;
  padding: 6px 10px 6px 12px;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
  transition: border-color var(--dur-fast) var(--ease-out), box-shadow var(--dur-fast) var(--ease-out);
}

.recall-form:focus-within {
  border-color: var(--accent-border);
  box-shadow: 0 0 0 3px var(--accent-soft);
}

h2 {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip-path: inset(50%);
  white-space: nowrap;
}

h3,
p,
ul {
  margin: 0;
}

form {
  display: flex;
  align-items: center;
  gap: 10px;
}

.query-line {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
  color: var(--text-faint);
}

.query-line:focus-within {
  color: var(--accent);
}

.query-line svg {
  flex: none;
}

.query-line input {
  min-width: 0;
  width: 100%;
  height: 32px;
  border: 0;
  outline: 0;
  background: transparent;
  color: var(--text);
  font: inherit;
}

.query-line input::placeholder {
  color: var(--text-faint);
}

select {
  min-width: 0;
  max-width: 220px;
  height: 32px;
  padding: 0 28px 0 10px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-xs);
}

form button {
  height: 32px;
  min-height: 32px;
  padding: 0 14px;
  white-space: nowrap;
  border: 1px solid var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
  font-size: var(--fs-xs);
  font-weight: var(--fw-medium);
}

form button:hover:not(:disabled) {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--bg-card);
}

.recall-results {
  margin-top: 6px;
  padding: 10px 14px;
  max-height: min(240px, 28vh);
  overflow-y: auto;
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  color: var(--text-muted);
  box-shadow: var(--shadow-card);
}

.recall-results.hit {
  border-color: var(--accent-border);
}

h3 {
  font-size: var(--fs-xs);
  font-weight: var(--fw-strong);
  color: var(--accent);
  margin-bottom: 8px;
}

ul {
  list-style: none;
  padding: 0;
  border-top: 1px solid var(--border);
}

.recall-results li + li {
  border-top: 1px solid var(--border);
}

.recall-results li button {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 12px;
  width: 100%;
  padding: 10px 6px;
  border: 0;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text);
  text-align: left;
  font: inherit;
  cursor: pointer;
  overflow-wrap: anywhere;
  transition: background-color var(--dur-fast) var(--ease-out);
}

.recall-results li button:hover {
  background: var(--bg-hover);
}

.recall-results li strong {
  font-weight: var(--fw-medium);
}

.recall-results li span {
  color: var(--text-muted);
  font-size: var(--fs-2xs);
}

.result-scope {
  padding: 1px 7px;
  border-radius: var(--r-pill);
  background: var(--bg-subtle);
}

.recall-results li .result-revision {
  margin-inline-start: auto;
  color: var(--accent);
  font-variant-numeric: tabular-nums;
}

.recall-error {
  color: var(--danger-text, var(--danger));
  margin-top: 8px;
  font-size: var(--fs-xs);
}

button:focus-visible,
select:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

@container memory-page (max-width: 640px) {
  form {
    flex-wrap: wrap;
  }
  .query-line {
    flex-basis: 100%;
  }
  select {
    flex: 1;
    max-width: 100%;
  }
}


</style>

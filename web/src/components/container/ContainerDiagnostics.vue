<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { getContainerDiagnostics, getContainerRawOutput } from '@/api/container'
import { toErrorText } from '@/api/http'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'

const props = defineProps<{hostId:number; hostName:string}>()
const diagnostic = ref('')
const raw = ref('')
const busy = ref(false)
const rawBusy = ref(false)
const error = ref('')
const rawError = ref('')
const rawRead = ref(false)
let epoch = 0
async function read(kind: 'diagnostic' | 'raw') {
  const stamp = epoch, host = props.hostId
  const loading = kind === 'raw' ? rawBusy : busy
  const issue = kind === 'raw' ? rawError : error
  if (loading.value) return
  loading.value = true
  issue.value = ''
  try {
    const r = await (kind === 'raw' ? getContainerRawOutput(host) : getContainerDiagnostics(host))
    if (stamp !== epoch) return
    if (r.code !== 0 || typeof r.data?.text !== 'string') throw new Error(r.message || '未取得输出')
    if (kind === 'raw') { raw.value = r.data.text; rawRead.value = true }
    else diagnostic.value = r.data.text
  } catch (e) {
    if (stamp === epoch) issue.value = toErrorText(e, '读取失败')
  } finally { if (stamp === epoch) loading.value = false }
}
watch(() => props.hostId, () => {
  epoch++
  diagnostic.value = ''; raw.value = ''; error.value = ''; rawError.value = ''
  busy.value = false; rawBusy.value = false; rawRead.value = false
  void read('diagnostic')
}, {immediate:true})
onBeforeUnmount(() => { epoch++ })

const labels: Record<string,string> = { WHO:'SSH 身份', WHICH:'Docker 客户端', ENV:'连接环境', CTX:'Docker 上下文', INFO:'守护进程' }
const sections = computed(() => {
  const records: {name:string; lines:string[]}[] = []
  for (const line of diagnostic.value.split(/\r?\n/)) {
    const label = line.startsWith('@@') ? labels[line.slice(2).trim()] : undefined
    if (label) records.push({name:label,lines:[]})
    else if (line.trim()) {
      if (!records.length) records.push({name:'诊断输出',lines:[]})
      records[records.length-1]!.lines.push(line)
    }
  }
  return records
})
</script>

<template>
  <PanelCard title="连接诊断" :hint="hostName">
    <template #actions><button type="button" class="sk-btn" :disabled="busy" @click="read('diagnostic')">重新诊断</button></template>
    <PanelState v-if="busy" kind="loading" title="正在读取连接信息…" />
    <PanelState v-else-if="error" kind="error" title="读取连接诊断失败" :message="error" @retry="read('diagnostic')" />
    <dl v-else-if="sections.length" class="diag-record">
      <div v-for="(section,i) in sections" :key="i"><dt>{{ section.name }}</dt><dd><pre>{{ section.lines.join('\n') || '无输出' }}</pre></dd></div>
    </dl>
    <p v-else class="diag-muted">本次诊断未返回输出</p>
    <details v-if="diagnostic && !error && !busy"><summary>诊断原文</summary><pre tabindex="0">{{ diagnostic }}</pre></details>
  </PanelCard>
  <PanelCard title="概览命令原始输出">
    <template #actions><button type="button" class="sk-btn" :disabled="rawBusy" @click="read('raw')">{{ rawBusy ? '读取中…' : rawRead ? '重新读取原始输出' : '读取原始输出' }}</button></template>
    <p v-if="rawError" role="alert" class="diag-error">{{ rawError }}</p>
    <pre v-else-if="rawRead" tabindex="0" aria-label="概览命令原始输出">{{ raw || '命令未返回内容' }}</pre>
  </PanelCard>
</template>

<style scoped>
.diag-record {
  display: grid;
  margin: 0;
}

.diag-record > div {
  display: grid;
  grid-template-columns: minmax(104px, 18%) minmax(0, 1fr);
  gap: 12px;
  padding: 11px 0;
  border-bottom: 1px solid var(--border);
}

.diag-record > div:last-child {
  border-bottom: 0;
}

dt,
.diag-muted {
  color: var(--text-muted);
  font-size: var(--fs-xs);
  font-weight: var(--fw-medium);
}

dd {
  margin: 0;
  min-width: 0;
}

pre {
  font: var(--fs-xs)/1.6 var(--font-mono);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  overflow: auto;
  max-height: 22rem;
  margin: 0;
  color: var(--text);
}

details {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--border);
}

summary {
  cursor: pointer;
  color: var(--text-muted);
  font-size: var(--fs-xs);
  font-weight: var(--fw-medium);
}

summary:hover {
  color: var(--accent);
}

details pre {
  margin-top: 10px;
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
}

.diag-error {
  color: var(--danger-text, var(--danger));
  overflow-wrap: anywhere;
  font-size: var(--fs-xs);
}

@container container-space (max-width: 520px) {
  .diag-record > div {
    grid-template-columns: minmax(0, 1fr);
    gap: 4px;
  }
}
</style>

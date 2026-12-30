<script setup lang="ts">
import { computed } from 'vue'
import type { HostOutcome } from '@/utils/sessionHistory'
import { toolOutcome } from '@/composables/diagnoseTypes'
export interface ToolCardData {
  callId: string
  name: string
  command?: string
  purpose?: string
  done: boolean
  cancelled?: boolean
  unconfirmed?: boolean
  auditUnconfirmed?: boolean
  ok?: boolean
  exitCode?: number | null
  execMs?: number
  stdout?: string
  hostOutcomes?: HostOutcome[]
  stderr?: string
  errorMessage?: string
  /** true=只读命令，false=写操作，undefined=未知（老数据 / 人工审批路径） */
  readOnly?: boolean
}

const props = defineProps<{
  tool: ToolCardData
  flash?: boolean
  detailed?: boolean
}>()
const outcome = computed(() => toolOutcome(props.tool))
const failed = computed(() => outcome.value === 'failed')
const knownTools: Record<string, string> = {
  exec_command: '执行主机命令',
  exec_on_multiple_hosts: '多主机检查',
  library_script: '脚本库联查',
  search_memory: '查找历史经验',
  save_memory: '保存诊断偏好',
  list_hosts: '查询主机',
  spawn_subagents: '分派专家任务',
  web_search: '检索资料',
}
const hasDetails = computed(() => Boolean(props.tool.command || props.tool.errorMessage || props.tool.stdout ||
  props.tool.stderr || (props.tool.done && (props.tool.exitCode != null || props.tool.execMs != null || props.tool.name === 'spawn_subagents'))))
const hosts = computed(() => props.tool.hostOutcomes || [])
const good = computed(() => hosts.value.filter(h => h.status === 'ok').length)
const labels = { ok: '成功', failed: '失败', skipped: '未执行', unknown: '未返回' }
const outputOpen = computed(() => Boolean(props.detailed || (props.tool.done && failed.value && !hosts.value.length)))
const status = computed(() => props.tool.cancelled ? '已停止' : !props.tool.done ? '执行中…' :
  props.tool.unconfirmed ? '结果待核对' : failed.value ? '执行失败' :
  outcome.value === 'success' ? '执行完成' : '已返回 · 状态待核对')
</script>

<template>
  <div class="step" tabindex="-1" :class="{ failed: tool.done && failed, flash }" :data-call-id="tool.callId">
    <details :open="outputOpen && hasDetails">
      <summary class="step-head">
        <span class="tdot" aria-hidden="true" :class="!tool.done ? 'pulse' : failed ? 'bad' : outcome === 'success' ? 'ok' : 'unknown'">
          <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round">
            <path v-if="!tool.done" d="M8 4v4l2 1" /><path v-else-if="failed" d="m5 5 6 6m0-6-6 6"/>
            <path v-else-if="outcome === 'success'" d="m4 8 2.6 2.6L12 5"/><circle v-else cx="8" cy="8" r="1" />
          </svg>
        </span>
        <span class="tname" :title="tool.name">{{ tool.purpose || knownTools[tool.name] || tool.name }}</span>
        <span v-if="tool.readOnly === false" class="ttag write">写操作</span>
        <span v-else-if="tool.readOnly === true" class="ttag">只读</span>
        <span class="result">{{ hosts.length ? good + ' / ' + hosts.length + ' 台成功' : status }}</span>
        <svg class="chevron" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" aria-hidden="true"><path d="m4 6 4 4 4-4"/></svg>
      </summary>
      <div class="step-detail">
        <code v-if="tool.command" class="command"><span aria-hidden="true">$</span> {{ tool.command }}</code>
        <div v-if="tool.done && !tool.unconfirmed && (tool.exitCode != null || tool.execMs != null)" class="metrics">
          <span v-if="tool.exitCode != null">退出码 {{ tool.exitCode }}</span><span v-if="tool.execMs != null">{{ tool.execMs }}ms</span>
        </div>
        <template v-if="tool.name !== 'spawn_subagents'">
          <pre v-if="tool.errorMessage" class="tool-out err">{{ tool.errorMessage }}</pre>
          <pre v-if="tool.stdout" class="tool-out">{{ tool.stdout }}</pre>
          <pre v-if="tool.stderr" class="tool-out err">{{ tool.stderr }}</pre>
        </template>
        <p v-else-if="tool.done && !tool.unconfirmed">已分派专家，结果见下方回复。</p>
        <p v-if="!hasDetails">{{ tool.done ? '无附加输出' : '等待工具返回' }}</p>
      </div>
    </details>
    <p v-if="tool.auditUnconfirmed" class="receipt-notice" role="status">审计未确认，请先核对远端状态，避免重复执行。</p>
    <ul v-if="hosts.length" class="host-outcomes" aria-label="逐机执行结果">
      <li v-for="h in hosts" :key="h.hostId" :class="h.status">
        <b>{{ h.name || '#' + h.hostId }}</b><span>{{ labels[h.status] }}</span>
        <code v-if="h.detail">{{ h.detail }}</code>
      </li>
    </ul>
  </div>
</template>

<style scoped>
.host-outcomes { margin:2px 10px 12px; padding:0; list-style:none; display:grid; grid-template-columns:repeat(auto-fit,minmax(min(100%,200px),1fr)); gap:8px; }
.host-outcomes li { display:grid; grid-template-columns:minmax(0,1fr) auto; align-content:start; gap:5px 8px; padding:9px 10px; background:var(--bg-subtle); border:1px solid var(--card-border); border-inline-start:3px solid var(--border-strong); border-radius:var(--r-sm); min-width:0; overflow-wrap:anywhere; }
.host-outcomes li.ok { border-inline-start-color:var(--success); } .host-outcomes li.failed {border-inline-start-color:var(--danger);}
.host-outcomes li span {font-size:12px;} .host-outcomes .ok span {color:var(--success-text);} .host-outcomes .failed span {color:var(--danger-text);}
.host-outcomes code {grid-column:1/-1; color:var(--text-muted); white-space:pre-wrap; font:12px/1.5 var(--font-mono);}
.step { flex: 1; min-width: 0; border: 1px solid var(--border); border-left: 3px solid var(--border-strong); border-radius: 10px; background: var(--bg-card); color: var(--text-muted); transition: border-color var(--dur-fast), box-shadow var(--dur-fast); }
.step:hover { border-color: color-mix(in srgb, var(--accent) 28%, var(--border)); }
.step.failed { border-left-color: var(--danger); }
.step.flash, .step:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; border-radius: 10px; }
.step-head { display: flex; align-items: center; gap: 9px; min-height: 38px; padding: 4px 12px; list-style: none; cursor: pointer; border-radius: 9px; transition: background var(--dur-fast); }
.step-head::-webkit-details-marker { display: none; }
.step-head:hover, details[open] > summary { background: color-mix(in srgb, var(--bg-subtle) 72%, var(--bg-card)); }
.step-head:focus-visible { outline: 2px solid var(--accent); }
.tdot { display: grid; place-items: center; width: 20px; height: 20px; flex: none; border-radius: 50%; background: var(--bg-subtle); }
.tdot svg { width: 13px; height: 13px; }
.tdot.ok { color: var(--success); background: var(--success-soft); }
.tdot.unknown { color:var(--warn-text); background:var(--warn-soft); }
.receipt-notice {
  color:var(--warn-text);
  background:var(--warn-soft);
  border-inline-start:3px solid var(--warn-border);
  padding:8px 12px;
  margin:4px 0 8px;
  font-size:13px;
  line-height:1.6;
}
.tdot.bad, .failed .result { color: var(--danger); }
.tdot.bad { background: var(--danger-soft); }
.tdot.pulse { color: var(--accent); background: var(--accent-soft); animation: stepPulse 1.3s ease-in-out infinite; }
@keyframes stepPulse { 0%, 100% { box-shadow: 0 0 0 0 color-mix(in srgb, var(--accent) 32%, transparent); } 50% { box-shadow: 0 0 0 5px color-mix(in srgb, var(--accent) 0%, transparent); } }
.tname { min-width: 0; overflow-wrap: anywhere; font-size: 13.5px; font-weight: 500; color: var(--text); }
.ttag, .result, .metrics { font-size: 11.5px; }
.ttag { flex: none; padding: 1px 7px; border-radius: 999px; background: var(--bg-subtle); border: 1px solid var(--border); color: var(--text-muted); font-weight: 500; }
.ttag.write { color: var(--warn); background: var(--warn-soft); border-color: var(--warn-border); font-weight: 600; }
.result { margin-left: auto; text-align: right; font-variant-numeric: tabular-nums; }
.chevron { flex: none; transition: transform 180ms cubic-bezier(0.22, 1, 0.36, 1); }
details[open] .chevron { transform: rotate(180deg); }
.step-detail { display: grid; gap: 7px; padding: 8px 10px 12px 35px; min-width: 0; }
.command { overflow-wrap: anywhere; color: var(--text); white-space: pre-wrap; font: 13px/1.6 var(--font-mono); }
.command span { color: var(--text-muted); user-select: none; }
.metrics { display: flex; gap: 12px; font-variant-numeric: tabular-nums; }
.step-detail p { font-size: var(--fs-xs); margin: 0; }
.tool-out { min-width: 0; overflow: auto; max-height: 240px; margin: 0; padding: 9px 12px; border-radius: 6px; background: var(--term-bg); color: var(--term-text); font: 12px/1.65 var(--font-mono); white-space: pre; }
.tool-out.err { color: var(--term-err); }
@container (max-width: 600px) { .step-head { gap: 5px; padding-inline: 6px; } .step-detail { padding-left: 12px; } }
</style>

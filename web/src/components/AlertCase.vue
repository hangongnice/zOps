<script setup lang="ts">
import { computed } from 'vue'
import { priorityOf, priorityText } from '@/utils/alertPriority'
import type { AlertDiagnosis, AlertItem } from '@/api/alert'

const props = defineProps<{
  alert: AlertItem
  metric: string
  status: string
  admin: boolean
  diagnosing: boolean
  updating?: 'ack' | 'resolve'
}>()
defineEmits<{ diagnose: [alert: AlertItem]; update: [alert: AlertItem, action: 'ack' | 'resolve'] }>()
const diagnosisText: Record<AlertDiagnosis['status'], string> = {
  RUNNING: '诊断中', COMPLETED: '已有结论', INCONCLUSIVE: '证据不足', FAILED: '诊断失败',
}
const percentage = computed(() => ['cpu', 'mem', 'disk'].includes(props.alert.metric))
const unit = computed(() => percentage.value ? '%' : String(props.alert.metric) === 'ssh_failures' ? ' 次' : '')
const scale = computed(() => Math.max(percentage.value ? 100 : 1, props.alert.value ?? 0, props.alert.threshold ?? 0))
const difference = computed(() => {
  const {value,threshold} = props.alert
  if (value == null || threshold == null) return ''
  const delta = Math.round((value - threshold) * 100) / 100
  if (delta === 0) return value === threshold ? '等于阈值' : ''
  return (delta > 0 ? '高于阈值 ' : '低于阈值 ') + Math.abs(delta) + (percentage.value ? ' 个百分点' : unit.value)
})
const events = computed(() => {
  const a = props.alert
  const items = [{ label: '首次触发', at: a.firstAt }]
  if (a.lastAt && a.lastAt !== a.firstAt) items.push({ label: '最近触发', at: a.lastAt })
  if (a.ackAt) items.push({ label: a.ackBy ? a.ackBy + ' 确认' : '已确认', at: a.ackAt })
  if (a.resolvedAt) items.push({ label: '已恢复', at: a.resolvedAt })
  return items.filter(item => Number.isFinite(Date.parse(item.at))).sort((l, r) => Date.parse(l.at) - Date.parse(r.at))
})
</script>

<template>
  <article class="alert-case" :data-priority="priorityOf(alert)" :class="{ critical: alert.level === 'critical' }">
    <div class="case-meta">
      <span class="severity">{{ priorityText(alert) }}</span>
      <span class="case-state" :class="alert.status">{{ status }}</span><span class="case-id">#{{ alert.id }}</span>
    </div>
    <h2>{{ alert.ruleName || metric }}</h2>
    <div class="case-host">
      <span v-if="admin">{{ alert.hostName || '#' + alert.hostId }}</span>
      <RouterLink v-else class="host-link" :to="{ name: 'host-detail', params: { id: alert.hostId } }">{{ alert.hostName || '#' + alert.hostId }}</RouterLink>
      <RouterLink v-if="!admin && alert.canOperate" class="link-btn" :to="{ name: 'host-exec', query: { id: String(alert.hostId) } }">主机文件 ↗</RouterLink>
    </div>
    <section class="reading" aria-label="触发值与阈值">
      <div class="reading-head">
        <div><span>{{ metric }} · 最近触发值</span><strong>{{ alert.value ?? '—' }}<small v-if="alert.value != null">{{ unit }}</small></strong></div>
        <div><span>规则阈值 {{ alert.comparator ? {gt:'>',ge:'≥',lt:'<',le:'≤'}[alert.comparator] : '' }}</span><b>{{ alert.threshold ?? '—' }}{{ alert.threshold != null ? unit : '' }}</b></div>
      </div>
      <div v-if="alert.value != null && alert.threshold != null" class="scale" aria-hidden="true">
        <i :style="{ width: Math.max(0, alert.value) / scale * 100 + '%' }"/>
        <em :style="{ left: Math.max(0, alert.threshold) / scale * 100 + '%' }"/>
      </div>
      <div v-if="difference" class="difference">{{ difference }}</div>
    </section>
    <div v-if="alert.canOperate" class="case-actions">
      <button v-if="alert.status === 'open'" class="sk-btn sk-btn-primary" :disabled="!!updating" @click="$emit('update', alert, 'ack')">
        {{ updating === 'ack' ? '确认中…' : '确认' }}
      </button>
      <button v-if="!admin && (!alert.diagnosis || ['FAILED', 'INCONCLUSIVE'].includes(alert.diagnosis.status))"
        class="sk-btn sk-btn-ai" :disabled="diagnosing" @click="$emit('diagnose', alert)">
        {{ diagnosing ? '正在发起…' : alert.diagnosis ? '重试' : 'AI 诊断' }}
      </button>
      <button v-if="alert.status !== 'resolved'" class="sk-btn sk-btn-ghost resolve-action" aria-haspopup="dialog"
        :disabled="!!updating" @click="$emit('update', alert, 'resolve')">
        {{ updating === 'resolve' ? '处理中…' : '标记恢复' }}
      </button>
    </div>
    <slot/>
    <section v-if="!admin && alert.canOperate && alert.diagnosis" class="diagnosis" aria-live="polite">
      <h3>AI 诊断 <span>{{ diagnosisText[alert.diagnosis.status] }}</span></h3>
      <p v-if="alert.diagnosis.summary">{{ alert.diagnosis.summary }}</p>
      <RouterLink v-if="alert.diagnosis.sessionId" class="link-btn" :to="{ name: 'diagnose', query: { session: String(alert.diagnosis.sessionId) } }">查看会话</RouterLink>
    </section>
    <p v-if="alert.note" class="case-note">{{ alert.note }}</p>
    <section v-if="events.length" class="history">
      <h3>事件时间线 <span>累计触发 {{ alert.fireCount }} 次</span></h3>
      <ol><li v-for="event in events" :key="event.label">
        <span>{{ event.label }}</span>
        <time :datetime="event.at">{{ new Date(event.at).toLocaleString('zh-CN', { hour12: false }) }}</time>
      </li></ol>
    </section>
  </article>
</template>

<style scoped>
.alert-case { --signal: var(--warn); --ink: var(--warn-text); --signal-bg: var(--warn-soft); min-width: 0; padding: 20px 24px; overflow-wrap: anywhere; font-variant-numeric:tabular-nums; }
.alert-case.critical { --signal: var(--danger); --ink: var(--danger-text); --signal-bg: var(--danger-soft); }
.alert-case[data-priority="P0"] .severity { background:var(--danger-text,var(--danger)); color:var(--bg-card); }
.alert-case[data-priority="P3"] { --ink:var(--text-muted); --signal:var(--text-muted); --signal-bg:var(--bg-subtle); }
.case-meta, .case-host, .case-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 12px; }
.case-meta, .case-host { color: var(--text-muted); font-size: var(--fs-sm); }
.severity { color: var(--ink); background: var(--signal-bg); border-radius: 4px; padding: 2px 8px; font-weight: 600; }
.case-id { margin-left: auto; font:13px var(--font-mono); }
.case-state { font-weight:550; }
.case-state.resolved { color:var(--success); }
.case-state.ack { color:var(--accent); }
h2 { margin: 9px 0 4px; font-size: 22px; line-height: 1.4; }
h3 { display: flex; align-items: baseline; flex-wrap: wrap; gap: 6px 12px; font-size: 15px; margin: 0 0 12px; }
h3 span { color: var(--text-muted); font-size: 12px; font-weight: 400; }
.host-link { color: var(--accent); text-decoration:none; }
.host-link:hover { text-decoration:underline; }
.reading { margin: 14px 0; border: 1px solid var(--card-border); background: var(--bg-subtle); padding: 14px 16px 11px; border-radius: 12px; }
.reading-head { display: grid; grid-template-columns: minmax(0,1.45fr) minmax(0,1fr); align-items: end; gap: 12px; }
.reading-head div { display: grid; gap: 4px; min-width:0; }
.reading-head div:last-child { text-align:right; }
.difference { margin-top:9px; font-size:12.5px; font-weight:550; color:var(--text-muted); }
.reading-head span { color:var(--text-muted); font-size:var(--fs-sm); line-height:1.5; text-wrap:balance; }
.reading strong, .reading b { font-family: var(--font-mono); font-variant-numeric: tabular-nums; line-height: 1.2; }
.reading strong { font-size: 30px; font-weight: 630; color:var(--ink); }
.reading small, .reading b { font-size: 21px; font-weight: 550; }
.scale { position: relative; height: 6px; background: var(--border-strong); border-radius: 4px; margin: 14px 0 2px; }
.scale i { display: block; height: 100%; background: var(--signal); border-radius: inherit; }
.scale em { position: absolute; top: -4px; width: 2px; height: 14px; background: var(--text); transform: translateX(-1px); }
.case-actions:not(:has(button)) { display:none; }
.case-actions button { min-width:76px; }
.case-actions .resolve-action {margin-inline-start:auto;color:var(--text-muted)}
.case-actions button:focus-visible {outline:2px solid var(--accent);outline-offset:2px}
.case-actions .sk-btn-ai {color:var(--accent)}
.diagnosis, .history { border-top: 1px solid var(--border); margin-top: 18px; padding-top: 16px; }
.diagnosis p, .case-note { white-space: pre-wrap; }
.history ol { list-style: none; margin: 0; padding: 0; }
.history li { display: flex; flex-wrap: wrap; gap: 2px 16px; justify-content: space-between; position: relative; padding: 0 0 12px 16px; margin-left: 3px; border-left: 1px solid var(--border-strong); }
.history li::before { content: ''; position: absolute; left: -4px; top: 6px; width: 7px; height: 7px; border-radius: 50%; background: var(--accent); }
.history li:last-child { border-color: transparent; padding-bottom: 0; }
time { color: var(--text-muted); font: 12px/1.7 var(--font-mono); }
@container alert-space (max-width: 760px) {
  .alert-case {padding:10px 14px 15px}
  .alert-case h2 {font-size:19px}
  .reading {padding:12px;margin:12px 0}
  .reading strong {font-size:26px}
  .reading small,.reading b {font-size:18px}
  .case-actions .sk-btn {min-height:42px;flex:1;padding-inline:6px;white-space:nowrap}
  .case-actions {gap:8px}
  .history li {margin-left:4px}
}
</style>

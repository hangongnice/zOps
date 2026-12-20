<script setup lang="ts">
import { computed } from 'vue'
import type { MemoryEvent } from '@/api/memory'
const props = defineProps<{ events: MemoryEvent[]; browse?: boolean; actions?: string[] }>()
const visible = computed(() => props.events.map((event, index) => ({event, index})).filter(({event}) => !props.actions || props.actions.includes(event.action)))
defineEmits<{ select: [id: number] }>()
const labels: Record<string, string> = {
  CREATED: '新增经验', REVISED: '修订经验', VERIFIED: '验证通过', REFERENCED: '诊断载入',
  MATCHED: '现场支持', EXCLUDED: '本轮排除', UNDETERMINED: '证据不足',
  REVIEWED: '复盘完成', ENABLED: '启用', DISABLED: '停用', BASELINE: '历史版本',
}
const fields = [
  ['symptom', '症状'], ['rootCause', '根因'], ['applicability', '适用条件'], ['procedure', '排查步骤'],
  ['evidence', '确认依据'], ['verifyCommand', '复查命令'], ['fixCommand', '修复命令'],
] as const
const revisions = computed(() => props.events.map((event, index) => {
  if (event.action !== 'REVISED') return []
  const previous = props.events.slice(index + 1).find(e =>
    e.memoryId === event.memoryId && e.revision === event.revision - 1)
  if (!previous?.snapshot || !event.snapshot) return []
  return fields.flatMap(([key, label]) =>
    key in previous.snapshot && key in event.snapshot && previous.snapshot[key] !== event.snapshot[key]
      ? [{ label, before: previous.snapshot[key], after: event.snapshot[key] }] : [])
}))
</script>

<template>
  <ol class="memory-events">
    <li v-for="{event, index} in visible" :key="event.id">
      <div class="event-meta">
        <strong class="event-action">{{ labels[event.action] || event.action }}</strong>
        <span class="event-rev">v{{ event.revision }}</span>
        <time :datetime="event.createdAt">{{ new Date(event.createdAt).toLocaleString('zh-CN') }}</time>
        <div v-if="browse || (event.sourceAccessible && event.sessionId)" class="event-links">
          <button v-if="browse" class="link-btn" @click="$emit('select', event.memoryId)">查看档案</button>
          <RouterLink v-if="event.sourceAccessible && event.sessionId" class="link-btn"
            :to="{ name: 'diagnose', query: { session: String(event.sessionId) } }">来源会话</RouterLink>
        </div>
      </div>
      <b v-if="browse" class="event-subject">{{ event.snapshot?.symptom || '经验 #' + event.memoryId }}</b>
      <p>{{ event.note }}</p>
      <details v-if="revisions[index]?.length">
        <summary>修订对照 · {{ revisions[index].length }} 项变更</summary>
        <div v-for="change in revisions[index]" :key="change.label" class="change">
          <strong>{{ change.label }}</strong>
          <dl><dt>v{{ event.revision - 1 }}</dt><dd>{{ change.before || '未填写' }}</dd>
            <dt>v{{ event.revision }}</dt><dd>{{ change.after || '已清空' }}</dd></dl>
        </div>
      </details>
      <details v-if="event.snapshot && ['CREATED', 'REVISED', 'BASELINE'].includes(event.action)">
        <summary>查看当时的经验</summary>
        <dl class="snapshot-dl">
          <template v-for="[key, label] in fields" :key="key">
            <template v-if="event.snapshot[key]"><dt>{{ label }}</dt><dd>{{ event.snapshot[key] }}</dd></template>
          </template>
        </dl>
      </details>
    </li>
  </ol>
</template>

<style scoped>
.memory-events {
  list-style: none;
  padding: 0;
  margin: 0;
}

li {
  position: relative;
  padding: 0 0 16px 22px;
  margin-inline-start: 4px;
  border-inline-start: 1px solid var(--border-strong);
  overflow-wrap: anywhere;
}

li:last-child {
  border-inline-start-color: transparent;
  padding-bottom: 4px;
}

li::before {
  content: '';
  position: absolute;
  top: 6px;
  inset-inline-start: -4.5px;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--accent);
  box-shadow: 0 0 0 3px var(--bg-card);
}

.event-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
}

.event-action {
  padding: 2px 8px;
  border: 1px solid var(--accent-border);
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent);
  font-size: var(--fs-2xs);
  font-weight: var(--fw-medium);
  line-height: 1.4;
}

.event-rev {
  color: var(--text-muted);
  font-size: var(--fs-2xs);
  font-weight: var(--fw-medium);
  font-variant-numeric: tabular-nums;
}

time {
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  font-variant-numeric: tabular-nums;
}

.event-links {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-inline-start: auto;
}

.event-links .link-btn {
  font-size: var(--fs-2xs);
  padding: 2px 8px;
  text-decoration: none;
}

.event-subject {
  display: block;
  margin: 6px 0 3px;
  font-size: var(--fs-base);
  font-weight: var(--fw-strong);
  line-height: 1.5;
  color: var(--text);
  max-width: 72ch;
}

p {
  margin: 3px 0 6px;
  color: var(--text-muted);
  font-size: var(--fs-xs);
  line-height: 1.6;
  white-space: pre-wrap;
  max-width: 72ch;
}

details {
  margin-top: 8px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
}

summary {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  padding: 8px 12px;
  list-style: none;
  font-size: var(--fs-xs);
  font-weight: var(--fw-medium);
  color: var(--text-muted);
}

summary::-webkit-details-marker,
summary::marker {
  display: none;
  content: '';
}

summary::before {
  content: '';
  width: 5px;
  height: 5px;
  border-inline-end: 1.5px solid var(--text-faint);
  border-bottom: 1.5px solid var(--text-faint);
  transform: rotate(-45deg);
  transition: transform var(--dur-fast) var(--ease-out);
  flex: none;
}

details[open] > summary::before {
  transform: rotate(45deg);
}

summary:hover {
  color: var(--accent);
}

dl {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr);
  gap: 8px 14px;
  margin: 0;
}

.snapshot-dl {
  padding: 10px 12px 12px;
  border-top: 1px solid var(--border);
  background: var(--bg-card);
  border-radius: 0 0 var(--r-sm) var(--r-sm);
}

dt {
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  font-weight: var(--fw-medium);
}

dd {
  margin: 0;
  color: var(--text);
  font-size: var(--fs-xs);
  line-height: 1.6;
  white-space: pre-wrap;
}

.change {
  background: var(--bg-card);
  border-inline-start: 2px solid var(--accent);
  padding: 8px 10px;
  margin: 6px;
  border-radius: var(--r-sm);
}

.change dl {
  margin: 8px 0 0;
}

.change dt {
  font-family: var(--font-mono);
}


</style>

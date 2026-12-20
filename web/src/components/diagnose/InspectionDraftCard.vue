<script setup lang="ts">
import { workspaceKey } from '@/utils/workspace'
import { computed, ref, watch } from 'vue'
import { toErrorText } from '@/api/http'
import { createPolicy, newInspectionCreationKey } from '@/api/inspection'
import type { InspectionDraft } from '@/utils/genui'

const props = defineProps<{
  spec: InspectionDraft
  context?: { sessionId: number; hosts: ReadonlyArray<{ id: number; name: string }>; busy?: boolean }
}>()

const body = computed(() => ({
  name: props.spec.name,
  hostIds: props.spec.hostIds.join(','),
  focus: props.spec.focus,
  cronExpr: props.spec.cronExpr,
  enabled: 1,
  mailNotify: Number(props.spec.mailNotify),
}))
const targets = computed(() => props.spec.hostIds.map((id) => props.context?.hosts.find((h) => h.id === id)))
const missingTarget = computed(() => targets.value.some((h) => !h))
const saving = ref(false)
const saved = ref(false)
const error = ref('')
let requestKey = ''

const storageKey = computed(() => {
  if (!props.context) return ''
  // Store only the request key and outcome. The server independently checks the full payload on retry.
  let hash = 14695981039346656037n
  for (const char of JSON.stringify(body.value)) {
    hash = BigInt.asUintN(64, (hash ^ BigInt(char.codePointAt(0)!)) * 1099511628211n)
  }
  return workspaceKey(`aiops.inspection.chat:${props.context.sessionId}:${hash.toString(16)}`)
})

watch(storageKey, (key) => {
  requestKey = ''
  saved.value = false
  error.value = ''
  if (!key) return
  try {
    const [request, outcome] = (sessionStorage.getItem(key) ?? '').split(':')
    requestKey = request
    saved.value = outcome === 'saved'
  } catch { /* The current card can still retry using the same key. */ }
}, { immediate: true })

function remember(key: string, value: string) {
  try { sessionStorage.setItem(key, value) } catch { /* In-memory state still permits retry. */ }
}

async function save() {
  if (!props.context || props.context.busy || missingTarget.value || saving.value || saved.value) return
  const key = storageKey.value
  const request = requestKey ||= newInspectionCreationKey()
  remember(key, request)
  saving.value = true
  error.value = ''
  try {
    const result = await createPolicy(body.value, request)
    if (result.code !== 0) throw new Error(result.message || '巡检策略保存失败')
    remember(key, request + ':saved')
    if (storageKey.value === key) saved.value = true
  } catch (e) {
    if (storageKey.value === key) error.value = toErrorText(e, '保存结果暂未确认，请重试')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <section class="inspection-draft" aria-label="AI 定时任务">
    <strong>{{ spec.name }}</strong>
    <dl>
      <dt>目标主机</dt>
      <dd>{{ spec.hostIds.map((id, i) => targets[i]?.name || `#${id}`).join('、') }}</dd>
      <dt>执行计划</dt>
      <dd>{{ spec.scheduleText }} <code>{{ spec.cronExpr }}</code></dd>
      <dt>检查范围</dt>
      <dd class="focus">{{ spec.focus }}</dd>
      <dt>异常邮件</dt>
      <dd>{{ spec.mailNotify ? '开启' : '关闭' }}</dd>
    </dl>
    <template v-if="context">
      <p v-if="error || (!context.busy && !saved && missingTarget)" role="alert" class="error">
        {{ error || '目标主机不可用，请让 AI 重新核对主机。' }}
      </p>
      <div v-if="saved" class="actions">
        <span role="status">已保存</span>
        <RouterLink class="sk-btn sk-btn-ghost" :to="{ name: 'schedules' }">查看计划任务</RouterLink>
      </div>
      <button v-else type="button" class="sk-btn sk-btn-primary"
        :disabled="context.busy || saving || missingTarget" @click="save">
        {{ saving ? '保存中…' : '保存任务' }}
      </button>
    </template>
  </section>
</template>

<style scoped>
.inspection-draft { margin: 4px 0 16px; padding: 14px 16px; border: 1px solid var(--border); border-radius: var(--r-md); background: var(--bg-input); }
dl { display: grid; grid-template-columns: max-content minmax(0, 1fr); gap: 6px 16px; margin: 10px 0 14px; }
dt { color: var(--text-muted); }
dd { margin: 0; overflow-wrap: anywhere; }
.focus { white-space: pre-wrap; }
.actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.error { color: var(--danger); margin: 0 0 8px; }
</style>

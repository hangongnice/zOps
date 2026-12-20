<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { ref, watch } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { getMe } from '@/api/user'
import { acceptHandoff, getHandoff, reviewHandoff, type HandoffItem } from '@/api/handoff'

const props = defineProps<{ modelValue: boolean; handoffId: EntityId | null }>()
const emit = defineEmits<{ (e: 'update:modelValue', value: boolean): void; (e: 'changed'): void }>()
const item = ref<HandoffItem | null>(null)
const myId = ref<number | null>(null)
const loading = ref(false)
const busy = ref(false)
const error = ref('')
let seq = 0
async function load() {
  const version = ++seq
  item.value = null; myId.value = null; error.value = ''
  if (!props.modelValue || props.handoffId == null) return
  const id = props.handoffId
  loading.value = true
  try {
    const [resp, me] = await Promise.all([getHandoff(id), getMe()])
    if (version !== seq) return
    if (resp.code !== 0) { error.value = resp.message || '无法访问交接记录'; return }
    item.value = resp.data
    if (me.code === 0) myId.value = me.data.id
  } catch (e) { if (version === seq) error.value = toErrorText(e, '无法访问交接记录') }
  finally { if (version === seq) loading.value = false }
}
watch(() => [props.modelValue, props.handoffId], () => void load(), { immediate: true })
async function act(action: 'accept' | 'review') {
  if (busy.value || !item.value) return
  const id = item.value.id, version = seq
  busy.value = true
  try {
    const resp = await (action === 'accept' ? acceptHandoff(id) : reviewHandoff(id))
    if (version !== seq) return
    if (resp.code !== 0) { ElMessage.error(resp.message || '操作失败'); return }
    item.value = resp.data
    emit('changed')
  } catch (e) { if (version === seq) ElMessage.error(toErrorText(e, '操作失败')) }
  finally { busy.value = false }
}
const status = (s: string) => ({ PENDING: '待接手', ACCEPTED: '已接手', REVIEWED: '已复核', CLOSED: '已关闭' } as Record<string, string>)[s] || s
</script>

<template>
  <el-dialog :model-value="modelValue" title="诊断交接" width="min(720px, 94vw)" align-center append-to-body @update:model-value="emit('update:modelValue', $event)">
    <div v-if="loading">正在加载…</div>
    <div v-else-if="error" role="alert">{{ error }} <el-button size="small" @click="load">重试</el-button></div>
    <template v-else-if="item">
      <p><b>{{ item.hostName }}</b> · {{ item.senderName }} → {{ item.recipientName }} · {{ status(item.status) }}</p>
      <h3>模型推断 · 未独立核实</h3><p class="text">{{ item.rootCause }}</p>
      <h3>原始证据摘录 · 已脱敏</h3>
      <div v-for="evidence in item.evidence" :key="evidence.callId" class="evidence">
        <b>{{ evidence.command }}</b><pre>{{ evidence.stdout }}<template v-if="evidence.stderr">{{ '\n' + evidence.stderr }}</template></pre>
      </div>
      <template v-if="item.responsibilityChanges?.length">
        <h3>责任变更</h3>
        <p v-for="change in item.responsibilityChanges" :key="change.id">{{ new Date(change.changedAt).toLocaleString() }} · {{ change.oldRecipientName }}（{{ status(change.oldStatus) }}） → {{ change.newRecipientName || '关闭' }} · {{ change.operatorId ? '操作人 #' + change.operatorId : '历史记录整理' }}</p>
      </template>
      <h3>下一步</h3><p class="text">{{ item.nextStep }}</p>
    </template>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">关闭</el-button>
      <el-button v-if="item && item.recipientId === myId && item.status === 'PENDING'" type="primary" :loading="busy" @click="act('accept')">接手</el-button>
      <el-button v-if="item && item.recipientId === myId && item.status === 'ACCEPTED'" type="primary" :loading="busy" @click="act('review')">已复核</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.text { white-space:pre-wrap; overflow-wrap:anywhere; }
.evidence { padding:10px 0; border-bottom:1px solid var(--border); }
.evidence pre { max-height:180px; overflow:auto; white-space:pre-wrap; overflow-wrap:anywhere; }
</style>

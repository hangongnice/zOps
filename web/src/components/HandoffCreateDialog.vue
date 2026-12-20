<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { createHandoff, handoffOptions, type HandoffOptions } from '@/api/handoff'

const props = defineProps<{ modelValue: boolean; sessionId: number | null; reportId: number | null }>()
const emit = defineEmits<{ (e: 'update:modelValue', value: boolean): void }>()
const options = ref<HandoffOptions | null>(null)
const selected = ref<string[]>([])
const recipientId = ref<number | null>(null)
const nextStep = ref('')
const error = ref('')
const loading = ref(false)
const saving = ref(false)
let seq = 0

async function load() {
  const version = ++seq
  options.value = null; selected.value = []; recipientId.value = null; nextStep.value = ''; error.value = ''
  if (!props.modelValue || props.sessionId == null || props.reportId == null) return
  const sessionId = props.sessionId, reportId = props.reportId
  loading.value = true
  try {
    const resp = await handoffOptions(sessionId, reportId)
    if (version !== seq) return
    if (resp.code !== 0) { error.value = resp.message || '无法加载交接资料'; return }
    options.value = resp.data
  } catch (e) {
    if (version === seq) error.value = toErrorText(e, '无法加载交接资料')
  } finally { if (version === seq) loading.value = false }
}
watch(() => [props.modelValue, props.sessionId, props.reportId], () => void load(), { immediate: true })

async function submit() {
  if (saving.value || props.sessionId == null || props.reportId == null) return
  if (!recipientId.value || !selected.value.length || !nextStep.value.trim()) {
    ElMessage.warning('请选择接手人、证据并填写下一步')
    return
  }
  const version = seq
  saving.value = true
  try {
    const resp = await createHandoff({ sessionId: props.sessionId, reportId: props.reportId,
      recipientId: recipientId.value, evidenceCallIds: selected.value, nextStep: nextStep.value.trim() })
    if (version !== seq) return
    if (resp.code !== 0) { ElMessage.error(resp.message || '交接失败'); return }
    ElMessage.success('已移交至团队')
    emit('update:modelValue', false)
  } catch (e) { if (version === seq) ElMessage.error(toErrorText(e, '交接失败')) }
  finally { saving.value = false }
}
</script>

<template>
  <el-dialog :model-value="modelValue" title="交给团队" width="min(720px, 94vw)" align-center append-to-body @update:model-value="emit('update:modelValue', $event)">
    <div v-if="loading">正在加载…</div>
    <div v-else-if="error" role="alert">{{ error }} <el-button size="small" @click="load">重试</el-button></div>
    <template v-else-if="options">
      <p><b>{{ options.hostName }}</b> · 模型推断，未独立核实</p>
      <p class="inference">{{ options.rootCause }}</p>
      <el-select v-model="recipientId" placeholder="选择接手人" style="width: 100%">
        <el-option v-for="person in options.recipients" :key="person.id" :value="person.id" :label="person.nickname || person.username" />
      </el-select>
      <div v-if="!options.recipients.length" class="empty">暂无可接手的运维人员或组长</div>
      <h3 v-if="options.evidence.length">证据摘录 · 已脱敏</h3>
      <div v-if="!options.evidence.length" class="empty">暂无可核验的单主机只读证据</div>
      <label v-for="item in options.evidence" :key="item.callId" class="evidence">
        <input v-model="selected" type="checkbox" :value="item.callId" />
        <span><b>{{ item.command }}</b><pre>{{ item.stdout || item.stderr }}</pre></span>
      </label>
      <el-input v-model="nextStep" type="textarea" :rows="3" maxlength="1000" placeholder="下一步需要核查什么" />
    </template>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="!options || loading || saving" @click="submit">交接</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.inference { white-space:pre-wrap; overflow-wrap:anywhere; }
.empty { padding:10px 0; color:var(--text-muted); }
.evidence { display:flex; align-items:flex-start; gap:8px; padding:10px 0; border-bottom:1px solid var(--border); }
.evidence span { min-width:0; flex:1; }
.evidence pre { max-height:130px; overflow:auto; white-space:pre-wrap; overflow-wrap:anywhere; }
</style>

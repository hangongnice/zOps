<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { getBlockedCommandSettings, saveBlockedCommands } from '@/api/terminal'
import { toErrorText } from '@/api/http'
import { ElMessage } from '@/plugins/element-plus'

const canEdit = ref(false)
const rules = ref('')
const error = ref('')
const loading = ref(false)
const saving = ref(false)

async function load() {
  if (loading.value) return
  loading.value = true
  canEdit.value = false
  error.value = ''
  try {
    const result = await getBlockedCommandSettings()
    if (result.code !== 0 || !result.data) throw new Error(result.message || '读取拦截规则失败')
    canEdit.value = result.data.canEdit === true
    if (canEdit.value) rules.value = (result.data.items || []).join('\n')
  } catch (e) {
    error.value = toErrorText(e, '读取拦截规则失败，请重试')
  } finally { loading.value = false }
}

async function save() {
  if (!canEdit.value || saving.value) return
  saving.value = true
  try {
    const result = await saveBlockedCommands(rules.value.split('\n').map(line => line.trim()).filter(Boolean))
    if (result.code !== 0) throw new Error(result.message || '保存失败')
    rules.value = (result.data || []).join('\n')
    ElMessage.success('受控命令拦截规则已保存')
  } catch (e) { ElMessage.error(toErrorText(e, '保存失败')) }
  finally { saving.value = false }
}
onMounted(load)
</script>

<template>
  <section v-if="canEdit || error" class="blocked-settings" aria-label="受控命令拦截">
    <h3>受控命令拦截</h3>
    <p v-if="error" role="alert">{{ error }} <button type="button" class="sk-btn" :disabled="loading" @click="load">重试</button></p>
    <form v-if="canEdit" aria-label="受控命令拦截规则" @submit.prevent="save">
      <p>仅受控命令；交互终端不适用。</p>
      <textarea v-model="rules" name="blockedCommands" aria-label="受控命令禁止片段，每行一条" placeholder="每行一个禁止片段" rows="5" maxlength="2000" :disabled="saving" spellcheck="false" />
      <button type="submit" class="sk-btn sk-btn-primary" :disabled="saving">{{ saving ? '保存中…' : '保存规则' }}</button>
    </form>
  </section>
</template>

<style scoped>
.blocked-settings { margin-top: 24px; padding-top: 20px; border-top: 1px solid var(--border); }
.blocked-settings h3 { margin: 0 0 8px; font-size: var(--fs-base); }
.blocked-settings p { margin: 0 0 10px; color: var(--text-muted); font-size: var(--fs-sm); }
.blocked-settings textarea { display: block; box-sizing: border-box; width: 100%; max-width: 600px; margin-bottom: 10px; padding: 10px; border: 1px solid var(--border-strong); border-radius: var(--r-sm); background: var(--bg-input); color: var(--text); font: inherit; resize: vertical; }
</style>

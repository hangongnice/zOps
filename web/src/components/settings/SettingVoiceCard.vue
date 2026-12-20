<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { configureSpeech, type LlmConfig } from '@/api/llm'
import { toUserMessage } from '@/api/http'
import PanelState from '@/components/panel/PanelState.vue'
import RIcon from '@/ridge/RIcon.vue'

const props = defineProps<{ config: LlmConfig | null; loading: boolean; error: string }>()
const emit = defineEmits<{ saved: [value: LlmConfig]; retry: [] }>()
const enabledDraft = ref<boolean | null>(null)
const key = ref('')
const keyVisible = ref(false)
const saving = ref(false)
const notice = ref('')
const failure = ref('')
let alive = true
onBeforeUnmount(() => { alive = false })
const enabled = computed(() => enabledDraft.value ?? (props.config?.speechEnabled === true))
const switchChanged = computed(() => enabled.value !== !!props.config?.speechEnabled)
const dirty = computed(() => switchChanged.value || !!key.value.trim())
const needsKey = computed(() => enabled.value && !props.config?.speechKeyConfigured && !key.value.trim())
const switchLabel = computed(() => {
  if (switchChanged.value) return enabled.value ? '待开启' : '待关闭'
  return enabled.value ? '已开启' : '已关闭'
})

function edit() {
  notice.value = ''
  failure.value = ''
  if (!key.value) keyVisible.value = false
}
function hideKeyOnExit(event: FocusEvent) {
  const target = event.relatedTarget
  if (!(target instanceof Node) || !(event.currentTarget as HTMLElement).contains(target)) keyVisible.value = false
}
async function save() {
  if (!props.config || props.loading || !dirty.value || saving.value || needsKey.value) return
  const supplied = key.value.trim()
  saving.value = true
  keyVisible.value = false
  edit()
  try {
    const result = await configureSpeech(enabled.value, supplied || undefined)
    if (result.code !== 0 || !result.data) throw new Error(result.message || '保存语音设置失败')
    if (!alive) return
    emit('saved', result.data)
    key.value = ''
    enabledDraft.value = null
    notice.value = '语音设置已保存'
  } catch (e) {
    if (!alive) return
    const message = toUserMessage(e, '保存语音设置失败')
    failure.value = supplied ? message.replaceAll(supplied, '***') : message
  } finally { if (alive) saving.value = false }
}
</script>
<template>
  <section class="voice-panel" aria-labelledby="voice-title">
    <header>
      <span class="mark"><RIcon name="radio" :size="22" /></span>
      <div class="heading">
        <h2 id="voice-title">语音输入</h2>
        <p>在运维助手中使用 DeepSeek 语音识别，将录音转成可编辑的文字。</p>
      </div>
      <label v-if="config" class="toggle" :class="{ pending: switchChanged }">
        <span>{{ switchLabel }}</span>
        <input type="checkbox" role="switch" class="setting-switch" aria-label="启用语音输入"
          :checked="enabled" :disabled="saving || loading"
          @change="enabledDraft = ($event.target as HTMLInputElement).checked; edit()" />
      </label>
    </header>
    <PanelState v-if="!config && error" kind="error" title="读取语音设置失败" :message="error" @retry="emit('retry')" />
    <PanelState v-else-if="!config" kind="loading" title="正在读取语音设置…" />
    <form v-else @submit.prevent="save">
      <div class="voice-grid">
        <div class="credential">
          <div class="key-heading">
            <label for="speech-key">个人 DeepSeek API Key</label>
            <span v-if="key.trim()" class="pending">新密钥待保存</span>
            <span v-else-if="config.speechKeyConfigured" class="configured"><RIcon name="circle-check" :size="15" />已配置</span>
            <span v-else :class="{ missing: needsKey }">未配置</span>
          </div>
          <div @focusout="hideKeyOnExit">
            <el-input id="speech-key" v-model="key" :disabled="saving || loading"
              :type="keyVisible ? 'text' : 'password'" autocomplete="new-password" :spellcheck="false"
              aria-describedby="speech-key-help" :aria-required="enabled && !config.speechKeyConfigured"
              :placeholder="config.speechKeyConfigured ? '留空沿用现有密钥' : '输入 DeepSeek API Key'" @input="edit">
              <template #prefix><RIcon name="key-round" :size="16" /></template>
              <template #suffix>
                <button v-if="key" type="button" class="link-btn reveal" :disabled="saving || loading"
                  :aria-label="keyVisible ? '隐藏新密钥' : '显示新密钥'" @click="keyVisible = !keyVisible">
                  {{ keyVisible ? '隐藏' : '显示' }}
                </button>
              </template>
            </el-input>
          </div>
          <p id="speech-key-help">优先使用个人 DeepSeek 联网检索密钥，未配置时沿用已保存的 DeepSeek 模型密钥。</p>
          <p class="key-impact" :class="{ pending: key.trim() }">
            <RIcon name="link-2" :size="16" />保存新密钥会同步更新联网检索密钥。
          </p>
        </div>
        <aside aria-labelledby="speech-usage">
          <h3 id="speech-usage">录音与计费</h3>
          <p><RIcon name="clock" :size="16" />选择运维目标后，点击输入框旁的麦克风开始录音。单次最长 2 分钟。</p>
          <p><RIcon name="cloud-upload" :size="16" />录音会分段发送给 DeepSeek，按当前账号的语音识别用量计费。</p>
        </aside>
      </div>
      <footer>
        <button class="sk-btn sk-btn-primary" type="submit" :disabled="saving || loading || !dirty || needsKey">
          {{ saving ? '正在保存…' : '保存语音设置' }}
        </button>
        <span v-if="failure" role="alert">{{ failure }}</span>
        <span v-else role="status" :class="{ missing: needsKey, configured: notice }">
          {{ needsKey ? '启用识别需先填写个人密钥' : dirty ? '有未保存的修改' : notice }}
        </span>
      </footer>
    </form>
  </section>
</template>
<style scoped>
.voice-panel {
  container: voice / inline-size;
  min-width: 0;
  color: var(--text);
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: var(--shell-radius);
  box-shadow: var(--rz-shadow);
  overflow-wrap: anywhere;
}
header, .toggle, .key-heading, .configured, footer { display: flex; align-items: center; gap: 10px; }
header, .voice-grid, footer { padding: 22px 24px; }
header { gap: 14px; border-bottom: 1px solid var(--border); }
.mark {
  display: grid;
  place-items: center;
  flex: none;
  width: 42px;
  height: 42px;
  border-radius: 12px;
  background: var(--accent-soft);
  color: var(--accent);
}
h2, h3, p { margin: 0; }
h2 { font-size: 18px; }
h3 { font-size: 16px; }
p, .toggle, .key-heading span, footer span { font-size: 13px; line-height: 1.65; color: var(--text-muted); }
.heading { flex: 1; }
.heading p { margin-top: 3px; }
.toggle { cursor: pointer; }
.toggle:has(:checked) { color: var(--accent); }
.voice-grid { display: grid; grid-template-columns: minmax(0, 1.5fr) minmax(260px, 1fr); gap: 28px; }
.credential { min-width: 0; }
.key-heading { justify-content: space-between; flex-wrap: wrap; gap: 4px 10px; margin-bottom: 9px; }
.key-heading label { font-size: 14px; font-weight: 600; }
.key-heading .configured, footer .configured { gap: 5px; color: var(--rz-green); }
.key-heading .pending, .key-impact.pending, header .toggle.pending { color: var(--accent); }
.key-heading .missing, footer .missing { color: var(--rz-orange); }
.credential :deep(.el-input__wrapper) { min-height: 38px; }
.reveal { font-size: 13px; min-height: 30px; padding: 2px 5px; }
.credential p { margin-top: 9px; }
.key-impact, aside p { display: flex; align-items: flex-start; gap: 8px; }
.key-impact .rz-i, aside .rz-i { flex: none; margin-top: 3px; color: var(--accent); }
aside { border-inline-start: 1px solid var(--border); padding-inline-start: 26px; }
aside p { margin-top: 9px; }
footer { flex-wrap: wrap; gap: 8px 14px; border-top: 1px solid var(--border); padding-block: 15px; }
footer [role=alert] { color: var(--danger-text); }
@container voice (max-width: 700px) {
  header, .voice-grid, footer { padding: 16px; }
  .voice-grid { grid-template-columns: minmax(0, 1fr); gap: 18px; }
  aside { padding: 16px 0 0; border-inline-start: 0; border-top: 1px solid var(--border); }
}
@container voice (max-width: 480px) {
  .mark { display: none; }
  header { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: 6px 10px; }
  .heading { display: contents; }
  .heading p { grid-column: 1 / -1; }
  .toggle { grid-row: 1; grid-column: 2; }
}
</style>

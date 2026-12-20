<script setup lang="ts">
import { useDelayedLoading } from '@/composables/useDelayedLoading'
import { computed, ref, watch } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  getTerminalAiSettings,
  saveTerminalAiSettings,
  type TerminalAiSettings,
} from '@/api/terminal'

const props = defineProps<{ modelValue: boolean }>()
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'saved', s: TerminalAiSettings): void
}>()

const open = computed({
  get: () => props.modelValue,
  set: (v: boolean) => emit('update:modelValue', v),
})

const loading = ref(false)
const delayedLoading = useDelayedLoading(loading)
const saving = ref(false)
const settings = ref<TerminalAiSettings | null>(null)
const canEdit = computed(() => !loading.value && settings.value?.canEdit === true)
const enabled = ref(false)
const prefix = ref('@ai')
const riskText = ref('')

const prefixOptions = computed(() => settings.value?.prefixes?.length ? settings.value.prefixes : ['@ai', '#ai', '/ai'])

// 风险清单用带行号的纯文本编辑器：只保留「行号 + 等宽」的可读性
const gutterEl = ref<HTMLElement | null>(null)
const areaEl = ref<HTMLTextAreaElement | null>(null)
const lineCount = computed(() => Math.max(riskText.value.split('\n').length, 18))

function syncScroll() {
  if (gutterEl.value && areaEl.value) {
    gutterEl.value.scrollTop = areaEl.value.scrollTop
  }
}

async function load() {
  loading.value = true
  settings.value = null
  try {
    const r = await getTerminalAiSettings()
    if (r.code === 0 && r.data) {
      settings.value = r.data
      enabled.value = r.data.enabled
      prefix.value = r.data.prefix || '@ai'
      riskText.value = (r.data.riskCommands || []).join('\n')
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '加载 AI 助手设置失败'))
  } finally {
    loading.value = false
  }
}

watch(open, (v) => {
  if (v) load()
})

function resetDefaults() {
  if (!canEdit.value) return
  prefix.value = '@ai'
  riskText.value = (settings.value?.defaultRiskCommands || []).join('\n')
}

function riskItems(): string[] {
  return riskText.value
    .split('\n')
    .map((s) => s.trim())
    .filter(Boolean)
}

async function confirm() {
  if (!canEdit.value || saving.value) return
  saving.value = true
  try {
    const r = await saveTerminalAiSettings({
      enabled: enabled.value,
      prefix: prefix.value,
      riskCommands: riskItems(),
    })
    if (r.code !== 0) throw new Error(r.message || '保存失败')
    if (r.data) settings.value = r.data
    emit('saved', settings.value as TerminalAiSettings)
    ElMessage.success('AI 助手设置已保存')
    open.value = false
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存 AI 助手设置失败'))
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <el-dialog
    v-model="open"
    title="AI 助手设置"
    width="min(620px, 94vw)"
    append-to-body
   align-center>

    <div v-loading="delayedLoading" class="ai-body">
      <el-form label-position="top">
        <el-form-item label="AI 助手">
          <el-switch v-model="enabled" :disabled="!canEdit" />
        </el-form-item>

        <el-form-item>
          <template #label><span class="req">*</span> 触发前缀</template>
          <el-select v-model="prefix" class="ai-input" :disabled="!canEdit">
            <el-option v-for="p in prefixOptions" :key="p" :label="p" :value="p" />
          </el-select>
          <span class="ai-help">
            输入“前缀 + 空格”并回车时，将触发 AI 命令生成，例如：{{ prefix }} 帮我查询磁盘信息。
          </span>
        </el-form-item>

        <el-form-item label="风险命令拦截">
          <div class="risk-editor">
            <div ref="gutterEl" class="gutter" aria-hidden="true">
              <div v-for="n in lineCount" :key="n">{{ n }}</div>
            </div>
            <textarea
              ref="areaEl"
              v-model="riskText"
              spellcheck="false"
              class="risk-area"
              :readonly="!canEdit"
              @scroll="syncScroll"
            ></textarea>
          </div>
          <span class="ai-help">
            配置需拦截的风险命令（每行一条），命中后将阻止生成并以注释回填。
          </span>
        </el-form-item>
      </el-form>
    </div>

    <template #footer>
      <div class="ai-foot">
        <el-button @click="open = false">取消</el-button>
        <el-button v-if="canEdit" plain @click="resetDefaults">恢复默认</el-button>
        <el-button v-if="canEdit" type="primary" :loading="saving" @click="confirm">确认</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.ai-body {
  padding-bottom: 8px;
}

.ai-input {
  width: 100%;
}

.req {
  color: var(--danger);
  margin-right: 2px;
}

/* 风险命令编辑器：深色底 + 行号 */
.risk-editor {
  display: flex;
  width: 100%;
  height: 320px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--term-bg);
  overflow: hidden;
}

.gutter {
  flex: none;
  width: 42px;
  padding: 8px 0;
  overflow: hidden;
  text-align: right;
  color: var(--term-dim);
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
  font-size: var(--fs-xs);
  line-height: 20px;
  user-select: none;
}

.gutter > div {
  padding-right: 8px;
}

.risk-area {
  flex: 1;
  min-width: 0;
  padding: 8px 10px;
  border: 0;
  outline: none;
  resize: none;
  background: transparent;
  color: var(--term-text);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 20px;
  white-space: pre;
  overflow: auto;
}

.ai-help {
  display: block;
  margin-top: 6px;
  color: var(--text-faint);
  font-size: var(--fs-xs);
  line-height: 1.6;
}

.ai-foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>

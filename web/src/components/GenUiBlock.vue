<script setup lang="ts">
import { computed, inject, reactive, ref } from 'vue'
import {
  choiceReply,
  formReply,
  multiReply,
  type GenUiOption,
  type GenUiChoice,
} from '@/utils/genui'

const props = withDefaults(
  defineProps<{
    spec: GenUiChoice
    /** 只读场景（专家发言等）关掉点击；默认可以点 */
    interactive?: boolean
  }>(),
  // Vue 会把缺省的 Boolean prop 当成 false，这里必须显式给默认值
  { interactive: true },
)

const emit = defineEmits<{
  (e: 'submit', text: string): void
}>()

const parentSubmit = inject<(text: string, accepted: () => void) => Promise<void>>('diagnose-choice')
const submitting = ref(false)
const enabled = computed(() => props.interactive && !submitting.value)

/** 已经回答过：卡片锁住，避免同一问题被点两次 */
const answered = ref(false)
const answerLabel = ref('')
const picked = ref<number | null>(null)
const checked = reactive(new Set<number>())
const values = reactive<Record<number, string>>({})
const custom = ref('')
const error = ref('')

const isChoice = computed(() => props.spec.type === 'choice' || props.spec.type === 'actions')
const isMulti = computed(() => props.spec.type === 'multi')
const isForm = computed(() => props.spec.type === 'form')

const options = computed<GenUiOption[]>(() =>
  props.spec.type === 'form' ? [] : props.spec.options,
)
const fields = computed(() => (props.spec.type === 'form' ? props.spec.fields : []))
const submitLabel = computed(() =>
  props.spec.type === 'form' || props.spec.type === 'multi'
    ? props.spec.submitLabel || '提交'
    : '提交',
)
const canSubmit = computed(() => checked.size > 0)

async function submit(text: string) {
  if (!parentSubmit) {
    emit('submit', text)
    answered.value = true
    return
  }
  submitting.value = true
  try {
    await parentSubmit(text, () => { answered.value = true })
  } finally {
    submitting.value = false
    if (!answered.value) picked.value = null
  }
}

function pick(i: number, option: GenUiOption) {
  if (!enabled.value || answered.value) return
  picked.value = i
  answerLabel.value = option.label
  error.value = ''
  submit(choiceReply(option))
}

function toggle(i: number) {
  if (!enabled.value || answered.value) return
  if (checked.has(i)) checked.delete(i)
  else checked.add(i)
}

function submitMulti() {
  if (!enabled.value || answered.value) return
  const chosen = options.value.filter((_, i) => checked.has(i))
  if (!chosen.length) {
    error.value = '请至少选择一项'
    return
  }
  answerLabel.value = chosen.map((o) => o.label).join('、')
  error.value = ''
  submit(multiReply(chosen))
}

function submitForm() {
  if (!enabled.value || answered.value) return
  const pairs = fields.value.map((f, i) => ({
    label: f.label,
    value: (values[i] || '').trim(),
  }))
  const missing = fields.value.findIndex((f, i) => f.required && !pairs[i].value)
  if (missing >= 0) {
    error.value = `请填写「${fields.value[missing].label}」`
    return
  }
  if (!pairs.some((p) => p.value)) {
    error.value = '至少填写一项'
    return
  }
  answerLabel.value = '已提交'
  error.value = ''
  submit(formReply(pairs.filter((p) => p.value)))
}

function submitCustom() {
  const v = custom.value.trim()
  if (!enabled.value || answered.value || !v) return
  answerLabel.value = v
  error.value = ''
  submit(v)
}
</script>

<template>
  <div class="genui" :class="{ locked: !enabled, answered }">
    <div v-if="spec.title" class="g-title">{{ spec.title }}</div>
    <div v-if="spec.description" class="g-desc">{{ spec.description }}</div>

    <div v-if="isChoice" class="g-options">
      <button
        v-for="(o, i) in options"
        :key="i"
        class="g-opt"
        :class="{
          rec: o.recommended,
          picked: picked === i,
          'tone-danger': o.tone === 'danger',
          'tone-success': o.tone === 'success',
        }"
        :disabled="!enabled || answered"
        @click="pick(i, o)"
      >
        <span class="g-opt-main">
          <span class="g-opt-label">{{ o.label }}</span>
          <span v-if="o.desc" class="g-opt-desc">{{ o.desc }}</span>
        </span>
        <span v-if="o.recommended" class="g-rec">推荐</span>
        <span v-else-if="picked === i" class="g-check">✓</span>
      </button>
    </div>

    <div v-else-if="isMulti" class="g-options">
      <button
        v-for="(o, i) in options"
        :key="i"
        class="g-opt multi"
        :class="{ rec: o.recommended, picked: checked.has(i) }"
        :disabled="!enabled || answered"
        @click="toggle(i)"
      >
        <span class="g-box" :class="{ on: checked.has(i) }" aria-hidden="true">
          <svg v-if="checked.has(i)" viewBox="0 0 16 16" fill="none" stroke="currentColor"
            stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
            <path d="M3.5 8.5l3 3 6-6.5" />
          </svg>
        </span>
        <span class="g-opt-main">
          <span class="g-opt-label">{{ o.label }}</span>
          <span v-if="o.desc" class="g-opt-desc">{{ o.desc }}</span>
        </span>
        <span v-if="o.recommended" class="g-rec">推荐</span>
      </button>
    </div>

    <div v-else-if="isForm" class="g-form">
      <label v-for="(f, i) in fields" :key="i" class="g-field">
        <span class="g-field-label">
          {{ f.label }}
          <span v-if="f.required" class="g-required">*</span>
        </span>
        <textarea
          v-if="f.multiline"
          v-model="values[i]"
          class="g-input g-textarea"
          rows="3"
          :placeholder="f.placeholder || ''"
          :disabled="!enabled || answered"
        />
        <input
          v-else
          v-model="values[i]"
          class="g-input"
          :placeholder="f.placeholder || ''"
          :disabled="!enabled || answered"
        />
      </label>
    </div>

    <div v-if="(isMulti || isForm) && !answered" class="g-actions">
      <button
        class="g-submit"
        :disabled="!enabled || (isMulti && !canSubmit)"
        @click="isMulti ? submitMulti() : submitForm()"
      >
        {{ submitLabel }}
      </button>
    </div>

    <div v-if="spec.type === 'choice' && spec.allowCustom && !answered" class="g-custom">
      <input
        v-model="custom"
        class="g-input"
        :placeholder="spec.customPlaceholder || '也可直接输入您的需求'"
        :disabled="!enabled"
        @keydown.enter.prevent="submitCustom"
      />
      <button class="g-submit ghost" :disabled="!enabled || !custom.trim()" @click="submitCustom">
        发送
      </button>
    </div>

    <div v-if="error" class="g-error">{{ error }}</div>
    <div v-if="answered" class="g-answered">已发送：{{ answerLabel }}</div>
  </div>
</template>

<style scoped>
.genui {
  margin: 4px 0 16px;
  padding: 14px 16px;
  background: var(--bg-input);
  border: 1px solid var(--border);
  border-radius: var(--r-md);
}

.g-title {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text);
  line-height: 1.5;
}

.g-desc {
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  line-height: 1.6;
  white-space: pre-wrap;
}

.g-options {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 12px;
}

.g-opt {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 10px 12px;
  text-align: left;
  background: var(--bg-input);
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  cursor: pointer;
  transition:
    border-color var(--dur-fast) var(--ease-out),
    background-color var(--dur-fast) var(--ease-out),
    transform var(--dur-fast) var(--ease-out);
}

.g-opt:hover:not(:disabled) {
  border-color: var(--accent);
  background: var(--accent-soft);
}

.g-opt:active:not(:disabled) {
  transform: scale(0.995);
}

.g-opt:disabled {
  cursor: default;
}

.g-opt.rec {
  border-color: var(--accent-border);
  background: var(--accent-soft);
}

.g-opt.picked {
  border-color: var(--accent);
  background: var(--accent-soft);
}

.genui.answered .g-opt:not(.picked) {
  opacity: 0.55;
}

.g-opt-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  flex: 1;
  min-width: 0;
}

.g-opt-label {
  font-size: var(--fs-sm);
  font-weight: 500;
  color: var(--text);
  line-height: 1.5;
  word-break: break-word;
}

.g-opt-desc {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  line-height: 1.55;
  word-break: break-word;
}

.g-rec {
  flex: none;
  padding: 2px 8px;
  font-size: var(--fs-2xs);
  font-weight: 600;
  color: var(--accent);
  background: var(--bg-input);
  border: 1px solid var(--accent-border);
  border-radius: var(--r-pill);
}

.g-check {
  flex: none;
  color: var(--accent);
  font-weight: 700;
}

.g-box {
  flex: none;
  width: 18px;
  height: 18px;
  display: grid;
  place-items: center;
  border: 1.5px solid var(--border-strong);
  border-radius: 5px;
  color: var(--brand-on);
  background: var(--bg-input);
  transition:
    background-color var(--dur-fast) var(--ease-out),
    border-color var(--dur-fast) var(--ease-out);
}

.g-box.on {
  background: var(--brand-solid);
  border-color: var(--brand-solid);
}

.g-box svg {
  width: 12px;
  height: 12px;
}

.g-form {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-top: 12px;
}

.g-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.g-field-label {
  font-size: var(--fs-xs);
  font-weight: 500;
  color: var(--text-muted);
}

.g-required {
  color: var(--danger);
}

.g-input {
  width: 100%;
  padding: 8px 10px;
  font-size: var(--fs-sm);
  font-family: inherit;
  color: var(--text);
  background: var(--bg-input);
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  outline: none;
  transition: border-color var(--dur-fast) var(--ease-out),
    box-shadow var(--dur-fast) var(--ease-out);
}

.g-input:focus {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px var(--accent-soft);
}

.g-textarea {
  resize: vertical;
  line-height: 1.6;
}

.g-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}

.g-submit {
  padding: 8px 18px;
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--brand-on);
  background: var(--brand-solid);
  border: 1px solid var(--brand-solid);
  border-radius: var(--r-sm);
  cursor: pointer;
  transition: background-color var(--dur-fast) var(--ease-out);
}

.g-submit:hover:not(:disabled) {
  background: var(--brand-solid-hover);
  border-color: var(--brand-solid-hover);
}

.g-submit:disabled {
  opacity: 0.45;
  cursor: default;
}

.g-submit.ghost {
  color: var(--accent);
  background: var(--bg-input);
  border-color: var(--accent-border);
}

.g-submit.ghost:hover:not(:disabled) {
  background: var(--accent-soft);
}

.g-custom {
  display: flex;
  gap: 8px;
  margin-top: 10px;
}

.g-error {
  margin-top: 8px;
  font-size: var(--fs-xs);
  color: var(--danger);
}

.g-answered {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px dashed var(--border);
  font-size: var(--fs-xs);
  color: var(--text-faint);
  word-break: break-word;
}
</style>

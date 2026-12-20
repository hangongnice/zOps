<script setup lang="ts">
import { toErrorText } from '@/api/http'
import { onMounted, ref } from 'vue'
import { fetchCaptcha, verifyCaptcha, type CaptchaChallenge } from '@/api/auth'

/**
 * 算式验证码。
 *
 * 服务端出一道两位数加减法，答对才发一次性 token 交给父组件。
 * 答案由服务端校验（前端说了不算），同一道题最多答三次。
 */
const emit = defineEmits<{
  (e: 'passed', token: string): void
  (e: 'reset'): void
}>()

const challenge = ref<CaptchaChallenge | null>(null)
const answer = ref('')
const loading = ref(false)
const verified = ref(false)
const errorMsg = ref('')

async function load() {
  loading.value = true
  verified.value = false
  errorMsg.value = ''
  answer.value = ''
  emit('reset')
  try {
    const r = await fetchCaptcha()
    if (r.code === 0 && r.data) {
      challenge.value = r.data
    } else {
      challenge.value = null
      errorMsg.value = '验证码加载失败'
    }
  } catch {
    challenge.value = null
    errorMsg.value = '验证码加载失败'
  } finally {
    loading.value = false
  }
}

async function submit() {
  if (loading.value || verified.value) return
  const c = challenge.value
  if (!c) {
    await load()
    return
  }
  if (!answer.value.trim()) {
    errorMsg.value = '请填写答案'
    return
  }
  loading.value = true
  errorMsg.value = ''
  try {
    const r = await verifyCaptcha(c.id, answer.value.trim())
    if (r.code === 0 && r.data?.token) {
      verified.value = true
      emit('passed', r.data.token)
    } else {
      await load()
      errorMsg.value = r.message || '答案不正确，请重试'
    }
  } catch (e) {
    await load()
    errorMsg.value = toErrorText(e, '验证失败，请重试')
  } finally {
    loading.value = false
  }
}

onMounted(load)

defineExpose({ refresh: load })
</script>

<template>
  <div class="captcha-field">
    <div class="cf-row">
      <span class="cf-question" aria-live="polite">
        <img v-if="challenge && !verified" :src="challenge.image" alt="图形验证码算式" width="240" height="64" />
        <template v-else>{{ verified ? '验证通过' : loading ? '加载中…' : '' }}</template>
      </span>
      <button v-if="challenge && !verified" type="button" class="cf-refresh" :disabled="loading" @click="load">
        换一题
      </button>
    </div>

    <div v-if="challenge && !verified" class="cf-input-row">
      <input
        v-model="answer"
        class="cf-input"
        type="text"
        inputmode="numeric"
        autocomplete="off"
        maxlength="4"
        placeholder="输入答案"
        aria-label="验证码答案"
        :disabled="loading"
        @keyup.enter="submit"
      />
      <button type="button" class="cf-submit" :disabled="loading" @click="submit">
        {{ loading ? '验证中…' : '验证' }}
      </button>
    </div>

    <p v-if="errorMsg" class="cf-err" role="alert">{{ errorMsg }}</p>
    <button v-if="!challenge && errorMsg" type="button" class="cf-refresh" :disabled="loading" @click="load">重试</button>
  </div>
</template>

<style scoped>
.captcha-field {
  width: 100%;
}

.cf-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.cf-question {
  font-size: var(--fs-lg);
  font-weight: 700;
  letter-spacing: 0.04em;
  color: var(--text);
  user-select: none;
}
.cf-question img { display: block; max-width: 100%; height: auto; border-radius: 6px; }

.cf-refresh {
  flex: none;
  padding: 4px 10px;
  border: 1px solid var(--border);
  border-radius: 999px;
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
}

.cf-refresh:hover:not(:disabled) {
  border-color: var(--accent);
  color: var(--accent);
}

.cf-refresh:disabled {
  opacity: 0.6;
  cursor: default;
}

.cf-input-row {
  display: flex;
  gap: 10px;
  margin-top: 10px;
}

.cf-input {
  flex: 1;
  min-width: 0;
  padding: 9px 12px;
  border: 1px solid var(--border-strong);
  border-radius: 8px;
  background: var(--bg-card);
  color: var(--text);
  font: inherit;
}

.cf-input:focus {
  outline: none;
  border-color: var(--accent);
}

.cf-submit {
  flex: none;
  padding: 9px 18px;
  border: 1px solid var(--accent);
  border-radius: 8px;
  background: var(--accent);
  color: var(--bg-card);
  font: inherit;
  cursor: pointer;
}

.cf-submit:disabled {
  opacity: 0.6;
  cursor: default;
}

.cf-err {
  margin: 8px 0 0;
  font-size: var(--fs-xs);
  color: var(--danger);
}
</style>

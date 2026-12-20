<script setup lang="ts">
import { toErrorText } from '@/api/http'
import { onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from '@/plugins/element-plus'
import { resetPassword, sendResetCode } from '@/api/auth'
import AuthShell from '@/components/auth/AuthShell.vue'
import { useAuthPageSettings } from '@/composables/useAuthPageSettings'

const router = useRouter()
const { setting } = useAuthPageSettings('重置密码')
const account = ref('')
const code = ref('')
const password = ref('')
const confirm = ref('')
const sending = ref(false)
const loading = ref(false)
const countdown = ref(0)
const errorMsg = ref('')
let resendTimer: number | undefined

async function sendCode() {
  if (sending.value || countdown.value > 0) return
  if (!account.value.trim()) {
    errorMsg.value = '请先填写账号或邮箱'
    return
  }
  sending.value = true
  errorMsg.value = ''
  try {
    const r = await sendResetCode(account.value.trim())
    if (r.code !== 0) {
      errorMsg.value = r.message || '验证码发送失败'
      return
    }
    // 统一提示：不暴露账号是否存在
    ElMessage.success('如果该账号已绑定邮箱，验证码已发送，请查收')
    countdown.value = 60
    resendTimer = window.setInterval(() => {
      countdown.value -= 1
      if (countdown.value <= 0) window.clearInterval(resendTimer)
    }, 1000)
  } catch (e) {
    errorMsg.value = toErrorText(e, '验证码发送失败')
  } finally {
    sending.value = false
  }
}

function validate(): string {
  if (!account.value.trim()) return '请填写账号或邮箱'
  if (!/^\d{6}$/.test(code.value.trim())) return '请输入 6 位验证码'
  if (password.value.length < 8) return '新密码至少 8 位'
  if (/^\p{Nd}+$/u.test(password.value)) return '密码不能是纯数字，请混合字母或符号'
  if (password.value !== confirm.value) return '两次输入的密码不一致'
  return ''
}

async function submit() {
  if (loading.value) return
  const invalid = validate()
  if (invalid) {
    errorMsg.value = invalid
    return
  }
  loading.value = true
  errorMsg.value = ''
  try {
    const r = await resetPassword(account.value.trim(), code.value.trim(), password.value)
    if (r.code !== 0) {
      errorMsg.value = r.message || '重置失败'
      return
    }
    ElMessage.success('密码已重置，请用新密码登录')
    router.push('/login')
  } catch (e) {
    errorMsg.value = toErrorText(e, '重置失败，请稍后再试')
  } finally {
    loading.value = false
  }
}

onUnmounted(() => window.clearInterval(resendTimer))
</script>

<template>
  <AuthShell :setting="setting">
    <form aria-label="重置密码" @submit.prevent="submit">
      <h1>重置密码</h1>
      <p class="sub">
        通过账号绑定的邮箱验证身份，然后设置新密码。
        未绑定邮箱的账号请联系管理员重置。
      </p>

      <div class="field">
        <label for="reset-account">账号或邮箱</label>
        <input
          id="reset-account"
          v-model="account"
          class="ipt"
          placeholder="用户名或绑定邮箱" autocapitalize="none" spellcheck="false"
          autocomplete="username"
          @keydown.enter.prevent="sendCode"
        />
      </div>

      <div class="field">
        <label for="reset-code">验证码</label>
        <div class="code-row">
          <input
            id="reset-code"
            v-model="code"
            class="ipt"
            placeholder="6 位验证码"
            inputmode="numeric" maxlength="6" pattern="[0-9]{6}"
            autocomplete="one-time-code"
          />
          <button
            type="button"
            class="code-btn"
            :disabled="sending || countdown > 0"
            @click="sendCode"
          >
            {{ countdown > 0 ? `${countdown}s 后重发` : sending ? '发送中…' : '发送验证码' }}
          </button>
        </div>
      </div>

      <div class="field">
        <label for="reset-password">新密码</label>
        <input
          id="reset-password"
          v-model="password"
          class="ipt"
          type="password" minlength="8"
          placeholder="至少 8 位，不能是纯数字"
          autocomplete="new-password"
        />
      </div>

      <div class="field">
        <label for="reset-confirm">确认新密码</label>
        <input
          id="reset-confirm"
          v-model="confirm"
          class="ipt"
          type="password" minlength="8"
          placeholder="再输入一次新密码"
          autocomplete="new-password"
        />
      </div>

      <p v-if="errorMsg" class="err" role="alert">{{ errorMsg }}</p>

      <button type="submit" class="submit" :disabled="loading">
        {{ loading ? '提交中…' : '重置密码' }}
      </button>

      <router-link class="back" to="/login">返回登录</router-link>
    </form>
  </AuthShell>
</template>

<style scoped>
h1 {
  margin: 0 0 8px;
  font-size: 22px;
  font-weight: var(--fw-strong);
  color: var(--text);
}

.sub {
  margin: 0 0 20px;
  font-size: var(--fs-sm);
  line-height: 1.7;
  color: var(--text-muted);
}

.field {
  margin-bottom: 14px;
}

.field > label {
  display: block;
  margin-bottom: 6px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.ipt {
  width: 100%;
  box-sizing: border-box;
  padding: 10px 12px;
  border: 1px solid var(--login-input-border);
  border-radius: var(--r-md);
  background: var(--bg-input);
  color: var(--text);
  font: inherit;
  font-size: var(--fs-base);
}

.ipt:focus {
  outline: none;
  border-color: var(--accent);
}

.code-row {
  display: flex;
  gap: 8px;
}

.code-row .ipt {
  flex: 1;
  min-width: 0;
}

.code-btn {
  flex: none;
  padding: 0 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-input);
  color: var(--accent);
  font: inherit;
  font-size: 13px;
  white-space: nowrap;
  cursor: pointer;
}

.code-btn:disabled {
  opacity: 0.55;
  cursor: default;
}

.err {
  margin: 0 0 12px;
  font-size: var(--fs-sm);
  color: var(--danger);
}

.submit {
  width: 100%;
  height: 42px;
  border: 0;
  border-radius: var(--r-md);
  background: var(--accent);
  color: var(--text-invert);
  font: inherit;
  font-size: var(--fs-base);
  font-weight: var(--fw-strong);
  cursor: pointer;
}

.submit:disabled {
  opacity: 0.6;
  cursor: default;
}

.back {
  display: block;
  margin-top: 14px;
  text-align: center;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}
</style>

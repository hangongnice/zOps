<script setup lang="ts">
import SwipeConfirm from '@/components/SwipeConfirm.vue'
import AuthShell from '@/components/auth/AuthShell.vue'
import { toErrorText } from '@/api/http'
import { computed, ref, watch, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from '@/plugins/element-plus'
import { registerApi, sendRegisterEmailCode } from '@/api/auth'
import { useModalFocus } from '@/composables/useModalFocus'
import CaptchaField from '@/components/CaptchaField.vue'
import { useAuthStore } from '@/stores/auth'
import { useAuthPageSettings } from '@/composables/useAuthPageSettings'

const pendingSlide = ref(false)
const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
const { setting, loadingSettings, loadSettings } = useAuthPageSettings('注册')

const username = ref('')
const password = ref('')
const confirmPassword = ref('')
const nickname = ref('')
const email = ref('')
const inviteCode = ref('')
const setupToken = ref('')
const showSetupToken = ref(false)
const showPassword = ref(false)
const showConfirmPassword = ref(false)
const code = ref('')
const emailVerify = computed(() => setting.value.registrationEmailVerify === true)
const emailRequired = computed(() => setting.value.initialSetupRequired === true || emailVerify.value)
const needsInvite = computed(() => !setting.value.initialSetupRequired &&
  (setting.value.registrationInvitationRequired ?? (emailVerify.value && setting.value.deploymentMode !== 'personal')))
const isPersonalMode = computed(() => setting.value.deploymentMode === 'personal')
const editionTag = computed(() => {
  if (setting.value.initialSetupRequired) return deploymentMode.value === 'personal' ? '个人版初始化' : deploymentMode.value === 'enterprise' ? '团队版初始化' : '首次部署引导'
  return isPersonalMode.value ? '个人版' : '团队版'
})
const registerGuide = computed(() => {
  if (setting.value.initialSetupRequired) {
    return setupAccountStep.value
      ? (deploymentMode.value === 'enterprise' ? '创建首个团队版平台管理员账号。' : '首个个人账号可管理平台共享设置。')
      : '选择版本后，使用部署安全口令创建首个账号。'
  }
  if (needsInvite.value) {
    return emailVerify.value
      ? '请先填写管理员发放的 24 位邀请码并完成邮箱验证；注册后进入平台选择所属运维组，等待组长审核即可使用。'
      : '请填写管理员发放的 24 位邀请码完成注册；登录后选择所属运维组并等待组长审核。'
  }
  return emailVerify.value
    ? '完成邮箱验证后即可创建个人账号，登录后配置主机与模型连接即可开始使用。'
    : '填写以下信息即可创建账号，登录后可按引导完成主机与模型配置。'
})
const pwdLenOk = computed(() => password.value.length >= 8 && password.value.length <= 64)
const pwdNotDigits = computed(() => password.value.length > 0 && !/^\p{Nd}+$/u.test(password.value))
const deploymentMode = ref<'' | 'personal' | 'enterprise'>('')
const setupAccountStep = ref(false)
watch(() => [setting.value.initialSetupRequired, setting.value.setupMode, route.query.edition] as const,
  ([initial, locked, requested]) => {
    if (!initial) return
    const edition = locked || requested
    deploymentMode.value = edition === 'personal' || edition === 'enterprise' ? edition : ''
    setupAccountStep.value = deploymentMode.value !== ''
  }, { immediate: true })
const sendingCode = ref(false)
const countdown = ref(0)
let timer: number | undefined
let disposed = false
onBeforeUnmount(() => { disposed = true; window.clearInterval(timer) })
const loading = ref(false)
const errorMsg = ref('')

// 滑块验证：点「发送验证码」时才弹窗，过了再真的发信
const captchaOpen = ref(false)
const pendingEmail = ref('')
const pendingInviteCode = ref('')
const captchaDialog = ref<HTMLElement | null>(null)
useModalFocus(() => captchaOpen.value, captchaDialog, () => { captchaOpen.value = false })

async function onCaptchaPassed(token: string) {
  captchaOpen.value = false
  await doSendCode(pendingEmail.value, token, pendingInviteCode.value)
}

function validate(): string {
  if (setting.value.initialSetupRequired && !deploymentMode.value) return '请选择个人版或团队版'
  if (setting.value.initialSetupRequired && !setupToken.value) return '请填写部署者提供的初始化凭据'
  if (needsInvite.value && !/^[A-Za-z0-9_-]{24}$/.test(inviteCode.value.trim())) return '请填写管理员发放的 24 位邀请码'
  if (!/^[A-Za-z0-9_]{3,32}$/.test(username.value)) {
    return '账号名需为 3–32 位的字母、数字或下划线'
  }
  if (password.value.length < 8) {
    return '密码至少 8 位'
  }
  if (password.value.length > 64) {
    return '密码最长 64 位'
  }
  if (/^\p{Nd}+$/u.test(password.value)) {
    return '密码不能是纯数字，请混合字母或符号'
  }
  if (password.value !== confirmPassword.value) {
    return '两次输入的密码不一致'
  }
  if (nickname.value.trim().length > 64) {
    return '昵称最长 64 个字符'
  }
  if (emailRequired.value) {
    if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email.value.trim())) {
      return '请填写有效的邮箱地址'
    }
    if (emailVerify.value && !code.value.trim()) {
      return '请填写邮箱验证码'
    }
  }
  return ''
}

/** 点「发送验证码」：先弹滑块，过了再真发。 */
async function sendCode() {
  if (sendingCode.value || countdown.value > 0) return
  if (needsInvite.value && !/^[A-Za-z0-9_-]{24}$/.test(inviteCode.value.trim())) {
    errorMsg.value = '请先填写管理员发放的 24 位邀请码'
    return
  }
  const addr = email.value.trim()
  if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(addr)) {
    errorMsg.value = '请先填写有效的邮箱地址'
    return
  }
  pendingEmail.value = addr
  pendingInviteCode.value = inviteCode.value.trim()
  errorMsg.value = ''
  captchaOpen.value = true
}

/** 滑块通过后真正发信；token 是一次性的，发完即废。 */
async function doSendCode(addr: string, token: string, invitation: string) {
  sendingCode.value = true
  errorMsg.value = ''
  try {
    const r = await sendRegisterEmailCode(addr, token, invitation || undefined)
    if (r.code !== 0) {
      errorMsg.value = r.message || '验证码发送失败'
      return
    }
    if (disposed) return
    window.clearInterval(timer)
    ElMessage.success('验证码已发送，请查收邮件')
    countdown.value = 60
    timer = window.setInterval(() => {
      countdown.value -= 1
      if (countdown.value <= 0) window.clearInterval(timer)
    }, 1000)
  } catch (e) {
    errorMsg.value = toErrorText(e, '验证码发送失败')
  } finally {
    sendingCode.value = false
  }
}

watch([username, password, confirmPassword, nickname, email, code, setupToken, inviteCode, deploymentMode], () => { pendingSlide.value = false }, {flush: 'sync'})
async function onSubmit(slid = false) {
  if (loading.value || loadingSettings.value || setting.value.registrationEnabled !== true) return
  errorMsg.value = ''
  const invalid = validate()
  if (invalid) {
    errorMsg.value = invalid
    return
  }

  if (!slid || !pendingSlide.value) {
    pendingSlide.value = true
    return
  }
  pendingSlide.value = false
  loading.value = true
  try {
    const resp = await registerApi({
      username: username.value,
      password: password.value,
      nickname: nickname.value.trim() || undefined,
      email: email.value.trim() || undefined,
      code: code.value.trim() || undefined,
      deploymentMode: setting.value.initialSetupRequired ? deploymentMode.value || undefined : undefined,
      setupToken: setting.value.initialSetupRequired ? setupToken.value : undefined,
      inviteCode: needsInvite.value ? inviteCode.value.trim() : undefined,
    })
    if (resp.code !== 0) {
      errorMsg.value = resp.message || '注册失败'
      return
    }
    auth.setLogin(resp.data.username, resp.data.nickname, resp.data.admin === true)
    ElMessage.success(`欢迎，${resp.data.nickname}`)
    // 新用户先过一遍功能引导，再进诊断台
    router.push(resp.data.admin && !setting.value.initialSetupRequired ? '/platform' : { name: 'welcome', query: { entry: 'auto' } })
  } catch (e) {
    errorMsg.value = toErrorText(e, '请求失败，请稍后重试；如持续失败，请联系管理员')
  } finally {
    loading.value = false
  }
}

</script>

<template>
  <AuthShell :setting="setting">
          <div class="reg-header">
            <div class="reg-title-row">
              <h1 class="card-title">{{ setting.initialSetupRequired ? '初始化平台账号' : '创建账号' }}</h1>
              <span v-if="!loadingSettings && setting.registrationEnabled === true" class="edition-pill" :class="{ 'is-team': !isPersonalMode && !setting.initialSetupRequired }">
                {{ editionTag }}
              </span>
            </div>
            <p v-if="!loadingSettings && setting.registrationEnabled === true" class="reg-guide">{{ registerGuide }}</p>
          </div>

          <template v-if="loadingSettings">
            <p class="card-sub" role="status">正在读取注册设置…</p>
            <router-link class="switch-btn" to="/login">返回登录</router-link>
          </template>
          <template v-else-if="setting.registrationEnabled === true">
            <div v-if="setting.initialSetupRequired && !setupAccountStep" class="edition-step">
              <div class="step-track" aria-label="初始化步骤">
                <span class="step-item is-on"><b>1</b>选择版本</span>
                <span class="step-line" aria-hidden="true" />
                <span class="step-item"><b>2</b>创建账号</span>
              </div>
              <fieldset class="edition-options" aria-label="选择版本">
                <label :class="{ selected: deploymentMode === 'personal' }">
                  <div class="edition-opt-top">
                    <input v-model="deploymentMode" type="radio" name="deploymentMode" value="personal" />
                    <span>个人版</span>
                  </div>
                  <small>面向个人与单管理员，开箱管理主机与 AI 排查。</small>
                </label>
                <label :class="{ selected: deploymentMode === 'enterprise' }">
                  <div class="edition-opt-top">
                    <input v-model="deploymentMode" type="radio" name="deploymentMode" value="enterprise" />
                    <span>团队版</span>
                  </div>
                  <small>支持多成员协作、分组权限隔离、邀请码与入组审批。</small>
                </label>
              </fieldset>
              <button class="submit" :disabled="!deploymentMode" @click="setupAccountStep = true">下一步</button>
              <router-link class="switch-btn" to="/login">返回登录</router-link>
            </div>
            <template v-else>
            <div v-if="setting.initialSetupRequired && !setting.setupMode" class="step-track" aria-label="初始化步骤">
              <span class="step-item is-done"><b>✓</b>选择版本</span>
              <span class="step-line is-done" aria-hidden="true" />
              <span class="step-item is-on"><b>2</b>创建账号</span>
            </div>
            <div v-if="needsInvite" class="field">
              <div class="label-row">
                <label for="reg-invitation">邀请码</label>
                <span class="field-counter" :class="{ 'is-ready': inviteCode.trim().length === 24 }">{{ inviteCode.trim().length }}/24</span>
              </div>
              <div class="input-wrap">
                <svg class="input-icon" viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <path d="M2 9a3 3 0 0 1 0 6v2a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-2a3 3 0 0 1 0-6V7a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2Z" />
                  <path d="M13 5v2M13 17v2M13 11v2" />
                </svg>
                <input id="reg-invitation" v-model="inviteCode" class="ipt mono-ipt" placeholder="管理员发放的 24 位邀请码" maxlength="24" autocomplete="off" autocapitalize="none" spellcheck="false" />
              </div>
            </div>
            <button v-if="setting.initialSetupRequired && !setting.setupMode" type="button" class="setup-back" @click="setupAccountStep = false">
              ← 已选 {{ deploymentMode === 'personal' ? '个人版' : '团队版' }}，更改版本
            </button>
            <div v-if="setting.initialSetupRequired" class="setup-proof-card">
              <div class="setup-proof-head">
                <label for="reg-setup-token">部署安全口令（初始化凭据）</label>
                <span class="setup-proof-badge">首次防抢注校验</span>
              </div>
              <div class="input-wrap">
                <svg class="input-icon" viewBox="0 0 24 24" width="17" height="17" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <circle cx="7.5" cy="15.5" r="4.5" />
                  <path d="m21 2-9.6 9.6M15.5 7.5 18 10" />
                </svg>
                <input
                  id="reg-setup-token"
                  v-model="setupToken"
                  class="ipt has-trail"
                  :type="showSetupToken ? 'text' : 'password'"
                  placeholder="输入启动窗口显示的部署安全口令"
                  maxlength="256"
                  autocomplete="one-time-code"
                  autocapitalize="none"
                  spellcheck="false"
                  required
                />
                <button
                  type="button"
                  class="ipt-toggle"
                  :aria-label="showSetupToken ? '隐藏口令' : '显示口令'"
                  @click="showSetupToken = !showSetupToken"
                >
                  {{ showSetupToken ? '隐藏' : '显示' }}
                </button>
              </div>
              <p class="setup-proof-tip">口令在本机启动窗口中，仅首次使用需要填写。</p>
            </div>
            <div class="field">
              <label for="reg-username">账号</label>
              <div class="input-wrap">
                <svg
                  class="input-icon"
                  viewBox="0 0 24 24"
                  width="17"
                  height="17"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="1.8"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                  aria-hidden="true"
                >
                  <circle cx="12" cy="8" r="4" />
                  <path d="M4.5 20a7.5 7.5 0 0 1 15 0" />
                </svg>
                <input
                  id="reg-username"
                  v-model="username"
                  class="ipt"
                  placeholder="3–32 位字母、数字或下划线"
                  autocomplete="username"
                  @keyup.enter="onSubmit()"
                />
              </div>
            </div>

            <div class="field">
              <label for="reg-password">密码</label>
              <div class="input-wrap">
                <svg
                  class="input-icon"
                  viewBox="0 0 24 24"
                  width="17"
                  height="17"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="1.8"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                  aria-hidden="true"
                >
                  <rect x="5" y="10" width="14" height="10" rx="2" />
                  <path d="M8 10V7a4 4 0 0 1 8 0v3" />
                </svg>
                <input
                  id="reg-password"
                  v-model="password"
                  class="ipt has-trail"
                  :type="showPassword ? 'text' : 'password'"
                  placeholder="至少 8 位，不能为纯数字"
                  autocomplete="new-password"
                  @keyup.enter="onSubmit()"
                />
                <button
                  type="button"
                  class="ipt-toggle"
                  :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                  @click="showPassword = !showPassword"
                >
                  {{ showPassword ? '隐藏' : '显示' }}
                </button>
              </div>
              <div v-if="password.length > 0" class="pwd-rules" aria-live="polite">
                <span :class="{ ok: pwdLenOk }">{{ pwdLenOk ? '✓' : '○' }} 8–64 位字符</span>
                <span :class="{ ok: pwdNotDigits }">{{ pwdNotDigits ? '✓' : '○' }} 包含字母或符号</span>
              </div>
            </div>

            <div class="field">
              <label for="reg-confirm">确认密码</label>
              <div class="input-wrap">
                <svg
                  class="input-icon"
                  viewBox="0 0 24 24"
                  width="17"
                  height="17"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="1.8"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                  aria-hidden="true"
                >
                  <rect x="5" y="10" width="14" height="10" rx="2" />
                  <path d="M8 10V7a4 4 0 0 1 8 0v3" />
                </svg>
                <input
                  id="reg-confirm"
                  v-model="confirmPassword"
                  class="ipt has-trail"
                  :type="showConfirmPassword ? 'text' : 'password'"
                  placeholder="再次输入密码以确认"
                  autocomplete="new-password"
                  @keyup.enter="onSubmit()"
                />
                <button
                  type="button"
                  class="ipt-toggle"
                  :aria-label="showConfirmPassword ? '隐藏确认密码' : '显示确认密码'"
                  @click="showConfirmPassword = !showConfirmPassword"
                >
                  {{ showConfirmPassword ? '隐藏' : '显示' }}
                </button>
              </div>
            </div>

            <div class="field">
              <label for="reg-nickname">昵称（选填）</label>
              <div class="input-wrap">
                <svg
                  class="input-icon"
                  viewBox="0 0 24 24"
                  width="17"
                  height="17"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="1.8"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                  aria-hidden="true"
                >
                  <path d="M4 5h16v14H4z" />
                  <path d="M8 9h8M8 13h5" />
                </svg>
                <input
                  id="reg-nickname"
                  v-model="nickname"
                  class="ipt"
                  placeholder="留空则默认使用账号名"
                  autocomplete="nickname"
                  @keyup.enter="onSubmit()"
                />
              </div>
            </div>

            <div v-if="emailRequired" class="field">
              <label for="reg-email">邮箱（必填）</label>
              <div class="input-wrap">
                <svg
                  class="input-icon"
                  viewBox="0 0 24 24"
                  width="17"
                  height="17"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="1.8"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                  aria-hidden="true"
                >
                  <rect x="3" y="5" width="18" height="14" rx="2" />
                  <path d="M3 7l9 6 9-6" />
                </svg>
                <input
                  id="reg-email"
                  v-model="email"
                  class="ipt"
                  type="email"
                  placeholder="用于接收安全通知与验证码"
                  autocomplete="email"
                  @keyup.enter="onSubmit()"
                />
              </div>
            </div>

            <div v-if="emailVerify" class="field">
              <label for="reg-code">邮箱验证码</label>
              <div class="code-row">
                <div class="input-wrap code-input">
                  <input
                    id="reg-code"
                    v-model="code"
                    class="ipt no-icon mono-ipt"
                    placeholder="输入 6 位邮箱验证码"
                    inputmode="numeric"
                    autocomplete="one-time-code"
                    @keyup.enter="onSubmit()"
                  />
                </div>
                <button
                  type="button"
                  class="code-btn"
                  :disabled="sendingCode || countdown > 0"
                  @click="sendCode"
                >
                  {{ countdown > 0 ? `${countdown}s 后重发` : sendingCode ? '发送中…' : '发送验证码' }}
                </button>
              </div>
            </div>

            <p v-if="errorMsg" class="err" role="alert">{{ errorMsg }}</p>

            <SwipeConfirm v-if="pendingSlide" focus-on-mount label="向右滑动确认创建账号" @confirm="onSubmit(true)" />
      <button v-else class="submit" :disabled="loading" @click="onSubmit()">
              {{ loading ? '创建中…' : setting.initialSetupRequired ? '创建并进入平台' : '创建账号' }}
            </button>

            <router-link class="switch-btn" to="/login">已有账号？返回登录</router-link>
            </template>
          </template>

          <div v-else-if="setting.registrationEnabled === false" class="closed">
            <span class="closed-ico" aria-hidden="true">
              <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                <rect x="5" y="11" width="14" height="10" rx="2" />
                <path d="M8 11V7a4 4 0 0 1 8 0v4" />
              </svg>
            </span>
            <p class="closed-title">{{ isPersonalMode ? '当前未开启自助注册' : '管理员已关闭自助注册' }}</p>
            <p class="closed-hint">
              {{ isPersonalMode
                ? '如需开放注册，请由管理员登录后在「面板设置」中配置邮件服务并开启注册开关。'
                : '请联系平台管理员为您创建账号或开启邀请码自助注册。' }}
            </p>
            <router-link class="switch-btn" to="/login">返回登录</router-link>
          </div>

          <div v-else class="closed">
            <p class="closed-title">暂时无法获取注册状态</p>
            <p class="closed-hint">请检查网络连接或稍后重试。</p>
            <button type="button" class="retry" @click="loadSettings">重新检测</button>
            <router-link class="switch-btn" to="/login">返回登录</router-link>
          </div>


    </AuthShell>

    <!-- 验证码弹窗：点「发送验证码」时才出现。挂到 body，避免被外壳的层叠上下文裁掉 -->
    <Teleport to="body">
      <div v-if="captchaOpen" class="captcha-mask" @click.self="captchaOpen = false">
        <div ref="captchaDialog" class="captcha-modal" role="dialog" aria-modal="true" aria-label="安全验证" tabindex="-1">
          <div class="cm-head">
            <span>安全验证</span>
            <button type="button" class="cm-close" aria-label="关闭" @click="captchaOpen = false">
              ×
            </button>
          </div>
          <p class="cm-tip">答对下面这道题，验证码将发送至：</p>
          <p class="cm-email"><span>{{ pendingEmail.split('@')[0] }}</span><wbr /><span>@{{ pendingEmail.split('@')[1] }}</span></p>
          <CaptchaField @passed="onCaptchaPassed" />
        </div>
      </div>
    </Teleport>
</template>

<style scoped>
.reg-header {
  margin-bottom: 16px;
}
.reg-title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.card-title {
  margin: 0;
  color: var(--text);
  font-size: 24px;
  font-weight: 700;
  letter-spacing: -0.02em;
  line-height: 1.3;
}
.edition-pill {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--accent-soft);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 12px;
  font-weight: 600;
}
.edition-pill.is-team {
  background: var(--accent-soft);
  border-color: var(--accent-border);
  color: var(--accent);
}
.reg-guide {
  margin: 8px 0 0;
  color: var(--text-muted);
  font-size: 13px;
  line-height: 1.6;
}

.step-track {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
  padding: 8px 12px;
  border-radius: 9px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
}
.step-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--text-muted);
}
.step-item b {
  display: grid;
  place-items: center;
  width: 19px;
  height: 19px;
  border-radius: 50%;
  background: var(--border);
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 700;
}
.step-item.is-on {
  color: var(--text);
  font-weight: 600;
}
.step-item.is-on b {
  background: var(--accent);
  color: var(--bg-card);
}
.step-item.is-done {
  color: var(--success-text, var(--success));
}
.step-item.is-done b {
  background: var(--success-soft);
  color: var(--success-text, var(--success));
}
.step-line {
  flex: 1;
  height: 1.5px;
  background: var(--border);
}
.step-line.is-done {
  background: var(--accent);
}

.edition-step { margin-top: 8px; }
.edition-options {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
  margin: 0 0 14px;
  padding: 0;
  border: 0;
}
.edition-options label {
  display: grid;
  align-content: start;
  gap: 6px;
  padding: 14px 14px;
  border: 1px solid var(--border-strong);
  border-radius: 10px;
  background: var(--bg-card);
  cursor: pointer;
  transition: border-color var(--dur-fast), background var(--dur-fast), box-shadow var(--dur-fast);
}
.edition-options label:hover {
  border-color: var(--accent-border);
}
.edition-options label.selected {
  border-color: var(--accent);
  background: var(--accent-soft);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--accent) 12%, transparent);
}
.edition-opt-top {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14.5px;
  font-weight: 600;
  color: var(--text);
}
.edition-options label small {
  font-size: 12px;
  line-height: 1.55;
  color: var(--text-muted);
}
.edition-options input { accent-color: var(--accent); }
.setup-back {
  display: inline-flex;
  align-items: center;
  margin: 0 0 12px;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--accent);
  font: inherit;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
}
.setup-back:hover { text-decoration: underline; }

.card-sub {
  margin: 8px 0 22px;
  color: var(--text-muted);
  font-size: var(--fs-sm);
  line-height: 1.65;
}

.field {
  margin-top: 13px;
}
.label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}
.label-row label {
  margin-bottom: 0;
}
.field label {
  display: block;
  margin-bottom: 6px;
  color: var(--text);
  font-size: 13.5px;
  font-weight: 600;
}
.field-counter {
  font-family: var(--font-mono);
  font-size: 11.5px;
  color: var(--text-muted);
  font-variant-numeric: tabular-nums;
}
.field-counter.is-ready {
  color: var(--success-text, var(--success));
  font-weight: 600;
}

.code-row {
  display: flex;
  gap: 8px;
  align-items: stretch;
}
.code-input {
  flex: 1;
  min-width: 0;
}
.code-btn {
  flex: none;
  height: 42px;
  padding: 0 14px;
  border: 1px solid var(--accent-border);
  border-radius: 8px;
  background: var(--accent-soft);
  color: var(--accent);
  font: inherit;
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition: color var(--dur-fast), background-color var(--dur-fast), border-color var(--dur-fast), transform var(--dur-fast);
}
.code-btn:hover:not(:disabled) {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--bg-card);
}
.code-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.input-wrap {
  position: relative;
}
.input-icon {
  position: absolute;
  top: 50%;
  left: 13px;
  color: var(--text-faint);
  transform: translateY(-50%);
  pointer-events: none;
  transition: color var(--dur-fast) var(--ease-out);
}
.input-wrap:focus-within .input-icon {
  color: var(--accent);
}

.ipt {
  width: 100%;
  height: 42px;
  padding: 0 13px 0 38px;
  border: 1px solid var(--login-input-border, var(--border-strong));
  border-radius: 8px;
  background: var(--bg-input);
  color: var(--text);
  font-family: inherit;
  font-size: 14px;
  outline: none;
  box-sizing: border-box;
  transition: border-color var(--dur-fast) var(--ease-out), box-shadow var(--dur-fast) var(--ease-out);
}
.ipt.no-icon {
  padding-left: 13px;
}
.ipt.has-trail {
  padding-right: 52px;
}
.ipt.mono-ipt {
  font-family: var(--font-mono);
  letter-spacing: 0.03em;
}
.ipt:hover {
  border-color: color-mix(in srgb, var(--accent) 45%, var(--border-strong));
}
.ipt:focus {
  border-color: var(--accent);
  background: var(--bg-card);
  box-shadow: 0 0 0 3px var(--accent-soft);
}
.ipt::placeholder {
  color: var(--text-faint);
}

.ipt-toggle {
  position: absolute;
  top: 50%;
  right: 8px;
  transform: translateY(-50%);
  padding: 3px 7px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}
.ipt-toggle:hover {
  color: var(--accent);
  background: var(--accent-soft);
}

.pwd-rules {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 12px;
  margin-top: 6px;
  font-size: 12px;
  color: var(--text-muted);
}
.pwd-rules span.ok {
  color: var(--success-text, var(--success));
  font-weight: 500;
}

.setup-proof-card {
  margin-top: 10px;
  padding: 12px 14px;
  border: 1px solid var(--accent-border);
  border-radius: 10px;
  background: color-mix(in srgb, var(--accent-soft) 55%, var(--bg-card));
}
.setup-proof-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
}
.setup-proof-head label {
  margin: 0;
  color: var(--text);
  font-size: 13px;
  font-weight: 600;
}
.setup-proof-badge {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--bg-card);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
}
.setup-proof-tip {
  margin: 7px 0 0;
  font-size: 12px;
  color: var(--text-muted);
  line-height: 1.5;
}

.err {
  margin: 12px 0 0;
  padding: 9px 12px;
  border-left: 3px solid var(--danger);
  border-radius: 6px;
  background: var(--danger-soft);
  color: var(--danger);
  font-size: 13px;
  line-height: 1.55;
}

.submit {
  width: 100%;
  height: 44px;
  margin-top: 18px;
  border: 0;
  border-radius: 8px;
  background: var(--accent);
  color: var(--brand-on, #fff);
  font-family: inherit;
  font-size: 15px;
  font-weight: 600;
  letter-spacing: 0.04em;
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out), transform var(--dur-fast) var(--ease-out),
    box-shadow var(--dur-fast) var(--ease-out);
}
.submit:hover:not(:disabled) {
  background: var(--accent-hover);
  box-shadow: 0 6px 18px color-mix(in srgb, var(--accent) 24%, transparent);
}
.submit:not(:disabled):active {
  transform: scale(0.99);
}
.submit:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.switch-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 40px;
  margin-top: 12px;
  border: 1px solid var(--border-strong);
  border-radius: 8px;
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-size: 13.5px;
  font-weight: 500;
  text-decoration: none;
  box-sizing: border-box;
  transition: border-color var(--dur-fast), color var(--dur-fast), background var(--dur-fast);
}
.switch-btn:hover {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}

.closed {
  display: grid;
  justify-items: center;
  gap: 8px;
  padding: 18px 8px 6px;
  text-align: center;
}
.closed-ico {
  display: grid;
  place-items: center;
  width: 44px;
  height: 44px;
  margin-bottom: 4px;
  border-radius: 12px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--text-muted);
}
.closed-title {
  margin: 0;
  color: var(--text);
  font-size: 16px;
  font-weight: 700;
}
.closed-hint {
  margin: 0 0 8px;
  color: var(--text-muted);
  font-size: 13.5px;
  line-height: 1.65;
}
.retry {
  padding: 8px 22px;
  border: 1px solid var(--accent-border);
  border-radius: 8px;
  background: var(--accent-soft);
  color: var(--accent);
  font-family: inherit;
  font-size: 13.5px;
  font-weight: 600;
  cursor: pointer;
  transition: color var(--dur-fast), background-color var(--dur-fast), border-color var(--dur-fast), transform var(--dur-fast);
}
.retry:hover {
  background: var(--accent);
  color: var(--bg-card);
}

/* ---- 滑块验证弹窗 ---- */
.captcha-mask {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: grid;
  place-items: center;
  padding: 20px;
  background: rgba(2, 8, 18, 0.55);
  backdrop-filter: blur(4px);
}
.captcha-modal {
  width: 100%;
  max-width: 360px;
  max-height: calc(100dvh - 40px);
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: 18px 18px 16px;
  border-radius: 16px;
  border: 1px solid var(--border);
  background: var(--bg-card);
  box-shadow: 0 30px 70px -30px rgba(2, 8, 18, 0.6);
  box-sizing: border-box;
  animation: cm-in var(--dur-base) var(--ease-out) both;
}
@keyframes cm-in {
  from {
    opacity: 0;
    transform: translateY(10px) scale(0.98);
  }
}
.cm-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: var(--fs-base);
  font-weight: 700;
  color: var(--text);
}
.cm-close {
  width: 28px;
  height: 28px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--text-muted);
  font-size: 20px;
  line-height: 1;
  cursor: pointer;
}
.cm-close:hover {
  background: var(--bg-hover);
}
.cm-tip {
  margin: 8px 0 4px;
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--text-muted);
}
.cm-email {
  margin: 0 0 12px;
  color: var(--text);
  font-weight: 600;
  font-size: var(--fs-xs);
  line-height: 1.5;
  overflow-wrap: anywhere;
}
</style>

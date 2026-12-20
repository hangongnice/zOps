<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, useTemplateRef } from 'vue'
import { useRouter } from 'vue-router'
import AuthShell from '@/components/auth/AuthShell.vue'
import { loginApi } from '@/api/auth'
import { getSetting, type PublicSetting } from '@/api/setting'
import { toErrorText } from '@/api/http'
import { ElMessage } from '@/plugins/element-plus'
import { rememberLogin, useAuthStore } from '@/stores/auth'
import { useAuthPageSettings } from '@/composables/useAuthPageSettings'
import { TEAM_WORKSPACE, workspaceBase } from '@/utils/workspace'

const router = useRouter()
const auth = useAuthStore()
const { setting, loadSettings, loadingSettings } = useAuthPageSettings('登录')
const teamSetting = ref<PublicSetting>()
const localPortal = computed(() => setting.value.desktopTeam)
function recheck() {
  if (!loadingSettings.value && !teamSetting.value && setting.value.deploymentMode === 'personal') void loadSettings()
}
onMounted(() => window.addEventListener('focus', recheck))
onBeforeUnmount(() => window.removeEventListener('focus', recheck))
const editions = [
  { id: 'personal', name: '个人版' },
  { id: 'enterprise', name: '团队版' },
] as const
const displaySetting = computed(() => teamSetting.value ?? setting.value)
const initialSetup = computed(() => displaySetting.value.initialSetupRequired === true)
const activeEdition = computed(() => teamSetting.value ? 'enterprise' : setting.value.deploymentMode)
const username = ref('')
const password = ref('')
const visible = ref(false)
const loading = ref(false)
const selectingTeam = ref(false)
const attempted = ref(false)
const params = new URLSearchParams(window.location.search)
const errorMsg = ref(params.get('expired') === '1' ? '登录已过期，请重新登录' : '')
const accountInput = useTemplateRef<HTMLInputElement>('accountInput')
const passwordInput = useTemplateRef<HTMLInputElement>('passwordInput')
const accountMissing = computed(() => attempted.value && !username.value.trim())
const passwordMissing = computed(() => attempted.value && !password.value)

function resetLoginForm() {
  username.value = ''
  password.value = ''
  attempted.value = false
  errorMsg.value = ''
}

async function selectTeam() {
  if (loading.value || selectingTeam.value || teamSetting.value) return
  selectingTeam.value = true
  try {
    const result = await getSetting(TEAM_WORKSPACE)
    if (result.code !== 0 || (result.data?.deploymentMode !== 'enterprise' &&
      !(result.data?.initialSetupRequired && result.data.setupMode === 'enterprise'))) {
      throw new Error('团队版暂时无法连接')
    }
    resetLoginForm()
    teamSetting.value = result.data
  } catch (e) { errorMsg.value = toErrorText(e, '团队版暂时无法连接') }
  finally { selectingTeam.value = false }
}

function selectPersonal() {
  if (loading.value || !teamSetting.value) return
  teamSetting.value = undefined
  resetLoginForm()
}

async function onSubmit() {
  if (loading.value || selectingTeam.value) return
  attempted.value = true
  errorMsg.value = ''
  if (accountMissing.value || passwordMissing.value) {
    const firstMissing = accountMissing.value ? accountInput : passwordInput
    firstMissing.value?.focus()
    return
  }

  loading.value = true
  try {
    const resp = teamSetting.value
      ? await loginApi(username.value.trim(), password.value, TEAM_WORKSPACE)
      : await loginApi(username.value.trim(), password.value)
    if (resp.code !== 0) {
      errorMsg.value = resp.message || '登录失败，请重新登录'
      return
    }
    const isAdmin = resp.data.admin === true
    const destination = isAdmin && activeEdition.value !== 'personal' ? '/platform' : '/overview'
    if (teamSetting.value) {
      rememberLogin(resp.data.username, resp.data.nickname, resp.data.admin === true, TEAM_WORKSPACE)
      window.location.assign(`${TEAM_WORKSPACE}${destination}`)
      return
    }
    auth.setLogin(resp.data.username, resp.data.nickname, resp.data.admin === true)
    ElMessage.success('登录成功')
    const path = params.get('returnTo') || ''
    const safe = /^\/[a-z0-9-]+(?:\/[a-z0-9-]+)*$/i.test(path) && router.resolve(path).meta.requiresAuth
    await router.replace(safe ? path : destination)
  } catch (e) {
    errorMsg.value = toErrorText(e, '暂时无法登录，请稍后重试')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <AuthShell :setting="displaySetting">
    <h1>{{ initialSetup ? '初始化平台账号' : '账号登录' }}</h1>
    <p v-if="initialSetup" class="setup-intro">选择已启用的版本，使用部署口令创建首个账号。</p>
    <div v-if="initialSetup || activeEdition" class="edition-row" role="group" aria-label="版本入口">
      <template v-for="edition in editions" :key="edition.id">
        <a v-if="teamSetting && initialSetup && edition.id === 'enterprise'" class="edition-option edition-link current"
          data-edition="enterprise" :href="`${TEAM_WORKSPACE}/register?edition=enterprise`">
          初始化团队版 <span aria-hidden="true">›</span>
        </a>
        <button v-else-if="setting.localTeamAvailable && !workspaceBase" type="button"
          class="edition-option edition-link" :data-edition="edition.id" :aria-pressed="activeEdition === edition.id"
          :class="{ current: activeEdition === edition.id }" :disabled="loading || selectingTeam"
          @click="edition.id === 'enterprise' ? selectTeam() : selectPersonal()">
          {{ edition.name }} <span v-if="activeEdition === edition.id" class="edition-dot" aria-hidden="true"></span>
        </button>
        <a v-else-if="workspaceBase && edition.id === 'personal'" class="edition-option edition-link" data-edition="personal" href="/login">
          个人版 <span aria-hidden="true">›</span>
        </a>
        <RouterLink
          v-else-if="initialSetup && (!displaySetting.setupMode || displaySetting.setupMode === edition.id)"
          class="edition-option edition-link" :data-edition="edition.id"
          :to="{ path: '/register', query: { edition: edition.id } }"
        >
          {{ edition.name }} <span aria-hidden="true">›</span>
        </RouterLink>
        <button v-else-if="activeEdition === 'personal' && edition.id === 'enterprise' && localPortal?.phase === 'offline'"
          type="button" class="edition-option edition-link" data-edition="enterprise"
          :disabled="loadingSettings" @click="recheck">
          团队版 <span class="edition-state">{{ loadingSettings ? '检测中…' : '未连接' }}</span>
        </button>
        <a v-else-if="activeEdition === 'personal' && edition.id === 'enterprise' && setting.teamLoginUrl"
          class="edition-option edition-link" :data-edition="edition.id" :href="setting.teamLoginUrl" rel="noreferrer">
          {{ edition.name }} <span v-if="localPortal?.phase === 'setup'" class="edition-state">去初始化</span><span aria-hidden="true">›</span>
        </a>
        <div v-else class="edition-option" :class="{ current: activeEdition === edition.id }"
          :data-edition="edition.id" :aria-current="activeEdition === edition.id ? 'true' : undefined">
          <span>{{ edition.name }}</span>
          <span v-if="activeEdition !== edition.id" class="edition-state">未启用</span>
          <span v-else class="edition-dot" aria-hidden="true"></span>
        </div>
      </template>
    </div>

    <p v-if="localPortal?.phase === 'offline'" class="portal-hint" role="status">
      团队版入口已开启。请双击项目中的“启动团队版.cmd”，再点击“团队版”重新检测。
    </p>
    <p v-else-if="localPortal?.phase === 'setup'" class="portal-hint" role="status">
      团队版等待初始化。点击“团队版”创建首个管理员，部署口令可在“启动团队版.cmd”的窗口中查看。
    </p>
    <p v-else-if="!initialSetup && activeEdition === 'enterprise' && displaySetting.registrationEnabled === false"
       class="portal-hint" role="status">团队版未开放自助注册。已有团队账号可直接登录。</p>

    <form v-if="!initialSetup" novalidate aria-label="账号登录" @submit.prevent="onSubmit" @input="errorMsg = ''">
      <div class="field">
        <label for="login-username">账号</label>
        <input
          id="login-username"
          ref="accountInput"
          v-model="username"
          name="username"
          placeholder="请输入账号"
          autocomplete="username"
          autocapitalize="none"
          spellcheck="false"
          required
          :aria-invalid="accountMissing"
          :aria-describedby="accountMissing ? 'account-error' : undefined"
        />
        <p v-if="accountMissing" id="account-error" class="field-error">请输入账号</p>
      </div>

      <div class="field">
        <div class="password-label">
          <label for="login-password">密码</label>
          <a v-if="teamSetting" :href="`${TEAM_WORKSPACE}/reset-password`">忘记密码？</a>
          <RouterLink v-else to="/reset-password">忘记密码？</RouterLink>
        </div>
        <div class="password-input">
          <input
            id="login-password"
            ref="passwordInput"
            v-model="password"
            name="password"
            :type="visible ? 'text' : 'password'"
            placeholder="请输入密码"
            autocomplete="current-password"
            required
            :aria-invalid="passwordMissing"
            :aria-describedby="passwordMissing ? 'password-error' : undefined"
          />
          <button type="button" class="visibility" aria-label="显示密码" :aria-pressed="visible"
            :title="visible ? '隐藏密码' : '显示密码'" @click="visible = !visible">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65"
              stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M2 12s3.6-6.5 10-6.5S22 12 22 12s-3.6 6.5-10 6.5S2 12 2 12Z" />
              <circle cx="12" cy="12" r="2.7" />
              <path v-if="visible" d="m3 3 18 18" />
            </svg>
          </button>
        </div>
        <p v-if="passwordMissing" id="password-error" class="field-error">请输入密码</p>
      </div>

      <p v-if="errorMsg" class="login-error" role="alert">{{ errorMsg }}</p>
      <button class="login-submit" type="submit" :disabled="loading || selectingTeam" :aria-busy="loading">
        {{ loading ? '正在登录…' : '登录' }}
      </button>
    </form>

    <p v-if="!initialSetup && displaySetting.registrationEnabled === true" class="register-link">
      <span>还没有账号？</span>
      <a v-if="teamSetting" :href="`${TEAM_WORKSPACE}/register`">注册账号</a>
      <RouterLink v-else to="/register">注册账号</RouterLink>
    </p>
  </AuthShell>
</template>

<style scoped>
.portal-hint {background:var(--accent-soft);color:var(--text-secondary);padding:10px 13px;border-radius:10px;font-size:13px;line-height:1.65;margin:0 0 16px;overflow-wrap:anywhere}

h1 {
  margin: 0;
  color: var(--text);
  font-size: clamp(26px, 2.4vw, 32px);
  line-height: 1.35;
  letter-spacing: -.025em;
}

h1 { margin-block-end: 18px; }
.setup-intro { margin: -8px 0 18px; color: var(--text-muted); font-size: 13.5px; line-height: 1.6; }
.edition-row { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; margin-block-end: 20px; }
.edition-row.single { grid-template-columns: minmax(0, 1fr); }
.edition-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  min-height: 44px;
  padding: 6px 12px;
  border: 1px solid var(--border);
  border-radius: 8px;
  color: var(--text-muted);
  font-size: 14px;
  font-weight: 600;
}
.edition-option.current, .edition-link:hover {
  background: var(--accent-soft);
  border-color: var(--accent);
  color: var(--accent);
}
.edition-link { color: var(--text); }
.edition-link:hover { text-decoration: none; }
.edition-state { font-size: 12px; font-weight: 400; }
.edition-dot { width: 7px; height: 7px; border-radius: 50%; background: currentColor; }

.field + .field { margin-top: 20px; }
label { display: block; font-size: 14px; font-weight: 600; }
.password-label { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; }
a { color: var(--accent); font-size: 14px; text-decoration: none; }
a:hover { text-decoration: underline; }
.password-input { position: relative; }
input {
  display: block;
  width: 100%;
  height: 48px;
  margin-top: 8px;
  padding: 0 14px;
  box-sizing: border-box;
  border: 1px solid var(--login-input-border);
  border-radius: 8px;
  outline: 0;
  background: var(--bg-input);
  color: var(--text);
  font: inherit;
  font-size: 16px;
}
input::placeholder { color: var(--text-faint); opacity: 1; }
input[aria-invalid="true"] { border-color: var(--danger); }
input:focus { border-color: var(--accent); box-shadow: 0 0 0 3px var(--accent-soft); }
input::-ms-reveal { display: none; }
.password-input input { padding-right: 50px; }
.visibility {
  position: absolute;
  inset: 2px 2px 2px auto;
  display: grid;
  place-items: center;
  width: 44px;
  padding: 0;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--text-muted);
  cursor: pointer;
}
.visibility:hover { color: var(--accent); }
.visibility svg { width: 20px; height: 20px; }

.field-error, .login-error { color: var(--danger); font-size: 13px; line-height: 1.6; }
.field-error { margin: 4px 0 0; }
.login-error {
  margin: 16px 0 0;
  padding: 10px 12px;
  border-left: 3px solid var(--danger);
  border-radius: 4px;
  overflow-wrap: anywhere;
  background: var(--danger-soft);
}
.login-submit {
  width: 100%;
  min-height: 48px;
  margin-top: 26px;
  border: 0;
  border-radius: 8px;
  background: var(--accent);
  color: var(--brand-on);
  font: inherit;
  font-size: 16px;
  font-weight: 600;
  cursor: pointer;
}
.login-submit:hover:not(:disabled) { background: var(--accent-hover); }
.login-submit:disabled { opacity: .72; cursor: wait; }
a:focus-visible, button:focus-visible { outline: 2px solid var(--accent); outline-offset: 3px; }
.register-link {
  margin: 24px 0 0;
  padding-top: 20px;
  border-top: 1px solid var(--border);
  text-align: center;
  color: var(--text-muted);
  font-size: 14px;
}
</style>

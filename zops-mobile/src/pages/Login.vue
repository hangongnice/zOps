<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { androidUpdates, checkUpdate, latest } from '../lib/updates'
import SkinPicker from '../components/SkinPicker.vue'
import { phone, panel, loginBody, takeFields } from '../lib/loginFields'
import I from '../components/I.vue'
import { ApiError, Client, forgetLogin } from '../lib/api'
import { android } from '../lib/notifications'
import { endpoint } from '../lib/rules'
import { auth, dark, reset, tell, useAction, sync } from '../lib/state'
import { touch } from '../lib/touch'
import { ask } from '../lib/ui'
import type { MeInfo } from '../lib/models'
const { form, fieldset, address, prefix, username, password, team, remember, keep, bind } = takeFields()
const enterprise = ref(team.getAttribute('aria-pressed') === 'true')
const newPass = ref(''), change = ref(false)
const { busy, error, run } = useAction()
const mode = computed(() => (enterprise.value ? 'enterprise' : 'personal'))
const secure = ref(!/^http:/i.test(address.value.trim()))
const restoring = ref(android && localStorage.getItem('v2.session') === '1')
const retry = ref(false)
const reveal = ref(false)
function mask() { reveal.value = false }
function resetEntry() {
  mask()
  newPass.value = ''
  change.value = false
  error.value = ''
  secure.value = !/^http:/i.test(address.value.trim())
}
form.addEventListener('spacechange', () => {
  enterprise.value = team.getAttribute('aria-pressed') === 'true'
  resetEntry()
  touch('select')
})
form.addEventListener('input', e => {
  if (e.target === address || e.target === prefix || e.target === username) resetEntry()
})
password.onblur = mask
watch(busy, value => {
  fieldset.disabled = value
  form.setAttribute('aria-busy', String(value))
})
watch(change, value => { password.enterKeyHint = value ? 'next' : 'go' })
watch([change, secure], ([changing, https]) => {
  keep.hidden = !android || changing || !https
}, { immediate: true })
watch(reveal, (visible, _, cleanup) => {
  password.type = visible ? 'text' : 'password'
  if (!visible) return
  const timer = window.setTimeout(mask, 8000)
  cleanup(() => clearTimeout(timer))
})
if (!panel.isConnected) phone.prepend(panel)
function showForm() {
  bind(login)
  if (!form.isConnected) loginBody.append(form)
}
if (!restoring.value) showForm()
onMounted(() => {
  document.addEventListener('visibilitychange', mask)
  window.addEventListener('blur', mask)
  if (restoring.value) void resume()
})
onBeforeUnmount(() => {
  document.removeEventListener('visibilitychange', mask)
  window.removeEventListener('blur', mask)
  password.value = newPass.value = username.value = ''
  form.remove()
  panel.remove()
})
let pending: Client | undefined

function client() {
  const c = new Client(endpoint(address.value, enterprise.value ? prefix.value : ''), () => {
    if (auth.value?.client !== c) return
    reset()
    tell('登录状态已失效，请重新登录')
  })
  return c
}
function enter(c: Client, me: MeInfo) {
  auth.value = { client: c, me, enterprise: enterprise.value }
  password.value = ''
  void sync()
}
function manual() {
  pending?.end()
  pending = undefined
  forgetLogin()
  showForm()
  restoring.value = false
}
async function resume() {
  retry.value = false
  let verifiedStore = false
  try {
    if (!remember.checked || !secure.value) return manual()
    const c = (pending = client())
    const expected = await c.restore(mode.value)
    verifiedStore = true
    const me = await c.verifiedIdentity(mode.value, expected)
    if (pending === c && c.active) enter(c, me)
  } catch (e) {
    if (!restoring.value) return
    if (!verifiedStore || (e instanceof ApiError && (e.code === 401 || e.code === 403))) {
      manual()
      error.value = '登录状态已失效，请重新登录'
    } else {
      pending?.end()
      retry.value = true
    }
  }
}
function login() {
  mask()
  return run(async () => {
    const c = client()
    if (!username.value.trim() || !password.value) throw Error('请填写账号和密码')
    if (
      c.base.startsWith('http:') &&
      !(await ask(
        '当前地址使用明文 HTTP',
        '正式版仅支持 HTTPS。调试包的 HTTP 连接可能暴露登录信息和终端内容，仅在可信隔离环境中继续。',
        '继续连接',
        true
      ))
    )
      return
    let logged = false
    try {
      await c.login(username.value.trim(), password.value)
      logged = true
      const me = await c.verifiedIdentity(mode.value)
      if (me.mustChangePassword) {
        if (!newPass.value) {
          change.value = true
          throw Error('首次登录需要修改密码，请填写新密码')
        }
        await c.post('/users/me/password', { oldPassword: password.value, newPassword: newPass.value })
        password.value = newPass.value = ''
        change.value = false
        throw Error('密码已修改，请重新登录')
      }
      localStorage.setItem('v2.address', address.value.trim())
      localStorage.setItem('v2.prefix', prefix.value.trim())
      localStorage.setItem('v2.mode', mode.value)
      if (android) {
        localStorage.setItem('v2.keep', remember.checked ? 'on' : 'off')
        if (remember.checked && c.base.startsWith('https:')) {
          try {
            await c.remember(me, mode.value)
          } catch {
            forgetLogin()
            tell('本机无法安全保存登录状态，仅本次有效')
          }
        } else forgetLogin()
      }
      enter(c, me)
    } catch (e) {
      if (c.active && logged) {
        try {
          await c.post('/auth/logout', {}, 5000)
        } catch {}
        c.end()
      }
      throw e
    }
  })
}
</script>
<template>
  <Teleport to="#login-actions">
    <button v-if="androidUpdates" class="link login-update" :disabled="busy" @click="checkUpdate(true)">
      <I name="cloud-download" :n="17" />
      <span class="cut">{{ latest?.available ? '发现新版 ' + latest.version : '检查更新' }}</span>
    </button>
    <div class="grow" />
    <SkinPicker />
    <button aria-label="切换明暗" class="back" @click="dark = !dark">
      <I :name="dark ? 'sun' : 'moon'" />
    </button>
  </Teleport>
  <Teleport v-if="restoring" to="#signin main">
    <section class="card">
      <div class="stack">
        <h2 role="status">{{ retry ? '暂时无法核验身份' : '正在恢复登录…' }}</h2>
        <div class="sub">{{ retry ? '请检查网络后重试，已保留本机登录状态。' : address.value }}</div>
        <button v-if="retry" class="btn primary" @click="resume">重试</button>
        <button class="link full" @click="manual">使用密码登录</button>
      </div>
    </section>
  </Teleport>
  <template v-else>
    <Teleport to="#password-field">
      <button type="button" class="back" aria-label="显示密码" :aria-pressed="reveal"
        @pointerdown.prevent @click="reveal = !reveal" @blur="mask">
        <I name="eye" :n="18" />
      </button>
    </Teleport>
    <Teleport to="#login-tail">
      <label v-if="change"
        >新密码<input type="password" required v-model="newPass" enterkeyhint="go" autocomplete="new-password"
      /></label>
      <small v-if="android && !secure">正式版请使用 HTTPS。调试包的 HTTP 连接仅本次有效。</small>
      <div v-if="error" role="alert" class="chip bad">{{ error }}</div>
      <button class="btn primary">
        {{ busy ? (change ? '保存中…' : '连接中…') : change ? '保存新密码' : '登录' }}
        <I :name="busy ? 'loader' : 'arrow-right'" :n="18" />
      </button>
    </Teleport>
  </template>
</template>

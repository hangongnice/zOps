<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { androidUpdates, checkUpdate, latest } from '../lib/updates'
import SkinPicker from '../components/SkinPicker.vue'
import BrandMark from '../components/BrandMark.vue'
import I from '../components/I.vue'
import { ApiError, Client, forgetLogin } from '../lib/api'
import { android } from '../lib/notifications'
import { endpoint } from '../lib/rules'
import { auth, dark, reset, tell, useAction, sync } from '../lib/state'
import { ask } from '../lib/ui'
import type { MeInfo } from '../lib/models'
const address = ref(localStorage.getItem('v2.address') || ''),
  enterprise = ref(localStorage.getItem('v2.mode') === 'enterprise')
const prefix = ref(localStorage.getItem('v2.prefix') ?? '/team-edition'),
  username = ref(''),
  password = ref(''),
  newPass = ref(''),
  change = ref(false)
const { busy, error, run } = useAction()
const mode = computed(() => (enterprise.value ? 'enterprise' : 'personal'))
const secure = computed(() => !/^http:/i.test(address.value.trim()))
const remember = ref(localStorage.getItem('v2.keep') !== 'off')
const restoring = ref(android && localStorage.getItem('v2.session') === '1')
const retry = ref(false)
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
  restoring.value = false
}
async function resume() {
  retry.value = false
  let verifiedStore = false
  try {
    if (!remember.value || !secure.value) return manual()
    const c = (pending = client())
    const expected = await c.restore(mode.value)
    verifiedStore = true
    const me = await c.identity(expected)
    await c.verifyMode(mode.value)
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
onMounted(() => {
  if (restoring.value) void resume()
})
watch([address, enterprise, prefix, username], () => {
  password.value = ''
  newPass.value = ''
  change.value = false
  error.value = ''
})
function login() {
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
      const me = await c.identity()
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
      await c.verifyMode(mode.value)
      localStorage.setItem('v2.address', address.value.trim())
      localStorage.setItem('v2.prefix', prefix.value.trim())
      localStorage.setItem('v2.mode', mode.value)
      if (android) {
        localStorage.setItem('v2.keep', remember.value ? 'on' : 'off')
        if (remember.value && c.base.startsWith('https:')) {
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
  <header class="bar">
    <div class="grow" />
    <SkinPicker />
    <button aria-label="切换明暗" class="back" @click="dark = !dark">
      <I :name="dark ? 'sun' : 'moon'" />
    </button>
  </header>
  <main class="login enter">
    <div class="scenery login-hero">
      <div class="flex">
        <BrandMark :size="36" />
        <h1>zOps 智维</h1>
      </div>
      <p class="muted">登录运维工作区</p>
    </div>
    <section v-if="restoring" class="card">
      <div class="stack">
        <h2 role="status">{{ retry ? '暂时无法核验身份' : '正在恢复登录…' }}</h2>
        <div class="sub">{{ retry ? '请检查网络后重试，已保留本机登录状态。' : address }}</div>
        <button v-if="retry" class="btn primary" @click="resume">重试</button>
        <button class="link full" @click="manual">使用密码登录</button>
      </div>
    </section>
    <form v-else class="card" @submit.prevent="login">
      <fieldset class="stack" :disabled="busy">
        <div class="tabs">
          <button
            v-for="(name, i) in ['个人版', '团队版']"
            type="button"
            class="tab"
            :class="{ on: enterprise === !!i }"
            :aria-pressed="enterprise === !!i"
            @click="enterprise = !!i"
          >
            <span>{{ name }}</span>
          </button>
        </div>
        <label
          >服务地址<input
            type="url"
            inputmode="url"
            required
            v-model="address"
            placeholder="https://ops.example.com"
            autocomplete="off"
            autocapitalize="off"
        /></label>
        <label v-if="enterprise"
          >团队路径<input v-model="prefix" placeholder="独立部署可留空" autocapitalize="off"
        /></label>
        <label
          >账号<input
            v-model="username"
            required
            placeholder="输入登录账号"
            autocomplete="username"
            autocapitalize="off"
        /></label>
        <label
          >密码<input
            type="password"
            v-model="password"
            required
            placeholder="输入登录密码"
            autocomplete="current-password"
        /></label>
        <label v-if="change"
          >新密码<input type="password" required v-model="newPass" autocomplete="new-password"
        /></label>
        <label v-if="android && !change && secure" class="check">
          <input type="checkbox" v-model="remember" />
          <span>保持登录</span>
          <small>仅限此设备</small>
        </label>
        <small v-if="android && !secure">正式版请使用 HTTPS。调试包的 HTTP 连接仅本次有效。</small>
        <div v-if="error" role="alert" class="chip bad">{{ error }}</div>
        <button class="btn primary">{{ busy ? '连接中…' : change ? '保存新密码' : '登录' }}</button>
      </fieldset>
    </form>
    <button
      class="link full"
      style="margin-top: 8px"
      v-if="androidUpdates"
      :disabled="busy"
      @click="checkUpdate(true)"
    >
      {{ latest?.available ? '发现新版 ' + latest.version : '检查更新' }}
    </button>
  </main>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { matchingTools } from '../lib/catalog'
import I from '../components/I.vue'
const query = ref('')
const groups = computed(() => matchingTools(query.value))
import { androidUpdates, latest, installedVersion, checkUpdate } from '../lib/updates'
import SkinPicker from '../components/SkinPicker.vue'
import DutyToggle from '../components/DutyToggle.vue'
import Frame from '../components/Frame.vue'
import Row from '../components/Row.vue'
import { useRouter } from 'vue-router'
import {
  auth,
  team,
  teams,
  sync,
  reset,
  tell,
  epoch,
  dark,
  useAction,
  errors,
  refreshing
} from '../lib/state'
import { forgetLogin } from '../lib/api'
import { ask } from '../lib/ui'
import { same } from '../lib/rules'
const router = useRouter(),
  { busy, error, run } = useAction()
function change(e: Event) {
  team.value = teams.value.find((t) => same(t.id, (e.target as HTMLSelectElement).value))
  void sync()
}
function logout() {
  void run(async () => {
    const client = auth.value?.client
    if (
      !client ||
      !(await ask(
        '退出登录？',
        '本机将结束所有终端与值班提醒，移除当前会话。再次连接需要重新输入密码。',
        '退出登录'
      ))
    )
      return
    if (client !== auth.value?.client) return
    forgetLogin()
    const revoke = client.post('/auth/logout', {}, 5000)
    reset()
    const signedOut = epoch.value
    try {
      await revoke
    } catch {
      if (!auth.value && signedOut === epoch.value) tell('本机已退出，服务端注销状态未确认')
    }
  })
}
</script>
<template>
  <Frame
    tab="/tools"
    title="工具"
    :loading="busy || refreshing"
    :error="error || errors.find((e) => e.startsWith('团队'))"
    :refresh="sync"
  >
    <div class="card">
      <div class="between">
        <h2>{{ auth?.me.nickname || auth?.me.username }}</h2>
        <span class="badge">{{ auth?.enterprise ? '团队版' : '个人版' }}</span>
      </div>
      <p class="sub">{{ auth?.client.base }}</p>
      <label v-if="auth?.enterprise && teams.length"
        >审批与交接团队<select :value="team?.id" @change="change">
          <option v-for="t in teams" :value="t.id">{{ t.name }}</option>
        </select></label
      >
      <small v-if="auth?.enterprise">主机与告警按账号可见范围展示。</small>
    </div>
    <div class="tool-search">
      <label class="search"
        ><I name="search" :n="18" /><input
          v-model="query"
          type="search"
          placeholder="查找工具，例如 CPU、日志、巡检"
          aria-label="查找工具"
      /></label>
    </div>
    <section v-for="group in groups" :key="group.title">
      <div class="head">
        <h2>{{ group.title }}</h2>
        <small>{{ group.items.length }} 项</small>
      </div>
      <div class="tool-grid">
        <button v-for="t in group.items" :key="t.url" @click="router.push(t.url)">
          <I :name="t.icon" :n="22" /><span>{{ t.label }}</span>
        </button>
      </div>
    </section>
    <p v-if="!groups.length" class="empty">
      没有匹配的工具<button class="link full" @click="query = ''">清除搜索</button>
    </p>
    <div class="head"><h2>偏好与账号</h2></div>
    <div class="card group">
      <SkinPicker row />
      <Row
        :icon="dark ? 'sun' : 'moon'"
        title="切换明暗"
        :sub="dark ? '夜间模式' : '日间模式'"
        @click="dark = !dark"
      />
      <Row
        v-if="androidUpdates"
        icon="cloud-download"
        title="检查更新"
        :sub="'当前版本 ' + installedVersion"
        @click="checkUpdate(true)"
        ><span class="badge" v-if="latest?.available">新版 {{ latest.version }}</span></Row
      >
      <DutyToggle />
      <Row icon="bell" title="消息中心" @click="router.replace('/inbox?tab=messages')" />
      <Row
        icon="circle-user-round"
        title="退出登录"
        :disabled="busy"
        sub="退出后可更换服务器或版本"
        @click="logout"
      />
    </div>
    <p class="empty sub">zOps 智维 · {{ installedVersion }}</p>
  </Frame>
</template>

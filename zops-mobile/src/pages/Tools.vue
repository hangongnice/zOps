<script lang="ts">
import { shallowRef, watch } from 'vue'
import { epoch } from '../lib/state'

const recent = shallowRef<string[]>([])
watch(epoch, () => { recent.value = [] }, { flush: 'sync' })
</script>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { useListState } from '../lib/listState'
import { matchingTools, toolGroups } from '../lib/catalog'
import I from '../components/I.vue'
import { androidUpdates, latest, installedVersion, checkUpdate } from '../lib/updates'
import SkinPicker from '../components/SkinPicker.vue'
import DutyToggle from '../components/DutyToggle.vue'
import Frame from '../components/Frame.vue'
import Row from '../components/Row.vue'
import { useRouter } from 'vue-router'
import {
  auth,
  resumed,
  useLoad,
  team,
  teams,
  sync,
  reset,
  tell,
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
const { query } = useListState({ query: '' })
const { data: avatar, refresh: loadAvatar } = useLoad(async () => {
  const account = auth.value
  if (!account) return
  const result = await account.client.get<{ username: string; image: string | null }>('/users/me/avatar', 9000)
  if (account === auth.value && result?.username === account.me.username &&
      typeof result.image === 'string' && result.image.startsWith('data:image/png;base64,')) return result.image
})
watch(resumed, () => void loadAvatar(true))
function refreshTools() {
  void loadAvatar(true)
  return sync()
}
const search = ref<HTMLInputElement>()
const catalog = toolGroups.flatMap(group => group.items)
const groups = computed(() => {
  if (query.value.trim()) return matchingTools(query.value)
  if (!recent.value.length) return toolGroups
  // 最近使用的入口上移，在目录内只保留一份。
  const items = recent.value.map(url => catalog.find(t => t.url === url)!)
  return [{ title: '最近使用', items }, ...toolGroups.map(group => ({
    title: group.title,
    items: group.items.filter(t => !recent.value.includes(t.url))
  })).filter(group => group.items.length)]
})
async function openTool(url: string) {
  const active = epoch.value
  if (await router.push(url) || active !== epoch.value || !auth.value) return
  recent.value = [url, ...recent.value.filter(item => item !== url)].slice(0, 3)
}
function clearSearch() {
  query.value = ''
  search.value?.focus()
}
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
    :refresh="refreshTools"
  >
    <div class="card account-card">
      <div class="between">
        <img v-if="avatar" :key="avatar" class="account-avatar" :src="avatar" alt="" @error="avatar = undefined" />
        <span v-else class="iconbox"><I name="circle-user-round" :n="24" /></span>
        <div class="grow">
          <div class="account-name">
            <h2>{{ auth?.me.nickname || auth?.me.username }}</h2>
            <span class="badge">{{ auth?.enterprise ? '团队版' : '个人版' }}</span>
          </div>
          <small class="block">{{ auth?.client.base }}</small>
        </div>
      </div>
      <label v-if="auth?.enterprise && teams.length" class="team-switch">
        <I name="users" :n="17" />审批与交接团队
        <select :value="team?.id ?? ''" @change="change">
          <option v-if="!team" disabled value="">请选择团队</option>
          <option v-for="t in teams" :key="t.id" :value="t.id">{{ t.name }}</option>
        </select>
        <I name="chevron-down" :n="15" />
      </label>
      <small v-if="auth?.enterprise" class="block">主机与告警按账号可见范围展示。</small>
    </div>
    <div class="tool-search">
      <div class="search">
        <I name="search" :n="18" />
        <input ref="search" v-model="query" type="search" inputmode="search"
          placeholder="查找工具，例如 CPU、日志、巡检" aria-label="查找工具" />
        <button v-if="query" class="back" @click="clearSearch" aria-label="清空工具搜索">
          <I name="circle-x" :n="17" />
        </button>
      </div>
    </div>
    <section v-for="group in groups" :key="group.title" class="tool-section">
      <div class="head">
        <h2>{{ group.title }}</h2>
        <button v-if="group.title === '最近使用'" class="link" @click="recent = []" aria-label="清空最近使用">清空</button>
        <small v-else>{{ group.items.length }} 项</small>
      </div>
      <div class="tool-grid catalog" :class="{ 'recent-tools': group.title === '最近使用', 'system-tools': group.title === '主机与系统' }">
        <button v-for="t in group.items" :key="t.url" @click="openTool(t.url)">
          <I :name="t.icon" :n="22" :class="'glyph-' + catalog.indexOf(t) % 3" />
          <span>{{ t.label }}</span>
        </button>
      </div>
    </section>
    <p v-if="!groups.length" class="empty">
      没有匹配的工具<button class="link full" @click="clearSearch">清除搜索</button>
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
        icon="log-out"
        title="退出登录"
        :disabled="busy"
        sub="退出后可更换服务器或版本"
        @click="logout"
      />
    </div>
    <p class="empty sub">zOps 智维 · {{ installedVersion }}</p>
  </Frame>
</template>

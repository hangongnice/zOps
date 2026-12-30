<script setup lang="ts">
import { computed, onMounted, onUnmounted } from 'vue'
import Row from './Row.vue'
import { api, useAction } from '../lib/state'
import { ask } from '../lib/ui'
import { Duty } from '../lib/api'
import { android, dutyState, onDuty, online, readDuty } from '../lib/notifications'
const { run, busy, error } = useAction()
const restricted = computed(() => dutyState.value?.notificationsAllowed === false)
const detail = computed(() => {
  const state = dutyState.value
  const text = [online.value ? '实时通道在线' : '实时通道未连接']
  if (typeof state?.enabled !== 'boolean') return text[0] + ' · 值班状态未知'
  if (!state.enabled) text.push('后台核对已关闭')
  else {
    const date = (ms: number) => new Date(ms).toLocaleString('zh-CN', {
      month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false
    })
    if (state.lastSuccessAt) text.push('最近核对成功 ' + date(state.lastSuccessAt))
    if (state.failures) text.push('连续失败 ' + state.failures + ' 次，自动重试中')
    else if (state.recoveredAt) text.push('已恢复 ' + date(state.recoveredAt))
    else if (!state.lastSuccessAt) text.push('等待首次核对')
  }
  if (restricted.value) text.push('通知受限，请检查系统通知及新消息提醒权限')
  else if (state.notificationsAllowed) text.push('通知已允许')
  return text.join(' · ')
})
let timer: number
onMounted(() => {
  if (!android) return
  void run(readDuty)
  timer = window.setInterval(() => {
    if (!document.hidden && !busy.value) void readDuty().catch(() => {})
  }, 15000)
})
onUnmounted(() => clearInterval(timer))
function toggle() {
  void run(async () => {
    const c = api()
    await readDuty()
    if (!c.active) return
    if (onDuty.value) {
      await Duty.stop()
      await readDuty()
      return
    }
    if (
      !(await ask(
        '开启值班提醒？',
        '仅当前登录期间生效。将显示常驻状态，收到新消息时提醒，后台约每分钟核对一次。可能增加耗电和流量。退出账号、结束应用或停止值班后不再提醒。',
        '允许并开启'
      ))
    )
      return
    await Duty.permission()
    await c.enableDuty()
    await readDuty()
  })
}
</script>
<template>
  <Row
    v-if="android"
    icon="bell-ring"
    title="值班提醒"
    :sub="detail"
    :disabled="busy"
    @click="toggle"
  >
    <span class="badge" :class="restricted || dutyState?.failures ? 'amber' : onDuty ? 'green' : ''">
      {{ !dutyState ? '待核对' : onDuty ? '已开启' : '未开启' }}
    </span></Row
  >
  <p v-else class="sub">消息实时通道 · {{ online ? '在线' : '连接中' }}</p>
  <p class="chip warn" v-if="error">{{ error }}</p>
</template>

<script setup lang="ts">
import { onMounted } from 'vue'
import Row from './Row.vue'
import { api, useAction } from '../lib/state'
import { ask } from '../lib/ui'
import { Duty } from '../lib/api'
import { android, onDuty, online, readDuty } from '../lib/notifications'
const { run, busy, error } = useAction()
onMounted(() => void run(readDuty))
function toggle() {
  void run(async () => {
    const c = api()
    await readDuty()
    if (onDuty.value) {
      await Duty.stop()
      onDuty.value = false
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
    :sub="online ? '实时通道在线 · 仅当前登录期间' : '实时通道未连接 · 后台定期核对'"
    :disabled="busy"
    @click="toggle"
  >
    <span class="badge" :class="{ green: onDuty }">{{ onDuty ? '已开启' : '未开启' }}</span></Row
  >
  <p v-else class="sub">消息实时通道 · {{ online ? '在线' : '连接中' }}</p>
  <p class="chip warn" v-if="error">{{ error }}</p>
</template>

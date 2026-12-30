<script setup lang="ts">
import { ref, computed, watch, onScopeDispose } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Frame from '../components/Frame.vue'
import Trend from '../components/Trend.vue'
import I from '../components/I.vue'
import { api, activeAlert, auth, resumed, sync, tell, useAction } from '../lib/state'
import { ask } from '../lib/ui'
import { ApiError } from '../lib/api'
import { routeId } from '../lib/entityId'
import { thresholdGap, measure, metricName, same, when } from '../lib/rules'
import { priorityText } from '../lib/alertPriority'
import type { AlertItem, AlertDiagnosis } from '../lib/models'
const route = useRoute(),
  router = useRouter(),
  client = api(),
  initial = route.fullPath
const a = ref(same(activeAlert.value?.id, route.params.id) ? activeAlert.value : undefined)
const gapNote = computed(() => a.value && a.value.status !== 'resolved' ? thresholdGap(a.value) : '')
const { busy, error, run } = useAction()
const label = computed(() =>
  a.value?.status === 'ack' ? '已确认' : a.value?.status === 'resolved' ? '已恢复' : '待确认'
)
const check = ref(false)
let disposed = false, refreshPending = false
const current = () => !disposed && client.active && route.fullPath === initial
onScopeDispose(() => { disposed = true })
watch(resumed, () => {
  if (busy.value) refreshPending = true
  else void reload(false)
})
watch(busy, active => {
  if (!active && refreshPending && current()) {
    refreshPending = false
    void reload(false)
  }
})
function reload(syncAll = true) {
  return run(async () => {
    const v = a.value
    if (!v) return
    check.value = true
    const list = await client.get<AlertItem[]>('/alerts/host/' + v.hostId + '?limit=200').catch(e => {
      if (current() && e instanceof ApiError && [403, 404].includes(e.code)) a.value = activeAlert.value = undefined
      throw e
    })
    if (!current()) return
    const r = list.find(x => same(x.id, v.id) && same(x.hostId, v.hostId))
    if (!r) {
      a.value = activeAlert.value = undefined
      throw Error('该记录已不可见或超出最近 200 条，请返回列表刷新')
    }
    a.value = activeAlert.value = r
    check.value = false
    if (syncAll) void sync()
  })
}
function resolveAlert() {
  void run(async () => {
    const event = a.value
    if (!event?.canOperate || event.status !== 'ack' || check.value) return
    if (
      !(await ask(
        '手动标记恢复？',
        (event.hostName || '#' + event.hostId) +
          ' · ' +
          (event.ruleName || metricName(event.metric)) +
          '\n请先核实最新指标和故障处理结果。此操作只更新告警记录，不执行修复。',
        '已核实，标记恢复',
        true
      ))
    )
      return
    if (!current()) return
    const fresh = (await client.get<AlertItem[]>('/alerts/host/' + event.hostId + '?limit=200')).find((v) =>
      same(v.id, event.id) && same(v.hostId, event.hostId)
    )
    if (!current()) return
    if (
      !fresh ||
      !fresh.canOperate ||
      fresh.status !== 'ack' ||
      fresh.lastAt !== event.lastAt ||
      fresh.fireCount !== event.fireCount
    ) {
      a.value = activeAlert.value = fresh
      throw Error('事件状态或触发记录已变化，未提交。请重新核实后再操作。')
    }
    check.value = true
    const r = await client.post<AlertItem>('/alerts/' + event.id + '/resolve')
    if (!current()) return
    if (!same(r?.id, event.id) || !same(r?.hostId, event.hostId) || r?.status !== 'resolved') throw Error('恢复回执不完整，请刷新核实')
    a.value = activeAlert.value = r
    check.value = false
    tell('告警记录已标记恢复')
    void sync()
  })
}
function submit(action: 'ack' | 'diagnose') {
  void run(async () => {
    const v = a.value
    if (!v || check.value) return
    if (
      !(await ask(
        action === 'ack' ? '确认已知悉这条告警？' : '发起 AI 排查？',
        v.hostName +
          ' · ' +
          (v.ruleName || metricName(v.metric)) +
          '\n' +
          (action === 'ack'
            ? '确认会记录你的身份，不会将事件标为已恢复。'
            : '将向平台提交诊断任务，按服务器配置运行。'),
        action === 'ack' ? '确认知悉' : '开始排查'
      ))
    )
      return
    if (!current()) return
    check.value = true
    if (action === 'ack') {
      const result = await client.post<AlertItem>('/alerts/' + v.id + '/ack')
      if (!current()) return
      if (!same(result?.id, v.id) || !same(result?.hostId, v.hostId) || result.status !== 'ack')
        throw Error('确认回执不完整，请刷新核实')
      a.value = activeAlert.value = result
      tell('告警已确认')
      void sync()
    } else {
      const result = await client.post<AlertDiagnosis>('/alerts/' + v.id + '/diagnose')
      if (!current()) return
      if (!['RUNNING', 'COMPLETED', 'INCONCLUSIVE', 'FAILED'].includes(result?.status) ||
          (result.sessionId != null && !routeId(result.sessionId))) throw Error('排查回执不完整，请刷新核实')
      v.diagnosis = result
      if (result.sessionId) router.push('/ai/' + result.sessionId)
      else if (result.status === 'RUNNING') tell('已提交，请刷新查看进展')
      else if (result.status === 'FAILED') tell(result.summary || '排查失败，请稍后重试')
    }
    check.value = false
  })
}
function report() {
  if (a.value?.diagnosis?.sessionId) {
    const sid = routeId(a.value.diagnosis.sessionId)
    if (sid) router.push('/ai/' + sid)
    else tell('排查会话标识无效，请刷新核实')
  }
  else submit('diagnose')
}
</script>
<template>
  <Frame title="告警详情" :loading="busy" :error="error" :refresh="reload">
    <template v-if="a">
      <div class="card alert-chart" :class="{ critical: a.level === 'critical' && a.status !== 'resolved' }">
        <div class="between">
          <span class="flex"
            ><span class="badge" :class="a.level === 'critical' ? 'red' : 'amber'">{{ priorityText(a) }}</span
            ><span class="badge">{{ label }}</span></span
          ><small>#{{ a.id }}</small>
        </div>
        <div class="sp" />
        <h2>{{ a.ruleName || metricName(a.metric) + '异常' }}</h2>
        <button class="link" @click="router.push('/host/' + a.hostId + '?metric=' + a.metric)">
          <I name="server" :n="17" />{{ a.hostName || '#' + a.hostId }}<I name="chevron-right" :n="16" />
        </button>
        <div class="between">
          <span class="num big" :class="a.status === 'resolved' ? 'green' : a.level === 'critical' ? 'red' : 'amber'">{{
            measure(a, a.value)
          }}</span
          ><span class="sub"
            >阈值 {{ a.comparator ? { gt: '>', ge: '≥', lt: '<', le: '≤' }[a.comparator] : '' }}
            {{ measure(a, a.threshold) }}</span
          >
        </div>
        <small v-if="gapNote" class="gap-note">{{ gapNote }}</small>
        <Trend
          v-if="['cpu', 'mem', 'disk'].includes(a.metric)"
          :id="a.hostId"
          :metric="a.metric"
          :limit="a.threshold"
          :hours="1"
          :revision="a.lastAt"
        />
      </div>
      <div class="head"><h2>事件进展</h2></div>
      <div class="card group incident-log">
        <div
          class="detail"
          v-for="pair in [
            ['首次触发', when(a.firstAt)],
            ['最近触发', when(a.lastAt)],
            ['累计触发', a.fireCount + ' 次'],
            ['确认人', a.ackBy || '—'],
            ['恢复时间', when(a.resolvedAt)]
          ]"
        >
          <span>{{ pair[0] }}</span
          ><span>{{ pair[1] }}</span>
        </div>
      </div>
      <div class="actions" style="margin: 12px 0">
        <button
          class="btn soft"
          @click="
            router.push(
              '/ops/' +
                a.hostId +
                '/' +
                (a.metric === 'disk' ? 'disks' : 'processes') +
                (a.metric === 'mem' ? '?sort=mem' : '')
            )
          "
        >
          <I :name="a.metric === 'disk' ? 'hard-drive' : 'activity'" :n="17" />
          {{ a.metric === 'disk' ? '磁盘分区' : '关联进程' }}
        </button>
        <button class="btn" @click="router.push('/ops/' + a.hostId + '/logs')"><I name="file-text" :n="17" />系统日志</button>
      </div>
      <div v-if="a.diagnosis" class="card">
        <b class="form-title"><I name="sparkles" :n="17" />AI 排查 ·
          {{
            { RUNNING: '进行中', COMPLETED: '已完成', INCONCLUSIVE: '暂无定论', FAILED: '失败' }[
              a.diagnosis.status
            ]
          }}</b
        >
        <p>{{ a.diagnosis.summary }}</p>
      </div>
      <button
        class="link"
        v-if="a.canOperate && a.status === 'ack'"
        :disabled="busy || check"
        @click="resolveAlert"
      >
        手动标记恢复
      </button>
      <p v-if="check" class="chip warn">请刷新核对最新状态，勿重复提交。</p>
      <p v-else class="sub">
        {{
          a.status === 'resolved'
            ? '已恢复为事件记录状态，请以最新采样判断主机是否正常。'
            : '确认表示已知悉。恢复状态以服务端记录为准。'
        }}
      </p>
    </template>
    <p v-else class="empty">当前记录不可用，请返回告警列表。</p>
    <template #bottom
      ><template v-if="a">
        <button
          v-if="a.status === 'open' && a.canOperate"
          class="btn"
          :disabled="busy || check"
          @click="submit('ack')"
        >
          确认告警
        </button>
        <button v-else class="btn" @click="router.push('/host/' + a.hostId + '?metric=' + a.metric)">
          主机详情
        </button>
        <button
          v-if="
            a.diagnosis?.sessionId ||
            (a.canOperate && !auth?.me.admin && a.status !== 'resolved' && a.diagnosis?.status !== 'RUNNING')
          "
          class="btn primary wide"
          :disabled="busy || check"
          @click="report"
        >
          <I name="sparkles" :n="17" />{{ a.diagnosis?.sessionId ? '查看排查' : '发起排查' }}
        </button>
      </template></template
    >
  </Frame>
</template>

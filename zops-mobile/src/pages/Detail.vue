<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { hostTools, resources } from '../lib/catalog'
import Frame from '../components/Frame.vue'
import Trend from '../components/Trend.vue'
import Row from '../components/Row.vue'
import I from '../components/I.vue'
import { activeAlert, api, hosts, env, hostName, sync, tell, useAction, useLoad } from '../lib/state'
import type { AlertItem, MonitorSummary } from '../lib/models'
import { byRisk, metricName, percent, reachable, statusLabel, same, when } from '../lib/rules'
const route = useRoute(),
  router = useRouter(),
  id = String(route.params.id)
const metrics = ['cpu', 'mem', 'disk'] as const
const metric = ref(metrics.find((m) => route.query.metric === m) || 'cpu'),
  hours = ref(1)
const {
  data: h,
  error,
  loading,
  refresh
} = useLoad(async () => {
  const result = await api().get<MonitorSummary>('/monitor/summary')
  const item = result.hosts.find((x) => same(x.hostId, id))
  if (!item) throw Error('主机已移除或当前账号无权访问')
  return item
})
const alerts = useLoad(async () =>
  (await api().get<AlertItem[]>('/alerts/host/' + id + '?limit=200'))
    .filter((x) => x.status !== 'resolved')
    .sort(byRisk)
)
const { run, busy, error: probeError } = useAction()
const selected = computed(() => alerts.data.value?.find((a) => a.metric === metric.value))
function reload() {
  void refresh()
  void alerts.refresh()
}
const asset = computed(() => hosts.value.find(t => same(t.id,id)))
const pending = computed(() => asset.value?.hostKeyFp === null || asset.value?.hostKeyFp === '')
function probe() {
  if (pending.value) {
    if (asset.value?.canManage) void router.push('/host-edit/' + id + '?verify=1')
    else tell('请联系主机管理员确认 SSH 指纹')
    return
  }
  void run(async () => {
    const r = await api().post<{ online: boolean; error?: string }>('/hosts/' + id + '/probe', {}, 60000)
    tell(r.online ? '主机可达' : r.error || '探测失败')
    reload()
    void sync()
  })
}
function open(a: AlertItem) {
  activeAlert.value = a
  router.push('/alert/' + a.id)
}
</script>
<template>
  <Frame
    :title="h?.name || hostName(id)"
    :refresh="reload"
    :loading="loading || busy"
    :error="error || probeError || alerts.error.value"
  >
    <template #right
      ><button
        class="link"
        v-if="hosts.find((t) => same(t.id, id))?.canManage"
        @click="router.push('/host-edit/' + id)"
      >
        编辑
      </button></template
    >
    <template v-if="h">
      <div class="between">
        <span class="flex"
          ><span class="badge" v-if="env(h)">{{ env(h) }}</span
          ><span class="badge" :class="reachable(h) ? 'green' : 'amber'">{{ pending ? '待确认指纹' : statusLabel(h) }}</span></span
        ><small>采集于 {{ when(h.collectedAt) }}</small>
      </div>
      <div class="sub">{{ h.address }} · {{ h.osDesc || '系统未知' }}</div>
      <div class="sp" />
      <button class="chip bad full" v-for="a in alerts.data.value" :key="a.id" @click="open(a)">
        <I name="alert-circle" /><b class="grow"
          >{{ a.ruleName || metricName(a.metric) }} · {{ a.status === 'ack' ? '已确认' : '待确认' }}</b
        ><I name="chevron-right" />
      </button>
      <div class="card">
        <div class="grid">
          <button
            v-for="k in metrics"
            class="metric"
            :class="{ picked: k === metric }"
            :aria-pressed="k === metric"
            @click="metric = k"
          >
            <small class="block">{{ metricName(k) }}</small
            ><b>{{ reachable(h) ? percent(h[k]) : '—' }}</b>
          </button>
        </div>
        <div class="tabs">
          <button
            v-for="n in [1, 6, 24]"
            class="tab"
            :class="{ on: n === hours }"
            :aria-pressed="n === hours"
            @click="hours = n"
          >
            <span>{{ n }} 小时</span>
          </button>
        </div>
        <div class="between">
          <b>{{ metricName(metric) }}使用率</b
          ><small>{{ selected ? '虚线为阈值 ' + percent(selected.threshold) : '单位 %' }}</small>
        </div>
        <Trend :id="id" :metric="metric" :hours="hours" :limit="selected?.threshold" />
      </div>
      <div class="head">
        <h2>主机工具</h2>
        <button class="link" @click="probe" :disabled="busy">{{ pending ? '核对 SSH 指纹' : '探测可达性' }}</button>
      </div>
      <div class="card group">
        <Row
          icon="folder-open"
          title="文件管理"
          sub="浏览、上传与下载"
          @click="router.push('/files/' + id)"
        />
        <Row
          icon="boxes"
          title="容器与日志"
          sub="查看状态与控制容器"
          @click="router.push('/records?kind=containers&host=' + id)"
        />
        <Row
          icon="file-code"
          title="脚本库"
          sub="在当前主机运行只读脚本"
          @click="router.push('/scripts?host=' + id)"
        />
        <Row icon="scroll-text" title="操作审计" :sub="h.name" @click="router.push('/records?host=' + id)" />
      </div>
      <div class="head"><h2>系统与资源</h2></div>
      <div class="tool-grid compact">
        <button v-for="t in hostTools" :key="t.key" @click="router.push('/ops/' + id + '/' + t.key)">
          <I :name="t.icon" /><span>{{ t.label }}</span>
        </button>
        <button v-for="t in resources" :key="t.key" @click="router.push('/resources/' + id + '/' + t.key)">
          <I :name="t.icon" /><span>{{ t.label }}</span>
        </button>
      </div>
    </template>
    <template #bottom
      ><template v-if="h">
        <button v-if="h.status === 'online'" class="btn" @click="router.push('/terminal/' + id)">
          <I name="square-terminal" :n="17" />终端
        </button>
        <button v-else class="btn" :disabled="busy" @click="probe">重新探测</button>
        <button class="btn primary wide" @click="router.push('/ai?host=' + id)">
          <I name="sparkles" :n="17" />AI 排查
        </button>
      </template></template
    >
  </Frame>
</template>

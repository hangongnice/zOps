<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Frame from '../components/Frame.vue'
import I from '../components/I.vue'
import { hostTools } from '../lib/catalog'
import { validProcess, verifyProcess } from '../lib/ops'
import { humanDuration, humanMemory } from '../lib/opsModels'
import type {
  DiskList,
  HostLogParsed,
  ProcessList,
  ProcessItem,
  FirewallState,
  SshInfo
} from '../lib/opsModels'
import { api, hostName, hosts, useLoad } from '../lib/state'
import { withLock, useWrite } from '../lib/write'
import { same, percent } from '../lib/rules'
import { routeId } from '../lib/entityId'
import { ask } from '../lib/ui'

const route = useRoute(),
  router = useRouter(),
  id = routeId(route.params.id),
  kind = String(route.params.kind)
const label = hostTools.find((t) => t.key === kind)?.label || '主机工具'
const host = computed(() => hosts.value.find((v) => same(v.id, id)))
const title = computed(() => hostName(id) + (host.value?.env ? ' · ' + host.value.env : ''))
const order = ref(route.query.sort === 'mem' ? 'mem' : 'cpu')
const search = ref(''),
  logType = ref('syslog'),
  level = ref(''),
  service = ref(''),
  count = ref(200),
  info = ref('')
const levels = [
  ['', '全部级别'],
  ['emerg', '紧急'],
  ['alert', '警报'],
  ['crit', '严重'],
  ['err', '错误'],
  ['warning', '警告'],
  ['notice', '通知'],
  ['info', '信息'],
  ['debug', '调试']
]
const { run, busy, error: writeError, uncertain, commit } = useWrite()
const base = '/hosts/' + id
async function processes() {
  const result = await api().get<ProcessList>(base + '/processes?sort=' + order.value, 60000)
  if (!same(result.hostId, id)) throw Error('进程列表与所选主机不匹配')
  return result
}
const { data, error, loading, refresh } = useLoad(async () => {
  if (!id) throw Error('主机标识无效')
  const c = api()
  switch (kind) {
    case 'processes':
      return { proc: await processes() }
    case 'disks':
      return { disk: await c.get<DiskList>(base + '/disks', 60000) }
    case 'ssh':
      return { ssh: await c.get<SshInfo>(base + '/ssh', 60000) }
    case 'firewall':
      return { fw: await c.get<FirewallState>(base + '/firewall/rules', 60000) }
    case 'logs':
      return {
        logs: await c.get<HostLogParsed>(
          base + '/host-logs/parsed?type=' + logType.value + '&lines=' + count.value,
          60000
        )
      }
    default:
      throw Error('未找到此工具')
  }
})
const matches = (...values: unknown[]) =>
  values.join(' ').toLowerCase().includes(search.value.trim().toLowerCase())
const rows = computed(() => data.value?.proc?.items.filter((p) => matches(p.pid, p.user, p.command)) || [])
const logs = computed(
  () =>
    data.value?.logs?.items
      .filter(
        (l) =>
          (!level.value || level.value === l.priority) &&
          (!service.value || service.value === l.service) &&
          matches(l.service, l.message, l.raw)
      )
      .reverse() || []
)
const rules = computed(
  () => data.value?.fw?.rules.filter((r) => matches(r.port, r.protocol, r.source, r.comment, r.action)) || []
)
const hints: Record<string, string> = {
  processes: '搜索 PID、用户或命令',
  logs: '搜索当前日志内容',
  firewall: '搜索端口、来源或动作'
}
watch([order, logType, count], () => {
  service.value = ''
  info.value = ''
  void refresh()
})
function stop(p: ProcessItem) {
  void run(async () => {
    if (!id || !host.value?.canWriteManaged || !validProcess(p))
      throw Error('当前权限或进程身份不支持结束操作')
    if (
      !(await ask(
        '请求结束进程？',
        title.value +
          '\nPID ' +
          p.pid +
          ' · ' +
          p.user +
          '\n' +
          p.command +
          '\n仅发送正常终止信号，可能中断服务。',
        '确认结束',
        true
      ))
    )
      return
    await withLock('HOST', id, '结束进程', async () => {
      const latest = await processes()
      verifyProcess(
        p,
        latest.items.find((v) => v.pid === p.pid)
      )
      const params = new URLSearchParams({ force: 'false', bootId: p.bootId!, startTicks: p.startTicks! })
      await commit(() => api().post(base + '/processes/' + p.pid + '/kill?' + params, {}, 60000))
    })
    info.value = '已发送终止信号，请根据采样和审计核实进程状态。'
    await refresh()
  })
}
</script>
<template>
  <Frame :title="label" :loading="loading || busy" :error="error || writeError" :refresh="() => refresh()">
    <div class="ops-title">
      <I name="server" :n="17" /><strong class="grow">{{ title }}</strong
      ><small>#{{ id }}</small>
    </div>
    <div v-if="kind === 'processes'" class="tabs">
      <button
        v-for="s in ['cpu', 'mem']"
        :class="['tab', { on: order === s }]"
        :aria-pressed="order === s"
        :disabled="busy"
        @click="order = s"
      >
        <span>{{ s === 'cpu' ? 'CPU 占用' : '内存占用' }}</span>
      </button>
    </div>
    <template v-if="kind === 'logs'">
      <div class="tabs">
        <button
          class="tab"
          :class="{ on: logType === k }"
          v-for="[k, t] in [
            ['syslog', '系统'],
            ['auth', '认证'],
            ['ssh', 'SSH']
          ]"
          @click="logType = k"
        >
          <span>{{ t }}</span>
        </button>
      </div>
      <div class="grid two">
        <select v-model="level" aria-label="日志级别">
          <option v-for="[v, t] in levels" :value="v">{{ t }}</option>
        </select>
        <select v-model.number="count" aria-label="采样行数">
          <option v-for="n in [100, 200, 500]" :value="n">最近 {{ n }} 行</option>
        </select>
      </div>
      <select v-if="data?.logs" v-model="service" aria-label="按服务筛选" style="margin: 8px 0">
        <option value="">全部服务</option>
        <option v-for="s in data.logs.services">{{ s }}</option>
      </select>
    </template>
    <label class="search" v-if="hints[kind]"
      ><I name="search" :n="18" /><input
        v-model="search"
        type="search"
        :placeholder="hints[kind]"
        :aria-label="hints[kind]"
    /></label>
    <p v-if="info" class="chip">{{ info }}</p>
    <section v-if="data?.proc" class="ops-list">
      <p class="ops-note">
        {{ rows.length }} / {{ data.proc.total }} 个进程 · 负载 {{ data.proc.loadAverage || '—' }}
      </p>
      <details v-for="p in rows" class="card compact-card" :key="p.pid + '-' + p.startTicks">
        <summary>
          <span class="meta-pair grow"
            ><b class="cut">{{ p.command }}</b
            ><small>{{ p.user }} · PID {{ p.pid }}</small></span
          ><span class="meta-pair"
            ><b class="blue">{{ order === 'cpu' ? percent(p.cpuPct) : percent(p.memPct) }}</b
            ><small>{{ humanMemory(p.rssKb) }}</small></span
          >
        </summary>
        <div class="detail">
          <span>状态 · 父进程</span><span>{{ p.state }} · {{ p.ppid }}</span>
        </div>
        <div class="detail">
          <span>已运行</span><span>{{ humanDuration(p.elapsedSeconds) }}</span>
        </div>
        <div class="detail">
          <span>CPU · 内存</span><span>{{ percent(p.cpuPct) }} · {{ percent(p.memPct) }}</span>
        </div>
        <pre class="trace">{{ p.command }}</pre>
        <button
          class="link red"
          v-if="host?.canWriteManaged && validProcess(p)"
          :disabled="busy || uncertain"
          @click="stop(p)"
        >
          请求结束进程
        </button>
      </details>
      <p v-if="!rows.length" class="empty">没有匹配的进程</p>
    </section>
    <section v-if="data?.disk" class="ops-list">
      <p class="chip warn" v-for="w in data.disk.warnings">{{ w }}</p>
      <article v-for="p in data.disk.partitions" class="card">
        <div class="between">
          <b>{{ p.mountedOn }}</b
          ><b :class="(p.usePercent || 0) >= 90 ? 'red' : 'blue'">{{ percent(p.usePercent) }}</b>
        </div>
        <small>{{ p.filesystem }} · {{ p.fsType || '未知类型' }}</small>
        <div class="bars" v-if="p.usePercent != null">
          <i
            :class="p.usePercent >= 90 ? 'red' : 'blue'"
            :style="{ width: Math.max(0, Math.min(p.usePercent, 100)) + '%' }"
          />
        </div>
        <div class="detail">
          <span>已用 {{ p.used }} / {{ p.size }}</span
          ><span>可用 {{ p.avail }}</span>
        </div>
      </article>
      <p class="empty" v-if="!data.disk.partitions.length">暂无分区信息</p>
      <details class="card compact-card" v-for="d in data.disk.devices">
        <summary>
          <b>{{ d.name }}</b
          ><small>{{ d.type }} · {{ d.size }}</small>
        </summary>
        <p>{{ d.model || '未提供型号' }} {{ d.fsType }} {{ d.mountPoints?.join('、') }}</p>
        <div class="detail" v-for="v in d.children">
          <span>{{ v.name }} · {{ v.size }}</span
          ><span>{{ v.fsType }} {{ v.mountPoints?.join('、') }}</span>
        </div>
      </details>
    </section>
    <section v-if="data?.logs" class="ops-list">
      <p class="ops-note">匹配 {{ logs.length }} 条 · 最新在前</p>
      <details class="card compact-card" v-for="(l, i) in logs" :key="i + '-' + l.time">
        <summary>
          <div class="grow">
            <div class="between">
              <b>{{ l.service || '系统' }}</b
              ><span
                class="badge"
                :class="l.priorityTone === 'danger' ? 'red' : l.priorityTone === 'warning' ? 'amber' : ''"
                >{{ l.priorityLabel || l.priority || '其他' }}</span
              >
            </div>
            <small>{{ l.time }}</small>
            <p class="cut">{{ l.message }}</p>
          </div>
        </summary>
        <pre class="trace">{{ l.raw || l.message }}</pre>
      </details>
      <p class="empty" v-if="!logs.length">当前采样中没有符合条件的日志</p>
    </section>
    <section v-if="data?.ssh" class="ops-list">
      <div class="card">
        <h2>SSH 服务</h2>
        <p>运行状态 · {{ data.ssh.active }}</p>
        <p>开机设置 · {{ data.ssh.enabled }}</p>
      </div>
      <div class="card">
        <h3>当前登录用户</h3>
        <pre class="trace">{{ data.ssh.loginUsers.join('\n') || '无登录记录' }}</pre>
      </div>
      <div class="card">
        <h3>配置摘要</h3>
        <div v-for="kv in data.ssh.config" class="detail">
          <span>{{ kv.key }}</span
          ><span>{{ kv.value }}</span>
        </div>
      </div>
    </section>
    <section v-if="data?.fw" class="ops-list">
      <div class="head">
        <h2>{{ data.fw.engine || '防火墙' }}</h2>
        <small>默认策略 {{ data.fw.policy || '—' }}</small>
      </div>
      <p v-if="data.fw.note" class="chip warn">{{ data.fw.note }}</p>
      <div v-for="r in rules" class="card compact-card">
        <div class="between">
          <b>{{ r.protocol }} · {{ r.port || '所有端口' }}</b
          ><span class="badge">{{ r.action }}</span>
        </div>
        <p>来源 {{ r.source }}</p>
        <small>{{ r.comment || '无备注' }}</small>
      </div>
      <p v-if="!rules.length" class="empty">
        {{ data.fw.available ? '没有匹配的入站规则' : '未取得可用规则' }}
      </p>
      <details class="card" v-if="data.fw.forwards?.length">
        <summary>端口转发 · {{ data.fw.forwards.length }}</summary>
        <p v-for="f in data.fw.forwards">
          {{ f.protocol }} {{ f.srcPort }} → {{ f.destIp }}:{{ f.destPort }}
        </p>
      </details>
    </section>
    <template #bottom
      ><button class="btn" @click="router.push('/records?host=' + id)">操作审计</button
      ><button class="btn primary wide" @click="router.push('/ai?host=' + id)">
        <I name="sparkles" />AI 排查
      </button></template
    >
  </Frame>
</template>

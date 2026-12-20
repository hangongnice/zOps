<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Frame from '../components/Frame.vue'
import I from '../components/I.vue'
import { resources } from '../lib/catalog'
import { hostName, api, useLoad } from '../lib/state'
import { same, when } from '../lib/rules'
import { routeId } from '../lib/entityId'
import type {
  DetectedDatabase,
  WebsiteLogs,
  WebsiteState,
  VmOverview,
  VmDetail,
  Releases,
  HostDbOverview
} from '../lib/opsModels'
import { humanMemory, humanDuration } from '../lib/opsModels'
import { message } from '../lib/api'
const route = useRoute(),
  router = useRouter(),
  id = routeId(route.params.id),
  kind = route.params.kind
const label = resources.find((t) => t.key === kind)?.label || '主机资源'
const root = '/hosts/' + id,
  query = ref(''),
  tab = ref(0),
  selected = ref(''),
  logType = ref('error')
const cert = ref<{
  subject: string
  issuer: string
  notBefore: string
  notAfter: string
  domains: string[]
  fingerprint: string
  selfSigned: boolean
}>()
const load = ref<{
  sampledAt: string
  connections: number | null
  active: number | null
  opsPerSec: number | null
  uptimeSeconds: number | null
  memoryBytes: number | null
}>()
const db = ref<HostDbOverview>(),
  logs = ref<WebsiteLogs>(),
  vm = ref<VmDetail>()
const fetching = ref(false),
  issue = ref('')
let serial = 0
function clear() {
  ++serial
  selected.value = ''
  vm.value = logs.value = db.value = cert.value = load.value = undefined
  issue.value = ''
  fetching.value = false
}
const { data, error, loading, refresh } = useLoad(async () => {
  clear()
  if (!id) throw Error('主机标识无效')
  const c = api()
  if (kind === 'vms') {
    const vms = await c.get<VmOverview>(root + '/vms', 60000)
    if (!same(vms.hostId, id)) throw Error('虚拟机列表的所属主机不匹配')
    return { vms }
  }
  if (kind === 'websites') {
    const sites = await c.get<WebsiteState>(root + '/websites', 60000)
    if (!same(sites.hostId, id)) throw Error('站点所属主机不匹配')
    return { sites }
  }
  if (kind === 'databases')
    return {
      databases: await c.get<{ services: DetectedDatabase[]; warnings: string[] }>(
        root + '/database-services',
        45000
      )
    }
  if (kind === 'releases') return { releases: await c.get<Releases>('/releases?hostId=' + id) }
  throw Error('未知资源')
})
const match = (...v: unknown[]) => v.join(' ').toLowerCase().includes(query.value.trim().toLowerCase())
const sites = computed(
  () => data.value?.sites?.sites.filter((s) => match(s.name, s.domains, s.port, s.type)) || []
)
const machines = computed(() => data.value?.vms?.items.filter((v) => match(v.name, v.state, v.osType)) || [])
const services = computed(
  () => data.value?.databases?.services.filter((s) => match(s.name, s.engine, s.vendor, s.port)) || []
)
const rel = computed(() => data.value?.releases)
const targets = computed(() => rel.value?.targets.filter((t) => same(t.hostId, id)) || [])
const project = (pid: string) => rel.value?.projects.find((p) => p.id === pid)
const target = (tid: string) => targets.value.find((t) => t.id === tid)
const pack = (pid: string) => rel.value?.packages.find((p) => p.id === pid)
const runs = computed(
  () =>
    rel.value?.runs.filter(
      (r) =>
        target(r.targetId) && match(target(r.targetId)?.name, r.actor, r.status, pack(r.packageId)?.version)
    ) || []
)
const targetList = computed(() =>
  targets.value.filter((t) => match(t.name, project(t.projectId)?.name, t.port))
)
const packages = computed(
  () =>
    rel.value?.packages.filter(
      (p) =>
        targets.value.some((t) => t.projectId === p.projectId) && match(p.filename, p.version, p.uploader)
    ) || []
)
function runTime(value: number) {
  return Number.isFinite(value) && value > 0 && value <= 8640000000000000
    ? when(new Date(value).toISOString())
    : '—'
}
const states: Record<string, string> = {
  SUCCESS: '发布成功',
  FAILED: '发布失败',
  RUNNING: '执行中',
  ROLLED_BACK: '已回滚',
  ROLLBACK_ERR: '回滚失败',
  INTERRUPTED: '已中断',
  MISSED: '已错过',
  UNKNOWN: '待核对',
  SCHEDULED: '已计划',
  PENDING: '等待中',
  CANCELED: '已取消'
}
async function details(key: string, read: () => Promise<() => void>) {
  const prev = selected.value
  clear()
  if (prev === key) return
  const n = serial
  selected.value = key
  fetching.value = true
  try {
    const display = await read()
    if (serial === n) display()
  } catch (e) {
    if (serial === n) issue.value = message(e)
  } finally {
    if (serial === n) fetching.value = false
  }
}
function safeName(name: string) {
  if (!name || name === '.' || name === '..' || /[\/\\\0]/.test(name)) throw Error('对象名称无效')
  return encodeURIComponent(name)
}
function siteInfo(name: string, part: 'logs' | 'certificate') {
  void details(name + '/' + part, async () => {
    const url = root + '/websites/' + safeName(name) + '/' + part
    if (part === 'logs') {
      const result = await api().get<WebsiteLogs>(url + '?lines=100', 60000)
      return () => {
        logs.value = result
        logType.value = 'error'
      }
    }
    const r = await api().get<NonNullable<typeof cert.value>>(url, 60000)
    return () => {
      cert.value = r
    }
  })
}
function machineInfo(name: string, uuid: string) {
  void details(name, async () => {
    const r = await api().get<VmDetail>(root + '/vms/' + safeName(name), 60000)
    if (r.item.name !== name || r.item.uuid !== uuid) throw Error('虚拟机已变化，请刷新列表')
    return () => {
      vm.value = r
    }
  })
}
function dbKey(s: DetectedDatabase) {
  return JSON.stringify([s.engine, s.source, s.name, s.port, s.unit])
}
function dbInfo(s: DetectedDatabase, part: 'overview' | 'load') {
  void details(dbKey(s) + '/' + part, async () => {
    const url = root + '/database-ops/' + part
    const target = {
      engine: s.engine,
      source: s.source,
      name: s.name,
      port: s.port,
      unit: s.unit || undefined,
      instanceId: null
    }
    if (part === 'load') {
      const r = await api().post<NonNullable<typeof load.value>>(url, { target }, 30000)
      return () => {
        load.value = r
      }
    }
    const r = await api().post<HostDbOverview>(url, { target }, 90000)
    return () => {
      db.value = r
    }
  })
}
function toggleTab(i: number) {
  tab.value = i
  query.value = ''
}
</script>
<template>
  <Frame :title="label" :loading="loading" :error="error" :refresh="() => refresh()">
    <div class="ops-title">
      <I name="server" :n="17" /><strong class="grow">{{ hostName(id) }}</strong
      ><small>只读 · #{{ id }}</small>
    </div>
    <label class="search"
      ><I name="search" :n="18" /><input
        type="search"
        v-model="query"
        :aria-label="'搜索' + label"
        :placeholder="'搜索' + label"
        @input="clear"
    /></label>
    <p v-if="issue" class="chip bad" role="alert">{{ issue }}</p>
    <p v-if="fetching" class="ops-note" role="status">正在读取详情…</p>
    <section v-if="data?.sites" class="ops-list">
      <div class="head">
        <h2>Nginx {{ data.sites.nginxVersion }}</h2>
        <span :class="['badge', data.sites.nginxRunning ? 'green' : 'amber']">{{
          data.sites.nginxRunning ? '运行中' : data.sites.nginxInstalled ? '已停止' : '未安装'
        }}</span>
      </div>
      <p v-if="data.sites.note" class="sub">{{ data.sites.note }}</p>
      <article class="card" v-for="s in sites" :key="s.name">
        <div class="between">
          <b>{{ s.name }}</b
          ><span :class="['badge', s.enabled ? 'green' : 'amber']">{{
            s.enabled ? '已启用' : '已停用'
          }}</span>
        </div>
        <p>{{ s.domains.join('、') || '默认站点' }}</p>
        <small
          >{{ s.ssl ? 'HTTPS' : 'HTTP' }} · {{ s.port }} ·
          {{ s.type === 'static' ? '静态站点' : '反向代理' }}</small
        >
        <p class="sub">{{ s.type === 'static' ? s.rootPath : s.upstream }}</p>
        <div class="actions">
          <button class="link" @click="siteInfo(s.name, 'logs')">站点日志</button
          ><button class="link" v-if="s.ssl" @click="siteInfo(s.name, 'certificate')">证书详情</button>
        </div>
        <template v-if="selected === s.name + '/logs' && logs">
          <div class="tabs">
            <button
              v-for="[k, t] in [
                ['error', '错误日志'],
                ['access', '访问日志']
              ]"
              class="tab"
              :class="{ on: k === logType }"
              @click="logType = k"
            >
              <span>{{ t }}</span>
            </button>
          </div>
          <pre class="trace">{{
            (logType === 'error' ? logs.error : logs.access).join('\n') || '暂无日志'
          }}</pre>
        </template>
        <div v-if="selected === s.name + '/certificate' && cert" class="divide">
          <p>颁发给 {{ cert.subject }}</p>
          <p class="sub">签发方 {{ cert.issuer }}</p>
          <p class="bold">到期 {{ cert.notAfter }}</p>
          <small>{{ cert.fingerprint }}</small>
        </div>
      </article>
      <p v-if="!sites.length" class="empty">暂无匹配的站点</p>
    </section>
    <section v-if="data?.databases" class="ops-list">
      <div class="head">
        <h2>数据库服务</h2>
        <small>{{ services.length }} 项</small>
      </div>
      <p v-for="warning in data.databases.warnings" class="chip warn">{{ warning }}</p>
      <article class="card" v-for="s in services" :key="dbKey(s)">
        <div class="between">
          <b>{{ s.name }}</b
          ><span class="badge" :class="s.status === 'running' ? 'green' : 'amber'">{{
            s.status === 'running' ? '运行中' : s.status === 'stopped' ? '已停止' : s.status || '未知'
          }}</span>
        </div>
        <p>{{ s.vendor || s.engine }} · {{ s.version || '版本未知' }} · {{ s.port ?? '端口未知' }}</p>
        <small>{{ s.source }} · {{ s.statusDetail || s.containerName || s.unit || '已发现' }}</small>
        <div class="actions" v-if="s.status !== 'stopped'">
          <button class="link" @click="dbInfo(s, 'overview')">库概览</button
          ><button class="link" @click="dbInfo(s, 'load')">负载采样</button>
        </div>
        <div class="divide" v-if="selected === dbKey(s) + '/overview' && db">
          <p v-if="!db.connected" class="chip warn">
            {{ db.authHint || '实例未连接，请在平台核对认证配置' }}
          </p>
          <template v-else>
            <p class="sub">{{ db.version }} · {{ db.databases?.length || 0 }} 个库</p>
            <p v-if="db.redisSummary">
              {{ db.redisSummary.role }} · {{ db.redisSummary.usedMemoryHuman }} ·
              {{ db.redisSummary.connectedClients }} 个连接
            </p>
            <div v-for="d in db.databases" class="detail">
              <b>{{ d.name }}</b
              ><span>{{ d.tables }} 张表 · {{ d.size || '—' }}</span>
            </div>
          </template>
        </div>
        <div class="divide" v-if="selected === dbKey(s) + '/load' && load">
          <div class="detail">
            <span>连接数 / 活跃数</span><b>{{ load.connections ?? '—' }} / {{ load.active ?? '—' }}</b>
          </div>
          <div class="detail">
            <span>操作数 / 秒</span><b>{{ load.opsPerSec ?? '—' }}</b>
          </div>
          <p class="sub">{{ when(load.sampledAt) }} · 运行 {{ humanDuration(load.uptimeSeconds ?? 0) }}</p>
        </div>
      </article>
      <p v-if="!services.length" class="empty">暂未发现匹配的数据库</p>
    </section>
    <section v-if="data?.vms" class="ops-list">
      <div class="head">
        <h2>虚拟机 · {{ machines.length }}</h2>
        <small>{{ data.vms.env.service }} {{ data.vms.env.version }}</small>
      </div>
      <p v-if="!data.vms.env.available" class="chip warn">{{ data.vms.env.message || '本机未启用虚拟化' }}</p>
      <article v-for="v in machines" :key="v.uuid" class="card">
        <div class="between">
          <b>{{ v.name }}</b
          ><span class="badge" :class="{ green: v.state === 'running' }">{{ v.state }}</span>
        </div>
        <p>
          {{ v.vcpus }} vCPU · {{ humanMemory(v.memoryKb) }} · {{ v.autostart ? '开机启动' : '手动启动' }}
        </p>
        <button class="link" @click="machineInfo(v.name, v.uuid)">磁盘与网卡</button>
        <div v-if="selected === v.name && vm" class="divide">
          <small>{{ vm.arch }} · {{ vm.machine }}</small>
          <div v-for="d in vm.disks" class="detail">
            <b>{{ d.target }}</b
            ><span>{{ d.source || d.device }}</span>
          </div>
          <div v-for="n in vm.nics" class="detail">
            <b>{{ n.iface || n.model }}</b
            ><span>{{ n.source }} · {{ n.mac }}</span>
          </div>
        </div>
      </article>
      <p v-if="data.vms.env.available && !machines.length" class="empty">暂无匹配的虚拟机</p>
    </section>
    <section v-if="rel" class="ops-list">
      <div class="tabs">
        <button
          v-for="(t, i) in ['发布记录', '部署目标', '发布包']"
          :class="['tab', { on: i === tab }]"
          @click="toggleTab(i)"
        >
          <span>{{ t }}</span>
        </button>
      </div>
      <template v-if="tab === 0"
        ><details class="card compact-card" v-for="r in runs" :key="r.id">
          <summary>
            <span class="meta-pair grow"
              ><b>{{ target(r.targetId)?.name }} · {{ pack(r.packageId)?.version || r.packageId }}</b
              ><small>{{ r.actor }} · {{ runTime(r.startedMs || r.scheduledMs) }}</small></span
            ><span class="badge" :class="r.status === 'SUCCESS' ? 'green' : 'amber'">{{
              states[r.status] || r.status
            }}</span>
          </summary>
          <p>{{ r.stage }} · {{ r.recovery ? '回退' : '常规发布' }}</p>
          <pre class="trace">{{ r.detail || '未记录详情' }}</pre>
        </details></template
      >
      <template v-if="tab === 1"
        ><article class="card" v-for="t in targetList" :key="t.id">
          <b>{{ t.name }} · {{ t.port }}</b>
          <p>{{ project(t.projectId)?.name }} · {{ project(t.projectId)?.kind }}</p>
          <small>健康检查 {{ t.healthPath || '未设置' }}</small>
        </article></template
      >
      <template v-if="tab === 2"
        ><article class="card" v-for="p in packages" :key="p.id">
          <b>{{ p.filename }} · {{ p.version }}</b>
          <p>{{ p.uploader }} · {{ p.available ? '可用' : '已归档' }}</p>
          <small>{{ p.digest }}</small>
        </article></template
      >
      <p v-if="![runs, targetList, packages][tab].length" class="empty">暂无匹配记录</p>
    </section>
    <template #bottom
      ><button class="btn" @click="router.push('/records?host=' + id)">操作审计</button
      ><button class="btn primary wide" @click="router.push('/ai?host=' + id)">
        <I name="sparkles" />AI 排查
      </button></template
    >
  </Frame>
</template>

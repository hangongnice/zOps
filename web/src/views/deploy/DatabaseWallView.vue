<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { listHosts } from '@/api/host'
import { databaseLoads, detectDatabases, listDbInstances, type HostDbTarget } from '@/api/database'
import { toErrorText } from '@/api/http'
import { useWallPolling } from '@/composables/useWallPolling'
import WallFrame from '@/components/monitor/WallFrame.vue'
import DbLoadTile, { type DatabaseCard } from '@/components/monitor/DbLoadTile.vue'

interface Instance {
  id: string; name: string; hostId: number; hostName: string; port: number | null; target: HostDbTarget
}
const ports = { mysql: 3306, postgres: 5432, redis: 6379, mongodb: 27017 }
const instances = shallowRef<Instance[]>()
const groups = ref(new Map<string, DatabaseCard[]>())
const cards = computed(() => instances.value?.flatMap(i => groups.value.get(i.id) || []))
const problems = ref(new Map<string, string>())
const error = ref('')
const busy = ref(false)
const updated = ref(0)

// 不同宿主并行，同一宿主内按实例顺序采样。
async function workers<T>(items: T[], signal: AbortSignal, job: (item: T) => Promise<void>) {
  let next = 0
  async function run() {
    while (!signal.aborted && next < items.length) await job(items[next++]!)
  }
  await Promise.all(Array.from({ length: Math.min(items.length, 3) }, run))
}
async function inventory(signal: AbortSignal) {
  const [registered, hosts] = await Promise.allSettled([listDbInstances(), listHosts()])
  if (signal.aborted) return
  const list = registered.status === 'fulfilled' && registered.value.code === 0 ? registered.value.data : null
  const machines = hosts.status === 'fulfilled' && hosts.value.code === 0 ? hosts.value.data : null
  if (!list && !machines) throw new Error('读取主机和登记实例失败')
  if (!list) problems.value.set('registered', '登记实例读取失败')
  if (!machines) problems.value.set('hosts', '主机清单读取失败')
  const all = new Map<string, Instance>()
  for (const i of list || []) {
    const id = 'instance-' + i.id
    all.set(id, { id, name: i.name, hostId: i.hostId, hostName: i.hostName, port: i.port,
      target: { engine: i.engine, name: i.engine, source: 'process', port: i.port, instanceId: i.id } })
  }
  await workers(machines || [], signal, async host => {
    try {
      const r = await detectDatabases(host.id, signal)
      if (signal.aborted) return
      if (r.code !== 0) throw new Error(r.message)
      if (r.data.warnings?.length) problems.value.set('host-' + host.id, host.name + ' · ' + r.data.warnings.join('，'))
      for (const d of r.data.services) {
        const match = list?.find(i => i.hostId === host.id && i.engine === d.engine && i.port === d.port)
        const id = match ? 'instance-' + match.id : JSON.stringify([host.id, d.engine, d.source, d.name, d.port])
        const port = d.source === 'docker' ? d.internalPort || ports[d.engine] : d.port
        if (d.status === 'stopped' || !port) {
          all.delete(id)
          problems.value.set(id, host.name + ' · ' + d.name + (port ? ' 已停止' : ' 未识别到端口'))
          continue
        }
        all.set(id, { id, name: match?.name || d.name, hostId: host.id, hostName: host.name, port: d.port,
          target: { engine: d.engine, source: d.source, name: d.name, unit: d.unit, port, instanceId: match?.id } })
      }
    } catch (cause) {
      if (!signal.aborted) problems.value.set('host-' + host.id, host.name + ' · ' + toErrorText(cause, '发现失败'))
    }
  })
  if (!signal.aborted) instances.value = [...all.values()].sort((a,b) => a.hostId-b.hostId || a.id.localeCompare(b.id))
}
async function sample(instance: Instance, signal: AbortSignal) {
  try {
    const result = await databaseLoads(instance.hostId, instance.target, signal)
    if (signal.aborted) return
    if (result.code !== 0) throw Object.assign(new Error(result.message || '分库采样失败'), {code:result.code})
    const time = Date.parse(result.data.sampledAt)
    const previous = new Map(groups.value.get(instance.id)?.map(c => [c.name, c]))
    const rows = result.data.databases.map(row => {
      const old = previous.get(row.name)
      const elapsed = old ? (time - old.time) / 1000 : 0
      const rate = old && elapsed > 0 && elapsed < 90 && old.epoch === row.epoch && old.total != null
        && row.total != null && row.total >= old.total ? (row.total-old.total)/elapsed : undefined
      const value = instance.target.engine === 'redis' ? row.keys : rate
      const history = value == null ? [] : [...(old && elapsed > 0 && elapsed < 90 ? old.history.slice(-15) : []), {time, value}]
      return { ...row, id: JSON.stringify([instance.id,row.name]), source: instance.name, host: instance.hostName,
        port: instance.port, engine: instance.target.engine, time, rate, history }
    })
    groups.value.set(instance.id, rows)
    problems.value.delete(instance.id)
    updated.value = Date.now()
  } catch (cause) {
    if (!signal.aborted) {
      if (!(Number((cause as {code?:number})?.code) >= 500)) groups.value.delete(instance.id)
      problems.value.set(instance.id, (groups.value.has(instance.id) ? '上次采样 · ' : '') + instance.hostName + ' · ' + instance.name + ' · ' + toErrorText(cause, '分库采样失败'))
    }
  }
}

const { active, refresh } = useWallPolling(async signal => {
  busy.value = true
  try {
    if (!instances.value) await inventory(signal)
    if (signal.aborted) return
    error.value = ''
    const hosts = new Map<number, Instance[]>()
    for (const instance of instances.value || []) {
      if (!hosts.has(instance.hostId)) hosts.set(instance.hostId, [])
      hosts.get(instance.hostId)!.push(instance)
    }
    await workers([...hosts.values()], signal, async group => {
      for (const instance of group) { if (signal.aborted) break; await sample(instance, signal) }
    })
  } catch (cause) {
    if (!signal.aborted) error.value = toErrorText(cause, '读取业务库失败')
  } finally { if (!signal.aborted) busy.value = false }
}, 15_000)
function reset() {
  instances.value = undefined
  groups.value.clear()
  problems.value.clear()
  updated.value = 0
  busy.value = false
}
watch(active, enabled => { if (!enabled) reset() }, { flush: 'sync' })
function rediscover() { if (!busy.value) { reset(); void refresh() } }
</script>
<template>
  <WallFrame title="数据库负载大屏" icon="database" unit="个业务库" density-label="每屏业务库数"
    :items="cards" :item-key="(db: DatabaseCard) => db.id" :active="active" :error="error" :updated="updated"
    :empty-text="busy ? '正在读取业务库…' : '暂无可显示的业务库'" @retry="rediscover">
    <template #counts><button type="button" :disabled="busy" @click="rediscover">重新发现</button></template>
    <template #notice>
      <details v-if="problems.size" class="db-issues"><summary>部分实例无法完整采样（{{ problems.size }}）</summary>
        <p v-for="[id, issue] in problems" :key="id">{{ issue }}</p></details>
    </template>
    <template #emptyAction><router-link to="/databases">数据库管理 ↗</router-link></template>
    <template #tile="{ item, size }"><DbLoadTile :db="item" :size="size" /></template>
  </WallFrame>
</template>

<style scoped>
.db-issues { color: #ffb6a3; font-size: 13px; background: #322524; padding: 5px 16px; max-height: 20vh; overflow: auto; }
.db-issues summary { cursor: pointer; }
.db-issues p { margin: 5px 0; }
</style>

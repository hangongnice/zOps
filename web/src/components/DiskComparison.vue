<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { Host } from '@/api/host'
import { getDisks, type DiskItem } from '@/api/hostinfo'
import { toErrorText } from '@/api/http'
import { diskInventory, isReadOnlyImage, peakMount } from '@/utils/diskInventory'

const props = defineProps<{ hosts: Host[]; currentId: number | null }>()
const emit = defineEmits<{ inspect: [hostId: number, device: string | null, other: boolean] }>()
const picked = ref<number[]>(props.currentId ? [props.currentId] : [])
type Reading = { host: Host; state: '等待' | '读取中' | '已读取' | '部分数据' | '读取失败'; mount?: DiskItem | null; device?: string; note?: string }
const readings = ref<Reading[]>([])
const busy = ref(false)
let generation = 0
const allPicked = computed(() => props.hosts.length > 0 && props.hosts.every(h => picked.value.includes(h.id)))
watch(picked, () => { readings.value = [] }, { flush: 'sync' })
onBeforeUnmount(() => { generation++ })

async function read(row: Reading) {
  if (row.state === '读取中') return
  row.state = '读取中'
  try {
    const response = await getDisks(row.host.id)
    if (response.code !== 0) throw new Error(response.message || '读取主机磁盘失败')
    if (response.data?.hostId !== row.host.id) throw new Error('返回数据不属于所选主机')
    const data = response.data
    const disks = diskInventory(data).disks
    const optical = new Set(disks.filter(d => d.device.type === 'rom').flatMap(d => d.mounts))
    const mount = peakMount(data.partitions.filter(m => !isReadOnlyImage(m.fsType) && !optical.has(m)))
    row.mount = mount
    row.device = mount ? disks.find(group => group.mounts.includes(mount))?.device.name : undefined
    row.note = data.warnings?.join('；') || (mount ? '' : '暂无可对比的挂载容量')
    row.state = data.warnings?.length ? '部分数据' : '已读取'
  } catch (e) {
    row.state = '读取失败'
    row.note = toErrorText(e, '读取磁盘失败')
  }
}

async function compare() {
  if (busy.value || picked.value.length < 2) return
  const run = ++generation
  readings.value = props.hosts.filter(h => picked.value.includes(h.id)).map(host => ({host, state: '等待'}))
  busy.value = true
  const queue = [...readings.value]
  async function worker() {
    while (run === generation) {
      const row = queue.shift()
      if (!row) return
      await read(row)
    }
  }
  try { await Promise.all(Array.from({length: Math.min(3, queue.length)}, worker)) }
  finally { if (run === generation) busy.value = false }
}
</script>

<template>
  <section class="compare-panel">
    <header><h2>对比主机</h2><span>已选 {{ picked.length }} 台</span></header>
    <fieldset :disabled="busy" aria-label="选择对比主机">
      <label v-for="h in hosts" :key="h.id" :class="{ chosen: picked.includes(h.id) }">
        <input v-model="picked" type="checkbox" :value="h.id" />{{ h.name }}
      </label>
    </fieldset>
    <div class="compare-actions">
      <button type="button" class="sk-btn sk-btn-primary" :disabled="busy || picked.length < 2" @click="compare">{{ busy ? '正在读取…' : '读取对比' }}</button>
      <button v-if="hosts.length > 1" type="button" class="sk-btn sk-btn-ghost" :disabled="busy" @click="picked = allPicked ? [] : hosts.map(h => h.id)">{{ allPicked ? '清除选择' : '全选主机' }}</button>
      <span v-if="hosts.length < 2">至少需要两台可访问的主机</span>
    </div>
  </section>
  <section v-if="readings.length" class="compare-panel" aria-label="主机磁盘对比结果" :aria-busy="busy">
    <header><h2>容量对比</h2><span>各机占用最高的挂载点，排除光驱和只读镜像</span></header>
    <div v-for="row in readings" :key="row.host.id" class="reading">
      <div><strong>{{ row.host.name }}</strong><small>{{ row.state }}</small></div>
      <template v-if="row.mount">
        <div><code>{{ row.mount.mountedOn }}</code><small>{{ row.mount.filesystem }}</small></div>
        <div><b>{{ row.mount.usePercent }}%</b><small>可用 {{ row.mount.avail }}</small></div>
      </template>
      <p v-if="row.note" :class="{failed: row.state === '读取失败'}">{{ row.note }}</p>
      <button v-if="row.state === '已读取' || row.state === '部分数据'" class="sk-btn" @click="emit('inspect', row.host.id, row.device ?? null, !!row.mount && !row.device)">查看磁盘</button>
      <button v-if="row.state === '读取失败'" class="sk-btn" :disabled="busy" @click="read(row)">重试</button>
    </div>
  </section>
</template>

<style scoped>
.compare-panel { min-width:0; background:var(--bg-card); border:1px solid var(--card-border); border-radius:var(--r-sm); padding:18px 20px; }
header, .compare-actions, fieldset { display:flex; flex-wrap:wrap; align-items:center; gap:10px; }
header h2 { font-size:var(--fs-lg); margin:0; }
header span, small, .compare-actions span { color:var(--text-muted); font-size:var(--fs-sm); }
fieldset { margin:18px 0; padding:0; border:none; }
label { display:inline-flex; gap:8px; align-items:center; border:1px solid var(--border); border-radius:var(--r-sm); padding:8px 12px; overflow-wrap:anywhere; cursor:pointer; }
label.chosen { border-color:var(--accent); background:var(--accent-soft); }
input { accent-color:var(--accent); }
.reading { display:flex; flex-wrap:wrap; align-items:center; gap:12px 22px; border-top:1px solid var(--border); padding:14px 0; }
.reading:first-of-type { margin-top:12px; }
.reading > div { flex:1 1 130px; overflow-wrap:anywhere; min-width:0; }
.reading small { display:block; margin-top:4px; }
.reading p { flex:1 1 160px; margin:0; color:var(--text-muted); }
.reading .failed { color:var(--danger-text,var(--danger)); }
code,b { font-variant-numeric:tabular-nums; }
</style>

<script setup lang="ts">
import HostSetupLink from '@/components/HostSetupLink.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getDisks, type DiskList } from '@/api/hostinfo'
import { toErrorText } from '@/api/http'
import { requestedHost } from '@/composables/useHostRoute'
import { useHostSelector } from '@/composables/useHostSelector'
import { isCredentialError } from '@/utils/credentialError'
import { deviceType, diskInventory, isReadOnlyImage, peakMount } from '@/utils/diskInventory'
import { isDiskDeviceName, resourceChat } from '@/utils/resourceChat'
import HostCredentialAlert from '@/components/HostCredentialAlert.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import PanelState from '@/components/panel/PanelState.vue'
import DiskComparison from '@/components/DiskComparison.vue'

const router = useRouter()
const route = useRoute()
const tab = ref('host')
const data = ref<DiskList | null>(null)
const readAt = ref('')
const error = ref('')
const loading = ref(false)
let seq = 0
const { hosts, hostId, currentHost, hostsLoading, hostsError, reloadHosts, selectHost } =
  useHostSelector(() => syncHost())
const requested = computed(() => {
  const id = requestedHost(route.query)
  return id === undefined ? undefined : String(id)
})
const hostMissing = computed(() => requested.value != null &&
  !hosts.value.some(h => String(h.id) === requested.value))
const inventory = computed(() => data.value ? diskInventory(data.value) : { disks: [], others: [] })
const selected = computed(() => {
  if (route.query.view === 'mounts') return null
  const disks = inventory.value.disks
  if (route.query.device != null) return disks.find(g => g.device.name === route.query.device) ?? null
  return disks.find(g => g.system) ?? disks.find(g => g.mounts.length) ?? (inventory.value.others.length ? null : disks[0]) ?? null
})
const missingDevice = computed(() => route.query.device != null && !selected.value)
const mounts = computed(() => selected.value?.mounts ?? inventory.value.others)
const peak = computed(() => peakMount(mounts.value))
const leadMount = computed(() => peak.value ?? mounts.value[0])
const timeLabel = computed(() => readAt.value ? new Date(readAt.value).toLocaleTimeString('zh-CN', {hour12:false}) : '')

async function syncHost() {
  if (route.name !== 'disks' || hostsLoading.value || !hosts.value.length) return
  if (hostMissing.value) { seq++; data.value = null; error.value = ''; loading.value = false; return }
  if (requested.value && Number(requested.value) !== hostId.value) return selectHost(Number(requested.value))
  await readHost()
}
async function readHost() {
  const id = hostId.value
  if (!id || hostMissing.value) return
  const request = ++seq
  loading.value = true
  data.value = null
  error.value = ''
  try {
    const response = await getDisks(id)
    if (request !== seq || hostId.value !== id) return
    if (response.code !== 0) throw new Error(response.message || '读取主机磁盘失败')
    if (response.data?.hostId !== id) throw new Error('未取得所选主机的磁盘信息')
    data.value = response.data
    readAt.value = new Date().toISOString()
  } catch (e) {
    if (request === seq) error.value = toErrorText(e, '读取磁盘信息失败')
  } finally { if (request === seq) loading.value = false }
}
watch([() => route.name, requested], ([name, target], [previousPage]) => {
  if (name !== 'disks') return
  tab.value = 'host'
  if (previousPage !== name || hostMissing.value || !data.value || (target != null && String(data.value.hostId) !== target)) void syncHost()
})
onBeforeUnmount(() => { seq++ })

function showDevice(id: number, device: string | null = null, other = false) {
  const refreshComparison = tab.value === 'compare' && hostId.value === id && !hostMissing.value
  tab.value = 'host'
  const query = { hostId: String(id), ...(device ? {device} : {}), ...(other ? {view:'mounts'} : {}) }
  return router.replace({name:'disks', query}).then(() => {
    if (refreshComparison && route.name === 'disks' && requested.value === String(id) && hostId.value === id) return readHost()
  })
}

function analyze() {
  const group = selected.value
  if (!group || !data.value || !hostId.value || hostMissing.value || data.value.hostId !== hostId.value || !isDiskDeviceName(group.device.name)) return
  const fields = {
    主机: data.value.hostName, 设备: group.device.name, 类型: deviceType(group.device.type),
    设备容量: group.device.size, 读取时间: readAt.value,
    挂载总数: group.mounts.length,
    挂载: [...group.mounts].sort((a,b) => (b.usePercent ?? -1) - (a.usePercent ?? -1)).slice(0, 12)
      .map(p => ({位置: p.mountedOn.length > 256 ? p.mountedOn.slice(0, 255) + '…' : p.mountedOn,
        类型: p.fsType, 容量: p.size, 已用: p.used, 可用: p.avail, 使用率: p.usePercent})),
    子设备数: group.device.children == null ? null : group.nodes.length - 1,
    子设备: group.nodes.slice(1, 13).map(n => ({名称:n.device.name, 类型:n.device.type, 容量:n.device.size})),
    采集提示: data.value.warnings ?? [],
  }
  const prompt = '请解读这次磁盘采样，指出需要关注的挂载点及依据。仅凭单次采样无法判断增长趋势；缺少的数据请明确指出。\n' + JSON.stringify(fields, null, 2)
  return router.push(resourceChat({hostId: hostId.value}, prompt, false, {kind:'disk', hostId:hostId.value, device:group.device.name}))
}
function usageTone(percent: number | null, type?: string) {
  if (percent == null || isReadOnlyImage(type)) return ''
  return percent >= 90 ? 'high' : percent >= 75 ? 'elevated' : ''
}
</script>

<template>
  <div class="sk-page disk-page">
    <ResourceHeading title="磁盘管理">
      <template #meta>查看主机块设备容量、分区挂载使用率与多机磁盘对比</template>
      <template v-if="tab === 'host'" #actions>
        <HostSelect
          :model-value="hostMissing ? null : hostId"
          :hosts="hosts"
          :loading="hostsLoading"
          @change="showDevice"
        />
        <button type="button" class="sk-btn" :disabled="!hostId || loading || hostMissing" @click="readHost">刷新</button>
      </template>
      <template #tabs>
        <ModuleTabs v-model="tab" :tabs="[{key:'host',label:'主机磁盘'},{key:'compare',label:'多机对比'}]" aria-label="磁盘视图" />
      </template>
    </ResourceHeading>

    <KeepAlive>
      <DiskComparison v-if="tab === 'compare' && hosts.length && !hostsLoading && !hostsError" :hosts="hosts" :current-id="hostId" @inspect="showDevice" />
    </KeepAlive>
    <PanelState v-if="hostsLoading" kind="loading" title="正在读取主机列表…" />
    <PanelState v-else-if="hostsError" kind="error" title="读取主机列表失败" :message="hostsError" @retry="reloadHosts" />
    <PanelState v-else-if="tab === 'host' && hostMissing" kind="blocked" title="原主机已移除或无权访问">
      <span v-if="hosts.length">请在上方重新选择主机。</span><RouterLink v-else :to="{name:'hosts'}">前往主机管理</RouterLink>
    </PanelState>
    <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，可查看磁盘容量、分区和挂载点。" icon="server">
        <HostSetupLink />
      </PanelState>
    <template v-else-if="tab === 'host'">
      <PanelState v-if="loading" kind="loading" :title="'正在读取 ' + (currentHost?.name ?? '') + ' 的磁盘…'" />
      <template v-else-if="error">
        <HostCredentialAlert v-if="isCredentialError(error)" :message="error" :host-id="hostId" />
        <PanelState v-else kind="error" :target-host="hostId" title="读取磁盘信息失败" :message="error" @retry="readHost" />
      </template>
      <template v-else-if="data">
        <p v-for="warning in data.warnings" :key="warning" class="read-warning" role="status">{{ warning }}</p>
        <div v-if="inventory.disks.length || inventory.others.length || missingDevice" class="disk-layout">
          <nav class="device-rail panel" aria-label="设备目录">
            <div class="section-title"><h2>设备目录</h2><span>{{ inventory.disks.length }} 个设备</span></div>
            <button v-for="g in inventory.disks" :key="g.device.name" class="device-row" :aria-pressed="selected?.device.name === g.device.name"
              @click="showDevice(data.hostId, g.device.name)">
              <span class="drive-mark" :class="{optical:g.device.type === 'rom'}" aria-hidden="true"></span>
              <span class="device-copy"><strong>{{ g.device.name }}</strong><small>{{ g.system ? '系统磁盘' : deviceType(g.device.type) }} · {{ g.device.size || '容量未知' }}</small></span>
              <span v-if="g.peak" class="rail-pct" :class="usageTone(g.peak.usePercent, g.peak.fsType)">{{ g.peak.usePercent }}%</span>
            </button>
            <button v-if="inventory.others.length" class="device-row other" :aria-pressed="!selected && !missingDevice" @click="showDevice(data.hostId, null, true)">
              <span class="mount-mark" aria-hidden="true">/</span><span class="device-copy"><strong>其他挂载</strong><small>{{ inventory.others.length }} 个挂载点</small></span>
            </button>
          </nav>
          <div v-if="missingDevice" class="panel missing" role="alert">
            <h2>当前采样未找到原设备</h2><p>{{ route.query.device }} · {{ data.hostName }}</p><button class="sk-btn" @click="showDevice(data.hostId)">查看当前设备</button>
          </div>
          <section v-else class="panel detail" aria-label="磁盘详情">
            <header class="detail-head">
              <div><div class="detail-caption">{{ data.hostName }}<span> / </span>{{ selected ? deviceType(selected.device.type) : '挂载点' }}</div>
                <div class="device-title"><h2>{{ selected?.device.name ?? '其他挂载' }}</h2><span v-if="selected?.system">系统磁盘</span></div>
                <p v-if="selected"><span v-if="selected.device.model">{{ selected.device.model }} · </span>设备容量 {{ selected.device.size || '未知' }}</p>
              </div>
              <button v-if="selected" type="button" class="sk-btn sk-btn-ai" :disabled="!isDiskDeviceName(selected.device.name)" @click="analyze">AI 解读磁盘</button>
            </header>
            <section v-if="leadMount" class="capacity" aria-label="挂载点容量">
              <div class="capacity-head">
                <div><span>{{ peak && mounts.length > 1 ? '占用最高的挂载点' : '挂载点' }}</span><strong>{{ leadMount.mountedOn || '—' }}</strong></div>
                <div class="usage-number" :class="usageTone(leadMount.usePercent, leadMount.fsType)"><b>{{ leadMount.usePercent ?? '—' }}</b><span v-if="leadMount.usePercent != null">%</span><small>使用率</small></div>
              </div>
              <div v-if="leadMount.usePercent != null" class="sector-meter" aria-hidden="true"><i :class="usageTone(leadMount.usePercent, leadMount.fsType)" :style="{width:Math.min(100, Math.max(0, leadMount.usePercent))+'%'}"></i></div>
              <dl class="capacity-values"><div><dt>已用</dt><dd>{{ leadMount.used }}</dd></div><div><dt>可用</dt><dd>{{ leadMount.avail }}</dd></div><div><dt>文件系统容量</dt><dd>{{ leadMount.size }}</dd></div></dl>
            </section>
            <div v-if="mounts.length" class="mounts">
              <div class="section-title"><h3 id="disk-fs-heading">文件系统</h3><span>{{ mounts.length }} 个挂载点</span></div>
              <div class="table-region" role="region" aria-labelledby="disk-fs-heading" tabindex="0">
                <table><thead><tr><th scope="col">挂载目录 / 设备</th><th scope="col">类型</th><th scope="col">容量</th><th scope="col">已用</th><th scope="col">可用</th><th scope="col">使用率</th></tr></thead>
                  <tbody><tr v-for="(m, index) in mounts" :key="m.filesystem + ':' + m.mountedOn + ':' + index">
                    <th scope="row"><code>{{ m.mountedOn }}</code><small>{{ m.filesystem }}</small></th>
                    <td>{{ m.fsType || '—' }}</td><td>{{ m.size }}</td><td>{{ m.used }}</td><td>{{ m.avail }}</td>
                    <td :class="usageTone(m.usePercent,m.fsType)">{{ m.usePercent == null ? '—' : m.usePercent+'%' }}</td>
                  </tr></tbody></table>
              </div>
            </div>
            <p v-else class="mount-empty">{{ selected?.device.type === 'rom' ? '未读到光驱的挂载容量' : '未读到此设备的挂载容量' }}</p>
            <details v-if="selected && selected.nodes.length > 1" :key="data.hostId + ':' + selected.device.name" class="tree">
              <summary>设备结构 <small>{{ selected.nodes.length - 1 }} 个子设备</small></summary>
              <ul><li v-for="(n, i) in selected.nodes.slice(1)" :key="i" :style="{paddingInlineStart:Math.min(n.depth - 1, 6)*14+'px'}">
                <code>{{ n.device.name }}</code><span>{{ deviceType(n.device.type) }} · {{ n.device.size }}</span>
                <small>{{ n.device.mountPoints?.length ? n.device.mountPoints.join('、') : n.device.mountPoints ? '未挂载' : '挂载状态未知' }}</small>
              </li></ul>
            </details>
            <footer><time :datetime="readAt">读取于 {{ timeLabel }}</time></footer>
          </section>
        </div>
        <PanelState v-else kind="empty" title="当前采样暂无设备或挂载点"><button class="sk-btn" @click="readHost">重新读取</button></PanelState>
      </template>
    </template>
  </div>
</template>

<style scoped>
.disk-page { display:grid; align-content:start; grid-auto-rows:max-content; gap:10px; min-width:0; }
.disk-header, .panel { background:var(--bg-card); border:1px solid var(--card-border); border-radius:6px; box-shadow:var(--shadow-card); }
.disk-header { display:flex; justify-content:space-between; flex-wrap:wrap; align-items:center; padding:14px 20px; gap:12px; border-inline-start:3px solid var(--accent); }
.page-identity,.host-tools,.device-title,.section-title { display:flex; align-items:center; gap:10px; }
h1,h2,h3,p,dl,dd { margin:0; }
h1 { font-size:18px; font-weight:600; line-height:1.35; letter-spacing:-0.01em; }
h2,h3 { font-size:16px; font-weight:500; }
.host-tools { flex-wrap:wrap; }
select { max-width:100%; padding:6px 28px 6px 10px; border:1px solid var(--border-strong); border-radius:var(--r-sm); font:inherit; color:var(--text); background:var(--bg-card); }
.disk-layout { display:grid; grid-template-columns:minmax(175px, min(25%,280px)) minmax(0,1fr); gap:12px; align-items:start; min-width:0; }
.device-rail { padding:16px 10px 10px; }
.section-title { justify-content:space-between; gap:8px; flex-wrap:wrap; }
.device-rail .section-title { margin:0 7px 12px; }
.section-title span,.device-copy small,.rail-pct,.detail-caption,.detail-head p,.detail footer, td,.tree small,.tree span,.mount-empty,.missing p { color:var(--text-muted); }
.section-title span,.device-copy small,.rail-pct, .detail-caption,.detail-head p,.detail footer,.capacity dt,small { font-size:var(--fs-xs); }
.device-row { display:flex; width:100%; align-items:center; gap:10px; padding:11px 9px; background:transparent; color:var(--text); border:1px solid transparent; border-radius:var(--r-sm); text-align:left; font:inherit; cursor:pointer; }
.device-row + .device-row { margin-top:2px; }
.device-row:hover { background:var(--bg-subtle); }
.device-row[aria-pressed=true] { background:var(--accent-soft); border-color:var(--accent-border); }
.device-row[aria-pressed=true] strong,.device-row[aria-pressed=true] .drive-mark { color:var(--accent); }
.device-copy { display:grid; gap:3px; min-width:0; overflow-wrap:anywhere; }
.rail-pct { margin-left:auto; font-variant-numeric:tabular-nums; }
.drive-mark { position:relative; display:inline-block; flex:none; box-sizing:border-box; width:20px; height:17px; border:1.6px solid currentColor; border-radius:3px; color:var(--text-muted); }
.drive-mark::before { content:''; position:absolute; inset:auto 2px 5px; border-top:1.4px solid currentColor; }
.drive-mark::after { content:''; position:absolute; inset:auto 3px 2px auto; width:3px; height:2px; background:currentColor; }
.drive-mark.big { color:var(--accent); width:23px; height:19px; }
.drive-mark.optical { width:19px; height:19px; border-radius:50%; }
.drive-mark.optical::before { inset:5px; border:1px solid currentColor; border-radius:50%; }
.drive-mark.optical::after { display:none; }
.mount-mark { width:20px; text-align:center; font:600 18px var(--font-mono); }
.detail { min-width:0; overflow:hidden; }
.detail-head,.capacity,.mounts,.missing { padding:18px clamp(16px,2vw,28px); }
.detail-head { display:flex; align-items:flex-start; justify-content:space-between; flex-wrap:wrap; gap:14px; }
.detail-caption span { margin:0 5px; color:var(--border-strong); }
.device-title { margin:5px 0; }
.device-title h2 { font-family:var(--font-mono); font-size:clamp(22px,2.3vw,32px); overflow-wrap:anywhere; }
.device-title span { background:var(--accent-soft); color:var(--accent); font-size:var(--fs-xs); padding:2px 6px; border-radius:3px; }
.capacity { background:var(--bg-subtle); border-block:1px solid var(--card-border); }
.capacity-head { display:flex; justify-content:space-between; align-items:end; gap:12px; }
.capacity-head > div:first-child { min-width:0; }
.capacity-head > div:first-child span,.capacity dt,.usage-number small { color:var(--text-muted); }
.capacity-head strong { display:block; margin-top:3px; font:600 clamp(19px,2.1vw,26px) var(--font-mono); overflow-wrap:anywhere; }
.usage-number { display:flex; align-items:baseline; gap:3px; color:var(--accent); }
.usage-number b { font:600 clamp(30px,4vw,46px)/1 var(--font-mono); letter-spacing:-.06em; }
.usage-number small { margin-left:4px; }
.sector-meter { position:relative; margin:12px 0; height:14px; background:var(--border); overflow:hidden; border-radius:3px; }
.sector-meter i { display:block; height:100%; background:var(--accent); }
.sector-meter::after { content:''; position:absolute; inset:0; background:repeating-linear-gradient(90deg,transparent 0 8px,var(--bg-subtle) 8px 10px); }
.sector-meter i.high { background:var(--danger); }
.sector-meter i.elevated { background:var(--warn); }
.high { color:var(--danger-text,var(--danger)); }
.elevated { color:var(--warn-text,var(--warn)); }
.capacity-values { display:flex; flex-wrap:wrap; gap:10px 26px; margin-top:10px; }
.capacity-values div { display:flex; align-items:baseline; gap:6px; }
.capacity-values dd { font-weight:600; font-variant-numeric:tabular-nums; }
.table-region { overflow:auto; max-height:420px; margin-top:12px; container-type:inline-size; }
table { width:100%; border-spacing:0; font-size:var(--fs-sm); text-align:left; font-variant-numeric:tabular-nums; }
th,td { padding:10px 9px; border-bottom:1px solid var(--border); white-space:nowrap; }
thead th { position:sticky; top:0; z-index:2; font-weight:500; background:var(--bg-subtle); }
tbody th { position:sticky; left:0; background:var(--bg-card); font-weight:500; }
tbody small { display:block; color:var(--text-muted); margin-top:3px; }
@container (max-width:540px) { table { min-width:510px; } tbody th { max-width:180px; white-space:normal; overflow-wrap:anywhere; } }
.tree { margin:0 clamp(16px,2vw,28px) 12px; }
.tree summary { cursor:pointer; font-weight:600; padding:8px 0; }
.tree summary small { font-weight:400; margin-left:6px; }
.tree ul { padding:0 8px; margin:0; list-style:none; }
.tree li { display:flex; flex-wrap:wrap; gap:5px 16px; align-items:baseline; padding:5px 0; overflow-wrap:anywhere; }
.detail footer { text-align:right; padding:10px 18px; border-top:1px solid var(--border); }
.mount-empty { background:var(--bg-subtle); padding:14px 20px; }
.read-warning { border-inline-start:3px solid var(--warn); background:var(--warn-soft); padding:8px 12px; }
.missing p { padding:8px 0; overflow-wrap:anywhere; }
:where(button,select,summary,.table-region):focus-visible { outline:2px solid var(--accent); outline-offset:-2px; }
@media(max-width:760px) { .disk-layout { grid-template-columns:minmax(0,1fr); } .device-rail { display:flex; flex-wrap:wrap; align-items:stretch; gap:4px; padding:10px; } .device-rail .section-title { width:100%; margin:0 3px 4px; } .device-row { width:auto; padding:7px; max-width:100%; } .device-row + .device-row { margin:0; } .rail-pct { display:none; } .disk-header { padding:12px; } .host-tools { min-width:0; } .detail-head, .mounts, .capacity { padding:14px; } }
</style>

<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { ref, computed, watch, onUnmounted, useId, nextTick } from 'vue'
import { listHosts, type Host } from '@/api/host'
import { result } from '@/api/k8s'
import {
  checkPlan,
  detectHostInstallation,
  installCluster,
  checkJoin,
  joinNode,
  type InstallNode,
  type InstallPlan,
  type InstallJob,
  type InstallCheck,
  type NetworkMode,
} from '@/api/k8sInstall'
import { toErrorText } from '@/api/http'
import { newRequestId } from '@/utils/requestId'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import { useK8sRead } from './useK8sRead'
import { useInstallNetwork, modeNames, ipv4 } from './installNetwork'
import { hostChoice } from './kubeObjects'
const p = defineProps<{ job?: InstallJob; initialHost?: number; teamFilter?: EntityId | null; version: string; enabled: boolean; networkModes?: NetworkMode[] }>()
const emit = defineEmits<{ submitted: [InstallJob]; stage: [string] }>()
const fieldId = useId()
const { activeTeamId } = useActiveTeam()
const { personal } = useEdition()
const hosts = useK8sRead(
  () => result(listHosts()),
  () => [p.job?.id, p.teamFilter],
)
const name = ref(''),
  controller = ref(0),
  allow = ref(false),
  nodes = ref<InstallNode[]>([]),
  candidate = ref(0)
const detection = useK8sRead(
  async signal => candidate.value ? await detectHostInstallation(candidate.value, signal) : null,
  () => [candidate.value, p.teamFilter, p.job?.id],
)
const canAdd = computed(() => !detection.loading.value && !detection.error.value &&
  detection.data.value?.hostId === candidate.value && detection.data.value.state === 'NOT_INSTALLED')
const { supported, mode, selected, reads, pending, load, remove, cards, pick, manualAddress, addressIssue } =
  useInstallNetwork(nodes,p)
const attempted = ref(false)
const checked = ref<InstallCheck | null>(null),
  busy = ref(false),
  error = ref(''),
  requestId = ref(newRequestId())
let live = true
onUnmounted(() => {
  live = false
})
const available = computed(
  () =>
    hosts.data.value?.filter(
      (h) =>
        h.canManage &&
        (scopeTeam.value === undefined || scopeTeam.value === h.teamId) &&
        !nodes.value.some((n) => n.hostId === h.id) &&
        !p.job?.nodes.some((n) => n.hostId === h.id),
    ) || [],
)
// With all teams visible, the first host fixes the ownership of the new cluster.
const scopeTeam = computed(() => {
  if (p.job) return p.job.teamId
  if (p.teamFilter !== undefined) return p.teamFilter
  return hosts.data.value?.find((h) => h.id === nodes.value[0]?.hostId)?.teamId
})
function hostLabel(id: number) {
  const h = hosts.data.value?.find((x) => x.id === id)
  return h?.name || String(id)
}
function initial(h: Host): InstallNode {
  const canonical = h.name.trim().toLowerCase()
  const valid = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(canonical)
  return { hostId: h.id, nodeName: valid ? canonical : 'node-' + h.id, address: !supported.value && ipv4(h.host) ? h.host : '' }
}
function add() {
  const h = available.value.find((x) => x.id === candidate.value)
  if (!h || !canAdd.value || nodes.value.length >= 24) return
  nodes.value.push(initial(h))
  void load(h.id)
  if (!controller.value) controller.value = h.id
  candidate.value = 0
}
watch(() => hosts.data.value, (items) => {
  if (!p.initialHost || nodes.value.length || !items) return
  const h = available.value.find(x => x.id === p.initialHost)
  if (!h) return
  candidate.value = h.id
}, { immediate: true })
watch(() => detection.data.value, () => {
  if (p.initialHost === candidate.value && !nodes.value.length && canAdd.value) {
    add()
    allow.value = true
  }
})
function exclude(id: number) {
  remove(id)
  nodes.value = nodes.value.filter((x) => x.hostId !== id)
  if (id === controller.value) controller.value = nodes.value.length === 1 ? nodes.value[0]!.hostId : 0
}
function sshLabel(id: number) {
  const h = hosts.data.value?.find(x => x.id === id)
  return h ? h.host + (h.port ? ':' + h.port : '') : ''
}
function nodeProblems(n: InstallNode) {
  const issues: string[] = []
  const peers = [...nodes.value,...(p.job?.nodes ?? [])].filter(other => other.hostId !== n.hostId)
  const otherName = peers.find(peer => peer.nodeName === n.nodeName)
  if (!/^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(n.nodeName)) issues.push('节点名限小写字母、数字和中间的短横线')
  else if (otherName) issues.push('节点名与 ' + hostLabel(otherName.hostId) + ' 重复')
  const duplicate = peers.find(peer => peer.address === n.address)
  const issue = addressIssue(n)
  if (issue) issues.push(issue)
  if (n.address && duplicate) issues.push('节点地址与 ' + hostLabel(duplicate.hostId) + ' 重复')
  if (mode.value === 'PUBLIC_WG' && n.externalAddress && peers.some(peer => peer.externalAddress === n.externalAddress))
    issues.push('多台主机共用公网地址，请使用私网或已有 VPN')
  return issues
}
const problems = computed(() => {
  const list: Array<{id: string; text: string}> = []
  if (!p.job && !name.value.trim()) list.push({id:'name',text:'请填写集群名称'})
  if (!nodes.value.length) list.push({id:'host',text:'请先选择主机并加入清单'})
  if (!p.job && nodes.value.length && !controller.value) list.push({id:'host',text:'请指定一台控制节点'})
  for (const n of nodes.value) {
    for (const text of nodeProblems(n)) list.push({id:'row-'+n.hostId, text:hostLabel(n.hostId)+' · '+text})
  }
  if (supported.value && nodes.value.length) {
    if (!mode.value) list.push({id:'network',text:'无法唯一推荐网络，请手动选择模式并确认网卡'})
    else if (!p.networkModes?.includes(mode.value)) list.push({id:'network',text:'该网络模式暂未开放'})
  }
  if (!p.job && nodes.value.length === 1 && !allow.value)
    list.push({id:'allow',text:'单节点集群需允许运行业务，或再添加工作节点'})
  return list
})
const valid = computed(() => p.enabled && !pending.value && problems.value.length === 0)
const canSubmit = computed(() => valid.value && checked.value?.ready && checked.value.canSubmit !== false &&
  (!supported.value || !!checked.value.precheckHash))
const endpoint = computed(() => {
  if (p.job) return p.job.joinEndpoint
  const server = nodes.value.find(n => n.hostId === controller.value)
  const ip = mode.value === 'PUBLIC_WG' ? server?.externalAddress : server?.address
  return ip && ipv4(ip) ? 'https://' + ip + ':6443' : ''
})
function focus(id: string) {
  const el = document.getElementById(fieldId+'-'+id)
  el?.focus({preventScroll:true})
  el?.scrollIntoView?.({block:'center'})
}
function refreshNetwork(id: number) {
  checked.value = null
  attempted.value = false
  requestId.value = newRequestId()
  void load(id)
}
function cardIndex(n: InstallNode) {
  if (reads[n.hostId]?.manual) return -1
  const index = cards(n).findIndex(c => c.name === n.interfaceName && c.ipv4 === n.address)
  return index < 0 ? -2 : index
}
watch(
  [nodes, name, controller, allow, selected, mode],
  () => {
    checked.value = null
    requestId.value = newRequestId()
    error.value = ''
    if (!p.job) emit('stage', nodes.value.length ? 'network' : 'select')
  },
  { deep: true, flush: 'sync' },
)
function payload(): InstallPlan {
  return {
    name: name.value.trim(),
    controllerId: controller.value,
    allowServerWorkloads: allow.value,
    nodes: nodes.value.map((n) => ({ ...n })),
    requestId: requestId.value,
    ...(supported.value && mode.value ? { networkMode: mode.value } : {}),
    ...(checked.value?.precheckHash ? { precheckHash: checked.value.precheckHash } : {}),
  }
}
async function precheck() {
  if (busy.value || !p.enabled) return
  attempted.value = true
  if (!valid.value) {
    await nextTick()
    if (problems.value[0]) focus(problems.value[0].id)
    return
  }
  const revision = requestId.value
  busy.value = true
  error.value = ''
  checked.value = null
  try {
    if (p.job) {
      const row = await checkJoin(p.job.id, nodes.value[0]!)
      if (live && revision === requestId.value) checked.value = { ready: row.state === 'READY', nodes: [row], precheckHash: row.precheckHash }
    } else {
      const r = await checkPlan(payload())
      if (live && revision === requestId.value) {
        checked.value = r
        emit('stage', r.ready ? 'confirm' : 'precheck')
      }
    }
  } catch (e) {
    error.value = toErrorText(e)
  } finally {
    busy.value = false
  }
}
async function submit() {
  if (!canSubmit.value || busy.value) return
  busy.value = true
  error.value = ''
  try {
    const join = { ...nodes.value[0]!, ...(checked.value?.precheckHash ? { precheckHash: checked.value.precheckHash } : {}) }
    const job = p.job ? await joinNode(p.job.id, join) : await installCluster(payload())
    if (live) emit('submitted', job)
  } catch (e) {
    checked.value = null
    error.value = toErrorText(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <PanelCard :title="job ? '添加工作节点' : '在主机上安装 K3s'" :hint="job ? job.name : 'K3s ' + version">
    <div class="k-stack install-flow">
      <ol class="plan-steps" aria-label="部署步骤">
        <li v-for="(step,index) in ['选择主机','确认网络','检查条件','确认安装']" :key="step"
          :aria-current="index === (canSubmit ? 3 : checked || valid ? 2 : nodes.length ? 1 : 0) ? 'step' : undefined">
          <span>{{ index + 1 }}</span>{{ step }}
        </li>
      </ol>
      <p v-if="!job" class="k-meta">K3s 自带 containerd，无需预装 Docker、容器环境或 Kubernetes。选择已登记 SSH 凭据的 Linux 主机即可开始。</p>
      <p v-if="!enabled" class="k-info">当前实例的托管操作已关闭（aiops.managed.enabled=false）。可选择主机和节点角色；需管理员在服务端启用托管操作后，才能检查主机并安装 K3s。</p>
      <PanelState v-if="hosts.loading.value" kind="loading" title="正在读取主机清单…" />
      <PanelState
        v-else-if="hosts.error.value"
        kind="error"
        title="无法读取主机"
        :message="hosts.error.value"
        @retry="hosts.refresh"
      />
      <template v-else>
        <div class="k-form pick-host">
          <label v-if="!job" :for="fieldId + '-name'">
            集群名称
            <input :id="fieldId + '-name'" v-model="name" required maxlength="80" :disabled="busy" />
          </label>
          <label :for="fieldId + '-host'">
            {{ job ? '待加入的主机' : '可管理的主机' }}
            <select :id="fieldId + '-host'" v-model="candidate" :disabled="busy">
              <option :value="0">请选择主机</option>
              <option v-for="h in available" :key="h.id" :value="h.id">
                {{ hostChoice(h, personal ? undefined : activeTeamId) }}
              </option>
            </select>
          </label>
          <div>
            <button
              class="sk-btn"
              :disabled="busy || !canAdd || !candidate || (job ? nodes.length === 1 : nodes.length >= 24)"
              @click="add"
            >
              加入本次清单
            </button>
          </div>
        </div>
        <template v-if="candidate">
          <PanelState v-if="detection.loading.value" kind="loading" title="正在只读检测候选主机…" />
          <PanelState v-else-if="detection.error.value" kind="error" title="未能确认候选主机安装状态" :message="detection.error.value" @retry="detection.refresh" />
          <p v-else-if="detection.data.value" class="k-info">
            {{ detection.data.value.state === 'NOT_INSTALLED' ? '未检测到 Kubernetes 安装，可加入安装清单。' : '此主机暂不可加入安装清单。' }}
            {{ detection.data.value.message }}
            <button class="k-link" @click="detection.refresh">重新检测</button>
          </p>
        </template>
        <p v-if="!personal && !job && nodes.length" class="k-meta">
          {{ scopeTeam == null ? '已选择个人主机，只能继续添加个人主机。团队版接入管理需要指定团队，安装不会自动共享主机。' : '已选择团队主机，只能继续添加同一团队的主机。' }}
        </p>
        <p v-if="!nodes.length && available.length" class="k-meta">
          尚未验证 SSH？前往 <RouterLink :to="{ name: 'hosts' }">主机管理测试连接</RouterLink>，核对指纹与凭据后返回。
        </p>
        <p v-if="!nodes.length && !available.length" class="k-info">
          暂无可选主机。请在
          <RouterLink :to="{ name: 'hosts' }">主机管理</RouterLink>
          中登记主机并测试连接，再返回选择。
        </p>
        <section v-if="nodes.length && supported" :id="fieldId+'-network'" tabindex="-1" class="network-choice">
          <div class="k-row">
            <h3>网络模式</h3>
            <div v-if="!job" class="mode-picker" role="group" aria-label="网络模式">
              <button type="button" :aria-pressed="selected==='AUTO'" :disabled="busy" @click="selected='AUTO'">自动推荐</button>
              <button v-for="m in networkModes" :key="m" type="button" :aria-pressed="selected===m"
                :disabled="busy" @click="selected=m">{{ modeNames[m] }}</button>
            </div>
            <strong v-if="mode && (selected==='AUTO' || job)">{{ job ? '沿用' : '建议' }}{{ modeNames[mode] }}</strong>
          </div>
          <p v-if="pending" role="status">正在读取所选主机的网卡和路由…</p>
          <p v-else-if="!mode">未找到唯一的组网方案，请手动选择模式并核对网卡。共用公网出口时请选择互通的私网或 VPN。</p>
          <p v-else-if="mode==='PRIVATE'">使用可互通的私网网卡。预检会核对节点路由，VXLAN 仅限受信任的节点网络，请勿向公网开放 UDP 8472。</p>
          <p v-else-if="mode==='VPN'">使用已连接的 VPN 隧道，无需改动现有 VPN。请确认各节点的隧道地址唯一且能相互访问。</p>
          <p v-else>使用 WireGuard 加密跨节点流量，各节点需独立公网地址和 UDP 51820 互通。一对一映射须由管理员核实，SSH 出口地址不能代替入站映射。</p>
        </section>
        <div v-if="nodes.length" class="k-wrap node-list" role="region" aria-label="节点安装清单" tabindex="0">
          <table class="k-table">
            <thead><tr>
              <th>节点角色</th><th>主机 / SSH 入口</th><th>节点名</th>
              <th>节点通信地址</th><th v-if="mode==='PUBLIC_WG'">公网 IPv4</th><th>操作</th>
            </tr></thead>
            <tbody>
              <tr v-for="n in nodes" :id="fieldId+'-row-'+n.hostId" :key="n.hostId" tabindex="-1">
                <td data-label="节点角色">
                  <label v-if="!job">
                    <input v-model="controller" :name="fieldId+'-role'" type="radio" :value="n.hostId"
                      :aria-label="'将 '+hostLabel(n.hostId)+' 设为控制平面'" :disabled="busy" />
                    {{ controller===n.hostId ? '控制平面' : '工作节点' }}
                  </label>
                  <span v-else>工作节点</span>
                </td>
                <td data-label="主机"><div><b>{{ hostLabel(n.hostId) }}</b><small>{{ sshLabel(n.hostId) }}</small></div></td>
                <td data-label="节点名">
                  <input v-model.trim="n.nodeName" :aria-label="hostLabel(n.hostId) + ' 节点名'" maxlength="63" :disabled="busy" />
                </td>
                <td data-label="节点 IPv4">
                  <div>
                    <select v-if="supported && !reads[n.hostId]?.loading" :aria-label="hostLabel(n.hostId)+' 网卡'"
                      :value="cardIndex(n)"
                      :disabled="busy" @change="pick(n, Number(($event.target as HTMLSelectElement).value))">
                      <option :value="-2" disabled>请选择网卡</option>
                      <option v-for="(card,index) in cards(n)" :key="card.name+card.ipv4" :value="index">
                        {{ card.name }} · {{ card.ipv4 }}/{{ card.prefix }}
                      </option>
                      <option :value="-1">手动填写 IPv4</option>
                    </select>
                    <input v-if="!supported || reads[n.hostId]?.manual" :value="n.address" :disabled="busy"
                      :aria-label="hostLabel(n.hostId)+' 本机 IPv4'" placeholder="本机网卡 IPv4" inputmode="decimal"
                      @input="supported ? manualAddress(n, ($event.target as HTMLInputElement).value) : n.address = ($event.target as HTMLInputElement).value.trim()" />
                    <small v-if="reads[n.hostId]?.loading">正在读取网卡…</small>
                    <small v-for="warning in reads[n.hostId]?.data?.warnings" :key="warning">{{ warning }}</small>
                    <small v-for="issue in nodeProblems(n)" v-show="!reads[n.hostId]?.loading" :key="issue" class="issue">{{ issue }}</small>
                  </div>
                </td>
                <td v-if="mode==='PUBLIC_WG'" data-label="公网 IPv4">
                  <div>
                    <input v-model.trim="n.externalAddress" :disabled="busy" :aria-label="hostLabel(n.hostId)+' 公网 IPv4'" placeholder="待核实" />
                    <small>{{ reads[n.hostId]?.data?.externalSource==='ADMIN_MAPPING' ? '管理员确认映射' : '须与公网网卡一致' }}</small>
                  </div>
                </td>
                <td data-label="操作">
                  <div class="k-actions">
                    <button v-if="supported" class="k-link" :disabled="busy || reads[n.hostId]?.loading" @click="refreshNetwork(n.hostId)">重读网卡</button>
                    <button class="k-link" :disabled="busy" @click="exclude(n.hostId)">移出清单</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-if="nodes.length && endpoint" class="endpoint">加入入口 <code>{{ endpoint }}</code> · 控制节点启动后验证 TLS 与 CA</p>
        <label v-if="!job">
          <input :id="fieldId+'-allow'" v-model="allow" type="checkbox" :disabled="busy" />
          允许控制平面节点运行业务（单节点集群须开启）
        </label>
        <div v-if="enabled && problems.length" class="issues" role="status">
          <b v-if="attempted">请先处理以下问题</b>
          <button v-for="problem in problems" :key="problem.id+problem.text" class="k-link" @click="focus(problem.id)">
            {{ problem.text }}
          </button>
        </div>
        <p v-if="error" role="alert" class="k-warn">{{ error }}</p>
        <template v-if="checked">
          <h3>预检结果</h3>
          <div v-for="n in checked.nodes" :key="n.hostId" class="k-line">
            <strong>{{ n.nodeName }}</strong> · {{ n.role === 'SERVER' ? '控制平面' : '工作节点' }} ·
            {{ n.state === 'READY' ? '通过' : '需处理' }} · {{ n.message }}
          </div>
          <p v-for="item in checked.checks?.filter(c => c.state==='PENDING')" :key="item.code" class="k-meta">待验证 · {{ item.message }}</p>
          <div v-if="canSubmit" class="k-info">
            <b>{{ job ? '确认加入 ' + job.name : '确认安装 K3s ' + version }} · {{ nodes.length }} 台主机</b>
            <p v-if="mode">{{ modeNames[mode] }} · {{ checked.joinEndpoint || endpoint }}</p>
            <p v-if="checked.tlsSans?.length">证书地址 {{ checked.tlsSans.join('、') }}</p>
            确认后会在以上主机写入配置并启动系统服务。安装完成后还需单独接入集群管理。
          </div>
          <p v-else class="k-warn">预检未通过，请根据提示修改后重新检查。</p>
        </template>
        <div class="k-actions plan-actions">
          <button class="sk-btn" :class="{'sk-btn-primary': !canSubmit}"
            :disabled="busy || !enabled || !nodes.length || (!supported && !valid)" @click="precheck">
            {{ busy && !checked ? '正在检查…' : '检查主机条件' }}
          </button>
          <button class="sk-btn sk-btn-primary" :disabled="busy || !canSubmit" @click="submit">
            {{ job ? '确认加入工作节点' : '在所选主机安装 K3s' }}
          </button>
          <span v-if="enabled && !canSubmit" class="k-meta">预检通过后才能提交安装</span>
        </div>
      </template>
    </div>
  </PanelCard>
</template>

<style scoped>
.install-flow { container: plan / inline-size; }
.install-flow :is(h3,p) { margin: 0; }
.install-flow h3 { font-size: 15px; }
.plan-steps { display: flex; gap: 8px; padding: 0 0 15px; margin: 0; border-bottom: 1px solid var(--border); }
.plan-steps li { display: flex; gap: 8px; align-items: center; flex: 1; font-size: 14px; color: var(--text-muted); }
.plan-steps li:not(:last-child)::after { content: ""; flex: 1; border-top: 1px solid var(--border); margin-inline: 6px; }
.plan-steps li[aria-current] { color: var(--accent); font-weight: 600; }
.plan-steps span { display: grid; place-items: center; border-radius: 50%; width: 24px; height: 24px; background: var(--bg-subtle); }
.plan-steps [aria-current] span { background: var(--accent); color: var(--bg-card); }
.install-flow .k-form.pick-host { grid-template-columns: minmax(150px,1fr) minmax(210px,1.65fr) auto; align-items: end; max-width: 960px; }
.pick-host label { min-width: 0; }
.pick-host :is(select,input), .node-list :is(input:not([type=radio]),select) { width: 100%; box-sizing: border-box; }
.network-choice { padding-block: 15px 0; border-top: 1px solid var(--border-faint); }
.mode-picker { display: flex; flex-wrap: wrap; gap: 4px; }
.mode-picker button { border-radius: 8px; border: 1px solid var(--border); padding: 7px 12px; background: var(--bg-card); color: var(--text-muted); font: inherit; cursor: pointer; }
.mode-picker [aria-pressed=true] { background: var(--accent-soft); color: var(--accent); border-color: var(--accent-border); font-weight: 600; }
.network-choice p, .endpoint, .node-list small { font-size: 13px; color: var(--text-muted); margin-top: 7px; overflow-wrap: anywhere; }
.network-choice strong, .endpoint code { font-size: 13px; color: var(--accent); }
.node-list .k-table td { vertical-align: top; padding-block: 13px; }
.node-list .k-table tr:focus-visible, .network-choice:focus-visible { outline: 2px solid var(--accent); outline-offset: -2px; }
.node-list small { display: block; margin-top: 4px; }
.node-list .issue, .issues .k-link { color: var(--danger); }
.node-list td:nth-child(2) { width: 20%; }
.node-list .k-table td:last-child { position: static; }
.node-list td:first-child label, .node-list .k-link { white-space: nowrap; }
.node-list td:nth-child(3) { width: 15%; }
.node-list td:nth-child(4) { width: 25%; }
.issues { display: grid; justify-items: start; border-left: 3px solid var(--warn); padding-left: 12px; }
.issues .k-link { text-align: left; overflow-wrap: anywhere; font-size: 13px; }
.plan-actions { border-top: 1px solid var(--border); padding-top: 16px; }
@container plan (max-width: 900px) {
  .node-list .k-table, .node-list tbody { display: block; }
  .node-list thead { display: none; }
  .node-list tr { display: grid; gap: 9px; padding-block: 12px; border-block-start: 1px solid var(--border); grid-template-columns: minmax(0,1fr); }
  .node-list .k-table tr td { display: grid; width: auto; min-width: 0; border: 0; padding: 0; }
  .node-list td[data-label] { grid-template-columns: 80px minmax(0,1fr); align-items: center; }
  .node-list td[data-label]::before { content: attr(data-label); color: var(--text-muted); }
}
@container plan (max-width: 620px) {
  .install-flow .k-form.pick-host { grid-template-columns: minmax(0,1fr); }
  .plan-steps { gap: 2px; }
  .plan-steps li { flex-direction: column; font-size: 12px; gap: 4px; }
  .plan-steps li:not(:last-child)::after { display: none; }
  .mode-picker { display: grid; grid-template-columns: repeat(2,minmax(0,1fr)); width: 100%; }
  .mode-picker button, .plan-actions button { min-height: 40px; }
}
</style>

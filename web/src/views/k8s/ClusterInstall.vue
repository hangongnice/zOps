<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { computed, ref, watch, onUnmounted } from 'vue'
import { verifyTransport, type InstallCheck } from '@/api/k8sInstall'
import { useRoute, useRouter } from 'vue-router'
import { useEdition } from '@/composables/useEdition'
import { useResourceScope } from '@/composables/useResourceScope'
import { installOptions, listJobs, getJob, retryNode, cancelJob, type InstallJob } from '@/api/k8sInstall'
import { ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import InstallPlan from './InstallPlan.vue'
import { modeNames } from './installNetwork'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { dateLabel } from './kubeObjects'
import { useK8sRead } from './useK8sRead'
const emit = defineEmits<{ connect: [] }>()
const props = defineProps<{ teamFilter?: EntityId | null }>()
const { personal } = useEdition()
const { activeTeamId, setActiveTeam } = useActiveTeam()
const { scope } = useResourceScope()
const route = useRoute(),
  router = useRouter(),
  busy = ref(false),
  error = ref('')
const selected = computed(() => String(route.query.job || '')),
  creating = computed(() => route.query.new === '1' && !selected.value),
  joining = computed(() => route.query.join === '1')
const options = useK8sRead(
  () => installOptions(),
  () => 0,
)
function inScope(job: InstallJob) {
  return props.teamFilter === undefined || job.teamId === props.teamFilter
}
const jobs = useK8sRead(
  async () => (await listJobs()).filter(inScope),
  () => [creating.value, selected.value, props.teamFilter],
)
const job = ref<InstallJob | null>(null),
  loadError = ref(''),
  lastRead = ref(''),
  revision = ref(0)
watch(
  [selected, revision],
  async ([id], _, onCleanup) => {
    let dead = false,
      timer: ReturnType<typeof setTimeout> | undefined
    onCleanup(() => {
      dead = true
      clearTimeout(timer)
    })
    if (job.value?.id !== id) {
      job.value = null
      lastRead.value = ''
    }
    loadError.value = ''
    if (!id) return
    async function poll() {
      try {
        const result = await getJob(String(id))
        if (dead) return
        if (!inScope(result)) {
          job.value = null
          loadError.value = props.teamFilter === null ? '该任务不属于个人资源。' : '该任务不在当前团队范围内。请切换到所属团队查看。'
          return
        }
        job.value = result
        lastRead.value = new Date().toISOString()
        loadError.value = ''
        if (['QUEUED', 'RUNNING', 'VERIFYING'].includes(result.state)) timer = setTimeout(poll, 4000)
      } catch (e) {
        if (!dead) loadError.value = toErrorText(e)
      }
    }
    await poll()
  },
  { immediate: true },
)
let active = true
onUnmounted(() => {
  active = false
})
const status: Record<string, string> = {
  QUEUED: '等待开始',
  RUNNING: '正在执行',
  VERIFYING: '正在验证',
  READY: '已就绪',
  PARTIAL: '部分就绪',
  FAILED: '执行失败',
  UNKNOWN: '结果待核实',
  BLOCKED: '等待处理',
  CANCELLED: '已取消',
}
const serverReady = computed(() => job.value?.nodes.some((n) => n.role === 'SERVER' && n.state === 'READY'))
const findings = ref<InstallCheck['checks']>()
let verification = 0
watch([selected,revision], () => { verification++; findings.value = undefined }, { flush: 'sync' })
async function verifyNetwork() {
  const current = job.value
  if (!current || busy.value || current.state !== 'READY') return
  const seq = ++verification
  busy.value = true
  error.value = ''
  findings.value = undefined
  try {
    const result = await verifyTransport(current.id)
    if (active && seq === verification) findings.value = result
  } catch (e) {
    if (active && seq === verification) error.value = toErrorText(e)
  } finally {
    busy.value = false
  }
}
function installQuery(query: Record<string, string>) {
  return { tab: 'install', scope: scope.value === 'all' ? undefined : scope.value, ...query }
}
function go(query: Record<string, string> = {}) {
  error.value = ''
  void router.push({ name: 'k8s', query: installQuery(query) })
}
function stage(step: string) {
  if (creating.value && route.query.stage !== step)
    void router.replace({ name: 'k8s', query: { ...installQuery({ new: '1', stage: step }), host: route.query.host } })
}
function submitted(j: InstallJob) {
  if (!active || !inScope(j)) return
  job.value = j
  revision.value++
  if (!personal.value && j.teamId != null && j.teamId !== activeTeamId.value) setActiveTeam(j.teamId)
  go(!personal.value && j.teamId === null ? { job: j.id, scope: 'private' } : { job: j.id })
  jobs.refresh()
}
async function act(host?: number) {
  const target = job.value
  if (!target || busy.value) return
  const text = host
    ? '重新检查这台主机，并继续安装或验证。'
    : '取消尚在排队或等待处理的节点。正在执行的节点仍会完成当前步骤。'
  try {
    await ElMessageBox.confirm(text, host ? '继续此节点' : '停止后续安装', {
      confirmButtonText: host ? '继续节点' : '停止调度',
    })
  } catch {
    return
  }
  if (!active || selected.value !== target.id || busy.value) return
  busy.value = true
  error.value = ''
  try {
    const next = host ? await retryNode(target.id, host) : await cancelJob(target.id)
    if (active && selected.value === target.id) {
      job.value = next
      revision.value++
      jobs.refresh()
    }
  } catch (e) {
    if (active && selected.value === target.id) error.value = toErrorText(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <div class="k-stack">
    <PanelState
      v-if="options.error.value && !creating"
      kind="error"
      title="无法读取安装配置"
      :message="options.error.value"
      @retry="options.refresh"
    />
    <div v-if="creating || selected"><button class="k-link" @click="go()">‹ 安装任务</button></div>
    <p v-if="error" class="k-warn" role="alert">{{ error }}</p>
    <template v-if="creating">
      <PanelState
        v-if="options.error.value"
        kind="error"
        title="创建集群 · 无法读取安装配置"
        :message="options.error.value"
        @retry="options.refresh"
      />
      <InstallPlan
        v-else-if="options.data.value"
        :team-filter="props.teamFilter"
        :initial-host="Number(route.query.host) || undefined"
        :version="options.data.value.version"
        :network-modes="options.data.value.networkModes"
        :enabled="options.data.value.enabled"
        @submitted="submitted"
        @stage="stage"
      />
      <PanelState v-else kind="loading" title="创建集群 · 正在读取安装配置…" />
      <div><button class="k-link" @click="emit('connect')">接入已有集群</button></div>
    </template>
    <template v-else-if="selected">
      <PanelState v-if="loadError" kind="error" title="任务状态读取失败" :message="loadError" @retry="revision++" />
      <PanelState v-if="!job && !loadError" kind="loading" title="正在读取安装进度…" />
      <template v-if="job">
        <InstallPlan
          v-if="joining && options.data.value"
          :key="job.id"
          :team-filter="props.teamFilter"
          :job="job"
          :version="job.version"
          :network-modes="options.data.value.networkModes"
          :enabled="options.data.value.enabled && !!serverReady && job.state !== 'CANCELLED'"
          @submitted="submitted"
        />
        <PanelCard :title="job.name + ' · 安装进度'" :hint="status[job.state] || job.state" flush>
          <template #actions>
            <button class="sk-btn" @click="revision++">刷新进度</button>
            <button
              v-if="!joining && serverReady && job.state !== 'CANCELLED' && job.nodes.length < 24"
              class="sk-btn"
              :disabled="!options.data.value?.enabled || busy"
              @click="go({ job: job.id, join: '1' })"
            >
              添加工作节点
            </button>
            <button
              v-if="job.nodes.some((n) => ['QUEUED', 'BLOCKED'].includes(n.state))"
              class="sk-btn"
              :disabled="busy"
              @click="act()"
            >
              停止后续安装
            </button>
          </template>
          <template #prompt>
            <p v-if="job.networkMode" class="k-meta">
              {{ modeNames[job.networkMode] }} · 加入入口 {{ job.joinEndpoint }} · 证书地址 {{ job.tlsSans?.join('、') }}
            </p>
            <p class="k-info">
              {{ job.nodes.filter((n) => n.state === 'READY').length }} / {{ job.nodes.length }} 台节点已就绪 · K3s
              {{ job.version }} · 最近读取 {{ dateLabel(lastRead) }}
            </p>
          </template>
          <div class="k-wrap" role="region" aria-label="节点进度" tabindex="0">
            <table class="k-table">
              <thead>
                <tr>
                  <th>节点</th>
                  <th>角色</th>
                  <th>状态</th>
                  <th>结果</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="n in job.nodes" :key="n.hostId">
                  <td>
                    {{ n.nodeName }}
                    <div class="k-meta">{{ n.address }}</div>
                    <div v-if="n.interfaceName" class="k-meta">{{ n.interfaceName }}{{ n.externalAddress ? ' · 公网 ' + n.externalAddress : '' }}</div>
                  </td>
                  <td>{{ n.role === 'SERVER' ? '控制平面' : '工作节点' }}</td>
                  <td>{{ status[n.state] || n.state }}</td>
                  <td>{{ n.message || '—' }}
                    <div v-if="n.networkState === 'ENTRY_VERIFIED'" class="k-meta">加入入口和 CA 已核对</div>
                    <div v-else-if="n.networkState === 'NODE_READY'" class="k-meta">节点地址已核对</div>
                  </td>
                  <td>
                    <button
                      v-if="
                        job.state !== 'CANCELLED' &&
                        ['FAILED', 'UNKNOWN', 'BLOCKED'].includes(n.state) &&
                        (n.role === 'SERVER' || serverReady)
                      "
                      class="k-link"
                      :disabled="busy || !options.data.value?.enabled"
                      @click="act(n.hostId)"
                    >
                      继续此节点
                    </button>
                    <span v-else>—</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </PanelCard>
        <PanelCard v-if="job.state === 'READY'" title="接入资源管理">
          <template v-if="job.networkVersion === 2">
            <button class="sk-btn" :disabled="busy" @click="verifyNetwork">{{ busy ? '正在核验…' : '只读核验节点网络' }}</button>
            <p v-for="item in findings" :key="item.hostId ?? item.code" :class="item.state==='PASSED' ? 'k-meta' : 'k-warn'">
              {{ job.nodes.find(n=>n.hostId===item.hostId)?.nodeName }} · {{ item.message }}
            </p>
          </template>
          <p v-if="job.nodes.length > 1">节点已就绪，跨节点 Pod 通信、Service 和 DNS 仍待验证。</p>
          <p>安装不会自动导入管理凭据。请使用允许访问指定命名空间的令牌测试连接并接入管理。</p>
          <p v-if="!personal && job.teamId == null" class="k-info">此任务使用个人主机。团队版接入需要选择有管理权的团队，请先确认共享范围。</p>
          <button class="sk-btn sk-btn-primary" @click="emit('connect')">接入已有集群</button>
        </PanelCard>
      </template>
    </template>
    <PanelCard v-else title="安装任务" flush>
      <template #actions>
        <button class="sk-btn" @click="jobs.refresh">刷新</button>
        <button
          class="sk-btn sk-btn-primary"
          @click="go({ new: '1', stage: 'select' })"
        >
          创建集群
        </button>
      </template>
      <template v-if="options.data.value && !options.data.value.enabled" #prompt>
        <p class="k-info">当前服务尚未启用 K3s 安装。可先在集群列表接入已有集群。</p>
      </template>
      <PanelState
        v-if="jobs.error.value"
        kind="error"
        title="无法读取任务列表"
        :message="jobs.error.value"
        @retry="jobs.refresh"
      />
      <PanelState v-else-if="jobs.loading.value" kind="loading" title="正在读取安装任务…" />
      <div v-else class="k-wrap" role="region" aria-label="安装任务" tabindex="0">
        <table class="k-table">
          <thead>
            <tr>
              <th>集群名称</th>
              <th>版本</th>
              <th>节点就绪数</th>
              <th>状态</th>
              <th>创建时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="j in jobs.data.value" :key="j.id">
              <td>
                <button class="k-link" @click="go({ job: j.id })">{{ j.name }}</button>
              </td>
              <td>{{ j.version }}</td>
              <td>{{ j.nodes.filter((n) => n.state === 'READY').length }} / {{ j.nodes.length }}</td>
              <td>{{ status[j.state] || j.state }}</td>
              <td>{{ dateLabel(j.createdAt) }}</td>
            </tr>
          </tbody>
        </table>
        <p v-if="!jobs.data.value?.length" class="k-empty">
          {{
            options.data.value?.enabled ? '暂无安装任务。选择「创建集群」指定控制平面和工作节点。' : '暂无安装任务。'
          }}
        </p>
      </div>
    </PanelCard>
  </div>
</template>

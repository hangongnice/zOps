<script setup lang="ts">
import { nextTick, onBeforeUnmount, onDeactivated, ref, watch } from 'vue'
import type { Host } from '@/api/host'
import { jenkinsRequest, type JenkinsJob, type JenkinsReply } from '@/api/jenkins'
import { toUserMessage } from '@/api/http'
import { newRequestId } from '@/utils/requestId'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
const props = defineProps<{ host: Host }>()
const settingsOpen = ref(true), advancedOpen = ref(false)
const taskHeading = ref<HTMLElement | null>(null)
const username = ref(''),
  apiToken = ref(''),
  jobs = ref<JenkinsJob[]>([])
const connected = ref(false),
  busy = ref(false),
  error = ref(''),
  selected = ref(''),
  confirming = ref('')
const receipt = ref<JenkinsReply | null>(null),
  requestId = ref('')
const truncated = ref(false)
const port = ref(8080),
  contextPath = ref('/'),
  canBuild = ref(false),
  cannotBuildReason = ref('')
let generation = 0
function disconnect() {
  generation++
  apiToken.value = ''
  username.value = ''
  busy.value = connected.value = false
  settingsOpen.value = true
  confirming.value = requestId.value = ''
  jobs.value = []
  receipt.value = null
}
onBeforeUnmount(disconnect)
onDeactivated(disconnect)
watch([port, contextPath, username], (_, previous) => {
  if (connected.value && previous) apiToken.value = ''
}, {flush:'sync'})
watch(
  () => [props.host.id, props.host.hostKeyFp],
  () => {
    generation++
    username.value = ''
    apiToken.value = ''
    jobs.value = []
    connected.value = false
    busy.value = false
    error.value = ''
    selected.value = ''
    confirming.value = ''
    receipt.value = null
    requestId.value = ''
    port.value = 8080
    contextPath.value = '/'
    canBuild.value = false
    cannotBuildReason.value = ''
    settingsOpen.value = true
    advancedOpen.value = false
  },
)
watch(
  () => [port.value, contextPath.value, username.value, apiToken.value],
  () => {
    generation++
    busy.value = false
    connected.value = false
    jobs.value = []
    confirming.value = ''
    receipt.value = null
    selected.value = ''
    canBuild.value = false
    truncated.value = false
    error.value = ''
  },
)
async function call(operation: 'jobs' | 'trigger' | 'queue' | 'build', extra: Record<string, unknown> = {}) {
  const epoch = generation,
    hostId = props.host.id
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const r = await jenkinsRequest(hostId, operation, {
      fingerprint: props.host.hostKeyFp || '',
      username: username.value,
      apiToken: apiToken.value,
      port: port.value,
      contextPath: contextPath.value,
      ...extra,
    })
    if (epoch !== generation) return
    if (r.code !== 0) throw new Error(r.message)
    canBuild.value = r.data.canBuild === true
    cannotBuildReason.value = r.data.cannotBuildReason || '当前账号无法触发构建'
    if (operation === 'jobs') {
      jobs.value = r.data.jobs || []
      connected.value = true
      truncated.value = !!r.data.truncated
      settingsOpen.value = false
      await nextTick()
      taskHeading.value?.focus()
    } else receipt.value = r.data
  } catch (e) {
    if (epoch === generation) {
      error.value = toUserMessage(e)
      if (operation === 'jobs' && !connected.value) settingsOpen.value = true
      if (operation === 'trigger')
        receipt.value = { state: 'UNKNOWN', message: '触发结果待核对，请先检查 Jenkins；本页面不会自动重发。' }
    }
  } finally {
    if (epoch === generation) busy.value = false
  }
}
async function trigger() {
  if (!confirming.value || busy.value || !canBuild.value) return
  selected.value = confirming.value
  confirming.value = ''
  requestId.value = newRequestId()
  receipt.value = { state: 'UNKNOWN', message: '正在提交单次触发请求' }
  await call('trigger', { job: selected.value, requestId: requestId.value })
}
async function refreshBuild() {
  const r = receipt.value
  if (!r) return
  const n = r.buildNumber || r.number
  if (n) await call('build', { job: selected.value, buildNumber: n })
  else if (r.queueId) await call('queue', { job: selected.value, queueId: r.queueId })
}
function stateLabel(state?: string) {
  return (
    (
      {
        QUEUED: '等待执行',
        BUILDING: '正在构建',
        FINISHED: '已结束',
        CANCELLED: '已取消',
        UNKNOWN: '结果待核对',
      } as Record<string, string>
    )[state || ''] || '未触发'
  )
}
function revealInvalid(event: Event) {
  settingsOpen.value = true
  advancedOpen.value = true
  const field = event.target as HTMLInputElement
  void nextTick(() => field.focus())
}
</script>

<template>
  <section class="jenkins-panel">
    <PanelCard>
    <div class="connection-status">
      <div><h2>Jenkins 连接</h2><p class="hint">{{ host.name }} · {{ connected ? `端口 ${port} · ${contextPath}` : '通过主机 SSH 接入本地 Jenkins' }}</p></div>
      <span class="connection-badge" :class="{ 'is-connected': connected }" role="status">{{ busy && !connected ? '正在连接' : connected ? (canBuild ? '已连接' : '只读连接') : error ? '连接失败' : '未连接' }}</span>
    </div>
    <details class="connection-settings" :open="settingsOpen" @toggle="settingsOpen = ($event.target as HTMLDetailsElement).open">
    <summary>{{ connected ? '连接设置' : '配置连接' }}</summary>
    <form class="credentials" autocomplete="off" aria-label="Jenkins 连接凭据" @submit.prevent="call('jobs')" @invalid.capture="revealInvalid">
      <fieldset :disabled="busy" class="credential-fields">
      <legend>账号凭据</legend>
      <label for="jenkins-user"
        >Jenkins 用户名（必填）<input
          id="jenkins-user"
          v-model="username"
          name="jenkins-account"
          autocomplete="off"
          autocapitalize="none"
          :spellcheck="false"
          maxlength="128"
          required
      /></label>
      <label for="jenkins-token"
        >API Token（必填）<input
          id="jenkins-token"
          v-model="apiToken"
          name="jenkins-api-token"
          type="password"
          autocomplete="new-password"
          placeholder="粘贴 Jenkins API Token"
          aria-describedby="jenkins-credential-hint"
          minlength="16"
          maxlength="256"
          required
      /></label>
      </fieldset>
      <p id="jenkins-credential-hint" class="hint">使用 Jenkins 用户安全设置中的 API Token。凭据仅保留在当前页面，离开此分区或切换主机后清空。</p>
      <details class="advanced-settings" :open="advancedOpen" @toggle="advancedOpen = ($event.target as HTMLDetailsElement).open">
      <summary>高级连接设置 <span>端口 {{ port }} · {{ contextPath }}</span></summary>
      <fieldset :disabled="busy" class="credential-fields">
      <legend>服务地址</legend>
      <label for="jenkins-port"
        >本机端口<input
          id="jenkins-port"
          v-model.number="port"
          name="jenkins-port"
          type="number"
          min="1"
          max="65535"
          required
      /></label>
      <label for="jenkins-context"
        >上下文路径<input
          id="jenkins-context"
          v-model="contextPath"
          name="jenkins-context"
          placeholder="/ 或 /jenkins"
          maxlength="160"
          required
          :spellcheck="false"
      /></label>
      </fieldset>
      </details>
      <button class="sk-btn sk-btn-primary" type="submit" :disabled="busy">
        {{ busy ? '正在请求…' : connected ? '重新连接' : '连接并读取任务' }}
      </button>
    </form>
    </details>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="connected && !canBuild" class="hint" role="status">
      只读连接：{{ cannotBuildReason }}。仍可查看任务和构建进度。
    </p>
    </PanelCard>
    <PanelCard>
    <div class="task-toolbar">
      <div><h2 ref="taskHeading" tabindex="-1">构建任务</h2><p class="hint">{{ connected ? `当前账号可见 ${jobs.length} 项任务` : '连接后查看任务、最近构建与执行结果' }}</p></div>
      <button v-if="connected" class="sk-btn" type="button" :disabled="busy" @click="call('jobs')">{{ busy ? '正在请求…' : '刷新任务' }}</button>
    </div>
    <div v-if="!connected" class="tasks-empty">
      <PanelState v-if="busy" kind="loading" title="正在连接 Jenkins 并读取任务…" />
      <PanelState v-else-if="error" kind="blocked" title="暂时无法读取构建任务" message="请根据上方错误检查连接设置，再重新连接。" />
      <PanelState v-else kind="empty" title="尚未连接 Jenkins" message="填写上方账号凭据并连接后，这里会显示当前账号可见的构建任务。" />
    </div>
    <div v-if="receipt" class="receipt" role="status">
      <strong>{{ selected }} · {{ stateLabel(receipt.state) }}</strong>
      <span v-if="receipt.queueId">队列 #{{ receipt.queueId }}</span>
      <span v-if="receipt.buildNumber || receipt.number">真实构建 #{{ receipt.buildNumber || receipt.number }}</span>
      <span v-if="receipt.result">结果：{{ receipt.result }}</span>
      <p v-if="receipt.message">{{ receipt.message }}</p>
      <button
        v-if="receipt.queueId || receipt.buildNumber || receipt.number"
        class="sk-btn"
        type="button"
        :disabled="busy"
        @click="refreshBuild"
      >
        核对最新状态
      </button>
      <p v-if="receipt.state === 'UNKNOWN'">先在 Jenkins 核对是否已经触发，再决定是否发起新的构建。</p>
    </div>
    <div v-if="confirming" class="confirm" role="region" aria-label="确认构建任务">
      <p>确认在 {{ host.name }} 触发「{{ confirming }}」的一次无参数构建？该任务可能执行发布流程。</p>
      <button type="button" class="sk-btn sk-btn-primary" :disabled="busy" @click="trigger">确认触发一次</button>
      <button type="button" class="sk-btn" @click="confirming = ''">取消</button>
    </div>
    <div v-if="connected && jobs.length" class="table-wrap">
      <p v-if="truncated" class="hint">当前仅显示前 200 项或前 20 个文件夹的任务，请在 Jenkins 查看其余任务。</p>
      <table>
        <caption>
          当前 Jenkins 账号可见的任务
        </caption>
        <thead>
          <tr>
            <th>任务</th>
            <th>最近构建</th>
            <th>状态</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="job in jobs" :key="job.name">
            <td>{{ job.name }}</td>
            <td>{{ job.lastBuild ? `#${job.lastBuild.number}` : '尚无构建' }}</td>
            <td>
              {{ job.lastBuild?.building ? '构建中' : job.lastBuild?.result || '—'
              }}<span v-if="job.parameterized"> · 需要参数</span>
            </td>
            <td>
              <button
                type="button"
                class="sk-btn"
                :disabled="
                  busy ||
                  !canBuild ||
                  !job.buildable ||
                  !!confirming ||
                  receipt?.state === 'QUEUED' ||
                  receipt?.state === 'BUILDING'
                "
                @click="confirming = job.name"
              >
                触发构建
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <PanelState v-else-if="connected" kind="empty" title="当前账号没有可见任务" message="请确认 Jenkins 已创建任务，并且当前账号具有任务读取权限。" />
    </PanelCard>
  </section>
</template>

<style scoped>
.jenkins-panel {
  display: grid;
  gap: 18px;
}
.connection-status,
.task-toolbar {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  justify-content: space-between;
  margin-bottom: 16px;
}
h2 {
  margin: 0;
  font-size: 18px;
}
.hint {
  color: var(--text-muted);
  font-size: 13px;
}
.hint {
  margin: 0;
  line-height: 1.7;
}
.credentials {
  display: grid;
  gap: 16px;
  max-width: 760px;
  padding-block: 16px 4px;
}
.credentials > button { justify-self: start; }
.credential-fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; border: 0; padding: 0; margin: 0; min-width: 0; }
.credential-fields legend { padding: 0; margin-bottom: 10px; font-size: 13px; font-weight: 600; }
.connection-settings summary, .advanced-settings summary { cursor: pointer; font-size: 13px; padding-block: 8px; }
.advanced-settings { border-top: 1px solid var(--border); }
.advanced-settings summary span { color: var(--text-muted); margin-left: 8px; }
.advanced-settings .credential-fields { margin-block: 8px; }
.connection-badge { padding: 4px 10px; border-radius: var(--r-sm); background: var(--bg-subtle); color: var(--text-muted); font-size: 13px; }
.connection-badge.is-connected { background: var(--accent-soft); color: var(--accent); }
.tasks-empty { min-height: 220px; display: grid; align-content: center; }
.jenkins-panel :is(input, button, summary):focus-visible { outline: 2px solid var(--accent); outline-offset: 3px; }
.jenkins-panel .receipt, .jenkins-panel .confirm { margin-bottom: 16px; }
.credentials label {
  display: grid;
  gap: 7px;
  min-width: 0;
  font-size: 13px;
}
.credentials input {
  box-sizing: border-box;
  width: 100%;
  min-height: 40px;
  padding: 8px 12px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: var(--bg-input, var(--bg-card));
  color: var(--text);
  font: inherit;
}
.error {
  color: var(--danger);
  margin: 12px 0 0;
}
.receipt,
.confirm {
  padding: 16px;
  border: 1px solid var(--border);
  border-radius: 8px;
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  align-items: center;
}
.receipt p,
.confirm p {
  flex-basis: 100%;
  margin: 0;
  line-height: 1.6;
}
.table-wrap {
  overflow-x: auto;
}
table {
  width: 100%;
  border-collapse: collapse;
  text-align: left;
  font-size: 13px;
}
caption {
  text-align: left;
  padding-bottom: 12px;
  color: var(--text-muted);
}
th,
td {
  padding: 12px;
  border-bottom: 1px solid var(--border);
  overflow-wrap: anywhere;
}
th {
  color: var(--text-muted);
  font-weight: 500;
}
@media (max-width: 600px) {
  .credential-fields { grid-template-columns: minmax(0, 1fr); }
  .credentials label {
    min-width: 0;
  }
  .sk-btn {
    min-height: 48px;
  }
  .credentials input { font-size: 16px; }
}
</style>

<script setup lang="ts">
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import HostSetupLink from '@/components/HostSetupLink.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { toErrorText, type ApiResult } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  addFirewallRule,
  addPortForward,
  deleteFirewallRule,
  deletePortForward,
  getFirewallRules,
  setFirewallIcmp,
  type FirewallRule,
  type FirewallState,
  type PortForward,
} from '@/api/firewall'
import { useHostSelector } from '@/composables/useHostSelector'
import HostCredentialAlert from '@/components/HostCredentialAlert.vue'
import { isCredentialError } from '@/utils/credentialError'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'

type Tab = 'rules' | 'forward' | 'docker' | 'settings'

const data = ref<FirewallState | null>(null)
const loading = ref(false)
const error = ref('')
/** 错误是不是「主机密码用不了」：这类错误要给可操作的修复入口 */
const credentialBroken = computed(() => isCredentialError(error.value))
const tab = ref<Tab>('rules')
const ruleScope = ref<'all' | 'managed' | 'system'>('all')
const keyword = ref('')
const forwardKeyword = ref('')
const dockerKeyword = ref('')
const dockerView = ref('ports')
const busy = ref(false)
let loadVersion = 0

async function load() {
  if (!hostId.value) return
  const version = ++loadVersion
  const targetId = hostId.value
  loading.value = true
  error.value = ''
  try {
    const r = await getFirewallRules(targetId)
    if (version !== loadVersion || hostId.value !== targetId) return
    if (r.code !== 0) {
      error.value = r.message || '读取防火墙规则失败'
      return
    }
    if (r.data?.hostId !== targetId) throw new Error('防火墙状态与所选主机不一致')
    data.value = r.data
  } catch (e) {
    if (version === loadVersion) error.value = toErrorText(e, '读取防火墙规则失败')
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

const { hosts, hostId, currentHost, selectHost, hostsLoading, hostsError, reloadHosts } =
  useHostSelector(load, { page: 'firewall' })

const ENGINE_TEXT: Record<string, string> = {
  iptables: 'iptables',
  ufw: 'ufw',
  none: '未检测到',
}

const ACTION_TEXT: Record<string, string> = {
  ACCEPT: '允许',
  DROP: '拒绝',
  REJECT: '拒绝',
}

const rules = computed(() => {
  let list = data.value?.rules ?? []
  if (ruleScope.value === 'managed') list = list.filter((r) => r.managed)
  else if (ruleScope.value === 'system') list = list.filter((r) => !r.managed)
  const k = keyword.value.trim().toLowerCase()
  if (!k) return list
  return list.filter((r) =>
    [r.source, r.port, r.protocol, r.comment].some((v) => (v || '').toLowerCase().includes(k)),
  )
})

const managedCount = computed(() => (data.value?.rules ?? []).filter((r) => r.managed).length)
const forwards = computed(() => (data.value?.forwards ?? []).filter(row =>
  [row.protocol, String(row.srcPort), row.destIp, String(row.destPort)]
    .some(value => value.toLowerCase().includes(forwardKeyword.value.trim().toLowerCase()))))
const dockerPorts = computed(() => (data.value?.publishedPorts ?? []).map(line => {
  const match = line.match(/^(\S+)\s+(.+)$/)
  return { name: match?.[1] || '—', ports: match?.[2] || line }
}).filter(row => `${row.name} ${row.ports}`.toLowerCase().includes(dockerKeyword.value.trim().toLowerCase())))
const dockerRules = computed(() => (data.value?.dockerUserRules ?? []).map((rule, index) => ({ num: index + 1, rule }))
  .filter(row => row.rule.toLowerCase().includes(dockerKeyword.value.trim().toLowerCase())))

/**
 * 平台只能改 iptables（ufw 生效时规则会被覆盖，后端直接拒绝）。
 * 主机上只有 nft 或什么都没装时，按钮点下去只会弹一句「暂不支持」，
 * 不如直接置灰，把原因写在 title 里。
 */
const writeBlocked = computed(() => currentHost.value?.canWriteManaged === false)
const canWriteRules = computed(() => {
  const engine = data.value?.engine
  return engine === 'iptables' || engine === 'ufw'
})

const writeBlockedReason = computed(() =>
  data.value?.ufwActive
    ? '主机启用了 ufw，规则以 ufw 为准，请先在主机上关闭 ufw'
    : !canWriteRules.value
      ? '目标主机未检测到可用的 iptables，暂不支持通过平台修改规则'
      : '',
)

// ---------------- 新增规则 ----------------
const dialogOpen = ref(false)
const form = ref<{ action: 'ACCEPT' | 'DROP'; protocol: 'tcp' | 'udp'; port: number | null; source: string }>({
  action: 'ACCEPT',
  protocol: 'tcp',
  port: null,
  source: '',
})

function openCreate() {
  if (!data.value || data.value.hostId !== hostId.value || busy.value) return
  form.value = { action: 'ACCEPT', protocol: 'tcp', port: null, source: '' }
  dialogOpen.value = true
}

async function submitCreate() {
  if (!dialogOpen.value || !data.value) return
  const port = form.value.port
  if (!port || port < 1 || port > 65535) {
    ElMessage.warning('端口须为 1~65535 之间的整数')
    return
  }
  if (await change(data.value, id => addFirewallRule(id, {
      action: form.value.action,
      protocol: form.value.protocol,
      port,
      source: form.value.source.trim(),
    }), '添加规则失败')) {
    dialogOpen.value = false
    ElMessage.success('规则已添加')
  }
}

async function change(snapshot: FirewallState, request: (id: number) => Promise<ApiResult<FirewallState>>, failure: string) {
  if (writeBlocked.value || snapshot !== data.value || snapshot.hostId !== hostId.value || busy.value) return false
  const version = hostVersion
  busy.value = true
  try {
    const r = await request(snapshot.hostId)
    if (version !== hostVersion) return false
    if (r.code !== 0) {
      if (r.code === 409) await load()
      throw new Error(r.message || failure)
    }
    if (r.data?.hostId !== snapshot.hostId) throw new Error('操作结果与所选主机不一致，请刷新核对')
    loadVersion++
    loading.value = false
    error.value = ''
    data.value = r.data
    return true
  } catch (e) {
    if (version === hostVersion) ElMessage.error(toErrorText(e, failure))
    return false
  } finally {
    if (version === hostVersion) busy.value = false
  }
}

async function removeRule(rule: FirewallRule) {
  const snapshot = data.value
  if (!snapshot?.rules.includes(rule) || !rule.managed || busy.value) return
  try {
    await ElMessageBox.confirm(
      `将删除第 ${rule.num} 条规则：${describe(rule)}。删除后立即生效。`,
      '确认删除规则',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (await change(snapshot, id => deleteFirewallRule(id, rule, snapshot.revision), '删除失败')) {
    ElMessage.success('规则已删除')
  }
}

async function togglePing() {
  const snapshot = data.value
  if (!snapshot || busy.value) return false
  const enable = snapshot.icmpDisabled
  try {
      await ElMessageBox.confirm(enable ? '将允许目标主机响应 ping，立即生效。' : '将禁止目标主机响应 ping，依赖 ping 的连通性检查可能失败。',
        enable ? '允许 ping' : '禁止 ping', { type: 'warning', confirmButtonText: '确认', cancelButtonText: '取消' })
  } catch { return false }
  if (await change(snapshot, id => setFirewallIcmp(id, enable), '操作失败')) {
    ElMessage.success(enable ? '已允许 ping' : '已禁止 ping')
  }
  return false
}

// ---------------- 端口转发 ----------------
const fwdOpen = ref(false)
const fwdForm = ref<{
  protocol: 'tcp' | 'udp'
  srcPort: number | null
  destIp: string
  destPort: number | null
}>({ protocol: 'tcp', srcPort: null, destIp: '', destPort: null })

function openForward() {
  if (!data.value || data.value.hostId !== hostId.value || busy.value) return
  fwdForm.value = { protocol: 'tcp', srcPort: null, destIp: '', destPort: null }
  fwdOpen.value = true
}

async function submitForward() {
  if (!fwdOpen.value || !data.value) return
  const { protocol, srcPort, destIp, destPort } = fwdForm.value
  if (!srcPort || srcPort < 1 || srcPort > 65535) {
    ElMessage.warning('源端口须为 1~65535 之间的整数')
    return
  }
  if (!destPort || destPort < 1 || destPort > 65535) {
    ElMessage.warning('目标端口须为 1~65535 之间的整数')
    return
  }
  if (!/^\d{1,3}(\.\d{1,3}){3}$/.test(destIp.trim())) {
    ElMessage.warning('目标地址须为 IPv4 地址，例如 192.168.1.10')
    return
  }
  if (await change(data.value, id => addPortForward(id, {
      protocol,
      srcPort,
      destIp: destIp.trim(),
      destPort,
    }), '添加端口转发失败')) {
    fwdOpen.value = false
    ElMessage.success('端口转发已添加')
  }
}

async function removeForward(f: PortForward) {
  const snapshot = data.value
  if (!snapshot?.forwards.includes(f) || busy.value) return
  try {
    await ElMessageBox.confirm(
      `将删除 ${f.protocol} 端口 ${f.srcPort} → ${f.destIp}:${f.destPort} 的转发。删除后立即生效。`,
      '确认删除端口转发',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  if (await change(snapshot, id => deletePortForward(id, f, snapshot.revision), '删除失败')) {
    ElMessage.success('端口转发已删除')
  }
}

let hostVersion = 0
function clearTarget() {
  loading.value = false
  hostVersion++
  loadVersion++
  data.value = null
  dialogOpen.value = false
  fwdOpen.value = false
  busy.value = false
}
watch(hostId, clearTarget, { flush: 'sync' })
onBeforeUnmount(clearTarget)

function describe(r: FirewallRule): string {
  const proto = r.protocol || 'all'
  const port = r.port ? ` 端口 ${r.port}` : ''
  const src = r.source && r.source !== '0.0.0.0/0' ? ` 来源 ${r.source}` : ' 所有来源'
  return `${ACTION_TEXT[r.action] || r.action} ${proto}${port}${src}`
}
</script>

<template>
  <div class="sk-page firewall-page" :aria-busy="loading">
    <RefreshProgress :pending="loading && !!data" />
    <div class="sk-body fw-body">
      <ResourceHeading title="防火墙" role="group" aria-label="防火墙状态">
        <template #badge>
          <PanelStatus v-if="data && !error && data.ufwActive" status="disabled" label="ufw 管理 · 只读" />
        </template>
        <template #meta>管理主机入站访问控制、容器端口暴露与 NAT 端口转发规则</template>
        <template #actions>
          <HostSelect
            :model-value="hostId"
            :hosts="hosts"
            :disabled="busy"
            :loading="hostsLoading"
            @change="selectHost"
          />
          <button type="button" class="sk-btn" :disabled="!hostId || loading" @click="load">刷新</button>
        </template>
        <template v-if="data && !error" #body>
          <div class="fw-metrics">
            <div class="fw-metric">
              <span class="fw-metric-label">默认策略</span>
              <strong class="fw-metric-value fw-mono">{{ data.policy || '—' }}</strong>
            </div>
            <div class="fw-metric">
              <span class="fw-metric-label">入站规则</span>
              <strong class="fw-metric-value">{{ data.rules.length }}<small>条</small></strong>
            </div>
            <div class="fw-metric">
              <span class="fw-metric-label">平台管理</span>
              <strong class="fw-metric-value is-accent">{{ managedCount }}<small>条</small></strong>
            </div>
            <div class="fw-metric">
              <span class="fw-metric-label">端口转发</span>
              <strong class="fw-metric-value">{{ data.forwards.length }}<small>条</small></strong>
            </div>
          </div>
        </template>
        <template #tabs>
          <ModuleTabs
            v-model="tab"
            class="fw-tabs"
            :tabs="[
              { key: 'rules', label: '主机防火墙' },
              { key: 'docker', label: '容器端口防护' },
              { key: 'forward', label: '端口转发' },
              { key: 'settings', label: '设置' },
            ]"
            aria-label="防火墙视图"
          />
        </template>
      </ResourceHeading>
    <p v-if="writeBlocked" class="notice" role="status">当前主机的托管写入已关闭或未授权，可继续查看。</p>

      <PanelState v-if="hostsLoading" kind="loading" title="正在加载主机列表…" />

      <PanelState
        v-else-if="hostsError"
        kind="error"
        title="主机列表加载失败"
        :message="hostsError"
        @retry="reloadHosts"
      />

      <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，可查看和配置防火墙规则。" icon="server">
        <HostSetupLink />
      </PanelState>

      <template v-else-if="error">
        <HostCredentialAlert v-if="credentialBroken" :message="error" :host-id="hostId" />
        <PanelState v-else kind="error" :target-host="hostId" title="读取防火墙规则失败" :message="error" @retry="load" />
      </template>

      <template v-else-if="data">
        <el-alert v-if="data.note" :title="data.note" type="warning" :closable="false" show-icon />

        <!-- 主机防火墙 -->
        <template v-if="tab === 'rules'">
          <PanelCard class="fw-list" toolbar flush>
            <template #leading>
              <el-button
                type="primary"
                :disabled="writeBlocked || busy || loading || data.ufwActive || !canWriteRules"
                :title="writeBlockedReason || undefined"
                @click="openCreate"
              >
                新增规则
              </el-button>
              <div class="fw-scope-seg" role="group" aria-label="规则来源筛选">
                <button type="button" :aria-pressed="ruleScope === 'all'" @click="ruleScope = 'all'">全部</button>
                <button type="button" :aria-pressed="ruleScope === 'managed'" @click="ruleScope = 'managed'">平台管理</button>
                <button type="button" :aria-pressed="ruleScope === 'system'" @click="ruleScope = 'system'">系统规则</button>
              </div>
            </template>
            <template #actions>
              <PanelSearch v-model="keyword" placeholder="搜索端口 / 来源 / 备注" style="width: 240px" />
            </template>

            <el-table :data="rules" style="width: 100%">
              <el-table-column prop="num" label="#" width="68" align="center">
                <template #default="{ row }">
                  <span class="fw-num">{{ row.num }}</span>
                </template>
              </el-table-column>
              <el-table-column label="动作" width="110">
                <template #default="{ row }">
                  <PanelStatus
                    :status="row.action === 'ACCEPT' ? 'enabled' : 'blocked'"
                    :label="ACTION_TEXT[row.action] || row.action"
                  />
                </template>
              </el-table-column>
              <el-table-column label="协议" width="100">
                <template #default="{ row }">
                  <span class="fw-proto">{{ (row.protocol || 'all').toUpperCase() }}</span>
                </template>
              </el-table-column>
              <el-table-column label="来源" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="fw-mono">{{ row.source === '0.0.0.0/0' || !row.source ? '全部' : row.source }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="port" label="端口" width="120">
                <template #default="{ row }">
                  <span class="fw-mono">{{ row.port || '—' }}</span>
                </template>
              </el-table-column>
              <el-table-column label="描述" min-width="220" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="fw-comment">
                    <span>{{ row.comment || '—' }}</span>
                    <span v-if="!row.managed" class="fw-sys-badge">系统</span>
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="110" fixed="right" align="center">
                <template #default="{ row }">
                  <div class="row-acts">
                    <button
                      v-if="row.managed"
                      class="link-btn danger"
                      :disabled="writeBlocked || busy || loading || data.ufwActive || !canWriteRules"
                      aria-label="删除该规则"
                      @click="removeRule(row)"
                    >
                      删除
                    </button>
                    <span v-else class="fw-readonly">只读</span>
                  </div>
                </template>
              </el-table-column>
              <template #empty>
                <div class="fw-empty">
                  <p class="fw-empty-title">{{ keyword || ruleScope !== 'all' ? '无匹配的入站规则' : '暂无入站规则' }}</p>
                  <p class="fw-empty-sub">{{ keyword || ruleScope !== 'all' ? '尝试调整搜索关键词或切换筛选范围。' : '点击上方「新增规则」添加第一条端口放行或拦截策略。' }}</p>
                </div>
              </template>
            </el-table>
            <div class="fw-total">共 {{ rules.length }} 条</div>
          </PanelCard>
        </template>

        <!-- 端口转发 -->
        <template v-else-if="tab === 'forward'">
          <PanelCard class="fw-list" toolbar flush>
            <template #leading>
              <el-button
                type="primary"
                :disabled="writeBlocked || busy || loading || data.ufwActive || !canWriteRules"
                :title="writeBlockedReason || undefined"
                @click="openForward"
              >
                新增转发
              </el-button>
            </template>
            <template #actions>
              <PanelStatus :status="data.ipForward ? 'enabled' : 'disabled'" :label="data.ipForward ? '内核转发已开启' : '内核转发未开启'" />
              <PanelSearch v-model="forwardKeyword" placeholder="搜索源端口 / 目标地址" style="width: 240px" />
            </template>

            <el-table :data="forwards" style="width: 100%">
              <el-table-column prop="protocol" label="协议" width="110">
                <template #default="{ row }">
                  <span class="fw-proto">{{ (row.protocol || 'tcp').toUpperCase() }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="srcPort" label="源端口" width="130">
                <template #default="{ row }">
                  <span class="fw-mono">{{ row.srcPort }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="destIp" label="目标地址" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">
                  <span class="fw-mono">{{ row.destIp }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="destPort" label="目标端口" width="130">
                <template #default="{ row }">
                  <span class="fw-mono">{{ row.destPort }}</span>
                </template>
              </el-table-column>
              <el-table-column label="操作" width="100" fixed="right" align="center">
                <template #default="{ row }">
                  <div class="row-acts">
                    <button class="link-btn danger" :disabled="writeBlocked || busy || loading || data.ufwActive || !canWriteRules" @click="removeForward(row)">
                      删除
                    </button>
                  </div>
                </template>
              </el-table-column>
              <template #empty>
                <div class="fw-empty">
                  <p class="fw-empty-title">{{ forwardKeyword ? '无匹配的端口转发' : '暂无端口转发规则' }}</p>
                  <p class="fw-empty-sub">{{ forwardKeyword ? '请调整端口或目标地址后重试。' : '可将本机对外端口流量转发至内网或其他主机端口。' }}</p>
                </div>
              </template>
            </el-table>
            <div class="fw-total">共 {{ forwards.length }} 条</div>
          </PanelCard>
        </template>

        <!-- 容器端口防护 -->
        <template v-else-if="tab === 'docker'">
          <PanelCard v-if="data.dockerPresent" class="fw-list" toolbar flush>
            <template #leading>
              <el-button-group>
                <el-button :type="dockerView === 'ports' ? 'primary' : 'default'" @click="dockerView='ports';dockerKeyword=''">容器端口</el-button>
                <el-button :type="dockerView === 'rules' ? 'primary' : 'default'" @click="dockerView='rules';dockerKeyword=''">DOCKER-USER 规则</el-button>
              </el-button-group>
            </template>
            <template #actions>
              <span class="fw-sys-badge">只读视图</span>
              <PanelSearch v-model="dockerKeyword" :placeholder="dockerView === 'ports' ? '搜索容器 / 端口' : '搜索规则'" style="width: 240px" />
            </template>
            <template #prompt>
              <div class="fw-docker-tip">
                容器发布端口不受 INPUT 规则统一约束；限制外部访问需在目标主机的 <code>DOCKER-USER</code> 链配置策略。
              </div>
            </template>
            <el-table v-if="dockerView === 'ports'" :data="dockerPorts" empty-text="无匹配的容器端口">
              <el-table-column prop="name" label="容器" min-width="200" show-overflow-tooltip />
              <el-table-column prop="ports" label="端口映射" min-width="480"><template #default="{row}"><span class="fw-mono">{{ row.ports }}</span></template></el-table-column>
            </el-table>
            <el-table v-else :data="dockerRules" empty-text="DOCKER-USER 链无匹配的规则">
              <el-table-column prop="num" label="#" width="68" align="center"><template #default="{row}"><span class="fw-num">{{ row.num }}</span></template></el-table-column>
              <el-table-column prop="rule" label="规则" min-width="600"><template #default="{row}"><span class="fw-mono">{{ row.rule }}</span></template></el-table-column>
            </el-table>
            <div class="fw-total">共 {{ dockerView === 'ports' ? dockerPorts.length : dockerRules.length }} 条</div>
          </PanelCard>
          <PanelState v-else kind="empty" title="未检测到 Docker" message="当前主机未安装或未运行 Docker 服务。" />
        </template>

        <!-- 设置 -->
        <template v-else>
          <PanelCard class="fw-settings-card">
            <dl class="fw-settings">
              <div>
                <dt>
                  <span>防火墙实现</span>
                  <small>主机当前生效的规则后端</small>
                </dt>
                <dd><span class="fw-setting-val fw-mono">{{ ENGINE_TEXT[data.engine] || data.engine || '未知' }}</span></dd>
              </div>
              <div>
                <dt>
                  <span>默认入站策略</span>
                  <small>未命中任何规则时的默认处理策略</small>
                </dt>
                <dd><span class="fw-setting-val fw-mono">{{ data.policy || '—' }}</span></dd>
              </div>
              <div>
                <dt>
                  <span>ufw 接管状态</span>
                  <small>开启 ufw 时平台切换为只读，避免规则冲突</small>
                </dt>
                <dd><PanelStatus :status="data.ufwActive ? 'enabled' : 'disabled'" :label="data.ufwActive ? '已启用 · 只读' : '未启用'" /></dd>
              </div>
              <div>
                <dt>
                  <span>Docker 容器网络</span>
                  <small>检测容器端口发布与 DOCKER-USER 链</small>
                </dt>
                <dd>
                  <PanelStatus :status="data.dockerPresent ? 'enabled' : 'disabled'" :label="data.dockerPresent ? '已安装' : '未安装'" />
                  <el-button v-if="data.dockerPresent" type="primary" link @click="tab='docker'">查看容器端口防护</el-button>
                </dd>
              </div>
              <div>
                <dt>
                  <span>响应 ping（ICMP）</span>
                  <small>关闭后主机将忽略外部 ICMP Echo 请求</small>
                </dt>
                <dd>
                  <el-switch :model-value="!data.icmpDisabled" :disabled="writeBlocked || busy || loading" :before-change="togglePing" aria-label="响应 ping" />
                </dd>
              </div>
            </dl>
          </PanelCard>
        </template>
      </template>

      <PanelState v-else-if="loading && !data" kind="loading" title="正在读取防火墙规则…" />
      <PanelState
        v-else
        kind="empty"
        title="暂无防火墙数据"
        message="选择一台主机后读取它的防火墙状态。"
      />
    </div>

    <el-dialog v-model="dialogOpen" title="新增入站规则" width="min(440px, 92vw)" align-center append-to-body>
      <div class="fw-field">
        <label>动作</label>
        <el-select v-model="form.action">
          <el-option value="ACCEPT" label="允许" />
          <el-option value="DROP" label="拒绝" />
        </el-select>
      </div>
      <div class="fw-field">
        <label>协议</label>
        <el-select v-model="form.protocol">
          <el-option value="tcp" label="TCP" />
          <el-option value="udp" label="UDP" />
        </el-select>
      </div>
      <div class="fw-field">
        <label>端口</label>
        <el-input v-model.number="form.port" placeholder="例如 8080" />
      </div>
      <div class="fw-field">
        <label>来源（留空表示所有地址）</label>
        <el-input v-model="form.source" placeholder="例如 10.0.0.0/8" />
      </div>
      <p class="fw-dialog-note">
        新规则会插到链首，立刻生效；带 aiops-managed 标记，之后可以在列表里删除。
      </p>
      <template #footer>
        <button class="sk-btn sk-btn-ghost" @click="dialogOpen = false">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="writeBlocked || busy || loading" @click="submitCreate">
          {{ busy ? '提交中…' : '添加' }}
        </button>
      </template>
    </el-dialog>

    <el-dialog v-model="fwdOpen" title="新增端口转发" width="min(440px, 92vw)" align-center append-to-body>
      <div class="fw-field">
        <label>协议</label>
        <el-select v-model="fwdForm.protocol">
          <el-option value="tcp" label="TCP" />
          <el-option value="udp" label="UDP" />
        </el-select>
      </div>
      <div class="fw-field">
        <label>本机端口（对外）</label>
        <el-input v-model.number="fwdForm.srcPort" placeholder="例如 8080" />
      </div>
      <div class="fw-field">
        <label>目标地址</label>
        <el-input v-model="fwdForm.destIp" placeholder="例如 192.168.1.10" />
      </div>
      <div class="fw-field">
        <label>目标端口</label>
        <el-input v-model.number="fwdForm.destPort" placeholder="例如 80" />
      </div>
      <p class="fw-dialog-note">
        会同时打开内核转发（net.ipv4.ip_forward=1），并写入 DNAT 与 MASQUERADE 两条规则。
      </p>
      <template #footer>
        <button class="sk-btn sk-btn-ghost" @click="fwdOpen = false">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="writeBlocked || busy || loading" @click="submitForward">
          {{ busy ? '提交中…' : '添加' }}
        </button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.fw-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.fw-metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border-top: 1px solid var(--border);
  background: var(--bg-subtle);
}

.fw-metric {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 20px;
  border-left: 1px solid var(--border);
}

.fw-metric:first-child {
  border-left: 0;
}

.fw-metric-label {
  font-size: var(--fs-2xs);
  color: var(--text-muted);
}

.fw-metric-value {
  font-size: var(--fs-lg);
  font-weight: 600;
  color: var(--text);
  font-variant-numeric: tabular-nums;
  line-height: 1.3;
}

.fw-metric-value.is-accent {
  color: var(--accent);
}

.fw-metric-value small {
  margin-left: 3px;
  font-size: var(--fs-2xs);
  font-weight: 400;
  color: var(--text-faint);
}

.fw-scope-seg {
  display: inline-flex;
  align-items: center;
  padding: 2px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
}

.fw-scope-seg button {
  border: 0;
  border-radius: 3px;
  padding: 4px 10px;
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
  transition: background var(--dur-fast), color var(--dur-fast);
}

.fw-scope-seg button:hover {
  color: var(--text);
}

.fw-scope-seg button[aria-pressed='true'] {
  background: var(--bg-card);
  color: var(--accent);
  font-weight: 500;
  box-shadow: var(--shadow-card);
}

/* 表格行内操作：纯文字链接 */
.row-acts {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
}

.fw-num {
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
  font-size: var(--fs-2xs);
  color: var(--text-faint);
}

.fw-proto {
  display: inline-block;
  padding: 1px 7px;
  border-radius: var(--r-sm);
  border: 1px solid var(--border-strong);
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  line-height: 1.5;
}

.fw-sys-badge {
  display: inline-flex;
  align-items: center;
  padding: 1px 7px;
  border-radius: var(--r-sm);
  border: 1px solid var(--border);
  background: var(--bg-subtle);
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  line-height: 1.5;
  flex: none;
}

.fw-readonly {
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  line-height: 1.3;
}

.firewall-page .fw-list.is-toolbar :deep(.p-card-head) {
  border-bottom: 1px solid var(--border);
  padding: 14px 20px;
}

.fw-list :deep(.el-table__empty-block) {
  min-height: 140px;
}

.fw-empty {
  padding: 20px 12px;
  text-align: center;
}

.fw-empty-title {
  margin: 0;
  font-size: var(--fs-sm);
  font-weight: 500;
  color: var(--text);
}

.fw-empty-sub {
  margin: 6px 0 0;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.fw-total {
  padding: 12px 20px;
  border-top: 1px solid var(--border);
  color: var(--text-muted);
  font-size: var(--fs-xs);
  font-variant-numeric: tabular-nums;
  text-align: right;
}

.fw-comment {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.fw-mono {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 1.6;
  overflow-wrap: anywhere;
  color: var(--text);
}

.fw-docker-tip {
  padding: 10px 14px;
  border: 1px solid var(--accent-border);
  border-radius: var(--r-sm);
  background: var(--accent-soft);
  color: var(--text-muted);
  font-size: var(--fs-xs);
  line-height: 1.6;
}

.fw-docker-tip code {
  padding: 1px 5px;
  border-radius: 3px;
  background: var(--bg-card);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  color: var(--accent);
}

.fw-settings {
  display: flex;
  flex-direction: column;
  width: 100%;
  margin: 4px 0;
}

.fw-settings > div {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  gap: 20px;
  padding: 16px 0;
  border-bottom: 1px solid var(--border);
}

.fw-settings > div:last-child {
  border-bottom: 0;
}

.fw-settings dt {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.fw-settings dt span {
  color: var(--text);
  font-size: var(--fs-sm);
  font-weight: 500;
}

.fw-settings dt small {
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  font-weight: 400;
  line-height: 1.45;
}

.fw-settings dd {
  flex-wrap: wrap;
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 0;
  min-width: 0;
  color: var(--text);
  font-size: var(--fs-sm);
}

.fw-setting-val {
  display: inline-block;
  padding: 4px 10px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
}

.fw-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-bottom: 14px;
}

.fw-field label {
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.fw-dialog-note {
  margin: 0;
  color: var(--text-faint);
  font-size: var(--fs-xs);
  line-height: 1.6;
}

@media (max-width: 760px) {
  .fw-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .fw-metric:nth-child(3) {
    border-left: 0;
  }
  .fw-metric:nth-child(n + 3) {
    border-top: 1px solid var(--border);
  }
  .fw-settings > div {
    grid-template-columns: 1fr;
    gap: 8px;
  }
}
</style>

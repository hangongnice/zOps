<script setup lang="ts">
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import AuditTime from './AuditTime.vue'
/**
 * 主机日志：直接读被管主机上的系统日志。
 *
 * <p>表格形态而不是终端：这一页的主要动作是「按级别筛出错误」和
 * 「看看某个服务最近说了什么」，结构化之后一次能看到几十条，
 * 纯文本只能一行行扫。
 *
 * <p>权限边界在服务端：命令由平台写死，日志类型只接受固定枚举，
 * 不接受任何路径输入 —— 否则等于给了一个「读目标机任意文件」的口子。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { toErrorText } from '@/api/http'
import { getHostLogsParsed, type HostLogLine } from '@/api/hostlog'
import { listHosts, type Host } from '@/api/host'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import PanelState from '@/components/panel/PanelState.vue'

const hosts = ref<Host[]>([])
const hostId = ref<number | null>(null)
const logType = ref<'syslog' | 'auth' | 'ssh'>('syslog')
const priority = ref('')
const serviceName = ref('')
const keyword = ref('')
const lineCount = ref(200)

const items = ref<HostLogLine[]>([])
const services = ref<string[]>([])
const loading = ref(false)
const error = ref('')
/** 主机列表自己的一套状态：它的失败不能借用日志的错误位，重试也必须重试主机列表。 */
const hostsError = ref('')
const hostsLoading = ref(false)
const loaded = ref(false)
let loadVersion = 0

const selected = ref<HostLogLine | null>(null)
const detailOpen = ref(false)

const PRIORITIES = [
  { value: '', label: '全部级别' },
  { value: 'emerg', label: '紧急' },
  { value: 'alert', label: '警报' },
  { value: 'crit', label: '严重' },
  { value: 'err', label: '错误' },
  { value: 'warning', label: '警告' },
  { value: 'notice', label: '通知' },
  { value: 'info', label: '信息' },
  { value: 'debug', label: '调试' },
]

const TYPE_LABEL: Record<string, string> = {
  syslog: '系统日志',
  auth: '认证 / 登录',
  ssh: 'SSH 服务',
}

const hint = computed(() => {
  if (!loaded.value) return ''
  return `${items.value.length} 条`
})

async function load() {
  const targetId = hostId.value
  if (!targetId) return
  const version = ++loadVersion
  loading.value = true
  error.value = ''
  try {
    const r = await getHostLogsParsed(targetId, {
      type: logType.value,
      lines: lineCount.value,
      keyword: keyword.value,
      priority: priority.value,
      serviceName: serviceName.value,
    })
    if (version !== loadVersion || hostId.value !== targetId) return
    if (r.code === 0) {
      items.value = r.data.items
      services.value = r.data.services
      loaded.value = true
    } else {
      error.value = r.message || '读取主机日志失败'
      items.value = []
      loaded.value = true
    }
  } catch (e) {
    if (version !== loadVersion || hostId.value !== targetId) return
    error.value = toErrorText(e, '读取主机日志失败')
    items.value = []
    loaded.value = true
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

function apply() {
  void load()
}

function openDetail(row: HostLogLine) {
  selected.value = row
  detailOpen.value = true
}

/** 切换主机或日志类型时清掉上一台的筛选，免得条件对不上。 */
watch([hostId, logType], () => {
  priority.value = ''
  serviceName.value = ''
  loaded.value = false
  items.value = []
  void load()
})

/** 重新拉主机列表：主机为空时这是唯一能恢复的路径，必须独立于日志重试。 */
async function loadHosts() {
  hostsLoading.value = true
  hostsError.value = ''
  try {
    const h = await listHosts()
    if (h.code !== 0) {
      hostsError.value = h.message || '主机列表加载失败'
      return
    }
    hosts.value = h.data
    if (hosts.value.length && hostId.value == null) {
      hostId.value = hosts.value[0].id
    }
  } catch (e) {
    hostsError.value = toErrorText(e, '主机列表加载失败')
  } finally {
    hostsLoading.value = false
  }
}

onMounted(loadHosts)
</script>

<template>
  <PanelState
    v-if="!hosts.length && !hostsError"
    kind="empty"
    title="暂无可管理的主机"
    sub="请先前往「主机管理」添加主机，再查看主机系统日志。"
  />

  <PanelState
    v-else-if="hostsError"
    kind="error"
    title="主机列表加载失败"
    :message="hostsError"
    @retry="loadHosts"
  />

  <PanelCard v-else title="主机日志" :hint="hint" flush>
    <template #actions>
      <RefreshProgress inline :pending="loading && items.length > 0" />
      <el-select v-model="hostId" style="width: 180px" placeholder="选择主机">
        <el-option v-for="h in hosts" :key="h.id" :label="h.name" :value="h.id" />
      </el-select>
      <el-select v-model="logType" style="width: 140px" placeholder="日志类型">
        <el-option
          v-for="(label, value) in TYPE_LABEL" :key="value" :label="label" :value="value"
        />
      </el-select>
      <el-select v-model="priority" style="width: 130px" placeholder="优先级" @change="apply">
        <el-option v-for="p in PRIORITIES" :key="p.value" :label="p.label" :value="p.value" />
      </el-select>
      <el-select
        v-model="serviceName" style="width: 150px" clearable filterable
        placeholder="服务" @change="apply"
      >
        <el-option v-for="s in services" :key="s" :label="s" :value="s" />
      </el-select>
      <PanelSearch v-model="keyword" placeholder="消息过滤" style="width: 180px" @search="apply" />
      <el-select v-model="lineCount" style="width: 110px" @change="apply">
        <el-option :value="100" label="100 行" />
        <el-option :value="200" label="200 行" />
        <el-option :value="500" label="500 行" />
        <el-option :value="1000" label="1000 行" />
      </el-select>
      <button class="sk-btn sk-btn-ghost" :disabled="loading" @click="apply">
        {{ loading ? '读取中…' : '读取' }}
      </button>
    </template>

    <PanelState
      v-if="error"
      kind="error"
      title="读取主机日志失败"
      :message="error"
      @retry="load"
    />

    <PanelState v-else-if="loading && !items.length" kind="loading" title="正在读取日志…" />
    <PanelState
      v-else-if="!loaded"
      kind="empty"
      title="尚未读取日志"
      sub="选择日志类型后点「读取」，内容只读、不改动目标机。"
    />

    <el-table
      v-else
      :aria-busy="loading"
      :data="items"
      class="table-fill"
      :fit="false"
      empty-text="当前主机暂无匹配的日志记录"
      @row-click="openDetail"
    >
      <el-table-column label="时间" min-width="252">
        <template #default="{ row }"><AuditTime :value="row.time" /></template>
      </el-table-column>
      <el-table-column label="优先级" width="110">
        <template #default="{ row }">
          <span class="lv" :class="`lv-${row.priorityTone || 'info'}`">
            {{ row.priorityLabel || row.priority }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="服务" width="180" show-overflow-tooltip>
        <template #default="{ row }">{{ row.service || '—' }}</template>
      </el-table-column>
      <el-table-column label="消息" min-width="360" show-overflow-tooltip>
        <template #default="{ row }">{{ row.message }}</template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="detailOpen"
      width="min(760px, 94vw)" append-to-body title="日志详情"
     align-center>
      <template v-if="selected">
        <p class="d-label">时间</p>
        <p>{{ selected.time || '—' }}</p>
        <p class="d-label">优先级</p>
        <p>{{ selected.priorityLabel || selected.priority }}（{{ selected.priority }}）</p>
        <p class="d-label">服务</p>
        <p>{{ selected.service || '—' }}</p>
        <p class="d-label">消息</p>
        <pre class="box">{{ selected.message }}</pre>
      </template>
    </el-dialog>
  </PanelCard>
</template>

<style scoped>
/* 日志级别用 syslog 的语义色：错误红、警告黄、其余灰。
   不用 PanelStatus 是因为「信息」「调试」不是业务状态，套状态词只会误导。 */
.lv {
  display: inline-block;
  padding: 1px 9px;
  border-radius: 999px;
  font-size: var(--fs-xs);
  line-height: 20px;
  border: 1px solid transparent;
  white-space: nowrap;
}

.lv-danger {
  color: var(--danger);
  background: var(--danger-soft);
  border-color: var(--danger-border);
}

.lv-warning {
  color: var(--warn);
  background: var(--warn-soft);
  border-color: var(--warn-border);
}

.lv-info {
  color: var(--text-muted);
  background: var(--bg-subtle);
  border-color: var(--border);
}

.d-label {
  margin: 12px 0 4px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.box {
  margin: 0;
  padding: 12px;
  background: var(--bg-inset);
  border: 1px solid var(--border-faint);
  border-radius: var(--r-sm);
  font-size: var(--fs-xs);
  color: var(--text);
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 60vh;
  overflow: auto;
}
</style>

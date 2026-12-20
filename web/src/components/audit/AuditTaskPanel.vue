<script setup lang="ts">
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
/**
 * 任务日志：定时任务的执行记录。
 *
 * <p>平台的计划任务都是「到点跑一条命令」，执行结果落在同一个审计表里
 * （source = SCHEDULE）。所以这一页不另建表，只换筛选条件 ——
 * 与「操作日志」共用一份数据，保证「任务跑了什么」与「操作记录」永远一致，
 * 不会出现两处对不上的情况。
 */
import { onMounted, reactive, ref } from 'vue'
import { toErrorText } from '@/api/http'
import { auditDetail, listAudits, type AuditDetail, type AuditItem } from '@/api/audit'
import { listHosts, type Host } from '@/api/host'
import { executionResult } from '@/utils/auditResult'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelPager from '@/components/panel/PanelPager.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import { ElMessage } from '@/plugins/element-plus'

const PAGE_SIZE = 20

const items = ref<AuditItem[]>([])
const total = ref(0)
const page = ref(0)
const loading = ref(false)
const error = ref('')
const hosts = ref<Host[]>([])

const filters = reactive({
  result: 'all' as 'all' | 'allowed' | 'blocked',
  hostId: null as number | null,
  keyword: '',
})

const detailOpen = ref(false)
const detail = ref<AuditDetail | null>(null)

async function load() {
  loading.value = true
  error.value = ''
  try {
    const p = new URLSearchParams()
    p.set('page', String(page.value))
    p.set('size', String(PAGE_SIZE))
    p.set('source', 'SCHEDULE')
    if (filters.result !== 'all') p.set('result', filters.result)
    if (typeof filters.hostId === 'number') p.set('hostId', String(filters.hostId))
    if (filters.keyword.trim()) p.set('keyword', filters.keyword.trim())

    const r = await listAudits(p.toString())
    if (r.code === 0) {
      items.value = r.data.items
      total.value = r.data.total
    } else {
      error.value = r.message || '加载任务日志失败'
    }
  } catch (e) {
    error.value = toErrorText(e, '加载任务日志失败')
  } finally {
    loading.value = false
  }
}

function apply() {
  page.value = 0
  void load()
}

function goPage(p: number) {
  page.value = p
  void load()
}

function hostName(id: number | null): string {
  if (id === null) return '—'
  return hosts.value.find((h) => h.id === id)?.name || `#${id}`
}

function fmtTime(s: string): string {
  if (!s) return '—'
  const d = new Date(s)
  if (Number.isNaN(d.getTime())) return s
  return d.toLocaleString('zh-CN', { hour12: false })
}

/** 任务名从命令里取：定时任务没有单独的名字字段，命令首段最能说明问题。 */
function taskName(row: AuditItem): string {
  const cmd = (row.command || '').trim()
  if (!cmd) return '—'
  return cmd.length > 60 ? cmd.slice(0, 60) + '…' : cmd
}

async function openLog(row: AuditItem) {
  try {
    const r = await auditDetail(row.id)
    if (r.code === 0) {
      detail.value = r.data
      detailOpen.value = true
    } else {
      ElMessage.error(r.message)
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '取日志失败'))
  }
}

onMounted(async () => {
  try {
    const h = await listHosts()
    if (h.code === 0) hosts.value = h.data
  } catch {
    // 主机列表拿不到不影响看任务记录
  }
  await load()
})
</script>

<template>
  <PanelCard title="任务日志" :hint="`共 ${total} 条`" flush>
    <template #actions>
      <RefreshProgress inline :pending="loading && items.length > 0" />
      <el-select v-model="filters.result" style="width: 120px" placeholder="状态" @change="apply">
        <el-option label="全部状态" value="all" />
        <el-option label="放行" value="allowed" />
        <el-option label="失败" value="blocked" />
      </el-select>
      <el-select
        v-model="filters.hostId" style="width: 160px" clearable
        placeholder="主机" @change="apply"
      >
        <el-option v-for="h in hosts" :key="h.id" :label="h.name" :value="h.id" />
      </el-select>
      <PanelSearch v-model="filters.keyword" placeholder="搜任务命令" style="width: 200px" @search="apply" />
      <button class="sk-btn sk-btn-ghost" @click="apply">查询</button>
    </template>

    <PanelState
      v-if="error && !loading"
      kind="error"
      title="读取任务日志失败"
      :message="error"
      @retry="load"
    />

    <PanelState v-if="loading && !items.length" kind="loading" title="正在读取日志…" />
    <el-table
      v-else
      :aria-busy="loading"
      :data="items"
      class="table-fill"
      :fit="false"
      :empty-text="error ? ' ' : '暂无任务执行记录'"
    >
      <el-table-column label="任务名称" min-width="260" show-overflow-tooltip>
        <template #default="{ row }"><code class="cmd">{{ taskName(row) }}</code></template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <PanelStatus :status="row.allowed && row.exitCode === 0 ? 'success' : !row.allowed || row.exitCode > 0 ? 'failed' : 'unknown'"
                :label="!row.allowed ? '已拦截' : row.exitCode === 0 ? '执行成功' : row.exitCode > 0 ? '执行失败' : '结果待核实'" />
        </template>
      </el-table-column>
      <el-table-column label="日志" width="90">
        <template #default="{ row }">
          <button class="link-btn" @click="openLog(row)">查看</button>
        </template>
      </el-table-column>
      <el-table-column label="主机" width="140" show-overflow-tooltip>
        <template #default="{ row }">{{ hostName(row.hostId) }}</template>
      </el-table-column>
      <el-table-column label="时间" width="180">
        <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
      </el-table-column>
    </el-table>

    <PanelPager :page="page" :page-size="PAGE_SIZE" :total="total" @update:page="goPage" />

    <el-dialog v-model="detailOpen" title="任务日志" width="min(760px, 94vw)" append-to-body align-center>
      <template v-if="detail">
        <p class="d-label">执行结果</p>
        <p>{{ executionResult(detail) }}</p>
        <p class="d-label">命令</p>
        <pre class="box">{{ detail.command }}</pre>
        <template v-if="!detail.allowed && detail.rejectReason">
          <p class="d-label">失败原因</p>
          <pre class="box bad">{{ detail.rejectReason }}</pre>
        </template>
        <p class="d-label">输出</p>
        <pre class="box">{{ detail.stdout || '（空）' }}</pre>
        <template v-if="detail.stderr">
          <p class="d-label">错误输出</p>
          <pre class="box">{{ detail.stderr }}</pre>
        </template>
      </template>
    </el-dialog>
  </PanelCard>
</template>

<style scoped>
.cmd {
  font-size: var(--fs-xs);
  color: var(--text);
  word-break: break-all;
}

.bad {
  color: var(--danger);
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
  max-height: 320px;
  overflow: auto;
}
</style>

<script setup lang="ts">
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import AuditTime from './AuditTime.vue'
/**
 * 登录日志：主机上的 SSH 登录历史。
 *
 * <p>与「访问日志」不是一回事：这一页读的是**目标机**的认证日志
 * （/var/log/auth.log 或 journalctl -u sshd），看的是「谁 ssh 进了这台机器」；
 * 访问日志看的是「谁登录了本平台」。两件事经常被混为一谈，
 * 排查时用错数据源就会得出完全错误的结论。
 *
 * <p>数据是主机 auth 日志的结构化结果，服务端按 sshd 的常见行格式解析
 * （Accepted / Failed / Invalid user / session opened 等）。解析不出的行
 * 仍会出现在列表里 —— 宁可多显示，不要漏掉。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { toErrorText } from '@/api/http'
import { getHostLogsParsed, type HostLogLine } from '@/api/hostlog'
import { listHosts, type Host } from '@/api/host'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelPager from '@/components/panel/PanelPager.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import PanelState from '@/components/panel/PanelState.vue'

/** 一行 SSH 登录记录：从 auth 日志里拆出来的关键字段。 */
interface LoginRow {
  time: string
  ip: string
  area: string
  port: string
  method: string
  user: string
  /**
   * 三态：成功 / 失败 / 其他。
   *
   * <p>以前只有 true/false，解析不出的行（会话关闭、未知格式）全被当成「失败」，
   * 于是「失败」筛选里混进大量正常记录。会话关闭只是连接结束，不是登录失败。
   */
  outcome: 'success' | 'failed' | 'other'
  message: string
  raw: string
}

const PAGE_SIZE = 20

const hosts = ref<Host[]>([])
const hostId = ref<number | null>(null)
const raw = ref<HostLogLine[]>([])
const loading = ref(false)
const error = ref('')
const loaded = ref(false)
const keyword = ref('')
const status = ref<'all' | 'success' | 'failed' | 'other'>('all')
const page = ref(0)

/** 从 sshd 正文里认「谁、从哪、用什么方式、结果如何」。 */
const ACCEPTED = /^Accepted\s+(\S+)\s+for\s+(\S+)\s+from\s+(\S+)\s+port\s+(\d+)/
const FAILED = /^Failed\s+(\S+)\s+for\s+(?:invalid\s+user\s+)?(\S+)\s+from\s+(\S+)\s+port\s+(\d+)/
const INVALID = /^Invalid\s+user\s+(\S+)\s+from\s+(\S+)/
const CLOSED = /^(Connection closed|Received disconnect|Disconnected from)/
const SESSION = /^session\s+(opened|closed)\s+for\s+user\s+(\S+)/

const AUTH_METHOD: Record<string, string> = {
  password: '密码',
  publickey: '公钥',
  'keyboard-interactive': '交互式',
  'gssapi-with-mic': 'GSSAPI',
  none: '无认证',
}

function parseRows(lines: HostLogLine[]): LoginRow[] {
  const out: LoginRow[] = []
  for (const l of lines) {
    const msg = (l.message || '').trim()
    const base: LoginRow = {
      time: l.time,
      ip: '',
      area: '',
      port: '',
      method: '',
      user: '',
      outcome: 'other',
      message: msg,
      raw: l.raw,
    }

    const a = ACCEPTED.exec(msg)
    if (a) {
      out.push({
        ...base,
        method: AUTH_METHOD[a[1]] || a[1],
        user: a[2],
        ip: a[3],
        port: a[4],
        outcome: 'success',
      })
      continue
    }
    const f = FAILED.exec(msg)
    if (f) {
      out.push({
        ...base,
        method: AUTH_METHOD[f[1]] || f[1],
        user: f[2],
        ip: f[3],
        port: f[4],
        outcome: 'failed',
      })
      continue
    }
    const inv = INVALID.exec(msg)
    if (inv) {
      out.push({ ...base, user: inv[1], ip: inv[2], outcome: 'failed' })
      continue
    }
    const s = SESSION.exec(msg)
    if (s) {
      // 会话建立算成功；会话关闭只是连接结束，归「其他」，不能算失败
      out.push({ ...base, user: s[2], outcome: s[1] === 'opened' ? 'success' : 'other' })
      continue
    }
    if (CLOSED.test(msg)) {
      // 断连行没有独立的判定价值，跳过：它会和上面的 Accepted/Failed 重复
      continue
    }
    out.push(base)
  }
  return out
}

const rows = computed(() => parseRows(raw.value))

/**
 * 最新优先：日志源本身是 `tail` 出来的时间正序（旧→新），这里整段倒过来，
 * 让列表第一条就是最新一条。不按页倒转、也不靠解析日期补排序：
 * 时间字符串格式不统一时解析会失败，凭空造日期比顺序不准更糟。
 */
const orderedRows = computed(() => [...rows.value].reverse())

const filtered = computed(() => {
  const k = keyword.value.trim().toLowerCase()
  return orderedRows.value.filter((r) => {
    if (status.value !== 'all' && r.outcome !== status.value) return false
    if (!k) return true
    return (r.user + ' ' + r.ip + ' ' + r.message).toLowerCase().includes(k)
  })
})

const pageRows = computed(() =>
  filtered.value.slice(page.value * PAGE_SIZE, (page.value + 1) * PAGE_SIZE),
)

let loadVersion = 0

async function load() {
  const targetId = hostId.value
  if (!targetId) return
  const version = ++loadVersion
  loading.value = true
  error.value = ''
  try {
    const r = await getHostLogsParsed(targetId, { type: 'auth', lines: 1000 })
    if (version !== loadVersion || hostId.value !== targetId) return
    if (r.code === 0) {
      raw.value = r.data.items
      loaded.value = true
    } else {
      error.value = r.message || '读取登录日志失败'
      raw.value = []
      loaded.value = true
    }
  } catch (e) {
    if (version !== loadVersion || hostId.value !== targetId) return
    error.value = toErrorText(e, '读取登录日志失败')
    raw.value = []
    loaded.value = true
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

watch([keyword, status], () => {
  page.value = 0
})

watch(hostId, () => {
  // 换主机：旧列表、筛选、分页一律归零，否则会看到上一台机器的记录与页码
  loaded.value = false
  raw.value = []
  page.value = 0
  keyword.value = ''
  status.value = 'all'
  void load()
})

async function loadHosts() {
  error.value = ''
  try {
    const h = await listHosts()
    if (h.code !== 0) throw Error(h.message || '读取主机列表失败')
    if (h.code === 0) {
      hosts.value = h.data
      if (hosts.value.length) hostId.value = hosts.value[0].id
    }
  } catch (e) {
    error.value = toErrorText(e, '主机列表加载失败')
  }
}
onMounted(loadHosts)
</script>

<template>
  <PanelState
    v-if="!hosts.length && !error"
    kind="empty"
    title="暂无可管理的主机"
    sub="请先前往「主机管理」添加主机，再查看 SSH 登录日志。"
  />

  <PanelCard v-else title="登录日志" :hint="loaded ? `${filtered.length} 条` : ''" flush>
    <template #prompt>
      <p class="note">
        数据来自目标主机的认证日志（/var/log/auth.log 或 journalctl -u sshd），
        按日志读取顺序倒排，最新的在最上面。切换时区或系统时间调整可能让时间出现偏差。
      </p>
    </template>

    <template #actions>
      <RefreshProgress inline :pending="loading && pageRows.length > 0" />
      <el-select v-model="hostId" style="width: 180px" placeholder="选择主机">
        <el-option v-for="h in hosts" :key="h.id" :label="h.name" :value="h.id" />
      </el-select>
      <el-select v-model="status" style="width: 120px" @change="page = 0">
        <el-option label="全部状态" value="all" />
        <el-option label="成功" value="success" />
        <el-option label="失败" value="failed" />
        <el-option label="其他（会话关闭等）" value="other" />
      </el-select>
      <PanelSearch v-model="keyword" placeholder="搜 IP / 用户" style="width: 180px" />
      <button class="sk-btn sk-btn-ghost" :disabled="loading" @click="load">
        {{ loading ? '读取中…' : '刷新' }}
      </button>
    </template>

    <PanelState
      v-if="error"
      kind="error"
      title="读取登录日志失败"
      :message="error"
      @retry="hosts.length ? load() : loadHosts()"
    />

    <PanelState v-else-if="loading && !pageRows.length" kind="loading" title="正在读取日志…" />
    <PanelState
      v-else-if="!loaded"
      kind="empty"
      title="尚未读取登录历史"
      sub="选择目标主机后将自动加载近期认证日志。"
    />

    <el-table
      v-else
      :aria-busy="loading"
      :data="pageRows"
      class="table-fill"
      :fit="false"
      empty-text="当前主机暂无匹配的登录记录"
    >
      <el-table-column label="登录 IP" min-width="140" show-overflow-tooltip>
        <template #default="{ row }">{{ row.ip || '—' }}</template>
      </el-table-column>
      <el-table-column label="归属地" min-width="110">
        <template #default="{ row }">
          <span class="muted">{{ row.area || '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="端口" width="80">
        <template #default="{ row }">{{ row.port || '—' }}</template>
      </el-table-column>
      <el-table-column label="登录方式" min-width="100">
        <template #default="{ row }">{{ row.method || '—' }}</template>
      </el-table-column>
      <el-table-column label="用户" min-width="130" show-overflow-tooltip>
        <template #default="{ row }">{{ row.user || '—' }}</template>
      </el-table-column>
      <el-table-column label="登录状态" min-width="110">
        <template #default="{ row }">
          <span class="st" :class="row.outcome === 'success' ? 'ok' : row.outcome === 'failed' ? 'bad' : 'other'">
            {{ row.outcome === 'success' ? '成功' : row.outcome === 'failed' ? '失败' : '其他' }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="时间" min-width="252">
        <template #default="{ row }"><AuditTime :value="row.time" /></template>
      </el-table-column>
    </el-table>

    <PanelPager
      :page="page" :page-size="PAGE_SIZE" :total="filtered.length"
      @update:page="(p: number) => (page = p)"
    />
  </PanelCard>
</template>

<style scoped>
.note {
  margin: 0;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  line-height: 1.6;
}

.muted {
  color: var(--text-faint);
}

.st {
  display: inline-block;
  padding: 1px 9px;
  border-radius: 999px;
  font-size: var(--fs-xs);
  line-height: 20px;
  border: 1px solid transparent;
  white-space: nowrap;
}

.st.ok {
  color: var(--success);
  background: var(--success-soft);
  border-color: var(--success-border);
}

.st.bad {
  color: var(--danger);
  background: var(--danger-soft);
  border-color: var(--danger-border);
}

/* 「其他」不是失败：会话关闭、无法归类的记录用中性色，避免误报 */
.st.other {
  color: var(--text-muted);
  background: var(--bg-subtle);
  border-color: var(--border);
}
</style>

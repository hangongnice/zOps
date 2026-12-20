<script setup lang="ts">
import '@/styles/pages/welcome.css'
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import { fmtRelative, fmtNum, formatDateParts } from '@/utils/format'
import { toErrorText } from '@/api/http'
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useOverviewTrend } from '@/composables/useOverviewTrend'
import { useOverviewCommandQuality } from '@/composables/useOverviewCommandQuality'
import {
  getAdminOverview,
  type AdminBlockedCommand,
  type AdminCommandQualityBlock,
  type AdminFreeUsage,
  type AdminOverviewDaily,
  type AdminOverviewTotals,
  type AdminOverviewUser,
  type AdminRecentActivity,
  type AdminRiskAlert,
} from '@/api/admin'


const router = useRouter()

const loading = ref(true)
const error = ref('')
const totals = ref<AdminOverviewTotals>({
  userCount: 0,
  enabledUserCount: 0,
  hostCount: 0,
  sessionCount: 0,
  roundCount: 0,
  commandCount: 0,
  deniedCommandCount: 0,
  activeToday: 0,
  operatorRejectedCommandCount: 0,
  pendingPasswordChangeCount: 0,
  disabledUserCount: 0,
})
const users = ref<AdminOverviewUser[]>([])
const daily = ref<AdminOverviewDaily[]>([])

const riskAlerts = ref<AdminRiskAlert[]>([])
const visibleAlerts = computed(() => riskAlerts.value.filter(alert => alert.level !== 'ok'))
const blockedTop = ref<AdminBlockedCommand[]>([])
const recentActivity = ref<AdminRecentActivity[]>([])

const EMPTY_COMMAND_QUALITY: AdminCommandQualityBlock = {
  today: { executed: 0, succeeded: 0, successRate: 0, avgDurationMs: 0 },
  last7d: { executed: 0, succeeded: 0, successRate: 0, avgDurationMs: 0 },
  failedTop: [],
}
const commandQuality = ref<AdminCommandQualityBlock>({ ...EMPTY_COMMAND_QUALITY })

const EMPTY_FREE_USAGE: AdminFreeUsage = {
  todayRequests: null,
  todayTokens: null,
  todayUsers: null,
  totalRequests: null,
  totalTokens: null,
  dailyRequestLimit: 0,
  dailyTokenLimit: 0,
  ratePerMinute: 0,
  maxUserRequests: null,
  maxUserTokens: null,
  maxUserUsagePct: null,
}
const freeUsageRaw = ref<AdminFreeUsage | null>(null)
const freeUsage = computed<AdminFreeUsage>(() => ({
  ...EMPTY_FREE_USAGE,
  ...(freeUsageRaw.value || {}),
}))

async function load() {
  loading.value = true
  error.value = ''
  try {
    const r = await getAdminOverview()
    if (r.code === 0) {
      totals.value = r.data.totals
      users.value = r.data.users || []
      daily.value = r.data.daily || []
      freeUsageRaw.value = r.data.freeUsage || null
      riskAlerts.value = r.data.riskAlerts || []
      commandQuality.value = r.data.commandQuality || EMPTY_COMMAND_QUALITY
      blockedTop.value = r.data.blockedTop || []
      recentActivity.value = r.data.recentActivity || []
    } else if (r.code === 403) {
      error.value = '只有管理员可以查看平台使用总览。'
    } else {
      error.value = r.message || '加载平台使用总览失败'
    }
  } catch (e) {
    error.value = toErrorText(e, '加载平台使用总览失败')
  } finally {
    loading.value = false
  }
}

const dateParts = computed(() => formatDateParts())

function fmtFull(s: string | null): string {
  if (!s) return ''
  const d = new Date(s)
  if (Number.isNaN(d.getTime())) return s
  return d.toLocaleString('zh-CN', { hour12: false })
}

function fmtDuration(ms: number): string {
  if (!ms) return '0 ms'
  return ms >= 1000 ? `${(ms / 1000).toFixed(1)} s` : `${Math.round(ms)} ms`
}

function usageNumber(n: number | null) {
  return n == null ? '暂不可用' : fmtNum(n)
}

function quotaPct(used: number, limit: number): number {
  if (!limit) return 0
  return Math.min(100, Math.round((used / limit) * 100))
}

function quotaLevel(used: number, limit: number): string {
  const pct = quotaPct(used, limit)
  if (pct >= 95) return 'danger'
  if (pct >= 80) return 'warn'
  return 'ok'
}

function quotaText(limit: number): string {
  return limit > 0 ? fmtNum(limit) : '未设上限'
}

const RESULT_LABELS: Record<string, string> = {
  SUCCESS: '成功',
  FAILED: '失败',
  BLOCKED: '系统拦截',
  OPERATOR_REJECTED: '操作者拒绝',
  RECORDED: '已记录',
}

function resultLabel(r: string): string {
  return RESULT_LABELS[r] || r
}

function openActivity(a: AdminRecentActivity) {
  router.push({ name: 'audit', query: { auditId: String(a.auditId) } })
}

function goRoute(route: string | null) {
  if (route) router.push(route === 'settings' ? {name:route, query:{section:'execution'}} : {name:route})
}

function loginText(s: string | null): string {
  return s ? fmtRelative(s) : '从未'
}

function activityText(s: string | null): string {
  return s ? fmtRelative(s) : '—'
}

/* ---------------- 趋势图 / 命令结果 / TOP 5 ---------------- */

const {
  SVG_W,
  SVG_H,
  PAD,
  PLOT_W,
  PLOT_H,
  metric,
  range,
  metricLabel,
  activeColor,
  trendData,
  linePath,
  areaPath,
  gridLines,
  xLabels,
  lastPoint,
  hoverIndex,
  hoverPoint,
  onTrendMove,
  tipStyle,
  tipAbove,
  lastLabelY,
} = useOverviewTrend(daily)

// SVG 坐标固定，刻度字号按实际宽度换算，窄屏仍保持 11px。
const trendSvgRef = ref<SVGSVGElement | null>(null)
const axisFontSize = ref(11)
const axisFormat = new Intl.NumberFormat('zh-CN', { notation: 'compact', maximumSignificantDigits: 2 })
watch(trendSvgRef, (svg, _previous, onCleanup) => {
  if (!svg) return
  const resize = () => {
    const { width, height } = svg.getBoundingClientRect()
    SVG_W.value = width > 0 && height > 0 ? Math.round(width * SVG_H / height) : 760
    axisFontSize.value = width > 0 ? 11 * SVG_W.value / width : 11
  }
  const observer = new ResizeObserver(resize)
  observer.observe(svg)
  resize()
  onCleanup(() => observer.disconnect())
}, { flush: 'post' })

const { donutSegments, topCommandUsers, barWidth } =
  useOverviewCommandQuality(totals, users)

function activityTime(s: string | null): number {
  if (!s) return -Infinity
  const t = new Date(s).getTime()
  return Number.isNaN(t) ? -Infinity : t
}

const topActiveUsers = computed(() =>
  users.value
    .slice()
    .sort((a, b) => {
      const ta = activityTime(a.lastActivityAt)
      const tb = activityTime(b.lastActivityAt)
      if (ta === tb) return 0
      return tb > ta ? 1 : -1
    })
    .slice(0, 5)
)

const userSearch = ref('')
const filteredUsers = computed(() => {
  const kw = userSearch.value.trim().toLowerCase()
  if (!kw) return users.value
  return users.value.filter((u) =>
    `${u.username} ${u.nickname || ''}`.toLowerCase().includes(kw),
  )
})

onMounted(load)
const boardTab = ref('operations')
const boardTabs = [
  { key: 'operations', label: '运营总览与趋势' },
  { key: 'models', label: '免费模型与额度' },
  { key: 'users', label: '用户明细与审计' },
]
</script>

<template>
  <div :aria-busy="loading" class="sk-page platform-board">
    <RefreshProgress :pending="loading" />
    <div class="sk-body board-body">
      <section class="rz-card rz-hero rz-start">
        <div class="rz-art"></div>
        <strong class="rz-section-title">平台管理</strong>
        <p>团队账户、权限与运行状态</p>
        <div class="rz-actions">
          <RouterLink class="rz-btn" to="/teams">团队管理</RouterLink>
          <RouterLink class="rz-btn" to="/approvals">审批中心</RouterLink>
          <RouterLink class="rz-btn" to="/terminal-sessions">会话监管</RouterLink>
        </div>
      </section>
      <ResourceHeading title="平台看板">
        <template #badge>
          <PanelStatus
            v-if="!loading && !error && !visibleAlerts.length"
            status="ok"
            label="运行正常"
          />
          <PanelStatus
            v-else-if="!loading && !error && visibleAlerts.length"
            status="paused"
            :label="`${visibleAlerts.length} 项待关注`"
          />
          <span class="head-date">{{ dateParts.main }} <span>{{ dateParts.sub }}</span></span>
        </template>
        <template #meta>全局掌握团队版用户活跃度、AI 诊断流量、命令风控拦截与免费模型额度消耗</template>
        <template #actions>
          <button type="button" class="sk-btn" @click="router.push({ name: 'security' })">安全中心</button>
          <button type="button" class="sk-btn" @click="router.push({ name: 'analytics' })">运营分析</button>
          <button type="button" class="sk-btn" @click="router.push({ name: 'models' })">模型管理</button>
          <button type="button" class="sk-btn sk-btn-primary" :disabled="loading" @click="load">刷新</button>
        </template>
        <template #tabs>
          <ModuleTabs v-model="boardTab" :tabs="boardTabs" aria-label="平台看板分区" />
        </template>
      </ResourceHeading>
      <div v-if="error" class="notice">{{ error }}</div>

      <template v-else>
        <div v-if="visibleAlerts.length" class="risk-strip">
          <div
            v-for="(a, i) in visibleAlerts"
            :key="i"
            class="risk-item"
            :class="a.level"
            :role="a.route ? 'button' : undefined"
            :tabindex="a.route ? 0 : undefined"
            @click="goRoute(a.route)"
            @keydown.enter="goRoute(a.route)"
          >
            <span class="risk-dot" />
            <div class="risk-main">
              <span class="risk-title">{{ a.title }}</span>
              <span v-if="a.detail" class="risk-detail">{{ a.detail }}</span>
            </div>
            <span v-if="a.route" class="risk-arrow">→</span>
          </div>
        </div>

        <div v-if="boardTab === 'operations'" class="platform-key-figures">
          <div><span>注册 / 启用用户</span><strong>{{ fmtNum(totals.userCount) }} / {{ fmtNum(totals.enabledUserCount) }}</strong><small>今日活跃 {{ fmtNum(totals.activeToday) }} 人</small></div>
          <div><span>纳管主机</span><strong>{{ fmtNum(totals.hostCount) }} 台</strong><small>诊断会话 {{ fmtNum(totals.sessionCount) }} 次</small></div>
          <div><span>命令执行 / 拦截</span><strong>{{ fmtNum(totals.commandCount) }} / {{ fmtNum(totals.deniedCommandCount) }}</strong><small>累计 {{ fmtNum(totals.roundCount) }} 轮对话</small></div>
        </div>
        

        <div v-show="boardTab === 'operations'" class="dash-grid">
          <section class="sk-card chart-card">
            <div class="card-head">
              <div>
                <h2 class="card-title">{{ '近 ' + range + ' 天' + metricLabel + '趋势' }}</h2>
                <p class="card-sub">
                  近 {{ range }} 天 · {{ metricLabel }}
                </p>
              </div>
              <div class="card-tools">
                <div class="seg" role="group" aria-label="选择指标">
                  <button :aria-pressed="metric === 'sessions'" :class="{ on: metric === 'sessions' }" @click="metric = 'sessions'">会话</button>
                  <button :aria-pressed="metric === 'commands'" :class="{ on: metric === 'commands' }" @click="metric = 'commands'">命令</button>
                  <button :aria-pressed="metric === 'tokens'" :class="{ on: metric === 'tokens' }" @click="metric = 'tokens'">Token</button>
                </div>
                <div class="seg" role="group" aria-label="选择范围">
                  <button :aria-pressed="range === 7" :class="{ on: range === 7 }" @click="range = 7">7 天</button>
                  <button :aria-pressed="range === 30" :class="{ on: range === 30 }" @click="range = 30">30 天</button>
                </div>
              </div>
            </div>

            <div v-if="!trendData.length" class="card-empty">暂无趋势数据</div>

            <template v-else>
              <div class="chart-wrap">
                <svg
                  ref="trendSvgRef"
                  class="trend-svg"
                  :viewBox="`0 0 ${SVG_W} ${SVG_H}`"
                  role="img"
                  :aria-label="`近 ${range} 天${metricLabel}趋势`"
                >
                  <defs>
                    <linearGradient id="trendFill" x1="0" y1="0" x2="0" y2="1">
                      <stop offset="0%" :stop-color="activeColor" stop-opacity="0.18" />
                      <stop offset="100%" :stop-color="activeColor" stop-opacity="0.02" />
                    </linearGradient>
                  </defs>

                  <g>
                    <line
                      v-for="g in gridLines"
                      :key="g.value"
                      :x1="PAD.l"
                      :x2="SVG_W - PAD.r"
                      :y1="g.y"
                      :y2="g.y"
                      stroke="var(--border)"
                      stroke-width="1"
                    />
                    <text
                      v-for="g in gridLines"
                      :key="`t-${g.value}`"
                      :x="PAD.l - 8"
                      :y="g.y"
                      text-anchor="end"
                      dominant-baseline="middle"
                      fill="var(--text-faint)"
                      :font-size="axisFontSize"
                    >
                      {{ axisFormat.format(g.value) }}
                    </text>
                  </g>

                  <path :d="areaPath" fill="url(#trendFill)" />
                  <path
                    :d="linePath"
                    fill="none"
                    :stroke="activeColor"
                    stroke-width="2"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                  />

                  <text
                    v-for="l in xLabels"
                    :key="`x-${l.x}`"
                    :x="l.x"
                    :y="PAD.t + PLOT_H + Math.max(20, axisFontSize * 2)"
                    text-anchor="middle"
                    fill="var(--text-faint)"
                    :font-size="axisFontSize"
                  >
                    {{ l.label }}
                  </text>

                  <template v-if="lastPoint">
                    <circle
                      :cx="lastPoint.x"
                      :cy="lastPoint.y"
                      r="3"
                      :fill="activeColor"
                    />
                    <text
                      :x="lastPoint.x - 8"
                      :y="lastLabelY"
                      text-anchor="end"
                      fill="var(--text-muted)"
                      :font-size="axisFontSize"
                      font-weight="600"
                      font-family="var(--font-mono)"
                    >
                      {{ lastPoint.d[metric] }}
                    </text>
                  </template>

                  <g v-if="hoverPoint">
                    <line
                      :x1="hoverPoint.x"
                      :x2="hoverPoint.x"
                      :y1="PAD.t"
                      :y2="PAD.t + PLOT_H"
                      stroke="var(--border-strong)"
                      stroke-width="1"
                      stroke-dasharray="3 3"
                    />
                    <circle
                      :cx="hoverPoint.x"
                      :cy="hoverPoint.y"
                      r="4"
                      :fill="activeColor"
                      stroke="var(--bg-input)"
                      stroke-width="2"
                    />
                  </g>

                  <rect
                    :x="PAD.l"
                    :y="PAD.t"
                    :width="PLOT_W"
                    :height="PLOT_H"
                    fill="transparent"
                    pointer-events="all"
                    @mousemove="onTrendMove"
                    @mouseleave="hoverIndex = null"
                  />
                </svg>

                <div
                  v-if="hoverPoint"
                  class="chart-tip"
                  :class="tipAbove ? 'above' : 'below'"
                  :style="tipStyle"
                >
                  <div class="tip-date">{{ hoverPoint.d.date }}</div>
                  <div class="tip-row" :class="{ active: metric === 'sessions' }">
                    <span class="tip-dot" style="background: var(--accent)" />
                    会话 <b>{{ hoverPoint.d.sessions }}</b>
                  </div>
                  <div class="tip-row" :class="{ active: metric === 'commands' }">
                    <span class="tip-dot" style="background: var(--text-muted)" />
                    命令 <b>{{ hoverPoint.d.commands }}</b>
                  </div>
                  <div class="tip-row" :class="{ active: metric === 'tokens' }">
                    <span class="tip-dot" style="background: var(--violet-600)" />
                    Token <b>{{ hoverPoint.d.tokens }}</b>
                  </div>
                </div>
              </div>

              <details class="data-table">
                <summary>查看数据表</summary>
                <el-table :data="trendData" style="width: 100%">
                  <el-table-column prop="date" label="日期" min-width="120" />
                  <el-table-column prop="sessions" label="会话" width="100" align="right" />
                  <el-table-column prop="commands" label="命令" width="100" align="right" />
                  <el-table-column prop="activeUsers" label="活跃用户" width="110" align="right" />
                </el-table>
              </details>
            </template>
          </section>

          
        </div>

        <section v-show="boardTab === 'models'" class="sk-card free-usage-card">
          <div class="card-head">
            <h2 class="card-title">平台免费模型用量</h2>
            <span class="card-sub">所有用户合计</span>
          </div>
          <div class="free-usage-grid">
            <div class="free-usage-item">
              <span class="free-usage-n">{{ usageNumber(freeUsage.todayRequests) }}</span>
              <span class="free-usage-k">今日请求</span>
            </div>
            <div class="free-usage-item">
              <span class="free-usage-n">{{ usageNumber(freeUsage.todayTokens) }}</span>
              <span class="free-usage-k">今日 Token</span>
            </div>
            <div class="free-usage-item">
              <span class="free-usage-n">{{ usageNumber(freeUsage.todayUsers) }}</span>
              <span class="free-usage-k">今日使用人数</span>
            </div>
            <div class="free-usage-item">
              <span class="free-usage-n">{{ usageNumber(freeUsage.totalRequests) }}</span>
              <span class="free-usage-k">累计请求</span>
            </div>
            <div class="free-usage-item">
              <span class="free-usage-n">{{ usageNumber(freeUsage.totalTokens) }}</span>
              <span class="free-usage-k">累计 Token</span>
            </div>
          </div>
          <!-- 额度按人发放：进度看「最高个人用量 / 个人上限」，平台合计在上面的数字里单列 -->
          <div class="quota-list">
            <div class="quota">
              <div class="quota-head">
                <span>最高个人请求额度</span>
                <span>{{ usageNumber(freeUsage.maxUserRequests) }} / {{ quotaText(freeUsage.dailyRequestLimit) }}</span>
              </div>
              <div v-if="freeUsage.maxUserRequests != null" class="quota-track">
                <div
                  class="quota-fill"
                  :class="quotaLevel(freeUsage.maxUserRequests, freeUsage.dailyRequestLimit)"
                  :style="{ width: quotaPct(freeUsage.maxUserRequests, freeUsage.dailyRequestLimit) + '%' }"
                />
              </div>
            </div>
            <div class="quota">
              <div class="quota-head">
                <span>最高个人 Token 额度</span>
                <span>{{ usageNumber(freeUsage.maxUserTokens) }} / {{ quotaText(freeUsage.dailyTokenLimit) }}</span>
              </div>
              <div v-if="freeUsage.maxUserTokens != null" class="quota-track">
                <div
                  class="quota-fill"
                  :class="quotaLevel(freeUsage.maxUserTokens, freeUsage.dailyTokenLimit)"
                  :style="{ width: quotaPct(freeUsage.maxUserTokens, freeUsage.dailyTokenLimit) + '%' }"
                />
              </div>
            </div>
          </div>
        </section>

        <div v-show="boardTab === 'operations'" class="dash-grid two">
          <section class="sk-card">
            <div class="card-head">
              <div>
                <h2 class="card-title">命令质量</h2>
                <p class="card-sub">只看实际执行并拿到退出码的命令</p>
              </div>
            </div>

            <div class="quality-grid">
              <div class="quality-col">
                <span class="quality-label">今日</span>
                <span class="quality-value">{{ commandQuality.today.successRate }}%</span>
                <span class="quality-sub">
                  {{ commandQuality.today.succeeded }} / {{ commandQuality.today.executed }} 成功
                </span>
                <span class="quality-sub">
                  平均 {{ fmtDuration(commandQuality.today.avgDurationMs) }}
                </span>
              </div>
              <div class="quality-col">
                <span class="quality-label">近 7 天</span>
                <span class="quality-value">{{ commandQuality.last7d.successRate }}%</span>
                <span class="quality-sub">
                  {{ commandQuality.last7d.succeeded }} / {{ commandQuality.last7d.executed }} 成功
                </span>
                <span class="quality-sub">
                  平均 {{ fmtDuration(commandQuality.last7d.avgDurationMs) }}
                </span>
              </div>
            </div>

            <div v-if="commandQuality.failedTop.length" class="mini-list">
              <div class="mini-head">失败最多</div>
              <div v-for="(f, i) in commandQuality.failedTop" :key="i" class="mini-row">
                <span class="mini-name" :title="f.command">{{ f.command }}</span>
                <span class="mini-val">{{ f.count }} 次</span>
              </div>
            </div>
            <div v-else class="card-empty">近 7 天暂无失败命令</div>
          </section>

          <section class="sk-card">
            <div class="card-head">
              <div>
                <h2 class="card-title">被拦截命令</h2>
                <p class="card-sub">近 7 天 · 不含操作者主动取消</p>
              </div>
            </div>
            <div class="platform-result-counts" aria-label="命令结果分布">
              <span v-for="part in donutSegments" :key="part.key">{{ part.label }} <b>{{ fmtNum(part.value) }}</b></span>
            </div>

            <div v-if="!blockedTop.length" class="card-empty">近 7 天暂无命令被拦截</div>
            <div v-else class="mini-list">
              <div v-for="(b, i) in blockedTop" :key="i" class="mini-row">
                <span class="mini-name" :title="b.command">{{ b.command }}</span>
                <span class="mini-val">{{ b.count }} 次</span>
                <span class="mini-time">{{ fmtRelative(b.lastAt) }}</span>
              </div>
            </div>
          </section>
        </div>

        <section v-show="boardTab === 'users'" class="sk-card table-card">
          <div class="card-head">
            <div>
              <h2 class="card-title">用户使用明细</h2>
              <p class="card-sub">{{ users.length }} 位用户</p>
            </div>
            <input v-model="userSearch" type="search" class="ao-search" placeholder="搜索账号或昵称…" aria-label="搜索用户" />
          </div>

          <el-table :data="filteredUsers" class="users-table" style="width: 100%" max-height="420" aria-label="用户使用明细" empty-text="暂无注册用户">
            <el-table-column label="用户" width="200">
              <template #default="{ row }">
                <div class="uname">{{ row.nickname || row.username }}</div>
                <div class="ulogin">{{ row.username }}</div>
              </template>
            </el-table-column>
            <el-table-column label="角色" min-width="120">
              <template #default="{ row }">
                <PanelStatus
                  :status="row.role === 'ADMIN' ? 'ok' : 'none'"
                  :label="row.role === 'ADMIN' ? '管理员' : '成员'"
                />
              </template>
            </el-table-column>
            <el-table-column label="状态" min-width="96">
              <template #default="{ row }">
                <PanelStatus
                  :status="row.status === 1 ? 'enabled' : 'disabled'"
                  :label="row.status === 1 ? '启用' : '已封禁'"
                />
              </template>
            </el-table-column>
            <el-table-column label="最后登录" min-width="116">
              <template #default="{ row }">
                <span :title="fmtFull(row.lastLoginAt)">{{ loginText(row.lastLoginAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="hostCount" label="主机数" min-width="84" align="right" />
            <el-table-column prop="sessionCount" label="会话数" min-width="84" align="right" />
            <el-table-column prop="roundCount" label="轮次" min-width="76" align="right" />
            <el-table-column prop="commandCount" label="命令数" min-width="84" align="right" />
            <el-table-column prop="deniedCount" label="拒绝数" min-width="84" align="right" />
            <el-table-column label="最后活动" min-width="116">
              <template #default="{ row }">
                <span :title="fmtFull(row.lastActivityAt)">{{ activityText(row.lastActivityAt) }}</span>
              </template>
            </el-table-column>
          </el-table>
        </section>

        <section v-show="boardTab === 'users'" class="sk-card">
          <div class="card-head">
            <div>
              <h2 class="card-title">最近动态</h2>
              <p class="card-sub">最近 10 条命令与账号操作</p>
            </div>
            <button type="button" class="card-link" @click="router.push({ name: 'audit' })">查看全部审计</button>
          </div>

          <div v-if="!recentActivity.length" class="card-empty">暂无动态</div>
          <div v-else class="activity-list">
            <button
              v-for="a in recentActivity"
              :key="a.auditId"
              class="activity-row"
              @click="openActivity(a)"
            >
              <span class="activity-result" :class="a.result.toLowerCase()">
                {{ resultLabel(a.result) }}
              </span>
              <span class="activity-operator">{{ a.operator }}</span>
              <span class="activity-host">{{ a.hostName || '—' }}</span>
              <span class="activity-cmd" :title="a.command">{{ a.command }}</span>
              <span class="activity-time">{{ fmtRelative(a.createdAt) }}</span>
            </button>
          </div>
        </section>

        <div v-show="boardTab === 'users'" class="dash-grid two">
          <section class="sk-card">
            <div class="card-head">
              <div>
                <h2 class="card-title">命令数前 5 位用户</h2>
                </div>
            </div>

            <div v-if="!topCommandUsers.length" class="card-empty">暂无命令数据</div>

            <div v-else class="bars">
              <div v-for="u in topCommandUsers" :key="u.id" class="bar-row">
                <span class="bar-name" :title="u.nickname || u.username">
                  {{ u.nickname || u.username }}
                </span>
                <div class="bar-track">
                  <div class="bar-fill" :style="{ width: barWidth(u.commandCount) }" />
                </div>
                <span class="bar-val">{{ fmtNum(u.commandCount) }}</span>
              </div>
            </div>
          </section>

          <section class="sk-card">
            <div class="card-head">
              <div>
                <h2 class="card-title">活跃用户前 5 位</h2>
                <p class="card-sub">按最后活动时间排序</p>
              </div>
              <button type="button" class="card-link" @click="router.push({ name: 'users' })">查看全部用户</button>
            </div>

            <div v-if="!topActiveUsers.length" class="card-empty">暂无活跃用户</div>

            <div v-else class="active-list">
              <div class="active-row" v-for="(u, i) in topActiveUsers" :key="u.id">
                <span class="rank" :class="{ top: i < 3 }">{{ i + 1 }}</span>
                <div class="active-main">
                  <span class="active-name">{{ u.nickname || u.username }}</span>
                  <span class="active-sub">
                    {{ u.sessionCount }} 会话 · {{ u.commandCount }} 命令
                  </span>
                </div>
                <span class="active-time">{{ activityText(u.lastActivityAt) }}</span>
              </div>
            </div>
          </section>
        </div>

      </template>
    </div>
  </div>
</template>

<style scoped>
.ao-search { width: 210px; height: 30px; padding: 0 10px; border: 1px solid var(--border-strong); border-radius: 6px; background: var(--bg-input); color: var(--text); font: inherit; font-size: 12.5px; }
.ao-search:focus { outline: none; border-color: var(--accent); }

.platform-board .board-body { gap: 12px; }
.head-date { color: var(--text-muted); font-size: 12.5px; white-space: nowrap; padding: 2px 9px; border-radius: 999px; background: var(--bg-card); border: 1px solid var(--border); }
.head-date span { margin-left: 6px; color: var(--text-faint); font-size: 11.5px; }
.platform-board .sk-card { padding: 18px 20px; border-radius: var(--r-md); }
.platform-board .stat { padding: 16px; gap: 8px; border-radius: var(--r-md); transition: border-color 150ms ease, transform 160ms ease; }
.platform-board .stat:hover { border-color: var(--accent-border); transform: translateY(-2px); }
.platform-board :deep(.stat .n) { font-size: 26px; font-weight: 650; letter-spacing: 0; }
.platform-board :deep(.stat .k) { font-size: 13px; letter-spacing: 0; }
.platform-board :deep(.el-table th.el-table__cell) { font-size: 13.5px; font-weight: 500; height: 42px; color: var(--text-muted); }
.platform-board :deep(.el-table td.el-table__cell) { height: 50px; font-size: 13.5px; }
.table-card .card-head > div { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; }
.table-card .card-sub { margin: 0; }
.chart-card { display: flex; flex-direction: column; }
.chart-card > .donut-wrap { flex: 1; }

.stat-row {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  gap: 12px;
}

/* 六个指标统一中性：颜色只留给语义，数字才是主角 */
/* ---- 平台免费模型用量 ---- */
.free-usage-card .card-head {
  align-items: center;
  margin-bottom: 0;
}

.free-usage-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px;
  margin-top: 12px;
}

.free-usage-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: var(--bg-subtle);
}

.free-usage-n {
  font-size: 24px;
  font-weight: 700;
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
  line-height: 1.15;
  color: var(--text);
}

.free-usage-k {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

/* ---- 问候横幅 ---- */
/* ---- 图表网格 ---- */
.dash-grid {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(280px, 1fr);
  gap: 12px;
}

.dash-grid.two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.card-title {
  margin: 0;
  position: relative;
  padding-left: 13px;
  font-size: 16px;
  font-weight: 500;
  letter-spacing: 0;
  color: var(--text);
}
.card-title::before {
  content: '';
  position: absolute;
  left: 0;
  top: 50%;
  width: 4px;
  height: 14px;
  margin-top: -7px;
  border-radius: 2px;
  background: var(--accent);
}

.card-sub {
  margin: 4px 0 0;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.card-tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.seg {
  display: inline-flex;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  overflow: hidden;
  background: var(--bg-input);
}

.seg button {
  height: 32px;
  padding: 0 12px;
  border: 0;
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: 14px;
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out),
    color var(--dur-fast) var(--ease-out);
}

.seg button + button {
  border-left: 1px solid var(--border);
}

.seg button:hover {
  background: var(--bg-hover);
}

.seg button.on {
  background: var(--accent);
  color: var(--bg-card);
  font-weight: 400;
}

.card-link {
  padding: 0;
  border: 0;
  background: transparent;
  font-family: inherit;
  font-size: 14px;
  color: var(--accent);
  cursor: pointer;
  white-space: nowrap;
}

.card-link:hover {
  text-decoration: underline;
}

.card-empty {
  padding: 40px 12px;
  text-align: center;
  color: var(--text-faint);
  font-size: var(--fs-sm);
}

/* ---- 趋势图 ---- */
.chart-wrap {
  position: relative;
}

.trend-svg {
  display: block;
  width: 100%;
  height: auto;
  overflow: visible;
}

.chart-tip {
  position: absolute;
  z-index: 2;
  pointer-events: none;
  padding: 8px 10px;
  background: var(--bg-input);
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  box-shadow: 0 8px 24px rgb(var(--shadow-color) / 0.12);
  white-space: nowrap;
}

.chart-tip.above {
  transform: translate(-50%, calc(-100% - 10px));
}

.chart-tip.below {
  transform: translate(-50%, 12px);
}

.tip-date {
  margin-bottom: 5px;
  font-size: 12.5px;
  color: var(--text-faint);
}

.tip-row {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-xs);
  line-height: 1.7;
  color: var(--text-muted);
}

.tip-row.active {
  color: var(--text);
  font-weight: 600;
}

.tip-row b {
  margin-left: auto;
  padding-left: 14px;
  font-family: var(--font-mono);
  color: var(--text);
}

.tip-dot {
  width: 7px;
  height: 7px;
  flex: none;
  border-radius: 50%;
}

/* ---- 数据表 ---- */
.data-table {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--border);
}

.data-table summary {
  font-size: var(--fs-xs);
  color: var(--text-faint);
  cursor: pointer;
  user-select: none;
}

.data-table summary:hover {
  color: var(--text);
}

.data-table table {
  width: 100%;
  margin-top: 8px;
  border-collapse: collapse;
  font-size: var(--fs-xs);
}

.data-table th,
.data-table td {
  padding: 6px 8px;
  text-align: left;
  border-bottom: 1px solid var(--border);
}

.data-table th {
  background: var(--bg-subtle);
  color: var(--text-faint);
  font-weight: 600;
  white-space: nowrap;
}

.data-table td {
  color: var(--text-muted);
}

.data-table tr:last-child td {
  border-bottom: 0;
}

.data-table .num {
  text-align: right;
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}

/* ---- 环形图 ---- */
.donut-wrap {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 18px;
  flex-wrap: wrap;
  padding: 2px 0;
}

.donut {
  width: 200px;
  height: 200px;
  flex: none;
}

.donut-total {
  font-size: 26px;
  font-weight: 600;
  font-family: var(--font-mono);
  fill: var(--text);
}

.donut-label {
  font-size: 12.5px;
  fill: var(--text-faint);
}

.donut-legend {
  flex: 1;
  min-width: 150px;
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.donut-legend li {
  display: grid;
  grid-template-columns: auto 1fr auto auto;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-xs);
}

.dot {
  width: 8px;
  height: 8px;
  flex: none;
  border-radius: 50%;
}

.lg-label {
  color: var(--text-muted);
}

.lg-val {
  color: var(--text);
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}

.lg-pct {
  width: 38px;
  text-align: right;
  color: var(--text-faint);
  font-family: var(--font-mono);
}

/* ---- 条形图 ---- */
.bars {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.bar-row {
  display: grid;
  grid-template-columns: minmax(64px, 110px) 1fr 52px;
  align-items: center;
  gap: 10px;
}

.bar-name {
  font-size: var(--fs-xs);
  color: var(--text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.bar-track {
  height: 8px;
  border-radius: 4px;
  background: var(--bg-subtle);
  overflow: hidden;
}

.bar-fill {
  height: 100%;
  background: var(--accent);
  border-radius: 0 4px 4px 0;
}

.bar-val {
  text-align: right;
  font-size: var(--fs-xs);
  font-family: var(--font-mono);
  color: var(--text-muted);
}

/* ---- 活跃用户列表 ---- */
.active-list {
  display: flex;
  flex-direction: column;
}

.active-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 0;
  border-bottom: 1px solid var(--border);
}

.active-row:last-child {
  border-bottom: 0;
}

.rank {
  width: 22px;
  height: 22px;
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  background: var(--bg-subtle);
  color: var(--text-faint);
  font-size: 12.5px;
  font-weight: 600;
  font-family: var(--font-mono);
}

.rank.top {
  background: var(--accent-soft);
  color: var(--accent);
}

.active-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.active-name {
  font-size: var(--fs-sm);
  font-weight: 500;
  color: var(--text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.active-sub {
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.active-time {
  flex: none;
  font-size: var(--fs-xs);
  color: var(--text-faint);
  white-space: nowrap;
}

/* ---- 提示与表格 ---- */
.notice {
  padding: 12px 16px;
  background: var(--danger-soft);
  border: 1px solid var(--danger-border);
  border-radius: var(--r-md);
  font-size: var(--fs-sm);
  color: var(--danger);
}

/* 表格卡片：标题区自留白，表格通到卡片边缘 */
.table-card {
  padding: 0;
  overflow: hidden;
}

.table-card .card-head {
  padding: 20px 24px 14px;
  margin-bottom: 0;
}

.uname {
  font-weight: var(--fw-strong);
  color: var(--text);
}

.ulogin {
  font-size: var(--fs-xs);
  color: var(--text-faint);
  font-family: var(--font-mono);
  margin-top: 2px;
}

.time {
  font-size: var(--fs-xs);
  color: var(--text-faint);
  white-space: nowrap;
}

.empty {
  padding: 24px 12px;
  text-align: center;
  color: var(--text-faint);
  font-size: var(--fs-xs);
}

/* ---- 风险提示条 ---- */
.risk-strip {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 16px;
}

.risk-item {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 16px 12px 18px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-subtle);
  overflow: hidden;
  cursor: default;
}

.risk-item[role='button'] {
  cursor: pointer;
}

.risk-item[role='button']:hover {
  border-color: var(--border-strong);
}

.risk-item.warning {
  border-color: var(--warn-border);
  background: var(--warn-soft);
}

.risk-item.danger {
  border-color: var(--danger-border);
  background: var(--danger-soft);
}

.risk-dot {
  position: absolute;
  left: 0;
  top: 10px;
  bottom: 10px;
  width: 3px;
  height: auto;
  border-radius: 0 3px 3px 0;
  background: var(--success);
}

.risk-item.warning .risk-dot { background: var(--warn); }
.risk-item.danger .risk-dot { background: var(--danger); }

.risk-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.risk-title {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text);
}

.risk-detail {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.risk-arrow {
  flex: none;
  color: var(--text-faint);
}

/* ---- 额度进度 ---- */
.quota-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin-top: 12px;
}

.quota-head {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.quota-track {
  height: 8px;
  border-radius: 4px;
  background: var(--bg-subtle);
  overflow: hidden;
}

.quota-fill {
  height: 100%;
  border-radius: 0 4px 4px 0;
  background: var(--success);
  transition: width var(--dur-base) var(--ease-out);
}

.quota-fill.warn { background: var(--warn); }
.quota-fill.danger { background: var(--danger); }

/* ---- 命令质量 ---- */
.quality-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.quality-col {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 14px 16px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-subtle);
}

.quality-label {
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.quality-value {
  font-size: 26px;
  font-weight: 600;
  font-family: var(--font-mono);
  color: var(--text);
}

.quality-sub {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.mini-list {
  margin-top: 14px;
  display: flex;
  flex-direction: column;
}

.mini-head {
  margin-bottom: 6px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.mini-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto auto;
  align-items: center;
  gap: 10px;
  padding: 7px 0;
  border-bottom: 1px solid var(--border);
  font-size: var(--fs-xs);
}

.mini-row:last-child { border-bottom: 0; }

.mini-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text);
  font-family: var(--font-mono);
}

.mini-val {
  color: var(--text-muted);
  font-family: var(--font-mono);
}

.mini-time {
  color: var(--text-faint);
  white-space: nowrap;
}

/* ---- 最近动态 ---- */
.activity-list {
  display: flex;
  flex-direction: column;
}

.activity-row {
  display: grid;
  grid-template-columns: 76px 90px 90px minmax(0, 1fr) 72px;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 9px 4px;
  border: 0;
  border-bottom: 1px solid var(--border);
  background: transparent;
  font: inherit;
  text-align: left;
  cursor: pointer;
}

.activity-row:last-child { border-bottom: 0; }
.activity-row:hover { background: var(--bg-hover); }

.activity-result {
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--text-muted);
}

.activity-result.success { color: var(--success); }
.activity-result.failed,
.activity-result.blocked { color: var(--danger); }
.activity-result.operator_rejected { color: var(--warn); }

.activity-operator,
.activity-host {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.activity-cmd {
  font-size: var(--fs-xs);
  font-family: var(--font-mono);
  color: var(--text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.activity-time {
  font-size: var(--fs-xs);
  color: var(--text-faint);
  text-align: right;
  white-space: nowrap;
}

/* ---- 响应式 ---- */
@media (max-width: 1100px) {
  .stat-row { grid-template-columns: repeat(3, minmax(0, 1fr)); }

  .free-usage-grid { grid-template-columns: repeat(3, minmax(0, 1fr)); }

  .dash-grid,
  .dash-grid.two { grid-template-columns: minmax(0, 1fr); }
}

.platform-key-figures { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:12px; }
.platform-key-figures > div { display:grid; gap:6px; padding:15px; border:1px solid var(--card-border); border-radius:var(--r-md); background:var(--bg-card); box-shadow:var(--shadow-card); }
.platform-key-figures span,.platform-key-figures small { color:var(--text-muted); }
.platform-key-figures strong { font:650 22px var(--font-mono); }
.platform-board .dash-grid:not(.two){grid-template-columns:minmax(0,1fr)}
.platform-board .chart-wrap { height:185px; }
.platform-board .chart-wrap svg { height:100%;width:100%; }
.platform-result-counts { display:flex;flex-wrap:wrap;gap:6px; }
.platform-result-counts span { background:var(--bg-subtle);border-radius:var(--r-sm);padding:4px 7px; }
@media (max-width: 760px) {
  .platform-key-figures { grid-template-columns: minmax(0, 1fr); }
  .stat-row,
  .free-usage-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}

</style>

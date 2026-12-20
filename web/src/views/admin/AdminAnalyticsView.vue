<script setup lang="ts">
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import ResourceHeading from "@/components/panel/ResourceHeading.vue"
import { fmtNum } from '@/utils/format'
import { toErrorText } from '@/api/http'
import { computed, onMounted, ref } from 'vue'
import {
  getAdminAnalytics,
  type AdminAnalytics,
} from '@/api/admin'
import EmptyState from '@/components/EmptyState.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'

const loading = ref(true)
let requestVersion = 0
const error = ref('')
const data = ref<AdminAnalytics | null>(null)
const days = ref<7 | 30>(7)

async function load() {
  const version = ++requestVersion
  loading.value = true
  error.value = ''
  try {
    const r = await getAdminAnalytics(days.value)
    if (version !== requestVersion) return
    if (r.code === 0) {
      data.value = r.data
    } else if (r.code === 403) {
      error.value = '只有管理员可以查看运营分析'
    } else {
      error.value = r.message || '加载运营分析失败'
    }
  } catch (e) {
    if (version !== requestVersion) return
    error.value = toErrorText(e, '加载运营分析失败')
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

function switchDays(d: 7 | 30) {
  if (days.value === d) return
  days.value = d
  load()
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

/* ---------------- 趋势图 ---------------- */

const SVG_W = 760
const SVG_H = 240
const PAD = { l: 48, r: 16, t: 16, b: 30 }
const PLOT_W = SVG_W - PAD.l - PAD.r
const PLOT_H = SVG_H - PAD.t - PAD.b

const metric = ref<'requests' | 'tokens'>('requests')

const METRIC_LABELS = { requests: '请求数', tokens: 'Token' } as const
const metricLabel = computed(() => METRIC_LABELS[metric.value])

const trend = computed(() => data.value?.usageTrend || [])

const scaledMax = computed(() => {
  const max = trend.value.reduce((m, p) => Math.max(m, p[metric.value]), 0)
  return Math.max(4, Math.ceil(max / 4) * 4)
})

function xAt(index: number, n: number): number {
  return n <= 1 ? PAD.l + PLOT_W / 2 : PAD.l + (index / (n - 1)) * PLOT_W
}

const points = computed(() => {
  const rows = trend.value
  const n = rows.length
  return rows.map((p, i) => ({
    x: xAt(i, n),
    y: PAD.t + PLOT_H * (1 - p[metric.value] / scaledMax.value),
    p,
  }))
})

const linePath = computed(() =>
  points.value
    .map((p, i) => `${i === 0 ? 'M' : 'L'}${p.x.toFixed(1)} ${p.y.toFixed(1)}`)
    .join(' ')
)

const areaPath = computed(() => {
  const pts = points.value
  if (!pts.length) return ''
  const base = PAD.t + PLOT_H
  const first = pts[0]
  const last = pts[pts.length - 1]
  return `M${first.x.toFixed(1)} ${base} ${pts
    .map((p) => `L${p.x.toFixed(1)} ${p.y.toFixed(1)}`)
    .join(' ')} L${last.x.toFixed(1)} ${base} Z`
})

const gridLines = computed(() =>
  Array.from({ length: 5 }, (_, i) => ({
    value: (scaledMax.value / 4) * i,
    y: PAD.t + PLOT_H * (1 - i / 4),
  }))
)

const xLabels = computed(() => {
  const rows = trend.value
  const n = rows.length
  if (!n) return []
  const step = Math.max(1, Math.ceil(n / 6))
  return rows
    .map((p, i) => ({ p, i }))
    .filter(({ i }) => i % step === 0 || i === n - 1)
    .map(({ p, i }) => ({ x: xAt(i, n), label: p.date.slice(5) }))
})

const lastPoint = computed(() => {
  const pts = points.value
  return pts.length ? pts[pts.length - 1] : null
})

const activeColor = computed(() => (metric.value === 'requests' ? 'var(--accent)' : 'var(--violet-600)'))

/* ---------------- 漏斗与模型 ---------------- */

const funnelSteps = computed(() => {
  const f = data.value?.funnel
  if (!f) return []
  const raw = [
    { label: '注册', value: f.registered },
    { label: '添加主机', value: f.withHost },
    { label: '发起诊断', value: f.withSession },
    { label: '近 7 天活跃', value: f.active7d },
  ]
  const max = Math.max(1, f.registered)
  return raw.map(s => ({
    ...s,
    width: Math.round((s.value / max) * 100),
    rate: Math.round((s.value / max) * 100),
  }))
})

const modelMax = computed(() =>
  Math.max(1, ...(data.value?.modelDistribution || []).map((m) => m.sessions))
)

onMounted(load)
</script>

<template>
  <div class="sk-page">
    <RefreshProgress :pending="loading && !!data" />
    <div class="sk-body" :aria-busy="loading">
      <ResourceHeading title="运营分析">
        <template #badge>
              <span class="aa-range-pill">近 {{ days }} 天</span></template>
        <template #meta>平台免费模型用量趋势、用户使用分布与模型偏好分布（Token 仅统计平台免费模型）</template>
        <template #actions>
        <div class="head-actions">
          <div class="seg" role="group" aria-label="选择范围">
            <button :class="{ on: days === 7 }" @click="switchDays(7)">近 7 天</button>
            <button :class="{ on: days === 30 }" @click="switchDays(30)">近 30 天</button>
          </div>
          <button class="sk-btn sk-btn-primary" @click="load">刷新</button>
        </div></template>
      </ResourceHeading>

      <PanelState v-if="loading && !data" kind="loading" title="正在读取数据…" />
      <PanelState v-else-if="error" kind="error" title="运营分析读取失败" :message="error" @retry="load" />

      <template v-else-if="data">
        <div class="aa-kpi-strip">
          <div class="aa-kpi is-blue">
            <span>今日模型请求</span>
            <strong>{{ fmtNum(data.quota.todayRequests) }}</strong>
            <small>平台免费模型合计</small>
          </div>
          <div class="aa-kpi is-violet">
            <span>今日 Token 消耗</span>
            <strong>{{ fmtNum(data.quota.todayTokens) }}</strong>
            <small>单人上限 {{ data.quota.dailyTokens > 0 ? fmtNum(data.quota.dailyTokens) : '不限' }}</small>
          </div>
          <div class="aa-kpi">
            <span>累计诊断会话</span>
            <strong>{{ fmtNum(data.sessionDepth.sessionCount) }}</strong>
            <small>共 {{ fmtNum(data.sessionDepth.roundCount) }} 轮对话</small>
          </div>
          <div class="aa-kpi is-ok">
            <span>平均会话深度</span>
            <strong>{{ data.sessionDepth.avgRounds }}</strong>
            <small>平均轮次 / 会话</small>
          </div>
        </div>
        <!-- 额度 -->
        <PanelCard title="免费模型额度" hint="今日用量与平台设置的上限">
          <p class="quota-note">以下进度按今日单个账号的最高用量与单人额度计算。</p>
          <div class="quota-grid">
            <div class="quota-item">
              <div class="quota-head">
                <span>今日请求</span>
                <span>{{ data.quota.maxUserRequests == null ? '未统计' : fmtNum(data.quota.maxUserRequests) }} / {{ data.quota.dailyRequests > 0 ? fmtNum(data.quota.dailyRequests) : '未设上限' }}</span>
              </div>
              <div class="quota-track">
                <div class="quota-fill"
                  :class="quotaLevel(data.quota.maxUserRequests ?? 0, data.quota.dailyRequests)"
                  :style="{ width: quotaPct(data.quota.maxUserRequests ?? 0, data.quota.dailyRequests) + '%' }" />
              </div>
            </div>

            <div class="quota-item">
              <div class="quota-head">
                <span>今日 Token</span>
                <span>{{ data.quota.maxUserTokens == null ? '未统计' : fmtNum(data.quota.maxUserTokens) }} / {{ data.quota.dailyTokens > 0 ? fmtNum(data.quota.dailyTokens) : '未设上限' }}</span>
              </div>
              <div class="quota-track">
                <div class="quota-fill"
                  :class="quotaLevel(data.quota.maxUserTokens ?? 0, data.quota.dailyTokens)"
                  :style="{ width: quotaPct(data.quota.maxUserTokens ?? 0, data.quota.dailyTokens) + '%' }" />
              </div>
            </div>

            <div class="quota-item single">
              <div class="quota-head">
                <span>每分钟限速</span>
                <span>{{ data.quota.ratePerMinute > 0 ? data.quota.ratePerMinute + ' 次/分钟' : '未限制' }}</span>
              </div>
              <p class="quota-note">限速为瞬时统计值，不以进度条展示。</p>
            </div>
          </div>
        </PanelCard>

        <!-- 趋势 + 深度 -->
        <div class="dash-grid">
          <PanelCard title="用量趋势" :hint="`近 ${data.days} 天 · ${metricLabel}`">
            <template #actions>
              <div class="seg" role="group" aria-label="选择指标">
                <button :class="{ on: metric === 'requests' }" @click="metric = 'requests'">请求</button>
                <button :class="{ on: metric === 'tokens' }" @click="metric = 'tokens'">Token</button>
              </div>
            </template>

            <EmptyState v-if="!trend.length" compact title="暂无用量数据" sub="产生模型调用记录后将在此展示用量趋势。" />
            <svg v-else class="trend-svg" :viewBox="`0 0 ${SVG_W} ${SVG_H}`"
              role="img" :aria-label="`近 ${data.days} 天${metricLabel}趋势`">
              <defs>
                <linearGradient id="analyticsFill" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0%" :stop-color="activeColor" stop-opacity="0.18" />
                  <stop offset="100%" :stop-color="activeColor" stop-opacity="0.02" />
                </linearGradient>
              </defs>

              <line v-for="g in gridLines" :key="'l' + g.value"
                :x1="PAD.l" :x2="SVG_W - PAD.r" :y1="g.y" :y2="g.y"
                stroke="var(--border-faint)" stroke-width="1" />
              <text v-for="g in gridLines" :key="'t' + g.value"
                :x="PAD.l - 8" :y="g.y" text-anchor="end" dominant-baseline="middle"
                fill="var(--text-faint)" font-size="12">{{ g.value }}</text>

              <path :d="areaPath" fill="url(#analyticsFill)" />
              <path :d="linePath" fill="none" :stroke="activeColor" stroke-width="2"
                stroke-linecap="round" stroke-linejoin="round" />

              <text v-for="l in xLabels" :key="'x' + l.x" :x="l.x"
                :y="PAD.t + PLOT_H + 20" text-anchor="middle"
                fill="var(--text-faint)" font-size="12">{{ l.label }}</text>

              <template v-if="lastPoint">
                <circle :cx="lastPoint.x" :cy="lastPoint.y" r="4" :fill="activeColor"
                  stroke="var(--bg-input)" stroke-width="2" />
                <text :x="lastPoint.x - 10" :y="Math.max(PAD.t + 12, lastPoint.y - 10)"
                  text-anchor="end" fill="var(--text)" font-size="12" font-weight="600"
                  font-family="var(--font-sans)">{{ lastPoint.p[metric] }}</text>
              </template>
            </svg>
          </PanelCard>

          <PanelCard title="会话深度" hint="全部历史会话">
            <div class="depth-grid">
              <div class="depth-item">
                <span class="depth-n">{{ fmtNum(data.sessionDepth.sessionCount) }}</span>
                <span class="depth-k">诊断会话</span>
              </div>
              <div class="depth-item">
                <span class="depth-n">{{ fmtNum(data.sessionDepth.roundCount) }}</span>
                <span class="depth-k">会话轮次</span>
              </div>
              <div class="depth-item">
                <span class="depth-n">{{ data.sessionDepth.avgRounds }}</span>
                <span class="depth-k">平均轮次/会话</span>
              </div>
            </div>
          </PanelCard>
        </div>

        <!-- 漏斗 + 模型 -->
        <div class="dash-grid two">
          <PanelCard
            title="用户使用分布"
            hint="用于定位用户在注册至持续使用流程中的流失环节"
          >
            <div class="funnel">
              <div v-for="s in funnelSteps" :key="s.label" class="funnel-row">
                <span class="funnel-label">{{ s.label }}</span>
                <div class="funnel-track">
                  <div class="funnel-fill" :style="{ width: s.width + '%' }" />
                </div>
                <span class="funnel-val">{{ fmtNum(s.value) }}</span>
                <span class="funnel-rate">{{ s.rate }}%</span>
              </div>
            </div>
            <p class="funnel-note">各项分别占注册账号的比例，账号可同时计入多项。</p>
          </PanelCard>

          <PanelCard title="模型使用分布" hint="按历史会话使用的模型统计">
            <EmptyState
              v-if="!data.modelDistribution.length"
              compact
              title="暂无会话记录"
              sub="有会话后，这里会显示各模型的使用占比。"
            />
            <div v-else class="model-list">
              <div v-for="m in data.modelDistribution" :key="m.model" class="model-row">
                <span class="model-name" :title="m.model">{{ m.model }}</span>
                <div class="model-track">
                  <div class="model-fill" :style="{ width: (m.sessions / modelMax) * 100 + '%' }" />
                </div>
                <span class="model-val">{{ fmtNum(m.sessions) }}</span>
              </div>
            </div>
          </PanelCard>
        </div>

        <!-- 用户排行 -->
        <PanelCard
          title="用户用量排行"
          :hint="`近 ${data.days} 天 · 按 Token 消耗降序，最多 20 人`"
          flush
        >
          <PanelState
            v-if="!data.userUsageTop.length"
            kind="empty"
            :title="`近 ${data.days} 天暂无调用记录`"
            message="平台免费模型被用户调用后，排行会出现在这里。"
          />
          <el-table v-else :data="data.userUsageTop" style="width: 100%">
            <el-table-column label="排名" width="70">
              <template #default="{ $index }"><span class="rank">{{ $index + 1 }}</span></template>
            </el-table-column>
            <el-table-column label="用户" min-width="180">
              <template #default="{ row }">
                <div class="uname">{{ row.nickname || row.username }}</div>
                <div class="ulogin">{{ row.username }}</div>
              </template>
            </el-table-column>
            <el-table-column label="请求数" width="110" align="right">
              <template #default="{ row }"><span class="num">{{ fmtNum(row.requests) }}</span></template>
            </el-table-column>
            <el-table-column label="Token" width="130" align="right">
              <template #default="{ row }"><span class="num">{{ fmtNum(row.tokens) }}</span></template>
            </el-table-column>
            <el-table-column label="日均 Token" width="140" align="right">
              <template #default="{ row }"><span class="num">{{ fmtNum(row.avgDailyTokens) }}</span></template>
            </el-table-column>
          </el-table>
        </PanelCard>
      </template>
    </div>
  </div>
</template>

<style scoped>
.aa-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding: 16px 20px;
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: linear-gradient(120deg, color-mix(in srgb, var(--accent-soft) 55%, var(--bg-card)) 0%, var(--bg-card) 60%);
  box-shadow: var(--shadow-card);
}
.aa-hero-left { display: flex; align-items: center; gap: 14px; min-width: 0; }
.aa-hero-ico {
  width: 44px;
  height: 44px;
  flex: none;
  border-radius: 11px;
  background: linear-gradient(135deg, var(--accent) 0%, #3b82f6 100%);
  color: #fff;
  display: grid;
  place-items: center;
  box-shadow: 0 6px 14px rgb(0 94 235 / 0.22);
}
.aa-hero-title { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.aa-hero-title h1 { margin: 0; font-size: 18px; font-weight: 650; color: var(--text); }
.aa-hero-left p { margin: 4px 0 0; font-size: 12.5px; color: var(--text-muted); }
.aa-range-pill { padding: 2px 9px; border-radius: 999px; background: var(--bg-card); border: 1px solid var(--accent-border); color: var(--accent); font-size: 12px; font-weight: 500; }

.aa-kpi-strip { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.aa-kpi { display: flex; flex-direction: column; gap: 4px; padding: 14px 16px; border: 1px solid var(--card-border); border-radius: var(--r-md); background: var(--bg-card); box-shadow: var(--shadow-card); }
.aa-kpi span { font-size: 12.5px; color: var(--text-muted); }
.aa-kpi strong { font: 700 24px/1.15 var(--font-mono); color: var(--text); font-variant-numeric: tabular-nums; }
.aa-kpi.is-blue strong { color: var(--accent); }
.aa-kpi.is-violet strong { color: #7c3aed; }
.aa-kpi.is-ok strong { color: var(--success); }
.aa-kpi small { font-size: 11.5px; color: var(--text-faint); }

.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: none;
}

/* 分段切换（近 7 / 30 天、请求 / Token）：按钮组 */
.seg {
  display: inline-flex;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  overflow: hidden;
  background: var(--bg-input);
}

.seg button {
  height: 28px;
  padding: 0 11px;
  border: 0;
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
}

.seg button + button {
  border-left: 1px solid var(--border);
}

.seg button:hover { background: var(--bg-hover); }

.seg button.on {
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}

/* 额度 */
.quota-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.quota-item {
  padding: 16px 18px;
  border: 1px solid var(--border-faint);
  border-radius: var(--r-md);
  background: var(--bg-inset);
}

.quota-head {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.quota-track {
  height: 6px;
  border-radius: 3px;
  background: var(--border-faint);
  overflow: hidden;
}

.quota-fill {
  height: 100%;
  border-radius: 3px;
  background: var(--success);
  transition: width var(--dur-base) var(--ease-out);
}

.quota-fill.warn { background: var(--warn); }
.quota-fill.danger { background: var(--danger); }

.quota-item.single .quota-head { margin-bottom: 0; }

.quota-note {
  margin: 6px 0 0;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

/* 网格 */
.dash-grid {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(240px, 1fr);
  gap: 16px;
}

.dash-grid.two {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

/* 趋势图本身不改，只让它撑满卡片宽度 */
.trend-svg {
  display: block;
  width: 100%;
  height: auto;
  overflow: visible;
}

.depth-grid {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.depth-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 14px 16px;
  border: 1px solid var(--border-faint);
  border-radius: var(--r-md);
  background: var(--bg-inset);
}

.depth-n {
  font-size: 30px;
  font-weight: var(--fw-num);
  font-family: var(--font-sans);
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
  line-height: 1.15;
  color: var(--text);
}

.depth-k {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

/* 漏斗 */
.funnel {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.funnel-row {
  display: grid;
  grid-template-columns: 90px minmax(0, 1fr) 60px 52px;
  align-items: center;
  gap: 10px;
}

.funnel-label {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.funnel-track {
  height: 8px;
  border-radius: 4px;
  background: var(--bg-inset);
  overflow: hidden;
}

.funnel-fill {
  height: 100%;
  border-radius: 4px;
  background: var(--accent);
  opacity: 0.9;
}

.funnel-val {
  text-align: right;
  font-size: var(--fs-xs);
  font-family: var(--font-mono);
  color: var(--text);
}

.funnel-rate {
  text-align: right;
  font-size: var(--fs-xs);
  font-family: var(--font-mono);
  color: var(--text-faint);
}

.funnel-note {
  margin: 12px 0 0;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

/* 模型 */
.model-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.model-row {
  display: grid;
  grid-template-columns: minmax(80px, 150px) minmax(0, 1fr) 52px;
  align-items: center;
  gap: 10px;
}

.model-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: var(--fs-xs);
  font-family: var(--font-mono);
  color: var(--text);
}

.model-track {
  height: 6px;
  border-radius: 3px;
  background: var(--bg-inset);
  overflow: hidden;
}

.model-fill {
  height: 100%;
  border-radius: 3px;
  background: var(--accent);
}

.model-val {
  text-align: right;
  font-size: var(--fs-xs);
  font-family: var(--font-mono);
  color: var(--text-muted);
}

/* 排行表格里的数字列 */
.num {
  font-family: var(--font-mono);
  font-variant-numeric: tabular-nums;
}

.rank {
  font-family: var(--font-mono);
  color: var(--text-faint);
}

.uname {
  font-weight: 600;
  color: var(--text);
}

.ulogin {
  margin-top: 2px;
  font-size: var(--fs-xs);
  font-family: var(--font-mono);
  color: var(--text-faint);
}

@media (max-width: 1100px) {
  .quota-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .dash-grid,
  .dash-grid.two { grid-template-columns: minmax(0, 1fr); }
}
</style>

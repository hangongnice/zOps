<script setup lang="ts">
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import ResourceHeading from "@/components/panel/ResourceHeading.vue"
import { fmtRelative as fmtRelativeAt } from '@/utils/format'
import { toErrorText } from '@/api/http'
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  getAdminSecurity,
  getAuditChainStatus,
  getGuardCorpus,
  getSecurityAlerts,
  type AdminSecurityAccount,
  type AdminSecurityOverview,
  type AuditChainStatus,
  type GuardCorpusReport,
  type SecurityAlertItem,
} from '@/api/admin'
import EmptyState from '@/components/EmptyState.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'

const router = useRouter()

const loading = ref(true)
let requestVersion = 0
const error = ref('')
const data = ref<AdminSecurityOverview | null>(null)

async function load() {
  const version = ++requestVersion
  loading.value = true
  error.value = ''
  try {
    const r = await getAdminSecurity()
    if (version !== requestVersion) return
    if (r.code === 0) {
      data.value = r.data
    } else if (r.code === 403) {
      error.value = '只有管理员可以查看安全中心。'
    } else {
      error.value = r.message || '加载安全中心失败'
    }
  } catch (e) {
    if (version !== requestVersion) return
    error.value = toErrorText(e, '加载安全中心失败')
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

const scoreTone = computed(() => {
  const s = data.value ? data.value.score : 0
  if (s >= 90) return 'good'
  if (s >= 70) return 'fair'
  if (s >= 50) return 'warn'
  return 'bad'
})

function short(list: AdminSecurityAccount[]): AdminSecurityAccount[] {
  return list.slice(0, 5)
}

const fmtRelative = (s: string | null) =>
  fmtRelativeAt(s, { nullText: '从未登录', invalidText: '—' })

function go(route: string | null) {
  if (route) router.push(route === 'settings' ? {name:route, query:{section:'execution'}} : {name:route})
}

// ---------------- 安全规则验证 ----------------
const corpus = ref<GuardCorpusReport | null>(null)
const corpusLoading = ref(false)
const corpusError = ref('')
const corpusFilter = ref<'all' | 'failed'>('all')

const corpusRows = computed(() => {
  if (!corpus.value) return []
  return corpusFilter.value === 'failed'
    ? corpus.value.rows.filter((r) => !r.pass)
    : corpus.value.rows
})

async function runCorpus() {
  corpusLoading.value = true
  corpusError.value = ''
  try {
    const r = await getGuardCorpus()
    if (r.code === 0) {
      corpus.value = r.data
    } else {
      corpusError.value = r.message || '语料回归失败'
    }
  } catch (e) {
    corpusError.value = toErrorText(e, '语料回归失败')
  } finally {
    corpusLoading.value = false
  }
}

// ---------------- 安全告警 ----------------
const alerts = ref<SecurityAlertItem[]>([])

const alertsError = ref('')
const chainError = ref('')
const checkedAt = ref('')
async function loadAlerts() {
  alertsError.value = ''
  try {
    const r = await getSecurityAlerts()
    if (r.code !== 0) throw new Error(r.message)
    alerts.value = r.data || []
  } catch {
    alertsError.value = '本次未能读取安全告警，已保留上次结果。' 
    // 告警加载失败不影响安全中心主内容
  }
}

// ---------------- 审计哈希链 ----------------
const chain = ref<AuditChainStatus | null>(null)
const chainLoading = ref(false)

async function loadChain() {
  if (chainLoading.value) return
  chainLoading.value = true
  chainError.value = ''
  chain.value = null
  try {
    const r = await getAuditChainStatus()
    if (r.code === 0) {
      chain.value = r.data
      checkedAt.value = new Date().toLocaleString('zh-CN')
    } else throw new Error(r.message)
  } catch {
    chainError.value = '本次校验未完成，请重试。' 
    // 校验失败只影响这张卡片
  } finally {
    chainLoading.value = false
  }
}

// ---------------- 页内页签 ----------------
/**
 * 三块是三种节奏：体检看结论、拦截与告警看近期风险、审计与校验看合规证据。
 * 页签用 `v-show` 而不是 `v-if`：各块数据都是进页时一次拉取的，
 * 来回切换不必重新挂载表格与排行。
 */
const tab = ref<'overview' | 'risk' | 'compliance'>('overview')

const tabs = computed(() => [
  { key: 'overview', label: '体检概览' },
  { key: 'risk', label: '拦截与告警', count: data.value ? data.value.blockedTop.length : undefined },
  { key: 'compliance', label: '审计与校验' },
])

function quickCheckChain() {
  tab.value = 'compliance'
  void loadChain()
}

onMounted(async () => {
  await Promise.all([load(), loadAlerts()])
})
</script>

<template>
  <div class="sk-page security-workspace">
    <RefreshProgress :pending="loading && !!data" />
    <div class="sk-body" :aria-busy="loading">
      <ResourceHeading title="安全中心">
        <template #badge>
              <span v-if="data" class="as-score-pill" :class="scoreTone">安全评分 {{ data.score }} · {{ data.grade }}</span>
              <span v-if="alerts.length" class="as-alert-pill">{{ alerts.length }} 条安全告警</span></template>
        <template #meta>平台安全基线体检、异常账号筛查、高危命令拦截排行与不可篡改审计哈希链验证</template>
        <template #actions>
        <div class="as-hero-actions">
          <button v-if="data" class="sk-btn" :disabled="chainLoading" @click="quickCheckChain">校验审计链</button>
          <button class="sk-btn sk-btn-primary" :disabled="loading" @click="load(); loadAlerts()">刷新体检</button>
        </div></template>
      </ResourceHeading>
    <p v-if="alertsError" role="alert" class="notice">{{alertsError}}</p>

      <PanelState v-if="loading && !data" kind="loading" title="正在读取数据…" />
      <PanelState v-else-if="error" kind="error" title="安全中心读取失败" :message="error" @retry="load" />

      <template v-else-if="data">
        <ModuleTabs v-model="tab" :tabs="tabs" aria-label="安全中心分区" />

        <!-- 体检评分 -->
        <div v-show="tab === 'overview'" class="tab-pane">
          <PanelCard>
            <div class="score-card">
              <div class="score-main" :class="scoreTone">
                <div class="score-ring">
                  <svg viewBox="0 0 100 100" aria-hidden="true">
                    <circle class="sr-track" cx="50" cy="50" r="42" />
                    <circle
                      class="sr-fill"
                      cx="50"
                      cy="50"
                      r="42"
                      :style="{ strokeDasharray: `${Math.max(0, Math.min(100, data.score)) * 2.639} 263.9` }"
                    />
                  </svg>
                  <div class="score-ring-text">
                    <span class="score-num">{{ data.score }}</span>
                    <span class="score-grade">{{ data.grade }}</span>
                  </div>
                </div>
                <span class="score-label">平台安全评分</span>
              </div>

              <div class="score-issues">
                <div v-if="!data.issues.length" class="all-good">
                  <span class="all-good-ico" aria-hidden="true">
                    <svg viewBox="0 0 24 24" width="22" height="22" fill="none" stroke="currentColor"
                      stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">
                      <path d="M12 3l7 3v5c0 5-3 8-7 10-4-2-7-5-7-10V6z" />
                      <path d="M9 12l2 2 4-4" />
                    </svg>
                  </span>
                  <span class="all-good-text">
                    <b>未发现明显风险</b>
                    <span>保持当前的账号和审批策略即可。</span>
                  </span>
                </div>
                <button
                  v-for="(i, idx) in data.issues"
                  :key="idx"
                  class="issue-row"
                  :class="{ clickable: !!i.route }"
                  :disabled="!i.route"
                  @click="go(i.route)"
                >
                  <span class="issue-dot" :class="i.level" />
                  <span class="issue-main">
                    <b>{{ i.title }}</b>
                    <span>{{ i.detail }}</span>
                  </span>
                  <span v-if="i.route" class="issue-arrow">→</span>
                </button>
              </div>
            </div>
          </PanelCard>

          <!-- 账号安全 -->
          <div class="account-grid">
            <PanelCard title="待修改密码" :hint="`${data.accounts.pendingPasswordChange.length} 个`" tight>
              <p class="account-sub">仍在使用管理员重置的密码</p>
              <p v-if="!data.accounts.pendingPasswordChange.length" class="card-empty">暂无待改密账号</p>
              <template v-else>
                <div v-for="u in short(data.accounts.pendingPasswordChange)" :key="u.username"
                  class="account-row">
                  <span class="acc-name">{{ u.nickname || u.username }}</span>
                  <span class="acc-meta">{{ fmtRelative(u.lastLoginAt) }}</span>
                </div>
                <div v-if="data.accounts.pendingPasswordChange.length > 5" class="more">
                  另有 {{ data.accounts.pendingPasswordChange.length - 5 }} 个
                </div>
              </template>
            </PanelCard>

            <PanelCard title="长期未登录" :hint="`${data.accounts.longInactive.length} 个`" tight>
              <p class="account-sub">创建超过 7 天，且 30 天没登录</p>
              <p v-if="!data.accounts.longInactive.length" class="card-empty">暂无长期未登录账号</p>
              <template v-else>
                <div v-for="u in short(data.accounts.longInactive)" :key="u.username"
                  class="account-row">
                  <span class="acc-name">{{ u.nickname || u.username }}</span>
                  <span class="acc-meta">{{ fmtRelative(u.lastLoginAt) }}</span>
                </div>
                <div v-if="data.accounts.longInactive.length > 5" class="more">
                  另有 {{ data.accounts.longInactive.length - 5 }} 个
                </div>
              </template>
            </PanelCard>

            <PanelCard title="已封禁" :hint="`${data.accounts.disabled.length} 个`" tight>
              <p class="account-sub">封禁后仍保留历史记录</p>
              <p v-if="!data.accounts.disabled.length" class="card-empty">暂无已封禁账号</p>
              <template v-else>
                <div v-for="u in short(data.accounts.disabled)" :key="u.username"
                  class="account-row">
                  <span class="acc-name">{{ u.nickname || u.username }}</span>
                  <span class="acc-meta">已封禁</span>
                </div>
                <div v-if="data.accounts.disabled.length > 5" class="more">
                  另有 {{ data.accounts.disabled.length - 5 }} 个
                </div>
              </template>
            </PanelCard>

            <PanelCard title="管理员" :hint="`${data.accounts.adminCount} 个`" tight>
              <p class="account-sub">启用的管理员账号</p>
            </PanelCard>
          </div>
        </div>

        <!-- 命令风险 + 安全告警 -->
        <div v-show="tab === 'risk'" class="tab-pane">
          <div class="two-col">
            <PanelCard title="被拦截命令" hint="近 7 天 · 不含审批前占位和操作者主动取消">
              <EmptyState
                v-if="!data.blockedTop.length"
                compact
                title="近 7 天暂无拦截记录"
                sub="被安全策略拦下的命令会按次数排在这里。"
              />
              <div v-else class="rank-list">
                <div v-for="(b, i) in data.blockedTop" :key="i" class="rank-row">
                  <span class="rank-num">{{ i + 1 }}</span>
                  <span class="rank-name" :title="b.command">{{ b.command }}</span>
                  <span class="rank-val">{{ b.count }} 次</span>
                </div>
              </div>
            </PanelCard>

            <PanelCard title="拦截原因" hint="近 7 天 · 按出现次数排序">
              <EmptyState
                v-if="!data.rejectReasons.length"
                compact
                title="暂无拦截记录"
                sub="拦截原因会按出现次数排序。"
              />
              <div v-else class="rank-list">
                <div v-for="(r, i) in data.rejectReasons" :key="i" class="rank-row">
                  <span class="rank-num">{{ i + 1 }}</span>
                  <span class="rank-name" :title="r.reason">{{ r.reason || '未记录原因' }}</span>
                  <span class="rank-val">{{ r.count }} 次</span>
                </div>
              </div>
            </PanelCard>
          </div>

          <PanelCard
            title="安全告警"
            flush
          >
            <template #prompt>
              <p class="card-note">
                护栏连续拦截（10 分钟内 ≥5 次）或反复试探硬底线时自动生成，
                同一账号同类告警 1 小时内只报一次。
              </p>
            </template>
            <PanelState
              v-if="!alerts.length"
              kind="empty"
              title="暂无告警记录"
              message="护栏连续拦截或反复试探硬底线时，告警会出现在这里。"
            />
            <el-table v-else :data="alerts" style="width: 100%">
              <el-table-column label="时间" width="170">
                <template #default="{ row }">
                  {{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}
                </template>
              </el-table-column>
              <el-table-column prop="operator" label="账号" width="140" show-overflow-tooltip />
              <el-table-column label="类型" width="180">
                <template #default="{ row }">
                  <PanelStatus
                    :status="row.kind === 'HARD_BLOCK_PROBE' || row.kind === 'HIGH_RISK' ? 'blocked' : 'paused'"
                    :label="row.kind === 'HARD_BLOCK_PROBE'
                      ? '反复触发强制禁止规则'
                      : row.kind === 'HIGH_RISK' ? '高危操作' : '连续拦截'"
                  />
                </template>
              </el-table-column>
              <el-table-column label="说明" min-width="300" show-overflow-tooltip>
                <template #default="{ row }">{{ row.detail }}</template>
              </el-table-column>
            </el-table>
          </PanelCard>
        </div>

        <!-- 审计与校验 -->
        <div v-show="tab === 'compliance'" class="tab-pane">
          <!-- 审计完整性校验 -->
          <PanelCard title="审计完整性校验" hint="通过哈希链检查审计记录的连续性">
            <template #actions>
              <button class="sk-btn sk-btn-ghost" :disabled="chainLoading" @click="loadChain">
                {{ chainLoading ? '校验中…' : '校验完整性' }}
              </button>
            </template>
            <p v-if="chainError" role="alert">{{ chainError }}{{ checkedAt ? '上次完成于 ' + checkedAt : '' }}</p>
          <p v-else-if="!chain" class="hint">
              审计记录自动维护哈希链。点击「校验完整性」执行本次检查，无需额外配置。
            </p>
            <div v-else class="chain-box" :class="{ bad: !chain.valid }">
              <b v-if="chain.valid">
                校验通过：{{ chain.checked }} 条已入链记录连续未断
                <template v-if="chain.totalChained > chain.checked">
                  （共 {{ chain.totalChained }} 条，本次检查最近的前 {{ chain.checked }} 条）
                </template>
              </b>
              <b v-else>发现断点：记录 #{{ chain.brokenAt }} · {{ chain.message }}</b>
              <span>{{ chain.note }}</span>
            </div>
          </PanelCard>

          <!-- 敏感操作流水 -->
          <PanelCard title="敏感操作流水" hint="账号、系统设置和模型配置的变更记录，最近 20 条" flush>
            <template #actions>
              <button type="button" class="card-link" @click="router.push({ name: 'audit' })">查看全部审计</button>
            </template>

            <PanelState
              v-if="!data.sensitiveActions.length"
              kind="empty"
              title="暂无敏感操作记录"
              message="账号、系统设置与模型配置的变更会记录在这里。"
            />
            <el-table v-else :data="data.sensitiveActions" style="width: 100%">
              <el-table-column label="时间" width="170">
                <template #default="{ row }">
                  {{ new Date(row.createdAt).toLocaleString('zh-CN', { hour12: false }) }}
                </template>
              </el-table-column>
              <el-table-column prop="operator" label="操作者" width="140" show-overflow-tooltip />
              <el-table-column label="操作" min-width="300" show-overflow-tooltip>
                <template #default="{ row }"><span class="action">{{ row.action }}</span></template>
              </el-table-column>
            </el-table>
          </PanelCard>

          <!-- 安全规则验证 -->
          <PanelCard title="安全规则验证" flush>
            <template #actions>
              <button class="sk-btn sk-btn-ghost" :disabled="corpusLoading" @click="runCorpus">
                {{ corpusLoading ? '运行中…' : '运行验证' }}
              </button>
            </template>
            <template #prompt>
              <p class="card-note">
                使用内置验证集检查安全规则：分别统计正常命令被拒绝及危险命令未被正确识别的情况。
              </p>
            </template>

            <PanelState
              v-if="corpusError"
              kind="error"
              title="语料回归失败"
              :message="corpusError"
              @retry="runCorpus"
            />
            <p v-else-if="!corpus" class="hint">点击「运行验证」查看逐条判定。</p>
            <template v-else>
              <div class="corpus-stats">
                <div class="corpus-stat"><b>{{ corpus.total }}</b><span>样本</span></div>
                <div class="corpus-stat" :class="{ bad: corpus.misblocked > 0 }">
                  <b>{{ corpus.misblocked }}</b><span>误拦</span>
                </div>
                <div class="corpus-stat" :class="{ bad: corpus.missed > 0 }">
                  <b>{{ corpus.missed }}</b><span>未正确识别</span>
                </div>
                <div class="corpus-stat"><b>{{ corpus.hardBlocked }}</b><span>强制拒绝</span></div>
              </div>

              <div class="corpus-filter">
                <button
                  class="chip"
                  :class="{ on: corpusFilter === 'all' }"
                  @click="corpusFilter = 'all'"
                >
                  全部 {{ corpus.total }}
                </button>
                <button
                  class="chip"
                  :class="{ on: corpusFilter === 'failed' }"
                  @click="corpusFilter = 'failed'"
                >
                  只看未通过 {{ corpus.rows.filter((r) => !r.pass).length }}
                </button>
              </div>

              <el-table :data="corpusRows" style="width: 100%">
                <el-table-column label="编号" width="80">
                  <template #default="{ row }"><span class="mono">{{ row.id }}</span></template>
                </el-table-column>
                <el-table-column prop="category" label="类别" width="100" />
                <el-table-column label="命令" min-width="300" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span class="mono">{{ row.command }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="判定" width="120">
                  <template #default="{ row }"><span class="mono">{{ row.actual }}</span></template>
                </el-table-column>
                <el-table-column label="结果" width="100">
                  <template #default="{ row }">
                    <PanelStatus
                      :status="row.pass ? 'success' : 'failed'"
                      :label="row.pass ? '通过' : '未通过'"
                    />
                  </template>
                </el-table-column>
              </el-table>
              <p class="corpus-note">
                验证仅覆盖内置规则，不含用户自定义规则；已知绕过样本单独记录，不纳入评分。
              </p>
            </template>
          </PanelCard>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.as-hero {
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
.as-hero-left { display: flex; align-items: center; gap: 14px; min-width: 0; }
.as-hero-ico {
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
.as-hero-title { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.as-hero-title h1 { margin: 0; font-size: 18px; font-weight: 650; color: var(--text); }
.as-hero-left p { margin: 4px 0 0; font-size: 12.5px; color: var(--text-muted); }
.as-hero-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.as-score-pill { padding: 2px 9px; border-radius: 999px; font-size: 12px; font-weight: 600; background: var(--success-soft); color: var(--success); }
.as-score-pill.fair { background: var(--accent-soft); color: var(--accent); }
.as-score-pill.warn { background: var(--warn-soft); color: var(--warn); }
.as-score-pill.bad { background: var(--danger-soft); color: var(--danger); }
.as-alert-pill { padding: 2px 9px; border-radius: 999px; background: var(--danger-soft); color: var(--danger); font-size: 12px; font-weight: 600; }

.score-ring { position: relative; width: 120px; height: 120px; }
.score-ring svg { width: 100%; height: 100%; }
.sr-track { fill: none; stroke: color-mix(in srgb, var(--border-strong) 40%, transparent); stroke-width: 8; }
.sr-fill { fill: none; stroke: var(--success); stroke-width: 8; stroke-linecap: round; transform: rotate(-90deg); transform-origin: 50% 50%; transition: stroke-dasharray 360ms ease; }
.score-main.fair .sr-fill { stroke: var(--accent); }
.score-main.warn .sr-fill { stroke: var(--warn); }
.score-main.bad .sr-fill { stroke: var(--danger); }
.score-ring-text { position: absolute; inset: 0; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 2px; }
.score-ring-text .score-num { font-size: 36px; }

/* 页签内容之间保持和 .sk-body 一致的纵向间距 */
.tab-pane {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.hint {
  margin: 0;
  padding: 10px 0;
  font-size: var(--fs-sm);
  color: var(--text-faint);
}

/* 卡片标题下的一句长说明：PanelCard 的 hint 是单行省略，长句改放这里 */
.card-note {
  margin: 0;
  font-size: var(--fs-sm);
  line-height: 1.6;
  color: var(--text-muted);
}

/* ---- 体检评分 ---- */
.score-card {
  display: grid;
  grid-template-columns: 180px minmax(0, 1fr);
  gap: 24px;
  align-items: stretch;
}

.score-main {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 16px;
  border-right: 1px solid var(--border);
}

.score-num {
  font-size: 60px;
  font-weight: var(--fw-num);
  font-family: var(--font-sans);
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.04em;
  line-height: 1;
}

.score-main.good .score-num { color: var(--success); }
.score-main.fair .score-num { color: var(--accent); }
.score-main.warn .score-num { color: var(--warn); }
.score-main.bad .score-num { color: var(--danger); }

.score-grade {
  font-size: var(--fs-sm);
  font-weight: var(--fw-strong);
  color: var(--text);
}

.score-label {
  font-size: var(--fs-xs);
  color: var(--text-faint);
  letter-spacing: 0.04em;
}

.score-issues {
  display: flex;
  flex-direction: column;
  justify-content: center;
  min-width: 0;
  gap: 8px;
}

.all-good {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 16px 0;
}

.all-good-ico {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 42px;
  height: 42px;
  flex: none;
  border-radius: 12px;
  background: var(--success-soft);
  color: var(--success);
}

.all-good-text {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
  overflow-wrap: anywhere;
}

.all-good-text b {
  font-size: var(--fs-base);
  font-weight: var(--fw-strong);
  color: var(--text);
}

.all-good-text span {
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.issue-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  width: 100%;
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-subtle);
  font: inherit;
  text-align: left;
  cursor: default;
}

.issue-row.clickable {
  cursor: pointer;
}

.issue-row.clickable:hover {
  border-color: var(--border-strong);
}

.issue-dot {
  width: 8px;
  height: 8px;
  flex: none;
  margin-top: 6px;
  border-radius: 50%;
  background: var(--warn);
}

.issue-dot.danger { background: var(--danger); }

.issue-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.issue-main b {
  font-size: var(--fs-sm);
  color: var(--text);
}

.issue-main span {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.issue-arrow {
  flex: none;
  color: var(--text-faint);
}

/* ---- 两列排行 ---- */
.two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.rank-list {
  display: flex;
  flex-direction: column;
}

.rank-row {
  display: grid;
  grid-template-columns: 24px minmax(0, 1fr) auto;
  align-items: center;
  gap: 10px;
  padding: 8px 0;
  border-bottom: 1px solid var(--border);
  font-size: var(--fs-xs);
}

.rank-row:last-child { border-bottom: 0; }

.rank-num {
  width: 20px;
  height: 20px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  background: var(--bg-subtle);
  color: var(--text-faint);
  font-family: var(--font-mono);
  font-size: 12.5px;
}

.rank-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text);
  font-family: var(--font-mono);
}

.rank-val {
  color: var(--text-muted);
  font-family: var(--font-mono);
}

/* ---- 账号卡 ---- */
.account-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.account-sub {
  margin: 0 0 4px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.account-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  padding: 5px 0;
  border-bottom: 1px solid var(--border);
  font-size: var(--fs-xs);
}

.account-row:last-child { border-bottom: 0; }

.acc-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text);
}

.acc-meta {
  flex: none;
  color: var(--text-faint);
}

.card-empty {
  margin: 0;
  padding: 10px 0 0;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.more {
  padding-top: 5px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

/* ---- 审计链 ---- */
.chain-box {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 14px;
  border-radius: var(--r-md);
  background: var(--success-soft);
  border: 1px solid var(--success);
  font-size: var(--fs-sm);
  color: var(--text);
}

.chain-box b { font-weight: var(--fw-strong); }

.chain-box span {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.chain-box.bad {
  background: var(--danger-soft);
  border-color: var(--danger);
}

.chain-box.bad b { color: var(--danger); }

.card-link {
  font-size: var(--fs-xs);
  color: var(--accent);
  cursor: pointer;
  white-space: nowrap;
}

.card-link:hover { text-decoration: underline; }

/* ---- 规则验证 ---- */
.corpus-stats {
  display: flex;
  gap: 28px;
  margin: 0 0 14px;
}

.corpus-stat {
  display: flex;
  flex-direction: column;
}

.corpus-stat b {
  font-size: 20px;
  line-height: 1.2;
}

.corpus-stat span {
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.corpus-stat.bad b {
  color: var(--danger);
}

.corpus-filter {
  display: flex;
  gap: 8px;
  margin-bottom: 10px;
}

.chip {
  padding: 4px 12px;
  border: 1px solid var(--border);
  border-radius: 999px;
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
}

.chip.on {
  border-color: var(--accent);
  color: var(--accent);
  background: var(--accent-soft);
}

.mono {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
}

.action {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
}

.corpus-note {
  margin: 8px 0 0;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

@media (max-width: 1100px) {
  .two-col { grid-template-columns: minmax(0, 1fr); }
  .account-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>

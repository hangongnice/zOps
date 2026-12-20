<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import RIcon from '@/ridge/RIcon.vue'
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { toErrorText } from '@/api/http'
import { listHosts, type Host } from '@/api/host'
import {
  getMyTeams,
  getTeamDetail,
  getTeamOverview,
  type Team,
  type TeamDetail,
  type TeamOverview,
} from '@/api/team'
import {
  listApprovals,
  type TeamApproval,
} from '@/api/approval'
import { resourceChat } from '@/utils/resourceChat'
import { useResourceLocks } from '@/composables/useResourceLock'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useAuthStore } from '@/stores/auth'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import PanelState from '@/components/panel/PanelState.vue'
import TeamWorkHub from '@/components/team/TeamWorkHub.vue'
import TeamHandoffPanel from '@/components/TeamHandoffPanel.vue'


const router = useRouter()
const auth = useAuthStore()
const { activeTeamId, setActiveTeam } = useActiveTeam()

const myMemberId = computed(() => detail.value?.members.find(m => m.username === auth.username)?.userId)
const handoffsPending = ref<number | null>(null)
const handoffRegion = ref<HTMLElement | null>(null)
const teams = ref<Team[]>([])
const detail = ref<TeamDetail | null>(null)
const overview = ref<TeamOverview | null>(null)
const hosts = ref<Host[]>([])
const approvals = ref<TeamApproval[]>([])
const loading = ref(true)
const error = ref('')


const myRole = computed(() => {
  // 团队角色只认团队成员关系：平台管理员身份不等于本团队的 ADMIN
  const mine = detail.value?.members.find(
    (m) => m.username === auth.username,
  )
  return mine?.role || teams.value.find((t) => t.id === activeTeamId.value)?.myRole || 'READONLY'
})
const isAdmin = computed(() => myRole.value === 'ADMIN')
const isReadonly = computed(() => myRole.value === 'READONLY')


const activeTeam = computed(() => teams.value.find((t) => t.id === activeTeamId.value) || null)
const summary = computed(() =>
  overview.value?.teams.find((t) => t.id === activeTeamId.value) || null,
)
const teamHosts = computed(() =>
  hosts.value.filter((h) => activeTeamId.value != null && h.teamId === activeTeamId.value),
)
const { locks, getLockInfo } = useResourceLocks('HOST', () => teamHosts.value.map(h => h.id))
const occupiedHosts = computed(() =>
  teamHosts.value.filter((h) => getLockInfo(h.id) !== null),
)

const lockCountKnown = computed(() => teamHosts.value.every(h => locks.value.has(h.id)))
const hostOnlineCount = computed(() => teamHosts.value.filter((h) => h.status === 'online').length)


const visiblePending = computed(() => approvals.value.filter(a =>
  a.status === 'PENDING' && (isAdmin.value || isReadonly.value || a.applicant === auth.username),
))
const highRiskCount = computed(() => visiblePending.value.filter(a => a.risk === 'HIGH').length)
const approvalLabel = computed(() => isAdmin.value || isReadonly.value ? '待审批命令' : '我的待审命令')

const roleLabel = computed(() =>
  isAdmin.value ? '组长' : isReadonly.value ? '只读成员' : '运维成员',
)

let loadVersion = 0
let teamVersion = 0
let syncingSelection = false
async function load() {
  const version = ++loadVersion
  ++teamVersion
  loading.value = true
  error.value = ''
  try {
    const teamResp = await getMyTeams()
    if (version !== loadVersion) return
    if (teamResp.code !== 0) throw new Error(teamResp.message || '团队加载失败')
    teams.value = teamResp.data || []
    const stored = teams.value.find((t) => t.id === activeTeamId.value)
    const preferred = stored || teams.value[0]
    const currentTeamId = preferred ? preferred.id : null
    syncingSelection = true
    try { setActiveTeam(currentTeamId) }
    finally { syncingSelection = false }

    const [overviewResp, hostResp] = await Promise.all([
      getTeamOverview(),
      listHosts(),
    ])
    if (version !== loadVersion) return
    if (overviewResp.code !== 0) throw new Error(overviewResp.message || '团队总览加载失败')
    overview.value = overviewResp.data
    if (hostResp.code !== 0) throw new Error(hostResp.message || '团队主机加载失败')
    hosts.value = hostResp.data || []
    await loadTeam(activeTeamId.value)
  } catch (e) {
    if (version === loadVersion) error.value = toErrorText(e, '团队总览加载失败，请稍后重试')
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

async function loadTeam(teamId: EntityId | null) {
  const version = ++teamVersion
  handoffsPending.value = null
  detail.value = null
  approvals.value = []
  if (teamId == null) return
  try {
    const [resp, approvalResp] = await Promise.all([getTeamDetail(teamId), listApprovals(teamId)])
    if (version !== teamVersion || teamId !== activeTeamId.value) return
    if (resp.code !== 0) throw new Error(resp.message || '团队详情加载失败')
    if (approvalResp.code !== 0) throw new Error(approvalResp.message || '团队审批加载失败')
    detail.value = resp.data
    approvals.value = approvalResp.data ?? []
  } catch (e) {
    if (version === teamVersion && teamId === activeTeamId.value) {
      error.value = toErrorText(e, '团队数据加载失败，请稍后重试')
    }
  }
}

function go(name: string) {
  router.push({ name })
}
function scoped(name: string) {
  router.push({ name, query: { scope: 'team' } })
}
function inspect(host: Host) {
  if (isReadonly.value || !activeTeamId.value || host.teamId !== activeTeamId.value) return
  router.push(resourceChat({ hostId: host.id }, '请只读检查这台主机的健康状况，列出异常证据、已排除的原因和建议交给下一位同事的事项。'))
}
const hostRows = computed(() => [...teamHosts.value].sort((a,b) =>
  Number(!!getLockInfo(b.id)) - Number(!!getLockInfo(a.id)) || Number(b.status === 'offline') - Number(a.status === 'offline')))
function riskText(risk: TeamApproval['risk']): string {
  return risk === 'HIGH' ? '高危' : risk === 'MEDIUM' ? '中风险' : '低风险'
}
function fmtApprovalTime(iso?: string | null): string {
  if (!iso) return ''
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  return d.toLocaleString('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' })
}
function roleText(role: string): string {
  return role === 'ADMIN' ? '组长' : role === 'OPERATOR' ? '组员' : '只读'
}

watch(activeTeamId, (id) => {
  ++teamVersion
  handoffsPending.value = null
  detail.value = null
  approvals.value = []
  error.value = ''
  if (!syncingSelection) void loadTeam(id)
}, { flush: 'sync' })

function focusHandoffs() {
  handoffRegion.value?.focus({ preventScroll: true })
  handoffRegion.value?.scrollIntoView({ block: 'center' })
}

onMounted(load)
</script>

<template>
  <div :aria-busy="loading" class="sk-page team-overview-page">
    <RefreshProgress :pending="loading" />
    <div class="sk-body">
      <ResourceHeading title="团队总览">
        <template #badge>
          <span v-if="activeTeam" class="to-team-pill">{{ activeTeam.name }}</span>
          <span v-if="activeTeam" class="to-role-pill" :class="'is-' + myRole.toLowerCase()">{{ roleLabel }}</span>
        </template>
        <template #actions>
          <button class="sk-btn" :disabled="loading" @click="load"><RIcon name="refresh-cw" :size="15"/>刷新</button>
          <button v-if="activeTeam" class="sk-btn" @click="go('teams')"><RIcon name="users-round" :size="16"/>团队管理</button>
          <button v-if="activeTeam && !isReadonly" class="sk-btn sk-btn-primary" @click="scoped('inspection')"><RIcon name="scan-search" :size="16"/>AI 巡检</button>
        </template>
      </ResourceHeading>

      <PanelState v-if="loading" kind="loading" title="正在加载团队数据…" />
      <PanelState v-else-if="error" kind="error" title="加载失败" :message="error" @retry="load" />

      <section v-else-if="!teams.length" class="sk-card to-pad">
        <h2>尚未加入任何团队</h2>
        <p>创建运维小组或接受邀请后，可在这里查看共享主机与交接记录。</p>
        <button class="sk-btn sk-btn-primary" @click="go('teams')">前往团队管理</button>
        <button class="sk-btn" @click="go('hosts')">查看我的主机</button>
      </section>
      <PanelState v-else-if="!detail" kind="loading" title="正在切换团队…" />
      <TeamWorkHub v-else-if="activeTeamId" :key="activeTeamId" :team-id="activeTeamId" :hosts="teamHosts" :role="myRole">
        <div class="duty-board">
          <div class="duty-metrics sk-card" role="group" aria-label="值班指标">
            <button class="to-kpi is-green" @click="scoped('hosts')">
              <span><RIcon name="server" />在线主机</span>
              <strong>{{ hostOnlineCount }}<small> / {{ teamHosts.length }} 台</small></strong>
              <em>{{ lockCountKnown ? occupiedHosts.length + ' 台协作占用中' : '占用状态待确认' }}</em>
              <RIcon name="chevron-right" :size="16" />
            </button>
            <button class="to-kpi" @click="go('approvals')">
              <span><RIcon name="clipboard-check" />{{ approvalLabel }}</span>
              <strong>{{ visiblePending.length }}<small> 条</small></strong>
              <em :class="{ danger: highRiskCount }">{{ highRiskCount ? highRiskCount + ' 条高危命令' : '暂无高危申请' }}</em>
              <RIcon name="chevron-right" :size="16" />
            </button>
            <button class="to-kpi is-amber" @click="focusHandoffs">
              <span><RIcon name="git-compare-arrows" />待接手</span>
              <strong>{{ handoffsPending ?? '—' }}<small> 项</small></strong>
              <em>诊断交接</em>
              <RIcon name="chevron-right" :size="16" />
            </button>
            <button class="to-kpi is-violet" @click="go('teams')">
              <span><RIcon name="users-round" />活跃成员</span>
              <strong>{{ summary?.recentLoginCount ?? '—' }}<small> / {{ summary?.memberCount ?? detail.members.length }} 人</small></strong>
              <em>近 15 分钟登录</em>
              <RIcon name="chevron-right" :size="16" />
            </button>
          </div>

          <div class="duty-columns">
            <div class="duty-stack">
              <section class="sk-card duty-section">
                <header class="duty-heading">
                  <h2>共享主机 <span>{{ teamHosts.length }}</span></h2>
                  <button class="duty-link" @click="scoped('hosts')">{{ isAdmin ? '管理主机' : '全部主机' }}<RIcon name="chevron-right" :size="15" /></button>
                </header>
                <p v-if="!hostRows.length" class="duty-empty"><RIcon name="server" />暂无共享主机</p>
                <template v-else>
                  <div class="host-line duty-labels" aria-hidden="true">
                    <span>主机名称</span><span>状态</span><span>负责人</span><span>协作占用</span><span>操作</span>
                  </div>
                  <div v-for="h in hostRows.slice(0, 6)" :key="h.id" class="host-line duty-row">
                    <b class="host-name"><RIcon name="server" :size="16" />{{ h.name }}</b>
                    <span class="host-status" :class="{'online': h.status === 'online', 'danger': h.status === 'offline'}">
                      {{ h.status === 'online' ? '在线' : h.status === 'offline' ? '离线' : '未知' }}
                    </span>
                    <span><i>负责人 </i>{{ h.owner || '未指定' }}</span>
                    <span :class="{ occupied: getLockInfo(h.id) }">
                      <i>协作占用 </i>
                      <template v-if="getLockInfo(h.id)">{{ getLockInfo(h.id)?.username }} · {{ getLockInfo(h.id)?.action }}</template>
                      <template v-else>{{ locks.has(h.id) ? '未占用' : '待确认' }}</template>
                    </span>
                    <div class="host-actions">
                      <button v-if="!isReadonly" class="duty-link" @click="inspect(h)">排查</button>
                      <button class="duty-link" @click="router.push({ name: 'audit', query: { hostId: String(h.id) } })">审计</button>
                    </div>
                  </div>
                </template>
              </section>

              <div ref="handoffRegion" tabindex="-1" class="handoff-region" aria-label="诊断交接" role="region">
                <TeamHandoffPanel :team-id="activeTeamId" @pending="handoffsPending = $event" />
              </div>

              <nav aria-label="团队资源" class="sk-card duty-section">
                <header class="duty-heading"><h2>协作资源</h2></header>
                <div class="duty-shortcuts">
                  <button @click="scoped('script-library')"><RIcon name="file-code" />团队脚本</button>
                  <button @click="scoped('inspection')"><RIcon name="list-checks" />巡检记录</button>
                  <button v-if="isAdmin" @click="go('memory')"><RIcon name="book-open" />团队知识库</button>
                  <button @click="router.push({ name:'model-settings', query:{tab:'model'}, hash:'#web-search' })"><RIcon name="globe" />联网检索</button>
                </div>
              </nav>
            </div>

            <div class="duty-stack">
              <section class="sk-card duty-section">
                <header class="duty-heading">
                  <h2>{{ isAdmin ? '待审批队列' : isReadonly ? '团队审批' : '我的操作申请' }}</h2>
                  <button class="duty-link" @click="go('approvals')">审批中心<RIcon name="chevron-right" :size="15" /></button>
                </header>
                <p v-if="!visiblePending.length" class="duty-empty"><RIcon name="circle-check" :size="20" />暂无待审批命令</p>
                <div v-for="item in visiblePending.slice(0, 5)" :key="item.id" class="pending-row duty-row">
                  <div><b>{{ item.hostName }}</b><small>{{ item.applicant }} · {{ fmtApprovalTime(item.createdAt) }}</small></div>
                  <span :class="{ danger: item.risk === 'HIGH', occupied: item.risk === 'MEDIUM' }">{{ riskText(item.risk) }}</span>
                  <button class="duty-link" @click="router.push({name:'approvals',query:{approval:String(item.id)}})">
                    {{ isAdmin && myMemberId != null && item.applicantId !== myMemberId && item.applicant !== auth.username ? '进入复核' : '查看申请' }}
                  </button>
                </div>
              </section>
              <section class="sk-card duty-section">
                <header class="duty-heading">
                  <h2>团队成员 <span>{{ detail.members.length }}</span></h2>
                  <button class="duty-link" @click="go('teams')">查看全部<RIcon name="chevron-right" :size="15" /></button>
                </header>
                <div class="member-list">
                  <div v-for="m in detail.members.slice(0, 6)" :key="m.userId" class="member-line" :data-role="m.role">
                    <span class="member-avatar" aria-hidden="true">{{ (m.nickname || m.username).slice(0, 1) }}</span>
                    <b>{{ m.nickname || m.username }}<small v-if="m.username === auth.username">（我）</small></b>
                    <span v-if="m.nickname && m.nickname !== m.username" class="member-id">{{ m.username }}</span>
                    <span class="member-role"><RIcon v-if="m.role === 'ADMIN'" name="shield-check" :size="15"/>{{ roleText(m.role) }}</span>
                  </div>
                </div>
              </section>
            </div>
          </div>
        </div>
      </TeamWorkHub>
    </div>
  </div>
</template>
<style scoped>
.to-team-pill, .to-role-pill { font-size: 13px; color: var(--text-muted); overflow-wrap: anywhere; }
.to-role-pill { border-left: 1px solid var(--border-strong); padding-left: 10px; }
.to-pad { padding: 20px; }
.duty-board { container: duty / inline-size; min-width: 0; font-size: 14px; color: var(--text); }
.duty-board button { border: 0; background: none; font: inherit; cursor: pointer; }
.duty-metrics { display: grid; grid-template-columns: repeat(4,minmax(0,1fr)); overflow: hidden; padding: 0; }
.duty-metrics .to-kpi {
  position: relative; display: grid; text-align: left; gap: 5px; padding: 18px clamp(18px,2cqw,32px);
  min-width: 0; color: var(--text-muted); font-size: 14px; transition: background .18s;
}
.to-kpi + .to-kpi::before { content: ""; position: absolute; inset: 18% auto 18% 0; border-left: 1px solid var(--border); }
.to-kpi > span, .host-name, .host-actions, .member-line, .member-role { display: flex; gap: 9px; align-items: center; }
.to-kpi > span { font-weight: 550; color: var(--text); }
.to-kpi > span .rz-i { color: var(--tone,var(--accent)); }
.to-kpi.is-green { --tone: var(--success); }
.to-kpi.is-amber { --tone: var(--warn); }
.to-kpi.is-violet { --tone: var(--violet-500); }
.to-kpi strong { font: 650 30px/1.3 var(--font-sans); color: var(--text); font-variant-numeric: tabular-nums; }
.to-kpi strong small { font: 500 15px/1.3 var(--font-sans); color: var(--text-muted); }
.to-kpi em { font: 400 13px/1.5 var(--font-sans); }
.to-kpi > .rz-i { position: absolute; top: 21px; right: 18px; color: var(--text-faint); }
.duty-metrics .to-kpi:hover { background: var(--bg-hover); }

.to-kpi:hover > .rz-i { color: var(--accent); }
.duty-columns, .duty-stack { display: grid; gap: 16px; min-width: 0; align-content: start; }
.duty-columns { grid-template-columns: minmax(0,1.63fr) minmax(330px,1fr); margin-top: 16px; align-items: start; }
.duty-stack > .duty-section { container: list / inline-size; }
.host-line { display: grid; grid-template-columns: 1.25fr .6fr .8fr 1fr auto; align-items: center; gap: 12px; }
.host-line > * { min-width: 0; overflow-wrap: anywhere; }
.host-line > :last-child { min-width: 82px; text-align: right; justify-content: flex-end; }
.host-line i { display: none; }
.host-actions { gap: 18px; }
.host-name .rz-i { color: var(--text-muted); flex-shrink: 0; }
.host-status { display: inline-flex; align-items: center; gap: 6px; }
.host-status::before { content: ""; width: 7px; height: 7px; border-radius: 50%; background: currentColor; }
.online { color: var(--success); }
.danger { color: var(--danger); }
.occupied { color: var(--warn); }
.handoff-region { scroll-margin: 90px; min-width: 0; border-radius: 15px; }
.handoff-region:focus { outline: 2px solid var(--accent); outline-offset: 2px; }
.duty-shortcuts { display: grid; grid-template-columns: repeat(auto-fit,minmax(118px,1fr)); gap: 10px; padding: 0 20px 20px; }
.duty-shortcuts button {
  background: var(--bg-subtle); color: var(--text); border-radius: 9px; min-height: 46px;
  display: flex; align-items: center; justify-content: center; gap: 9px; font-size: 13px;
}
.duty-shortcuts button .rz-i { color: var(--accent); }
.duty-shortcuts button:hover { background: var(--accent-soft); color: var(--accent); }
.pending-row { display: flex; gap: 14px; align-items: center; }
.pending-row > div { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.pending-row small { display: block; margin-top: 3px; font-size: 12px; }
.member-list { padding: 0 20px 6px; }
.member-line { min-height: 51px; flex-wrap: wrap; padding: 7px 0; gap: 4px 10px; font-size: 14px; }
.member-line + .member-line { border-top: 1px solid var(--border-faint); }
.member-line b { font-weight: 560; overflow-wrap: anywhere; }
.member-line small, .member-role, .member-id { font-size: 13px; color: var(--text-muted); font-weight: 400; overflow-wrap: anywhere; }
.member-avatar { display: grid; place-items: center; border-radius: 50%; width: 31px; height: 31px; color: var(--text-muted); background: var(--bg-inset); font-size: 13px; font-weight: 580; }
[data-role="ADMIN"] .member-avatar { color: var(--accent); background: var(--accent-soft); }
[data-role="OPERATOR"] .member-avatar { color: var(--success); background: var(--success-soft); }
[data-role="ADMIN"] .member-role { color: var(--accent); }
.member-role { margin-left: auto; gap: 5px; }
@container duty (max-width: 900px) {
  .duty-columns { grid-template-columns: minmax(0,1fr); }
  .duty-stack { display: contents; }
  .duty-columns nav { order: 1; }
  .duty-stack:last-child > section:first-child { order: -1; }
  .duty-metrics .to-kpi { padding: 14px; }
  .to-kpi > .rz-i { top: 17px; right: 10px; }
}
@container duty (max-width: 710px) {
  .duty-metrics { grid-template-columns: repeat(2,minmax(0,1fr)); }
  .to-kpi:nth-child(3)::before { display: none; }
  .to-kpi:nth-child(n+3) { border-top: 1px solid var(--border); }
  .to-kpi strong { font-size: 24px; }
  .to-kpi > .rz-i { display: none; }
}
@container list (max-width: 550px) {
  .host-line.duty-labels { display: none; }
  .host-line.duty-row { grid-template-columns: minmax(0,1fr) auto; gap: 8px; border-top: 1px solid var(--border-faint); }
  .host-line i { display: inline; font-style: normal; }
  .host-actions { grid-column: 2; grid-row: 2 / 4; }
  .host-line > :nth-child(4) { grid-column: 1; }
  .host-status { justify-self: end; }
  .duty-shortcuts { padding-inline: 14px; }
}
@media (max-width: 370px) {
  .team-overview-page .sk-btn { padding-inline: 10px; }
  .team-overview-page .sk-btn .rz-i { display: none; }
}
</style>

<script setup lang="ts">
import '@/styles/workspace'
import RouteSwitch from '@/ridge/RouteSwitch.vue'
import PriorityTools from '@/ridge/PriorityTools.vue'
import RIcon from '@/ridge/RIcon.vue'
import Finder from '@/ridge/Finder.vue'
import AccountActions from '@/ridge/AccountActions.vue'
import {shortcutKey, useShortcuts} from '@/ridge/shortcuts'
import { menuGroups, navTarget } from '@/ridge/navigation'
import { useTheme } from '@/composables/useTheme'
import { alertStats } from '@/api/alert'
import { toErrorText } from '@/api/http'
import SessionHistoryTrigger from '@/components/SessionHistoryTrigger.vue'
import { sessionHistoryKey } from '@/composables/sessionHistory'
import { useAnchoredDialog, panelStyleOf } from '@/composables/useAnchoredDialog'
import { computed, nextTick, onBeforeUnmount, onMounted, provide, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
// 页面的可见角色写在路由自己的 meta 里，router 守卫读的是同一份
// （以前这里是两份平行名单，漏写一份就会让某个角色看到不该看的页面）
import { onAuthRevoked, useAuthStore } from '@/stores/auth'
import { useHostStore } from '@/stores/host'
import { ElMessage } from '@/plugins/element-plus'
import { getSetting, type PublicSetting } from '@/api/setting'
import { unreadNoticeCount } from '@/api/notice'
import { openNotificationSocket } from '@/api/notification'
import { logoutApi } from '@/api/auth'
import ContextMenu from '@/components/ContextMenu.vue'
import BrandMark from '@/components/BrandMark.vue'
import ThemePicker from '@/components/ThemePicker.vue'
import RidgeNav from '@/ridge/RidgeNav.vue'
import type { WorkspaceNavGroup } from '@/components/layout/WorkspaceNav.vue'
import OperationGuide from '@/components/panel/OperationGuide.vue'
import { k8sGuidePage } from '@/config/k8sGuides'
import RouteProgressBar from '@/components/layout/RouteProgressBar.vue'
import SessionHistoryPanel from '@/components/layout/SessionHistoryPanel.vue'
import { useSessionSidebar } from '@/composables/useSessionSidebar'
import RegistrationTeamDialog from '@/components/RegistrationTeamDialog.vue'
import { provideTeamOnboarding } from '@/composables/useTeamOnboarding'
import { getDeploymentMode } from '@/api/system'
import { getMyTeams, type Team } from '@/api/team'
import { useEdition } from '@/composables/useEdition'
import { useWelcomeHidden } from '@/utils/welcomePreference'
import { useActiveTeam } from '@/composables/useActiveTeam'

// 侧栏折叠状态只记录界面偏好。
const SIDEBAR_COLLAPSE_KEY = 'aiops.sidebarCollapsed'
const sidebarPreference = ref(localStorage.getItem(SIDEBAR_COLLAPSE_KEY) === '1')
const smallScreen = window.matchMedia?.('(max-width: 900px)')
const narrow = ref(smallScreen?.matches ?? false)
const syncWidth = () => { narrow.value = smallScreen?.matches ?? false }
onMounted(() => smallScreen?.addEventListener('change', syncWidth))
onBeforeUnmount(() => smallScreen?.removeEventListener('change', syncWidth))
const mobileNavOpen = ref(false)
const sidebarCollapsed = computed(() => narrow.value ? !mobileNavOpen.value : sidebarPreference.value)
watch(narrow, () => { mobileNavOpen.value = false })
function toggleSidebar() {
  if (narrow.value) {
    mobileNavOpen.value = !mobileNavOpen.value
    return
  }
  sidebarPreference.value = !sidebarPreference.value
  localStorage.setItem(SIDEBAR_COLLAPSE_KEY, sidebarPreference.value ? '1' : '0')
}

function flattenNavItems(groups: WorkspaceNavGroup[]): string[][] {
  return groups.flatMap((group) => [
    ...group.items,
    ...(group.children ? flattenNavItems(group.children) : []),
  ])
}

// 平台管理员既有管理分区，也能进入自己获准的运维资产：
// 团队版在个人版侧栏结构外包一层「通用功能」折叠大类，并与「团队版」并列；
// 个人版保留原有的置顶总览与平铺一级导航，不增加点击层级。
const workspaceGroups = computed<WorkspaceNavGroup[]>(() => {
  if (!opsUi.value) return []
  const personalGroups: WorkspaceNavGroup[] = [
    { title: 'AI 运维', items: [['diagnose', '运维助手'], ['experts', '专家团'], ['versions', '文件版本'], ...(canManageMemory.value ? [['memory', '记忆库']] : []), ['model-settings', '模型设置']] },
    { title: '网站', items: [['websites', 'Nginx'], ['website-caddy', 'Caddy'], ['website-certificates', '证书'], ['website-templates', '模板'], ['website-runtimes', '运行环境']] },
    { title: '', items: [['apps', '应用商店']] },
    { title: '', items: [['releases', '项目发布']] },
    { title: '', items: [['hosts', '主机管理']] },
    { title: '', items: [['alerts', '告警中心']] },
    { title: '', items: [['databases', '数据库']] },
    { title: '', items: [['containers', '容器']] },
    { title: '', items: [['k8s', 'K8s 管理']] },
    { title: '', items: [['vms', '虚拟机']] },
    { title: '系统', items: [
      ['host-exec', '文件管理'], ['monitor', '监控'], ['firewall', '防火墙'],
      ['disks', '磁盘管理'], ['processes', '进程管理'],
      ['ssh-management', 'SSH 管理'], ['file-share', '文件共享'],
    ] },
    { title: '', items: [['terminal', '终端']] },
    { title: '自动化', items: [['schedules', '计划任务'], ['script-library', '脚本执行'], ['inspection', 'AI 巡检'], ['automation-runs', '执行记录']] },
    { title: '', items: [['toolbox', '工具箱']] },
    { title: '', items: [['audit', '日志审计']] },
  ]
  if (!personal.value) {
    return [
      {
        title: '团队版',
        teamOnly: true,
        items: [
          ['team-overview', '团队总览'],
          ['teams', '团队管理'],
          ['approvals', '审批中心'],
          ['terminal-sessions', '会话监管'],
          ['notices', '消息中心'],
          ...(isAdmin.value ? [
            ['platform', '平台看板'],
            ['security', '安全中心'],
            ['analytics', '运营分析'],
            ['models', '模型管理'],
            ['permissions', '用户权限'],
            ['users', '账号管理'],
            ['punishments', '账号封禁与限制'],
          ] : []),
        ],
      },
      {
        title: '通用功能',
        items: [],
        children: [
          { title: '', items: [['overview', '总览']] },
          ...personalGroups,
        ],
      },
    ]
  }
  return personalGroups
})
// 个人版置顶保留「总览」；团队版全部收敛为「团队版 + 通用功能」两个折叠大类，保持侧栏极简。
const pinnedItems = computed<string[][]>(() => (opsUi.value && personal.value) ? [['overview', '总览']] : [])
const workspacePage = computed(() => {
  const name = String(route.name)
  // 子页面归属到它的父入口，面包屑才不会显示成「设置与偏好」
  if (name === 'host-detail' || name === 'groups' || name === 'website-clusters') return 'hosts'
  if (name === 'monitor-wall') return 'overview'
  if (name === 'database-wall') return 'databases'
  return name
})
const workspaceTitle = computed(() => {
  if (route.name === 'website-clusters') return '网站集群'
  if (route.name === 'monitor-wall') return '主机监控大屏'
  if (route.name === 'database-wall') return '数据库负载大屏'
  // 总览是不归分组、单独置顶的入口，别让它落到「设置与偏好」
  if (workspacePage.value === 'overview') return '总览'
  if (route.name === 'notices') return '消息中心'
  if (route.name === 'memory') return '记忆库'
  if (route.name === 'alerts') return '告警中心'
  if (route.name === 'host-exec') return '文件管理'
  if (route.name === 'team-overview') return '团队总览'
  if (route.name === 'approvals') return '审批中心'
  if (route.name === 'settings') return (isAdmin.value && !personal.value) ? '面板设置' : '设置'
  if (route.name === 'websites') return 'Nginx'
  if (route.name === 'welcome') return '快速上手'
  if (route.name === 'not-found') return '页面不存在'
  // 置顶与底部独立入口不在任何分组里，要单独查，否则会落到兜底文案「设置与偏好」
  return pinnedItems.value.find(i => i[0] === workspacePage.value)?.[1]
    || flattenNavItems(workspaceGroups.value).find(i => i[0] === workspacePage.value)?.[1]
    || '设置与偏好'
})
const auth = useAuthStore()
const welcomeIsHidden = useWelcomeHidden(() => auth.username)
const initialUsername = auth.username
let alive = true
const isActive = () => alive && auth.username === initialUsername
const route = useRoute()
const router = useRouter()

// ==================== 顶部页签 ====================
type ShellTab = { name: string; path: string; title: string; view: string; locked: boolean }
const openTabs = ref<ShellTab[]>([])
watch(welcomeIsHidden, hidden => {
  if (hidden) openTabs.value = openTabs.value.filter(tab => tab.name !== 'welcome')
}, { flush: 'sync' })
const MAX_OPEN_TABS = 8
const lockedCount = computed(() => openTabs.value.filter(tab => tab.locked).length)
const tabHint = computed(() => '已打开的页签 ' + openTabs.value.length + ' 个，已固定 ' + lockedCount.value + ' 个')
const cachedViews = computed(() => ['TerminalView', ...openTabs.value.filter(tab => tab.locked).map(tab => tab.view)])
const activeTabName = computed(() => {
  const name = String(route.name || '')
  // 详情页归到父入口，避免每台主机都开一个页签
  if (name === 'host-detail' || name === 'groups' || name === 'website-clusters') return 'hosts'
  return name
})
function syncTabs() {
  if (!route.meta?.requiresAuth) return
  const name = activeTabName.value
  if (!name || name === 'not-found') return
  const component = route.matched.at(-1)?.components?.default as { name?: string; __name?: string } | undefined
  const view = component?.name || component?.__name || ''
  const idx = openTabs.value.findIndex((t) => t.name === name)
  const tab: ShellTab = { name, path: route.fullPath, title: workspaceTitle.value, view, locked: openTabs.value[idx]?.locked ?? false }
  if (idx >= 0) openTabs.value[idx] = tab
  else openTabs.value.push(tab)
  trimTabs()
}
function trimTabs() {
  if (openTabs.value.length <= MAX_OPEN_TABS) return
  const idx = openTabs.value.findIndex(tab => !tab.locked && tab.name !== activeTabName.value)
  if (idx >= 0) openTabs.value.splice(idx, 1)
}
function toggleTabLock(tab: ShellTab) {
  if (!tab.locked && lockedCount.value >= MAX_OPEN_TABS) return
  tab.locked = !tab.locked
  trimTabs()
}
watch(() => route.fullPath, syncTabs)
onMounted(() => { syncTabs() })
function activateTab(tab: ShellTab) {
  if (route.fullPath !== tab.path) void router.push(tab.path)
}
function closeTab(name: string) {
  const idx = openTabs.value.findIndex((t) => t.name === name)
  if (idx < 0 || openTabs.value[idx]?.locked) return
  const closingActive = name === activeTabName.value
  openTabs.value.splice(idx, 1)
  if (closingActive) {
    const next = openTabs.value[idx] || openTabs.value[idx - 1]
    void router.push(next ? next.path : '/overview')
  }
}

const hostStore = useHostStore()

// ==================== 站内通知 ====================
const unread = ref(0)
const openAlertCount = ref(0)
const finder = ref<InstanceType<typeof Finder>>()
const { currentTheme, setTheme } = useTheme()
const tabsOpen = ref(false)
const menuTree = computed(()=>menuGroups(workspaceGroups.value,pinnedItems.value))
const searchItems = computed(()=>menuTree.value.flatMap(g=>g.items))
const savedTools = useShortcuts(auth.username, computed(()=>menuTree.value.slice(1).flatMap(g=>g.items)))
provide(shortcutKey, savedTools)
watch(()=>route.fullPath,()=>{tabsOpen.value=false})
let alertVersion = 0
async function refreshAlertCount(){
  const v=++alertVersion
  try {
    const r=await alertStats()
    if(isActive()&&v===alertVersion)openAlertCount.value=r.code===0?r.data.open:0
  } catch { if(isActive()&&v===alertVersion)openAlertCount.value=0 }
}
// 平台级部署审批已取消：侧栏不再有「部署授权」入口与待审角标。
let noticeTimer: number | null = null

/** 侧栏两个计数一起刷新。 */
function refreshSidebarCounts() {
  if (!isActive()) return
  refreshNotices()
  void refreshAlertCount()
}

let notificationSocket: { close(): void } | null = null

async function refreshNotices() {
  try {
    const c = await unreadNoticeCount()
    if (isActive() && c.code === 0) unread.value = c.data?.count || 0
  } catch {
    // 通知加载失败不影响主流程
  }
}

const activeSessionId = computed(() => {
  const q = route.query.session
  return q ? Number(q) : null
})
const setting = ref<PublicSetting>({ systemName: 'zOps · 智维 AI 服务器运维平台', shortName: '智维', logoEmoji: '' })

const isAdmin = ref(false)
const ready = ref(false)
/**
 * 运行模式：'' = 还没选（按企业版处理）、personal = 个人版、enterprise = 企业版。
 * 个人版只有一个账号，菜单按普通用户渲染，管理员本人也要能进终端和诊断。
 */
const { edition: mode, personal, setPlatformMode } = useEdition()
provideTeamOnboarding()
/** 是否按「运维使用者」的界面渲染（普通用户，或个人版里的管理员）。 */
// 所有人都能看见运维菜单：平台管理员也能操作自己获准的资产，
// 真正的越权由服务端按主机归属与团队角色逐台判定。
const opsUi = computed(() => ready.value)

// 团队版：当前团队与团队列表
const teamList = ref<Team[]>([])
const teamMenuOpen = ref(false)
const teamRoot = ref<HTMLElement>()
const teamTrigger = ref<HTMLButtonElement>()
function closeTeamMenu(restore = false) {
  teamMenuOpen.value = false
  if (restore) teamTrigger.value?.focus({ preventScroll: true })
}
function leaveTeamMenu(event: Event) {
  if (!teamRoot.value?.contains(event.target as Node)) closeTeamMenu()
}
async function focusTeam(direction: number) {
  if (teamList.value.length < 2) return
  teamMenuOpen.value = true
  await nextTick()
  const items = Array.from(teamRoot.value?.querySelectorAll<HTMLButtonElement>('.shell-team-menu button') ?? [])
  const index = items.findIndex(item => item === document.activeElement)
  const next = index < 0 ? (direction > 0 ? 0 : items.length - 1) : (index + direction + items.length) % items.length
  items[next]?.focus()
}
watch(teamMenuOpen, (open, _, cleanup) => {
  if (!open) return
  document.addEventListener('pointerdown', leaveTeamMenu, true)
  document.addEventListener('focusin', leaveTeamMenu, true)
  cleanup(() => {
    document.removeEventListener('pointerdown', leaveTeamMenu, true)
    document.removeEventListener('focusin', leaveTeamMenu, true)
  })
})
watch(() => route.fullPath, () => closeTeamMenu())
const { activeTeamId, setActiveTeam } = useActiveTeam()
watch(activeTeamId, () => {
  for (const tab of openTabs.value) tab.locked = false
  trimTabs()
})
const activeTeam = computed(
  () => teamList.value.find((t) => t.id === activeTeamId.value) || null,
)
const canManageMemory = computed(() => personal.value || activeTeam.value?.myRole === 'ADMIN')
const teamRoleLabel = computed(() => {
  const role = activeTeam.value?.myRole
  if (role === 'ADMIN') return '组长'
  if (role === 'OPERATOR') return '组员'
  if (role === 'READONLY') return '只读成员'
  return '团队成员'
})

let teamLoadVersion = 0
onMounted(() => window.addEventListener('zops:teams-changed', loadTeams))
onBeforeUnmount(() => window.removeEventListener('zops:teams-changed', loadTeams))
async function loadTeams() {
  const version = ++teamLoadVersion
  if (personal.value) { setActiveTeam(null); teamList.value = []; return }
  try {
    const resp = await getMyTeams()
    if (!isActive() || version !== teamLoadVersion) return
    if (resp.code !== 0) throw new Error(resp.message)
    teamList.value = resp.data || []
    if (teamList.value.length < 2) closeTeamMenu()
    if (!teamList.value.some((t) => t.id === activeTeamId.value)) {
      setActiveTeam(teamList.value[0]?.id ?? null)
    }
  } catch {
    if (isActive() && version === teamLoadVersion) {
      teamList.value = []
      setActiveTeam(null)
    }
  }
}

function toggleTeamMenu() {
  if (teamList.value.length === 1) {
    go('team-overview')
    return
  }
  teamMenuOpen.value = !teamMenuOpen.value
}

function chooseTeam(id: number) {
  setActiveTeam(id)
  closeTeamMenu(true)
}

function teamRoleText(role?: string | null): string {
  if (role === 'ADMIN') return '组长'
  if (role === 'OPERATOR') return '组员'
  if (role === 'READONLY') return '只读'
  return '成员'
}
/** 首次登录后让最高权限账号选用途。 */
const historyAnchor = ref<HTMLElement | null>(null)
const historyPanel = ref<HTMLElement | null>(null)
const { open: historyOpen, position: historyPosition } = useAnchoredDialog(historyAnchor, historyPanel)
const historyStyle = computed(() => panelStyleOf(historyPosition))
watch(historyOpen, async open => {
  if (open) {
    await nextTick()
    if (!isActive()) return
    historyPanel.value?.querySelector<HTMLButtonElement>('button')?.focus({ preventScroll: true })
  }
})

const sidebar = useSessionSidebar({
  router,
  activeSessionId: () => activeSessionId.value,
  historyOpen,
})

provide(sessionHistoryKey, {
  open: historyOpen,
  count: computed(() => sidebar.sessions.length),
  enabled: computed(() => opsUi.value),
  toggle(anchor) {
    const same = historyAnchor.value === anchor
    historyAnchor.value = anchor
    historyOpen.value = same ? !historyOpen.value : true
  },
})
watch(() => route.fullPath, () => { historyOpen.value = false; mobileNavOpen.value = false })
watch(historyOpen, open => { if (!open) sidebar.closeMenu() })
const displayName = ref('')
const accountName = computed(() => auth.nickname || displayName.value || auth.username)

watch([workspaceTitle, () => setting.value.systemName], ([page, site]) => {
  document.title = [page, site || '智维'].join(' · ')
}, { immediate: true })

const currentPage = computed(() => route.name as string)
provide('ridge-current-page', currentPage)
const guidePage = computed(() => {
  if (currentPage.value === 'k8s') return k8sGuidePage(route.query)
  if (currentPage.value === 'releases' && route.query.tab === 'jenkins') return 'jenkins-builds'
  if (currentPage.value === 'website-runtimes' && route.query.type === 'java' && route.query.section === 'tomcat') return 'tomcat-instances'
  return currentPage.value
})
async function loadHosts() {
  if (!isActive()) return
  try {
    await hostStore.reload()
  } catch (e) {
    console.error('侧栏加载主机失败', e)
  }
}

watch(
  () => route.fullPath,
  () => {
    if (route.name === 'diagnose' && opsUi.value) sidebar.loadSessions()
  }
)

async function loadSetting() {
  try {
    const r = await getSetting()
    // 接口正常但 data 为空时不能直接赋值：下面取 systemName 会抛错，
    // 整页会掉进错误边界，白屏比「用默认站名」糟得多。
    if (!isActive()) return
    if (r.code === 0 && r.data) setting.value = r.data
  } catch (e) {
    console.error('加载系统设置失败', e)
  }
}

async function loadMe() {  try {
    const { http } = await import('@/api/http')
    if (!isActive()) return
    const r = await http.get<
      never,
      {
        code: number
        data: {
          admin: boolean
          mustChangePassword?: boolean
          owner?: boolean
          username?: string
          nickname?: string
        }
      }
    >('/users/me')
    if (!isActive()) return
    if (r.code === 0) {
      isAdmin.value = r.data.admin
      auth.setAdmin(r.data.admin)
      if (r.data.mustChangePassword && (route.name !== 'settings' || route.query.section !== 'account')) {
        ElMessage.warning('请先在账号设置中修改初始密码')
        await router.replace({name:'settings',query:{section:'account'}})
      }
      displayName.value = r.data.nickname || r.data.username || auth.username
      if (r.data.nickname) {
        auth.setNickname(r.data.nickname)
      }
    }
  } catch {
  }
}

const modeLoadError = ref('')
/** 首次选择用途不依赖所有者身份；读取失败时保留已知模式并允许重试。 */
async function loadMode() {
  if (!isActive()) return
  try {
    const r = await getDeploymentMode()
    if (!isActive()) return
    if (r.code !== 0) throw new Error(r.message || '读取运行模式失败')
    modeLoadError.value = ''
    if (r.code === 0) {
      const platformMode = (r.data.mode || '') as '' | 'personal' | 'enterprise'
      if (platformMode !== 'personal' && platformMode !== 'enterprise') throw new Error('暂时无法确定运行版本')
      const admin = r.data.admin === true
      isAdmin.value = admin
      auth.setAdmin(admin)
      setPlatformMode(platformMode)

      if ((personal.value && route.meta.edition === 'enterprise') || (route.meta.role === 'admin' && (!admin || personal.value))) {
        await router.replace({ name: 'overview' })
      }
    }
  } catch (error) {
    if (isActive()) modeLoadError.value = toErrorText(error, '读取运行模式失败')
  }
}

function go(name: string) {
  mobileNavOpen.value = false
  router.push(navTarget(name))
}

function openSettings() {
  if (isAdmin.value && !personal.value) {
    router.push({ name: 'settings', query: { section: 'platform' } })
    return
  }
  router.push({ name: 'settings' })
}

async function logout() {
  try {
    const r = await logoutApi()
    if (r.code !== 0) throw new Error(r.message || '退出失败')
  } catch (e) {
    ElMessage.error(toErrorText(e, '无法完成服务端退出，请检查网络后重试'))
    return
  }
  auth.clear()
  router.push('/login')
}

function refreshAll() {
  if (!opsUi.value) return
  loadHosts()
  sidebar.loadSessions()
}

defineExpose({ refreshAll })

onMounted(async () => {
  await loadSetting()
  if (!isActive()) return
  await loadMe()
  if (!isActive()) return
  void auth.loadAvatar()
  await initialize()
})

const initializing = ref(false)
async function initialize() {
  if (initializing.value || ready.value) return
  initializing.value = true
  await loadMode()
  initializing.value = false
  if (!isActive() || modeLoadError.value) return
  await loadTeams()
  if (!isActive()) return
  ready.value = true
  refreshAll()
  if (!isActive()) return

  refreshSidebarCounts()
  noticeTimer = window.setInterval(() => { refreshSidebarCounts(); void loadMode() }, 30000)
  window.addEventListener('notices-updated', refreshSidebarCounts)
  // 团队版：通知实时刷新侧栏角标（测试环境与个人版不建立连接）
  if (!personal.value && import.meta.env.MODE !== 'test') {
    notificationSocket = openNotificationSocket(() => {
      if (isActive()) {
        void refreshNotices()
        window.dispatchEvent(new Event('inbox-arrived'))
      }
    })
  }
}

function stopLiveUpdates() {
  alive = false
  if (noticeTimer != null) clearInterval(noticeTimer)
  window.removeEventListener('notices-updated', refreshSidebarCounts)
  notificationSocket?.close()
  notificationSocket = null
}

onAuthRevoked((reason) => {
  stopLiveUpdates()
  hostStore.clear()
  if (reason === 'remote-logout') void router.replace('/login')
  if (reason === 'remote-login') window.location.reload()
})
onBeforeUnmount(stopLiveUpdates)
</script>

<template>
  <main v-if="!ready" class="mode-unset-banner" aria-live="polite">
    <template v-if="modeLoadError">{{ modeLoadError }} <button class="link-btn" :disabled="initializing" @click="initialize">重试</button></template>
    <span v-else>正在确认工作空间和权限…</span>
  </main>
  <div v-else class="app modern-layout ridge-live"  :data-screen="currentPage" @keydown.esc="tabsOpen=false;mobileNavOpen=false">
    <RouteProgressBar />

    <a class="skip-link" href="#main-content">跳到主内容</a>



    <button v-if="narrow && mobileNavOpen" class="rz-close-nav" aria-label="关闭侧栏" @click="toggleSidebar"></button>
    <aside
      id="app-sidebar" 
      class="sidebar"
      :class="{ collapsed: sidebarCollapsed }"
      :aria-label="'导航侧栏'"
      tabindex="-1"
    >

      <div class="side-top">

        <div class="brand">

          <img
            v-if="setting.logoType === 'image' && setting.logoUrl"
            :src="setting.logoUrl"
            :alt="setting.shortName || setting.systemName"
            class="brand-img"
          />
          <BrandMark v-else-if="!setting.logoEmoji" :size="26" class="brand-mark" />
          <span v-else class="brand-logo">{{ setting.logoEmoji }}</span>
          <span class="brand-text">
            <span class="brand-name" :title="setting.shortName">{{ setting.shortName }}</span>
          </span>

        </div>

        <div v-if="!personal && teamList.length" class="shell-team" ref="teamRoot"
          @keydown.esc="teamMenuOpen && ($event.stopPropagation(), closeTeamMenu(true))"
          @keydown.down.prevent="focusTeam(1)" @keydown.up.prevent="focusTeam(-1)">
          <button
            ref="teamTrigger" class="shell-team-btn"
            :aria-controls="teamMenuOpen ? 'team-list' : undefined"
            type="button"
            :aria-expanded="teamList.length > 1 ? teamMenuOpen : undefined"
            :title="(activeTeam?.name || '当前团队') + (teamList.length > 1 ? ' · 切换团队' : ' · 查看团队总览')"
            :aria-label="(teamList.length > 1 ? '切换团队' : '查看团队总览') + ' · ' + activeTeam?.name + ' · ' + teamRoleLabel"
            @click="toggleTeamMenu"
          >
            <span class="st-mark"><RIcon name="users-round" :size="17" /></span>
            <span class="st-main">
              <b>{{ activeTeam?.name || '选择团队' }}</b>
              <small>{{ teamRoleLabel }}</small>
            </span>
            <RIcon :name="teamList.length>1 ? 'chevron-down' : 'chevron-right'" class="st-chevron" :class="{open:teamMenuOpen}" :size="14" />
          </button>
          <Transition name="menu-pop">
            <div v-if="teamMenuOpen && teamList.length>1" id="team-list" class="shell-team-menu" role="group" aria-label="选择团队">
              <span class="team-list-title">切换团队</span>
              <button
                v-for="t in teamList"
                :key="t.id"
                type="button"
                :class="{ on: t.id === activeTeamId }" :aria-pressed="t.id === activeTeamId" :title="t.name"
                @click="chooseTeam(t.id)"
              >
                <span class="tm-name">{{ t.name }}<small>{{ teamRoleText(t.myRole) }}</small></span>
                <RIcon v-if="t.id === activeTeamId" name="check" :size="15" />
              </button>
            </div>
          </Transition>
        </div>

      </div>

      <RidgeNav
        @search="finder?.open()"
        :collapsed="sidebarCollapsed"
        :groups="workspaceGroups"
        :pinned="pinnedItems"
        :badges="{ alerts: openAlertCount, notices: unread }"
        @navigate="go"
      />

      <Teleport to="body">
        <SessionHistoryPanel
          :open="historyOpen && opsUi"
          :sidebar="sidebar"
          :current-page="String(currentPage)"
          :active-session-id="activeSessionId"
          :panel-style="historyStyle"
          @panel-el="historyPanel = $event"
        />
      </Teleport>

      <ContextMenu
        teleport-target="#session-history-panel"
        :open="sidebar.menu !== null"
        :x="sidebar.menuX()"
        :y="sidebar.menuY()"
        :items="sidebar.MENU_ITEMS"
        @select="sidebar.onMenuSelect"
        @close="sidebar.closeMenu"
      />

      <div class="side-foot">
        <RouterLink v-if="!welcomeIsHidden" class="nav-item welcome-nav-link" :class="{ on: route.name === 'welcome' }" to="/welcome" title="快速上手" aria-label="快速上手">
          <span class="ico" aria-hidden="true"><svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"><path d="M3 5c3-1 6-.5 9 1.5C15 4.5 18 4 21 5v14c-3-1-6-.5-9 1.5C9 18.5 6 18 3 19ZM12 6.5v14"/></svg></span><span>快速上手</span>
        </RouterLink>
        <a class="nav-item" role="button" tabindex="0" :class="{ on:route.name==='settings' }" aria-label="设置" title="设置"
          @click="openSettings"
          @keydown.enter.prevent="openSettings"
          @keydown.space.prevent="openSettings">
          <span class="ico">
            <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor"
              stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
              <circle cx="12" cy="12" r="3" />
              <path d="M19.4 15a1.7 1.7 0 0 0 .3 1.9l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.9-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.9.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.9 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.9l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.9.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.9-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.9V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z" />
            </svg>
          </span><span>{{ isAdmin && !personal ? '面板设置' : '设置' }}</span>
        </a>



        <div class="user-row" role="group" :aria-label="'当前账号 ' + accountName">
          <button type="button" class="logout" aria-label="退出登录" title="退出登录" @click="logout">
            <svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor"
              stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4M16 17l5-5-5-5M21 12H9" />
            </svg>
          </button>
        </div>
      </div>
    </aside>

    <main id="main-content" class="main">
      <div v-if="modeLoadError" class="mode-unset-banner" role="alert">
        {{ modeLoadError }} <button class="link-btn" @click="loadMode">重试</button>
      </div>
      <header class="workspace-toolbar" :class="{ 'rz-tabs-open': tabsOpen }">
        <div class="rz-scope">
          <button class="rz-ib" :aria-label="sidebarCollapsed?'展开导航':'收起导航'" @click="toggleSidebar"><RIcon :name="sidebarCollapsed?'panel-left-open':'panel-left'"/></button>
          <i></i><RIcon :name="personal?'layers':'users-round'" :size="17"/>
          <span>{{ !mode ? '工作空间' : personal ? '个人空间' : activeTeam?.name || (isAdmin?'平台管理':'团队空间') }}</span>
          <RouteSwitch :groups="workspaceGroups" :pinned="pinnedItems" :can-welcome="!welcomeIsHidden" />
        </div>
        <button v-if="tabsOpen" aria-label="收起页签" class="rz-tabmask" @click="tabsOpen=false"></button>
        <TransitionGroup name="shell-tab" tag="div" class="shell-tabs">
          <div
            v-for="tab in openTabs"
            :key="tab.name"
            class="shell-tab"
            :class="{ active: tab.name === activeTabName }"
          >
            <button type="button" class="shell-tab-trigger" :aria-current="tab.name === activeTabName ? 'page' : undefined" @click="activateTab(tab)">{{ tab.title }}</button>
            <button v-if="tab.view" type="button" class="shell-tab-lock" :aria-label="`固定页签 · ${tab.title}`"
              :aria-pressed="tab.locked" :disabled="!tab.locked && lockedCount >= MAX_OPEN_TABS"
              :title="tab.locked ? '取消固定页签' : lockedCount >= MAX_OPEN_TABS ? '最多固定 8 个页签' : '固定页签（切页时保留状态）'" @click="toggleTabLock(tab)">
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
                <rect x="5" y="11" width="14" height="10" rx="2" />
                <path :d="tab.locked ? 'M8 11V7a4 4 0 1 1 8 0v4' : 'M8 11V7a4 4 0 0 1 8 0'" />
              </svg>
            </button>
            <button v-if="openTabs.length > 1 && !tab.locked" type="button" class="shell-tab-close"
              :aria-label="`关闭页签 · ${tab.title}`" @click="closeTab(tab.name)">×</button>
          </div>
        </TransitionGroup>
        <div class="workspace-tools" role="group" aria-label="顶部工具">
          <Finder ref="finder" :items="searchItems"/>
          <ThemePicker skin-picker />
          <button type="button" class="rz-ib" :aria-label="currentTheme==='sunny'?'切换到深色':'切换到浅色'" @click="setTheme(currentTheme==='sunny'?'night':'sunny',$event)"><RIcon :name="currentTheme==='sunny'?'moon':'sun'"/></button>
          <button class="rz-ib tab-toggle" :title="tabHint" :aria-label="tabHint" :aria-expanded="tabsOpen" @click="tabsOpen=!tabsOpen"><RIcon name="panels-top-left"/><span v-if="openTabs.length" class="tab-count" aria-hidden="true">{{ lockedCount ? lockedCount + '/' : '' }}{{ openTabs.length }}</span></button>
          <button type="button" class="topbar-action workspace-notices" :class="{ active: currentPage === 'notices' }" :aria-current="currentPage === 'notices' ? 'page' : undefined" :aria-label="`消息，未读 ${unread} 条`" :title="unread ? `消息中心 · ${unread} 条未读` : '消息中心'" @click="go('notices')">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9M10 21h4"/></svg>
            <span class="tool-label">消息</span><span v-if="unread" class="topbar-count" aria-hidden="true">{{ unread > 99 ? '99+' : unread }}</span>
          </button>
          <PriorityTools v-if="currentPage!=='diagnose'">
            <OperationGuide :page="guidePage" :title="workspaceTitle" />
            <SessionHistoryTrigger />
          </PriorityTools>
          <AccountActions :account="accountName" :avatar="auth.avatar" @logout="logout" />
        </div>
      </header>
      <!-- 终端的 SSH 连接挂在组件实例上，始终保留；切换侧栏功能页使用横向淡入滑动过渡。 -->
      <router-view v-slot="{ Component, route: currentRoute }">
        <Transition name="workspace-flow" appear>
          <keep-alive :include="cachedViews">
            <component :is="Component" :key="String(currentRoute.name || currentRoute.path)" />
          </keep-alive>
        </Transition>
      </router-view>
    </main>
    <RegistrationTeamDialog v-if="mode === 'enterprise' && !isAdmin" />
  </div>
</template>

<style scoped>
/* 历史面板是子组件的根节点：父组件的 scoped 样式可以命中根节点本身 */
.history-panel { position:fixed; z-index:1100; width:360px; max-height:420px; box-sizing:border-box; padding:12px; background:var(--bg-card); border:1px solid var(--border); border-radius:var(--r-lg); box-shadow:var(--shadow-lift); }
.history-panel.group :deep(.group-head) { flex:none; padding-bottom:12px; }
.history-panel.group :deep(.group-list) { overflow-y:auto; }
.history-panel.group :deep(.row) { width:100%; box-sizing:border-box; border:0; background:transparent; font:inherit; font-size:var(--fs-sm); text-align:left; cursor:pointer; color:var(--text); }
.history-panel.group :deep(.row:hover) { background:var(--bg-hover); }
.history-panel.group :deep(.row:focus-visible) { outline:2px solid var(--accent); outline-offset:-2px; }
.history-panel.group :deep(.sel-bar) { flex:none; }
.history-panel.group :deep(.history-empty) { margin:14px 8px; color:var(--text-muted); font-size:var(--fs-sm); }

.app {
  display: flex;
  height: 100vh;
  height: 100dvh;
  overflow: hidden;
  background: var(--bg-app);
}

/* 版本标识：一眼看出当前是个人版还是团队版 */

/* 平台还没选个人版/团队版时给非管理员一个明确提示，避免默认模式造成误解 */
.mode-unset-banner {
  margin: 12px 16px 0;
  padding: 10px 14px;
  border: 1px solid var(--warn-border);
  border-radius: 10px;
  background: var(--warn-soft);
  color: var(--warn);
  font-size: var(--fs-sm);
}

.sidebar {
  width: var(--sidebar-w, 196px);
  /* 侧栏左上角的蓝色氛围层（menu-bg.svg） */
  background-image: radial-gradient(220px 260px at 12% 0%, rgb(0 94 235 / 0.2), transparent 70%);
  background-repeat: no-repeat;
  background-position: top left;
  flex: none;
  box-sizing: border-box;
  position: relative;
  z-index: 5;
  background: var(--bg-sidebar);
  border-right: 1px solid rgb(0 94 235 / 0.08);
  display: flex;
  flex-direction: column;
  padding: 0;
  overflow: visible;
  transition: width 260ms var(--motion-settle, cubic-bezier(0.22, 1, 0.36, 1));
}

/* 折叠开关：只在桌面出现，窄屏用抽屉 */

/* 折叠态：只留图标，宽度收到 76px；偏好记在 localStorage */
.sidebar.collapsed { width: 75px; padding: 0; }
.sidebar.collapsed .brand { height: 49px; flex: 0 0 49px; gap: 0; padding: 0; justify-content: center; }
.sidebar.collapsed .brand-text,
.sidebar.collapsed .hosts-group,
.sidebar.collapsed :deep(section:not(.is-plain) .group-items),
.sidebar.collapsed :deep(.group-title),
.sidebar.collapsed :deep(.group-chevron),
.sidebar.collapsed :deep(.nav-label) {
  display: none;
}
.sidebar.collapsed :deep(.workspace-nav-link),
.sidebar.collapsed :deep(.group-toggle),
.sidebar.collapsed .side-foot .nav-item,
.sidebar.collapsed .notice-btn { justify-content: center; padding: 0; }
.sidebar.collapsed .side-foot .nav-item { height: 42px; margin: 7px 0; width: 100%; }
/* 折叠态只剩图标：描边已经说明选中，再留一根竖条会顶在图标的左边 */
.sidebar.collapsed :deep(.workspace-nav-link.active::before) { display: none; }
.sidebar.collapsed .side-foot .nav-item > span:last-child { display: none; }
.sidebar.collapsed .group-head { justify-content: center; }
.sidebar.collapsed .user-row { margin-inline:0; padding-inline:0; }
.sidebar.collapsed .logout { display:inline-flex; flex:0 0 34px; width:34px; margin:0; }
.side-top {
  display: flex;
  flex-direction: column;
  flex: none;
}

.sidebar > * { position: relative; z-index: 1; }
.brand {
  position: relative;
  display: flex;
  align-items: center;
  gap: 8px;
  height: 49px;
  flex: 0 0 49px;
  padding: 0 12px;
}

.brand-logo {
  font-size: var(--fs-sm);
  line-height: 1;

  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: 7px;
  background: var(--inverse-bg);
  flex: none;
}

.brand-img {
  width: 20px;
  height: 20px;
  object-fit: contain;
  flex: none;
}

.brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1;
  min-width: 0;
}

.brand-name {
  font-size: 22px;
  font-weight: 700;
  color: var(--accent);
  letter-spacing: 0.01em;
}

.brand-mark {
  width: 34px;
  height: 34px;
  flex: 0 0 34px;
  border-radius: 8px;
}

/* 团队切换器：只在团队版出现，个人版没有团队上下文 */
.shell-team {
  position:relative;
  z-index:6;
  flex:none;
  margin:7px 8px 4px;
}
.shell-team-btn {
  display:flex;
  width:100%;
  min-height:55px;
  align-items:center;
  padding:9px;
  border-radius:13px;
  gap:9px;
  text-align:left;
  cursor:pointer;
  color:var(--text);
  font:inherit;
  border:1px solid var(--prism-line);
  background:linear-gradient(117deg,var(--bg-card),color-mix(in srgb,var(--accent-soft) 66%,transparent));
  box-shadow:inset 0 1px var(--prism-edge),0 3px 9px #14356808;
}
.shell-team-btn:hover,.shell-team-btn[aria-expanded=true]{border-color:var(--accent-border)}
.shell-team button:focus-visible{outline:2px solid var(--accent);outline-offset:1px}
.st-mark{display:grid;place-items:center;color:var(--accent);background:var(--accent-soft);width:31px;height:31px;border-radius:10px;flex:none}
.st-main,.tm-name{display:grid;gap:3px;flex:1;min-width:0;font-size:13px;line-height:1.35;overflow-wrap:anywhere;white-space:normal}
.st-main b{font-weight:630}
.st-main small,.tm-name small,.team-list-title{font-size:11.5px;color:var(--text-muted);font-weight:450}
.st-chevron{flex:none;color:var(--text-muted);transition:transform var(--dur-fast) var(--ease-out)}
.st-chevron.open{transform:rotate(180deg)}
.shell-team-menu{
  position:absolute;
  top:calc(100% + 6px);
  left:0;
  width:100%;
  max-height:min(45dvh,360px);
  overflow-y:auto;
  overscroll-behavior:contain;
  padding:6px;
  background:var(--bg-card);
  border:1px solid var(--prism-line);
  border-radius:14px;
  box-shadow:0 14px 32px #17346320,0 2px 6px #15234912;
}
.team-list-title{display:block;padding:5px 9px}
.shell-team-menu button{
  width:100%;display:flex;align-items:center;gap:6px;text-align:left;cursor:pointer;
  background:none;color:var(--text);border:0;border-radius:9px;padding:9px;font:inherit;
}
.shell-team-menu button:hover{background:var(--bg-subtle)}
.shell-team-menu button.on{background:var(--accent-soft);color:var(--accent);font-weight:600}
.sidebar.collapsed .shell-team{margin:5px 0}
.sidebar.collapsed .shell-team-btn{justify-content:center;padding:0;min-height:42px}
.sidebar.collapsed .st-main,.sidebar.collapsed .st-chevron{display:none}
.sidebar.collapsed .shell-team-menu{width:200px}
.nav-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 7px 10px;
  border-radius: var(--r-sm);
  color: var(--text-muted);
  font-size: var(--fs-base);
  cursor: pointer;
  user-select: none;
  transition: background var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

/* 「更多功能」折叠：箭头靠右，展开时旋转 */
.more-caret.open {
  transform: rotate(180deg);
}

/* 折叠项缩进一级，层级一眼看得出来 */
.nav-item.sub {
  padding-left: 34px;
  font-size: var(--fs-sm);
}

.nav-item:hover {
  background: var(--bg-hover);
  color: var(--text);
}

.nav-item.on {
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: var(--fw-strong);
}

.ico {
  width: 16px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  opacity: 0.8;
}

.sidebar :deep(.group), .history-panel :deep(.group) , .history-panel{
  display: flex;
  flex-direction: column;
  min-height: 0;
  margin-bottom: 10px;
}

.sidebar :deep(.group.sessions-group), .history-panel :deep(.group.sessions-group) {
  flex: 1;
  min-height: 60px;
}

.sidebar :deep(.group-head), .history-panel :deep(.group-head) {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 9px 6px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
  font-weight: var(--fw-strong);
  letter-spacing: 0.06em;
}

.sidebar :deep(.group-count), .history-panel :deep(.group-count) {
  font-weight: 400;
}

.sidebar :deep(.session-row), .history-panel :deep(.session-row) {
  display: flex;
  align-items: center;
  gap: 8px;
  user-select: none;
}

/* 多会话并行时，侧栏标出哪几条还在跑 */
.sidebar :deep(.run-dot), .history-panel :deep(.run-dot) {
  width: 6px;
  height: 6px;
  flex: none;
  border-radius: 50%;
  background: var(--green-500);
  box-shadow: 0 0 0 2px rgba(34, 197, 94, 0.18);
}

.sidebar :deep(.session-row.picked), .history-panel :deep(.session-row.picked) {
  background: var(--accent-soft);
  color: var(--text);
}

.sidebar :deep(.pick), .history-panel :deep(.pick) {
  width: 15px;
  height: 15px;
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--border-strong);
  border-radius: 4px;
  background: var(--bg-input);
  color: transparent;
  transition: background var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out),
    color var(--dur-fast) var(--ease-out);
}

.sidebar :deep(.pick.on), .history-panel :deep(.pick.on) {
  background: var(--inverse-bg);
  border-color: var(--inverse-bg);
  color: var(--inverse-fg);
}

.sidebar :deep(.sel-count), .history-panel :deep(.sel-count) {
  color: var(--text);
}

.sidebar :deep(.sel-all), .history-panel :deep(.sel-all) {
  border: 0;
  background: transparent;
  color: var(--accent);
  font: inherit;
  font-weight: 400;
  padding: 0 2px;
  cursor: pointer;
}

.sidebar :deep(.sel-all:hover), .history-panel :deep(.sel-all:hover) {
  text-decoration: underline;
}

.sidebar :deep(.sel-bar), .history-panel :deep(.sel-bar) {
  display: flex;
  gap: 8px;
  margin-top: auto;
  padding: 8px 4px 2px;
  border-top: 1px solid var(--border);
}

.sidebar :deep(.sel-del), .history-panel :deep(.sel-del), .sidebar :deep(.sel-cancel), .history-panel :deep(.sel-cancel) {
  flex: 1;
  height: 28px;
  border-radius: var(--r-sm);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
  border: 1px solid var(--border);
  transition: background var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out),
    border-color var(--dur-fast) var(--ease-out);
}

.sidebar :deep(.sel-del), .history-panel :deep(.sel-del) {
  background: var(--danger);
  border-color: var(--danger);
  color: var(--text-invert);
}

.sidebar :deep(.sel-del:hover:not(:disabled)), .history-panel :deep(.sel-del:hover:not(:disabled)) {
  filter: brightness(0.92);
}

.sidebar :deep(.sel-del:disabled), .history-panel :deep(.sel-del:disabled) {
  opacity: 0.45;
  cursor: not-allowed;
  filter: none;
}

.sidebar :deep(.sel-cancel), .history-panel :deep(.sel-cancel) {
  flex: 0 0 auto;
  padding: 0 14px;
  background: transparent;
  color: var(--text-muted);
}

.sidebar :deep(.sel-cancel:hover), .history-panel :deep(.sel-cancel:hover) {
  background: var(--bg-hover);
  color: var(--text);
}

.refresh {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  background: transparent;
  border: 0;
  border-radius: 6px;
  color: var(--text-faint);
  cursor: pointer;
  padding: 0;
  font-family: inherit;
  transition: background var(--dur-fast) var(--ease-out),
    color var(--dur-fast) var(--ease-out);
}

.refresh:hover {
  background: var(--bg-hover);
  color: var(--text);
}

.sidebar :deep(.group-list), .history-panel :deep(.group-list) {
  overflow: auto;
  min-height: 0;
}

.sidebar :deep(.row), .history-panel :deep(.row) {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 9px;
  border-radius: var(--r-sm);
  cursor: pointer;
  font-size: var(--fs-sm);
  color: var(--text-muted);
  transition: background var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

.sidebar :deep(.row:hover), .history-panel :deep(.row:hover) {
  background: var(--bg-hover);
  color: var(--text);
}

.sidebar :deep(.row.on), .history-panel :deep(.row.on) {
  background: var(--bg-active);
  color: var(--text);
  font-weight: 500;
}

.sidebar :deep(.row-name), .history-panel :deep(.row-name) {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sidebar :deep(.row-time), .history-panel :deep(.row-time) {
  font-size: var(--fs-xs);
  color: var(--text-faint);
  flex: none;
}

.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  /* 中性点：这里只是列表项目符号，不代表主机在线状态。
     用 --success 会被误读成"在线"，与 theme.css「色只表意」冲突。 */
  background: var(--text-faint);
  flex: none;
}

.sidebar :deep(.more), .history-panel :deep(.more) {
  color: var(--accent);
  font-size: var(--fs-xs);
  justify-content: center;
}

.empty-hint {
  padding: 8px 10px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
  line-height: 1.9;
}

.empty-hint a {
  color: var(--accent);
  cursor: pointer;
}

.side-foot {
  flex: none;
  border-top: 1px solid rgb(0 94 235 / 0.1);
  padding: 0 7px;
  margin-top: 4px;
}

.side-foot .nav-item {
  height: 42px;
  margin: 7px 0;
  padding: 0 10px 0 20px;
  border-radius: 4px;
  background: var(--nav-item-bg);
  box-shadow: var(--nav-item-shadow);
  font-size: 14px;
  color: var(--text);
}

.side-foot .welcome-nav-link,
.side-foot .welcome-nav-link:is(:hover, :active, :visited) {
  text-decoration: none;
}
#app-sidebar .side-foot .welcome-nav-link.on {
  background: var(--nav-active);
  color: var(--nav-ink);
  font-weight: var(--fw-strong);
}
.side-foot .welcome-nav-link:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -3px;
}

.notice-wrap {
  position: relative;
  padding: 0;
  margin: 0;
}

.notice-btn {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 42px;
  padding: 0;
  border: 0;
  border-radius: 6px;
  background: var(--nav-item-bg);
  box-shadow: var(--nav-item-shadow);
  color: var(--text);
  font-family: inherit;
  font-size: 13px;
  cursor: pointer;
}

.notice-btn svg {
  width: 20px;
  height: 20px;
}

.notice-btn:hover {
  background: var(--bg-hover);
  color: var(--text);
}

.notice-badge {
  position: absolute;
  top: 5px;
  left: 50%;
  margin-left: 4px;
  min-width: 17px;
  height: 17px;
  padding: 0 4px;
  border-radius: 999px;
  background: var(--badge-bg);
  color: var(--badge-fg);
  font-size: 10px;
  line-height: 17px;
  text-align: center;
}

.notice-item.unread {
  background: var(--accent-soft);
}

.user-row {
  box-sizing: border-box;
  display: flex;
  align-items: center;
  margin: 8px -7px 0;
  min-height: 48px;
  border-top: 1px solid var(--card-border);
}

.logout {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 40px;
  width: 40px;
  height: 48px;
  margin-left: auto;
  background: transparent;
  border: 0;
  border-left: 1px solid var(--card-border);
  color: var(--text);
  cursor: pointer;
  padding: 0;
  font-family: inherit;
}

.logout:hover {
  color: var(--danger);
  background: var(--bg-hover);
}

.logout:focus-visible { outline: 2px solid var(--accent); outline-offset: -3px; }

.main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.tab-toggle { position:relative; }
.tab-count { position:absolute; right:-3px; top:-3px; padding:0 3px; border-radius:8px; min-width:14px; font:600 10px/14px var(--font-sans); background:var(--accent-soft); color:var(--accent); }
</style>

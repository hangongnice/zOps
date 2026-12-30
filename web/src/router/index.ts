import { rememberListScroll, scrollBehavior } from './listScroll'
import { installChunkRecovery } from './chunkRecovery'
import { createRouter, createWebHistory } from 'vue-router'
import { workspaceBase } from '@/utils/workspace'
import { welcomeHidden } from '@/utils/welcomePreference'
import { useAuthStore } from '@/stores/auth'
import { useEdition } from '@/composables/useEdition'

const router = createRouter({
  history: createWebHistory(workspaceBase),
  scrollBehavior,
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('@/views/auth/LoginView.vue')
    },
    {
      path: '/register',
      name: 'register',
      component: () => import('@/views/auth/RegisterView.vue')
    },
    {
      path: '/reset-password',
      name: 'reset-password',
      component: () => import('@/views/auth/ResetPasswordView.vue')
    },
    {
      path: '/',
      component: () => import('@/layouts/BasicLayout.vue'),
      redirect: '/overview',
      children: [
        {
          path: 'overview',
          name: 'overview',
          component: () => import('@/ridge/Dashboard.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'monitor-wall',
          name: 'monitor-wall',
          component: () => import('@/views/host/MonitorWallView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'diagnose',
          name: 'diagnose',
          component: () => import('@/views/agent/DiagnoseView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'experts',
          name: 'experts',
          component: () => import('@/views/agent/ExpertsView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'versions',
          name: 'versions',
          component: () => import('@/views/agent/FileVersionView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'releases',
          name: 'releases',
          component: () => import('@/views/deploy/ReleaseWorkspaceView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'schedules',
          name: 'schedules',
          component: () => import('@/views/deploy/ScheduleView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'script-library',
          name: 'script-library',
          component: () => import('@/views/deploy/ScriptLibraryView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'notices',
          name: 'notices',
          component: () => import('@/views/team/InboxView.vue'),
          meta: { requiresAuth: true }
        },
        {
          path: 'audit',
          name: 'audit',
          component: () => import('@/views/team/AuditView.vue'),
          meta: { requiresAuth: true }
        },
        {
          path: 'analytics',
          name: 'analytics',
          component: () => import('@/views/admin/AdminAnalyticsView.vue'),
          meta: { requiresAuth: true, role: 'admin' }
        },
        {
          path: 'models',
          name: 'models',
          component: () => import('@/views/admin/AdminModelsView.vue'),
          meta: { requiresAuth: true, role: 'admin' }
        },
        {
          path: 'website-clusters',
          name: 'website-clusters',
          component: () => import('@/views/deploy/WebsiteClusterView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'hosts',
          name: 'hosts',
          component: () => import('@/views/host/HostListView.vue'),
          props: { ridge: true },
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          // 主机详情：指标曲线、资产信息与该主机的告警记录
          path: 'hosts/:id',
          name: 'host-detail',
          component: () => import('@/views/host/HostDetailView.vue'),
          props: { ridge: true },
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          // 容器管理：只读展示被管主机上的 docker 容器与镜像
          path: 'containers',
          name: 'containers',
          component: () => import('@/views/deploy/ContainerManageView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'k8s',
          name: 'k8s',
          component: () => import('@/views/k8s/K8sView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          // 虚拟机：通过 SSH 调 virsh 管理 KVM
          path: 'vms',
          name: 'vms',
          component: () => import('@/views/deploy/VirtualMachineView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          // 应用商店：按内置清单把常用服务部署成 docker compose 项目
          path: 'apps',
          name: 'apps',
          component: () => import('@/views/deploy/AppStoreView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          // 工具箱：主机基础配置（DNS / hosts / 主机名 / 时区）
          path: 'toolbox',
          name: 'toolbox',
          component: () => import('@/views/deploy/ToolboxView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'model-settings',
          name: 'model-settings',
          component: () => import('@/views/agent/ModelSettingsView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          // 网站：只管平台自己建的 nginx 站点（/etc/nginx/conf.d/aiops-*.conf）
          path: 'websites',
          name: 'websites',
          component: () => import('@/views/deploy/WebsiteView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'websites/certificates',
          name: 'website-certificates',
          component: () => import('@/views/deploy/WebsiteView.vue'),
          props: { section: 'certs' },
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'websites/caddy',
          name: 'website-caddy',
          component: () => import('@/views/services/ManagedServiceView.vue'),
          props: { service: 'caddy' },
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'websites/templates',
          name: 'website-templates',
          component: () => import('@/views/deploy/WebsiteTemplatesView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'websites/runtimes',
          name: 'website-runtimes',
          component: () => import('@/views/deploy/WebsiteRuntimesView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'databases',
          name: 'databases',
          component: () => import('@/views/deploy/DatabaseView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'database-wall',
          name: 'database-wall',
          component: () => import('@/views/deploy/DatabaseWallView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'monitor',
          name: 'monitor',
          component: () => import('@/views/host/MonitorView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'processes',
          name: 'processes',
          component: () => import('@/views/host/ProcessView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'disks',
          name: 'disks',
          component: () => import('@/views/host/DiskView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'firewall',
          name: 'firewall',
          component: () => import('@/views/host/FirewallView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'service-management',
          name: 'service-management',
          redirect: to => {
            const { tab, ...query } = to.query
            if (tab === 'caddy') return { name: 'website-caddy', query, hash: to.hash }
            if (tab === 'tomcat') return { name: 'website-runtimes', query: { ...query, type: 'java', section: 'tomcat' }, hash: to.hash }
            return { name: 'releases', query: { ...query, tab: 'jenkins' }, hash: to.hash }
          },
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'ssh-management',
          name: 'ssh-management',
          component: () => import('@/views/host/SshManageView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          // 文件共享：SMB / WebDAV / FTP 的查看与受控写入。
          // 写操作只动平台自己建的配置，参数校验与审计在后端 ShareService 里。
          path: 'file-share',
          name: 'file-share',
          component: () => import('@/views/host/FileShareView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          // 告警中心是共享页：普通用户看自己主机的告警，管理员在这里管理全局规则。
          // 不写 role，两个角色都能直接打开；规则接口本身仍由后端只放行管理员。
          path: 'alerts',
          name: 'alerts',
          component: () => import('@/views/team/AlertCenterView.vue'),
          meta: { requiresAuth: true }
        },
        {
          path: 'groups',
          name: 'groups',
          component: () => import('@/views/host/HostGroupView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          // 「集群」是「资源对象」的一种类型（type=CLUSTER）。
          // 以前这里是一个独立页面，但它是资源对象页的严格子集 ——
          // 用户在资源对象页建了业务对象，回头去「集群管理」却找不到。
          // 现在统一到一个入口，老链接重定向过去而不是 404。
          // 角色限制跟目标页（groups，普通用户可见）走，redirect 目标自己的 meta 生效。
          path: 'clusters',
          redirect: { name: 'groups' },
          meta: { requiresAuth: true }
        },
        {
          path: 'terminal',
          name: 'terminal',
          component: () => import('@/views/host/TerminalView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'inspection',
          name: 'inspection',
          component: () => import('@/views/deploy/ScheduleView.vue'),
          props: { inspectionOnly: true },
          meta: { requiresAuth: true, role: 'user' },
        },
        {
          path: 'automation-runs',
          name: 'automation-runs',
          component: () => import('@/views/deploy/AutomationRunsView.vue'),
          meta: { requiresAuth: true, role: 'user' },
        },
        {
          path: 'inspection-policies',
          name: 'inspection-policies',
          redirect: { name: 'inspection' },
        },
        {
          path: 'memory',
          name: 'memory',
          component: () => import('@/views/agent/MemoryView.vue'),
          meta: { requiresAuth: true }
        },
        {
          // 注册后的自动入口与侧栏的手动入口共用快速上手页。
          path: 'welcome',
          name: 'welcome',
          component: () => import('@/views/auth/WelcomeView.vue'),
          meta: { requiresAuth: true }
        },
        {
          path: 'host-exec',
          name: 'host-exec',
          component: () => import('@/views/host/HostExecView.vue'),
          meta: { requiresAuth: true, role: 'user' }
        },
        {
          path: 'users',
          name: 'users',
          component: () => import('@/views/admin/UserListView.vue'),
          meta: { requiresAuth: true, role: 'admin' }
        },
        // ==================== 团队版路由（个人版隐藏） ====================
        {
          path: 'team-overview',
          name: 'team-overview',
          component: () => import('@/views/team/TeamOverviewView.vue'),
          meta: { requiresAuth: true, edition: 'enterprise' }
        },
        {
          path: 'approvals',
          name: 'approvals',
          component: () => import('@/views/team/ApprovalCenterView.vue'),
          meta: { requiresAuth: true, edition: 'enterprise' }
        },
        {
          path: 'teams',
          name: 'teams',
          component: () => import('@/views/team/TeamManageView.vue'),
          // 不加 role:'user'：团队版里管理员也要能进团队管理
          meta: { requiresAuth: true, edition: 'enterprise' }
        },
        {
          path: 'notifications',
          name: 'notifications',
          redirect: { name: 'notices' },
          meta: { requiresAuth: true, edition: 'enterprise' }
        },
        // ==================== 团队版路由结束 ====================
        {
          // 平台级部署审批已取消：旧收藏与旧链接统一送到团队审批中心，
          // 不再保留会发放全局/永久授权的页面。
          path: 'deploy-grants',
          redirect: { name: 'approvals' }
        },
        {
          path: 'permissions',
          name: 'permissions',
          component: () => import('@/views/admin/PermissionSettingsView.vue'),
          meta: { requiresAuth: true, role: 'admin' }
        },
        {
          path: 'punishments',
          name: 'punishments',
          component: () => import('@/views/admin/PunishmentView.vue'),
          meta: { requiresAuth: true, role: 'admin' }
        },
        {
          path: 'platform',
          name: 'platform',
          component: () => import('@/views/admin/AdminOverviewView.vue'),
          meta: { requiresAuth: true, role: 'admin' }
        },
        {
          path: 'security',
          name: 'security',
          component: () => import('@/views/admin/AdminSecurityView.vue'),
          meta: { requiresAuth: true, role: 'admin' }
        },
        {
          path: 'terminal-sessions',
          name: 'terminal-sessions',
          component: () => import('@/views/admin/AdminTerminalView.vue'),
          // 堡垒机页面按「可见范围」工作：平台管理员全局、团队管理员本团队、
          // 普通成员只看自己的记录。页面可达，实际范围由接口逐次判定。
          meta: { requiresAuth: true }
        },
        {
          path: 'settings',
          name: 'settings',
          component: () => import('@/views/team/SettingView.vue'),
          meta: { requiresAuth: true }
        },
        {
          // 兜底路由：以前访问不存在的地址会渲染一整页空白，没有任何可操作的出口
          path: ':pathMatch(.*)*',
          name: 'not-found',
          component: () => import('@/views/auth/NotFoundView.vue'),
          meta: { requiresAuth: true }
        }
      ]
    }
  ]
})

/**
 * 谁能看哪个页面，写在那个页面自己的路由 meta 里。
 *
 * <p>以前这里是两份平行的名单（ADMIN_ONLY_ROUTES / USER_ONLY_ROUTES），
 * 和路由表分开维护。漏写一份的代价很具体：
 * 管理员点进 experts 会吃后端 403 并看到整页空白（该页没有 403 分支）；
 * 普通用户点进 deploy-grants 会看到「没有待审批的申请」这种看起来完全正常的空页。
 *
 * <p>现在权限跟着页面走：新增页面时在 meta 上写 role 就行，
 * 不会再出现「加了页面忘了加名单」的情况。
 *
 * <p>注意 {@code notices} 刻意不写 role：右上角的消息铃对所有角色可见。
 */
router.beforeEach((to) => {
  const auth = useAuthStore()

  if (to.meta.requiresAuth && !auth.loggedIn) {
    return { name: 'login', query: { returnTo: to.path } }
  }

  // 个人版没有角色：任何账号都按普通用户走界面。
  // 团队版的平台管理员才是「管理后台」身份；团队内的 ADMIN 不算平台管理员。
  const personalMode = useEdition().personal.value
  const enterpriseAdmin = auth.admin && useEdition().enterprise.value
  if (to.name === 'welcome' && to.query.entry === 'auto' && welcomeHidden()) {
    return { name: enterpriseAdmin ? 'platform' : 'overview', replace: true }
  }

  // 兼容旧模型入口：模型设置已独立成页，团队管理员进入平台模型管理。
  if (to.name === 'settings' && to.query.section === 'model') {
    const query = { ...to.query }
    delete query.section
    return { name: enterpriseAdmin ? 'models' : 'model-settings', query, hash: to.hash, replace: true }
  }

  if ((to.name === 'login' || to.name === 'register') && auth.loggedIn) {
    return { name: enterpriseAdmin ? 'platform' : 'overview' }
  }

  // 团队版专属页面：个人版直接回总览，避免出现"点进去全是团队功能"的错位
  if (to.meta.edition === 'enterprise' && personalMode) {
    return { name: 'overview' }
  }

  // role: 'user' 是运维功能页（概览、诊断台、主机、容器、数据库、巡检、终端等）。
  // 平台管理员不再被整体挡在运维页外：能不能动某台主机由服务端按主机归属与
  // 所属团队角色逐台判定。前端保留页面可达，越权由接口 403 明确提示。
  // 告警中心刻意不写 role（共享页）：管理员需要它来管规则。
  // role: 'admin' 只给团队版平台管理员：个人版没有后台分区，管理员页一律回业务界面。
  if (to.meta.role === 'admin' && useEdition().edition.value && !enterpriseAdmin) {
    return { name: 'overview' }
  }
  return true
})

router.afterEach(rememberListScroll)
window.addEventListener('zops:started', () => installChunkRecovery(router), { once: true })

export default router

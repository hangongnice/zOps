import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'
import { useEdition } from '@/composables/useEdition'
import router from './index'
import { setWelcomeHidden } from '@/utils/welcomePreference'

vi.mock('@/layouts/BasicLayout.vue', () => ({ default: {} }))
vi.mock('@/views/auth/LoginView.vue', () => ({ default: {} }))
vi.mock('@/views/host/HostGroupView.vue', () => ({ default: {} }))
vi.mock('@/views/admin/AdminOverviewView.vue', () => ({ default: {} }))
vi.mock('@/views/team/AlertCenterView.vue', () => ({ default: {} }))
vi.mock('@/views/host/OverviewView.vue', () => ({ default: {} }))

/**
 * 角色矩阵必须和 service 端保持一致：
 * - 普通用户：运维页（主机、容器、数据库、监控……）+ 告警中心
 * - 管理员：管理台 + 告警中心（管理全局规则），但不直接进运维页
 *
 * 服务端 AuthInterceptor 对管理员的 /api/hosts、/api/agent、/api/ops、
 * /api/host-groups 一律 403。前端如果放行，就会出现"点进去整页空白"的死入口。
 */
describe('路由角色矩阵', () => {
  beforeEach(async () => {
    localStorage.clear()
    setActivePinia(createPinia())
    useEdition().setPlatformMode('enterprise')
    await router.replace('/login')
  })

  it('普通用户进入资源对象页面', async () => {
    useAuthStore().setLogin('user')
    await router.push('/clusters')
    expect(router.currentRoute.value.name).toBe('groups')
  })

  it('按账号跳过快速上手的自动入口，手动打开仍然可用', async () => {
    const auth = useAuthStore()
    auth.setLogin('alice')
    setWelcomeHidden(true)
    await router.push('/welcome?entry=auto')
    expect(router.currentRoute.value.name).toBe('overview')
    await router.push('/welcome')
    expect(router.currentRoute.value.name).toBe('welcome')
    auth.setLogin('bob')
    await router.push('/welcome?entry=auto')
    expect(router.currentRoute.value.name).toBe('welcome')
  })

  it('管理员进入旧的集群地址同样落到资源对象页', async () => {
    useAuthStore().setLogin('admin', undefined, true)
    await router.push('/clusters')
    // 新规则：平台管理员也能进自己获准的运维页面，不再一律送回平台看板
    expect(router.currentRoute.value.name).toBe('groups')
  })

  it('管理员可以直接打开告警中心管理规则', async () => {
    useAuthStore().setLogin('admin', undefined, true)
    await router.push('/alerts')
    expect(router.currentRoute.value.name).toBe('alerts')
  })

  it('普通用户也可以打开告警中心看自己的告警', async () => {
    useAuthStore().setLogin('user')
    await router.push('/alerts')
    expect(router.currentRoute.value.name).toBe('alerts')
  })

  it.each([
    ['/hosts', 'hosts'],
    ['/website-clusters', 'website-clusters'],
    ['/websites/certificates', 'website-certificates'],
    ['/websites/templates', 'website-templates'],
    ['/websites/runtimes', 'website-runtimes'],
    ['/hosts/1', 'host-detail'],
    ['/containers', 'containers'],
    ['/databases', 'databases'],
    ['/monitor', 'monitor'],
    ['/processes', 'processes'],
    ['/disks', 'disks'],
    ['/firewall', 'firewall'],
    ['/ssh-management', 'ssh-management'],
    ['/service-management?tab=jenkins', 'releases'],
    ['/websites/caddy', 'website-caddy'],
    ['/file-share', 'file-share'],
  ])('管理员可以直接打开运维页 %s，越权由服务端逐台判定', async (path, expected) => {
    useAuthStore().setLogin('admin', undefined, true)
    await router.push(path)
    expect(router.currentRoute.value.name).toBe(expected)
  })

  it('普通用户直接访问管理台会被送回总览', async () => {
    useAuthStore().setLogin('user')
    await router.push('/users')
    expect(router.currentRoute.value.name).toBe('overview')
  })

  it('未登录时仍跳转到登录页面', async () => {
    await router.push('/clusters')
    expect(router.currentRoute.value.name).toBe('login')
  })

  it.each([
    ['jenkins', 'releases', { host: '3', tab: 'jenkins' }],
    ['caddy', 'website-caddy', { host: '3' }],
    ['tomcat', 'website-runtimes', { host: '3', type: 'java', section: 'tomcat' }],
  ])('旧服务链接 %s 保留主机并进入所属模块', async (tab, name, query) => {
    useAuthStore().setLogin('user')
    await router.push(`/service-management?tab=${tab}&host=3`)
    expect(router.currentRoute.value.name).toBe(name)
    expect(router.currentRoute.value.query).toEqual(query)
  })

  it('未登录不能通过旧服务链接绕过认证', async () => {
    await router.push('/service-management?tab=caddy&host=3')
    expect(router.currentRoute.value.name).toBe('login')
  })

  // 没有「所有者」这一说：只看是否平台管理员 + 当前版本
  it.each([
    [false, 'enterprise', 'model-settings'],
    [true, 'enterprise', 'models'],
    [true, 'personal', 'model-settings'],
    [false, 'personal', 'model-settings'],
  ] as const)('旧模型入口按身份和版本跳转：%s/%s', async (admin, mode, target) => {
    useEdition().setPlatformMode(mode)
    useAuthStore().setLogin('tester', undefined, admin)
    await router.push('/settings?section=model&from=guide#web-search')
    expect(router.currentRoute.value.name).toBe(target)
    expect(router.currentRoute.value.query).toEqual({ from: 'guide' })
    expect(router.currentRoute.value.hash).toBe('#web-search')
  })
})

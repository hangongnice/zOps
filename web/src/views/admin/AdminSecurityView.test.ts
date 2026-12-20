import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'

const getAdminSecurity = vi.fn()

vi.mock('@/api/admin', () => ({
  getAdminSecurity: () => getAdminSecurity(),
}))

vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))

import AdminSecurityView from '@/views/admin/AdminSecurityView.vue'

const EMPTY = {
  score: 100,
  grade: '优秀',
  issues: [],
  blockedTop: [],
  rejectReasons: [],
  accounts: {
    pendingPasswordChange: [],
    longInactive: [],
    disabled: [],
    adminCount: 2,
  },
  sensitiveActions: [],
  quota: {
    todayRequests: 0,
    todayTokens: 0,
    requestLimit: 0,
    tokenLimit: 0,
    ratePerMinute: 0,
    maxUsagePct: 0,
  },
}

function mountPage() {
  return mount(AdminSecurityView, {
    global: { directives: { loading: {} } },
  })
}

describe('安全中心', () => {
  beforeEach(() => {
    getAdminSecurity.mockReset()
  })

  it('满分时显示评分与无风险提示', async () => {
    getAdminSecurity.mockResolvedValue({ code: 0, data: EMPTY })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('100')
    expect(wrapper.text()).toContain('优秀')
    expect(wrapper.text()).toContain('未发现明显风险')
    expect(wrapper.text()).toContain('敏感操作流水')

    wrapper.unmount()
  })

  it('有风险时渲染问题清单与拦截排行', async () => {
    getAdminSecurity.mockResolvedValue({
      code: 0,
      data: {
        ...EMPTY,
        score: 65,
        grade: '需关注',
        issues: [
          {
            level: 'danger',
            title: '审批模式为全自动执行',
            detail: 'AI 可以跳过人工确认直接执行命令',
            route: 'settings',
          },
        ],
        blockedTop: [{ command: 'rm -rf /tmp/x', count: 3 }],
        rejectReasons: [{ reason: '模式拦截（default）：危险操作', count: 3 }],
      },
    })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('需关注')
    expect(wrapper.text()).toContain('审批模式为全自动执行')
    expect(wrapper.text()).toContain('rm -rf /tmp/x')
    expect(wrapper.text()).toContain('模式拦截')

    wrapper.unmount()
  })

  it('非管理员访问时显示 403 提示', async () => {
    getAdminSecurity.mockResolvedValue({ code: 403, message: '只有管理员可以查看安全中心' })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('只有管理员可以查看安全中心')

    wrapper.unmount()
  })
})

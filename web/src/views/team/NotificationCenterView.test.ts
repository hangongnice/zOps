// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import type { NotificationItem } from '@/api/notification'

// http 层会把带 body 的 HTTP 403/500 还原成正常响应（code 非 0），
// 所以这些用例都用"resolve 非零 code"来代表服务端拒绝，而不是 catch。
const api = vi.hoisted(() => ({
  getNotificationPage: vi.fn(),
  markNotificationsRead: vi.fn(),
  markAllRead: vi.fn(),
  deleteNotification: vi.fn(),
  openNotificationSocket: vi.fn(),
}))
const msg = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }))

vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ admin: true }) }))
vi.mock('@/api/notification', () => api)
vi.mock('@/api/team',()=>({getMyTeams:async()=>({code:0,data:[{id:3,name:'生产组',myRole:'ADMIN'}]})}))
vi.mock('@/api/teamInbox',()=>({tasks:async()=>({code:0,data:{total:1,items:[{kind:'QUOTA',refId:42,teamId:3,teamName:'生产组',label:'待审批',createdAt:'2026-12-14T01:00:00Z'}]}})}))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: msg }))
vi.mock('@/composables/useEdition', async () => {
  const { ref } = await import('vue')
  return { useEdition: () => ({ personal: ref(false) }) }
})

import NotificationCenterView from '@/views/team/NotificationCenterView.vue'

const item = (id: number, read = false) => ({
  id,
  type: 'SYSTEM' as const,
  title: `通知 ${id}`,
  content: '',
  teamId: null,
  teamName: null,
  scope: 'PERSONAL' as const,
  read,
  createdAt: '2026-11-15T10:00:00Z',
})

const stubs = {
  RouterLink: { props: ['to'], template: '<a :data-route="to.name"><slot /></a>' },
  HandoffDetailDialog: { props: ['modelValue', 'handoffId'], template: '<div v-if="modelValue" :data-handoff-id="handoffId">交接详情</div>' },
}

const mounted: Array<ReturnType<typeof mount>> = []
let stored: NotificationItem[] = []
async function page(items: NotificationItem[] = [item(1), item(2)], expandFirst = true) {
  stored = items
  api.getNotificationPage.mockImplementation(async (beforeId?: number) => {
    const rows = items.filter(row => beforeId == null || BigInt(row.id) < BigInt(beforeId))
    return { code: 0, data: { items: rows.slice(0, 50), nextBeforeId: rows.length > 50 ? rows[49].id : null,
      unreadCount: items.filter(row => !row.read).length } }
  })
  const wrapper = mount(NotificationCenterView, {
    global: { stubs, directives: { loading: {} } },
  })
  mounted.push(wrapper)
  await flushPromises()
  if (expandFirst && wrapper.find('.notification-summary').exists()) {
    await wrapper.get('.notification-summary').trigger('click')
  }
  return wrapper
}
function byText(wrapper: ReturnType<typeof mount>, label: string) {
  const btn = wrapper.findAll('button').find((b) => b.text() === label)
  if (!btn) throw new Error(`找不到按钮：${label}`)
  return btn
}
beforeEach(() => {
  vi.resetAllMocks()
  api.markNotificationsRead.mockImplementation(async ({ notificationIds }: { notificationIds: NotificationItem["id"][] }) => {
    for (const row of stored) if (notificationIds.includes(row.id)) row.read = true
    return { code: 0 }
  })
  api.deleteNotification.mockImplementation(async (id: number) => {
    const index = stored.findIndex(row => row.id === id)
    if (index >= 0) stored.splice(index, 1)
    return { code: 0 }
  })
  api.openNotificationSocket.mockReturnValue({ close: vi.fn() })
})
afterEach(() => mounted.splice(0).forEach((wrapper) => wrapper.unmount()))

describe('通知中心的写操作以服务端 code 为准', () => {
  it('新版按团队查询，独立待办不显示删除或全部已读', async()=>{
    api.getNotificationPage.mockResolvedValue({code:0,data:{items:[item(1)],matchedUnreadCount:1,throughId:1,unreadCount:1,nextBeforeId:null}})
    const wrapper=mount(NotificationCenterView,{global:{stubs}})
    mounted.push(wrapper)
    await flushPromises()
    await wrapper.get('select[aria-label="团队范围"]').setValue('3')
    await flushPromises()
    expect(api.getNotificationPage).toHaveBeenLastCalledWith(undefined,expect.objectContaining({teamId:3}))
    await byText(wrapper,'待我处理 1').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('额度申请 #42')
    expect(wrapper.text()).not.toContain('全部标为已读')
    expect(wrapper.text()).not.toContain('删除')
  })

  it('使用全局未读数并通过游标读取第 51 条，标记后刷新计数', async () => {
    const wrapper = await page(Array.from({ length: 51 }, (_, i) => item(51 - i, i < 50)), false)
    expect(wrapper.text()).toContain('1 条未读')
    expect(byText(wrapper, '全部标为已读').attributes('disabled')).toBeUndefined()
    await byText(wrapper, '加载更多').trigger('click')
    await flushPromises()
    expect(api.getNotificationPage).toHaveBeenLastCalledWith(2)
    await byText(wrapper, '只看未读').trigger('click')
    expect(wrapper.get('.notification-detail h2').text()).toBe('通知 1')
    await byText(wrapper, '标为已读').trigger('click')
    await flushPromises()
    expect(api.markNotificationsRead).toHaveBeenCalledWith({ notificationIds: [1] })
    expect(byText(wrapper, '全部标为已读').attributes('disabled')).toBeDefined()
  })
  it('默认展示首条详情，切换和预览不改已读', async () => {
    const wrapper = await page([item(1), item(2)], false)
    expect(wrapper.get('.notification-detail h2').text()).toBe('通知 1')
    await wrapper.findAll('.notification-summary')[1]!.trigger('click')
    expect(wrapper.get('.notification-detail h2').text()).toBe('通知 2')
    expect(api.markNotificationsRead).not.toHaveBeenCalled()
  })

  it('从安全事件正文取真实次数，保留额外原文和管理员入口', async () => {
    const wrapper = await page([{ ...item(1), title: '安全告警：护栏连续拦截', content: '账号「alice」10 分钟内被护栏拦截 14 次。详情见安全中心。' },
      { ...item(2), title: '安全告警：护栏连续拦截', content: '账号「bob」10 分钟内被护栏拦截 5 次。附加原因。' }])
    expect(wrapper.get('.metric').text()).toContain('14 次')
    expect(wrapper.get('.notification-preview').text()).toContain('alice · 10 分钟内拦截 14 次')
    expect(wrapper.get('.notification-detail [data-route="security"]').text()).toBe('查看安全中心')
    await wrapper.findAll('.notification-summary')[1]!.trigger('click')
    expect(wrapper.get('.notification-text').text()).toContain('附加原因。')
  })

  it('突出账号、主机、命令和风险词，同时保持正文原样并转义 HTML', async () => {
    const content = '账号 [demoops] 执行了高危命令：主机 #15 · systemd-detect-virt（硬拒绝）。\n原始判定：命令 \'systemd-detect-virt\' 被拦截。<img src=x onerror=alert(1)>'
    const wrapper = await page([{ ...item(1), content }])
    const body = wrapper.get('.notification-text')
    expect(body.element.textContent).toBe(content)
    expect(body.get('.notification-key.account').text()).toBe('账号 [demoops]')
    expect(body.get('.notification-key.asset').text()).toBe('主机 #15')
    expect(body.findAll('.notification-key.command').map((part) => part.text())).toEqual([
      '· systemd-detect-virt', "'systemd-detect-virt'",
    ])
    expect(body.findAll('.notification-key.risk').map((part) => part.text())).toEqual(['高危', '硬拒绝', '被拦截'])
    expect(body.find('img').exists()).toBe(false)
  })

  it('系统和团队正文按文本显示，公告保留安全格式和可独立访问的链接', async () => {
    const raw = `主机 <node> & "name" 'x' &lt;原文&gt;`
    const wrapper = await page([
      { ...item(1), type: 'ALERT', content: raw, contentIsHtml: false },
      { ...item(2), type: 'TEAM', content: raw, contentIsHtml: false },
      { ...item(3), content: '<p>公告 <strong>加粗</strong> <a href="https://example.com">链接</a><img src=x onerror="alert(1)"></p>', contentIsHtml: true },
    ], false)
    expect(wrapper.findAll('.notification-preview')[0]!.text()).toBe(raw)
    await wrapper.findAll('.notification-summary')[0]!.trigger('click')
    expect(wrapper.get('.notification-text').text()).toBe(raw)
    expect(wrapper.find('.notification-text node').exists()).toBe(false)
    await wrapper.findAll('.notification-summary')[1]!.trigger('click')
    expect(wrapper.get('.notification-text').text()).toBe(raw)
    await wrapper.findAll('.notification-summary')[2]!.trigger('click')
    expect(wrapper.get('.notification-text strong').text()).toBe('加粗')
    expect(wrapper.get('.notification-text a').element.closest('button')).toBeNull()
    expect(wrapper.get('.notification-text img').attributes('onerror')).toBeUndefined()
  })

  it('普通正文保持普通文本，切换详情后更新高亮', async () => {
    const wrapper = await page([
      { ...item(1), content: '本次巡检已完成，请查看巡检记录。' },
      { ...item(2), content: '主机 #27 服务处于 disabled+inactive 状态。' },
    ])
    expect(wrapper.findAll('.notification-text .notification-key')).toHaveLength(0)
    await wrapper.findAll('.notification-summary')[1]!.trigger('click')
    expect(wrapper.get('.notification-text .asset').text()).toBe('主机 #27')
    expect(wrapper.findAll('.notification-text .risk').map((part) => part.text())).toEqual(['disabled', 'inactive'])
  })

  it('选择通知只切换详情，搜索和未读筛选共同生效', async () => {
    const wrapper = await page([
      { ...item(1, true), title: '系统更新', content: '已完成维护' },
      { ...item(2), title: '巡检异常', content: 'Debian 主机', teamName: '运维组' },
      { ...item(3), type: 'TEAM', title: '团队加入', content: '新成员已加入' },
    ])
    await wrapper.findAll('.notification-summary')[1]!.trigger('click')
    expect(wrapper.get('.notification-detail').text()).toContain('Debian 主机')
    expect(api.markNotificationsRead).not.toHaveBeenCalled()

    await wrapper.get('input[aria-label="搜索通知"]').setValue('运维组')
    expect(wrapper.findAll('.notification-row')).toHaveLength(1)
    await byText(wrapper, '只看未读').trigger('click')
    expect(wrapper.findAll('.notification-row')).toHaveLength(1)
    await byText(wrapper, '团队').trigger('click')
    expect(wrapper.findAll('.notification-row')).toHaveLength(0)
  })

  it('筛选后同步选择匹配项', async () => {
    const wrapper = await page()
    await wrapper.get('input[aria-label="搜索通知"]').setValue('通知 2')
    expect(wrapper.get('.notification-detail h2').text()).toBe('通知 2')
    expect(wrapper.findAll('.notification-row')).toHaveLength(1)
  })

  it('未读筛选中的当前通知读完后消失，其余通知保留摘要', async () => {
    const wrapper = await page()
    await byText(wrapper, '只看未读').trigger('click')
    await byText(wrapper, '标为已读').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('.notification-row')).toHaveLength(1)
    expect(wrapper.get('.notification-summary').text()).toContain('通知 2')
    expect(wrapper.get('.notification-detail h2').text()).toBe('通知 2')
  })

  it('删除选中的通知后展示剩余通知，清除搜索恢复列表', async () => {
    const wrapper = await page()
    await wrapper.findAll('.notification-summary')[1]!.trigger('click')
    await byText(wrapper, '删除').trigger('click')
    await flushPromises()
    expect(wrapper.get('.notification-summary').text()).toContain('通知 1')
    expect(wrapper.get('.notification-detail h2').text()).toBe('通知 1')
    await wrapper.get('input[aria-label="搜索通知"]').setValue('找不到的通知')
    expect(wrapper.text()).toContain('无符合条件的通知')
    expect(wrapper.find('.notification-detail').exists()).toBe(false)
    await byText(wrapper, '清除筛选').trigger('click')
    expect(wrapper.findAll('.notification-row')).toHaveLength(1)
  })

  it('交接通知打开同一条记录', async () => {
    const wrapper = await page([{ ...item(1), type: 'HANDOFF', content: '42', handoffId: 42 }])
    await byText(wrapper, '查看交接').trigger('click')
    expect(wrapper.find('[data-handoff-id="42"]').exists()).toBe(true)
  })
  it('标为已读 code 403 时不改本地状态，并提示后端中文原因', async () => {
    api.markNotificationsRead.mockResolvedValue({ code: 403, message: '这条通知不属于你' })
    const wrapper = await page()

    await byText(wrapper, '标为已读').trigger('click')
    await flushPromises()

    expect(wrapper.get('.notification-row').classes()).toContain('unread')
    expect(msg.error).toHaveBeenCalledWith('这条通知不属于你')
    expect(msg.success).not.toHaveBeenCalled()
  })

  it('全部标为已读 code 500 时保留未读计数，不提示成功', async () => {
    api.markAllRead.mockResolvedValue({ code: 500, message: '服务端处理失败，请稍后重试' })
    const wrapper = await page()

    expect(wrapper.text()).toContain('2 条未读')
    await byText(wrapper, '全部标为已读').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('2 条未读')
    expect(msg.error).toHaveBeenCalledWith('服务端处理失败，请稍后重试')
    expect(msg.success).not.toHaveBeenCalled()
  })

  it('删除 code 403 时记录仍在列表里，不提示成功', async () => {
    api.deleteNotification.mockResolvedValue({ code: 403, message: '没有权限删除这条通知' })
    const wrapper = await page([item(9)])

    await byText(wrapper, '删除').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('通知 9')
    expect(msg.error).toHaveBeenCalledWith('没有权限删除这条通知')
    expect(msg.success).not.toHaveBeenCalled()
  })

  it('成功时只在 code 0 后才改本地状态', async () => {
    const wrapper = await page([item(9)])

    await byText(wrapper, '标为已读').trigger('click')
    await flushPromises()
    expect(wrapper.get('.notification-row').classes()).not.toContain('unread')

    await byText(wrapper, '删除').trigger('click')
    await flushPromises()
    expect(wrapper.text()).not.toContain('通知 9')
    expect(msg.success).toHaveBeenCalledWith('已删除')
  })

  it('请求未返回期间按钮禁用，重复点击不会并发打同一个接口', async () => {
    let resolve!: (v: { code: number }) => void
    api.markNotificationsRead.mockReturnValue(new Promise((r) => (resolve = r)))
    const wrapper = await page([item(9)])

    await byText(wrapper, '标为已读').trigger('click')
    expect(byText(wrapper, '标为已读').attributes('disabled')).toBeDefined()

    await byText(wrapper, '标为已读').trigger('click')
    expect(api.markNotificationsRead).toHaveBeenCalledTimes(1)

    resolve({ code: 0 })
    await flushPromises()
  })
})


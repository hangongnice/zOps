import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const api = vi.hoisted(() => ({
  listNotices: vi.fn(), markNoticeRead: vi.fn(), markAllNoticesRead: vi.fn(),
  broadcastNotice: vi.fn(), revokeAnnouncement: vi.fn(), error: vi.fn(), success: vi.fn(), confirm: vi.fn(),
}))
const router = vi.hoisted(() => ({ push: vi.fn() }))
const authState = vi.hoisted(() => ({ admin: true }))
vi.mock('@/api/notice', () => api)
vi.mock('vue-router', () => ({ onBeforeRouteLeave: vi.fn(), useRouter: () => router }))
vi.mock('@/stores/auth', () => ({ useAuthStore: () => authState }))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { error: api.error, success: api.success }, ElMessageBox: { confirm: api.confirm },
}))
vi.mock('@/components/AnnounceDialog.vue', () => ({
  default: {
    props: ['open', 'busy'], emits: ['submit', 'close'],
    template: '<button v-if="open" class="submit-test" :disabled="busy" @click="$emit(\'submit\', {title: \'title\', content: \'draft\'})">submit</button>',
  },
}))
import NoticesView from '@/views/team/NoticesView.vue'

const row = (id: number) => ({ id, title: `message ${id}`, content: '', type: 'ANNOUNCEMENT',
  read: false, createdAt: '2026-10-30T00:00:00Z', canRevoke: true })
const mounted: Array<ReturnType<typeof mount>> = []
function page() { const wrapper = mount(NoticesView, { global: { stubs: { RouterLink: true } } }); mounted.push(wrapper); return wrapper }
beforeEach(() => {
  vi.resetAllMocks()
  authState.admin = true
  api.listNotices.mockResolvedValue({ code: 0, data: { items: [row(52)], hasMore: true, nextBeforeId: 52, unreadCount: 52 } })
})
afterEach(() => mounted.splice(0).forEach(wrapper => wrapper.unmount()))

describe('消息中心可靠性', () => {
  it('显示服务端未读总数并能加载更早消息', async () => {
    api.listNotices.mockResolvedValueOnce({ code: 0, data: { items: [row(52)], hasMore: true, nextBeforeId: 52, unreadCount: 52 } })
      .mockResolvedValueOnce({ code: 0, data: { items: [row(51)], hasMore: false, nextBeforeId: 51, unreadCount: 52 } })
    const wrapper = page()
    await flushPromises()
    expect(wrapper.text()).toContain('52 条未读')
    await wrapper.findAll('button').find(b => b.text() === '加载更多')!.trigger('click')
    await flushPromises()
    expect(api.listNotices).toHaveBeenLastCalledWith(52)
    expect(wrapper.text()).toContain('message 51')
  })

  it('标记失败时保留未读状态并提示错误', async () => {
    api.markNoticeRead.mockRejectedValue(new Error('网络暂时不可用'))
    const wrapper = page()
    await flushPromises()
    await wrapper.get('.notice-open').trigger('click')
    await flushPromises()
    expect(wrapper.get('.notice-row').classes()).toContain('unread')
    expect(wrapper.text()).toContain('52 条未读')
    expect(api.error).toHaveBeenCalled()
  })

  it('管理员点击部署权限申请消息会跳到审批页', async () => {
    api.listNotices.mockResolvedValueOnce({
      code: 0,
      data: {
        items: [{ ...row(60), title: '新的部署权限申请', type: 'DEPLOY_GRANT' }],
        hasMore: false, nextBeforeId: 60, unreadCount: 1,
      },
    })
    api.markNoticeRead.mockResolvedValue({ code: 0 })
    const wrapper = page()
    await flushPromises()
    expect(wrapper.text()).toContain('去审批')
    await wrapper.get('.notice-open').trigger('click')
    await flushPromises()
    expect(api.markNoticeRead).toHaveBeenCalledWith(60)
    await wrapper.findAll('button').find(b => b.text() === '去审批')!.trigger('click')
    expect(router.push).toHaveBeenCalledWith({ name: 'approvals' })
  })

  it('普通用户点击部署权限已批准消息会进入新对话', async () => {
    authState.admin = false
    api.listNotices.mockResolvedValueOnce({
      code: 0,
      data: {
        items: [{ ...row(61), title: '部署权限已批准', type: 'DEPLOY_GRANT' }],
        hasMore: false, nextBeforeId: 61, unreadCount: 1,
      },
    })
    api.markNoticeRead.mockResolvedValue({ code: 0 })
    const wrapper = page()
    await flushPromises()
    expect(wrapper.text()).toContain('去对话')
    await wrapper.get('.notice-open').trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '去对话')!.trigger('click')
    expect(router.push).toHaveBeenCalledWith(expect.objectContaining({ name: 'diagnose' }))
  })

  it('普通公告点击后只标已读，不跳转', async () => {
    api.markNoticeRead.mockResolvedValue({ code: 0 })
    const wrapper = page()
    await flushPromises()
    await wrapper.get('.notice-open').trigger('click')
    await flushPromises()
    expect(router.push).not.toHaveBeenCalled()
  })

  it('公告链接与标记已读按钮彼此独立，系统文本按原文显示', async () => {
    api.listNotices.mockResolvedValueOnce({ code: 0, data: {
      items: [
        { ...row(1), content: '<p>公告 <a href="https://example.com">链接</a></p>' },
        { ...row(2), type: 'ALERT_PERSONAL', content: '主机 &lt;node&gt; &quot;A&quot; &amp; link' },
      ], hasMore: false, nextBeforeId: 2, unreadCount: 2,
    } })
    const wrapper = page()
    await flushPromises()
    expect(wrapper.get('.notice-content a').text()).toBe('链接')
    expect(wrapper.get('.notice-content a').element.closest('button')).toBeNull()
    await wrapper.findAll('.notice-open')[1]!.trigger('click')
    expect(wrapper.get('.notice-content').text()).toBe('主机 <node> "A" & link')
    expect(wrapper.get('.notice-content').find('node').exists()).toBe(false)
  })

  it('发布请求进行中禁止重复提交，网络失败后保留弹窗', async () => {
    let reject!: (error: Error) => void
    api.broadcastNotice.mockImplementation(() => new Promise((_, r) => { reject = r }))
    const wrapper = page()
    await flushPromises()
    await wrapper.findAll('button').find(b => b.text() === '发布公告')!.trigger('click')
    await wrapper.get('.submit-test').trigger('click')
    expect(wrapper.get('.submit-test').attributes()).toHaveProperty('disabled')
    expect(api.broadcastNotice).toHaveBeenCalledTimes(1)
    reject(new Error('offline'))
    await flushPromises()
    expect(wrapper.find('.submit-test').exists()).toBe(true)
    expect(api.error).toHaveBeenCalledWith(expect.stringContaining('结果未知'))
  })
})

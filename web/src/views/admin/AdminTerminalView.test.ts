import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

const api = vi.hoisted(() => ({ features: vi.fn(), sessions: vi.fn(), records: vi.fn(), detail: vi.fn(), download: vi.fn(), hosts: vi.fn(), adminHosts: vi.fn(), close: vi.fn(), save: vi.fn(), error: vi.fn(), confirm: vi.fn() }))
vi.mock('@/api/admin', () => ({ getTerminalFeatures: api.features, getTerminalSessions: api.sessions, getTerminalRecordings: api.records, getTerminalRecording: api.detail, downloadTerminalRecording: api.download, getAdminHosts: api.adminHosts, closeTerminalSession: api.close }))
vi.mock('@/api/host', () => ({ listHosts: api.hosts }))
vi.mock('@/utils/apiDownload', () => ({ saveDownload: api.save }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }), useRoute: () => ({ name: 'terminal-sessions' }) }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { error: api.error, success: vi.fn() }, ElMessageBox: { confirm: api.confirm } }))
vi.mock('@xterm/xterm', () => ({ Terminal: class {
  options = {}; loadAddon() {} open() {} dispose() {} reset() {} write() {} resize() {}
} }))
vi.mock('@xterm/addon-fit', () => ({ FitAddon: class { fit() {} } }))
import AdminTerminalView from '@/views/admin/AdminTerminalView.vue'

const features = { liveSessions: false, recording: false, sessionLimits: false, sessionMaxMinutes: 0, allowedHours: '0-24', assetScope: true, auditChain: true, sftp: false, platformAdmin: false }
const row = (id: number) => ({ id, sessionId: `session-${id}`, username: `operator-${id}`, hostId: id, hostName: `host-${id}`, clientIp: null, startedAt: '2026-11-16T00:00:00Z', endedAt: '2026-11-16T00:01:00Z', durationMs: 60000, sizeBytes: 80, eventCount: 1, cols: 80, rows: 24, status: 'COMPLETED', closedBy: null })
function deferred<T>() { let resolve!: (data: T) => void; const promise = new Promise<T>((yes) => { resolve = yes }); return { promise, resolve } }
const page = () => mount(AdminTerminalView, { global: { directives: { loading: {} }, stubs: {
  ElDialog: { props: ['modelValue'], template: '<section v-if="modelValue"><slot /><slot name="footer" /></section>' },
  ElSelect: { template: '<select><slot /></select>' }, ElOption: { props: ['value', 'label'], template: '<option :value="value">{{label}}</option>' },
} } })
type View = { tab: string; replayOpen: boolean; replayMeta: { id: number } | null; openReplay: (r: ReturnType<typeof row>) => Promise<void>; downloadRecording: (r: ReturnType<typeof row>) => Promise<void>; search: () => void; filters: { username: string } }
const asView = (wrapper: ReturnType<typeof page>) => wrapper.vm as unknown as View
let wrappers: ReturnType<typeof page>[] = []
function mounted() { const wrapper = page(); wrappers.push(wrapper); return wrapper }
beforeEach(() => {
  vi.clearAllMocks()
  api.features.mockResolvedValue({ code: 0, data: features })
  api.hosts.mockResolvedValue({ code: 0, data: [{ id: 1, name: 'host-1' }] })
  api.records.mockResolvedValue({ code: 0, data: { total: 1, items: [row(1)], page: 0, size: 20 } })
  api.sessions.mockResolvedValue({ code: 0, data: [] })
  api.detail.mockImplementation(async (id: number) => ({ code: 0, data: { recording: row(id), events: [], eventsTruncated: false } }))
  api.download.mockResolvedValue({ blob: new Blob(['{}\n']), filename: 'recording-1.jsonl' })
})
afterEach(() => { wrappers.forEach((wrapper) => wrapper.unmount()); wrappers = [] })

describe('团队会话与录像界面', () => {
  it('暂停新录像仍读取历史，成员的主机筛选使用获准列表', async () => {
    const wrapper = mounted()
    await flushPromises()
    expect(api.records).toHaveBeenCalledOnce()
    expect(api.hosts).toHaveBeenCalledOnce()
    expect(api.adminHosts).not.toHaveBeenCalled()
    asView(wrapper).tab = 'recordings'
    await flushPromises()
    expect(wrapper.text()).toContain('operator-1')
    const actions = wrapper.get('.recording-table tbody [aria-label="operator-1 的录像操作"]')
    expect(actions.findAll('button').map(b => b.text())).toEqual(['回放', '下载'])
    expect(wrapper.text()).toContain('新会话录制已关闭')
    expect(wrapper.text()).toContain('下载')
  })
  it('配置读取失败显示错误和重试，不能伪装成未开启', async () => {
    api.features.mockResolvedValueOnce({ code: 503, message: '配置暂时无法读取' })
    const wrapper = mounted()
    await flushPromises()
    expect(wrapper.text()).toContain('配置暂时无法读取')
    expect(wrapper.text()).not.toContain('在线会话监管未开启')
    expect(api.records).not.toHaveBeenCalled()
    await wrapper.findAll('button').find((button) => button.text() === '重试')!.trigger('click')
    await flushPromises()
    expect(api.records).toHaveBeenCalledOnce()
  })
  it('关闭后再开另一条回放，旧响应不能改回录像内容', async () => {
    const slow = deferred<unknown>()
    api.detail.mockImplementation((id: number) => id === 1 ? slow.promise : Promise.resolve({ code: 0, data: { recording: row(2), events: [], eventsTruncated: false } }))
    const wrapper = mounted()
    await flushPromises()
    const view = asView(wrapper)
    const oldRequest = view.openReplay(row(1))
    await flushPromises()
    view.replayOpen = false
    await flushPromises()
    await view.openReplay(row(2))
    slow.resolve({ code: 0, data: { recording: row(1), events: [], eventsTruncated: false } })
    await oldRequest
    expect(view.replayMeta?.id).toBe(2)
  })
  it('下载权限错误不得保存成文件，并固定请求录像编号', async () => {
    api.download.mockRejectedValue(new Error('没有下载这段录像的权限'))
    const wrapper = mounted()
    await flushPromises()
    await asView(wrapper).downloadRecording(row(7))
    expect(api.download).toHaveBeenCalledWith(7, expect.any(AbortSignal))
    expect(api.save).not.toHaveBeenCalled()
    expect(api.error).toHaveBeenCalledWith('没有下载这段录像的权限')
  })
  it('较早筛选请求迟到不能覆盖当前录像列表', async () => {
    const slow = deferred<unknown>()
    api.records.mockImplementation((query: { username?: string }) => !query.username ? slow.promise : Promise.resolve({ code: 0, data: { total: 1, items: [row(2)] } }))
    const wrapper = mounted()
    await flushPromises()
    const view = asView(wrapper)
    view.tab = 'recordings'
    view.filters.username = 'operator-2'
    view.search()
    await flushPromises()
    expect(wrapper.text()).toContain('operator-2')
    slow.resolve({ code: 0, data: { total: 1, items: [row(1)] } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('operator-1')
    expect(wrapper.text()).toContain('operator-2')
  })
})

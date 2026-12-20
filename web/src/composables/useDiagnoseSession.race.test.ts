import { defineComponent, h, ref, computed } from 'vue'
import { mount, flushPromises } from '@vue/test-utils'
import { describe, it, expect, vi, beforeEach } from 'vitest'

const api = vi.hoisted(() => ({ create: vi.fn(), get: vi.fn(), error: vi.fn() }))
vi.mock('@/api/agent', () => ({ createSession: api.create, getSession: api.get }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { error: api.error } }))
import { useDiagnoseSession, type DiagnoseSessionCtx } from './useDiagnoseSession'

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>(done => { resolve = done })
  return { promise, resolve }
}
function harness() {
  const ctx = {
    sessionId: ref<number | null>(null), sessionModel: ref(''), running: ref(false), groupId: ref(null), hostId: ref(1),
    allHosts: ref(false), taskMode: ref('DIAGNOSE'), collabMode: ref('SOLO'), workspaceId: ref(null),
    currentExecutor: ref(null), summonedKeys: ref([]), summonedExpert: ref(''), panelRoles: ref([]), liveUsage: ref(null),
    input: ref(''), hasTarget: computed(() => true), replaceMessages: vi.fn(), openOrFocusTab: vi.fn(),
    resetSubagents: vi.fn(), scrollToBottom: vi.fn(), subscribe: vi.fn(), closeStream: vi.fn(), nextMsgId: () => 'm',
    onResetApproval: vi.fn(), cancelAutoChoose: vi.fn(),
  } as unknown as DiagnoseSessionCtx
  let session!: ReturnType<typeof useDiagnoseSession>
  const wrapper = mount(defineComponent({ setup() { session = useDiagnoseSession(ctx); return () => h('div') } }))
  return { ctx, session, wrapper }
}
describe('诊断会话创建响应时序', () => {
  beforeEach(() => { vi.resetAllMocks() })
  it('加载期间保留旧会话且禁止 ensure，失败后不发布新会话 ID', async () => {
    const response = deferred<unknown>()
    api.get.mockReturnValue(response.promise)
    const { ctx, session, wrapper } = harness()
    ctx.sessionId.value = 3
    ctx.sessionModel.value = 'current'
    const pending = session.load(10)
    expect(session.loading.value).toBe(true)
    expect(ctx.sessionId.value).toBe(3)
    expect(await session.ensure()).toBeNull()
    response.resolve({ code: 403, message: '不能读取会话' })
    expect(await pending).toBeNull()
    expect(session.loading.value).toBe(false)
    expect(ctx.sessionId.value).toBe(3)
    expect(ctx.sessionModel.value).toBe('current')
    expect(ctx.replaceMessages).not.toHaveBeenCalled()
    wrapper.unmount()
  })
  it('新建请求晚于切换会话返回时不能覆盖当前会话', async () => {
    const creation = deferred<unknown>(); api.create.mockReturnValue(creation.promise)
    api.get.mockResolvedValue({ code: 0, data: { id: 10, messages: [], title: '当前' } })
    const { ctx, session, wrapper } = harness()
    const first = session.ensure(); await session.load(10)
    creation.resolve({ code: 0, data: { id: 99, title: '旧新建' } }); await flushPromises()
    expect(await first).toBeNull()
    expect(ctx.sessionId.value).toBe(10)
    expect(ctx.subscribe).not.toHaveBeenCalledWith(99)
    wrapper.unmount()
  })
  it('当前 K8s 会话撤权后清空已显示的内容和连接，保留返回排查记录的目标', async () => {
    const { ctx, session, wrapper } = harness()
    const source = { kind: 'k8s' as const, clusterId: 8, caseId: 3, namespace: 'ops', uid: 'app-1', name: 'app' }
    ctx.materialSource = ref(source)
    ctx.sessionId.value = 7
    ctx.onCaseDenied = vi.fn()
    api.get.mockResolvedValue({ code: 409, message: '证据访问权限已变更' })
    expect(await session.load(7)).toBeNull()
    expect(ctx.sessionId.value).toBeNull()
    expect(ctx.materialSource.value).toEqual(source)
    expect(ctx.replaceMessages).toHaveBeenCalledWith([])
    expect(ctx.closeStream).toHaveBeenCalled()
    expect(ctx.onCaseDenied).toHaveBeenCalledWith('证据访问权限已变更')
    wrapper.unmount()
  })
  it('重置后新建应独立发起，旧响应不能覆盖新会话', async () => {
    const first = deferred<unknown>(); const second = deferred<unknown>()
    api.create.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    const { ctx, session, wrapper } = harness()
    const old = session.ensure(); await session.reset(); const current = session.ensure()
    expect(api.create).toHaveBeenCalledTimes(2)
    first.resolve({ code: 0, data: { id: 99 } }); await flushPromises()
    expect(await old).toBeNull()
    second.resolve({ code: 0, data: { id: 100 } }); await flushPromises()
    expect(await current).toBe(100); expect(ctx.sessionId.value).toBe(100)
    wrapper.unmount()
  })
})

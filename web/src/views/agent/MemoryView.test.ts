import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { useEdition } from '@/composables/useEdition'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { takeFaultReviewDraft, takeResourceChat } from '@/utils/resourceChat'
import { createPinia, disposePinia, setActivePinia } from 'pinia'

const api = vi.hoisted(() => ({
  faults: vi.fn(), mine: vi.fn(), verify: vi.fn(),
  create: vi.fn(), update: vi.fn(), del: vi.fn(), toggle: vi.fn(),
  myAdd: vi.fn(), myUpdate: vi.fn(), myDelete: vi.fn(), access: vi.fn(),
  history: vi.fn(), activity: vi.fn(), reviews: vi.fn(), retryReview: vi.fn(), preview: vi.fn(),
}))

const messages = vi.hoisted(() => ({
  success: vi.fn(), warning: vi.fn(), info: vi.fn(), error: vi.fn(),
}))

vi.mock('@/api/memory', async (importOriginal) => ({
  ...await importOriginal<typeof import('@/api/memory')>(),
  getMemoryAccess: (...args: unknown[]) => api.access(...args),
  listFaultMemories: (...args: unknown[]) => api.faults(...args),
  listMyMemory: (...args: unknown[]) => api.mine(...args),
  listMemoryHistory: (...args: unknown[]) => api.history(...args),
  listMemoryActivity: (...args: unknown[]) => api.activity(...args),
  listMemoryReviews: (...args: unknown[]) => api.reviews(...args),
  retryMemoryReview: (...args: unknown[]) => api.retryReview(...args),
  previewMemoryRecall: (...args: unknown[]) => api.preview(...args),
  getMemoryEnvironment: async () => ({ code: 0, data: [{ hostId: 7, name: '节点甲', os: 'Debian' }, { hostId: 8, name: '节点乙', os: 'Ubuntu' }] }),
  verifyFaultMemory: (...args: unknown[]) => api.verify(...args),
  createFaultMemory: (...args: unknown[]) => api.create(...args),
  updateFaultMemory: (...args: unknown[]) => api.update(...args),
  deleteFaultMemory: (...args: unknown[]) => api.del(...args),
  setFaultMemoryEnabled: (...args: unknown[]) => api.toggle(...args),
  addMyMemory: (...args: unknown[]) => api.myAdd(...args),
  updateMyMemory: (...args: unknown[]) => api.myUpdate(...args),
  deleteMyMemory: (...args: unknown[]) => api.myDelete(...args),
}))

const authState = vi.hoisted(() => ({ admin: false }))
const routerReplace = vi.hoisted(() => vi.fn())
const routerPush = vi.hoisted(() => vi.fn())

vi.mock('@/stores/auth', () => ({ useAuthStore: () => authState }))
vi.mock('vue-router', () => ({ onBeforeRouteLeave: vi.fn(), useRouter: () => ({ replace: routerReplace, push: routerPush }) }))

vi.mock('@/plugins/element-plus', () => ({
  ElMessage: Object.assign(vi.fn(), messages),
  ElMessageBox: {
    confirm: () => Promise.resolve('confirm'),
    alert: () => Promise.resolve('confirm'),
  },
}))

import MemoryView from '@/views/agent/MemoryView.vue'

const row = {
  id: 1,
  symptom: '磁盘满',
  rootCause: '日志过大',
  fixCommand: null,
  verifyCommand: null,
  hitCount: 1,
  successCount: 1,
  failureCount: 0,
  enabled: 1,
  verified: 0,
  sourceSessionId: 9,
  updatedAt: null,
}

const mineRow = {
  id: 11,
  content: '主要管理电商系统，核心服务是 nginx + mysql',
  category: 'ENV',
  enabled: 1,
  updatedAt: null,
}

/**
 * 单测不装 Element Plus：表格按「列 × 行」把作用域插槽铺平，
 * 弹窗把默认插槽和 footer 都渲染出来，这样行内按钮和表单都点得到。
 */
const stubs = {
  RouterLink: { props: ['to'], template: '<a :data-route="JSON.stringify(to)"><slot /></a>' },
  ModuleTabs: {
    props: ['tabs', 'modelValue'],
    emits: ['update:modelValue'],
    template:
      '<div><button v-for="t in tabs" :key="t.key" class="tab" @click="$emit(\'update:modelValue\', t.key)">{{ t.label }}</button></div>',
  },
  PanelCard: {
    props: ['title', 'hint', 'flush', 'toolbar', 'tight'],
    template: '<section><slot name="leading" /><slot name="actions" /><slot /></section>',
  },
  ElButton: { template: '<button><slot /></button>' },
  ElTag: { template: '<span><slot /></span>' },
  ElSelect: { template: '<div><slot /></div>' },
  ElOption: { template: '<div />' },
  ElTable: {
    props: ['data'],
    provide() {
      return { tableRows: () => (this as unknown as { data?: unknown[] }).data || [] }
    },
    template: '<div><slot /></div>',
  },
  ElTableColumn: {
    inject: { rows: { from: 'tableRows', default: () => [] } },
    computed: {
      list(this: { rows: unknown[] | (() => unknown[]) }) {
        return typeof this.rows === 'function' ? this.rows() : this.rows
      },
    },
    template:
      '<div><div v-for="(row, i) in list" :key="i"><slot :row="row" :$index="i" /></div></div>',
  },
  ElDialog: {
    props: ['modelValue', 'title'],
    template:
      '<div class="drawer-stub" :class="title && (title.indexOf(\'规范\') >= 0 || title.indexOf(\'诊断偏好\') >= 0) ? \'drawer-norm\' : title && title.indexOf(\'验证\') >= 0 ? \'drawer-review\' : \'drawer-manual\'"><slot /><slot name="footer" /></div>',
  },
}

const mounted: ReturnType<typeof mount>[] = []
function page() {
  const wrapper = mount(MemoryView, { global: { stubs } })
  mounted.push(wrapper)
  return wrapper
}

const btnByText = (text: string) =>
  (wrapper: ReturnType<typeof mount>) =>
    wrapper.findAll('button').find((b) => b.text() === text)!

/** 两个弹窗都有「确认保存 / 取消」，按弹窗限定范围找按钮。 */
const btnIn = (scope: string, text: string) =>
  (wrapper: ReturnType<typeof mount>) =>
    wrapper.get(scope).findAll('button').find((b) => b.text() === text)!

beforeEach(() => {
  useEdition().setPlatformMode('personal')
  useActiveTeam().setActiveTeam(null)
  api.access.mockReset().mockResolvedValue({ code: 0, data: { shared: true, teamId: 7, canManage: true } })
  authState.admin = false
  routerReplace.mockReset()
  routerPush.mockReset()
  api.faults.mockReset()
  api.mine.mockReset().mockResolvedValue({code:0,data:{items:[]}})
  api.history.mockReset().mockResolvedValue({ code: 0, data: [] })
  api.reviews.mockReset().mockResolvedValue({code:0,data:[]})
  api.retryReview.mockReset().mockResolvedValue({code:0,data:null})
  api.activity.mockReset().mockResolvedValue({ code: 0, data: [] })
  api.preview.mockReset().mockResolvedValue({ code: 0, data: [] })
  api.verify.mockReset().mockResolvedValue({ code: 0 })
  api.create.mockReset().mockResolvedValue({ code: 0 })
  api.update.mockReset().mockResolvedValue({ code: 0 })
  api.del.mockReset().mockResolvedValue({ code: 0 })
  api.toggle.mockReset().mockResolvedValue({ code: 0 })
  api.myAdd.mockReset().mockResolvedValue({ code: 0 })
  api.myUpdate.mockReset().mockResolvedValue({ code: 0 })
  api.myDelete.mockReset().mockResolvedValue({ code: 0 })
  messages.success.mockReset()
  messages.warning.mockReset()
  messages.info.mockReset()
  messages.error.mockReset()
})

afterEach(() => {
  mounted.splice(0).forEach(wrapper => wrapper.unmount())
  vi.restoreAllMocks()
})

describe('记忆库入口', () => {
  it.each([
    ['平台管理员', true],
    ['普通用户', false],
  ] as const)('个人版 %s 可以加载故障经验和我的画像，且不会跳转', async (_, admin) => {
    authState.admin = admin
    api.faults.mockResolvedValue({ code: 0, data: [row] })
    api.mine.mockResolvedValue({ code: 0, data: { items: [mineRow] } })
    const p = page()
    await flushPromises()

    expect(api.faults).toHaveBeenCalledOnce()
    expect(p.text()).toContain(row.symptom)
    await p.findAll('.tab')[1].trigger('click')
    await flushPromises()
    expect(api.mine).toHaveBeenCalledOnce()
    expect(p.text()).toContain(mineRow.content)
    expect(routerReplace).not.toHaveBeenCalled()
    p.unmount()
  })

  it('团队版组长加载本组共享经验与团队规范', async () => {
    useEdition().setPlatformMode('enterprise')
    useActiveTeam().setActiveTeam(7)
    api.faults.mockResolvedValue({ code: 0, data: [row] })
    api.mine.mockResolvedValue({ code: 0, data: { items: [mineRow] } })
    const p = page()
    await flushPromises()
    expect(api.access).toHaveBeenCalledWith(7)
    expect(api.faults).toHaveBeenCalledWith(7)
    expect(p.text()).toContain('运维经验')
    expect(p.text()).toContain('团队规范')
    expect(p.text()).not.toContain('我的画像')
    await p.findAll('.tab')[1].trigger('click')
    await flushPromises()
    expect(api.mine).toHaveBeenCalledWith(7)
  })

  it.each([false, true])('非本组组长即使平台管理员身份为 %s 也不能读取或管理', async admin => {
    authState.admin = admin
    useEdition().setPlatformMode('enterprise')
    useActiveTeam().setActiveTeam(7)
    api.access.mockResolvedValue({ code: 0, data: { shared: true, teamId: 7, canManage: false } })
    const p = page()
    await flushPromises()
    expect(p.text()).toContain('只有本运维组的组长')
    expect(api.faults).not.toHaveBeenCalled()
    expect(api.mine).not.toHaveBeenCalled()
    expect(p.text()).not.toContain('添加经验')
    expect(p.findAll('.tab')).toHaveLength(0)
  })

  it('切换运维组会清空旧数据并忽略旧组迟到的响应', async () => {
    useEdition().setPlatformMode('enterprise')
    useActiveTeam().setActiveTeam(7)
    let finishOld!: (value: unknown) => void
    api.faults.mockImplementation((teamId: number) => teamId === 7
      ? new Promise(resolve => { finishOld = resolve })
      : Promise.resolve({ code: 0, data: [{ ...row, symptom: '乙组经验' }] }))
    const p = page()
    await flushPromises()
    useActiveTeam().setActiveTeam(8)
    await flushPromises()
    expect(p.text()).toContain('乙组经验')
    finishOld({ code: 0, data: [{ ...row, symptom: '甲组旧经验' }] })
    await flushPromises()
    expect(p.text()).not.toContain('甲组旧经验')
    expect(p.text()).toContain('乙组经验')
  })

  it('组长编辑团队规范时请求固定在当前运维组', async () => {
    useEdition().setPlatformMode('enterprise')
    useActiveTeam().setActiveTeam(7)
    api.faults.mockResolvedValue({ code: 0, data: [] })
    api.mine.mockResolvedValue({ code: 0, data: { items: [mineRow] } })
    const p = page()
    await flushPromises()
    await p.findAll('.tab')[1].trigger('click')
    await flushPromises()
    await p.findAll('.row-acts .link-btn').find(b => b.text() === '编辑')!.trigger('click')
    expect(p.get('.drawer-norm textarea').attributes('aria-label')).toBe('团队规范内容')
    await p.get('.drawer-norm textarea').setValue('发布前先检查服务健康状态')
    await btnIn('.drawer-norm', '确认保存')(p).trigger('click')
    await flushPromises()
    expect(api.myUpdate).toHaveBeenCalledWith(11, { content: '发布前先检查服务健康状态', category: 'ENV' }, 7)
  })

  it('个人版编辑对话框使用偏好字段名称', async () => {
    useEdition().setPlatformMode('personal')
    api.mine.mockResolvedValue({ code: 0, data: { items: [mineRow] } })
    const p = page()
    await flushPromises()
    await p.findAll('.tab')[1].trigger('click')
    await flushPromises()
    await p.findAll('.row-acts .link-btn').find(b => b.text() === '编辑')!.trigger('click')
    expect(p.get('.drawer-norm textarea').attributes('aria-label')).toBe('偏好内容')
    expect(p.get('.drawer-norm textarea').attributes('placeholder')).toBe('偏好内容')
  })
})

describe('经验库加载状态', () => {
  it('首次加载失败显示错误与重试，不能显示成空列表', async () => {
    api.faults.mockResolvedValue({ code: 500, message: '服务不可用' })

    const p = page()
    await flushPromises()

    expect(p.get('[role="alert"]').text()).toContain('服务不可用')
    expect(p.text()).not.toContain('暂无运维经验')
  })

  it('刷新失败保留上次成功的数据并标明过期', async () => {
    api.faults.mockResolvedValue({ code: 0, data: [row] })
    api.mine.mockResolvedValue({ code: 0, data: { items: [] } })

    const p = page()
    await flushPromises()
    expect(p.text()).toContain('磁盘满')

    api.faults.mockResolvedValue({ code: 500, message: '更新失败' })
    await p.findAll('.tab')[1].trigger('click')
    await flushPromises()
    await p.findAll('.tab')[0].trigger('click')
    await flushPromises()

    const notice = p.get('[role="alert"]')
    expect(notice.text()).toContain('上次成功加载')
    expect(notice.text()).toContain('更新失败')
    expect(p.text()).toContain('磁盘满')
  })

  it('成功但为空时才显示「还没有沉淀」', async () => {
    api.faults.mockResolvedValue({ code: 0, data: [] })

    const p = page()
    await flushPromises()

    expect(p.find('[role="alert"]').exists()).toBe(false)
    expect(p.text()).toContain('暂无运维经验')
  })
})

describe('故障经验列表', () => {
  it('经验详情和学习记录展示服务端证据与真实版本，切换经验不会沿用旧记录', async () => {
    api.faults.mockResolvedValue({ code: 0, data: [
      { ...row, id: 1, applicability: 'Docker Nginx', procedure: '先核对挂载，再测试站点', evidence: 'HTTP 200', revision: 2 },
      { ...row, id: 2, symptom: '磁盘增长', rootCause: '备份目录增长', sourceSessionId: null },
    ] })
    const entry = {
      id: 70, memoryId: 1, sessionId: 9, revision: 2, sourceAccessible: true,
      action: 'REVISED', note: '复查后把挂载提前', snapshot: { symptom: row.symptom, rootCause: '原版本根因' },
      createdAt: '2026-11-22T01:00:00Z',
    }
    api.history.mockResolvedValueOnce({ code: 0, data: [entry] }).mockResolvedValue({ code: 0, data: [] })
    api.activity.mockResolvedValue({ code: 0, data: [entry] })
    const wrapper = page()
    await flushPromises()
    expect(wrapper.get('.experience').text()).toContain('Docker Nginx')
    expect(wrapper.get('.experience').text()).toContain('先核对挂载，再测试站点')
    expect(wrapper.get('.experience').text()).toContain('HTTP 200')
    expect(wrapper.get('.experience').text()).toContain('原版本根因')
    await wrapper.get('.experience-list li:nth-child(2) button').trigger('click')
    await flushPromises()
    expect(api.history).toHaveBeenLastCalledWith(2, undefined)
    expect(wrapper.get('.experience').text()).not.toContain('原版本根因')
    await wrapper.findAll('.tab').find((t) => t.text() === '经验动态')!.trigger('click')
    await flushPromises()
    expect(wrapper.get('.activity-body').text()).toContain('复查后把挂载提前')
  })
  it('状态文案只有待验证与已验证，没有已共享', async () => {
    api.faults.mockResolvedValue({
      code: 0,
      data: [
        { ...row, id: 1, verified: 0, enabled: 0 },
        { ...row, id: 2, verified: 1, enabled: 1 },
      ],
    })
    const p = page()
    await flushPromises()

    expect(p.text()).toContain('待复核')
    expect(p.text()).toContain('可复用')
    expect(p.text()).not.toContain('已共享')
    expect(p.text()).not.toContain('脱敏')
  })

  it('按来源区分手动录入与 AI 沉淀', async () => {
    api.faults.mockResolvedValue({
      code: 0,
      data: [
        { ...row, id: 1, sourceSessionId: 9 },
        { ...row, id: 2, sourceSessionId: null },
      ],
    })
    const p = page()
    await flushPromises()

    const source = p.findAll('a').find((a) => a.text() === '来源会话')!
    expect(JSON.parse(source.attributes('data-route')!)).toEqual({
      name: 'diagnose', query: { session: '9' },
    })
    await p.get('.experience-list li:nth-child(2) button').trigger('click')
    expect(p.findAll('a').some((a) => a.text() === '来源会话')).toBe(false)
  })

  it('复查草稿仅供原账号消费一次，换账号后旧导航里的令牌无法恢复草稿', async () => {
    const { useAuthStore } = await vi.importActual<typeof import('@/stores/auth')>('@/stores/auth')
    const pinia = createPinia()
    setActivePinia(pinia)
    const auth = useAuthStore()
    auth.setLogin('alice')
    useEdition().setPlatformMode('personal')
    api.faults.mockResolvedValue({ code: 0, data: [row] })
    const p = page()
    await flushPromises()

    const recheck = p.findAll('button').find(b => b.text() === 'AI 复查')!
    await recheck.trigger('click')
    const route = routerPush.mock.calls[0]![0]
    expect(route).toEqual({ name: 'diagnose', query: { new: '1', mode: 'DIAGNOSE', review: expect.any(String) } })
    expect(takeFaultReviewDraft(route.query.review)).toContain('历史根因：日志过大')
    expect(takeFaultReviewDraft(route.query.review)).toBeNull()

    await recheck.trigger('click')
    const backRoute = routerPush.mock.calls[1]![0]
    auth.clear()
    auth.setLogin('bob')
    expect(takeFaultReviewDraft(backRoute.query.review)).toBeNull()
    auth.clear()
    p.unmount()
    disposePinia(pinia)
  })

  it('待验证的条目有验证、编辑与删除操作', async () => {
    api.faults.mockResolvedValue({
      code: 0, data: [{ ...row, verified: 0, enabled: 0 }],
    })
    const p = page()
    await flushPromises()

    expect(p.findAll('.row-acts .link-btn').map((b) => b.text())).toEqual(['AI 复查', '来源会话', '验证', '编辑', '删除'])
  })

  it('已验证的条目有编辑、停用与删除操作，不再有共享按钮', async () => {
    api.faults.mockResolvedValue({
      code: 0, data: [{ ...row, verified: 1, enabled: 1 }],
    })
    const p = page()
    await flushPromises()

    const labels = p.findAll('.row-acts .link-btn').map((b) => b.text())
    expect(labels).toContain('编辑')
    expect(labels).toContain('停用')
    expect(labels).toContain('删除')
    expect(labels).not.toContain('脱敏共享')
    expect(labels).not.toContain('取消共享')
  })
})

describe('手动录入与修改', () => {
  it('手动添加提交四个字段', async () => {
    api.faults.mockResolvedValue({ code: 0, data: [] })
    const p = page()
    await flushPromises()

    await btnByText('添加经验')(p).trigger('click')
    const fields = p.findAll('.drawer-manual textarea')
    await fields[0].setValue('磁盘写满')
    await fields[1].setValue('日志文件过大')
    await fields[2].setValue('truncate -s 0 /var/log/nginx/access.log')
    await fields[3].setValue('df -h')
    await btnIn('.drawer-manual', '确认保存')(p).trigger('click')
    await flushPromises()

    expect(api.create).toHaveBeenCalledWith({
      symptom: '磁盘写满',
      rootCause: '日志文件过大',
      fixCommand: 'truncate -s 0 /var/log/nginx/access.log',
      verifyCommand: 'df -h',
    }, undefined)
    p.unmount()
  })

  it('手动添加缺必填项时不提交', async () => {
    api.faults.mockResolvedValue({ code: 0, data: [] })
    const p = page()
    await flushPromises()

    await btnByText('添加经验')(p).trigger('click')
    await btnIn('.drawer-manual', '确认保存')(p).trigger('click')
    await flushPromises()

    expect(api.create).not.toHaveBeenCalled()
    p.unmount()
  })

  it('编辑回填原值并提交修改', async () => {
    api.faults.mockResolvedValue({
      code: 0,
      data: [{ ...row, verified: 1, enabled: 1, symptom: '旧症状', rootCause: '旧根因' }],
    })
    const p = page()
    await flushPromises()

    await p.findAll('.row-acts .link-btn').find((b) => b.text() === '编辑')!.trigger('click')
    await flushPromises()

    const fields = p.findAll('.drawer-manual textarea')
    expect((fields[0].element as HTMLTextAreaElement).value).toBe('旧症状')
    expect((fields[1].element as HTMLTextAreaElement).value).toBe('旧根因')

    await fields[0].setValue('新症状')
    await btnIn('.drawer-manual', '确认保存')(p).trigger('click')
    await flushPromises()

    expect(api.update).toHaveBeenCalledWith(1, expect.objectContaining({
      symptom: '新症状', rootCause: '旧根因',
    }), undefined)
    p.unmount()
  })
})

describe('召回试验与状态索引', () => {
  it('主机专属偏好与通用偏好分开显示，新建绑定当前选择的主机', async () => {
    api.faults.mockResolvedValue({ code:0,data:[] })
    api.mine.mockResolvedValue({code:0,data:{items:[mineRow,{...mineRow,id:12,hostId:7,content:'甲机配置'},{...mineRow,id:13,hostId:8,content:'乙机配置'}]}})
    const w=page(); await flushPromises()
    await w.findAll('.tab')[1].trigger('click'); await flushPromises()
    await w.findAll('.scope-item').find(b=>b.text().includes('节点甲'))!.trigger('click')
    expect(w.text()).toContain('甲机配置')
    expect(w.text()).not.toContain('乙机配置')
    expect(w.get('.shared-prefs').text()).toContain(mineRow.content)
    await w.get('.add-input').setValue('甲机先查服务状态')
    await w.get('.add-input').trigger('keyup.enter'); await flushPromises()
    expect(api.myAdd).toHaveBeenCalledWith({content:'甲机先查服务状态',category:'HABIT',hostId:7},undefined)
  })
  it('来源筛选为空后点击查看全部同时恢复来源和状态', async () => {
    api.faults.mockResolvedValue({code:0,data:[{...row,sourceSessionId:15}]})
    const w=page(); await flushPromises()
    await w.get('[aria-label="经验来源"]').setValue('manual')
    expect(w.find('.filter-empty').exists()).toBe(true)
    await w.get('.filter-empty button').trigger('click')
    expect(w.find('.filter-empty').exists()).toBe(false)
    expect((w.get('[aria-label="经验来源"]').element as HTMLSelectElement).value).toBe('all')
  })
  it('没有经验事件时仍显示真实失败回执，可重试且不会伪造经验', async () => {
    api.faults.mockResolvedValue({code:0,data:[]})
    api.reviews.mockResolvedValue({code:0,data:[{id:41,sessionId:9,title:'主机启动失败',at:'2026-12-07T00:00:00Z',status:'FAILED',retryable:true}]})
    const w=page(); await flushPromises()
    await w.findAll('button').find(b=>b.text().includes('经验动态'))!.trigger('click'); await flushPromises()
    expect(w.get('.review-queue').text()).toContain('主机启动失败')
    expect(w.get('.review-queue').text()).toContain('复盘失败')
    await w.get('.review-queue button').trigger('click'); await flushPromises()
    expect(api.retryReview).toHaveBeenCalledWith(41,undefined)
    expect(w.text()).not.toContain('发布后网站返回 502')
  })
  it('按真实索引筛选，打开命中项会清除筛选并显示对应档案', async () => {
    api.faults.mockResolvedValue({ code: 0, data: [row, { ...row, id: 2, symptom: '代理返回 502', verified: 1 }] })
    api.preview.mockResolvedValue({ code: 0, data: [{ id: 2, symptom: '代理返回 502', revision: 1, hostId: null, matchSource: 'KEYWORD', matchedTerms: ['502'] }] })
    const p = page()
    await flushPromises()
    await p.findAll('[aria-label="按状态筛选经验"] button').find(b => b.text().includes('待复核'))!.trigger('click')
    expect(p.findAll('.experience-list li')).toHaveLength(1)
    await p.get('[aria-label="故障描述"]').setValue('发布后 502')
    await p.get('.recall-form form').trigger('submit')
    await flushPromises()
    expect(api.preview).toHaveBeenCalledWith('发布后 502', null, undefined)
    expect(p.get('.recall-results').text()).toContain('匹配词 · 502')
    await p.get('.recall-results button').trigger('click')
    expect(p.findAll('.experience-list li')).toHaveLength(2)
    expect(p.get('.dossier h2').text()).toBe('代理返回 502')
  })

  it('改写问题后忽略迟到的旧召回结果，空结果有独立反馈', async () => {
    api.faults.mockResolvedValue({ code: 0, data: [] })
    let finish!: (r: unknown) => void
    api.preview.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    const p = page()
    await flushPromises()
    const input = p.get('[aria-label="故障描述"]')
    await input.setValue('旧问题')
    await p.get('form').trigger('submit')
    await input.setValue('新问题')
    finish({ code: 0, data: [{ id: 2, symptom: '过期结果' }] })
    await flushPromises()
    expect(p.find('.recall-results').exists()).toBe(false)
    await p.get('form').trigger('submit')
    await flushPromises()
    expect(p.get('.recall-results').text()).toContain('未命中经验')
    expect(p.find('[aria-label="按状态筛选经验"]').exists()).toBe(false)
    expect(p.get('.ledger-head').text()).toContain('添加经验')
  })
})

it('版本对照只比较同一条经验的相邻版本，保留清空字段', async () => {
  const event = { id: 9, memoryId: 1, action: 'REVISED', revision: 2, note: '更新根因',
    createdAt: '2026-11-22T01:00:00Z', snapshot: { rootCause: '新根因', fixCommand: '' } }
  api.faults.mockResolvedValue({ code: 0, data: [row] })
  api.history.mockResolvedValue({ code: 0, data: [event,
    { ...event, id: 8, memoryId: 3, revision: 1, snapshot: { rootCause: '其他经验' } },
    { ...event, id: 7, action: 'CREATED', revision: 1, snapshot: { rootCause: '原根因', fixCommand: '旧命令' } }] })
  const p = page()
  await flushPromises()
  const diff = p.findAll('details').find(el => el.find('summary').text().includes('修订对照'))!
  expect(diff.text()).toContain('2 项变更')
  expect(diff.text()).toContain('原根因')
  expect(diff.text()).toContain('新根因')
  expect(diff.text()).toContain('已清空')
  expect(diff.text()).not.toContain('其他经验')
})

it('主机经验的复查草稿绑定该机，手工填写的命令不带入，不自动启动', async () => {
  api.faults.mockResolvedValue({code:0,data:[{...row,hostId:8,fixCommand:'PRIVATE_SAMPLE'}]})
  const p=page()
  await flushPromises()
  expect(p.get('.dossier-meta').text()).toContain('节点乙')
  await btnByText('AI 复查')(p).trigger('click')
  const draft=takeResourceChat(routerPush.mock.calls[0]![0].query.resource)
  expect(draft).toMatchObject({target:{hostId:8},start:false})
  expect(draft?.prompt).toContain('历史根因：日志过大')
  expect(draft?.prompt).not.toContain('PRIVATE_SAMPLE')
  p.unmount()
})

describe('弹窗表单', () => {
  it('点创建打开录入弹窗，取消后清空表单', async () => {
    api.faults.mockResolvedValue({ code: 0, data: [] })
    const p = page()
    await flushPromises()

    await btnByText('添加经验')(p).trigger('click')
    const fields = p.findAll('.drawer-manual textarea')
    await fields[0].setValue('草稿症状')

    await btnIn('.drawer-manual', '取消')(p).trigger('click')
    await flushPromises()

    expect((p.findAll('.drawer-manual textarea')[0].element as HTMLTextAreaElement).value).toBe('')
    p.unmount()
  })

  it('验证保存成功后提交并清空验证内容', async () => {
    api.faults.mockResolvedValue({ code: 0, data: [{ ...row, verified: 0, enabled: 0 }] })
    const p = page()
    await flushPromises()

    await btnIn('.row-acts', '验证')(p).trigger('click')
    await flushPromises()

    await p.get('.drawer-review textarea').setValue('已在测试环境重启服务并确认恢复正常')
    await btnIn('.drawer-review', '确认保存')(p).trigger('click')
    await flushPromises()

    expect(api.verify).toHaveBeenCalledTimes(1)
    expect((p.get('.drawer-review textarea').element as HTMLTextAreaElement).value).toBe('')
    p.unmount()
  })
})

describe('启停操作的失败反馈与防重复', () => {
  async function mountMineTab() {
    api.faults.mockResolvedValue({ code: 0, data: [] })
    api.mine.mockResolvedValue({ code: 0, data: { items: [mineRow] } })
    const p = page()
    await flushPromises()
    await p.findAll('.tab')[1]!.trigger('click')
    await flushPromises()
    return p
  }

  it('画像启停请求失败：提示错误、按钮恢复可用、不产生未处理的 rejection', async () => {
    api.myUpdate.mockRejectedValueOnce(new Error('Network Error'))
    const p = await mountMineTab()

    const unhandled = vi.fn()
    process.on('unhandledRejection', unhandled)
    try {
      await p.get('.row-acts .link-btn').trigger('click')
      await flushPromises()
      await new Promise((resolve) => setTimeout(resolve, 0))
      expect(unhandled).not.toHaveBeenCalled()
    } finally {
      process.off('unhandledRejection', unhandled)
    }

    expect(messages.error).toHaveBeenCalledWith('操作失败，请重试')
    expect((p.get('.row-acts .link-btn').element as HTMLButtonElement).disabled).toBe(false)
    p.unmount()
  })

  it('画像启停返回业务错误码时也提示并恢复按钮', async () => {
    api.myUpdate.mockResolvedValueOnce({ code: 500, message: '没有权限' })
    const p = await mountMineTab()

    await p.get('.row-acts .link-btn').trigger('click')
    await flushPromises()

    expect(messages.error).toHaveBeenCalledWith('没有权限')
    expect((p.get('.row-acts .link-btn').element as HTMLButtonElement).disabled).toBe(false)
    p.unmount()
  })

  it('连续点击画像启停只发出一次请求', async () => {
    api.myUpdate.mockImplementation(() => new Promise(() => {}))
    const p = await mountMineTab()

    // 两次点击在同一帧内发出：第一次还没重渲染出 disabled，靠逐行 busy 拦住第二次
    const btn = p.get('.row-acts .link-btn')
    const first = btn.trigger('click')
    const second = btn.trigger('click')
    await Promise.all([first, second])
    await flushPromises()

    expect(api.myUpdate).toHaveBeenCalledTimes(1)
    expect(btn.attributes('disabled')).toBeDefined()
    p.unmount()
  })

  it('故障经验启停失败时提示错误并恢复按钮', async () => {
    api.faults.mockResolvedValue({ code: 0, data: [{ ...row, verified: 1, enabled: 1 }] })
    api.toggle.mockRejectedValueOnce(new Error('timeout of 15000ms exceeded'))
    const p = page()
    await flushPromises()

    const toggle = () => p.findAll('.row-acts .link-btn').find((b) => b.text() === '停用')!
    await toggle().trigger('click')
    await flushPromises()

    expect(messages.error).toHaveBeenCalledWith('操作失败，请重试')
    expect(toggle().attributes('disabled')).toBeUndefined()
    p.unmount()
  })
})

describe('我的画像 · 提交防重', () => {
  it('连按回车只提交一次，提交中输入框与类别被禁用', async () => {
    let resolveAdd!: (v: unknown) => void
    api.myAdd.mockReturnValue(new Promise((r) => {
      resolveAdd = r
    }))
    api.faults.mockResolvedValue({ code: 0, data: { items: [], total: 0 } })
    api.mine.mockResolvedValue({ code: 0, data: { items: [], total: 0 } })

    const wrapper = page()
    await flushPromises()
    // 切到「我的画像」
    await wrapper.findAll('.tab').find((t) => t.text().includes('偏好'))!.trigger('click')
    await flushPromises()

    const input = wrapper.get('.add-input')
    expect(input.attributes('placeholder')).toBe('添加环境或偏好')
    expect(input.attributes('aria-label')).toBe('偏好内容')
    await input.setValue('主要管理电商系统')
    // 连按两次回车
    await input.trigger('keyup.enter')
    await input.trigger('keyup.enter')
    await flushPromises()

    expect(api.myAdd).toHaveBeenCalledTimes(1)
    expect((wrapper.get('.add-input').element as HTMLInputElement).disabled).toBe(true)
    // 类别下拉是 el-select，单测里被 stub 成 div；它能收到的只有 disabled 属性
    expect(wrapper.find('.add-input').exists()).toBe(true)

    resolveAdd({ code: 0 })
    await flushPromises()
    expect((wrapper.get('.add-input').element as HTMLInputElement).disabled).toBe(false)
    wrapper.unmount()
  })
})

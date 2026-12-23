import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'
import { createPinia, disposePinia, getActivePinia, setActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'
vi.mock('@/api/deploy', () => ({ getDeployStatus: async () => ({ code: 0, data: { hasGrant: true, pending: false, latest: null } }) }))
import { mount, flushPromises } from '@vue/test-utils'
import { defineComponent, h, KeepAlive, nextTick } from 'vue'
import { RouterView, createRouter, createMemoryHistory } from 'vue-router'

const { ticketMock } = vi.hoisted(() => ({
  ticketMock: vi.fn(async (hostId: number): Promise<{
    code: number
    message?: string
    data?: { ticket: string; expiresIn: number }
  }> => ({
    code: 0,
    data: { ticket: `tk-${hostId}`, expiresIn: 60 },
  })),
}))

const { listMock, groupMock, teamMock, testMock } = vi.hoisted(() => ({
  listMock: vi.fn(), groupMock: vi.fn(), teamMock: vi.fn(), testMock: vi.fn(),
}))
vi.mock('@/api/host', () => ({ listHosts: listMock, testHost: testMock }))
vi.mock('@/api/hostGroup', () => ({ listHostGroups: groupMock }))
vi.mock('@/api/team', () => ({ getMyTeams: teamMock }))
import { useEdition } from '@/composables/useEdition'
import { useActiveTeam } from '@/composables/useActiveTeam'

function fleet(count: number, teamId: number | null = null) {
  return Array.from({ length: count }, (_, index) => ({
    id: index + 1, name: ['web-01', 'db-01'][index] ?? 'node-' + (index + 1),
    host: '10.0.0.' + (index + 1), port: 22, username: 'root',
    status: index === 1 ? 'offline' : 'online', note: '', teamId,
  }))
}

vi.mock('@/api/terminal', () => ({
  terminalTicket: ticketMock,
  getTerminalAiSettings: async () => ({
    code: 0,
    data: { enabled: true, prefix: '@ai', riskCommands: [], defaultRiskCommands: [], prefixes: ['@ai', '#ai', '/ai'] },
  }),
  saveTerminalAiSettings: async () => ({ code: 0, data: null }),
}))

const terminals: Array<{
  write: ReturnType<typeof vi.fn>
  open: ReturnType<typeof vi.fn>
  dispose: ReturnType<typeof vi.fn>
  focus: ReturnType<typeof vi.fn>
  onData: ReturnType<typeof vi.fn>
  onKey: ReturnType<typeof vi.fn>
  onResize: ReturnType<typeof vi.fn>
  buffer: { active: { baseY: number; cursorY: number; getLine: (row: number) => unknown } }
  cols: number
  rows: number
}> = []

/** 假缓冲区里光标那一行的内容，测「@ai 行」回传时用。 */
const screenLine = { text: 'root@debian:~# ' }

vi.mock('@xterm/xterm', () => ({
  Terminal: class {
    cols = 80
    rows = 24
    write = vi.fn()
    open = vi.fn()
    loadAddon = vi.fn()
    dispose = vi.fn()
    focus = vi.fn()
    onData = vi.fn()
    onKey = vi.fn()
    onResize = vi.fn()
    buffer = {
      active: {
        baseY: 0,
        cursorY: 0,
        getLine: (row: number) =>
          row === 0
            ? { isWrapped: false, translateToString: () => screenLine.text }
            : null,
      },
    }
    constructor() {
      terminals.push(this as never)
    }
  },
}))

vi.mock('@xterm/addon-fit', () => ({
  FitAddon: class {
    fit = vi.fn()
  },
}))

class FakeWs {
  static instances: FakeWs[] = []
  static OPEN = 1

  url: string
  readyState = 0
  sent: string[] = []
  onopen: (() => void) | null = null
  onmessage: ((ev: { data: string }) => void) | null = null
  onerror: (() => void) | null = null
  onclose: ((event: { code: number }) => void) | null = null

  constructor(url: string) {
    this.url = url
    FakeWs.instances.push(this)
  }

  ready() {
    this.readyState = FakeWs.OPEN
    this.onopen?.()
    this.onmessage?.({ data: JSON.stringify({ type: 'ready', recording: 'off' }) })
  }

  send(data: string) {
    this.sent.push(data)
  }

  close() {
    this.readyState = 3
  }
}

import TerminalView from '@/views/host/TerminalView.vue'

/** 页面里有「去主机管理」「AI 助手」两处跳转，挂一个最小路由避免 useRouter 警告。 */
const stubRouter = createRouter({
  history: createMemoryHistory(),
  routes: [
    { path: '/', component: { render: () => null } },
    { path: '/terminal', name: 'terminal', component: TerminalView },
    { path: '/hosts', name: 'hosts', component: { render: () => null } },
    { path: '/diagnose', name: 'diagnose', component: { render: () => null } },
  ],
})

/** AI 设置弹窗用到的 Element Plus 组件，测试里只保留结构。 */
const aiStubs = {
  ElDialog: {
    props: ['modelValue'],
    template: '<section v-if="modelValue"><slot name="header" /><slot /><slot name="footer" /></section>',
  },
  ElForm: { template: '<form><slot /></form>' },
  ElFormItem: {
    props: ['label'],
    template: '<div><span class="stub-label">{{ label }}</span><slot /></div>',
  },
  ElSwitch: { props: ['modelValue'], template: '<input type="checkbox" />' },
  ElSelect: { props: ['modelValue'], template: '<select><slot /></select>' },
  ElOption: { template: '<option><slot /></option>' },
  ElInput: { props: ['modelValue'], template: '<textarea :value="modelValue" />' },
  ElButton: { template: '<button type="button"><slot /></button>' },
}

function mountPage() {
  return mount(TerminalView, {
    global: { plugins: [stubRouter], stubs: aiStubs, directives: { loading: {} } },
  })
}

async function settle() {
  await flushPromises()
  await nextTick()
  await flushPromises()
}

/** 点「新建终端」→ 在主机面板里点第 index 台，连上后返回。 */
async function openHost(wrapper: ReturnType<typeof mount>, index: number) {
  await wrapper.find('.term-new').trigger('click')
  await nextTick()
  await wrapper.findAll('.host-pick-item')[index].trigger('click')
  await settle()
}

async function selectAndConnect(wrapper: ReturnType<typeof mount>) {
  await flushPromises()
  await openHost(wrapper, 0)
  await openHost(wrapper, 1)
}

async function connectBoth() {
  const wrapper = mountPage()
  await selectAndConnect(wrapper)

  FakeWs.instances.forEach(ws => ws.ready())

  return wrapper
}

function inputCallback(index: number) {
  return terminals[index].onData.mock.calls[0][0] as (data: string) => void
}

describe('批量终端页', () => {
  it('启动时清除无归属旧命令', () => {
    localStorage.setItem('aiops.term.quick.v1', '[{"label":"old","cmd":"echo secret"}]')
    const pinia = createPinia()
    useAuthStore(pinia)
    expect(localStorage.getItem('aiops.term.quick.v1')).toBeNull()
    disposePinia(pinia)
  })

  it('同一登录会话重新打开页面仍可读取自己的命令', async () => {
    const first = mountPage()
    await settle()
    await first.get('input[placeholder^="名称"]').setValue('会话命令')
    await first.get('input[placeholder^="命令"]').setValue('echo one')
    await first.find('.quick-add button').trigger('click')
    first.unmount()
    const second = mountPage()
    await settle()
    expect(second.text()).toContain('会话命令')
    second.unmount()
  })

  it('旧共享命令被清除，快捷命令不跨账号或退出后复用', async () => {
    const auth = useAuthStore()
    const wrapper = mountPage()
    await settle()
    await wrapper.get('input[placeholder^="名称"]').setValue('A 的命令')
    await wrapper.get('input[placeholder^="命令"]').setValue('echo alpha')
    await wrapper.find('.quick-add button').trigger('click')
    expect(wrapper.text()).toContain('A 的命令')
    expect(localStorage.getItem('aiops.term.quick.v1')).toBeNull()
    expect(localStorage.getItem('aiops.term.quick.session')).toBeNull()
    auth.clear()
    auth.setLogin('bob')
    await nextTick()
    expect(wrapper.text()).not.toContain('A 的命令')
    await wrapper.get('input[placeholder^="名称"]').setValue('B 的命令')
    await wrapper.get('input[placeholder^="命令"]').setValue('echo beta')
    await wrapper.find('.quick-add button').trigger('click')
    expect(wrapper.text()).toContain('B 的命令')
    auth.clear()
    auth.setLogin('alice')
    await nextTick()
    expect(wrapper.text()).not.toContain('A 的命令')
    expect(wrapper.text()).not.toContain('B 的命令')
    wrapper.unmount()
  })

  it('另一标签页切换账号后本页清除命令并停止写入', async () => {
    const wrapper = mountPage()
    await settle()
    await wrapper.get('input[placeholder^="名称"]').setValue('旧标签命令')
    await wrapper.get('input[placeholder^="命令"]').setValue('echo old')
    await wrapper.find('.quick-add button').trigger('click')
    localStorage.setItem('aiops.username', 'bob')
    window.dispatchEvent(new StorageEvent('storage', { key: 'aiops.username', newValue: 'bob', storageArea: localStorage }))
    await nextTick()
    expect(wrapper.text()).not.toContain('旧标签命令')
    expect(sessionStorage.getItem('aiops.term.quick.session')).toBeNull()
    await wrapper.get('input[placeholder^="名称"]').setValue('不能保存')
    await wrapper.get('input[placeholder^="命令"]').setValue('echo no')
    await wrapper.find('.quick-add button').trigger('click')
    expect(sessionStorage.getItem('aiops.term.quick.session')).toBeNull()
    wrapper.unmount()
  })

  it('删除是独立原生按钮并且不会向终端发送命令', async () => {
    const wrapper = await connectBoth()
    await wrapper.get('input[placeholder^="名称"]').setValue('测试命令')
    await wrapper.get('input[placeholder^="命令"]').setValue('echo example')
    await wrapper.find('.quick-add button').trigger('click')
    const remove = wrapper.get('button[aria-label="删除快捷命令 测试命令"]')
    const entry = remove.element.parentElement!
    expect(entry.querySelectorAll(':scope > button')).toHaveLength(2)
    expect(entry.querySelector('button button')).toBeNull()
    const sentBefore = FakeWs.instances.reduce((total, ws) => total + ws.sent.length, 0)
    await remove.trigger('click')
    expect(wrapper.text()).not.toContain('测试命令')
    expect(FakeWs.instances.reduce((total, ws) => total + ws.sent.length, 0)).toBe(sentBefore)
    wrapper.unmount()
  })

  it('录制状态跟随活动会话，并反映写入失败', async () => {
    const wrapper = await connectBoth()
    const first = FakeWs.instances[0]
    const second = FakeWs.instances[1]
    first.onmessage?.({ data: JSON.stringify({ type: 'ready', recording: 'recording' }) })
    second.onmessage?.({ data: JSON.stringify({ type: 'ready', recording: 'off' }) })
    await nextTick()
    expect(wrapper.text()).not.toContain('录制中')
    expect(wrapper.get('.term-guarded-badge').text()).toBe('交互终端')
    expect(wrapper.get('.term-guarded-badge').attributes('title')).toContain('不逐条拦截')
    await wrapper.findAll('.term-tab')[0].trigger('click')
    expect(wrapper.text()).toContain('录制中')
    first.onmessage?.({ data: JSON.stringify({ type: 'recording', state: 'failed' }) })
    await nextTick()
    expect(wrapper.text()).toContain('录制失败')
    expect(wrapper.text()).not.toContain('录制中')
    wrapper.unmount()
  })

  beforeEach(() => {
    localStorage.clear()
    sessionStorage.clear()
    setActivePinia(createPinia())
    useAuthStore().setLogin('alice')
    vi.clearAllMocks()
    useEdition().setEdition('personal')
    useActiveTeam().setActiveTeam(null)
    listMock.mockResolvedValue({ code: 0, data: fleet(2) })
    groupMock.mockResolvedValue({ code: 0, data: [] })
    teamMock.mockResolvedValue({ code: 0, data: [] })
    testMock.mockResolvedValue({ code: 0, data: { connected: true } })
    FakeWs.instances = []
    terminals.length = 0
    screenLine.text = 'root@debian:~# '
    vi.stubGlobal('WebSocket', FakeWs)
  })
  afterEach(() => {
    const pinia = getActivePinia()
    if (pinia) disposePinia(pinia)
  })

  it('连接后为每台主机创建标签与 WebSocket', async () => {
    const wrapper = await connectBoth()

    expect(wrapper.findAll('.term-tab')).toHaveLength(2)
    expect(FakeWs.instances).toHaveLength(2)
    expect(FakeWs.instances[0].url).toContain('/ws/terminal?ticket=tk-1')
    expect(FakeWs.instances[1].url).toContain('ticket=tk-2')
    // 终端只有一个模式：真 PTY，前端固定按交互式握手
    expect(FakeWs.instances[0].url).toContain('mode=interactive')

    wrapper.unmount()
  })

  it('快捷卡和主机选择器都显示状态，按钮名称包含对应主机、状态与地址', async () => {
    const wrapper = mountPage()
    await settle()
    await wrapper.get('.term-new').trigger('click')
    for (const selector of ['.empty-host', '.host-pick-item']) {
      const [online, offline] = wrapper.findAll(selector)
      expect(online!.text()).toContain('在线')
      expect(online!.attributes('aria-label')).toContain('web-01，在线，root@10.0.0.1:22')
      expect(offline!.text()).toContain('离线')
      expect(offline!.attributes('aria-label')).toContain('db-01，离线，root@10.0.0.2:22')
    }
    wrapper.unmount()
  })

  it('整组同时发起，慢主机不阻塞，重复点全部只补齐未开的主机', async () => {
    const rows = fleet(3)
    listMock.mockResolvedValueOnce({ code: 0, data: rows })
    groupMock.mockResolvedValueOnce({ code: 0, data: [{ id: 1, name: '服务组', hostIds: [1, 3], hosts: [rows[0], rows[2]] }] })
    let finish!: (value: unknown) => void
    testMock.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    const wrapper = mountPage()
    await settle()
    await wrapper.get('.connect-group').trigger('click')
    await settle()
    expect(testMock.mock.calls).toEqual([[1], [3]])
    expect(ticketMock.mock.calls).toEqual([[3]])
    expect(wrapper.findAll('.pane-head').map(p => p.text())).toEqual([expect.stringContaining('web-01'), expect.stringContaining('node-3')])
    await wrapper.get('.term-new').trigger('click')
    await wrapper.get('.term-picker .connect-all').trigger('click')
    await settle()
    expect(testMock.mock.calls).toEqual([[1], [3], [2]])
    finish({ code: 0, data: { connected: true } })
    await settle()
    expect(ticketMock.mock.calls).toEqual([[3], [2], [1]])
    expect(wrapper.get('.term-pane.active').text()).toContain('db-01')
    expect(wrapper.get('.foot-batch').attributes('disabled')).toBeDefined()
    await wrapper.get('.pane-head').trigger('click')
    expect(wrapper.find('.term-panes.tiled').exists()).toBe(false)
    await wrapper.get('.layout-toggle').trigger('click')
    expect(wrapper.findAll('.tiled .term-pane')).toHaveLength(3)
    wrapper.unmount()
  })

  it('组加载失败不影响全部连接，单台换票失败退回名额且不会开启同步', async () => {
    groupMock.mockRejectedValueOnce(new Error('分组暂不可用'))
    ticketMock.mockResolvedValueOnce({ code: 403, message: '没有权限' })
    const wrapper = mountPage()
    await settle()
    expect(wrapper.text()).toContain('分组暂不可用')
    await wrapper.get('.connect-all').trigger('click')
    await settle()
    expect(wrapper.findAll('.term-tab')).toHaveLength(1)
    expect(FakeWs.instances[0].url).toContain('tk-2')
    await openHost(wrapper, 0)
    FakeWs.instances.forEach(ws => ws.ready())
    await nextTick()
    expect(wrapper.get('.foot-batch').attributes('aria-pressed')).toBe('false')
    wrapper.unmount()
  })

  it('超过剩余名额先让用户选，已有连接不占用新增选择', async () => {
    listMock.mockResolvedValueOnce({ code: 0, data: fleet(11) })
    const wrapper = mountPage()
    await settle()
    await openHost(wrapper, 0)
    await wrapper.get('.term-new').trigger('click')
    await wrapper.get('.connect-all').trigger('click')
    expect(ticketMock).toHaveBeenCalledTimes(1)
    expect(wrapper.get('.target-hint').text()).toContain('还可新建 8 个')
    const boxes = wrapper.findAll('.target-list input')
    expect(boxes).toHaveLength(10)
    for (const box of boxes.slice(2)) await box.setValue(true)
    expect(boxes[0].attributes('disabled')).toBeDefined()
    await wrapper.get('.apply-choice').trigger('click')
    await settle()
    expect(wrapper.findAll('.term-tab')).toHaveLength(9)
    expect(ticketMock).not.toHaveBeenCalledWith(2)
    expect(ticketMock).not.toHaveBeenCalledWith(3)
    expect(ticketMock).toHaveBeenCalledWith(11)
    wrapper.unmount()
  })

  it('同步仅发往勾选且已就绪的终端，切到未选主机后终止且不自动恢复', async () => {
    listMock.mockResolvedValueOnce({ code: 0, data: fleet(4) })
    const wrapper = mountPage()
    await settle()
    await wrapper.get('.connect-all').trigger('click')
    await settle()
    const sockets = FakeWs.instances
    sockets.slice(0, 3).forEach(ws => ws.ready())
    sockets[3].readyState = FakeWs.OPEN
    sockets[3].onopen?.()
    await nextTick()
    await wrapper.get('.foot-batch').trigger('click')
    const choices = wrapper.findAll('.target-list input')
    expect(choices).toHaveLength(3)
    expect(choices[0].attributes('disabled')).toBeDefined()
    await choices[2].setValue(true)
    await wrapper.get('.apply-choice').trigger('click')
    sockets[3].ready()
    sockets.forEach(ws => { ws.sent = [] })
    inputCallback(0)('uptime')
    inputCallback(0)('\r')
    expect(sockets[0].sent).toEqual(sockets[2].sent)
    expect(sockets[0].sent.map(s => JSON.parse(s).data)).toEqual(['uptime', '\r'])
    expect(sockets[1].sent).toHaveLength(0)
    expect(sockets[3].sent).toHaveLength(0)
    await wrapper.findAll('.term-tab')[1].trigger('click')
    await wrapper.findAll('.term-tab')[0].trigger('click')
    inputCallback(0)('x')
    expect(sockets[2].sent).toHaveLength(2)
    expect(wrapper.get('.foot-batch').attributes('aria-pressed')).toBe('false')
    wrapper.unmount()
  })

  it('同步中的两台受控终端分别确认，互不覆盖，拒绝和同意不广播', async () => {
    const wrapper = await connectBoth()
    await wrapper.get('.foot-batch').trigger('click')
    await wrapper.findAll('.target-list input')[0].setValue(true)
    await wrapper.get('.apply-choice').trigger('click')
    FakeWs.instances.forEach((ws, i) => {
      ws.sent = []
      ws.onmessage?.({ data: JSON.stringify({ type: 'confirm', command: 'op-' + i }) })
    })
    await nextTick()
    expect(wrapper.get('.foot-batch').attributes('aria-pressed')).toBe('false')
    expect(wrapper.get('.term-confirm-bar').text()).toContain('op-1')
    await wrapper.get('.term-confirm-acts .sk-btn-primary').trigger('click')
    await wrapper.findAll('.term-tab')[0].trigger('click')
    expect(wrapper.get('.term-confirm-bar').text()).toContain('op-0')
    await wrapper.get('.term-confirm-acts .sk-btn').trigger('click')
    expect(FakeWs.instances.map(ws => ws.sent.map(s => JSON.parse(s).type))).toEqual([['cancel'], ['force']])
    wrapper.unmount()
  })

  it('个人版不查团队，忽略其他范围的主机及混合资源组', async () => {
    const rows = [...fleet(2), { ...fleet(1, 7)[0], id: 3 }]
    listMock.mockResolvedValueOnce({ code: 0, data: rows })
    groupMock.mockResolvedValueOnce({ code: 0, data: [{ id: 4, name: '混合组', hostIds: [1, 3], hosts: rows }] })
    const wrapper = mountPage()
    await settle()
    expect(teamMock).not.toHaveBeenCalled()
    expect(wrapper.find('.term-scope').exists()).toBe(false)
    expect(wrapper.find('.connect-group').exists()).toBe(false)
    await wrapper.get('.connect-all').trigger('click')
    await settle()
    expect(ticketMock.mock.calls).toEqual([[1], [2]])
    wrapper.unmount()
  })

  it('团队版按本组建连，个人会话不参与同步，切组清理旧组，禁止只读连接', async () => {
    useEdition().setEdition('enterprise')
    const { setActiveTeam } = useActiveTeam()
    setActiveTeam(7)
    const rows = [...fleet(2, 7), { ...fleet(1)[0], id: 3 }, { ...fleet(1, 8)[0], id: 4 }]
    listMock.mockResolvedValue({ code: 0, data: rows })
    teamMock.mockResolvedValue({ code: 0, data: [{ id: 7, myRole: 'OPERATOR' }, { id: 8, myRole: 'READONLY' }] })
    const wrapper = mountPage()
    await settle()
    await wrapper.get('.connect-all').trigger('click')
    await settle()
    expect(ticketMock.mock.calls).toEqual([[1], [2]])
    FakeWs.instances.forEach(ws => ws.ready())
    await wrapper.get('.term-scope').setValue('true')
    await openHost(wrapper, 0)
    FakeWs.instances[2].ready()
    await nextTick()
    expect(wrapper.get('.foot-batch').attributes('disabled')).toBeDefined()
    await wrapper.findAll('.term-tab')[0].trigger('click')
    await wrapper.get('.foot-batch').trigger('click')
    expect(wrapper.findAll('.target-list input')).toHaveLength(2)
    setActiveTeam(8)
    await settle()
    expect(FakeWs.instances.map(ws => ws.readyState)).toEqual([3, 3, 1])
    expect(wrapper.find('.target-list').exists()).toBe(false)
    await wrapper.get('.term-new').trigger('click')
    expect(wrapper.get('.host-pick-item').attributes('disabled')).toBeDefined()
    expect(wrapper.find('.connect-all').exists()).toBe(false)
    expect(ticketMock).not.toHaveBeenCalledWith(4)
    wrapper.unmount()
  })

  it('同步对象断线时停止，重连后不自动加入同步', async () => {
    const wrapper = await connectBoth()
    await wrapper.get('.foot-batch').trigger('click')
    await wrapper.findAll('.target-list input')[0].setValue(true)
    await wrapper.get('.apply-choice').trigger('click')
    const old = FakeWs.instances[0]
    old.close()
    old.onclose?.({ code: 1006 })
    await nextTick()
    expect(wrapper.get('.foot-batch').attributes('aria-pressed')).toBe('false')
    await openHost(wrapper, 0)
    FakeWs.instances[2].ready()
    await nextTick()
    inputCallback(2)('x')
    expect(FakeWs.instances[1].sent.join('')).not.toContain('"type":"input"')
    wrapper.unmount()
  })

  it('切换团队撤销旧组待连接任务，迟到的测试结果不能换票', async () => {
    useEdition().setEdition('enterprise')
    const { setActiveTeam } = useActiveTeam()
    setActiveTeam(7)
    teamMock.mockResolvedValue({ code: 0, data: [{ id: 7, myRole: 'ADMIN' }, { id: 8, myRole: 'ADMIN' }] })
    listMock.mockResolvedValue({ code: 0, data: [...fleet(2, 7), { ...fleet(1, 8)[0], id: 3 }] })
    let finish!: (value: unknown) => void
    testMock.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    const wrapper = mountPage()
    await settle()
    await wrapper.get('.connect-all').trigger('click')
    await settle()
    setActiveTeam(8)
    await settle()
    finish({ code: 0, data: { connected: true } })
    await settle()
    expect(ticketMock.mock.calls).toEqual([[2]])
    expect(FakeWs.instances[0].readyState).toBe(3)
    expect(wrapper.findAll('.term-tab')).toHaveLength(0)
    await wrapper.get('.connect-all').trigger('click')
    await settle()
    expect(ticketMock.mock.calls).toEqual([[2], [3]])
    wrapper.unmount()
  })

  it('输入转发给当前标签的主机', async () => {
    const wrapper = await connectBoth()

    inputCallback(0)('ls')

    const sent = FakeWs.instances[0].sent.join('\n')
    expect(sent).toContain('"type":"input"')
    expect(sent).toContain('"data":"ls"')

    wrapper.unmount()
  })

  it('批量输入打开后，同时发给所有已连接主机', async () => {
    const wrapper = await connectBoth()
    await wrapper.findAll('.term-tab')[0].trigger('click')
    await wrapper.find('.foot-batch').trigger('click')
    await wrapper.findAll('.target-list input')[1].setValue(true)
    await wrapper.get('.apply-choice').trigger('click')

    inputCallback(0)('uptime')

    expect(FakeWs.instances[0].sent.join('\n')).toContain('"data":"uptime"')
    expect(FakeWs.instances[1].sent.join('\n')).toContain('"data":"uptime"')

    const replies = ['\x1b[?1;2c', '\x1b[>0;276;0c', '\x1b[0n', '\x1b[12;30R', '\x1b[?12;30R',
      '\x1b]11;rgb:0000/0000/0000\x1b\\', '\x1bP1$r0m\x1b\\', '\x1b[8;24;80t', '\x1b[?1;1$y']
    FakeWs.instances.forEach(ws => { ws.sent.length = 0 })
    replies.forEach(inputCallback(0))
    expect(FakeWs.instances[0].sent.map(payload => JSON.parse(payload).data)).toEqual(replies)
    expect(FakeWs.instances[1].sent).toEqual([])
    const modifiedF3 = '\x1b[1;2R'
    terminals[0].onKey.mock.calls[0][0]({ key: modifiedF3 })
    inputCallback(0)(modifiedF3)
    expect(FakeWs.instances[1].sent.map(payload => JSON.parse(payload).data)).toEqual([modifiedF3])

    wrapper.unmount()
  })

  it('仅同版跨标签页退出立即清除身份并关闭所有终端连接', async () => {
    const auth = useAuthStore()
    const wrapper = await connectBoth()
    const generation = localStorage.getItem('aiops.authGen')
    localStorage.setItem('team.aiops.authGen', 'other')
    window.dispatchEvent(new StorageEvent('storage', { key: 'team.aiops.authGen', newValue: 'other', storageArea: localStorage }))
    window.dispatchEvent(new StorageEvent('storage', { key: 'team.aiops.session', newValue: null, storageArea: localStorage }))
    expect(auth.loggedIn).toBe(true)
    expect(FakeWs.instances.every(ws => ws.readyState === 1)).toBe(true)

    localStorage.removeItem('aiops.session')
    localStorage.removeItem('aiops.username')
    localStorage.setItem('aiops.authGen', 'signed-out')
    window.dispatchEvent(new StorageEvent('storage', { key: 'aiops.authGen', oldValue: generation, newValue: 'signed-out', storageArea: localStorage }))
    expect(auth.loggedIn).toBe(false)
    expect(auth.username).toBe('')
    expect(FakeWs.instances.every(ws => ws.readyState === 3)).toBe(true)
    expect(terminals.every(term => term.dispose.mock.calls.length === 1)).toBe(true)
    wrapper.unmount()
  })

  it('关闭标签会关闭对应 WebSocket', async () => {
    const wrapper = await connectBoth()
    const first = FakeWs.instances[0]

    await wrapper.findAll('.term-tab-close')[0].trigger('click')
    await settle()

    expect(first.readyState).toBe(3)
    expect(wrapper.findAll('.term-tab')).toHaveLength(1)

    wrapper.unmount()
  })

  it('已建立的连接异常断开后能从同一个主机按钮重新连接', async () => {
    const wrapper = mountPage()
    await settle()
    await openHost(wrapper, 0)
    const old = FakeWs.instances[0]!
    old.readyState = 3
    old.onclose?.({ code: 1006 })
    await openHost(wrapper, 0)
    expect(ticketMock).toHaveBeenCalledTimes(2)
    expect(FakeWs.instances).toHaveLength(2)
    expect(wrapper.findAll('.term-tab')).toHaveLength(1)
    wrapper.unmount()
  })

  it.each(['关标签', '卸载页面'])('%s 时取消等待中的换票，迟到的票据不会开启连接', async (action) => {
    let finishTicket!: (result: { code: number; data: { ticket: string; expiresIn: number } }) => void
    ticketMock.mockImplementationOnce(() => new Promise(resolve => { finishTicket = resolve }))
    const wrapper = mountPage()
    await settle()
    await openHost(wrapper, 0)
    expect(ticketMock).toHaveBeenCalledWith(1)
    expect(wrapper.findAll('.term-tab')).toHaveLength(1)
    expect(FakeWs.instances).toHaveLength(0)
    if (action === '卸载页面') {
      wrapper.unmount()
    } else {
      await wrapper.get('.term-tab-close').trigger('click')
      await openHost(wrapper, 0)
      expect(FakeWs.instances).toHaveLength(1)
    }
    finishTicket({ code: 0, data: { ticket: 'old-ticket', expiresIn: 60 } })
    await settle()
    expect(FakeWs.instances.some(ws => ws.url.includes('old-ticket'))).toBe(false)
    if (action === '关标签') {
      expect(wrapper.findAll('.term-tab')).toHaveLength(1)
      expect(ticketMock).toHaveBeenCalledTimes(2)
      wrapper.unmount()
    }
  })

  it('终端输出写入 xterm', async () => {
    const wrapper = await connectBoth()

    FakeWs.instances[0].onmessage?.({
      data: JSON.stringify({ type: 'output', data: 'hello' }),
    })

    expect(terminals[0].write).toHaveBeenCalledWith('hello')

    wrapper.unmount()
  })

  it('回车时把屏幕当前行带给服务端，供 AI 识别 @ai', async () => {
    const wrapper = await connectBoth()

    screenLine.text = 'root@debian:~# @ai 找出最大的日志文件'
    inputCallback(0)('\r')

    expect(FakeWs.instances[0].sent.join('\n')).toContain('"line":"root@debian:~# @ai 找出最大的日志文件"')

    wrapper.unmount()
  })

  it('AI 提示浮层显示服务端返回的文案', async () => {
    const wrapper = await connectBoth()

    FakeWs.instances[0].onmessage?.({
      data: JSON.stringify({ type: 'ai_notice', level: 'error', message: 'AI 已拦截：命中风险命令' }),
    })
    await nextTick()

    expect(wrapper.find('.ai-notice').text()).toContain('AI 已拦截')

    wrapper.unmount()
  })

  it('AI 生成期间键盘被冻结', async () => {
    const wrapper = await connectBoth()

    FakeWs.instances[0].onmessage?.({
      data: JSON.stringify({ type: 'ai_notice', level: 'info', message: 'AI 正在生成命令…' }),
    })
    await nextTick()
    const before = FakeWs.instances[0].sent.length

    inputCallback(0)('ls')

    expect(FakeWs.instances[0].sent.length).toBe(before)

    wrapper.unmount()
  })

  it('点「AI 助手」打开设置弹窗', async () => {
    const wrapper = await connectBoth()

    await wrapper.find('.foot-ai').trigger('click')
    await settle()

    expect(wrapper.text()).toContain('风险命令拦截')

    wrapper.unmount()
  })

  it('切到别的页面再回来，连接不断、标签保留', async () => {
    // 复刻布局层的写法：router-view + keep-alive 只缓存终端页
    const OtherView = defineComponent({ render: () => h('div', 'other') })
    const AppShell = defineComponent({
      render() {
        return h(RouterView, null, {
          default: ({ Component }: { Component: unknown }) =>
            h(KeepAlive, { include: 'TerminalView' }, () => h(Component as never)),
        })
      },
    })

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/terminal', name: 'terminal', component: TerminalView },
        { path: '/other', name: 'other', component: OtherView },
      ],
    })
    await router.push('/terminal')
    await router.isReady()

    const wrapper = mount(AppShell, {
      global: { plugins: [router], stubs: aiStubs, directives: { loading: {} } },
    })
    await settle()
    await openHost(wrapper, 0)
    FakeWs.instances.forEach(ws => ws.ready())
    expect(wrapper.findAll('.term-tab')).toHaveLength(1)

    await router.push('/other')
    await settle()
    await router.push('/other?host=2')
    await settle()

    // 组件被缓存而不是销毁：连接一个都没关
    expect(ticketMock).not.toHaveBeenCalledWith(2)
    expect(FakeWs.instances).toHaveLength(1)
    expect(FakeWs.instances.every((ws) => ws.readyState === 1)).toBe(true)

    await router.push('/terminal?host=2')
    await settle()

    // 仅回到终端页才打开第二台；已有会话仍保留。
    expect(wrapper.findAll('.term-tab')).toHaveLength(2)
    expect(FakeWs.instances).toHaveLength(2)
    expect(FakeWs.instances[0].readyState).toBe(1)
    expect(ticketMock.mock.calls.filter(([id]) => id === 2)).toHaveLength(1)

    wrapper.unmount()
  })

  it('换票失败时回收标签与终端，当前标签回到原来那条', async () => {
    const wrapper = await connectBoth()
    expect(wrapper.findAll('.term-tab')).toHaveLength(2)

    // 第二台主机的票失效
    ticketMock.mockImplementationOnce(async () => ({ code: 500, message: '没有部署授权' }))
    // 再打开一台新主机（同 id 已被缓存，换一台不存在的会被拦；用直接调用模拟第三台）
    const vm = wrapper.vm as unknown as {
      openTerminal: (h: { id: number; name: string; host: string; port: number }) => Promise<void>
      tabs: Array<{ hostId: number }>
      runtime: Map<number, unknown>
    }
    await vm.openTerminal({ id: 9, name: 'host-c', host: '10.0.0.9', port: 22 })
    await settle()

    // 失败的那条标签没有留下来，也没有登记运行时对象
    expect(vm.tabs.map((t) => t.hostId)).toEqual([1, 2])
    expect(vm.runtime.has(9)).toBe(false)
    expect(wrapper.findAll('.term-tab')).toHaveLength(2)
    wrapper.unmount()
  })

  it('打开失败的终端没有占掉名额，重试同一台会重新建标签', async () => {
    ticketMock.mockImplementationOnce(async () => ({ code: 500, message: '换票失败' }))
    const wrapper = mountPage()
    await flushPromises()

    await openHost(wrapper, 0)
    await settle()
    expect(wrapper.findAll('.term-tab')).toHaveLength(0)

    // 重试同一台：票正常后应正常建一条，不会因为"已经开过"被跳过
    await openHost(wrapper, 0)
    await settle()
    expect(wrapper.findAll('.term-tab')).toHaveLength(1)
    wrapper.unmount()
  })

  it('带 ?host= 进入时自动连上那台主机，已有标签则直接切过去', async () => {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/terminal', name: 'terminal', component: TerminalView },
        { path: '/hosts', name: 'hosts', component: { render: () => null } },
        { path: '/diagnose', name: 'diagnose', component: { render: () => null } },
      ],
    })
    await router.push('/terminal?host=2')
    await router.isReady()

    const wrapper = mount(TerminalView, {
      global: { plugins: [router], stubs: aiStubs, directives: { loading: {} } },
    })
    await settle()

    // 只为被指定的那台建连接，不是默认第一台
    expect(FakeWs.instances).toHaveLength(1)
    expect(FakeWs.instances[0].url).toContain('ticket=tk-2')
    expect(wrapper.findAll('.term-tab')).toHaveLength(1)

    // 再次带同一个 host 进入：不重连，不新增标签
    await router.push('/terminal?host=1')
    await settle()
    await router.push('/terminal?host=2')
    await settle()
    expect(FakeWs.instances.filter((w) => w.url.includes('tk-2'))).toHaveLength(1)
    wrapper.unmount()
  })

  it('团队共享主机普通成员换票返回 allowInteractive=false 时自动连接受控终端并支持拦截提示与高危确认', async () => {
    ticketMock.mockImplementationOnce(async (hostId: number) => ({
      code: 0,
      data: { ticket: `tk-op-${hostId}`, expiresIn: 60, allowInteractive: false, mode: 'guarded' } as never,
    }))
    const wrapper = mountPage()
    await flushPromises()

    await openHost(wrapper, 0)
    await settle()
    expect(FakeWs.instances).toHaveLength(1)
    expect(FakeWs.instances[0].url).toContain('mode=guarded')

    const ws = FakeWs.instances[0]
    ws.readyState = FakeWs.OPEN
    ws.onopen?.()
    ws.onmessage?.({ data: JSON.stringify({ type: 'ready', hostName: 'web-01', mode: 'guarded', recording: 'off' }) })
    await nextTick()
    expect(wrapper.get('.term-guarded-badge').text()).toContain('受控终端')

    ws.onmessage?.({ data: JSON.stringify({ type: 'blocked', command: 'passwd', reason: '禁止通过命令通道执行系统改密' }) })
    expect(terminals[0].write).toHaveBeenCalledWith(expect.stringContaining('安全护栏已拦截'))

    ws.onmessage?.({ data: JSON.stringify({ type: 'confirm', command: 'docker rm web', reason: '删除容器需要确认' }) })
    await nextTick()
    expect(wrapper.get('.term-confirm-bar').text()).toContain('docker rm web')
    await wrapper.get('.term-confirm-acts .sk-btn-primary').trigger('click')
    expect(ws.sent.some((raw) => raw.includes('"type":"force"') && raw.includes('docker rm web'))).toBe(true)
    expect(wrapper.find('.term-confirm-bar').exists()).toBe(false)
    wrapper.unmount()
  })
})

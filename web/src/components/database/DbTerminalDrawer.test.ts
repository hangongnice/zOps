import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import DbTerminalDrawer from './DbTerminalDrawer.vue'

const ticket = vi.hoisted(() => vi.fn())
vi.mock('@/api/terminal', () => ({ terminalTicket: ticket }))

const terminals: Array<{ dispose: ReturnType<typeof vi.fn>; write: ReturnType<typeof vi.fn> }> = []
vi.mock('@xterm/xterm', () => ({ Terminal: class {
  cols = 80
  rows = 24
  open = vi.fn()
  loadAddon = vi.fn()
  dispose = vi.fn()
  write = vi.fn()
  focus = vi.fn()
  onData = vi.fn()
  constructor() { terminals.push(this) }
} }))
vi.mock('@xterm/addon-fit', () => ({ FitAddon: class { fit = vi.fn() } }))

const sockets: FakeSocket[] = []
class FakeSocket {
  static OPEN = 1
  readyState = FakeSocket.OPEN
  close = vi.fn()
  send = vi.fn()
  onmessage: ((event: { data: string }) => void) | null = null
  constructor(readonly url: string) { sockets.push(this) }
}

const observers: FakeObserver[] = []
class FakeObserver {
  observe = vi.fn()
  disconnect = vi.fn()
  constructor(readonly callback: () => void) { observers.push(this) }
}

afterEach(() => vi.unstubAllGlobals())

function pendingTicket() {
  let resolve!: (value: unknown) => void
  const promise = new Promise<unknown>(done => { resolve = done })
  return { promise, resolve }
}

it('只连接较新的目标，关闭时释放其 socket、观察器和终端', async () => {
  vi.stubGlobal('WebSocket', FakeSocket)
  vi.stubGlobal('ResizeObserver', FakeObserver)
  const a = pendingTicket()
  const b = pendingTicket()
  ticket.mockReturnValueOnce(a.promise).mockReturnValueOnce(b.promise)
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/', component: { template: '<div />' } },
  ] })
  await router.push('/')
  const wrapper = mount(DbTerminalDrawer, {
    props: { modelValue: true, hostId: 1, engine: 'mysql', serviceName: 'A', canManage: true },
    global: {
      plugins: [router], directives: { loading: {} },
      stubs: { ElDialog: { template: '<div><slot name="header" /><slot /></div>' }, ElButton: true },
    },
  })
  await wrapper.setProps({ hostId: 2, engine: 'postgres', serviceName: 'B' })
  expect(ticket.mock.calls).toEqual([[1], [2]])
  b.resolve({ code: 0, data: { ticket: 'ticket-b' } })
  await flushPromises()
  a.resolve({ code: 0, data: { ticket: 'ticket-a' } })
  await flushPromises()

  expect(sockets).toHaveLength(1)
  expect(sockets[0].url).toContain('ticket=ticket-b')
  expect(terminals).toHaveLength(1)
  expect(observers).toHaveLength(1)
  expect(observers[0].observe).toHaveBeenCalledTimes(1)
  const oldMessage = sockets[0].onmessage!
  await wrapper.setProps({ modelValue: false })
  oldMessage({ data: '{"type":"output","data":"late"}' })
  observers[0].callback()
  expect(sockets[0].close).toHaveBeenCalledTimes(1)
  expect(observers[0].disconnect).toHaveBeenCalledTimes(1)
  expect(terminals[0].dispose).toHaveBeenCalledTimes(1)
  expect(terminals[0].write).not.toHaveBeenCalled()
  expect(sockets[0].send).not.toHaveBeenCalled()
  wrapper.unmount()
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, nextTick } from 'vue'

/**
 * 控制台连接回归：
 * 取票是慢请求，期间可能关闭、重连或卸载。每一种都要保证「不留孤儿连接」，
 * 且旧实例迟到的事件不能改写当前状态。
 */

interface FakeRfb {
  url: string
  element: HTMLElement
  closed: boolean
  handlers: Record<string, Array<() => void>>
  scaleViewport: boolean
  resizeSession: boolean
  focus: () => void
  disconnect: () => void
  addEventListener: (type: string, fn: () => void) => void
  fire: (type: string) => void
}

const mocks = vi.hoisted(() => ({
  getConsoleTicket: vi.fn(),
  instances: [] as FakeRfb[],
}))

vi.mock('@/api/vm', () => ({ getConsoleTicket: mocks.getConsoleTicket }))
vi.mock('@novnc/novnc', () => {
  class Rfb implements FakeRfb {
    url: string
    element: HTMLElement
    closed = false
    handlers: Record<string, Array<() => void>> = {}
    scaleViewport = false
    resizeSession = false
    focus = vi.fn()
    constructor(element: HTMLElement, url: string) {
      this.element = element
      this.url = url
      mocks.instances.push(this)
    }
    addEventListener(type: string, fn: () => void) {
      ;(this.handlers[type] ||= []).push(fn)
    }
    fire(type: string) {
      for (const fn of this.handlers[type] ?? []) fn()
    }
    disconnect() {
      this.closed = true
    }
  }
  return { default: Rfb }
})

import VmConsole from './VmConsole.vue'

function deferred<T>() {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => { resolve = r })
  return { promise, resolve }
}

/** 弹窗在单测里用轻量替身：只需要渲染默认插槽，事件保持透传。 */
const ElDialogStub = defineComponent({
  props: { modelValue: Boolean, title: String },
  emits: ['update:modelValue'],
  setup(props, { slots }) {
    return () => (props.modelValue ? h('div', { class: 'stub-dialog' }, [slots.default?.(), slots.footer?.()]) : null)
  },
})

function mountConsole(props: { hostId: number | null; vmName: string }) {
  return mount(VmConsole, {
    props: { modelValue: false, ...props },
    global: { stubs: { 'el-dialog': ElDialogStub } },
  })
}

/** 打开弹窗（真实用法是父组件把 modelValue 从 false 改成 true）。 */
async function open(wrapper: ReturnType<typeof mountConsole>) {
  await wrapper.setProps({ modelValue: true })
  await flushPromises()
}

beforeEach(() => {
  vi.clearAllMocks()
  mocks.instances.length = 0
})

afterEach(() => vi.useRealTimers())

describe('VmConsole · 异步连接', () => {
  const okTicket = () => ({ code: 0, data: { ticket: 't-1', port: 5900 } })

  it('VNC协议握手超时后断开并显示可重试的错误', async () => {
    vi.useFakeTimers()
    mocks.getConsoleTicket.mockResolvedValue(okTicket())
    const wrapper = mountConsole({ hostId: 5, vmName: 'web-01' })
    await open(wrapper)
    const connection = mocks.instances[0]!
    await vi.advanceTimersByTimeAsync(20_000)
    expect(connection.closed).toBe(true)
    expect(wrapper.text()).toContain('VNC 连接超时')
    connection.fire('connect')
    await nextTick()
    expect(wrapper.text()).toContain('VNC 连接超时')
    wrapper.unmount()
  })

  it('连接成功后不会再被握手超时关闭', async () => {
    vi.useFakeTimers()
    mocks.getConsoleTicket.mockResolvedValue(okTicket())
    const wrapper = mountConsole({ hostId: 5, vmName: 'web-01' })
    await open(wrapper)
    const connection = mocks.instances[0]!
    connection.fire('connect')
    await vi.advanceTimersByTimeAsync(30_000)
    expect(connection.closed).toBe(false)
    expect(wrapper.find('.vnc-status').exists()).toBe(false)
    wrapper.unmount()
  })

  it('取票期间关闭弹窗：票据返回后不再建立连接', async () => {
    const d = deferred<{ code: number; data: { ticket: string } }>()
    mocks.getConsoleTicket.mockReturnValue(d.promise)
    const wrapper = mountConsole({ hostId: 5, vmName: 'web-01' })
    await open(wrapper)

    await wrapper.setProps({ modelValue: false })
    d.resolve(okTicket())
    await flushPromises()

    expect(mocks.instances).toHaveLength(0)
    wrapper.unmount()
  })

  it('取票期间卸载：票据返回后不再建立连接', async () => {
    const d = deferred<{ code: number; data: { ticket: string } }>()
    mocks.getConsoleTicket.mockReturnValue(d.promise)
    const wrapper = mountConsole({ hostId: 5, vmName: 'web-01' })
    await open(wrapper)

    wrapper.unmount()
    d.resolve(okTicket())
    await flushPromises()

    expect(mocks.instances).toHaveLength(0)
  })

  it.each([false, true])('重连只使用最新票据，旧票先到=%s', async oldFirst => {
    const first = deferred<{ code: number; data: { ticket: string } }>()
    const second = deferred<{ code: number; data: { ticket: string } }>()
    mocks.getConsoleTicket.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    const wrapper = mountConsole({ hostId: 5, vmName: 'web-01' })
    await open(wrapper)
    const retry = wrapper.findAll('button').find(b => b.text().includes('重新连接'))!
    await retry.trigger('click')
    await flushPromises()
    for (const current of [!oldFirst, oldFirst]) {
      const request = current ? second : first
      request.resolve({ code: 0, data: { ticket: current ? 't-2' : 't-1' } })
      await flushPromises()
      expect(mocks.instances).toHaveLength(current || !oldFirst ? 1 : 0)
      if (mocks.instances.length) expect(mocks.instances[0]!.url).toContain('t-2')
    }
    wrapper.unmount()
  })

  it('旧实例迟到的 connect 事件不改写当前连接状态', async () => {
    mocks.getConsoleTicket.mockResolvedValue(okTicket())
    const wrapper = mountConsole({ hostId: 5, vmName: 'web-01' })
    await open(wrapper)
    const old = mocks.instances[0]!

    const retry = wrapper.findAll('button').find((b) => b.text().includes('重新连接'))!
    await retry.trigger('click')
    await flushPromises()
    expect(mocks.instances).toHaveLength(2)
    const fresh = mocks.instances[1]!
    fresh.fire('connect')
    await nextTick()

    old.fire('disconnect')
    await flushPromises()
    // 新连接仍是已连接状态：旧实例的事件不能把它改成「已断开」。
    expect(wrapper.find('.vnc-status').exists()).toBe(false)

    wrapper.unmount()
  })

  it('初始就打开（modelValue=true）时正常取票并建连', async () => {
    mocks.getConsoleTicket.mockResolvedValue(okTicket())
    const wrapper = mount(VmConsole, {
      props: { modelValue: true, hostId: 5, vmName: 'web-01' },
      global: { stubs: { 'el-dialog': ElDialogStub } },
    })
    await flushPromises()

    expect(mocks.getConsoleTicket).toHaveBeenCalledWith(5, 'web-01')
    expect(mocks.instances).toHaveLength(1)
    wrapper.unmount()
  })

  it('点「关闭」立即断开，不等父组件回传 modelValue', async () => {
    mocks.getConsoleTicket.mockResolvedValue(okTicket())
    const wrapper = mountConsole({ hostId: 5, vmName: 'web-01' })
    await open(wrapper)
    const conn = mocks.instances[0]!

    const closeBtn = wrapper.findAll('button').find((b) => b.text() === '关闭')!
    await closeBtn.trigger('click')
    await flushPromises()

    expect(conn.closed).toBe(true)
    expect(wrapper.emitted('update:modelValue')?.at(-1)).toEqual([false])
    wrapper.unmount()
  })

  it('弹窗自身发 update:modelValue=false 时立即作废当前连接', async () => {
    mocks.getConsoleTicket.mockResolvedValue(okTicket())
    const wrapper = mountConsole({ hostId: 5, vmName: 'web-01' })
    await open(wrapper)
    const conn = mocks.instances[0]!

    wrapper.findComponent(ElDialogStub).vm.$emit('update:modelValue', false)
    await flushPromises()

    expect(conn.closed).toBe(true)
    wrapper.unmount()
  })

  it('关闭弹窗会断开当前实例', async () => {
    mocks.getConsoleTicket.mockResolvedValue(okTicket())
    const wrapper = mountConsole({ hostId: 5, vmName: 'web-01' })
    await open(wrapper)
    const conn = mocks.instances[0]!

    await wrapper.setProps({ modelValue: false })
    await flushPromises()
    expect(conn.closed).toBe(true)
    wrapper.unmount()
  })

  it('切换主机/虚拟机名会重建连接，旧实例被断开', async () => {
    mocks.getConsoleTicket.mockResolvedValue(okTicket())
    const wrapper = mountConsole({ hostId: 5, vmName: 'web-01' })
    await open(wrapper)
    const old = mocks.instances[0]!

    await wrapper.setProps({ hostId: 6, vmName: 'web-02' })
    await flushPromises()

    expect(old.closed).toBe(true)
    expect(mocks.getConsoleTicket).toHaveBeenLastCalledWith(6, 'web-02')
    expect(mocks.instances).toHaveLength(2)
    wrapper.unmount()
  })
})

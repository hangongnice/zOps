import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { takeResourceChat } from '@/utils/resourceChat'

const mocks = vi.hoisted(() => ({
  listHosts: vi.fn(),
  getProcesses: vi.fn(),
  killProcess: vi.fn(),
  confirm: vi.fn(),
  push: vi.fn(),
}))
vi.mock('vue-router',async original => ({...await original<typeof import('vue-router')>(), useRouter:()=>({push:mocks.push})}))

vi.mock('@/api/host', () => ({ listHosts: mocks.listHosts }))
vi.mock('@/api/hostinfo', () => ({
  getProcesses: mocks.getProcesses,
  killProcess: mocks.killProcess,
  humanDuration: (s: number) => `${s}s`,
  humanMemory: (kb: number) => `${kb}KB`,
}))

vi.mock('@/plugins/element-plus', () => ({ ElMessage: { success: vi.fn(), error: vi.fn() }, ElMessageBox: { confirm: mocks.confirm } }))

import ProcessView from '@/views/host/ProcessView.vue'

const HOSTS = [
  { id: 1, name: '主机 A' },
  { id: 2, name: '主机 B' },
]

function processList(id: number, load: string) {
  return {
    code: 0,
    data: {
      hostId: id,
      hostName: `host-${id}`,
      loadAverage: load,
      uptimeSeconds: 10,
      total: 0,
      items: [],
    },
  }
}

const stubs = {
  ElDialog: {props:['modelValue'], template:'<section v-if="modelValue" role="dialog"><slot/><slot name="footer"/></section>'},
  RouterLink: { template: '<a><slot /></a>' },
  ElSelect: {
    props: ['modelValue'],
    emits: ['update:modelValue', 'change'],
    template:
      '<select :value="modelValue" @change="$emit(\'change\', Number($event.target.value))"><slot /></select>',
  },
  ElOption: {
    props: ['label', 'value'],
    template: '<option :value="value">{{ label }}</option>',
  },
  ElTable: {
    props: ['data'],
    template: '<div><slot /></div>',
  },
  ElTableColumn: { template: '<div />' },
}

function mountPage() {
  return mount(ProcessView, {
    global: { stubs, directives: { loading: {} } },
  })
}

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((r) => {
    resolve = r
  })
  return { promise, resolve }
}

beforeEach(() => {
  vi.clearAllMocks()
  mocks.confirm.mockResolvedValue('confirm')
  mocks.killProcess.mockResolvedValue({ code: 0 })
  mocks.listHosts.mockResolvedValue({ code: 0, data: HOSTS })
  mocks.getProcesses.mockImplementation(async (id: number) => processList(id, `load-${id}`))
})

describe('结束进程身份', () => {
  const row = { pid: 123, ppid: 1, user: 'root', cpuPct: 1, memPct: 1, rssKb: 10,
    state: 'S', elapsedSeconds: 5, command: 'worker', bootId: 'a1234567-1234-1234-1234-123456789012', startTicks: '42' }

  it('确认后携带固定身份提交', async () => {
    mocks.getProcesses.mockResolvedValue({code:0, data:{...processList(1, 'load').data, items:[row]}})
    const wrapper = mountPage()
    await flushPromises()
    const vm = wrapper.vm as unknown as { stopProcess: (item: typeof row) => Promise<void> }
    await vm.stopProcess(row)
    expect(mocks.killProcess).toHaveBeenCalledWith(1, 123, row.bootId, '42', false)
    wrapper.unmount()
  })
  it('只有详情显示完整命令，草稿仅传当前主机的采样指标，不自动发送', async () => {
    const item={...row, command:'worker --sample-marker=private-argument'}
    mocks.getProcesses.mockResolvedValue({code:0,data:{...processList(1,'load').data,items:[item]}})
    const p=mountPage()
    await flushPromises()
    expect(p.text()).not.toContain('private-argument')
    await p.get('.proc-name').trigger('click')
    expect(p.get('[role=dialog]').text()).toContain('private-argument')
    await p.get('.proc-actions button').trigger('click')
    const key=mocks.push.mock.calls[0]![0].query.resource
    const draft=takeResourceChat(key)
    expect(draft).toMatchObject({target:{hostId:1},start:false})
    expect(draft?.prompt).not.toContain('private-argument')
    expect(mocks.killProcess).not.toHaveBeenCalled()
    p.unmount()
  })
  it('内存取样从当前主机重新读取，响应主机不一致时不显示其他机器的进程', async () => {
    const p=mountPage()
    await flushPromises()
    mocks.getProcesses.mockResolvedValue(processList(2,'wrong-host'))
    await p.get('.scope button:last-child').trigger('click'); await flushPromises()
    expect(mocks.getProcesses).toHaveBeenLastCalledWith(1,'mem')
    expect(p.text()).toContain('返回数据与所选主机不一致')
    expect(p.text()).not.toContain('wrong-host')
    p.unmount()
  })

  it('切换主机后旧确认不能提交，旧行立即清空', async () => {
    const confirm = deferred<string>()
    mocks.confirm.mockReturnValue(confirm.promise)
    const pending = deferred<ReturnType<typeof processList>>()
    mocks.getProcesses.mockImplementation((id: number) => id === 1
      ? Promise.resolve({ ...processList(1, 'old'), data: { ...processList(1, 'old').data, items: [row] } })
      : pending.promise)
    const wrapper = mountPage()
    await flushPromises()
    const vm = wrapper.vm as unknown as { stopProcess: (item: typeof row) => Promise<void>, data: unknown }
    const action = vm.stopProcess(row)
    await wrapper.get('select').setValue('2')
    expect(vm.data).toBeNull()
    confirm.resolve('confirm')
    await action
    expect(mocks.killProcess).not.toHaveBeenCalled()
    pending.resolve(processList(2, 'new'))
    await flushPromises()
    wrapper.unmount()
  })
})

describe('主机只读页 · 业务码与乱序响应', () => {
  it('慢速轮询未返回时不再发起下一轮，完成后仍接收这次结果', async () => {
    const wrapper = mountPage()
    await flushPromises()
    const slow = deferred<ReturnType<typeof processList>>()
    mocks.getProcesses.mockReturnValueOnce(slow.promise)
    const vm = wrapper.vm as unknown as { load: (silent?: boolean) => Promise<void> }
    const firstPoll = vm.load(true)
    await vm.load(true)
    try {
      expect(mocks.getProcesses).toHaveBeenCalledTimes(2)
      slow.resolve(processList(1, 'slow-poll-result'))
      await firstPoll
      expect(wrapper.text()).toContain('slow-poll-result')
    } finally {
      slow.resolve(processList(1, 'slow-poll-result'))
      wrapper.unmount()
    }
  })

  it('主机列表 403 时显示错误，不伪装成“还没有主机”', async () => {
    mocks.listHosts.mockResolvedValue({ code: 403, message: '没有权限查看主机' })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('没有权限查看主机')
    expect(wrapper.text()).not.toContain('还没有可管理的主机')
    expect(mocks.getProcesses).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('快速切换主机时只接收最新目标的响应', async () => {
    const slow = deferred<ReturnType<typeof processList>>()
    mocks.getProcesses.mockImplementation((id: number) => {
      if (id === 1) return slow.promise
      return Promise.resolve(processList(2, 'load-B'))
    })

    const wrapper = mountPage()
    await flushPromises()
    expect(mocks.getProcesses).toHaveBeenCalledWith(1)

    await wrapper.get('select').setValue('2')
    await flushPromises()
    expect(mocks.getProcesses).toHaveBeenCalledWith(2)
    expect(wrapper.text()).toContain('load-B')

    slow.resolve(processList(1, 'load-A'))
    await flushPromises()
    expect(wrapper.text()).toContain('load-B')
    expect(wrapper.text()).not.toContain('load-A')
    wrapper.unmount()
  })

  it('手动请求未完成时轮询等待，完成后正常清除加载状态', async () => {
    const slowManual = deferred<ReturnType<typeof processList>>()
    let firstManual = true
    mocks.getProcesses.mockImplementation((id: number) => {
      if (firstManual) {
        firstManual = false
        return slowManual.promise
      }
      return Promise.resolve(processList(id, 'polled'))
    })

    const wrapper = mountPage()
    await flushPromises()

    const vm = wrapper.vm as unknown as {
      load: (silent?: boolean) => Promise<void>
      loading: boolean
    }
    // 手动加载挂着（遮罩在）
    expect(vm.loading).toBe(true)

    // 手动请求未返回时轮询不另开请求，也不让正在显示的加载状态失效。
    await vm.load(true)
    await flushPromises()
    expect(mocks.getProcesses).toHaveBeenCalledTimes(1)
    expect(vm.loading).toBe(true)

    slowManual.resolve(processList(1, 'manual-result'))
    await flushPromises()
    expect(wrapper.text()).toContain('manual-result')
    expect(vm.loading).toBe(false)
    wrapper.unmount()
  })

  it('切换主机时在途请求不能继续遮住新主机的页面', async () => {
    const slowA = deferred<ReturnType<typeof processList>>()
    mocks.getProcesses.mockImplementation((id: number) =>
      id === 1 ? slowA.promise : Promise.resolve(processList(2, 'load-B')),
    )

    const wrapper = mountPage()
    await flushPromises()

    await wrapper.get('select').setValue('2')
    await flushPromises()

    const vm = wrapper.vm as unknown as { loading: boolean }
    expect(vm.loading).toBe(false)
    expect(wrapper.text()).toContain('load-B')

    slowA.resolve(processList(1, 'load-A'))
    await flushPromises()
    expect(wrapper.text()).not.toContain('load-A')
    wrapper.unmount()
  })
})

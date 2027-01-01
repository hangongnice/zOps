import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide, ref } from 'vue'
import { ElDialog } from 'element-plus/es/components/dialog/index'
import { ElInput } from 'element-plus/es/components/input/index'
import { ElInputNumber } from 'element-plus/es/components/input-number/index'
import { ElRadioButton, ElRadioGroup } from 'element-plus/es/components/radio/index'
import { ElOption, ElSelect } from 'element-plus/es/components/select/index'
import type { VmItem } from '@/api/vm'

const mocks = vi.hoisted(() => ({
  listHosts: vi.fn(),
  getVms: vi.fn(),
  getVmResources: vi.fn(),
  getVmDetail: vi.fn(),
  getConsoleTicket: vi.fn(),
  listVmIsos: vi.fn(),
  createVmIso: vi.fn(),
  finishVmIso: vi.fn(),
  failVmIso: vi.fn(),
  updateVmIso: vi.fn(),
  deleteVmIso: vi.fn(),
  operateVm: vi.fn(),
  removeVm: vi.fn(),
  renameVm: vi.fn(),
  createVm: vi.fn(),
  createVmNetwork: vi.fn(),
  createVmPool: vi.fn(),
  setVmNetworkAutostart: vi.fn(),
  setVmNetworkDescription: vi.fn(),
  deleteVmNetwork: vi.fn(),
  listVmTemplates: vi.fn(),
  saveVmTemplate: vi.fn(),
  deleteVmTemplate: vi.fn(),
  listSnapshots: vi.fn(),
  createSnapshot: vi.fn(),
  revertSnapshot: vi.fn(),
  deleteSnapshot: vi.fn(),
  deleteVmVolume: vi.fn(),
  resizeVmDisk: vi.fn(),
  updateVmConfig: vi.fn(),
  getVmGovernanceOverview: vi.fn(),
  listVmQuotaRequests: vi.fn(),
  assignVmOwner: vi.fn(),
  submitVmQuotaRequest: vi.fn(),
  startUpload: vi.fn(),
  confirm: vi.fn(),
  prompt: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
  info: vi.fn(),
  push: vi.fn(),
}))

vi.mock('@/api/host', () => ({ listHosts: mocks.listHosts }))
vi.mock('@/api/vm', () => ({
  getVms: mocks.getVms,
  getVmResources: mocks.getVmResources,
  getVmDetail: mocks.getVmDetail,
  getConsoleTicket: mocks.getConsoleTicket,
  listVmIsos: mocks.listVmIsos,
  createVmIso: mocks.createVmIso,
  finishVmIso: mocks.finishVmIso,
  failVmIso: mocks.failVmIso,
  updateVmIso: mocks.updateVmIso,
  deleteVmIso: mocks.deleteVmIso,
  operateVm: mocks.operateVm,
  removeVm: mocks.removeVm,
  renameVm: mocks.renameVm,
  createVm: mocks.createVm,
  createVmNetwork: mocks.createVmNetwork,
  createVmPool: mocks.createVmPool,
  setVmNetworkAutostart: mocks.setVmNetworkAutostart,
  setVmNetworkDescription: mocks.setVmNetworkDescription,
  deleteVmNetwork: mocks.deleteVmNetwork,
  listVmTemplates: mocks.listVmTemplates,
  saveVmTemplate: mocks.saveVmTemplate,
  deleteVmTemplate: mocks.deleteVmTemplate,
  listSnapshots: mocks.listSnapshots,
  createSnapshot: mocks.createSnapshot,
  revertSnapshot: mocks.revertSnapshot,
  deleteSnapshot: mocks.deleteSnapshot,
  deleteVmVolume: mocks.deleteVmVolume,
  resizeVmDisk: mocks.resizeVmDisk,
  updateVmConfig: mocks.updateVmConfig,
}))
vi.mock('@/api/vmQuota', () => ({
  getVmGovernanceOverview: mocks.getVmGovernanceOverview,
  listVmQuotaRequests: mocks.listVmQuotaRequests,
  assignVmOwner: mocks.assignVmOwner,
  submitVmQuotaRequest: mocks.submitVmQuotaRequest,
  setMemberVmQuota: vi.fn(),
  clearAdminVmQuota: vi.fn(),
  approveVmQuotaRequest: vi.fn(),
  rejectVmQuotaRequest: vi.fn(),
  cancelVmQuotaRequest: vi.fn(),
  formatQuotaMem: (mb: number) => (mb >= 1024 ? `${(mb / 1024).toFixed(mb % 1024 === 0 ? 0 : 1)} GiB` : `${mb} MiB`),
}))
vi.mock('@/composables/useChunkedUpload', () => ({
  formatBytes: (n: number) => `${n}B`,
  useChunkedUpload: () => ({
    progress: ref(0),
    uploading: ref(false),
    start: mocks.startUpload,
    cancel: vi.fn(),
  }),
}))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }) }))
vi.mock('@novnc/novnc', () => ({
  default: class extends EventTarget {
    disconnect() {}
  },
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: {
    success: mocks.success,
    error: mocks.error,
    warning: mocks.warning,
    info: mocks.info,
  },
  ElMessageBox: { confirm: mocks.confirm, prompt: mocks.prompt },
}))

import VirtualMachineView from '@/views/deploy/VirtualMachineView.vue'
import { useEdition } from '@/composables/useEdition'

const HOST = { id: 5, name: 'kvm-host' }
const runningVm: VmItem = {
  name: 'web-01', state: 'running', vcpus: 4, memoryKb: 4194304, autostart: true, uuid: '0d5a1f1e', osType: 'hvm',
}
const shutOffVm: VmItem = { ...runningVm, name: 'archive-01', state: 'shut off', autostart: false, uuid: '20f18aef' }
const pausedVm: VmItem = { ...runningVm, name: 'etl-01', state: 'paused', autostart: false, uuid: '72a816ff' }

function useVm(item: VmItem) {
  mocks.getVms.mockResolvedValue(vmOverview({ items: [item] }))
  mocks.getVmDetail.mockResolvedValue({
    code: 0, data: { item, disks: [], nics: [], arch: 'x86_64', machine: 'pc', memoryUsedKb: 1024 },
  })
}

function vmOverview(over: Record<string, unknown> = {}) {
  return {
    code: 0,
    data: {
      hostId: 5,
      hostName: 'kvm-host',
      env: { available: true, message: null, version: '11.3.0', service: 'active' },
      items: [runningVm],
      ...over,
    },
  }
}

function resources() {
  return {
    code: 0,
    data: {
      networks: [{ name: 'default', state: 'active', autostart: true, persistent: true }],
      storages: [
        { name: 'default', state: 'active', autostart: true, type: 'dir', path: '/var/lib/libvirt/images' },
      ],
      volumes: [
        { pool: 'default', name: 'debian-13.iso', type: 'file', path: '/var/lib/libvirt/images/debian-13.iso' },
      ],
    },
  }
}

function iso(over: Record<string, unknown> = {}) {
  return {
    id: 9,
    hostId: 5,
    name: 'debian-13',
    type: 'debian',
    source: 'server',
    path: '/var/lib/libvirt/images/debian-13.iso',
    status: 'ready',
    sizeBytes: 700 * 1024 * 1024,
    description: null,
    error: null,
    createdBy: 'admin',
    createdAt: '2026-11-13T10:00:00Z',
    exists: true,
    ...over,
  }
}

const stubs = {
  RouterLink: { template: '<a><slot /></a>' },
  ElSelect: {
    props: ['modelValue'],
    emits: ['update:modelValue', 'change'],
    template:
      '<select :value="modelValue" @change="$emit(\'update:modelValue\', Number($event.target.value)); $emit(\'change\', Number($event.target.value))"><slot /></select>',
  },
  ElOption: { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
  // 弹窗要渲染 footer，否则「确认」点不到
  ElDialog: {
    props: ['modelValue', 'title'],
    template: '<section v-if="modelValue" class="dialog" role="dialog" :aria-label="title"><slot /><slot name="footer" /></section>',
  },
  ElCheckbox: { template: '<label><slot /></label>' },
  ElSwitch: { template: '<button type="button" role="switch" />' },
  ElTable: defineComponent({
    props: { data: { type: Array, default: () => [] } },
    setup(props, { slots }) {
      provide('tableRows', () => props.data as unknown[])
      return () => h('div', slots.default?.())
    },
  }),
  ElTableColumn: defineComponent({
    setup(_, { slots }) {
      const rows = inject<() => unknown[]>('tableRows', () => [])
      return () =>
        h(
          'div',
          { class: 'stub-cell' },
          rows().map((row, index) => h('div', slots.default?.({ row, $index: index }))),
        )
    },
  }),
  ElButton: {
    props: ['type', 'link', 'plain', 'disabled', 'size'],
    emits: ['click'],
    template:
      '<button type="button" :disabled="disabled" @click="$emit(\'click\', $event)"><slot /></button>',
  },
  ElInput: defineComponent({
    props: ['modelValue', 'type', 'rows', 'placeholder', 'disabled'],
    emits: ['update:modelValue', 'input'],
    setup(props, { emit }) {
      return () => {
        const val = props.modelValue ?? ''
        const on = (e: Event) => {
          emit('update:modelValue', (e.target as HTMLInputElement).value)
          emit('input', (e.target as HTMLInputElement).value)
        }
        return props.type === 'textarea'
          ? h('textarea', { value: val, placeholder: props.placeholder, disabled: props.disabled, onInput: on })
          : h('input', { value: val, placeholder: props.placeholder, disabled: props.disabled, onInput: on })
      }
    },
  }),
  ElInputNumber: {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input type="number" :value="modelValue" @input="$emit(\'update:modelValue\', Number($event.target.value))" />',
  },
  ElDivider: { template: '<span class="divider" />' },
  ElEmpty: { props: ['description'], template: '<div class="empty">{{ description }}</div>' },
  ElRadioGroup: { props: ['modelValue'], emits: ['change'], template: '<div><slot /></div>' },
  ElRadioButton: { props: ['value'], template: '<label><slot /></label>' },
  ElTag: { props: ['type', 'round', 'effect'], template: '<span class="tag"><slot /></span>' },
  ElProgress: { props: ['percentage'], template: '<div class="progress" />' },
  ElDropdown: { template: '<div><slot /><slot name="dropdown" /></div>' },
  ElDropdownMenu: { template: '<div><slot /></div>' },
  ElDropdownItem: { emits: ['click'], template: '<button type="button" data-menu-item @click="$emit(\'click\')"><slot /></button>' },
  ElTooltip: { template: '<span><slot /></span>' },
  ElAlert: { props: ['title'], template: '<div class="alert">{{ title }}<slot name="default" /></div>' },
}

const formComponents = { ElDialog, ElInput, ElInputNumber, ElOption, ElRadioButton, ElRadioGroup, ElSelect }
const nonFormStubs = Object.fromEntries(Object.entries(stubs).filter(([name]) => !(name in formComponents)))

function mountPage(realForms = false) {
  return mount(VirtualMachineView, {
    attachTo: realForms ? document.body : undefined,
    global: {
      components: realForms ? formComponents : {},
      stubs: realForms ? { ...nonFormStubs, transition: false } : stubs,
      directives: { loading: {} },
    },
  })
}

type Wrapper = ReturnType<typeof mountPage>

function button(wrapper: Wrapper, text: string) {
  const all = wrapper.findAll('button')
  const normalized = (b: { text: () => string }) => b.text().replace(/\s+/g, ' ').trim()
  return all.find((b) => normalized(b) === text) ?? all.find((b) => normalized(b).startsWith(text))
}

function dialogButton(wrapper: Wrapper, text: string) {
  return wrapper
    .find('.dialog')
    .findAll('button')
    .find((b) => b.text().trim() === text)
}

/** 页签按钮文字带条数角标（「镜像 1」），按 role=tab 的下标点更稳。 */
async function openTab(wrapper: Wrapper, label: string) {
  const tabBtn = wrapper.findAll('.p-tabs button').find((b) => b.text().includes(label))
  expect(tabBtn, `没有找到页签：${label}`).toBeTruthy()
  await tabBtn!.trigger('click')
  await flushPromises()
}

beforeEach(() => {
  vi.clearAllMocks()
  mocks.listHosts.mockResolvedValue({ code: 0, data: [HOST] })
  mocks.getVms.mockResolvedValue(vmOverview())
  mocks.getVmResources.mockResolvedValue(resources())
  mocks.listVmIsos.mockResolvedValue({ code: 0, data: [iso()] })
  mocks.listVmTemplates.mockResolvedValue({ code: 0, data: [] })
  mocks.listSnapshots.mockResolvedValue({ code: 0, data: [] })
  mocks.getConsoleTicket.mockResolvedValue({ code: 400, message: '这台虚拟机没有可用的图形控制台' })
})

describe('虚拟机页 · 创建向导', () => {
  it('重新进入页时在当前账号可见主机中恢复手选宿主机', async () => {
    localStorage.setItem('aiops.username','vm-choice-test')
    mocks.listHosts.mockResolvedValue({code:0,data:[HOST,{id:6,name:'second'}]})
    let w = mountPage()
    try {
      await flushPromises()
      await w.get('select[aria-label="选择目标主机"]').setValue('6')
      await flushPromises()
      w.unmount()
      mocks.getVms.mockClear()
      w = mountPage()
      await flushPromises()
      expect(mocks.getVms.mock.calls).toEqual([[6]])
      w.unmount()
      mocks.listHosts.mockResolvedValue({code:0,data:[HOST]})
      w = mountPage()
      await flushPromises()
      expect(mocks.getVms).toHaveBeenLastCalledWith(HOST.id)
    } finally {
      w.unmount()
      localStorage.removeItem('aiops.username')
      localStorage.removeItem('aiops.host.vms.vm-choice-test')
    }
  })
  it('列表视图可使用完整电源菜单，危险操作确认明确目标虚拟机', async () => {
    localStorage.setItem('VM-VIEW', 'table')
    mocks.confirm.mockResolvedValue('confirm')
    mocks.operateVm.mockResolvedValue({ code: 0, data: '' })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.get('[aria-label="web-01 电源操作 · 运行中"]').element.tagName).toBe('BUTTON')
    expect(wrapper.find('.vm-status-trigger button').exists()).toBe(false)
    expect(button(wrapper, '暂停')).toBeTruthy()
    mocks.confirm.mockRejectedValueOnce('cancel')
    await button(wrapper, '强制关机')!.trigger('click')
    await flushPromises()
    expect(mocks.operateVm).not.toHaveBeenCalled()
    await button(wrapper, '强制关机')!.trigger('click')
    await flushPromises()
    expect(mocks.confirm.mock.calls[0][1]).toContain('web-01')
    expect(mocks.operateVm).toHaveBeenCalledWith(5, 'web-01', 'destroy')
    wrapper.unmount()
    localStorage.removeItem('VM-VIEW')
  })

  it('暂停状态可恢复或断电，不提供错误的开机操作', async () => {
    mocks.getVms.mockResolvedValue(vmOverview({ items: [
      { name: 'paused-vm', state: 'paused', vcpus: 1, memoryKb: 524288, uuid: 'qa', autostart: false },
    ] }))
    const wrapper = mountPage()
    await flushPromises()
    expect(button(wrapper, '开机')!.attributes('disabled')).toBeDefined()
    expect(button(wrapper, '恢复')!.attributes('disabled')).toBeUndefined()
    expect(button(wrapper, '强制断电')!.attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('开机失败原因持续留在页面，刷新后清除，不隐藏虚拟机列表', async () => {
    mocks.getVms.mockResolvedValue(vmOverview({ items: [
      { name: 'qa-vm', state: 'shut off', vcpus: 1, memoryKb: 524288, uuid: 'qa', autostart: false },
    ] }))
    mocks.operateVm.mockResolvedValue({ code: 502, message: 'Could not open qa.qcow2: Permission denied' })
    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '开机')!.trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('qa-vm 开机失败：Could not open qa.qcow2: Permission denied')
    expect(button(wrapper, '开机')!.attributes('disabled')).toBeUndefined()
    await wrapper.get('button[aria-label="刷新"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('可选择登记在存储池目录以外的就绪镜像，排除失败和未确认镜像', async () => {
    mocks.getVmResources.mockResolvedValue({ ...resources(), data: { ...resources().data, volumes: [] } })
    mocks.listVmIsos.mockResolvedValue({ code: 0, data: [
      iso({ name: 'downloaded-alpine', path: '/var/lib/libvirt/images/vm-iso/alpine.iso', probeStatus: 'EXISTS' }),
      iso({ id: 10, name: 'failed-download', path: '/tmp/failed.iso', status: 'failed' }),
      iso({ id: 11, name: 'missing-file', path: '/tmp/missing.iso', probeStatus: 'MISSING' }),
      iso({ id: 12, name: 'unchecked-file', path: '/tmp/unchecked.iso', probeStatus: 'UNKNOWN' }),
    ] })
    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '创建')!.trigger('click')
    expect(wrapper.get('#vm-create-iso').findAll('option').map(option => option.text())).toEqual(['downloaded-alpine'])
    expect(wrapper.get('#vm-create-iso option').attributes('value')).toBe('/var/lib/libvirt/images/vm-iso/alpine.iso')
    wrapper.unmount()
  })

  it('已登记路径不重复列出或回退到失败镜像，仍兼容未登记的存储池 ISO', async () => {
    mocks.listVmIsos.mockResolvedValue({ code: 0, data: [
      iso({ name: 'registered-debian', status: 'failed' }),
      iso({ id: 10, name: 'ready-alpine', path: '/tmp/alpine.iso', probeStatus: 'EXISTS' }),
    ] })
    const data = resources().data
    mocks.getVmResources.mockResolvedValue({ code: 0, data: { ...data, volumes: [
      ...data.volumes,
      { pool: 'default', name: 'legacy.iso', type: 'file', path: '/var/lib/libvirt/images/legacy.iso' },
    ] } })
    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '创建')!.trigger('click')
    expect(wrapper.get('#vm-create-iso').findAll('option').map(option => option.text())).toEqual(['ready-alpine', 'legacy.iso'])
    wrapper.unmount()
  })

  it('提交使用打开抽屉时的目标主机，并发送真实的网络和存储池选项', async () => {
    mocks.createVm.mockResolvedValue({ code: 0, data: '' })
    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '创建')!.trigger('click')
    await wrapper.get('#vm-create-name').setValue('demo-01')
    await wrapper.get('#vm-create-cpu').setValue(4)
    expect(mocks.createVm).not.toHaveBeenCalled()
    ;(wrapper.vm as unknown as { hostId: number }).hostId = 6
    await wrapper.get('#vm-create-form').trigger('submit')
    await flushPromises()
    expect(mocks.createVm).toHaveBeenCalledWith(5, expect.objectContaining({
      name: 'demo-01', vcpus: 4, memoryMb: 2048, network: 'default', pool: 'default', diskBus: 'virtio', start: true,
    }))
    expect(wrapper.find('.vm-create-dialog').exists()).toBe(false)
    wrapper.unmount()
  })

  it('资源数值越界时留在配置步骤，具体错误就地显示', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '创建')!.trigger('click')
    await wrapper.get('#vm-create-name').setValue('demo-01')
    await wrapper.get('#vm-create-memory').setValue(0)
    await wrapper.get('#vm-create-form').trigger('submit')
    expect(wrapper.get('[role="alert"]').text()).toContain('内存须为')
    expect(wrapper.find('.vm-create-dialog').exists()).toBe(true)
    expect(mocks.createVm).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('创建失败保留表单，重复提交不会并发创建', async () => {
    const result = deferred<{ code: number; message: string }>()
    mocks.createVm.mockReturnValue(result.promise)
    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '创建')!.trigger('click')
    await wrapper.get('#vm-create-name').setValue('demo-01')
    await wrapper.get('#vm-create-form').trigger('submit')
    await wrapper.get('#vm-create-form').trigger('submit')
    expect(mocks.createVm).toHaveBeenCalledTimes(1)
    result.resolve({ code: 409, message: '虚拟机名称已存在' })
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toBe('虚拟机名称已存在')
    expect((wrapper.get('#vm-create-name').element as HTMLInputElement).value).toBe('demo-01')
    wrapper.unmount()
  })
})

describe('虚拟机页 · KVM 状态矩阵', () => {
  afterEach(() => {
    localStorage.removeItem('VM-VIEW')
    vi.useRealTimers()
  })

  const powerMenus = [
    { vm: runningVm, label: '运行中', enabled: ['关机', '重启', '暂停', '强制断电'] },
    { vm: shutOffVm, label: '已关闭', enabled: ['开机'] },
    { vm: pausedVm, label: '已暂停', enabled: ['恢复', '强制断电'] },
  ]

  describe.each(['table', 'card'])('%s 视图', (mode) => {
    it.each(powerMenus)('$label 有可见状态与正确的电源和控制台操作', async ({ vm, label, enabled }) => {
      localStorage.setItem('VM-VIEW', mode)
      useVm(vm)
      const w = mountPage()
      try {
        await flushPromises()
        const status = w.get(`button[aria-label="${vm.name} 电源操作 · ${label}"]`)
        expect(status.get('.p-status').text()).toBe(label)
        expect(status.get('span[aria-hidden="true"]').text()).toBe('⌄')
        const actions = status.element.parentElement!.querySelectorAll<HTMLButtonElement>('[data-menu-item]')
        expect(Array.from(actions).filter(b => !b.disabled).map(b => b.textContent!.trim())).toEqual(enabled)
        const rename = button(w, mode === 'card' ? '重命名' : '改名')!.element as HTMLButtonElement
        expect(rename.disabled).toBe(vm.state !== 'shut off')
        const vnc = w.find<HTMLButtonElement>(`button[aria-label="VNC控制台 · ${vm.name}"]`)
        if (vm.state === 'running') expect(vnc.element.disabled).toBe(false)
        else if (mode === 'card') expect(vnc.element.disabled).toBe(true)
        else expect(vnc.exists()).toBe(false)
      } finally {
        w.unmount()
      }
    })
  })

  it('运行中把重启、强制断电和正常关机交给正确的宿主机和实例', async () => {
    localStorage.setItem('VM-VIEW', 'table')
    useVm(runningVm)
    mocks.operateVm.mockResolvedValue({ code: 0, data: '' })
    mocks.confirm.mockResolvedValue('confirm')
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    const w = mountPage()
    try {
      await flushPromises()
      for (const name of ['重启', '强制断电', '关机']) {
        await button(w, name)!.trigger('click')
        await flushPromises()
      }
      expect(mocks.operateVm.mock.calls).toEqual([
        [HOST.id, runningVm.name, 'reboot'],
        [HOST.id, runningVm.name, 'destroy'],
        [HOST.id, runningVm.name, 'shutdown'],
      ])
      expect(mocks.confirm.mock.calls.map(([, title]) => title)).toEqual([
        'web-01 · 确认重启', 'web-01 · 确认强制关机', 'web-01 · 确认关机',
      ])
      expect(mocks.info).toHaveBeenCalledWith(expect.stringContaining('已发送关机信号'))
      expect(mocks.getVms).toHaveBeenCalledTimes(3)
      await vi.advanceTimersByTimeAsync(4000)
      expect(mocks.getVms).toHaveBeenCalledTimes(4)
    } finally {
      w.unmount()
    }
  })

  it('VNC 取票失败显示原因，重连仍以原运行实例取票', async () => {
    useVm(runningVm)
    const w = mountPage()
    try {
      await flushPromises()
      await w.get('[aria-label="VNC控制台 · web-01"]').trigger('click')
      // 首次点击触发控制台分包加载。等待导入完成后再检查取票反馈。
      await vi.dynamicImportSettled()
      await vi.waitFor(() => expect(w.get('.vnc-status').text()).toContain('没有可用的图形控制台'))
      mocks.getConsoleTicket.mockResolvedValueOnce({ code: 0, data: { ticket: 'fixture-only' } })
      await button(w, '重新连接')!.trigger('click')
      await flushPromises()
      expect(mocks.getConsoleTicket.mock.calls).toEqual([[HOST.id, runningVm.name], [HOST.id, runningVm.name]])
      expect(w.get('.vnc-status').text()).toContain('正在连接 VNC')
    } finally {
      w.unmount()
    }
  })

  it('运行实例的详情支持创建、回滚和删除快照', async () => {
    useVm(runningVm)
    const snapshot = { name: 'deploy-safe', created: '2026-12-02 09:00:00', state: 'running', parent: '' }
    mocks.listSnapshots
      .mockResolvedValueOnce({ code: 0, data: [] })
      .mockResolvedValueOnce({ code: 0, data: [snapshot] })
      .mockResolvedValueOnce({ code: 0, data: [snapshot] })
    mocks.prompt.mockResolvedValue({ value: snapshot.name })
    mocks.confirm.mockResolvedValue('confirm')
    for (const fn of [mocks.createSnapshot, mocks.revertSnapshot, mocks.deleteSnapshot]) fn.mockResolvedValue({ code: 0 })
    const w = mountPage()
    try {
      await flushPromises()
      await button(w, runningVm.name)!.trigger('click')
      await flushPromises()
      expect(dialogButton(w, '调整 CPU / 内存')?.attributes('disabled')).toBeDefined()
      await dialogButton(w, '新建快照')!.trigger('click')
      await flushPromises()
      await dialogButton(w, '回滚')!.trigger('click')
      await flushPromises()
      await dialogButton(w, '删除')!.trigger('click')
      await flushPromises()
      for (const fn of [mocks.createSnapshot, mocks.revertSnapshot, mocks.deleteSnapshot]) {
        expect(fn).toHaveBeenCalledExactlyOnceWith(HOST.id, runningVm.name, snapshot.name)
      }
    } finally {
      w.unmount()
    }
  })

  it('已关机实例可重命名、开机、保存 CPU 与内存配置并选择保留磁盘', async () => {
    useVm(shutOffVm)
    const renamed = { ...shutOffVm, name: 'archive-02' }
    mocks.prompt.mockResolvedValue({ value: renamed.name })
    mocks.renameVm.mockImplementationOnce(async () => {
      useVm(renamed)
      return { code: 0 }
    })
    mocks.operateVm.mockResolvedValue({ code: 0 })
    mocks.updateVmConfig.mockResolvedValue({ code: 0 })
    mocks.removeVm.mockResolvedValue({ code: 0 })
    mocks.confirm.mockResolvedValueOnce('confirm').mockRejectedValueOnce('cancel')
    const w = mountPage()
    try {
      await flushPromises()
      await button(w, '改名')!.trigger('click')
      await flushPromises()
      expect(mocks.renameVm).toHaveBeenCalledExactlyOnceWith(HOST.id, shutOffVm.name, renamed.name)
      await button(w, '开机')!.trigger('click')
      await flushPromises()
      expect(mocks.operateVm).toHaveBeenCalledExactlyOnceWith(HOST.id, renamed.name, 'start')
      await button(w, renamed.name)!.trigger('click')
      await flushPromises()
      await dialogButton(w, '调整 CPU / 内存')!.trigger('click')
      await w.get('#vm-config-cpu').setValue('6')
      await w.get('#vm-config-memory').setValue('3072')
      await button(w, '确认')!.trigger('click')
      await flushPromises()
      expect(mocks.updateVmConfig).toHaveBeenCalledExactlyOnceWith(HOST.id, renamed.name, 6, 3072)
      await button(w, '删除')!.trigger('click')
      await flushPromises()
      expect(mocks.removeVm).toHaveBeenCalledExactlyOnceWith(HOST.id, renamed.name, false)
    } finally {
      w.unmount()
    }
  })

  it('暂停实例可恢复、强制断电，调整配置入口不可用', async () => {
    localStorage.setItem('VM-VIEW', 'table')
    useVm(pausedVm)
    mocks.operateVm.mockResolvedValue({ code: 0 })
    mocks.confirm.mockResolvedValue('confirm')
    const w = mountPage()
    try {
      await flushPromises()
      await button(w, pausedVm.name)!.trigger('click')
      await flushPromises()
      expect(dialogButton(w, '调整 CPU / 内存')?.attributes('disabled')).toBeDefined()
      await button(w, '恢复')!.trigger('click')
      await flushPromises()
      await button(w, '强制关机')!.trigger('click')
      await flushPromises()
      expect(mocks.operateVm.mock.calls).toEqual([
        [HOST.id, pausedVm.name, 'resume'],
        [HOST.id, pausedVm.name, 'destroy'],
      ])
      expect(mocks.updateVmConfig).not.toHaveBeenCalled()
    } finally {
      w.unmount()
    }
  })

  it.each([
    ['virsh 不可用', () => mocks.getVms.mockResolvedValueOnce(vmOverview({
      items: [], env: { available: false, message: 'virsh: command not found', version: '', service: 'inactive' },
    })), 'virsh: command not found', '重新读取'],
    ['后端业务错误', () => mocks.getVms.mockResolvedValueOnce({ code: 502, message: 'libvirt 连接失败' }),
      'libvirt 连接失败', '重试'],
    ['请求异常', () => mocks.getVms.mockRejectedValueOnce(new Error('连接宿主机超时')), '连接宿主机超时', '重试'],
    ['主机凭据错误', () => mocks.getVms.mockResolvedValueOnce({ code: 502, message: '这台主机没有可用的登录口令' }),
      '这台主机没有可用的登录口令', '重试'],
    ['缺少虚拟化环境', () => mocks.getVms.mockResolvedValueOnce({ code: 0, data: null }), '读取虚拟机信息失败', '重试'],
  ] as const)('%s 有错误提示，重试后恢复实例列表', async (_name, fail, reason, retry) => {
    fail()
    const w = mountPage()
    try {
      await flushPromises()
      expect(w.get('[role="alert"]').text()).toContain(reason)
      expect(w.text()).not.toContain('暂无虚拟机')
      expect(button(w, '创建')).toBeUndefined()
      await button(w, retry)!.trigger('click')
      await flushPromises()
      expect(mocks.getVms.mock.calls).toEqual([[HOST.id], [HOST.id]])
      expect(w.find('[role="alert"]').exists()).toBe(false)
      expect(w.text()).toContain('运行中')
      expect(button(w, '创建')).toBeDefined()
    } finally {
      w.unmount()
    }
  })
})

function inputLabel(id: string) {
  const input = document.getElementById(id) as HTMLInputElement | null
  expect(input).toBeInstanceOf(HTMLInputElement)
  return Array.from(input!.labels ?? []).map(label => label.textContent?.trim()).join(' ')
}

async function focusInDialog(name: string) {
  await vi.waitFor(() => {
    const dialog = document.querySelector(`[role="dialog"][aria-label="${name}"] .el-dialog`)
    expect(dialog).not.toBeNull()
    expect(dialog!.contains(document.activeElement), document.activeElement?.outerHTML.slice(0, 240)).toBe(true)
  }, { timeout: 3000 })
}

async function expectDialogClosed(name: string, opener: Element) {
  await vi.waitFor(() => {
    const overlay = document.querySelector(`[role="dialog"][aria-label="${name}"]`)?.closest<HTMLElement>('.el-overlay')
    expect(!overlay || overlay.style.display === 'none').toBe(true)
    expect(document.activeElement).toBe(opener)
  }, { timeout: 3000 })
}

function pressEscape() {
  document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', bubbles: true }))
}

describe('虚拟机页 · 真实表单与弹窗键盘行为', () => {
  it('视图切换和规格字段有可访问名称，Esc 与取消都回到创建按钮', async () => {
    const w = mountPage(true)
    try {
      await flushPromises()
      const modes = w.get('[role="radiogroup"][aria-label="虚拟机展示方式"]')
      expect(modes.findAll('input[type="radio"]').map(radio => (
        Array.from((radio.element as HTMLInputElement).labels ?? []).map(label => label.textContent?.trim()).join('')
      ))).toEqual(['卡片视图', '列表视图'])
      const launch = button(w, '创建')!
      launch.element.focus()
      await launch.trigger('click')
      await focusInDialog('创建虚拟机 · kvm-host')
      expect(inputLabel('vm-create-cpu')).toBe('CPU 核数（核）')
      expect(inputLabel('vm-create-memory')).toBe('内存（GiB）')
      expect(inputLabel('vm-create-disk')).toBe('磁盘容量（GiB）')
      pressEscape()
      await expectDialogClosed('创建虚拟机 · kvm-host', launch.element)

      await launch.trigger('click')
      await focusInDialog('创建虚拟机 · kvm-host')
      const dialog = document.activeElement!.closest('[role="dialog"]')!
      const cancel = Array.from(dialog.querySelectorAll('button')).find(b => b.textContent?.trim() === '取消')!
      cancel.click()
      await expectDialogClosed('创建虚拟机 · kvm-host', launch.element)
    } finally {
      w.unmount()
    }
  })

  it('内嵌 VNC 控制台通过标题栏 Esc 和关闭按钮都恢复入口焦点', async () => {
    useVm(runningVm)
    const w = mountPage(true)
    try {
      await flushPromises()
      const launch = w.get<HTMLButtonElement>('[aria-label="VNC控制台 · web-01"]')
      for (const method of ['escape','click']) {
        launch.element.focus()
        await launch.trigger('click')
        await vi.waitFor(() => expect(w.find('.vm-inline-console .vnc-head button').exists()).toBe(true))
        const close = w.get<HTMLButtonElement>('.vm-inline-console .vnc-head button')
        await w.get('.vnc-screen').trigger('keydown', {key:'Escape'})
        expect(w.find('.vm-inline-console').exists()).toBe(true)
        close.element.focus()
        if (method === 'escape') await close.trigger('keydown', { key: 'Escape' })
        else await close.trigger('click')
        await flushPromises()
        expect(w.find('.vm-inline-console').exists()).toBe(false)
        expect(document.activeElement).toBe(launch.element)
      }
    } finally { w.unmount() }
  })
})

describe('虚拟机页 · 网络与存储池', () => {
  it('显示网络真实配置，提交创建请求并重新读取资源', async () => {
    const data = resources().data
    mocks.getVmResources.mockResolvedValue({ code: 0, data: { ...data, networks: [{
      ...data.networks[0], type: 'NAT', cidr: '192.168.122.0/24', gateway: '192.168.122.1',
      dhcpStart: '192.168.122.2', dhcpEnd: '192.168.122.254', usedIps: 2, attachedVms: 1,
    }] } })
    mocks.createVmNetwork.mockResolvedValue({ code: 0, data: '' })
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '网络')
    expect(wrapper.get('.vm-net-card').text()).toContain('192.168.122.0/24')
    expect(button(wrapper, '删除')!.attributes()).toHaveProperty('disabled')
    await button(wrapper, '创建')!.trigger('click')
    await wrapper.get('#vm-resource-name').setValue('test-net')
    await wrapper.get('#vm-resource-form').trigger('submit')
    await flushPromises()
    expect(mocks.createVmNetwork).toHaveBeenCalledWith(5, expect.objectContaining({
      name: 'test-net', type: 'nat', cidr: '192.168.100.0/24', autostart: true,
    }))
    expect(mocks.getVmResources).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('在虚拟机表单内创建存储池，保留已填写的虚拟机名称', async () => {
    mocks.createVmPool.mockResolvedValue({ code: 0, data: '' })
    const wrapper = mountPage()
    await flushPromises()
    await button(wrapper, '创建')!.trigger('click')
    await wrapper.get('#vm-create-name').setValue('vm-name')
    await button(wrapper, '创建存储池')!.trigger('click')
    await wrapper.get('#vm-resource-name').setValue('ssd')
    await wrapper.get('#vm-pool-path').setValue('/data/vms')
    await wrapper.get('#vm-resource-form').trigger('submit')
    await flushPromises()
    expect(mocks.createVmPool).toHaveBeenCalledWith(5, { name: 'ssd', path: '/data/vms', autostart: true, description: '' })
    expect((wrapper.get('#vm-create-name').element as HTMLInputElement).value).toBe('vm-name')
    wrapper.unmount()
  })
})

describe('虚拟机页 · 镜像库', () => {
  it('镜像页签展示来源、类型与状态，源文件丢失时优先显示「源文件已删除」', async () => {
    mocks.listVmIsos.mockResolvedValue({
      code: 0,
      data: [
        iso(),
        iso({ id: 10, name: 'missing', path: '/opt/iso/missing.iso', exists: false }),
      ],
    })
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')

    const text = wrapper.text()
    expect(text).toContain('debian-13')
    expect(text).toContain('服务器选择')
    expect(text).toContain('Debian')
    expect(text).toContain('源文件已删除')
    wrapper.unmount()
  })

  it('服务器选择：登记目标机已有文件，带来源与路径提交', async () => {
    mocks.createVmIso.mockResolvedValue({ code: 0, data: iso() })
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')

    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()

    const dialog = wrapper.find('.dialog')
    const inputs = dialog.findAll('input')
    await inputs[0]!.setValue('centos-9')
    // 服务器选择分支的路径输入框
    const pathInput = inputs.find((i) => i.attributes('placeholder')?.includes('.iso'))
    await pathInput!.setValue('/var/lib/libvirt/images/centos-9.iso')

    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.createVmIso).toHaveBeenCalledWith(5, expect.objectContaining({
      source: 'server',
      name: 'centos-9',
      path: '/var/lib/libvirt/images/centos-9.iso',
    }))
    wrapper.unmount()
  })

  it('远程下载：地址不是 http(s) 时挡在提交前，不发请求', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()

    // 切到「远程下载」
    const radio = wrapper.findAll('label').find((l) => l.text().includes('远程下载'))
    expect(radio).toBeTruthy()
    // el-radio-group 的 change 不被 stub 触发，这里直接改组件状态更接近真实交互
    const vm = wrapper.vm as unknown as { isoForm: { source: string } }
    vm.isoForm.source = 'download'
    await flushPromises()

    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.createVmIso).not.toHaveBeenCalled()
    expect(mocks.warning).toHaveBeenCalled()
    wrapper.unmount()
  })

  it('删除镜像默认只删记录，确认「同时删除文件」才带 deleteFile', async () => {
    mocks.deleteVmIso.mockResolvedValue({ code: 0, data: 'deleted' })
    mocks.confirm.mockResolvedValueOnce('confirm').mockResolvedValueOnce('confirm')

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')

    await button(wrapper, '删除')!.trigger('click')
    await flushPromises()

    expect(mocks.deleteVmIso).toHaveBeenCalledWith(5, 9, true)
    wrapper.unmount()
  })

  it('后端拒绝时如实展示原因，不当作成功', async () => {
    mocks.createVmIso.mockResolvedValue({ code: 400, message: '目标机上没有这个文件' })
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()

    const dialog = wrapper.find('.dialog')
    const inputs = dialog.findAll('input')
    await inputs[0]!.setValue('centos-9')
    const pathInput = inputs.find((i) => i.attributes('placeholder')?.includes('.iso'))
    await pathInput!.setValue('/var/lib/libvirt/images/centos-9.iso')
    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.error).toHaveBeenCalledWith('目标机上没有这个文件')
    wrapper.unmount()
  })
})

function deferred<T>() {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => { resolve = r })
  return { promise, resolve }
}

/** 把镜像表单切成「本地上传」并塞一个假文件，不经过真实的文件选择框。 */
function fillUploadForm(wrapper: Wrapper) {
  const vm = wrapper.vm as unknown as {
    isoForm: Record<string, unknown>
    isoFile: File | null
  }
  vm.isoForm.source = 'upload'
  vm.isoForm.name = 'ubuntu-24'
  vm.isoForm.path = '/var/lib/libvirt/images/vm-iso/ubuntu-24.iso'
  vm.isoFile = new File(['iso'], 'ubuntu-24.iso')
}

describe('虚拟机页 · 上传登记的快照与回执校验', () => {
  it('提交过程中切换主机：登记、上传、finish 仍落在开始时的那台主机', async () => {
    const created = deferred<{ code: number; data: unknown }>()
    mocks.createVmIso.mockReturnValue(created.promise)
    mocks.startUpload.mockResolvedValue({ path: '/var/lib/libvirt/images/vm-iso/ubuntu-24.iso' })
    mocks.finishVmIso.mockResolvedValue({
      code: 0,
      data: iso({ status: 'ready', probeStatus: 'EXISTS' }),
    })

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()
    fillUploadForm(wrapper)
    await flushPromises()

    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    // 登记请求还没回来，用户切到另一台主机
    const vm = wrapper.vm as unknown as { hostId: number | null }
    vm.hostId = 6
    created.resolve({ code: 0, data: iso({ id: 11 }) })
    await flushPromises()

    expect(mocks.createVmIso).toHaveBeenCalledWith(5, expect.objectContaining({ name: 'ubuntu-24' }))
    expect(mocks.startUpload).toHaveBeenCalledWith(
      expect.any(File),
      { targetHostId: 5, remotePath: '/var/lib/libvirt/images/vm-iso/ubuntu-24.iso' },
    )
    expect(mocks.finishVmIso).toHaveBeenCalledWith(5, 11)
    wrapper.unmount()
  })

  it('finish 返回 code=0 但探测未确认（UNKNOWN）：不提示成功，保留后端待确认状态', async () => {
    mocks.createVmIso.mockResolvedValue({ code: 0, data: iso({ id: 11 }) })
    mocks.startUpload.mockResolvedValue({ path: '/var/lib/libvirt/images/vm-iso/ubuntu-24.iso' })
    mocks.finishVmIso.mockResolvedValue({
      code: 0,
      data: iso({ status: 'transferring', probeStatus: 'UNKNOWN' }),
    })
    mocks.failVmIso.mockResolvedValue({ code: 0, data: 'ok' })

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()
    fillUploadForm(wrapper)
    await flushPromises()
    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.success).not.toHaveBeenCalledWith(expect.stringContaining('上传'))
    expect(mocks.error).toHaveBeenCalled()
    // UNKNOWN 是「还没确认」，不是失败：不能把后端记录改写成 failed。
    expect(mocks.failVmIso).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('finish 返回非 0：按后端原因报错，不提示成功', async () => {
    mocks.createVmIso.mockResolvedValue({ code: 0, data: iso({ id: 11 }) })
    mocks.startUpload.mockResolvedValue({ path: '/var/lib/libvirt/images/vm-iso/ubuntu-24.iso' })
    mocks.finishVmIso.mockResolvedValue({ code: 500, message: '目标机暂不可达' })
    mocks.failVmIso.mockResolvedValue({ code: 0, data: 'ok' })

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()
    fillUploadForm(wrapper)
    await flushPromises()
    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.success).not.toHaveBeenCalledWith(expect.stringContaining('上传'))
    expect(mocks.error).toHaveBeenCalledWith('目标机暂不可达')
    expect(mocks.failVmIso).toHaveBeenCalledWith(5, 11, '目标机暂不可达')
    wrapper.unmount()
  })

  it('创建返回没有有效 id：上传开始前就拒绝，不发上传', async () => {
    mocks.createVmIso.mockResolvedValue({ code: 0, data: iso({ id: 0 }) })

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()
    fillUploadForm(wrapper)
    await flushPromises()
    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.startUpload).not.toHaveBeenCalled()
    expect(mocks.finishVmIso).not.toHaveBeenCalled()
    expect(mocks.success).not.toHaveBeenCalled()
    expect(mocks.error).toHaveBeenCalled()
    wrapper.unmount()
  })

  it('远程下载创建后即为 failed：不提示成功，用后端原因回填并以错误展示', async () => {
    mocks.createVmIso.mockResolvedValue({
      code: 0,
      data: iso({ id: 12, source: 'download', status: 'failed', error: '远端地址返回 404' }),
    })
    mocks.failVmIso.mockResolvedValue({ code: 0, data: 'ok' })

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()

    const vm = wrapper.vm as unknown as { isoForm: Record<string, unknown> }
    vm.isoForm.source = 'download'
    vm.isoForm.name = 'ubuntu-24'
    vm.isoForm.url = 'https://example.com/ubuntu-24.iso'
    vm.isoForm.path = '/var/lib/libvirt/images/vm-iso/ubuntu-24.iso'
    await flushPromises()

    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.success).not.toHaveBeenCalledWith(expect.stringContaining('下载'))
    expect(mocks.error).toHaveBeenCalledWith('远端地址返回 404')
    expect(mocks.failVmIso).toHaveBeenCalledWith(5, 12, '远端地址返回 404')
    wrapper.unmount()
  })

  it('服务器选择但探测为 MISSING：不提示登记成功，报具体原因', async () => {
    mocks.createVmIso.mockResolvedValue({
      code: 0,
      data: iso({ id: 13, status: 'ready', exists: false, probeStatus: 'MISSING' }),
    })
    mocks.failVmIso.mockResolvedValue({ code: 0, data: 'ok' })

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()

    const dialog = wrapper.find('.dialog')
    await dialog.findAll('input')[0]!.setValue('centos-9')
    await dialog.findAll('input').find((i) => i.attributes('placeholder')?.includes('.iso'))!
      .setValue('/var/lib/libvirt/images/centos-9.iso')
    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.success).not.toHaveBeenCalled()
    expect(mocks.error).toHaveBeenCalledWith('目标机镜像未确认可用')
    wrapper.unmount()
  })

  it('finish 返回 unverified/UNKNOWN：不提示成功，也不把记录改成 failed', async () => {
    mocks.createVmIso.mockResolvedValue({ code: 0, data: iso({ id: 15 }) })
    mocks.startUpload.mockResolvedValue({ path: '/var/lib/libvirt/images/vm-iso/ubuntu-24.iso' })
    mocks.finishVmIso.mockResolvedValue({
      code: 0,
      data: iso({ id: 15, status: 'unverified', probeStatus: 'UNKNOWN', error: '传输结束，等待确认' }),
    })

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()
    fillUploadForm(wrapper)
    await flushPromises()
    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.success).not.toHaveBeenCalledWith(expect.stringContaining('上传'))
    expect(mocks.error).toHaveBeenCalledWith('传输结束，等待确认')
    expect(mocks.failVmIso).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('远程下载返回 unverified/UNKNOWN：同样保留待确认，不回填失败', async () => {
    mocks.createVmIso.mockResolvedValue({
      code: 0,
      data: iso({ id: 16, source: 'download', status: 'unverified', probeStatus: 'UNKNOWN', error: '传输结束，等待确认' }),
    })

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()

    const vm = wrapper.vm as unknown as { isoForm: Record<string, unknown> }
    vm.isoForm.source = 'download'
    vm.isoForm.name = 'ubuntu-24'
    vm.isoForm.url = 'https://example.com/ubuntu-24.iso'
    vm.isoForm.path = '/var/lib/libvirt/images/vm-iso/ubuntu-24.iso'
    await flushPromises()
    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.success).not.toHaveBeenCalled()
    expect(mocks.error).toHaveBeenCalledWith('传输结束，等待确认')
    expect(mocks.failVmIso).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('下载失败已有记录时关闭创建框并刷新失败记录，避免重复提交同一路径', async () => {
    const failed = iso({ id: 19, name: 'failed-download', source: 'download', status: 'failed', error: '下载返回 HTTP 404' })
    mocks.createVmIso.mockResolvedValue({ code: 400, message: '下载返回 HTTP 404', data: null })
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    const vm = wrapper.vm as unknown as { isoForm: Record<string, unknown>; isoOpen: boolean }
    Object.assign(vm.isoForm, { source: 'download', name: 'failed-download', url: 'https://example.com/missing.iso', path: failed.path })
    mocks.listVmIsos.mockResolvedValue({ code: 0, data: [failed] })
    await flushPromises()
    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()
    expect(vm.isoOpen).toBe(false)
    expect(wrapper.find('.vm-iso-card').text()).toContain('failed-download')
    expect(wrapper.text()).toContain('下载返回 HTTP 404')
    expect(mocks.createVmIso).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('列表把 unverified 显示为待确认，回执后探测为 EXISTS 的显示可用', async () => {
    mocks.listVmIsos.mockResolvedValue({
      code: 0,
      data: [
        iso({ id: 17, name: 'wait-confirm', status: 'unverified', probeStatus: 'UNKNOWN' }),
        iso({ id: 18, name: 'confirmed', status: 'ready', probeStatus: 'EXISTS' }),
      ],
    })
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')

    const cards = wrapper.findAll('.vm-iso-card')
    expect(cards[0]!.text()).toContain('待确认')
    expect(cards[0]!.text()).not.toContain('unverified')
    expect(cards[1]!.text()).toContain('可用')
    wrapper.unmount()
  })

  it('fail 回填请求抛异常：仍保留原始错误，并补状态未保存的警告', async () => {
    mocks.createVmIso.mockResolvedValue({ code: 0, data: iso({ id: 14, status: 'failed', error: '镜像文件损坏' }) })
    mocks.failVmIso.mockRejectedValue(new Error('network down'))

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')
    await button(wrapper, '创建')!.trigger('click')
    await flushPromises()

    const dialog = wrapper.find('.dialog')
    await dialog.findAll('input')[0]!.setValue('centos-9')
    await dialog.findAll('input').find((i) => i.attributes('placeholder')?.includes('.iso'))!
      .setValue('/var/lib/libvirt/images/centos-9.iso')
    await dialogButton(wrapper, '确认')!.trigger('click')
    await flushPromises()

    expect(mocks.error).toHaveBeenCalledWith('镜像文件损坏')
    expect(mocks.warning).toHaveBeenCalledWith(expect.stringContaining('未标记为失败'))
    wrapper.unmount()
  })

  it('列表按探测结论展示：MISSING 仍是已删除，UNKNOWN 显示未确认而不是可用', async () => {
    mocks.listVmIsos.mockResolvedValue({
      code: 0,
      data: [
        iso({ id: 9, exists: false, probeStatus: 'MISSING' }),
        iso({ id: 10, name: 'probe-lost', exists: true, probeStatus: 'UNKNOWN' }),
      ],
    })
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')

    const text = wrapper.text()
    expect(text).toContain('源文件已删除')
    expect(text).toContain('未确认')
    wrapper.unmount()
  })

  it('进行中的上传/下载与已有失败不被探测 UNKNOWN 覆盖', async () => {
    mocks.listVmIsos.mockResolvedValue({
      code: 0,
      data: [
        iso({ id: 20, name: 'uploading', source: 'upload', status: 'transferring', probeStatus: 'UNKNOWN' }),
        iso({ id: 21, name: 'failed-one', status: 'failed', exists: false, probeStatus: 'UNKNOWN' }),
      ],
    })
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '镜像')

    const cards = wrapper.findAll('.vm-iso-card')
    expect(cards[0]!.text()).toContain('上传中')
    expect(cards[0]!.text()).not.toContain('已删除')
    expect(cards[1]!.text()).toContain('失败')
    expect(cards[1]!.text()).not.toContain('未确认')
    wrapper.unmount()
  })
})

describe('虚拟机页 · 既有能力不回退', () => {
  it('虚拟机卡片有开机/关机状态下拉与 VNC 控制台', async () => {
    localStorage.setItem('VM-VIEW', 'card')
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '虚拟机')

    expect(wrapper.text()).toContain('web-01')
    expect(wrapper.text()).toContain('控制台')
    expect(wrapper.text()).toContain('4 核')
    wrapper.unmount()
  })

  it('删除虚拟机走两步确认（先确认定义、再选择是否删磁盘）', async () => {
    mocks.removeVm.mockResolvedValue({ code: 0, data: '' })
    mocks.confirm.mockResolvedValue('confirm')

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '虚拟机')

    await button(wrapper, '删除')!.trigger('click')
    await flushPromises()

    expect(mocks.confirm).toHaveBeenCalledTimes(2)
    expect(mocks.removeVm).toHaveBeenCalledWith(5, 'web-01', true)
    wrapper.unmount()
  })

  // ---------- 磁盘扩容：输入的是扩容后的总容量，1~4096 之外一律拒绝 ----------

  it('扩容输入框的文案说明填的是扩容后的总容量', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await openDetailAndResize(wrapper, () => ({ value: '20' }))

    const [message] = mocks.prompt.mock.calls[0]!
    expect(String(message)).toContain('扩容后的总容量')
    expect(String(message)).toContain('不是本次增加量')
    wrapper.unmount()
  })

  it('输入 4096 可以提交，提交的正是 4096', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await openDetailAndResize(wrapper, () => ({ value: '4096' }))

    expect(mocks.resizeVmDisk).toHaveBeenCalledWith(5, 'web-01', 'vda', 4096)
    wrapper.unmount()
  })

  it('输入 4097~9999 被拦在提交前，不发请求', async () => {
    for (const value of ['4097', '9999']) {
      vi.clearAllMocks()
      const wrapper = mountPage()
      await flushPromises()
      await openDetailAndResize(wrapper, () => ({ value }))

      // 页面传下去的校验正则必须真的挡住超限值
      const options = mocks.prompt.mock.calls[0]![2] as { inputPattern: RegExp }
      expect(options.inputPattern.test(value), value + ' 不应通过校验').toBe(false)
      expect(options.inputPattern.test('4096'), '4096 必须通过').toBe(true)
      expect(options.inputPattern.test('1'), '1 必须通过').toBe(true)
      expect(options.inputPattern.test('0'), '0 不应通过').toBe(false)

      // 即使弹窗层放过了，函数入口也会再挡一次
      expect(mocks.resizeVmDisk).not.toHaveBeenCalled()
      wrapper.unmount()
    }
  })

  async function openDetailAndResize(
    wrapper: Wrapper,
    onPrompt: () => { value: string },
  ) {
    mocks.getVmDetail.mockResolvedValue({
      code: 0,
      data: {
        item: { name: 'web-01', state: 'running', vcpus: 4, memoryKb: 4194304 },
        disks: [{ target: 'vda', device: 'disk', type: 'qcow2', source: '/var/lib/libvirt/images/a.qcow2' }],
        nics: [],
      },
    })
    mocks.prompt.mockImplementation(async () => onPrompt())
    await openTab(wrapper, '虚拟机')
    await wrapper.find('.vm-card-name').trigger('click')
    await flushPromises()
    const btn = wrapper.findAll('button').find((b) => b.text().trim() === '扩容')!
    await btn.trigger('click')
    await flushPromises()
  }

  it('概览的只读草稿绑定当前宿主机，URL 不暴露主机事实', async () => {
    const wrapper = mountPage()
    await flushPromises()

    await openTab(wrapper, '概览')
    await button(wrapper, 'AI 检查宿主机')!.trigger('click')
    await flushPromises()

    expect(mocks.push).toHaveBeenCalledWith(expect.objectContaining({
      name: 'diagnose',
      query: { resource: expect.any(String) },
    }))
    const { takeResourceChat } = await import('@/utils/resourceChat')
    const draft = takeResourceChat(mocks.push.mock.calls.at(-1)![0].query.resource)
    expect(draft?.target.hostId).toBeGreaterThan(0)
    expect(draft?.prompt).toContain('KVM/libvirt')
    expect(draft?.start).toBe(false)
    wrapper.unmount()
  })

  it('确认中切换宿主机，同名虚拟机不会收到上一个目标的关机操作', async () => {
    mocks.listHosts.mockResolvedValue({code:0,data:[HOST,{id:6,name:'second'}]})
    let confirm!: () => void
    mocks.confirm.mockImplementationOnce(() => new Promise<void>(resolve => { confirm=resolve }))
    const w=mountPage(); await flushPromises()
    await button(w,'关机')!.trigger('click')
    await w.get('select[aria-label="选择目标主机"]').setValue('6'); await flushPromises()
    confirm(); await flushPromises()
    expect(mocks.operateVm).not.toHaveBeenCalled()
    w.unmount()
  })

  it('模板读取失败显示具体原因与重试，重试走模板接口', async () => {
    mocks.listVmTemplates.mockResolvedValue({ code: 500, message: '模板服务不可用' })
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '模板')

    expect(wrapper.text()).toContain('模板服务不可用')

    mocks.listVmTemplates.mockResolvedValue({
      code: 0,
      data: [{ id: 1, name: 'tpl-a', description: '', createdAt: null, createdBy: 'admin' }],
    })
    await button(wrapper, '重试')!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('tpl-a')
    wrapper.unmount()
  })

  it('快照读取失败显示原因并可重试，不当成「还没有快照」', async () => {
    mocks.getVmDetail.mockResolvedValue({
      code: 0,
      data: {
        item: { name: 'web-01', state: 'running', vcpus: 4, memoryKb: 4194304 },
        disks: [],
        nics: [],
      },
    })
    mocks.listSnapshots.mockResolvedValue({ code: 500, message: '快照服务不可用' })

    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '虚拟机')
    await wrapper.find('.vm-card-name').trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('快照服务不可用')
    expect(wrapper.text()).not.toContain('还没有快照')

    mocks.listSnapshots.mockResolvedValue({
      code: 0,
      data: [{ name: 'snap-1', created: '2026-11-01', state: 'shutoff' }],
    })
    // 详情弹窗里可能同时有别的「重试」，取快照卡片里的那个
    const snapCard = wrapper
      .findAll('.p-card')
      .find((c) => c.text().includes('快照'))!
    await snapCard.findAll('button').find((b) => b.text() === '重试')!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).not.toContain('快照服务不可用')
    expect(wrapper.text()).toContain('1 个')
    wrapper.unmount()
  })

  it('控制台组件只在打开控制台时才加载', async () => {
    localStorage.setItem('VM-VIEW', 'card')
    const wrapper = mountPage()
    await flushPromises()
    await openTab(wrapper, '虚拟机')

    // 还没点控制台：不加载 noVNC chunk，也没有加载占位
    expect(wrapper.find('.vm-console-holder').exists()).toBe(false)

    const vm = wrapper.vm as unknown as { consoleComp: unknown }
    expect(vm.consoleComp).toBeNull()

    await button(wrapper, 'VNC控制台')!.trigger('click')
    // 动态 import 需要等微任务队列之外的一拍
    await vi.waitFor(() => expect(vm.consoleComp).toBeTruthy())
    wrapper.unmount()
  })
})

describe('虚拟机页 · 团队额度与归属治理', () => {
  function teamGovOverview(over: Record<string, unknown> = {}) {
    return {
      code: 0,
      data: {
        teamId: 10,
        teamName: '平台运维组',
        myUserId: 2,
        myRole: 'OPERATOR',
        myQuota: {
          userId: 2, username: 'bob', role: 'OPERATOR', unlimited: false, quotaConfigured: true,
          maxVms: 2, maxVcpus: 4, maxMemoryMb: 4096, maxDiskGb: 80,
          usedVms: 1, usedVcpus: 2, usedMemoryMb: 2048, usedDiskGb: 40,
        },
        members: [
          {
            userId: 1, username: 'admin', role: 'ADMIN', unlimited: true, quotaConfigured: false,
            maxVms: 0, maxVcpus: 0, maxMemoryMb: 0, maxDiskGb: 0,
            usedVms: 1, usedVcpus: 4, usedMemoryMb: 4096, usedDiskGb: 40,
          },
          {
            userId: 2, username: 'bob', role: 'OPERATOR', unlimited: false, quotaConfigured: true,
            maxVms: 2, maxVcpus: 4, maxMemoryMb: 4096, maxDiskGb: 80,
            usedVms: 1, usedVcpus: 2, usedMemoryMb: 2048, usedDiskGb: 40,
          },
        ],
        allocations: [
          {
            id: 1, teamId: 10, hostId: 5, hostName: 'kvm-host', vmName: 'bob-vm',
            ownerUserId: 2, ownerUsername: 'bob', vcpus: 2, memoryMb: 2048, diskGb: 40,
            status: 'ACTIVE', assignedBy: 'admin', updatedAt: '2026-11-26T10:00:00Z',
          },
          {
            id: 2, teamId: 10, hostId: 5, hostName: 'kvm-host', vmName: 'admin-vm',
            ownerUserId: 1, ownerUsername: 'admin', vcpus: 4, memoryMb: 4096, diskGb: 40,
            status: 'ACTIVE', assignedBy: 'admin', updatedAt: '2026-11-26T10:00:00Z',
          },
        ],
        pendingRequestCount: 1,
        actionablePendingCount: 1,
        ...over,
      },
    }
  }

  it('台数额度用尽时显示申请入口，阻止创建按钮和直接提交，审批请求携带规格', async () => {
    useEdition().setEdition('enterprise')
    mocks.listHosts.mockResolvedValue({ code: 0, data: [{ ...HOST, teamId: 10 }] })
    const response = teamGovOverview()
    response.data.myQuota.usedVms = response.data.myQuota.maxVms
    response.data.members[1]!.usedVms = response.data.myQuota.maxVms
    mocks.getVmGovernanceOverview.mockResolvedValue(response)
    mocks.listVmQuotaRequests.mockResolvedValue({ code: 0, data: [] })
    mocks.submitVmQuotaRequest.mockResolvedValue({ code: 0 })
    const w = mountPage()
    try {
      await flushPromises()
      expect(w.get('.vm-create-quota-warn [role="status"]').text()).toContain('虚拟机额度已用尽（台数）')
      await button(w, '创建')!.trigger('click')
      const create = w.get('.dialog')
      expect(create.get('[role="status"]').text()).toContain('超出已分配额度（台数 3/2）')
      expect(dialogButton(w, '创建')?.attributes('disabled')).toBeDefined()
      await w.get('#vm-create-name').setValue('over-limit')
      await w.get('#vm-create-form').trigger('submit')
      expect(mocks.createVm).not.toHaveBeenCalled()
      await dialogButton(w, '申请额度')!.trigger('click')
      const quota = w.get('[role="dialog"][aria-label="申请虚拟机额度"]')
      expect(quota.text()).toContain('台数 2/2 台')
      await quota.get('#vm-quota-req-reason').setValue('  部署测试实例  ')
      await button(w, '提交审批')!.trigger('click')
      await flushPromises()
      expect(mocks.submitVmQuotaRequest).toHaveBeenCalledExactlyOnceWith(10, {
        requestedVms: 3, requestedVcpus: 6, requestedMemoryMb: 6144, requestedDiskGb: 120, reason: '部署测试实例',
      })
      expect(w.find('[role="dialog"][aria-label="申请虚拟机额度"]').exists()).toBe(false)
      expect(w.get('#vm-create-name').element).toHaveProperty('value', 'over-limit')
    } finally {
      w.unmount()
      useEdition().setEdition('')
    }
  })

  it('额度弹窗的四个数字字段含单位，Esc 和取消返回申请入口', async () => {
    useEdition().setEdition('enterprise')
    mocks.listHosts.mockResolvedValue({ code: 0, data: [{ ...HOST, teamId: 10 }] })
    mocks.getVmGovernanceOverview.mockResolvedValue(teamGovOverview())
    mocks.listVmQuotaRequests.mockResolvedValue({ code: 0, data: [] })
    const w = mountPage(true)
    try {
      await flushPromises()
      const launch = button(w, '申请额度')!
      launch.element.focus()
      await launch.trigger('click')
      await focusInDialog('申请虚拟机额度')
      expect(inputLabel('vm-quota-req-vms')).toBe('目标最大台数（台）')
      expect(inputLabel('vm-quota-req-cpu')).toBe('目标总 vCPU（核）')
      expect(inputLabel('vm-quota-req-memory')).toBe('目标总内存（GiB）')
      expect(inputLabel('vm-quota-req-disk')).toBe('目标总磁盘（GiB）')
      pressEscape()
      await expectDialogClosed('申请虚拟机额度', launch.element)

      await launch.trigger('click')
      await focusInDialog('申请虚拟机额度')
      const dialog = document.activeElement!.closest('[role="dialog"]')!
      Array.from(dialog.querySelectorAll('button')).find(b => b.textContent?.trim() === '取消')!.click()
      await expectDialogClosed('申请虚拟机额度', launch.element)
    } finally {
      w.unmount()
      useEdition().setEdition('')
    }
  })

  it.each(['成功', '失败'])('调整规格回到团队额度内后可正常创建，列表刷新%s时均只更新一次额度', async (result) => {
    useEdition().setEdition('enterprise')
    mocks.listHosts.mockResolvedValue({ code: 0, data: [{ ...HOST, teamId: 10 }] })
    const response = teamGovOverview()
    response.data.myQuota.usedVcpus = 3
    response.data.members[1]!.usedVcpus = 3
    mocks.getVmGovernanceOverview.mockResolvedValue(response)
    mocks.listVmQuotaRequests.mockResolvedValue({ code: 0, data: [] })
    mocks.createVm.mockResolvedValue({ code: 0 })
    const w = mountPage()
    try {
      await flushPromises()
      await button(w, '创建')!.trigger('click')
      expect(w.get('.dialog [role="status"]').text()).toContain('vCPU 5/4 核')
      expect(dialogButton(w, '创建')?.attributes('disabled')).toBeDefined()
      await w.get('#vm-create-name').setValue('small-vm')
      await w.get('#vm-create-cpu').setValue('1')
      expect(w.find('.dialog [role="status"]').exists()).toBe(false)
      expect(dialogButton(w, '创建')?.attributes('disabled')).toBeUndefined()
      mocks.getVmGovernanceOverview.mockClear()
      mocks.listVmQuotaRequests.mockClear()
      if (result === '失败') mocks.getVms.mockRejectedValueOnce(new Error('列表暂不可用'))
      await w.get('#vm-create-form').trigger('submit')
      await flushPromises()
      expect(mocks.createVm).toHaveBeenCalledExactlyOnceWith(HOST.id, expect.objectContaining({ name: 'small-vm', vcpus: 1 }))
      if (result === '失败') expect(w.text()).toContain('列表暂不可用')
      expect(mocks.getVmGovernanceOverview).toHaveBeenCalledExactlyOnceWith(10)
      expect(mocks.listVmQuotaRequests).toHaveBeenCalledExactlyOnceWith(10)
    } finally {
      w.unmount()
      useEdition().setEdition('')
    }
  })

  it('团队版展示我的虚拟机额度条、归属成员与团队分配页签，普通成员不可操作他人虚拟机', async () => {
    useEdition().setEdition('enterprise')
    localStorage.setItem('VM-VIEW', 'card')
    mocks.listHosts.mockResolvedValue({ code: 0, data: [{ id: 5, name: 'kvm-host', teamId: 10 }] })
    mocks.getVms.mockResolvedValue(vmOverview({
      items: [
        { name: 'bob-vm', state: 'running', vcpus: 2, memoryKb: 2097152, autostart: true, uuid: 'u1', osType: 'hvm' },
        { name: 'admin-vm', state: 'running', vcpus: 4, memoryKb: 4194304, autostart: true, uuid: 'u2', osType: 'hvm' },
      ],
    }))
    mocks.getVmGovernanceOverview.mockResolvedValue(teamGovOverview())
    mocks.listVmQuotaRequests.mockResolvedValue({ code: 0, data: [] })

    const wrapper = mountPage()
    try {
      await flushPromises()
      expect(wrapper.text()).toContain('团队配额')
      expect(wrapper.text()).toContain('台数 1/2')
      expect(wrapper.text()).toContain('团队分配')

      const cards = wrapper.findAll('.vm-card')
      expect(cards).toHaveLength(2)
      const bobCard = cards.find((c) => c.text().includes('bob-vm'))!
      const adminCard = cards.find((c) => c.text().includes('admin-vm'))!
      expect(bobCard.text()).toContain('归属成员')
      expect(bobCard.text()).toContain('bob')
      expect(adminCard.text()).toContain('归属成员')
      expect(adminCard.text()).toContain('admin')

      const bobDelete = bobCard.findAll('button').find((b) => b.text().trim() === '删除')!
      const adminDelete = adminCard.findAll('button').find((b) => b.text().trim() === '删除')!
      expect(bobDelete.attributes('disabled')).toBeUndefined()
      expect(adminDelete.attributes('disabled')).toBeDefined()

      await openTab(wrapper, '团队分配')
      expect(wrapper.text()).toContain('成员虚拟机额度分配')
    } finally {
      wrapper.unmount()
      useEdition().setEdition('')
      localStorage.removeItem('VM-VIEW')
    }
  })

  it('宿主机 libvirt 不可用时仍可切到团队分配页签管理额度', async () => {
    useEdition().setEdition('enterprise')
    mocks.listHosts.mockResolvedValue({ code: 0, data: [{ id: 5, name: 'kvm-host', teamId: 10 }] })
    mocks.getVms.mockResolvedValue(vmOverview({
      env: { available: false, message: '未检测到 libvirtd', version: '', service: 'inactive' },
      items: [],
    }))
    mocks.getVmGovernanceOverview.mockResolvedValue(teamGovOverview({ myUserId: 1, myRole: 'ADMIN' }))
    mocks.listVmQuotaRequests.mockResolvedValue({ code: 0, data: [] })

    const wrapper = mountPage()
    try {
      await flushPromises()
      await openTab(wrapper, '团队分配')
      expect(wrapper.text()).toContain('成员虚拟机额度分配')
    } finally {
      wrapper.unmount()
      useEdition().setEdition('')
    }
  })

  it('个人版完全隐藏团队额度条与团队分配页签，不请求团队治理接口', async () => {
    useEdition().setEdition('personal')
    mocks.listHosts.mockResolvedValue({ code: 0, data: [{ id: 5, name: 'kvm-host', teamId: 10 }] })
    const wrapper = mountPage()
    try {
      await flushPromises()
      expect(wrapper.text()).not.toContain('我的虚拟机额度')
      expect(wrapper.text()).not.toContain('团队分配')
      expect(mocks.getVmGovernanceOverview).not.toHaveBeenCalled()
    } finally {
      wrapper.unmount()
      useEdition().setEdition('')
    }
  })
})

it('从概览点击异常只列出异常虚拟机', async () => {
  mocks.getVms.mockResolvedValue(vmOverview({items:[runningVm, {...shutOffVm, state:'crashed'}]}))
  const w = mountPage()
  await flushPromises()
  await openTab(w, '概览')
  await w.get('.vm-stat-card.is-abnormal').trigger('click')
  await flushPromises()
  expect(w.get('.vm-state-filters [aria-pressed=true]').text()).toContain('异常')
  expect(w.text()).toContain('archive-01')
  expect(w.text()).not.toContain('web-01')
  w.unmount()
})

it('虚拟机页复用工作台页头，保留主机选择、依赖查看和页签', async () => {
  const wrapper = mountPage()
  await flushPromises()
  const head = wrapper.get('.vm-body > .resource-heading.has-tabs')
  expect(head.get('.resource-version').text()).toBe('libvirt 11.3.0')
  expect(head.get('.resource-meta').text()).toContain('查看依赖')
  expect(head.get('.resource-actions select').attributes('aria-label')).toBe('选择目标主机')
  expect(head.get('.resource-tabs .p-tabs').attributes('aria-label')).toBe('虚拟机视图')
  expect(head.get('.resource-tabs .is-on').text()).toContain('虚拟机')
  wrapper.unmount()
})

it('镜像读取失败时不会把存储池中的同路径镜像当作可用', async () => {
  mocks.listVmIsos.mockResolvedValueOnce({code:503,message:'镜像目录不可用'})
  const page = mountPage()
  await flushPromises()
  const vm = page.vm as unknown as { isosError:string; createIsoOptions:unknown[] }
  expect(vm.isosError).toContain('镜像目录不可用')
  expect(vm.createIsoOptions).toHaveLength(0)
  page.unmount()
})

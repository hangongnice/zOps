import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h, inject, provide } from 'vue'

const mocks = vi.hoisted(() => ({
  setMemberVmQuota: vi.fn(),
  clearAdminVmQuota: vi.fn(),
  assignVmOwner: vi.fn(),
  approveVmQuotaRequest: vi.fn(),
  rejectVmQuotaRequest: vi.fn(),
  cancelVmQuotaRequest: vi.fn(),
  confirm: vi.fn(),
  prompt: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
}))

vi.mock('@/api/vmQuota', () => ({
  setMemberVmQuota: mocks.setMemberVmQuota,
  clearAdminVmQuota: mocks.clearAdminVmQuota,
  assignVmOwner: mocks.assignVmOwner,
  approveVmQuotaRequest: mocks.approveVmQuotaRequest,
  rejectVmQuotaRequest: mocks.rejectVmQuotaRequest,
  cancelVmQuotaRequest: mocks.cancelVmQuotaRequest,
  formatQuotaMem: (mb: number) => (mb >= 1024 ? `${(mb / 1024).toFixed(mb % 1024 === 0 ? 0 : 1)} GiB` : `${mb} MiB`),
}))

vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { success: mocks.success, error: mocks.error },
  ElMessageBox: { confirm: mocks.confirm, prompt: mocks.prompt },
}))

import VmTeamGovernancePanel from './VmTeamGovernancePanel.vue'
import type { VmGovernanceOverview, VmQuotaRequest } from '@/api/vmQuota'

const stubs = {
  ElTable: defineComponent({
    props: { data: { type: Array, default: () => [] } },
    setup(props, { slots }) {
      provide('tableRows', () => props.data as unknown[])
      return () => h('div', { class: 'stub-table' }, slots.default?.())
    },
  }),
  ElTableColumn: defineComponent({
    setup(_, { slots }) {
      const rows = inject<() => unknown[]>('tableRows', () => [])
      return () =>
        h(
          'div',
          { class: 'stub-col' },
          rows().map((row, index) => h('div', slots.default?.({ row, $index: index }))),
        )
    },
  }),
  ElDialog: {
    props: ['modelValue', 'title'],
    template: '<section v-if="modelValue" class="dialog" :aria-label="title"><slot /><slot name="footer" /></section>',
  },
  ElSelect: {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template:
      '<select :value="modelValue ?? \'\'" @change="$emit(\'update:modelValue\', $event.target.value ? Number($event.target.value) : null)"><slot /></select>',
  },
  ElOption: { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
  ElInputNumber: {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input type="number" :value="modelValue" @input="$emit(\'update:modelValue\', Number($event.target.value))" />',
  },
  ElButton: {
    props: ['disabled', 'loading'],
    emits: ['click'],
    template: '<button type="button" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>',
  },
  ElTag: { template: '<span class="tag"><slot /></span>' },
}

function sampleOverview(over: Partial<VmGovernanceOverview> = {}): VmGovernanceOverview {
  return {
    teamId: 10,
    teamName: '平台运维组',
    myUserId: 1,
    myRole: 'ADMIN',
    myQuota: {
      userId: 1, username: 'admin', role: 'ADMIN', unlimited: true, quotaConfigured: false,
      maxVms: 0, maxVcpus: 0, maxMemoryMb: 0, maxDiskGb: 0,
      usedVms: 0, usedVcpus: 0, usedMemoryMb: 0, usedDiskGb: 0,
    },
    members: [
      {
        userId: 1, username: 'admin', role: 'ADMIN', unlimited: false, quotaConfigured: true,
        maxVms: 10, maxVcpus: 32, maxMemoryMb: 32768, maxDiskGb: 500,
        usedVms: 0, usedVcpus: 0, usedMemoryMb: 0, usedDiskGb: 0,
      },
      {
        userId: 2, username: 'bob', role: 'OPERATOR', unlimited: false, quotaConfigured: true,
        maxVms: 2, maxVcpus: 4, maxMemoryMb: 4096, maxDiskGb: 80,
        usedVms: 1, usedVcpus: 2, usedMemoryMb: 2048, usedDiskGb: 40,
      },
    ],
    allocations: [
      {
        id: 101, teamId: 10, hostId: 5, hostName: 'kvm-host-1', vmName: 'app-01',
        ownerUserId: 2, ownerUsername: 'bob', vcpus: 2, memoryMb: 2048, diskGb: 40,
        assignedBy: 'admin', assignedAt: '2026-11-26T10:00:00Z', canOperate: true,
      },
    ],
    pendingRequestCount: 1,
    actionablePendingCount: 1,
    ...over,
  }
}

function sampleRequest(over: Partial<VmQuotaRequest> = {}): VmQuotaRequest {
  return {
    id: 50, teamId: 10, applicantId: 2, applicant: 'bob', applicantInitial: 'B',
    currentVms: 2, currentVcpus: 4, currentMemoryMb: 4096, currentDiskGb: 80,
    requestedVms: 4, requestedVcpus: 8, requestedMemoryMb: 8192, requestedDiskGb: 160,
    reason: '新增业务环境', status: 'PENDING', reviewer: null,
    reviewNote: null, createdAt: '2026-11-26T10:00:00Z', reviewedAt: null, expiresAt: '2026-11-29T10:00:00Z',
    ...over,
  }
}

beforeEach(() => {
  vi.clearAllMocks()
})

describe('VmTeamGovernancePanel', () => {
  it('管理员可配置成员额度、恢复管理员不限额、收回虚拟机归属并批准额度申请', async () => {
    mocks.setMemberVmQuota.mockResolvedValue({ code: 0, data: sampleOverview().members[1] })
    mocks.clearAdminVmQuota.mockResolvedValue({ code: 0, data: sampleOverview().members[0] })
    mocks.assignVmOwner.mockResolvedValue({ code: 0, data: sampleOverview().allocations[0] })
    mocks.approveVmQuotaRequest.mockResolvedValue({ code: 0, data: sampleRequest({ status: 'APPROVED' }) })
    mocks.confirm.mockResolvedValue('confirm')
    mocks.prompt.mockResolvedValue({ value: '审批通过' })

    const wrapper = mount(VmTeamGovernancePanel, {
      props: {
        teamId: 10,
        overview: sampleOverview(),
        requests: [sampleRequest()],
        loading: false,
        error: '',
      },
      global: { stubs },
    })

    expect(wrapper.text()).toContain('bob')
    expect(wrapper.text()).toContain('kvm-host-1')
    expect(wrapper.text()).toContain('app-01')
    expect(wrapper.text()).toContain('新增业务环境')

    // 配置成员额度
    const cfgBtns = wrapper.findAll('button').filter((b) => b.text().trim() === '配置额度')
    await cfgBtns[1]!.trigger('click')
    await flushPromises()
    const numInputs = wrapper.find('.dialog').findAll('input[type="number"]')
    await numInputs[0]!.setValue('5')
    await wrapper.find('.dialog').findAll('button').find((b) => b.text().trim() === '保存额度')!.trigger('click')
    await flushPromises()
    expect(mocks.setMemberVmQuota).toHaveBeenCalledWith(10, 2, expect.objectContaining({ maxVms: 5 }))

    // 恢复管理员不限额
    await wrapper.findAll('button').find((b) => b.text().trim() === '恢复不限')!.trigger('click')
    await flushPromises()
    expect(mocks.clearAdminVmQuota).toHaveBeenCalledWith(10, 1)

    // 收回虚拟机归属
    await wrapper.findAll('button').find((b) => b.text().trim() === '收回')!.trigger('click')
    await flushPromises()
    expect(mocks.assignVmOwner).toHaveBeenCalledWith(10, expect.objectContaining({
      hostId: 5,
      vmName: 'app-01',
      ownerUserId: null,
    }))

    // 批准额度申请
    await wrapper.findAll('button').find((b) => b.text().trim() === '批准并生效')!.trigger('click')
    await flushPromises()
    expect(mocks.approveVmQuotaRequest).toHaveBeenCalledWith(10, 50, '审批通过')
    expect(wrapper.emitted('refresh')?.length).toBeGreaterThanOrEqual(4)
    wrapper.unmount()
  })

  it('运维成员看不到管理员配置按钮，但可触发申请额度并撤回自己的申请', async () => {
    mocks.confirm.mockResolvedValue('confirm')
    mocks.cancelVmQuotaRequest.mockResolvedValue({ code: 0, data: sampleRequest({ status: 'CANCELED' }) })

    const wrapper = mount(VmTeamGovernancePanel, {
      props: {
        teamId: 10,
        overview: sampleOverview({ myUserId: 2, myRole: 'OPERATOR' }),
        requests: [sampleRequest()],
        loading: false,
        error: '',
      },
      global: { stubs },
    })

    expect(wrapper.text()).not.toContain('配置额度')
    expect(wrapper.text()).not.toContain('批准并生效')

    await wrapper.findAll('button').find((b) => b.text().trim() === '申请虚拟机额度')!.trigger('click')
    expect(wrapper.emitted('requestQuota')).toHaveLength(1)

    await wrapper.findAll('button').find((b) => b.text().trim() === '撤回')!.trigger('click')
    await flushPromises()
    expect(mocks.cancelVmQuotaRequest).toHaveBeenCalledWith(10, 50)
    wrapper.unmount()
  })
})

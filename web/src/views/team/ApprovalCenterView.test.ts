import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { ref } from 'vue'

const api = vi.hoisted(() => ({
  getMyTeams: vi.fn(), getMe: vi.fn(), listApprovals: vi.fn(), listHosts: vi.fn(),
  approve: vi.fn(), reject: vi.fn(), cancel: vi.fn(), confirm: vi.fn(), prompt: vi.fn(), close: vi.fn(),
  getApprovalAiPolicy: vi.fn(), saveApprovalAiPolicy: vi.fn(), listApprovalAiReviews: vi.fn(),
  runApprovalAiBatch: vi.fn(), aiReviewCommandApproval: vi.fn(), aiReviewVmQuotaRequest: vi.fn(),
  listVmQuotaRequests: vi.fn(), getVmGovernanceOverview: vi.fn(),
  submitVmQuotaRequest: vi.fn(), approveVmQuotaRequest: vi.fn(),
  rejectVmQuotaRequest: vi.fn(), cancelVmQuotaRequest: vi.fn(),
  success: vi.fn(), warning: vi.fn(), error: vi.fn(),
}))
const activeTeamId = ref<number | null>(1)
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))
vi.mock('@/composables/useActiveTeam', () => ({
  useActiveTeam: () => ({ activeTeamId, setActiveTeam: (id: number | null) => { activeTeamId.value = id } }),
}))
vi.mock('@/api/user', () => ({ getMe: api.getMe }))
vi.mock('@/api/team', () => ({ getMyTeams: api.getMyTeams }))
vi.mock('@/api/host', () => ({ listHosts: api.listHosts }))
vi.mock('@/api/approval', () => ({
  listApprovals: api.listApprovals, approveApproval: api.approve, rejectApproval: api.reject,
  cancelApproval: api.cancel, submitApproval: vi.fn(),
  getApprovalAiPolicy: api.getApprovalAiPolicy,
  saveApprovalAiPolicy: api.saveApprovalAiPolicy,
  listApprovalAiReviews: api.listApprovalAiReviews,
  runApprovalAiBatch: api.runApprovalAiBatch,
  aiReviewCommandApproval: api.aiReviewCommandApproval,
  aiReviewVmQuotaRequest: api.aiReviewVmQuotaRequest,
}))
vi.mock('@/api/vmQuota', () => ({
  listVmQuotaRequests: api.listVmQuotaRequests,
  getVmGovernanceOverview: api.getVmGovernanceOverview,
  submitVmQuotaRequest: api.submitVmQuotaRequest,
  approveVmQuotaRequest: api.approveVmQuotaRequest,
  rejectVmQuotaRequest: api.rejectVmQuotaRequest,
  cancelVmQuotaRequest: api.cancelVmQuotaRequest,
  formatQuotaMem: (mb: number) => (mb >= 1024 ? `${(mb / 1024).toFixed(mb % 1024 === 0 ? 0 : 1)} GiB` : `${mb} MiB`),
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage: { success: api.success, warning: api.warning, error: api.error },
  ElMessageBox: { confirm: api.confirm, prompt: api.prompt, close: api.close },
}))

import ApprovalCenterView from '@/views/team/ApprovalCenterView.vue'

const item = (overrides: Record<string, unknown> = {}) => ({
  id: 10, teamId: 1, applicantId: 2, applicant: '同事', applicantInitial: '同',
  hostId: 1, hostName: '主机甲', command: 'systemctl restart nginx', reason: '恢复服务',
  risk: 'HIGH', status: 'PENDING', createdAt: '2026-11-16T00:00:00Z', ...overrides,
})
const vmReq = (overrides: Record<string, unknown> = {}) => ({
  id: 30, teamId: 1, applicantId: 2, applicant: '运维同学', applicantInitial: '运',
  currentVms: 1, currentVcpus: 2, currentMemoryMb: 2048, currentDiskGb: 40,
  requestedVms: 4, requestedVcpus: 8, requestedMemoryMb: 8192, requestedDiskGb: 160,
  reason: '部署压测环境', status: 'PENDING', reviewerId: null, reviewer: null,
  reviewNote: null, createdAt: '2026-11-26T10:00:00Z', reviewedAt: null, expiresAt: '2026-11-29T10:00:00Z',
  ...overrides,
})
const stubs = {
  ElButton: { props: ['loading'], emits: ['click'], template: '<button @click="$emit(\'click\')"><slot /></button>' },
  ElTag: { template: '<span><slot /></span>' },
  ElDialog: { props: ['modelValue'], template: '<section v-if="modelValue" class="dialog"><slot /><slot name="footer" /></section>' },
  ElSelect: true, ElOption: true,
  ElInput: {
    props: ['modelValue', 'type'],
    emits: ['update:modelValue'],
    template: '<textarea v-if="type === \'textarea\'" :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" /><input v-else :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />',
  },
  ElInputNumber: {
    props: ['modelValue'],
    emits: ['update:modelValue'],
    template: '<input type="number" :value="modelValue" @input="$emit(\'update:modelValue\', Number($event.target.value))" />',
  },
}
function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((r) => { resolve = r })
  return { promise, resolve }
}
function page() { return mount(ApprovalCenterView, { global: { stubs } }) }

beforeEach(() => {
  vi.clearAllMocks()
  activeTeamId.value = 1
  api.getMe.mockResolvedValue({ code: 0, data: { id: 1 } })
  api.getMyTeams.mockResolvedValue({ code: 0, data: [{ id: 1, myRole: 'ADMIN' }, { id: 2, myRole: 'ADMIN' }] })
  api.listApprovals.mockResolvedValue({ code: 0, data: [item()] })
  api.listHosts.mockResolvedValue({ code: 0, data: [] })
  api.listVmQuotaRequests.mockResolvedValue({ code: 0, data: [] })
  api.getApprovalAiPolicy.mockResolvedValue({
    code: 0,
    data: {
      teamId: 1,
      enabled: false,
      evaluationMode: 'AI_WITH_POLICY',
      actionMode: 'AUTO_APPROVE_AND_ESCALATE',
      scheduleCron: '0 */5 * * * *',
      activeHours: '0-24',
      maxAutoRisk: 'MEDIUM',
      policyPrompt: '',
      allowPatterns: '',
      blockPatterns: '',
      allowedHostIds: [],
      autoApproveVmQuota: false,
      vmQuotaRules: '',
      notifyOnAutoApprove: true,
      notifyOnEscalate: true,
      totalAutoApproved: 0,
      totalEscalated: 0,
    },
  })
  api.saveApprovalAiPolicy.mockImplementation(async (_teamId: number, body: Record<string, unknown>) => ({
    code: 0,
    data: { teamId: 1, totalAutoApproved: 0, totalEscalated: 0, ...body },
  }))
  api.listApprovalAiReviews.mockResolvedValue({ code: 0, data: [] })
  api.runApprovalAiBatch.mockResolvedValue({
    code: 0,
    data: { scanned: 1, autoApproved: 1, escalated: 0, advisory: 0, skipped: 0, summary: '扫描 1 条 · 自动放行 1 条', ranAt: '2026-12-01T08:00:00Z', reviews: [] },
  })
  api.aiReviewCommandApproval.mockResolvedValue({
    code: 0,
    data: {
      approval: item(),
      review: {
        id: 101, teamId: 1, targetType: 'COMMAND', targetId: 10, triggerMode: 'MANUAL_AUTO_APPROVE',
        decision: 'ESCALATE', actionTaken: 'ESCALATED_TO_LEADER', aiRisk: 'HIGH',
        matchedRule: '强制暂停规则：rm -rf', reason: '命中高危暂停规则，已反馈组长', suggestion: '人工复核',
        createdAt: '2026-12-01T08:00:00Z',
      },
    },
  })
  api.aiReviewVmQuotaRequest.mockResolvedValue({
    code: 0,
    data: {
      requestId: 30,
      status: 'APPROVED',
      review: {
        id: 102, teamId: 1, targetType: 'VM_QUOTA', targetId: 30, triggerMode: 'MANUAL_AUTO_APPROVE',
        decision: 'APPROVE', actionTaken: 'AUTO_APPROVED', aiRisk: 'LOW',
        matchedRule: '测试环境配额放行', reason: '符合组长放行规定', suggestion: '',
        createdAt: '2026-12-01T08:00:00Z',
      },
    },
  })
  api.getVmGovernanceOverview.mockResolvedValue({
    code: 0,
    data: {
      teamId: 1,
      myUserId: 1,
      myRole: 'ADMIN',
      myQuota: {
        userId: 1, username: 'admin', role: 'ADMIN', unlimited: true, quotaConfigured: false,
        maxVms: 0, maxVcpus: 0, maxMemoryMb: 0, maxDiskGb: 0,
        usedVms: 0, usedVcpus: 0, usedMemoryMb: 0, usedDiskGb: 0,
      },
      members: [],
      allocations: [],
      pendingRequestCount: 0,
      actionablePendingCount: 0,
    },
  })
})

describe('团队审批权限与结果', () => {
  it('只读成员不能撤回别人的申请', async () => {
    api.getMyTeams.mockResolvedValue({ code: 0, data: [{ id: 1, myRole: 'READONLY' }] })
    const wrapper = page()
    await flushPromises()
    expect(wrapper.text()).toContain('同事')
    expect(wrapper.text()).not.toContain('撤回')
    wrapper.unmount()
  })

  it('管理员只能撤回自己的待审申请，不能批准自己的申请', async () => {
    api.listApprovals.mockResolvedValue({ code: 0, data: [item({ applicantId: 1, applicant: '本人' })] })
    const wrapper = page()
    await flushPromises()
    expect(wrapper.text()).toContain('撤回')
    expect(wrapper.text()).not.toContain('批准并执行')
    wrapper.unmount()
  })

  it('成员降为只读后仍可撤回自己尚未处理的申请', async () => {
    api.getMyTeams.mockResolvedValue({ code: 0, data: [{ id: 1, myRole: 'READONLY' }] })
    api.listApprovals.mockResolvedValue({ code: 0, data: [item({ applicantId: 1, applicant: '本人' })] })
    const wrapper = page()
    await flushPromises()
    expect(wrapper.text()).toContain('撤回')
    expect(wrapper.text()).not.toContain('批准并执行')
    wrapper.unmount()
  })

  it('结果未知不显示执行失败', async () => {
    api.listApprovals.mockResolvedValue({ code: 0, data: [item({ status: 'UNKNOWN', executedAt: '2026-11-16T00:00:00Z', execError: '连接中断' })] })
    const wrapper = page()
    await flushPromises()
    await wrapper.findAll('button').find((button) => button.text() === '已处理')!.trigger('click')
    expect(wrapper.text()).toContain('结果待核实')
    expect(wrapper.text()).not.toContain('执行失败')
    wrapper.unmount()
  })

  it('批准返回未知结果时即时提示也要求核实', async () => {
    api.confirm.mockResolvedValue(undefined)
    api.approve.mockResolvedValue({ code: 0, data: item({ status: 'UNKNOWN', execError: '连接中断' }) })
    const wrapper = page()
    await flushPromises()
    await wrapper.findAll('button').find((button) => button.text() === '批准并执行')!.trigger('click')
    await flushPromises()
    expect(api.warning).toHaveBeenCalledWith(expect.stringContaining('结果待核实'))
    expect(api.success).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('切组后迟到的旧列表和旧确认框不能触发旧操作', async () => {
    const oldList = deferred<unknown>()
    api.listApprovals.mockImplementation((id: number) => id === 1 ? oldList.promise : Promise.resolve({ code: 0, data: [item({ id: 20, teamId: 2, hostName: '主机乙' })] }))
    const wrapper = page()
    await flushPromises()
    activeTeamId.value = 2
    await flushPromises()
    oldList.resolve({ code: 0, data: [item({ hostName: '旧主机' })] })
    await flushPromises()
    expect(wrapper.text()).toContain('主机乙')
    expect(wrapper.text()).not.toContain('旧主机')

    const confirmation = deferred<void>()
    api.confirm.mockReturnValue(confirmation.promise)
    await wrapper.findAll('button').find((button) => button.text() === '批准并执行')!.trigger('click')
    activeTeamId.value = 1
    await flushPromises()
    expect(api.close).toHaveBeenCalled()
    confirmation.resolve()
    await flushPromises()
    expect(api.approve).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('清除当前团队时立即隐藏旧记录', async () => {
    const wrapper = page()
    await flushPromises()
    expect(wrapper.text()).toContain('主机甲')
    activeTeamId.value = null
    await flushPromises()
    expect(wrapper.text()).not.toContain('主机甲')
    expect(wrapper.text()).toContain('请选择团队')
    wrapper.unmount()
  })
})

describe('团队审批中心 · 虚拟机额度审批', () => {
  it('切换至虚拟机额度审批页签展示配额对比，管理员可批准与拒绝同事申请', async () => {
    api.listVmQuotaRequests.mockResolvedValue({ code: 0, data: [vmReq()] })
    api.prompt.mockResolvedValueOnce({ value: '同意扩容' }).mockResolvedValueOnce({ value: '暂缓扩容' })
    api.approveVmQuotaRequest.mockResolvedValue({ code: 0, data: vmReq({ status: 'APPROVED' }) })
    api.rejectVmQuotaRequest.mockResolvedValue({ code: 0, data: vmReq({ status: 'REJECTED' }) })

    const wrapper = page()
    await flushPromises()
    const vmTab = wrapper.findAll('button[role="tab"]').find((b) => b.text().includes('虚拟机额度审批'))!
    await vmTab.trigger('click')
    await flushPromises()

    expect(wrapper.text()).toContain('运维同学')
    expect(wrapper.text()).toContain('部署压测环境')
    expect(wrapper.text()).toContain('4 台')
    expect(wrapper.text()).toContain('8 核')

    await wrapper.findAll('button').find((b) => b.text().trim() === '批准并生效')!.trigger('click')
    await flushPromises()
    expect(api.approveVmQuotaRequest).toHaveBeenCalledWith(1, 30, '同意扩容')
    expect(api.success).toHaveBeenCalledWith(expect.stringContaining('已批准'))

    await wrapper.findAll('button').find((b) => b.text().trim() === '拒绝')!.trigger('click')
    await flushPromises()
    expect(api.rejectVmQuotaRequest).toHaveBeenCalledWith(1, 30, '暂缓扩容')
    wrapper.unmount()
  })

  it('运维成员可发起虚拟机额度申请并撤回自己的待审申请，管理员不能批准自己的申请', async () => {
    api.getMyTeams.mockResolvedValue({ code: 0, data: [{ id: 1, myRole: 'OPERATOR' }] })
    api.listVmQuotaRequests.mockResolvedValue({
      code: 0,
      data: [vmReq({ id: 31, applicantId: 1, applicant: '本人' })],
    })
    api.submitVmQuotaRequest.mockResolvedValue({ code: 0, data: vmReq({ id: 32, applicantId: 1 }) })
    api.confirm.mockResolvedValue('confirm')
    api.cancelVmQuotaRequest.mockResolvedValue({ code: 0, data: vmReq({ id: 31, status: 'CANCELED' }) })

    const wrapper = page()
    await flushPromises()
    await wrapper.findAll('button[role="tab"]').find((b) => b.text().includes('虚拟机额度审批'))!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).not.toContain('批准并生效')
    expect(wrapper.text()).toContain('撤回')

    // 发起新额度申请
    await wrapper.findAll('button').find((b) => b.text().trim() === '申请虚拟机额度')!.trigger('click')
    await flushPromises()
    const reasonInput = wrapper.find('#vm-quota-req-reason')
    await reasonInput.setValue('新增测试集群节点')
    await wrapper.find('.dialog').findAll('button').find((b) => b.text().trim() === '提交审批')!.trigger('click')
    await flushPromises()
    expect(api.submitVmQuotaRequest).toHaveBeenCalledWith(1, expect.objectContaining({ reason: '新增测试集群节点' }))

    // 撤回自己的申请
    await wrapper.findAll('button').find((b) => b.text().trim() === '撤回')!.trigger('click')
    await flushPromises()
    expect(api.cancelVmQuotaRequest).toHaveBeenCalledWith(1, 31)
    wrapper.unmount()
  })

  it('审批虚拟机额度弹窗打开期间切换团队，关闭确认框且不会提交旧团队审批', async () => {
    api.listVmQuotaRequests.mockResolvedValue({ code: 0, data: [vmReq()] })
    const p = deferred<{ value: string }>()
    api.prompt.mockReturnValue(p.promise)

    const wrapper = page()
    await flushPromises()
    await wrapper.findAll('button[role="tab"]').find((b) => b.text().includes('虚拟机额度审批'))!.trigger('click')
    await flushPromises()

    await wrapper.findAll('button').find((b) => b.text().trim() === '批准并生效')!.trigger('click')
    activeTeamId.value = 2
    await flushPromises()
    expect(api.close).toHaveBeenCalled()
    p.resolve({ value: '延迟通过' })
    await flushPromises()
    expect(api.approveVmQuotaRequest).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})

describe('团队审批中心 · AI 联动与自动化定时审批', () => {
  it('管理员可配置定时自动审批与放行规定，并支持一键 AI 扫描审批', async () => {
    const wrapper = page()
    await flushPromises()

    const aiTab = wrapper.findAll('button[role="tab"]').find((b) => b.text().includes('AI 自动审批'))!
    expect(aiTab).toBeTruthy()
    await aiTab.trigger('click')
    await flushPromises()

    await wrapper.get('button[aria-label="启用自动化定时审批"]').trigger('click')
    await wrapper.get('#ai-policy-prompt').setValue('允许常规 Nginx 重载，删库必须暂停反馈组长')
    await wrapper.get('#ai-allow-patterns').setValue('nginx -t && systemctl reload nginx')
    await wrapper.get('#ai-block-patterns').setValue('rm -rf')
    await wrapper.get('form[aria-label="AI 自动审批策略配置"]').trigger('submit')
    await flushPromises()

    expect(api.saveApprovalAiPolicy).toHaveBeenCalledWith(1, expect.objectContaining({
      enabled: true,
      policyPrompt: '允许常规 Nginx 重载，删库必须暂停反馈组长',
      allowPatterns: 'nginx -t && systemctl reload nginx',
      blockPatterns: 'rm -rf',
    }))

    api.confirm.mockResolvedValueOnce('confirm')
    await wrapper.findAll('button').find((b) => b.text().includes('手动扫描'))!.trigger('click')
    await flushPromises()
    expect(api.runApprovalAiBatch).toHaveBeenCalledWith(1)
    expect(api.success).toHaveBeenCalledWith(expect.stringContaining('自动放行 1 条'))
    wrapper.unmount()
  })

  it('单条申请支持 AI 审批放行，发现问题时暂停并展示组长反馈卡片', async () => {
    api.confirm.mockResolvedValue(undefined)
    api.listApprovals.mockResolvedValue({
      code: 0,
      data: [item({
        aiReview: {
          id: 99, teamId: 1, targetType: 'COMMAND', targetId: 10, triggerMode: 'SCHEDULED',
          decision: 'ESCALATE', actionTaken: 'ESCALATED_TO_LEADER', aiRisk: 'HIGH',
          matchedRule: '强制暂停规则：rm -rf', reason: '存在删除数据目录风险，已暂停并反馈组长',
          suggestion: '建议组长先核对备份', createdAt: '2026-12-01T08:00:00Z',
        },
      })],
    })
    const wrapper = page()
    await flushPromises()

    expect(wrapper.text()).toContain('AI 已暂停 · 反馈组长复核')
    expect(wrapper.text()).toContain('存在删除数据目录风险，已暂停并反馈组长')

    await wrapper.findAll('button').find((b) => b.text().trim() === 'AI 审批放行')!.trigger('click')
    await flushPromises()
    expect(api.aiReviewCommandApproval).toHaveBeenCalledWith(1, 10, true)
    expect(api.warning).toHaveBeenCalledWith(expect.stringContaining('AI 发现问题已暂停并反馈组长'))
    wrapper.unmount()
  })

  it('非管理员不显示 AI 自动审批配置页签', async () => {
    api.getMyTeams.mockResolvedValue({ code: 0, data: [{ id: 1, myRole: 'OPERATOR' }] })
    const wrapper = page()
    await flushPromises()
    expect(wrapper.findAll('button[role="tab"]').some((b) => b.text().includes('AI 自动审批'))).toBe(false)
    wrapper.unmount()
  })
})

describe('自动审批策略编辑和运行状态', () => {
  async function openAutomation() {
    const wrapper = page()
    await flushPromises()
    await wrapper.findAll('[role="tab"]').find(b => b.text().includes('AI 自动审批'))!.trigger('click')
    await flushPromises()
    return wrapper
  }

  it('编辑不改变运行状态，撤销可恢复时段、命令和主机范围', async () => {
    api.listHosts.mockResolvedValue({ code: 0, data: [{ id: 7, name: '测试机', teamId: 1 }] })
    const w = await openAutomation()
    await w.get('button[aria-label="启用自动化定时审批"]').trigger('click')
    await w.get('#schedule-window').setValue('')
    await w.get('#ai-active-hours').setValue('8-17')
    await w.get('.hosts input').setValue(true)
    await w.get('#ai-allow-patterns').setValue('nginx -t')
    expect(w.get('.scan-status').text()).toContain('定时扫描已关闭')
    expect(w.get('.scan-overview button').attributes('disabled')).toBeDefined()
    expect(w.text()).toContain('修改未保存')
    await w.get('.save-actions button[type=button]').trigger('click')
    expect(w.get('[role=switch]').attributes('aria-checked')).toBe('false')
    expect(w.find('#ai-active-hours').exists()).toBe(false)
    expect(w.get<HTMLTextAreaElement>('#ai-allow-patterns').element.value).toBe('')
    expect(w.get<HTMLInputElement>('.hosts input').element.checked).toBe(false)
    expect(w.text()).not.toContain('修改未保存')
    expect(api.saveApprovalAiPolicy).not.toHaveBeenCalled()
    w.unmount()
  })

  it('保留自定义频率、主机和额度设置，并根据已保存的预审模式确认扫描', async () => {
    api.listHosts.mockResolvedValue({ code: 0, data: [{ id: 7, name: '测试机', teamId: 1 }] })
    api.listVmQuotaRequests.mockResolvedValue({ code: 0, data: [vmReq()] })
    const w = await openAutomation()
    expect(w.get('.scan-overview button').text()).toContain('(1)')
    await w.get('select[name=actionMode]').setValue('ADVISORY_ONLY')
    await w.get('#schedule-frequency').setValue('')
    await w.get('#ai-schedule-cron').setValue('0 10 * * * *')
    await w.get('#schedule-window').setValue('22-6')
    await w.get('.hosts input').setValue(true)
    await w.get('.quota button').trigger('click')
    await w.get('#ai-vm-quota-rules').setValue('只评估测试资源')
    await w.get('form').trigger('submit')
    await flushPromises()
    expect(api.saveApprovalAiPolicy).toHaveBeenCalledWith(1, expect.objectContaining({
      actionMode: 'ADVISORY_ONLY', scheduleCron: '0 10 * * * *', activeHours: '22-6',
      allowedHostIds: [7], autoApproveVmQuota: true, vmQuotaRules: '只评估测试资源',
    }))
    expect(w.get('.scan-status').text()).toContain('仅预审')
    expect(w.get<HTMLInputElement>('#ai-schedule-cron').element.value).toBe('0 10 * * * *')
    expect(w.get('.scan-overview button').text()).toContain('(2)')
    api.confirm.mockRejectedValueOnce('cancel')
    await w.get('.scan-overview button').trigger('click')
    await flushPromises()
    expect(api.confirm).toHaveBeenCalledWith(expect.stringContaining('仅生成预审建议'), '手动扫描', expect.anything())
    expect(api.runApprovalAiBatch).not.toHaveBeenCalled()
    w.unmount()
  })

  it('刷新或切换页签前可以保留未保存的输入', async () => {
    const w = await openAutomation()
    await w.get('#ai-policy-prompt').setValue('临时规则')
    api.confirm.mockRejectedValueOnce('cancel').mockRejectedValueOnce('cancel')
    await w.get('.resource-actions button').trigger('click')
    await flushPromises()
    await w.get('[role=tab]').trigger('click')
    await flushPromises()
    expect(api.confirm).toHaveBeenCalledTimes(2)
    expect(w.get<HTMLTextAreaElement>('#ai-policy-prompt').element.value).toBe('临时规则')
    expect(api.getApprovalAiPolicy).toHaveBeenCalledTimes(1)
    w.unmount()
  })

  it('执行前提示直接执行的影响，确认期间切组不会扫描旧团队', async () => {
    const w = await openAutomation()
    const confirm = deferred<void>()
    api.confirm.mockReturnValueOnce(confirm.promise)
    await w.get('.scan-overview button').trigger('click')
    expect(api.confirm).toHaveBeenCalledWith(expect.stringContaining('命令将直接执行'), '手动扫描', expect.anything())
    activeTeamId.value = 2
    await flushPromises()
    confirm.resolve()
    await flushPromises()
    expect(api.runApprovalAiBatch).not.toHaveBeenCalled()
    expect(w.find('form').exists()).toBe(false)
    w.unmount()
  })

  it('策略读取失败时不展示默认策略，也不能通过扫描或保存覆盖', async () => {
    api.getApprovalAiPolicy.mockResolvedValueOnce({ code: 403, message: '无权读取规则' })
    const w = await openAutomation()
    expect(w.get('[role=alert]').text()).toContain('无权读取规则')
    expect(w.find('.scan-overview').exists()).toBe(false)
    expect(w.find('form').exists()).toBe(false)
    w.unmount()
  })

  it('记录读取失败与没有匹配结果分别显示', async () => {
    api.listApprovalAiReviews.mockRejectedValueOnce(new Error('记录服务不可用'))
    const w = await openAutomation()
    expect(w.get('.review-log [role=alert]').text()).toContain('无法读取审批记录')
    expect(w.find('form').exists()).toBe(true)
    api.listApprovalAiReviews.mockResolvedValueOnce({ code: 0, data: [
      { id: 2, teamId: 1, actionTaken: 'FAILED', reason: '需要复核', aiRisk: 'UNKNOWN', targetId: 1 },
    ] })
    await w.get('.resource-actions button').trigger('click')
    await flushPromises()
    const filters = w.findAll('.filters button')
    await filters[1]!.trigger('click')
    expect(w.text()).toContain('没有匹配结果')
    await filters[2]!.trigger('click')
    expect(w.text()).toContain('需要复核')
    w.unmount()
  })
})

it.each([true, false])('AI 和手动审批在同一申请上互斥，冲突后刷新，AI 先发起 %s', async (aiFirst) => {
  const pending = deferred<{code:number; message:string}>()
  api.confirm.mockResolvedValue(undefined)
  const request = aiFirst ? api.aiReviewCommandApproval : api.approve
  const other = aiFirst ? api.approve : api.aiReviewCommandApproval
  request.mockReturnValueOnce(pending.promise)
  const wrapper = page()
  await flushPromises()
  const action = (ai:boolean) => wrapper.findAll('button').find(b => b.text().trim() === (ai ? 'AI 审批放行' : '批准并执行'))!
  const initial = api.listApprovals.mock.calls.length
  await action(aiFirst).trigger('click')
  await flushPromises()
  expect(request).toHaveBeenCalledOnce()
  expect(action(!aiFirst).attributes('disabled')).toBeDefined()
  await action(!aiFirst).trigger('click')
  expect(other).not.toHaveBeenCalled()
  pending.resolve({code:409,message:'状态已改变'})
  await flushPromises()
  expect(api.listApprovals.mock.calls.length).toBeGreaterThan(initial)
  expect(action(!aiFirst).attributes('disabled')).toBeUndefined()
  wrapper.unmount()
})

import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import DeployGrantReviewView from '@/views/team/DeployGrantReviewView.vue'
const state = vi.hoisted(() => ({ list: vi.fn(), users: vi.fn(), approve: vi.fn(), reject: vi.fn(), revoke: vi.fn(), prompt: vi.fn(), confirm: vi.fn(), success: vi.fn(), error: vi.fn() }))
vi.mock('@/api/user', () => ({ listUsers: state.users }))
vi.mock('@/api/deploy', () => ({ listPendingGrants: state.list, approveGrant: state.approve, rejectGrant: state.reject, revokeGrant: state.revoke }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: state, ElMessageBox: state }))
let page: VueWrapper
const pending = { id: 7, userId: 2, purpose: '升级服务', planText: '备份后发布', requestedHours: 4 }
const approved = { id: 8, userId: 99, purpose: '有效授权', valid: true }
beforeEach(() => {
  vi.resetAllMocks()
  state.users.mockResolvedValue({ code: 0, data: [{ id: 2, username: 'alice', nickname: '小艾' }] })
  state.list.mockImplementation(async (status: string) => ({ code: 0, data: status === 'PENDING' ? [pending] : [approved, { ...approved, id: 9, purpose: '过期授权', valid: false }] }))
  for (const action of [state.approve, state.reject, state.revoke]) action.mockResolvedValue({ code: 0 })
  state.prompt.mockResolvedValue({ value: '8' }); state.confirm.mockResolvedValue('confirm')
})
afterEach(() => page?.unmount())
async function view() { page = mount(DeployGrantReviewView); await flushPromises() }
async function click(label: string) { await page.findAll('button').find(b => b.text() === label)!.trigger('click'); await flushPromises() }
it('分别加载待审批和有效授权，过滤失效授权并限定可用动作', async () => {
  await view()
  expect(state.list.mock.calls).toEqual([['PENDING'], ['APPROVED']])
  const tables = page.findAll('.el-table')
  expect(tables[0]!.text()).toContain('小艾'); expect(tables[0]!.text()).toContain('备份后发布')
  expect(tables[0]!.text()).toContain('尽快 · 4 小时')
  expect(tables[0]!.text()).toContain('批准'); expect(tables[0]!.text()).not.toContain('收回')
  expect(tables[1]!.text()).toContain('用户 #99'); expect(tables[1]!.text()).toContain('永久')
  expect(tables[1]!.text()).not.toContain('过期授权'); expect(tables[1]!.text()).not.toContain('批准')
})
it('空列表显示各自空状态', async () => {
  state.list.mockResolvedValue({ code: 0, data: [] }); await view()
  expect(page.text()).toContain('暂无待审批申请'); expect(page.text()).toContain('暂无有效部署授权')
})
it('请求异常显示错误而不是空状态，重试再次加载', async () => {
  state.list.mockRejectedValueOnce(new Error('offline')); await view()
  expect(page.get('[role="alert"]').text()).toContain('加载失败')
  expect(page.text()).not.toContain('暂无待审批申请')
  await click('重试'); expect(state.users).toHaveBeenCalledTimes(2)
})
it('批准时校验小时范围，按选择提交并刷新', async () => {
  await view(); await click('批准')
  const options = state.prompt.mock.calls[0]![2] as { inputValidator: (v: string) => boolean | string }
  for (const value of ['-1', '8761', 'abc']) expect(options.inputValidator(value)).toBe('请填 0–8760 之间的数字')
  for (const value of ['0', '8', '8760']) expect(options.inputValidator(value)).toBe(true)
  expect(state.approve).toHaveBeenCalledExactlyOnceWith(7, 8)
  expect(state.success).toHaveBeenCalledWith('已批准'); expect(state.users).toHaveBeenCalledTimes(2)
})
it('拒绝必须填写理由，裁剪后提交并刷新', async () => {
  state.prompt.mockResolvedValue({ value: '  缺少备份  ' }); await view(); await click('拒绝')
  const options = state.prompt.mock.calls[0]![2] as { inputValidator: (v: string) => boolean | string }
  expect(options.inputValidator('  ')).toBe('请填写理由'); expect(options.inputValidator('原因')).toBe(true)
  expect(state.reject).toHaveBeenCalledExactlyOnceWith(7, '缺少备份')
  expect(state.success).toHaveBeenCalledWith('已拒绝'); expect(state.users).toHaveBeenCalledTimes(2)
})
it.each(['批准', '拒绝', '收回'])('取消%s 不提交也不刷新', async label => {
  state.prompt.mockRejectedValue('cancel'); state.confirm.mockRejectedValue('cancel')
  await view(); await click(label)
  expect(state.approve).not.toHaveBeenCalled(); expect(state.reject).not.toHaveBeenCalled(); expect(state.revoke).not.toHaveBeenCalled()
  expect(state.users).toHaveBeenCalledOnce(); expect(state.error).not.toHaveBeenCalled()
})
it('确认收回有效授权并刷新', async () => {
  await view(); await click('收回')
  expect(state.confirm).toHaveBeenCalledWith(expect.stringContaining('用户 #99'), '收回授权', expect.objectContaining({ type: 'warning' }))
  expect(state.revoke).toHaveBeenCalledExactlyOnceWith(8); expect(state.users).toHaveBeenCalledTimes(2)
})
it.each(['批准', '拒绝', '收回'])('%s 的业务错误不会刷新或显示成功', async label => {
  for (const action of [state.approve, state.reject, state.revoke]) action.mockResolvedValue({ code: 1, message: '权限不足' })
  await view(); await click(label)
  expect(state.error).toHaveBeenCalledWith('权限不足'); expect(state.success).not.toHaveBeenCalled(); expect(state.users).toHaveBeenCalledOnce()
})
it.each(['批准', '拒绝', '收回'])('%s 请求异常有反馈', async label => {
  for (const action of [state.approve, state.reject, state.revoke]) action.mockRejectedValue(new Error('网络中断'))
  await view(); await click(label)
  expect(state.error).toHaveBeenCalledWith('网络中断'); expect(state.users).toHaveBeenCalledOnce()
})

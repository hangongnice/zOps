import { flushPromises, mount } from '@vue/test-utils'
import { expect, it, vi } from 'vitest'
import type { InspectionDraft } from '@/utils/genui'
import InspectionDraftCard from './InspectionDraftCard.vue'

const create = vi.hoisted(() => vi.fn())
vi.mock('@/api/inspection', async importOriginal => ({
  ...await importOriginal<typeof import('@/api/inspection')>(),
  createPolicy: create,
}))

it('对话里的策略只有显式保存才入库，重开后用同一个请求标识重试', async () => {
  const spec: InspectionDraft = {
    type: 'inspection', name: '每日磁盘巡检', hostIds: [7], focus: '检查根分区使用率',
    cronExpr: '0 9 * * *', scheduleText: '每天 09:00', mailNotify: false,
  }
  const props = { spec, context: { sessionId: 31, hosts: [{ id: 7, name: 'Debian 13' }] } }
  const global = { stubs: { RouterLink: { template: '<a><slot /></a>' } } }
  create.mockRejectedValueOnce(new Error('网络超时')).mockResolvedValueOnce({ code: 0 })
  const first = mount(InspectionDraftCard, { props, global })
  expect(first.text()).toContain('Debian 13')
  expect(create).not.toHaveBeenCalled()
  await first.get('button').trigger('click')
  await flushPromises()
  expect(first.get('[role="alert"]').text()).toContain('网络超时')
  first.unmount()

  const second = mount(InspectionDraftCard, { props, global })
  try {
    await second.get('button').trigger('click')
    await flushPromises()
    expect(create).toHaveBeenNthCalledWith(2, {
      name: spec.name, hostIds: '7', focus: spec.focus, cronExpr: spec.cronExpr,
      enabled: 1, mailNotify: 0,
    }, create.mock.calls[0][1])
    expect(second.text()).toContain('查看计划任务')
  } finally {
    second.unmount()
    Object.keys(sessionStorage).filter((key) => key.startsWith('aiops.inspection.chat:31:'))
      .forEach((key) => sessionStorage.removeItem(key))
  }
})

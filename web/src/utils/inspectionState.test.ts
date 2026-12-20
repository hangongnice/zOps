import { describe, expect, it } from 'vitest'
import { hostInspection, pendingInspections } from './inspectionState'
import type { InspectionRun } from '@/api/inspection'
const run = (id: number, hostId: number, policyId: number, status: string): InspectionRun =>
  ({ id, hostId, policyId, status, startedAt: new Date(id * 1000).toISOString() } as InspectionRun)
describe('各主机各策略独立计算巡检状态', () => {
  it('同主机新正常策略不能覆盖旧策略异常，运行中也不能清除异常', () => {
    const bad = run(1, 1, 1, 'ABNORMAL')
    const all = [bad, run(2, 1, 2, 'NORMAL'), run(3, 1, 1, 'RUNNING')]
    expect(pendingInspections(all)).toEqual([bad])
    expect(hostInspection(all, 1)?.status).toBe('ABNORMAL')
  })
  it('只有同主机同策略的新完成结果才能恢复，保留其他主机异常', () => {
    const all = [run(1, 1, 1, 'ABNORMAL'), run(2, 2, 1, 'ABNORMAL'), run(3, 1, 1, 'NORMAL')]
    expect(pendingInspections(all).map(r => r.hostId)).toEqual([2])
  })
  it('失败和证据不足属于待处理，历史数量不影响计算', () => {
    const all = [run(1, 1, 1, 'FAILED'), run(2, 2, 1, 'UNKNOWN'),
      ...Array.from({length: 150}, (_, i) => run(i + 10, 3, 1, 'NORMAL'))]
    expect(pendingInspections(all).map(r => r.hostId)).toEqual([1, 2])
  })
})


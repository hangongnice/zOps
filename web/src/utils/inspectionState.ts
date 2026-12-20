import type { InspectionRun } from '@/api/inspection'

// 后端按 Instant、ID 降序。Date.parse 只保留毫秒，需比较剩余的小数位。
function compareStart(a: InspectionRun, b: InspectionRun) {
  const millis = Date.parse(a.startedAt) - Date.parse(b.startedAt)
  if (millis) return millis
  const nanos = (s: string) => Number((/\.(\d+)/.exec(s)?.[1] ?? '').padEnd(9, '0').slice(3, 9))
  return nanos(a.startedAt) - nanos(b.startedAt) || a.id - b.id
}

/** 每条策略独立恢复；其他策略的正常结果不能覆盖仍存在的异常。 */
export function pendingInspections(runs: InspectionRun[]): InspectionRun[] {
  const latest = new Map<string, InspectionRun>()
  for (const run of runs) {
    const key = run.hostId + ':' + run.policyId
    const current = latest.get(key)
    if (run.status === 'RUNNING') continue
    if (!current || compareStart(run, current) > 0) latest.set(key, run)
  }
  return [...latest.values()].filter((r) => ['ABNORMAL', 'FAILED', 'UNKNOWN'].includes(r.status))
}

export function hostInspection(runs: InspectionRun[], hostId: number): InspectionRun | null {
  const candidates = runs.filter((r) => r.hostId === hostId)
  const rank: Record<string, number> = { ABNORMAL: 5, FAILED: 4, UNKNOWN: 3, RUNNING: 2, NORMAL: 1 }
  return candidates.sort((a,b) => (rank[b.status] || 0) - (rank[a.status] || 0)
    || compareStart(b, a))[0] || null
}


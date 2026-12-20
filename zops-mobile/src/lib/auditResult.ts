export function executionResult(item: {
  allowed: boolean
  exitCode?: number | null
  source?: string
}): string {
  if (!item.allowed) return '未执行'
  if (item.source === 'SYSTEM') return '不适用'
  if (!Number.isInteger(item.exitCode)) return '未记录执行结果'
  // -1 is used for failed connections, pending approvals and missing status.
  if (item.exitCode === -1) return '执行结果待核对'
  return item.exitCode === 0 ? '执行成功' : `执行失败（${item.exitCode}）`
}

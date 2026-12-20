/** 与 Array.find 相同，重复键取第一项。索引只在当前数据快照内使用。 */
export function firstBy<T, K>(rows: readonly T[], key: (row: T) => K) {
  const result = new Map<K, T>()
  for (const row of rows) {
    const id = key(row)
    if (!result.has(id)) result.set(id, row)
  }
  return result
}

export function groupBy<T, K>(rows: readonly T[], key: (row: T) => K) {
  const result = new Map<K, T[]>()
  for (const row of rows) {
    const id = key(row)
    const group = result.get(id)
    if (group) group.push(row)
    else result.set(id, [row])
  }
  return result
}

/** 校验确认时与提交时的目标集合。顺序不重要，重复项不能掩盖缺失的目标。 */
export function sameTargets<T>(expected: readonly T[], actual: readonly T[]): boolean {
  if (expected.length !== actual.length) return false
  const remaining = new Set(expected)
  return remaining.size === expected.length && actual.every(id => remaining.delete(id))
}

import { computed, type Ref } from 'vue'
import type { AdminOverviewTotals, AdminOverviewUser } from '@/api/admin'

/**
 * 平台看板的「命令结果环形图 / TOP 5 用户」几何。
 *
 * 允许、系统拦截、操作者拒绝三段合起来才是命令总数：拦截数里包含操作者拒绝，
 * 这里先把它减掉，避免同一批命令被算两遍。
 */
export function useOverviewCommandQuality(
  totals: Ref<AdminOverviewTotals>,
  users: Ref<AdminOverviewUser[]>
) {
  const DONUT_R = 78
  const DONUT_W = 26
  const DONUT_C = 2 * Math.PI * DONUT_R

  const commandParts = computed(() => {
    const allowed = totals.value.commandCount || 0
    const operator = totals.value.operatorRejectedCommandCount || 0
    const system = Math.max(0, (totals.value.deniedCommandCount || 0) - operator)
    return { allowed, operator, system, total: allowed + operator + system }
  })

  const donutSegments = computed(() => {
    const { allowed, operator, system, total } = commandParts.value
    const parts = [
      { key: 'allowed', label: '允许', value: allowed, color: 'var(--success)' },
      { key: 'system', label: '系统拦截', value: system, color: 'var(--danger)' },
      { key: 'operator', label: '操作者拒绝', value: operator, color: 'var(--warn)' },
    ]
    let offset = 0
    return parts.map((p) => {
      const len = total > 0 ? (p.value / total) * DONUT_C : 0
      const arc = Math.max(0, len - 2)
      const seg = {
        ...p,
        arc,
        offset,
        pct: total > 0 ? Math.round((p.value / total) * 100) : 0,
      }
      offset += len
      return seg
    })
  })

  function dashArray(arc: number): string {
    return `${arc} ${DONUT_C - arc}`
  }

  const topCommandUsers = computed(() =>
    users.value
      .filter((u) => u.commandCount > 0)
      .slice()
      .sort((a, b) => b.commandCount - a.commandCount)
      .slice(0, 5)
  )

  const maxCommandCount = computed(() =>
    Math.max(1, ...topCommandUsers.value.map((u) => u.commandCount))
  )

  function barWidth(count: number): string {
    return `${(count / maxCommandCount.value) * 100}%`
  }

  return {
    DONUT_R,
    DONUT_W,
    commandParts,
    donutSegments,
    dashArray,
    topCommandUsers,
    barWidth,
  }
}

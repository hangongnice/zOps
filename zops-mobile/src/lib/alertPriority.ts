export const PRIORITIES = { P0: '紧急', P1: '严重', P2: '警告', P3: '提示' } as const
export type AlertPriority = keyof typeof PRIORITIES
export function priorityOf(alert: { priority?: AlertPriority | null; level: string }): AlertPriority {
  return alert.priority ?? (alert.level === 'critical' ? 'P1' : 'P2')
}
export function priorityText(alert: { priority?: AlertPriority | null; level: string }) {
  const key = priorityOf(alert)
  return key + ' · ' + PRIORITIES[key]
}

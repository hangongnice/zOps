import { expect, it } from 'vitest'
import { quotaLevel, quotaPct, timeText } from './format'

it('配额百分比上限和告警等级保持一致', () => {
  expect(quotaPct(4, 0)).toBe(0)
  expect(quotaPct(110, 100)).toBe(100)
  expect([79, 80, 94, 95].map(used => quotaLevel(used, 100))).toEqual(['ok', 'warn', 'warn', 'danger'])
})

it('主机与告警时间均按本地时间补零，异常日期留空', () => {
  expect(timeText('2026-04-08T09:05:07')).toBe('04-08 09:05')
  expect(timeText('invalid')).toBe('—')
  expect(timeText(null)).toBe('—')
})

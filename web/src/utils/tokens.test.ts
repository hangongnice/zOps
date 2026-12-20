import { describe, it, expect } from 'vitest'
import {
  formatTokens,
  formatExactTokens,
  formatCacheHitPercent,
  contextOccupancy,
  formatDuration,
} from './tokens'

/**
 * token 显示格式测试。
 *
 * <p>覆盖以下边界：
 * 「1000K 与 1M 同屏」—— 取整后必须重新判档；
 * 「十亿被压成 1M」—— K 档之上没有更高的档位，十亿应显示为 1000M。
 */
describe('formatTokens', () => {
  it('千以下原样输出', () => {
    expect(formatTokens(0)).toBe('0')
    expect(formatTokens(517)).toBe('517')
    expect(formatTokens(999)).toBe('999')
  })

  it('千档：1000→1K，小数位只保留有信息量的一位', () => {
    expect(formatTokens(1000)).toBe('1K')
    expect(formatTokens(1001)).toBe('1K')
    expect(formatTokens(12345)).toBe('12.3K')
    expect(formatTokens(99949)).toBe('99.9K')
    // 大于 100 取整：517000 → 517K，不是 517.0K
    expect(formatTokens(517000)).toBe('517K')
  })

  it('取整进位跨档：999949 不得输出 1000K，必须跨到 1M', () => {
    expect(formatTokens(999949)).toBe('1M')
    expect(formatTokens(999999)).toBe('1M')
    expect(formatTokens(1000000)).toBe('1M')
    expect(formatTokens(1000500)).toBe('1M')
  })

  it('兆档正常', () => {
    expect(formatTokens(1234567)).toBe('1.2M')
  })

  it('K 档之上没有更高的档：十亿显示 1000M 而不是错误地压成 1M', () => {
    expect(formatTokens(999999999)).toBe('1000M')
    expect(formatTokens(1500000000)).toBe('1500M')
  })
})

describe('formatExactTokens', () => {
  it('三位一组加逗号', () => {
    expect(formatExactTokens(0)).toBe('0')
    expect(formatExactTokens(999)).toBe('999')
    expect(formatExactTokens(12345)).toBe('12,345')
    expect(formatExactTokens(1234567)).toBe('1,234,567')
  })
})

describe('formatCacheHitPercent', () => {
  it('无从计算时返回 null（界面据此整行隐藏）', () => {
    expect(formatCacheHitPercent(0, 0)).toBeNull()
    expect(formatCacheHitPercent(50, 0)).toBeNull()
  })

  it('全命中显示 100', () => {
    expect(formatCacheHitPercent(1000, 1000)).toBe('100')
  })

  it('部分命中绝不四舍五入成 100 —— 差的那 0.4% 在按全价计费', () => {
    // 996/1000 = 99.6%，四舍五入会得 100
    expect(formatCacheHitPercent(996, 1000)).toBe('99.6')
  })

  it('常规整数四舍五入', () => {
    expect(formatCacheHitPercent(500, 1000)).toBe('50')
    expect(formatCacheHitPercent(124, 1000)).toBe('12')
  })
})

describe('contextOccupancy', () => {
  it('没有输入量或窗口未知时返回 null', () => {
    expect(contextOccupancy(0, 128000)).toBeNull()
    expect(contextOccupancy(18432, 0)).toBeNull()
  })

  it('常规占用（上下文环的百分比）', () => {
    const occ = contextOccupancy(18432, 128000)
    expect(occ).not.toBeNull()
    if (occ === null) return
    expect(occ.percent).toBe(14)
    expect(occ.usedTokens).toBe(18432)
    expect(occ.contextWindow).toBe(128000)
  })

  it('超配的窗口不会显示超过 100%', () => {
    const occ = contextOccupancy(200000, 128000)
    if (occ === null) throw new Error('应当有占用数据')
    expect(occ.percent).toBe(100)
  })
})

describe('formatDuration', () => {
  it('一分钟以内带一位小数', () => {
    expect(formatDuration(45200)).toBe('45.2 秒')
    expect(formatDuration(500)).toBe('0.5 秒')
  })

  it('超过一分钟拆分秒', () => {
    expect(formatDuration(162000)).toBe('2 分 42 秒')
    expect(formatDuration(60000)).toBe('1 分 0 秒')
  })
})

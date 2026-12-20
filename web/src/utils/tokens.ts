
export function formatTokens(n: number): string {
  const render = (value: number, unit: string): string => {
    const rounded = value >= 100 ? Math.round(value) : Math.round(value * 10) / 10

  // 取整后必须再判一次档位：999949 先被舍入成 1000K，若不再判就会显示成 1000K 而不是 1M。
  // 同理十亿要显示 1000M、缓存 99.6% 不能四舍五入成 100%。这几条都有测试覆盖。
    if (rounded >= 1000 && unit === 'K') {
      return `${Math.round(rounded / 1000)}M`
    }
    return `${rounded}${unit}`
  }
  if (n < 1000) return String(n)
  if (n < 1000000) return render(n / 1000, 'K')
  return render(n / 1000000, 'M')
}

export function formatExactTokens(n: number): string {
  const digits = String(Math.trunc(n))
  const groups: string[] = []
  for (let end = digits.length; end > 0; end -= 3) {
    groups.unshift(digits.slice(Math.max(0, end - 3), end))
  }
  return groups.join(',')
}

export function formatCacheHitPercent(cacheRead: number, promptTokens: number): string | null {
  if (promptTokens <= 0) return null
  if (cacheRead >= promptTokens) return '100'

  const percent = (cacheRead / promptTokens) * 100
  const rounded = Math.round(percent)
  if (rounded >= 100) return percent.toFixed(1)
  return String(rounded)
}

export function contextOccupancy(
  usedTokens: number,
  contextWindow: number
): { percent: number; usedTokens: number; contextWindow: number } | null {
  if (usedTokens <= 0 || contextWindow <= 0) return null
  return {
    percent: Math.min(100, Math.round((usedTokens / contextWindow) * 100)),
    usedTokens,
    contextWindow,
  }
}

export function formatDuration(ms: number): string {
  const seconds = ms / 1000
  if (seconds < 60) return `${(Math.round(seconds * 10) / 10).toFixed(1)} 秒`
  const whole = Math.round(seconds)
  return `${Math.floor(whole / 60)} 分 ${whole % 60} 秒`
}

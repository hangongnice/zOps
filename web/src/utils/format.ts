/** 页面共用的时间与数字格式化：只保留一套实现，避免各页慢慢长歪。 */

/** 相对时间：刚刚 / N 分钟前 / N 小时前 / N 天前。 */
export function fmtRelative(
  s: string | null | undefined,
  opts: { nullText?: string; invalidText?: string } = {},
): string {
  if (!s) return opts.nullText ?? ''
  const t = new Date(s).getTime()
  if (Number.isNaN(t)) return opts.invalidText ?? ''
  const min = Math.floor((Date.now() - t) / 60000)
  if (min < 1) return '刚刚'
  if (min < 60) return `${min} 分钟前`
  const hr = Math.floor(min / 60)
  if (hr < 24) return `${hr} 小时前`
  return `${Math.floor(hr / 24)} 天前`
}

/** 千分位数字，空值按 0 处理。 */
export function fmtNum(n: number): string {
  return (n || 0).toLocaleString()
}

/** 顶部日期：主行「11 月 6 日」，副行「2026 · 周五」。 */
export function formatDateParts(d: Date = new Date()): { main: string; sub: string } {
  const week = ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][d.getDay()]
  return {
    main: `${d.getMonth() + 1} 月 ${d.getDate()} 日`,
    sub: `${d.getFullYear()} · ${week}`,
  }
}

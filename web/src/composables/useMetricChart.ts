import { computed, type Ref } from 'vue'
import type { MetricPoint } from '@/api/metric'

/**
 * 主机的指标折线图几何。
 *
 * <p>不引图表库：平台只需要「几条 0~100 的线 + 时间轴」，而 ECharts 的体积
 * （压缩后也有近 1MB）和它对响应式容器的要求都不划算。这里沿用总览页
 * `useOverviewTrend` 的做法——坐标换算与路径拼接放在 composable 里，视图只贴标签。
 *
 * <p>横轴按采样时间映射，而不是按数组下标等距铺开：后端抽稀、主机离线、
 * 采集任务漏跑都会让相邻两点的真实间隔不同。按序号画会把"停采一小时"
 * 压缩成正常的一格，看图和实际时间对不上。时间间隔明显大于本段采样的
 * 常见间隔时直接断线，避免把缺失区间连成一条假趋势。
 */
export type MetricKey = 'cpu' | 'mem' | 'disk' | 'load1' | 'load5' | 'load15' | 'rxRate' | 'txRate' | 'diskReadRate' | 'diskWriteRate'

export interface ChartSeries {
  key: MetricKey
  label: string
  color: string
  /** 可选的 SVG 虚线样式；颜色之外再用线型区分，照顾色觉障碍用户。 */
  dash?: string
}

// SVG 画布宽 1180、高 240。宽度是按面板内容区（约 1380px）减掉侧栏与留白后的尺寸定的：
// 原来 760 宽在 1380 的面板里被整体放大 1.8 倍，坐标文字变成 20px、图表高 430px，
// 一张图顶掉半屏。现在放大约 1.17 倍，文字与高度都回到正常比例。
const W = 1180
const H = 240
const PAD = { l: 52, r: 16, t: 14, b: 26 }
const PW = W - PAD.l - PAD.r
const PH = H - PAD.t - PAD.b

/** 把最大值抬到"好看"的刻度（1/2/5 × 10^n），避免轴顶是 87.3 这种数。 */
function niceMax(v: number): number {
  if (v <= 1) return 1
  const exp = Math.floor(Math.log10(v))
  const base = 10 ** exp
  const frac = v / base
  const nice = frac <= 1 ? 1 : frac <= 2 ? 2 : frac <= 5 ? 5 : 10
  return nice * base
}

/**
 * 相邻时间差的下中位数；样本太少或时间戳无效时返回 null。
 *
 * <p>偶数个间隔时取较小的一侧。只有两个间隔时上中位数会取到较大的那个：
 * 10:00、10:01、11:01 的间隔是 1 分钟和 60 分钟，上中位数会把基准算成
 * 60 分钟，整小时断档就被连成一段。下中位数更接近“多个正常间隔扎堆”
 * 的那一侧；抽稀后间隔一致时它仍等于正常周期，不会把正常大周期误断。
 */
function medianInterval(times: Array<number | null>): number | null {
  const diffs: number[] = []
  for (let i = 1; i < times.length; i += 1) {
    const a = times[i - 1]
    const b = times[i]
    if (a !== null && b !== null && b > a) diffs.push(b - a)
  }
  if (!diffs.length) return null
  diffs.sort((a, b) => a - b)
  return diffs[(diffs.length - 1) >> 1]!
}

export function useMetricChart(
  points: Ref<MetricPoint[]>,
  series: ChartSeries[],
  fixedMax?: number | Ref<number>,
  fixedMin?: Ref<number>,
) {
  const count = computed(() => points.value.length)

  /** 每条采样的真实毫秒时间；非法时间戳记为 null。 */
  const times = computed<Array<number | null>>(() =>
    points.value.map((p) => {
      const t = Date.parse(p.t)
      return Number.isNaN(t) ? null : t
    })
  )

  const timeReady = computed(() => times.value.length > 0 && times.value.every((t) => t !== null))

  const timeRange = computed(() => {
    if (!timeReady.value) return null
    const valid = times.value as number[]
    let min = valid[0]!
    let max = valid[0]!
    for (const t of valid) {
      if (t < min) min = t
      if (t > max) max = t
    }
    return { start: min, end: max, span: max - min }
  })

  /**
   * 断线阈值：常见采样间隔的 2.5 倍，且至少 90 秒。
   * 后端默认每分钟一采；抽稀后间隔会变大，所以用本段数据自己的中位数，
   * 而不是写死 60 秒。
   */
  const gapMs = computed(() => {
    if (!timeReady.value) return Number.POSITIVE_INFINITY
    const median = medianInterval(times.value)
    if (median === null) return Number.POSITIVE_INFINITY
    return Math.max(median * 2.5, 90_000)
  })

  function xAt(index: number): number {
    const n = count.value
    if (n <= 1) return PAD.l + PW / 2
    const range = timeRange.value
    const t = times.value[index]
    if (range && range.span > 0 && t !== null) {
      return PAD.l + ((t - range.start) / range.span) * PW
    }
    // 时间戳不可用或全部相同：退回按序号等距，至少还能看出相对顺序。
    return PAD.l + (index / (n - 1)) * PW
  }

  const maxValue = computed(() => {
    // 传进来的是 ref 时跟着数据变：用法见总览页的纵轴自适应
    const fixed = fixedMax && typeof fixedMax === 'object' ? fixedMax.value : fixedMax
    if (fixed) return fixed
    let m = 0
    for (const p of points.value) {
      for (const s of series) {
        const v = p[s.key]
        if (v !== null && v !== undefined && v > m) m = v
      }
    }
    return niceMax(m)
  })

  interface Dot {
    x: number
    y: number
  }

  /**
   * 把一条指标切成若干「连续采样段」。
   *
   * <p>null 表示那条采样缺这个指标：断线而不是拉到 0，否则会画出一根假谷底。
   * 与上一个已画点的时间差过大（停采、抽稀）时同样断开，从当前点重新起笔。
   */
  function segmentsOf(key: MetricKey): Dot[][] {
    const top = maxValue.value
    const floor = fixedMin?.value ?? 0
    const threshold = gapMs.value
    const segments: Dot[][] = []
    let segment: Dot[] = []
    let prevTime: number | null = null

    points.value.forEach((p, i) => {
      const v = p[key]
      const t = times.value[i]
      if (v === null || v === undefined) {
        if (segment.length) segments.push(segment)
        segment = []
        prevTime = null
        return
      }
      if (segment.length && prevTime !== null && t !== null && t - prevTime > threshold) {
        segments.push(segment)
        segment = []
      }
      const x = xAt(i)
      const fraction = (Math.max(floor, Math.min(v, top)) - floor) / (top - floor || 1)
      const y = PAD.t + PH * (1 - fraction)
      segment.push({ x, y })
      prevTime = t
    })
    if (segment.length) segments.push(segment)
    return segments
  }

  /** 折线路径。单点段也保留一个 M 指令，配合 {@link Dot} 单独画点。 */
  function pathOf(segments: Dot[][]): string {
    return segments
      .map((s) => 'M' + s.map((d) => `${d.x.toFixed(1)} ${d.y.toFixed(1)}`).join(' L'))
      .join(' ')
  }

  /** 面积路径：沿折线走一遍，再回到底边闭合。单点段没有面积，跳过。 */
  function areaPathOf(segments: Dot[][]): string {
    const bottom = PAD.t + PH
    return segments
      .filter((s) => s.length > 1)
      .map((s) => {
        const first = s[0]!
        const last = s[s.length - 1]!
        const line = s.map((d) => `${d.x.toFixed(1)} ${d.y.toFixed(1)}`).join(' L')
        return `M${first.x.toFixed(1)} ${bottom.toFixed(1)} L${line} L${last.x.toFixed(1)} ${bottom.toFixed(1)} Z`
      })
      .join(' ')
  }

  const lines = computed(() =>
    series.map((s) => {
      const segments = segmentsOf(s.key)
      return {
        ...s,
        d: pathOf(segments),
        area: areaPathOf(segments),
        dots: segments.filter((g) => g.length === 1).map((g) => g[0]!),
      }
    })
  )

  const gridLines = computed(() =>
    Array.from({ length: 5 }, (_, i) => ({
      value: (fixedMin?.value ?? 0) + ((maxValue.value - (fixedMin?.value ?? 0)) / 4) * i,
      y: PAD.t + PH * (1 - i / 4),
    }))
  )

  const xLabels = computed(() => {
    const rows = points.value
    const n = rows.length
    if (!n) return []
    const range = timeRange.value
    const withDate = range !== null && range.span > 24 * 3600000

    // 时间可信时按真实时间均匀挑 6 个最近的点，避免抽稀后标签挤在一侧。
    if (range && range.span > 0) {
      const wanted = Math.min(6, n)
      const picked = new Set<number>()
      for (let k = 0; k < wanted; k += 1) {
        const target = range.start + (range.span * k) / (wanted - 1)
        let best = 0
        let bestDiff = Number.POSITIVE_INFINITY
        for (let i = 0; i < n; i += 1) {
          const t = times.value[i]
          if (t === null) continue
          const diff = Math.abs(t - target)
          if (diff < bestDiff) {
            bestDiff = diff
            best = i
          }
        }
        picked.add(best)
      }
      return [...picked]
        .sort((a, b) => a - b)
        .map((i) => ({ x: xAt(i), label: labelOf(rows[i]!.t, withDate) }))
    }

    const step = Math.max(1, Math.ceil(n / 5))
    return rows
      .map((p, i) => ({ p, i }))
      .filter(({ i }) => i % step === 0 || i === n - 1)
      .map(({ p, i }) => ({
        x: xAt(i),
        label: labelOf(p.t, withDate),
      }))
  })

  const lastValues = computed(() => {
    const last = points.value[points.value.length - 1]
    if (!last) return []
    return series.map((s) => ({ ...s, value: last[s.key] }))
  })

  const isEmpty = computed(() => points.value.length === 0)

  return {
    W,
    H,
    PAD,
    PW,
    PH,
    count,
    maxValue,
    lines,
    gridLines,
    xLabels,
    lastValues,
    isEmpty,
    xAt,
  }
}

function labelOf(iso: string, withDate: boolean): string {
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return ''
  const hh = String(d.getHours()).padStart(2, '0')
  const mm = String(d.getMinutes()).padStart(2, '0')
  if (!withDate) return `${hh}:${mm}`
  const mo = String(d.getMonth() + 1).padStart(2, '0')
  const dd = String(d.getDate()).padStart(2, '0')
  return `${mo}-${dd} ${hh}:${mm}`
}

/** 字节/秒 → 人类可读。 */
export function formatRate(v: number | null | undefined): string {
  if (v === null || v === undefined) return '—'
  const abs = Math.abs(v)
  if (abs < 1024) return `${v.toFixed(0)} B/s`
  if (abs < 1024 * 1024) return `${(v / 1024).toFixed(1)} KB/s`
  return `${(v / 1024 / 1024).toFixed(2)} MB/s`
}

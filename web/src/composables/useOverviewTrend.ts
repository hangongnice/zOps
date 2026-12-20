import { computed, ref, type Ref } from 'vue'
import type { AdminOverviewDaily } from '@/api/admin'

/**
 * 平台流量趋势图的几何与交互状态。
 *
 * 数据由调用方传入，这里只负责「怎么画」：坐标换算、折线/面积路径、网格与刻度、
 * 悬停定位。视图只管把返回的绑定贴到模板上。
 */
export function useOverviewTrend(daily: Ref<AdminOverviewDaily[]>) {
  const SVG_W = ref(760)
  const SVG_H = 280
  const PAD = { l: 46, r: 18, t: 18, b: 32 }
  const PLOT_W = computed(() => SVG_W.value - PAD.l - PAD.r)
  const PLOT_H = SVG_H - PAD.t - PAD.b

  const METRIC_COLORS = {
    sessions: 'var(--accent)',
    commands: 'var(--text-muted)',
    tokens: 'var(--violet-600)',
  } as const

  const METRIC_LABELS = {
    sessions: '诊断会话',
    commands: '命令执行',
    tokens: 'Token 消耗',
  } as const

  const metric = ref<'sessions' | 'commands' | 'tokens'>('commands')
  const range = ref<7 | 30>(7)

  const metricLabel = computed(() => METRIC_LABELS[metric.value])
  const activeColor = computed(() => METRIC_COLORS[metric.value])
  const trendData = computed(() => daily.value.slice(-range.value))

  const trendMax = computed(() => {
    const max = trendData.value.reduce((m, d) => Math.max(m, d[metric.value]), 0)
    return Math.max(4, Math.ceil(max / 4) * 4)
  })

  function xAt(index: number, n: number): number {
    return n <= 1 ? PAD.l + PLOT_W.value / 2 : PAD.l + (index / (n - 1)) * PLOT_W.value
  }

  const trendPoints = computed(() => {
    const rows = trendData.value
    const n = rows.length
    return rows.map((d, i) => ({
      x: xAt(i, n),
      y: PAD.t + PLOT_H * (1 - d[metric.value] / trendMax.value),
      d,
    }))
  })

  const linePath = computed(() =>
    trendPoints.value
      .map((p, i) => `${i === 0 ? 'M' : 'L'}${p.x.toFixed(1)} ${p.y.toFixed(1)}`)
      .join(' ')
  )

  const areaPath = computed(() => {
    const pts = trendPoints.value
    if (!pts.length) return ''
    const base = PAD.t + PLOT_H
    const first = pts[0]
    const last = pts[pts.length - 1]
    return `M${first.x.toFixed(1)} ${base} ${pts
      .map((p) => `L${p.x.toFixed(1)} ${p.y.toFixed(1)}`)
      .join(' ')} L${last.x.toFixed(1)} ${base} Z`
  })

  const gridLines = computed(() =>
    Array.from({ length: 5 }, (_, i) => ({
      value: (trendMax.value / 4) * i,
      y: PAD.t + PLOT_H * (1 - i / 4),
    }))
  )

  const xLabels = computed(() => {
    const rows = trendData.value
    const n = rows.length
    if (!n) return []
    const step = Math.max(1, Math.ceil(n / 6))
    return rows
      .map((d, i) => ({ d, i }))
      .filter(({ i }) => i % step === 0 || i === n - 1)
      .map(({ d, i }) => ({ x: xAt(i, n), label: d.date.slice(5) }))
  })

  const lastPoint = computed(() => {
    const pts = trendPoints.value
    return pts.length ? pts[pts.length - 1] : null
  })

  const hoverIndex = ref<number | null>(null)

  const hoverPoint = computed(() => {
    if (hoverIndex.value === null) return null
    return trendPoints.value[hoverIndex.value] || null
  })

  function onTrendMove(e: MouseEvent) {
    const rect = (e.currentTarget as SVGRectElement).ownerSVGElement
    if (!rect) return
    const box = rect.getBoundingClientRect()
    const n = trendData.value.length
    if (!box.width || !n) return
    const x = ((e.clientX - box.left) / box.width) * SVG_W.value
    const i = n <= 1 ? 0 : Math.round((x - PAD.l) / (PLOT_W.value / (n - 1)))
    hoverIndex.value = Math.min(n - 1, Math.max(0, i))
  }

  const tipStyle = computed(() => {
    const p = hoverPoint.value
    if (!p) return {}
    return {
      left: `${Math.min(90, Math.max(10, (p.x / SVG_W.value) * 100))}%`,
      top: `${(p.y / SVG_H) * 100}%`,
    }
  })

  const tipAbove = computed(() => !hoverPoint.value || hoverPoint.value.y < 130)

  const lastLabelY = computed(() =>
    lastPoint.value ? Math.max(PAD.t + 11, lastPoint.value.y - 9) : 0
  )

  return {
    SVG_W,
    SVG_H,
    PAD,
    PLOT_W,
    PLOT_H,
    metric,
    range,
    metricLabel,
    activeColor,
    trendData,
    linePath,
    areaPath,
    gridLines,
    xLabels,
    lastPoint,
    hoverIndex,
    hoverPoint,
    onTrendMove,
    tipStyle,
    tipAbove,
    lastLabelY,
  }
}

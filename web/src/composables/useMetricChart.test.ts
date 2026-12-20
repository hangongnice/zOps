import { describe, expect, it } from 'vitest'
import { ref } from 'vue'
import type { MetricPoint } from '@/api/metric'
import { useMetricChart, type ChartSeries } from './useMetricChart'

const series: ChartSeries[] = [{ key: 'cpu', label: 'CPU', color: '#000' }]

function point(t: string, cpu: number | null): MetricPoint {
  return { t, cpu, mem: null, disk: null, load1: null, rxRate: null, txRate: null }
}

describe('useMetricChart 时间轴与断线', () => {
  it('按真实时间映射 x 轴，而不是按数组下标等距', () => {
    const points = ref([
      point('2026-11-09T10:00:00', 10),
      point('2026-11-09T11:00:00', 20),
      point('2026-11-09T13:00:00', 30),
    ])
    const chart = useMetricChart(points, series, 100)
    const x0 = chart.xAt(0)
    const x1 = chart.xAt(1)
    const x2 = chart.xAt(2)

    // 10:00 → 11:00 → 13:00：第二个点应落在 1/3 处，而不是数组下标的 1/2。
    expect((x1 - x0) / (x2 - x0)).toBeCloseTo(1 / 3, 4)
  })

  it('缺采间隔明显大于常见采样间隔时断线', () => {
    const points = ref([
      point('2026-11-09T10:00:00', 10),
      point('2026-11-09T10:01:00', 12),
      point('2026-11-09T10:02:00', 14),
      // 停采一小时
      point('2026-11-09T11:02:00', 20),
      point('2026-11-09T11:03:00', 22),
    ])
    const chart = useMetricChart(points, series, 100)
    const d = chart.lines.value[0]!.d
    expect(d.match(/M/g)?.length, '断线后应重新起笔为第二段').toBe(2)
  })

  it('仅两个间隔时用下中位数，长断档不会把三点连成一段', () => {
    const points = ref([
      point('2026-11-09T10:00:00', 10),
      point('2026-11-09T10:01:00', 12),
      // 停采一小时；只有两个间隔时上中位数会被这 60 分钟带偏
      point('2026-11-09T11:01:00', 20),
    ])
    const chart = useMetricChart(points, series, 100)
    expect(chart.lines.value[0]!.d.match(/M/g)?.length, '长断档后应重新起笔').toBe(2)
  })

  it('抽稀后一致且更大的正常周期仍保持一条连续线', () => {
    const points = ref([
      point('2026-11-09T10:00:00', 10),
      point('2026-11-09T10:10:00', 12),
      point('2026-11-09T10:20:00', 14),
      point('2026-11-09T10:30:00', 16),
    ])
    const chart = useMetricChart(points, series, 100)
    expect(chart.lines.value[0]!.d.match(/M/g)?.length, '10 分钟等间隔不应被误判为断档').toBe(1)
  })

  it('单个采样点保留为可绘制的圆点并居中', () => {
    const points = ref([point('2026-11-09T10:00:00', 42)])
    const chart = useMetricChart(points, series, 100)
    const line = chart.lines.value[0]!

    expect(line.d.startsWith('M')).toBe(true)
    expect(line.dots).toHaveLength(1)
    expect(chart.xAt(0)).toBeCloseTo(chart.PAD.l + chart.PW / 2, 4)
  })

  it('null 指标断开而不是拉到 0', () => {
    const points = ref([
      point('2026-11-09T10:00:00', 10),
      point('2026-11-09T10:01:00', null),
      point('2026-11-09T10:02:00', 30),
    ])
    const chart = useMetricChart(points, series, 100)
    expect(chart.lines.value[0]!.d.match(/M/g)?.length).toBe(2)
  })

  it('空列表不产生路径，最后值取最新采样', () => {
    const points = ref<MetricPoint[]>([])
    const chart = useMetricChart(points, series, 100)
    expect(chart.isEmpty.value).toBe(true)
    expect(chart.lines.value[0]!.d).toBe('')

    points.value = [
      point('2026-11-09T10:00:00', 10),
      point('2026-11-09T10:05:00', 55),
    ]
    expect(chart.lastValues.value[0]!.value).toBe(55)
  })
})

export type TrendSample = { at: string; cpu: number | null; mem: number | null; disk?: number | null; hosts?: number }
export type SeriesKey = 'cpu' | 'mem' | 'disk'
export type Sample = TrendSample & { hostId: number | string }
export const gapMs = 30_000

// 采样按时间升序。每个时间点只纳入过去 30 秒内各主机的最后一次采样。
export function liveTrend(samples: Sample[]): TrendSample[] {
  const result: TrendSample[] = []
  const latest = new Map<Sample['hostId'], Sample>()
  for (let i = 0; i < samples.length; i++) {
    const start = Date.parse(samples[i].at)
    while (true) {
      const sample = samples[i]
      latest.set(sample.hostId, sample)
      if (!samples[i + 1] || Date.parse(samples[i + 1].at) - start > 3500) break
      i++
    }
    const at = samples[i].at
    const cutoff = Date.parse(at) - gapMs
    const batch: Sample[] = []
    for (const [id, sample] of latest) {
      if (Date.parse(sample.at) < cutoff) latest.delete(id)
      else if (sample.cpu != null || sample.mem != null || sample.disk != null) batch.push(sample)
    }
    function mean(key: SeriesKey) {
      const values = batch.map(s => s[key]).filter((v): v is number => v != null)
      return values.length ? values.reduce((a, b) => a + b, 0) / values.length : null
    }
    result.push({ at, cpu: mean('cpu'), mem: mean('mem'), disk: mean('disk'), hosts: batch.length })
  }
  return result
}

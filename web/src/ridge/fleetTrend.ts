export type TrendSample = { at: string; cpu: number | null; mem: number | null; disk?: number | null; hosts?: number }
export type SeriesKey = 'cpu' | 'mem' | 'disk'
export type Sample = TrendSample & { hostId: number | string }
export const gapMs = 30_000

// 采样按时间升序。每个时间点只纳入过去 30 秒内各主机的最后一次采样。
export function liveTrend(samples: Sample[]): TrendSample[] {
  const result: TrendSample[] = []
  const latest = new Map<Sample['hostId'], number>()
  const times = samples.map(s => Date.parse(s.at))
  for (let i = 0; i < samples.length; i++) {
    const start = times[i]
    while (true) {
      latest.set(samples[i].hostId, i)
      if (i + 1 === samples.length || times[i + 1] - start > 3500) break
      i++
    }
    const cutoff = times[i] - gapMs
    let hosts = 0, cpu = 0, mem = 0, disk = 0
    let cpuCount = 0, memCount = 0, diskCount = 0
    for (const [id, index] of latest) {
      if (times[index] < cutoff) {
        latest.delete(id)
        continue
      }
      const s = samples[index]
      if (s.cpu == null && s.mem == null && s.disk == null) continue
      hosts++
      if (s.cpu != null) { cpu += s.cpu; cpuCount++ }
      if (s.mem != null) { mem += s.mem; memCount++ }
      if (s.disk != null) { disk += s.disk; diskCount++ }
    }
    result.push({
      at: samples[i].at,
      cpu: cpuCount ? cpu / cpuCount : null,
      mem: memCount ? mem / memCount : null,
      disk: diskCount ? disk / diskCount : null,
      hosts,
    })
  }
  return result
}

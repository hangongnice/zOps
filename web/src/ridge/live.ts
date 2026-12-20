import type { LiveSample, LiveSnapshot } from '@/api/monitor'

import { gapMs, type SeriesKey } from './fleetTrend'
export { gapMs, liveTrend, type TrendSample, type SeriesKey } from './fleetTrend'
const windowMs = 300_000

/** 服务器按时间、ID 升序返回。重叠区直接替换，丢弃离开工作区的主机。 */
export function mergeWindow(previous: LiveSample[], next: LiveSnapshot): LiveSample[] {
  const visible = new Set(next.summary.hosts.map(h => h.hostId))
  const end = Date.parse(next.end)
  const start = Date.parse(next.start)
  const keep = previous.filter(p => {
    const at = Date.parse(p.at)
    return visible.has(p.hostId) && at >= end - windowMs && at < start
  })
  return keep.concat(next.samples.filter(p => visible.has(p.hostId)))
}

export function byHost(samples: LiveSample[]) {
  const map = new Map<number, LiveSample[]>()
  for (const p of samples) {
    if (!map.has(p.hostId)) map.set(p.hostId, [])
    map.get(p.hostId)!.push(p)
  }
  return map
}

/** 同一时间轴、固定百分比刻度。采集中断时另起一段。 */
export function spark(samples: LiveSample[], k: SeriesKey) {
  if (samples.length < 2) return ''
  const last = Date.parse(samples[samples.length - 1].at)
  const first = Date.parse(samples[0].at)
  if (last <= first) return ''
  let d = '', prior = 0
  for (const p of samples) {
    if (p[k] == null) { prior = 0; continue }
    const ts = Date.parse(p.at)
    const x = 68 * (ts - first) / (last - first)
    const y = 24 - 22 * Math.min(100, Math.max(0, p[k])) / 100
    d += (prior && ts - prior <= gapMs ? 'L' : 'M') + x.toFixed(1) + ' ' + y.toFixed(1)
    prior = ts
  }
  return d.includes('L') ? d : ''
}

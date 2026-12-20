import { describe, expect, it } from 'vitest'
import { computed, reactive } from 'vue'
import type { InspectionRun } from '@/api/inspection'
import type { KubeObject } from '@/api/k8s'
import { readyCounts, sliceEndpoints } from '@/views/k8s/kubeObjects'
import { pendingInspections } from './inspectionState'
import { firstBy, groupBy } from './rowIndex'
import { parseInline, parseMarkdown, type Inline } from './markdown'

function generate(seed: number) {
  return (n: number) => {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0
    return Math.floor(seed / 2 ** 32 * n)
  }
}

describe('索引与逐项查询等价', () => {
  it('重复键保留首条、顺序和引用，修改键后重新计算', () => {
    const pick = generate(725)
    const rows = reactive<{ id: string; n: number }[]>([])
    const index = computed(() => firstBy(rows, row => row.id))
    const groups = computed(() => groupBy(rows, row => row.id))
    const keys = ['', 'a', 'b', 'c', '__proto__', '中文']
    for (let n = 0; n < 100; n++) {
      rows.push({ id: keys[pick(keys.length)], n })
      rows[pick(rows.length)].id = keys[pick(keys.length)]
      for (const id of [...keys, 'missing']) {
        expect(index.value.get(id)).toBe(rows.find(row => row.id === id))
        expect(groups.value.get(id) ?? []).toEqual(rows.filter(row => row.id === id))
      }
    }
  })

  it('同名旧服务、非控制引用、空切片和未报告就绪状态与详情一致', () => {
    const pick = generate(426)
    const item = (name: string, uid: string): KubeObject => ({ metadata: { name, uid, resourceVersion: '1' } })
    const services = ['a', 'b', 'c', 'd'].map(name => item(name, 'active-' + name))
    for (let n = 0; n < 100; n++) {
      const slices = Array.from({length: n}, (_, i) => {
        const slice = item('slice', String(i))
        const { name, uid } = services[pick(services.length)].metadata
        if (pick(4)) slice.metadata.labels = { 'kubernetes.io/service-name': name }
        if (pick(3)) slice.metadata.ownerReferences = [{
          uid: pick(2) ? uid : 'stale', kind: 'Service', name, controller: !!pick(2),
        }]
        if (pick(4)) slice.endpoints = Array.from({length: pick(6)}, () => ({
          addresses: [], conditions: { ready: [true, false, undefined][pick(3)] },
        }))
        return slice
      })
      const lookup = readyCounts(slices)
      for (const svc of services)
        expect(lookup(svc)).toBe(sliceEndpoints(svc, slices).filter(e => e.conditions?.ready !== false).length)
    }
  })
})

it('巡检按主机与策略独立选取最新完成记录，时间按纳秒和 ID 排序，输入顺序无关', () => {
  const pick = generate(619)
  const states: InspectionRun['status'][] = ['NORMAL','RUNNING','ABNORMAL','UNKNOWN','FAILED']
  const stamps = ['00Z','00.000Z','00.000000001Z','00.000020Z','00.001Z','01Z']
  const nanos = [0, 0, 1, 20000, 1000000, 1000000000]
  for (let n = 1; n <= 150; n++) {
    const rows = Array.from({length: n}, (_, id) => {
      const t = pick(stamps.length)
      return { id, hostId: pick(3), policyId: pick(3), status: states[pick(states.length)],
        startedAt: '2026-01-01T00:00:' + stamps[t], time: nanos[t],
        sessionId: null, finishedAt: null, severity: null, summary: null, notifiedAt: null }
    })
    const done = rows.filter(r => r.status !== 'RUNNING')
    const expected = done.filter(r => r.status !== 'NORMAL' && !done.some(s =>
      s.hostId === r.hostId && s.policyId === r.policyId && (s.time > r.time || (s.time === r.time && s.id > r.id))))
    for (const order of [rows, [...rows].reverse()])
      expect(pendingInspections(order).map(r => r.id).sort((a,b) => a-b)).toEqual(expected.map(r => r.id))
  }
})

it('粗体、代码、链接、斜体按出现次序识别，重新拼接无损', () => {
  const wrap = (s: Inline) => {
    if (s.t === 'a') return '[' + s.v + '](' + s.href + ')'
    const mark = { text: '', b: '**', code: '`', i: '*' }[s.t]
    return mark + s.v + mark
  }
  const pick = generate(517)
  const chunks = ['*a*', '**b**', '`**c**`', '[d](https://x)', '*', '**', '`', '[', ']', ' ', '中文', '\n']
  for (let i = 0; i < 1200; i++) {
    const text = Array.from({length: pick(25)}, () => chunks[pick(chunks.length)]).join('')
    expect(parseInline(text).map(wrap).join('')).toBe(text)
    expect(parseInline('**结论' + i + '** `' + i + '`').map(s => s.t)).toEqual(['b', 'text', 'code'])
  }
})

it('标题与列表消费整行，保留嵌入的分隔符，后续段落仍可读取', () => {
  for (const indent of ['', ' ', '   ', '\t', '\u3000'])
    for (const sep of ['\r','\u2028','\u2029',' '])
      for (const marker of ['#','##','###','####','-','+','*','1.','23)']) {
        const body = '甲' + sep + '乙'
        const blocks = parseMarkdown(indent + marker + ' ' + body + '\n\n尾')
        expect(blocks.map(b => b.type)).toEqual([marker.startsWith('#') ? 'h' : marker.length === 1 ? 'ul' : 'ol', 'p'])
        const head = blocks[0]
        const spans = 'items' in head ? head.items[0] : 'inlines' in head ? head.inlines : []
        expect(spans).toEqual([{t:'text', v:body}])
      }
})

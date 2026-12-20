import { describe, expect, it } from 'vitest'
import { containsReportChoices, currentTurnReports, normalizeReportChoices, stripDuplicateReportChoices } from './reportChoices'
import type { DiagnosisReport } from './report'
import type { MsgPayload } from './sessionHistory'

const report = (): DiagnosisReport => ({ severity: 'medium', rootCause: '内核异常', evidence: '日志',
  fixCommand: '', verify: '', options: ['观察', '核对内核', '安排停机'], recommend: '观察' })
const spec = { type: 'choice', title: '如何处理？', options: [
  { label: '观察', desc: '记录增量' }, { label: '核对内核', desc: '先检查已知问题' }, { label: '安排停机', desc: '影响服务' },
] }
const fence = (value: unknown = spec, language = 'genui') => '```' + language + '\n' + JSON.stringify(value) + '\n```'

describe('结论与交互选项归并', () => {
  it('只保留一组入口，迁移说明并保留正文、原提交值与推荐值', () => {
    const r = report(); const original = [...r.options]
    expect(stripDuplicateReportChoices('正文\n' + fence() + '\n结束说明', [r])).toBe('正文\n\n结束说明')
    expect(r.optionDescriptions).toEqual({ 观察: '记录增量', 核对内核: '先检查已知问题', 安排停机: '影响服务' })
    expect(r.options).toEqual(original); expect(r.recommend).toBe('观察')
  })
  it('顺序变化不影响同一个集合，语言标记大小写及别名一致处理', () => {
    const r = report()
    const text = fence({ ...spec, options: [...spec.options].reverse() }, 'DSH-UI')
    expect(containsReportChoices(text, r)).toBe(true)
    expect(stripDuplicateReportChoices(text, [r])).toBe('')
  })
  it('不同方案保留', () => {
    const text = fence({ ...spec, options: ['备份', '恢复'] })
    expect(stripDuplicateReportChoices(text, [report()])).toBe(text)
  })
  it('显示相同但实际提交值不同的按钮保留', () => {
    const text = fence({ ...spec, options: spec.options.map(o => ({ ...o, value: '执行-' + o.label })) })
    expect(stripDuplicateReportChoices(text, [report()])).toBe(text)
  })
  it.each([
    { ...spec, type: 'multi' }, { type: 'form', fields: ['版本'] }, { ...spec, allowCustom: true },
  ])('不吞掉多选、表单或自定义输入 %j', value => {
    const text = fence(value)
    expect(stripDuplicateReportChoices(text, [report()])).toBe(text)
  })
  it('不把命令中的不同空格语义归为同一方案', () => {
    const r = { ...report(), options: ['echo a b', '不执行'] }
    const text = fence({ type: 'choice', options: ['echo ab', '不执行'] })
    expect(stripDuplicateReportChoices(text, [r])).toBe(text)
  })
  it('不同用户轮次不会互相删除选项', () => {
    const ai: MsgPayload = { kind: 'ai', text: fence() }
    const messages: MsgPayload[] = [{ kind: 'me', text: '第一问' }, ai, { kind: 'me', text: '第二问' },
      { kind: 'report', report: report(), fixExecuted: false }]
    normalizeReportChoices(messages)
    expect(ai.text).toBe(fence())
  })
  it('已经回复的方案恢复为已选择，不要求再选', () => {
    const r = report()
    normalizeReportChoices([{ kind: 'me', text: '检查' }, { kind: 'ai', text: fence() },
      { kind: 'report', report: r, fixExecuted: false }, { kind: 'me', text: '核对内核' }])
    expect(r.selectedOption).toBe('核对内核')
  })
  it('先点击流式卡片再收到结论，也保留已回复状态', () => {
    const r = report()
    normalizeReportChoices([{ kind: 'me', text: '检查' }, { kind: 'ai', text: fence() },
      { kind: 'me', text: '核对内核', queued: true }, { kind: 'report', report: r, fixExecuted: false }])
    expect(r.selectedOption).toBe('核对内核')
  })
  it('当前轮次排除旧结论，排队中的补充消息不拆开本轮', () => {
    const old = report(), current = report()
    expect(currentTurnReports([{ kind: 'report', report: old, fixExecuted: false }, { kind: 'me', text: '新问题' },
      { kind: 'report', report: current, fixExecuted: false }, { kind: 'me', text: '补充', queued: true }])).toEqual([current])
  })
  it('无结论或尚未完成的代码围栏原样保留', () => {
    const partial = '```genui\n{"type":"choice"'
    expect(stripDuplicateReportChoices(partial, [report()])).toBe(partial)
    expect(stripDuplicateReportChoices(fence(), [])).toBe(fence())
  })
})

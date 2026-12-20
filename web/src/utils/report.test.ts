import { describe, it, expect } from 'vitest'
import { parseReport, type DiagnosisReport } from './report'

function severityOf(raw: string): DiagnosisReport['severity'] | undefined {
  const { report } = parseReport(`---REPORT---\n严重度: ${raw}\n根因: 磁盘写满\n---END---`)
  return report?.severity
}

describe('parseReport 严重度归一', () => {
  it('报告里没有严重度字段时为 unknown，不是 none', () => {
    const { report } = parseReport('---REPORT---\n根因: 尚未取得日志\n---END---')
    expect(report?.severity).toBe('unknown')
  })

  it('无法识别的枚举为 unknown', () => {
    expect(severityOf('待定')).toBe('unknown')
    expect(severityOf('unknown')).toBe('unknown')
    expect(severityOf('无法确定')).toBe('unknown')
  })

  it('空值不是 none', () => {
    expect(severityOf('')).toBe('unknown')
  })

  it('只有模型明确写了 none 才是 none', () => {
    expect(severityOf('none')).toBe('none')
    expect(severityOf('无')).toBe('none')
    expect(severityOf('无异常')).toBe('none')
  })

  it('中文别名映射到对应等级', () => {
    expect(severityOf('高危')).toBe('high')
    expect(severityOf('严重')).toBe('high')
    expect(severityOf('中危')).toBe('medium')
    expect(severityOf('低危')).toBe('low')
  })
})

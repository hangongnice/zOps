import { describe, it, expect } from 'vitest'
import { buildSummaryMarkdown, buildFullMarkdown } from './exportReport'

/**
 * 导出报告：摘要用于快速查看（结论与证据），完整记录用于存档（命令与真实输出）。
 * 两者都不能把模型内部思考过程带出去。
 */

const report = {
  severity: 'high' as const,
  rootCause: '磁盘写满导致服务无法写日志',
  evidence: 'df 显示 /dev/sda1 已用 98%',
  fixCommand: 'find /var/log -name "*.gz" -delete',
  verify: 'df -h 后再次确认使用率',
  options: [],
  recommend: '',
}

const msgs = [
  { kind: 'me', text: '磁盘好像满了' },
  { kind: 'think', text: '这是模型内部思考，不该出现' },
  {
    kind: 'tool',
    command: 'df -h',
    purpose: '查磁盘使用率',
    exitCode: 0,
    ok: true,
    execMs: 12,
    stdout: '/dev/sda1 50G 49G 1G 98% /',
    stderr: '',
    errorMessage: '',
    done: true,
  },
  { kind: 'report', report, fixExecuted: false },
]

const meta = { hostLabel: '云靶机A', model: 'test-model', exportedAt: '2026-10-17 20:30' }

describe('导出严重度', () => {
  it('未知严重度写「尚未判定」，不能写成「无异常」', () => {
    const md = buildSummaryMarkdown({
      ...meta,
      msgs: [
        { kind: 'report', report: { ...report, severity: 'unknown' as const }, fixExecuted: false },
      ],
    })

    expect(md).toContain('尚未判定')
    expect(md).not.toContain('无异常')
  })
})

describe('buildSummaryMarkdown', () => {
  it('包含结论的全部关键要素', () => {
    const md = buildSummaryMarkdown({ ...meta, msgs })

    expect(md).toContain('云靶机A')
    expect(md).toContain('高危')
    expect(md).toContain('磁盘写满导致服务无法写日志')
    expect(md).toContain('/dev/sda1 已用 98%')
    expect(md).toContain('find /var/log -name "*.gz" -delete')
    expect(md).toContain('df -h 后再次确认使用率')
  })

  it('不包含模型思考过程和工具原始输出', () => {
    const md = buildSummaryMarkdown({ ...meta, msgs })

    expect(md).not.toContain('模型内部思考')
    expect(md).not.toContain('/dev/sda1 50G 49G 1G 98% /')
  })

  it('没有结论时给出明确提示', () => {
    const md = buildSummaryMarkdown({ ...meta, msgs: [{ kind: 'me', text: '你好' }] })

    expect(md).toContain('暂无可导出的结论')
  })
})

describe('buildFullMarkdown', () => {
  it('保留用户问题、命令与真实输出', () => {
    const md = buildFullMarkdown({ ...meta, msgs })

    expect(md).toContain('磁盘好像满了')
    expect(md).toContain('df -h')
    expect(md).toContain('/dev/sda1 50G 49G 1G 98% /')
    expect(md).toContain('磁盘写满导致服务无法写日志')
    expect(md).toContain('会话最后记录的模型：test-model')
    expect(md).toContain('并非完整原始记录')
  })

  it('没有会话模型时明确未记录', () => {
    const md = buildFullMarkdown({ ...meta, model: '', msgs })
    expect(md).toContain('会话最后记录的模型：未记录')
  })

  it('不包含模型思考过程', () => {
    const md = buildFullMarkdown({ ...meta, msgs })

    expect(md).not.toContain('模型内部思考')
  })

  it('空会话给出明确提示', () => {
    expect(buildFullMarkdown({ ...meta, msgs: [] })).toContain('暂无可导出的内容')
  })

  it('超长工具输出被截断并标注', () => {
    const long = 'x'.repeat(3000)
    const md = buildFullMarkdown({
      ...meta,
      msgs: [
        {
          kind: 'tool',
          command: 'cat big.log',
          purpose: '看日志',
          exitCode: 0,
          ok: true,
          execMs: 5,
          stdout: long,
          stderr: '',
          errorMessage: '',
          done: true,
        },
      ],
    })

    expect(md).toContain('已截断')
    expect(md.length).toBeLessThan(long.length + 1000)
  })

  it('诊断进行中会在文件头标注', () => {
    const md = buildFullMarkdown({ ...meta, running: true, msgs })

    expect(md).toContain('进行中')
  })
})

describe('修复任务导出', () => {
  it('包含验收标准、执行阶段、修复与复查的原始输出', () => {
    const result = buildFullMarkdown({...meta, msgs: [{
      kind: 'report', report: {...report, verifyExpected: '返回 healthy'}, fixExecuted: true,
      remediation: {message: '复查命令成功，业务恢复待核对',
        fix: {exitCode: 0, stdout: 'restarted', stderr: 'warning'},
        verify: {exitCode: 0, stdout: 'healthy'}}
    }]})
    expect(result).toContain('返回 healthy')
    expect(result).toContain('业务恢复待核对')
    expect(result).toContain('restarted')
    expect(result).toContain('warning')
    expect(result).toContain('healthy')
  })
})

import type { DiagnosisReport } from './report'

/**
 * 把一次诊断会话导出成 Markdown。
 *
 * <p>两种粒度：摘要用于快速查看（结论与证据），记录预览包含命令与已保存的输出片段。
 * 模型思考过程（think）、内部提示（sys）、自审（review）一律不导出。
 */

export interface ExportMessage {
  kind: string
  text?: string
  report?: DiagnosisReport
  fixExecuted?: boolean
  remediation?: {
    message: string
    fix?: { exitCode?: number; stdout?: string; stderr?: string; errorMessage?: string }
    verify?: { exitCode?: number; stdout?: string; stderr?: string; errorMessage?: string }
  }
  command?: string
  purpose?: string
  exitCode?: number | null
  ok?: boolean
  execMs?: number
  stdout?: string
  stderr?: string
  errorMessage?: string
  done?: boolean
  rounds?: number
  totalMs?: number
}

export interface ExportInput {
  hostLabel: string
  model: string
  msgs: ExportMessage[]
  /** 固定导出时间，便于测试；不传则用当前时间 */
  exportedAt?: string
  running?: boolean
}

const MAX_OUTPUT = 2000

const SEVERITY_LABEL: Record<string, string> = {
  high: '高危',
  medium: '中危',
  low: '低危',
  none: '无异常',
  unknown: '尚未判定'
}

function truncate(text: string): string {
  if (!text) {
    return ''
  }
  if (text.length <= MAX_OUTPUT) {
    return text
  }
  return text.slice(0, MAX_OUTPUT) + `\n\n（已截断，原长 ${text.length} 字）`
}

function nowString(): string {
  const d = new Date()
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

function header(input: ExportInput, title: string): string {
  const lines = [
    `# ${title}`,
    '',
    `- 目标主机：${input.hostLabel || '未选择'}`,
    `- 会话最后记录的模型：${input.model || '未记录'}`,
    `- 导出时间：${input.exportedAt || nowString()}`
  ]
  if (input.running) {
    lines.push('- 状态：诊断进行中（记录可能不完整）')
  }
  return lines.join('\n')
}

function reportSection(report: DiagnosisReport, fixExecuted: boolean): string {
  const parts = [
    '## 结论',
    '',
    `**严重度**：${SEVERITY_LABEL[report.severity] || '尚未判定'}`,
    '',
    '### 根因',
    report.rootCause || '（未给出）',
    '',
    '### 证据',
    report.evidence || '（未给出）'
  ]

  if (report.fixCommand) {
    parts.push('', '### 修复命令', '```bash', report.fixCommand, '```')
  }
  if (fixExecuted) {
    parts.push('', '> 已记录修复尝试，请结合执行结果核对。')
  }
  if (report.verify) {
    parts.push('', '### 复查命令', report.verify)
  }
  if (report.verifyExpected) {
    parts.push('', '### 复查验收标准', report.verifyExpected)
  }
  if (report.options.length > 0) {
    parts.push('', '### 可选方案')
    for (const option of report.options) {
      const description = report.optionDescriptions?.[option]
      parts.push(`- ${option}${description ? '：' + description : ''}`)
    }
    if (report.selectedOption) parts.push('', `已选择：${report.selectedOption}`)
    if (report.recommend) {
      parts.push('', `推荐：${report.recommend}`)
    }
  } else if (report.recommend) {
    parts.push('', '### 推荐', report.recommend)
  }
  return parts.join('\n')
}

function lastReport(msgs: ExportMessage[]): ExportMessage | null {
  for (let i = msgs.length - 1; i >= 0; i--) {
    if (msgs[i].kind === 'report' && msgs[i].report) {
      return msgs[i]
    }
  }
  return null
}

export function buildSummaryMarkdown(input: ExportInput): string {
  const hit = lastReport(input.msgs)
  if (!hit || !hit.report) {
    return '# 诊断报告\n\n暂无可导出的结论：本次会话尚未生成结论卡。'
  }
  return [
    header(input, '诊断报告'),
    '',
    reportSection(hit.report, !!hit.fixExecuted),
    hit.remediation ? '\n### 修复结果\n' + hit.remediation.message : ''
  ].join('\n')
}

export function buildFullMarkdown(input: ExportInput): string {
  if (input.msgs.length === 0) {
    return '# 诊断记录\n\n暂无可导出的内容。'
  }

  const parts = [
    header(input, '诊断记录（预览）'),
    '',
    '> 命令输出为脱敏后的预览，可能已截断，并非完整原始记录。'
  ]
  let questionNo = 0

  for (const m of input.msgs) {
    switch (m.kind) {
      case 'me':
        questionNo++
        parts.push('', `## 问题 ${questionNo}`, '', m.text || '')
        break

      case 'ai':
        if (m.text && m.text.trim()) {
          parts.push('', '### AI 说明', '', m.text)
        }
        break

      case 'tool':
        parts.push('', '### 命令', '')
        if (m.purpose) {
          parts.push(`- 目的：${m.purpose}`)
        }
        parts.push(`- 命令：\`${m.command || ''}\``)
        parts.push(`- 退出码：${m.exitCode ?? '—'}`)
        parts.push(`- 耗时：${m.execMs ?? 0}ms`)
        if (m.errorMessage) {
          parts.push(`- 错误：${m.errorMessage}`)
        }
        if (m.stdout && m.stdout.trim()) {
          parts.push('', '```text', truncate(m.stdout), '```')
        }
        if (m.stderr && m.stderr.trim()) {
          parts.push('', '**错误输出**', '', '```text', truncate(m.stderr), '```')
        }
        break

      case 'report':
        if (m.report) {
          parts.push('', reportSection(m.report, !!m.fixExecuted))
          if (m.remediation) {
            parts.push('', '### 修复结果', m.remediation.message)
            for (const [label, result] of [
              ['修复', m.remediation.fix],
              ['复查', m.remediation.verify]
            ] as const) {
              if (result)
                parts.push(
                  '',
                  '### ' + label + '执行输出',
                  '退出码：' + (result.exitCode ?? '未知'),
                  '~~~text',
                  truncate([result.stdout, result.stderr, result.errorMessage].filter(Boolean).join('\n')),
                  '~~~'
                )
            }
          }
        }
        break

      case 'stats':
        parts.push('', '## 用量', '')
        parts.push(`- 轮次：${m.rounds ?? '—'}`)
        parts.push(`- 总耗时：${m.totalMs ?? 0}ms`)
        break

      case 'error':
        parts.push('', `> 错误：${m.text || ''}`)
        break

      default:
        // sys / think / review 属于内部过程，不导出
        break
    }
  }
  return parts.join('\n')
}

export function downloadReport(filename: string, content: string): void {
  const blob = new Blob([content], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  a.click()
  // 不能立刻回收：部分浏览器（Firefox / 旧 Safari）还在读这个 blob 时
  // 就被 revoke 的话，导出的文件会是 0 字节或直接失败。延后一秒再回收。
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

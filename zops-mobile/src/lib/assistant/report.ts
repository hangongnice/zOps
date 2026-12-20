export interface DiagnosisReport {
  severity: 'high' | 'medium' | 'low' | 'none' | 'unknown'
  rootCause: string
  evidence: string
  fixCommand: string
  verify: string
  verifyExpected?: string

  options: string[]
  optionDescriptions?: Record<string, string>
  selectedOption?: string

  recommend: string
}

const REPORT_RE = /---REPORT---([\s\S]*?)---END---/
const KV_RE = /^\s*([^:：]+)\s*[:：]\s*(.*)$/

const SEVERITY_MAP: Record<string, DiagnosisReport['severity']> = {
  high: 'high',
  高: 'high',
  高危: 'high',
  严重: 'high',
  medium: 'medium',
  mid: 'medium',
  中: 'medium',
  中危: 'medium',
  low: 'low',
  低: 'low',
  低危: 'low',
  none: 'none',
  无: 'none',
  无异常: 'none',
  正常: 'none'
}

/**
 * 只有模型明确写了 none / 无异常 才算健康。
 *
 * 缺失、空值、不认识的枚举一律 unknown —— 「没拿到结论」不能显示成「无异常」。
 */
function normalizeSeverity(raw: string): DiagnosisReport['severity'] {
  const s = (raw || '').trim().split(/\s+/)[0] || ''
  if (!s) return 'unknown'
  const lower = SEVERITY_MAP[s.toLowerCase()]
  if (lower !== undefined) return lower
  const exact = SEVERITY_MAP[s]
  if (exact !== undefined) return exact
  return 'unknown'
}

function pick(fields: Record<string, string>, ...names: string[]): string {
  for (const n of names) {
    const v = fields[n]
    if (v && v.trim()) return v.trim()
  }
  return ''
}

const OPTION_KEYS = ['选项', '可选方案', '方案', 'options']

function isBullet(line: string): boolean {
  if (['- ', '* ', '· ', '• '].some((b) => line.startsWith(b))) return true
  return /^\d+[.、)]\s/.test(line)
}

function stripBullet(line: string): string {
  return line
    .replace(/^\d+[.、)]\s*/, '')
    .replace(/^[-*·•]\s*/, '')
    .trim()
}

export function parseReport(text: string): {
  clean: string
  report: DiagnosisReport | null
} {
  const source = text === undefined || text === null ? '' : text
  const m = REPORT_RE.exec(source)
  if (!m) return { clean: text, report: null }

  const fields: Record<string, string> = {}
  const options: string[] = []
  let key = ''
  for (const raw of m[1].split(/\r?\n/)) {
    const line = raw.trim()
    if (!line) continue

    if (isBullet(line)) {
      if (OPTION_KEYS.includes(key.toLowerCase()) || OPTION_KEYS.includes(key)) {
        options.push(stripBullet(line))
      } else if (key) {
        fields[key] = (fields[key] + '\n' + line).trim()
      }
      continue
    }
    const kv = KV_RE.exec(line)
    if (kv) {
      key = kv[1].trim()
      fields[key] = kv[2].trim()
    } else if (key) {
      fields[key] = (fields[key] + '\n' + line).trim()
    }
  }

  const report: DiagnosisReport = {
    severity: normalizeSeverity(pick(fields, '严重度', 'severity')),
    rootCause: pick(fields, '根因', 'root_cause', 'rootcause'),
    evidence: pick(fields, '证据', 'evidence'),
    fixCommand: pick(fields, '修复命令', '修复方案', 'fix_command', 'fixcommand'),
    verify: pick(fields, '复查命令', 'verify_command', '复查', 'verify', 'verification'),
    verifyExpected: pick(fields, '复查标准', 'verify_expected'),
    options,
    recommend: pick(fields, '推荐', '推荐方案', 'recommend', 'recommendation')
  }
  const clean = text.replace(REPORT_RE, '').trim()
  return { clean, report }
}

export function isEmptyCommand(cmd: string): boolean {
  const s = (cmd || '').trim()
  return !s || ['无', '不需要', '暂无', 'none', 'n/a', '-'].includes(s.toLowerCase())
}

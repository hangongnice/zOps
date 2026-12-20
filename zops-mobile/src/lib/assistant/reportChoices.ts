import { parseGenUiSpec, choiceReply } from './genui.ts'
import type { DiagnosisReport } from './report'
import type { MsgPayload } from './sessionHistory'

const fences = /```(?:genui|dsh-ui)[^\r\n]*\r?\n([\s\S]*?)```/gi
const key = (value: string) => value.normalize('NFKC').trim().replace(/\s+/g, ' ')
const setKey = (values: readonly string[]) => JSON.stringify(values.map(key).sort())

function match(body: string, reports: readonly DiagnosisReport[]) {
  const spec = parseGenUiSpec(body)
  if (!spec || (spec.type !== 'choice' && spec.type !== 'actions') || spec.allowCustom) return null
  if (!spec.options.every((option) => key(choiceReply(option)) === key(option.label))) return null
  const matching = reports.filter(
    (report) =>
      report.options.length && setKey(report.options) === setKey(spec.options.map((option) => option.label))
  )
  return matching.length ? { spec, matching } : null
}

export function containsReportChoices(text: string, report: DiagnosisReport): boolean {
  return [...text.matchAll(new RegExp(fences))].some((fence) => match(fence[1]!, [report]) !== null)
}

/** 结论已给出相同单选时保留一个入口，描述迁入结论卡，不改变提交值。 */
export function stripDuplicateReportChoices(text: string, reports: readonly DiagnosisReport[]): string {
  if (!reports.some((report) => report.options.length)) return text
  return text
    .replace(new RegExp(fences), (fence, body: string) => {
      const found = match(body, reports)
      if (!found) return fence
      for (const report of found.matching) {
        for (const option of found.spec.options) {
          const label = report.options.find((value) => key(value) === key(option.label))
          if (label && option.desc)
            report.optionDescriptions = { ...report.optionDescriptions, [label]: option.desc }
        }
      }
      return ''
    })
    .trim()
}

export function currentTurnReports(messages: readonly MsgPayload[]): DiagnosisReport[] {
  let start = 0
  for (let i = messages.length - 1; i >= 0; i--) {
    const message = messages[i]!
    if (message.kind === 'me' && !message.queued) {
      start = i + 1
      break
    }
  }
  return messages.slice(start).flatMap((message) => (message.kind === 'report' ? [message.report] : []))
}

/** 实时、历史与导出共用；各用户轮次独立，保留真实回复和已选状态。 */
export function normalizeReportChoices(messages: readonly MsgPayload[]): void {
  let texts: Array<Extract<MsgPayload, { kind: 'ai' }>> = []
  let reports: DiagnosisReport[] = []
  let queued: string[] = []
  const select = (text: string) => {
    for (const report of reports) {
      const value = report.options.find((option) => key(option) === key(text))
      if (value) report.selectedOption = value
    }
  }
  const flush = () => {
    for (const message of texts) message.text = stripDuplicateReportChoices(message.text, reports)
  }
  for (const message of messages) {
    if (message.kind === 'me') {
      select(message.text)
      if (!message.queued) {
        flush()
        texts = []
        reports = []
        queued = []
      } else queued.push(message.text)
    }
    if (message.kind === 'ai') texts.push(message)
    if (message.kind === 'report') {
      reports.push(message.report)
      queued.forEach(select)
    }
  }
  flush()
}

import { parseGenUiSpec, type GenUiSpec } from './genui.ts'

export type Inline =
  | { t: 'text'; v: string }
  | { t: 'b'; v: string }
  | { t: 'i'; v: string }
  | { t: 'code'; v: string }
  | { t: 'a'; v: string; href: string }

export type Block =
  | { type: 'p'; inlines: Inline[] }
  | { type: 'ul'; items: Inline[][] }
  | { type: 'ol'; items: Inline[][] }
  | { type: 'code'; lang: string; text: string }
  | { type: 'quote'; inlines: Inline[] }
  | { type: 'h'; level: number; inlines: Inline[] }
  | { type: 'hr' }
  | { type: 'table'; header: Inline[][]; rows: Inline[][][] }

  /** 模型给出的交互式选项卡（```genui 围栏） */
  | { type: 'genui'; spec: GenUiSpec }
  /** 围栏还没闭合（流式输出中）：先占位，别把半截 JSON 甩到用户脸上 */
  | { type: 'genui-pending' }

// 一次搜索选最靠左的标记，同起点按代码、链接、粗体、斜体排序。
// 在剩余串上匹配，让前一个标记的结束星号不干扰下一段斜体。
const INLINE =
  /`([^`\n]+)`|\[([^\]\n]+)\]\((https?:\/\/[^\s)]+)\)|\*\*(?!\s)(.+?)(?<!\s)\*\*|(?<!\*)\*(?!\s)([^*\n]+?)(?<!\s)\*(?!\*)/s

export function parseInline(rest: string): Inline[] {
  const out: Inline[] = []
  for (let m; (m = INLINE.exec(rest)); rest = rest.slice(m.index + m[0].length)) {
    const [, code, label, href, bold, italic] = m
    if (m.index) out.push({ t: 'text', v: rest.slice(0, m.index) })
    if (code) out.push({ t: 'code', v: code })
    else if (label) out.push({ t: 'a', v: label, href })
    else if (bold) out.push({ t: 'b', v: bold })
    else out.push({ t: 'i', v: italic })
  }
  if (rest) out.push({ t: 'text', v: rest })
  return out
}

function isTableRow(line: string): boolean {
  const t = line.trim()
  return t.length > 2 && t.startsWith('|') && t.endsWith('|')
}

function isTableSep(line: string): boolean {
  const t = line.trim()
  return isTableRow(line) && /^[|\s:-]+$/.test(t) && t.includes('-')
}

function startsTable(lines: string[], idx: number): boolean {
  const first = lines[idx]
  const second = lines[idx + 1]
  if (first === undefined || second === undefined) return false
  return isTableRow(first) && isTableSep(second)
}

function splitCells(line: string): Inline[][] {
  return line
    .trim()
    .slice(1, -1)
    .split('|')
    .map((c) => parseInline(c.trim()))
}

export function parseMarkdown(src: string): Block[] {
  return parseLines((src ?? '').replace(/\r\n/g, '\n').split('\n'))
}

// 只有围栏和计划之外、已经换行的空行才是不会随下一片文本改变的分界。
export function createStreamParser() {
  let prefix = ''
  const complete: Block[] = []
  return (src: string) => {
    const normalized = src.replace(/\r\n/g, '\n')
    if (!normalized.startsWith(prefix)) {
      prefix = ''
      complete.length = 0
    }
    const lines = normalized.slice(prefix.length).split('\n')
    const stable = { rows: 0, count: 0 }
    const tail = parseLines(lines, stable)
    const result = complete.concat(tail)
    if (stable.rows) {
      prefix += lines.slice(0, stable.rows).join('\n') + '\n'
      complete.push(...tail.slice(0, stable.count))
    }
    return result
  }
}

function parseLines(lines: string[], stable?: { rows: number; count: number }): Block[] {
  const blocks: Block[] = []
  let i = 0
  let deploymentPlan = false

  while (i < lines.length) {
    const line = lines[i]

    if (!line.trim()) {
      i++
      if (stable && i < lines.length && !deploymentPlan) {
        stable.rows = i
        stable.count = blocks.length
      }
      continue
    }

    if (/^\s*```/.test(line)) {
      const lang = line.replace(/^\s*```/, '').trim()
      const body: string[] = []
      i++
      let closed = false
      while (i < lines.length) {
        if (/^\s*```/.test(lines[i])) {
          closed = true
          break
        }
        body.push(lines[i])
        i++
      }
      if (closed) i++

      const fenceLang = lang.toLowerCase()
      if (fenceLang === 'genui' || fenceLang === 'dsh-ui') {
        if (!closed) {
          blocks.push({ type: 'genui-pending' })
          continue
        }
        const spec = parseGenUiSpec(body.join('\n'))
        if (spec) {
          blocks.push({ type: 'genui', spec })
        } else {
          // 模型把 JSON 写坏了：原样当代码块显示，至少让用户看得到内容
          blocks.push({ type: 'code', lang: 'json', text: body.join('\n') })
        }
        continue
      }

      blocks.push({ type: 'code', lang, text: body.join('\n') })
      continue
    }

    if (/^\s*(-{3,}|\*{3,})\s*$/.test(line)) {
      blocks.push({ type: 'hr' })
      i++
      continue
    }

    const h = /^\s*(#{1,4})\s+(.*)$/s.exec(line)
    if (h) {
      blocks.push({ type: 'h', level: h[1].length, inlines: parseInline(h[2].trim()) })
      i++
      continue
    }

    if (/^\s*>\s?/.test(line)) {
      const body: string[] = []
      while (i < lines.length && /^\s*>\s?/.test(lines[i])) {
        body.push(lines[i].replace(/^\s*>\s?/, ''))
        i++
      }
      blocks.push({ type: 'quote', inlines: parseInline(body.join(' ').trim()) })
      continue
    }

    const list = /^\s*[-*+]\s+/.test(line) ? 'ul' : /^\s*\d+[.)]\s+/.test(line) ? 'ol' : null
    if (list) {
      const marker = list === 'ul' ? /^\s*[-*+]\s+/ : /^\s*\d+[.)]\s+/
      const items: Inline[][] = []
      while (i < lines.length) {
        const l = lines[i]
        const m = marker.exec(l)
        if (!m) {
          if (items.length && /^\s{2,}\S/.test(l)) {
            items[items.length - 1].push(...parseInline(l.trim()))
            i++
            continue
          }
          break
        }
        items.push(parseInline(l.slice(m[0].length).trim()))
        i++
      }
      blocks.push({ type: list, items })
      continue
    }

    if (startsTable(lines, i)) {
      const header = splitCells(line)
      i += 2
      const rows: Inline[][][] = []
      while (i < lines.length && isTableRow(lines[i])) {
        rows.push(splitCells(lines[i]))
        i++
      }
      blocks.push({ type: 'table', header, rows })
      continue
    }

    // 当前行已排除所有块级语法，先消费它，保证外层循环前进。
    const para = [lines[i++]]
    while (i < lines.length) {
      const l = lines[i]
      if (
        !l.trim() ||
        /^\s*```/.test(l) ||
        /^\s*#{1,4}\s/.test(l) ||
        /^\s*>\s?/.test(l) ||
        /^\s*[-*+]\s+/.test(l) ||
        /^\s*\d+[.)]\s+/.test(l) ||
        /^\s*(-{3,}|\*{3,})\s*$/.test(l) ||
        startsTable(lines, i)
      ) {
        break
      }
      para.push(l)
      i++
    }
    const inlines = parseInline(para.join('\n').trim())
    const first = inlines[0]
    if (first?.t === 'text' && /^---PLAN---(?:\s|$)/.test(first.v)) {
      blocks.push({ type: 'h', level: 3, inlines: [{ t: 'text', v: '部署计划' }] })
      first.v = first.v.replace(/^---PLAN---\s*/, '')
      deploymentPlan = true
    }
    if (deploymentPlan) {
      for (const inline of inlines) {
        if (inline.t === 'text' && /---END---\s*$/.test(inline.v)) {
          inline.v = inline.v.replace(/\s*---END---\s*$/, '')
          deploymentPlan = false
        }
      }
    }
    const content = inlines.filter((inline) => inline.t !== 'text' || inline.v)
    if (content.length) blocks.push({ type: 'p', inlines: content })
  }

  return blocks
}

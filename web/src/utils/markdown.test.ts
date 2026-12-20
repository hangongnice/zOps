import { describe, it, expect } from 'vitest'
import { parseInline, parseMarkdown, type Inline } from './markdown'

/**
 * Markdown 解析测试。
 *
 * <p>覆盖实际会遇到的边界情况：
 *
 * · 「加粗在前、行内代码在后」漏星号 —— 若按优先级依次 exec，先找到行内代码
 *   会把代码之前的整段按纯文本吞掉，于是「**结论**：值 `xxx`」会显示字面星号。
 * · 表格识别 —— 模型用 | 主机 | 状态 | 做汇总时，不应显示为一堆原生竖线。
 */
describe('parseInline：谁先出现谁先消费', () => {
  it('加粗在行内代码之前 —— 星号不许漏到界面上（真 bug 回归钉）', () => {
    const segs = parseInline('**swap 已重置**：交换 `974Mi`，可用 `974Mi`')
    expect(segs[0]).toEqual({ t: 'b', v: 'swap 已重置' })
    expect(segs.filter((s) => s.t === 'code').map((s) => s.v)).toEqual(['974Mi', '974Mi'])
    for (const s of segs) {
      if (s.t === 'text') expect(s.v).not.toContain('**')
    }
  })

  it('加粗在行内代码之后 —— 原本就对，别改坏', () => {
    const segs = parseInline('看 `df -h` 的 **Avail** 列')
    expect(segs).toEqual([
      { t: 'text', v: '看 ' },
      { t: 'code', v: 'df -h' },
      { t: 'text', v: ' 的 ' },
      { t: 'b', v: 'Avail' },
      { t: 'text', v: ' 列' },
    ])
  })

  it('代码里出现的星号不当强调 —— 代码起点更早，就该代码赢', () => {
    expect(parseInline('`echo ** hi`')).toEqual([{ t: 'code', v: 'echo ** hi' }])
  })

  it('链接里的 * 不干扰斜体识别', () => {
    const segs = parseInline('见 [文档](https://example.com/a) 再 *注意*')
    expect(segs).toEqual([
      { t: 'text', v: '见 ' },
      { t: 'a', v: '文档', href: 'https://example.com/a' },
      { t: 'text', v: ' 再 ' },
      { t: 'i', v: '注意' },
    ])
  })

  it('裸星号（乘法、通配符）保持原样', () => {
    expect(parseInline('2 * 3 * 4')).toEqual([{ t: 'text', v: '2 * 3 * 4' }])
  })
})

describe('parseMarkdown：表格', () => {
  it('部署计划标记显示为标题并保留正文，代码里的同名文本原样保留', () => {
    const blocks = parseMarkdown('---PLAN--- 目标：测试部署\n\n1. 写入 `index.html`\n\n验收 HTTP 200 ---END---')
    expect(blocks[0]).toEqual({ type: 'h', level: 3, inlines: [{ t: 'text', v: '部署计划' }] })
    expect(JSON.stringify(blocks)).not.toContain('---PLAN---')
    expect(JSON.stringify(blocks)).not.toContain('---END---')
    expect(JSON.stringify(blocks)).toContain('目标：测试部署')
    expect(JSON.stringify(blocks)).toContain('验收 HTTP 200')
    expect(parseMarkdown('```text\n---PLAN---\n---END---\n```')).toEqual([
      { type: 'code', lang: 'text', text: '---PLAN---\n---END---' },
    ])
    expect(parseMarkdown('`---PLAN---`')).toEqual([{ type: 'p', inlines: [{ t: 'code', v: '---PLAN---' }] }])
    expect(JSON.stringify(parseMarkdown('原样说明 ---END---'))).toContain('---END---')
  })

  const table = [
    '三台主机本次体检结论：',
    '',
    '| 主机 | 状态 |',
    '|---|---|',
    '| 云靶机A-2200 | ✅ 正常（swap 已清理） |',
    '| Debian 13 | **正常** |',
    '',
    '后续建议偶尔留意 mysqld 内存。',
  ].join('\n')

  it('识别成 table 块：表头 + 数据行 + 单元格内联解析', () => {
    const blocks = parseMarkdown(table)
    expect(blocks.map((b) => b.type)).toEqual(['p', 'table', 'p'])
    const t = blocks[1]
    if (t.type !== 'table') throw new Error('第二个块应当是表格')
    expect(t.header).toEqual([[{ t: 'text', v: '主机' }], [{ t: 'text', v: '状态' }]])
    expect(t.rows.length).toBe(2)
    expect(t.rows[0][0]).toEqual([{ t: 'text', v: '云靶机A-2200' }])
    // 单元格里的加粗照常解析
    expect(t.rows[1][1]).toEqual([{ t: 'b', v: '正常' }])
  })

  it('表格后面的段落不被吞进表格', () => {
    const blocks = parseMarkdown(table)
    const last = blocks[blocks.length - 1]
    expect(last.type).toBe('p')
    if (last.type === 'p') expect(last.inlines[0]).toEqual({ t: 'text', v: '后续建议偶尔留意 mysqld 内存。' })
  })

  it('列数不齐的行照收，不补齐也不丢整行', () => {
    const blocks = parseMarkdown('| a | b | c |\n|---|---|---|\n| 1 |\n| 1 | 2 | 3 |')
    const t = blocks[0]
    if (t.type !== 'table') throw new Error('应当是表格')
    expect(t.rows.map((r) => r.length)).toEqual([1, 3])
  })

  it('只有竖线、没有分隔行 —— 是普通段落，不是表格', () => {
    const blocks = parseMarkdown('| 这只是一行竖线文本 |')
    expect(blocks.map((b) => b.type)).toEqual(['p'])
  })

  it('管道符两侧的空格被吃掉（模型常带对齐空格）', () => {
    const blocks = parseMarkdown('|主机|状态|\n|:---|---:|\n|A|正常|')
    const t = blocks[0]
    if (t.type !== 'table') throw new Error('应当是表格')
    expect(t.header).toEqual([[{ t: 'text', v: '主机' }], [{ t: 'text', v: '状态' }]])
    expect(t.rows[0]).toEqual([[{ t: 'text', v: 'A' }], [{ t: 'text', v: '正常' }]])
  })

  it('单元格里的行内代码：代码优先于竖线切分不影响', () => {
    const blocks = parseMarkdown('| 项 | 值 |\n|---|---|\n| 换页 | `974Mi total` |')
    const t = blocks[0]
    if (t.type !== 'table') throw new Error('应当是表格')
    expect(t.rows[0][1]).toEqual([{ t: 'code', v: '974Mi total' }])
  })
})

describe('parseMarkdown：既有块型没被这次改动带坏', () => {
  it('列表里的加粗与代码（真会话里出现过的形状）', () => {
    const blocks = parseMarkdown('- **内存正常**：换出的页拉回内存后，可用 `4.4G`\n- 第二条')
    const b = blocks[0]
    if (b.type !== 'ul') throw new Error('应当是列表')
    expect(b.items[0][0]).toEqual({ t: 'b', v: '内存正常' })
    expect(b.items[0].some((s) => s.t === 'code' && s.v === '4.4G')).toBe(true)
    expect(b.items[1][0]).toEqual({ t: 'text', v: '第二条' })
  })

  it('代码块、引用、标题、分隔线照旧', () => {
    const md = '# 标题\n\n> 引用 **加粗**\n\n```bash\ndf -h\n```\n\n---'
    const types = parseMarkdown(md).map((b) => b.type)
    expect(types).toEqual(['h', 'quote', 'code', 'hr'])
  })

  it('普通段落里的换行保留为软换行', () => {
    const blocks = parseMarkdown('第一行\n第二行')
    expect(blocks.length).toBe(1)
    const b = blocks[0] as { type: string; inlines: Inline[] }
    expect(b.inlines[0]).toEqual({ t: 'text', v: '第一行\n第二行' })
  })
})

import { describe, it, expect } from 'vitest'
import {
  choiceReply,
  formReply,
  multiReply,
  parseGenUiSpec,
} from './genui'
import { parseMarkdown } from './markdown'

/**
 * GenUI 选项卡协议。
 *
 * <p>这里守两件事：
 * 1. 模型写对了 → 解析成能渲染的 spec；
 * 2. 模型写错了 / 还没写完 → 绝不能把界面搞崩，也不能把半截 JSON 甩给用户。
 */
describe('parseGenUiSpec：模型写对的形状', () => {
  it('choice：字符串选项与对象选项都归一化', () => {
    const spec = parseGenUiSpec(JSON.stringify({
      type: 'choice',
      title: '怎么继续？',
      options: [
        '直接装',
        { label: '先看计划', desc: '不动系统', recommended: true },
      ],
    }))
    expect(spec).not.toBeNull()
    expect(spec!.type).toBe('choice')
    if (spec!.type !== 'choice') throw new Error('应当是 choice')
    expect(spec!.options.map((o) => o.label)).toEqual(['直接装', '先看计划'])
    expect(spec!.options[1].recommended).toBe(true)
    expect(spec!.options[1].desc).toBe('不动系统')
  })

  it('multi：保留 submitLabel', () => {
    const spec = parseGenUiSpec('{"type":"multi","options":["A","B"],"submitLabel":"就这些"}')
    if (!spec || spec.type !== 'multi') throw new Error('应当是 multi')
    expect(spec.submitLabel).toBe('就这些')
  })

  it('form：字段归一化，缺 label 的字段丢掉', () => {
    const spec = parseGenUiSpec(JSON.stringify({
      type: 'form',
      fields: [{ label: '版本', required: true }, { placeholder: '没有名字' }],
    }))
    if (!spec || spec.type !== 'form') throw new Error('应当是 form')
    expect(spec.fields.length).toBe(1)
    expect(spec.fields[0].required).toBe(true)
  })

  it('没写 type 也能认出来：有 fields 当表单，有 options 当单选', () => {
    expect(parseGenUiSpec('{"fields":[{"label":"端口"}]}')?.type).toBe('form')
    expect(parseGenUiSpec('{"options":["A","B"]}')?.type).toBe('choice')
  })

  it('根节点是数组时取第一个元素', () => {
    const spec = parseGenUiSpec('[{"type":"choice","options":["A"]}]')
    expect(spec?.type).toBe('choice')
  })
})

describe('parseGenUiSpec：坏输入一律返回 null', () => {
  it('JSON 语法错误', () => {
    expect(parseGenUiSpec('{"type":"choice",')).toBeNull()
  })

  it('空选项', () => {
    expect(parseGenUiSpec('{"type":"choice","options":[]}')).toBeNull()
  })

  it('type 不认识', () => {
    expect(parseGenUiSpec('{"type":"chart","options":["A"]}')).toBeNull()
  })
})

describe('parseMarkdown：genui 围栏', () => {
  const fence = [
    '你可以选：',
    '',
    '```genui',
    '{"type":"choice","title":"用哪种？","options":["方案 A","方案 B"]}',
    '```',
    '',
    '选完我继续。',
  ].join('\n')

  it('渲染成 genui 块，前后文字照常保留', () => {
    const blocks = parseMarkdown(fence)
    expect(blocks.map((b) => b.type)).toEqual(['p', 'genui', 'p'])
    const g = blocks[1]
    if (g.type !== 'genui') throw new Error('应当是 genui')
    if (g.spec.type !== 'choice') throw new Error('应当是 choice')
    expect(g.spec.options.length).toBe(2)
  })

  it('未闭合（流式输出中）→ 占位，不把半截 JSON 当代码块显示', () => {
    const blocks = parseMarkdown('你可以选：\n\n```genui\n{"type":"choice","options":["A"')
    expect(blocks.map((b) => b.type)).toEqual(['p', 'genui-pending'])
  })

  it('已闭合但 JSON 写坏 → 回退成代码块，内容仍可见', () => {
    const blocks = parseMarkdown('```genui\n{不是 json}\n```')
    expect(blocks.map((b) => b.type)).toEqual(['code'])
  })

  it('普通代码块不受影响', () => {
    const blocks = parseMarkdown('```bash\ndf -h\n```')
    expect(blocks[0].type).toBe('code')
  })

  it('巡检卡片保留具体检查范围，拒绝无效主机 ID', () => {
    const request = {
      type: 'inspection', name: '每日巡检', focus: '检查根分区是否超过 90%',
      hostIds: [4, 2, 4], cronExpr: '0 9 * * *', mailNotify: false,
    }
    expect(parseGenUiSpec(JSON.stringify(request))).toMatchObject({
      ...request, hostIds: [2, 4],
    })
    expect(parseGenUiSpec(JSON.stringify({ ...request, hostIds: [4, 'bad'] }))).toBeNull()
  })
})

describe('回传文案', () => {
  it('choice 优先用 value', () => {
    expect(choiceReply({ label: '直接装', value: '直接安装并启动 MySQL' }))
      .toBe('直接安装并启动 MySQL')
    expect(choiceReply({ label: '直接装' })).toBe('直接装')
  })

  it('multi / form 拼成模型好读的中文', () => {
    expect(multiReply([{ label: 'A' }, { label: 'B' }])).toBe('我选择：A、B')
    expect(formReply([{ label: '版本', value: '8.4' }])).toBe('提交信息：\n版本：8.4')
  })
})

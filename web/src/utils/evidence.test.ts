import { describe, it, expect } from 'vitest'
import { computeCoverage, splitEvidenceLines } from './evidence'

const tools = [
  { callId: 'c1', command: 'df -h' },
  { callId: 'c2', command: 'df -h /var' },
  { callId: 'c3', command: 'systemctl status nginx' },
]

describe('splitEvidenceLines', () => {
  it('重复、前缀、同长和空白命令的组合都与逐行穷举匹配一致', () => {
    const commands = ['', ' ', 'status', ' status ', 'status db', 'db', 'db active']
    const texts = ['status db active', 'no data', 'status', 'db', 'db active']
    for (const a of commands) for (const b of commands) for (const c of commands) {
      const calls = [a, b, c].map((command, i) => ({ command, hostId: i, callId: 'id' + i }))
      const expected = texts.map(text => {
        const matches = calls.filter(t => t.command.trim() && text.includes(t.command.trim()))
          .sort((x, y) => y.command.length - x.command.length)
        if (!matches.length) return { text, callId: null }
        const same = matches.filter(t => t.command.trim() === matches[0].command.trim())
        return same.length > 1 ? { text, callId: null, ambiguous: true } : { text, callId: matches[0].callId }
      })
      expect(splitEvidenceLines(texts.join('\n'), calls)).toEqual(expected)
      expect(calls.map(t => t.command)).toEqual([a, b, c])
    }
  })

  it('把证据按行拆开，并匹配到对应的命令', () => {
    const lines = splitEvidenceLines(
      'df -h 显示 /dev/sda1 已用 98%\nsystemctl status nginx 显示服务已停止',
      tools,
    )

    expect(lines).toHaveLength(2)
    expect(lines[0]).toMatchObject({ callId: 'c1' })
    expect(lines[1]).toMatchObject({ callId: 'c3' })
  })

  it('长命令优先，避免短命令抢匹配', () => {
    const lines = splitEvidenceLines('df -h /var 显示 100%', tools)

    expect(lines[0].callId).toBe('c2')
  })

  it('匹配不到的行保持纯文本，不造假链接', () => {
    const lines = splitEvidenceLines('根据经验判断可能是内存泄漏', tools)

    expect(lines[0]).toEqual({ text: '根据经验判断可能是内存泄漏', callId: null })
  })

  it('去掉列表符号与空行', () => {
    const lines = splitEvidenceLines('- df -h 显示 98%\n\n- 另一条', tools)

    expect(lines).toHaveLength(2)
    expect(lines[0].text).toBe('df -h 显示 98%')
    expect(lines[0].callId).toBe('c1')
  })

  it('空证据返回空数组', () => {
    expect(splitEvidenceLines('', tools)).toEqual([])
  })
})

describe('同一条命令执行多次时不能默认关联第一条', () => {
  const dup = [
    { callId: 'a1', command: 'df -h', hostId: 1 },
    { callId: 'a2', command: 'df -h', hostId: 2 },
  ]

  it('两台主机跑同一条命令 → 标记为无法唯一定位', () => {
    const lines = splitEvidenceLines('df -h 显示 /dev/sda1 已用 98%', dup)

    expect(lines[0].callId).toBeNull()
    expect(lines[0].ambiguous).toBe(true)
  })

  it('只执行过一次时正常关联', () => {
    const lines = splitEvidenceLines('df -h 显示 98%', [dup[0]])

    expect(lines[0].callId).toBe('a1')
    expect(lines[0].ambiguous).toBeFalsy()
  })

  it('长命令一旦能唯一确定，仍然优先关联长的那条', () => {
    const lines = splitEvidenceLines('df -h /var 显示 100%', [
      ...dup,
      { callId: 'a3', command: 'df -h /var', hostId: 1 },
    ])

    expect(lines[0].callId).toBe('a3')
  })
})

describe('computeCoverage', () => {
  it('统计命令数、主机数与失败数', () => {
    const coverage = computeCoverage([
      { done: true, ok: true, hostId: 1 },
      { done: true, ok: false, hostId: 1 },
      { done: true, ok: true, hostId: 2 },
    ])

    expect(coverage).toEqual({ commands: 3, hosts: 2, failures: 1 })
  })

  it('忽略尚未完成和缺少回执的工具调用', () => {
    const coverage = computeCoverage([
      { done: true, ok: true, hostId: 1 },
      { done: false, ok: false, hostId: 1 },
      { done: true, ok: false, unconfirmed: true, hostId: 2 },
    ])

    expect(coverage.commands).toBe(1)
    expect(coverage.failures).toBe(0)
  })

  it('没有 hostId 时按单机目标兜底', () => {
    const coverage = computeCoverage(
      [{ done: true, ok: true }, { done: true, ok: true }],
      1,
    )

    expect(coverage.hosts).toBe(1)
  })

  it('空会话返回全零', () => {
    expect(computeCoverage([])).toEqual({ commands: 0, hosts: 0, failures: 0 })
  })
})

it('大量命令的子串查找也按原始长度及输入顺序选取，重复命令标为歧义', () => {
  const rows = Array.from({ length: 600 }, (_, i) => ({ callId: 'm' + i, command: 'check-' + i }))
  rows.push({ callId: 'a', command: '  check-1  ' }, { callId: 'b', command: 'check-12' })
  const lines = splitEvidenceLines('check-123 ok\ncheck-345 check-234\nno match', rows)
  expect(lines).toEqual([
    { text: 'check-123 ok', callId: null, ambiguous: true },
    { text: 'check-345 check-234', callId: 'm234' },
    { text: 'no match', callId: null },
  ])
})

describe('长命令和短行索引的选择语义一致', () => {
  it('500 个 UTF-16 单元的等长命令按输入顺序取首个匹配，长行也支持末项及未命中', () => {
    const calls = Array.from({ length: 1001 }, (_, i) => ({
      command: ('状态🟢' + i).padEnd(500, 'x'), callId: 'id' + i,
    }))
    const first = calls[0].command
    const last = calls[1000].command
    const lines = [last + first, last + 'x'.repeat(500), 'z'.repeat(1000), first + 's'.repeat(3000)]
    expect(splitEvidenceLines(lines.join('\n'), calls).map(line => line.callId))
      .toEqual(['id0', 'id1000', null, 'id0'])
  })

  it.each([40, 128, 129, 1000])('行长 %i 时保留 emoji、原始长度优先和去空白歧义', length => {
    const calls = Array.from({ length: 1001 }, (_, i) => ({ command: 'cmd-' + i, callId: 'm' + i }))
    calls.push({ command: '📑abc', callId: 'first' }, { command: '📑abc', callId: 'again' },
      { command: 'bc     ', callId: 'padded' }, { command: '🔵XYZ', callId: 'blue' },
      { command: '🟢XYZ', callId: 'green' }, { command: '📌', callId: 'a' }, { command: ' 📌 ', callId: 'b' })
    const lines = ['📑abc', '🟢XYZ 🔵XYZ', '📌', '📔XYZ'].map(text => text.padEnd(length, '.'))
    expect(splitEvidenceLines(lines.join('\r\n'), calls)).toEqual([
      { text: lines[0], callId: 'padded' },
      { text: lines[1], callId: 'blue' },
      { text: lines[2], callId: null, ambiguous: true },
      { text: lines[3], callId: null },
    ])
  })
})

it('短行行尾命中首选命令时仍优先于行首的同长命令', () => {
  const calls = Array.from({ length: 1001 }, (_, i) => ({
    command: ('状态🟢' + i).padEnd(64, 'x'), callId: 'id' + i,
  }))
  const text = calls[128].command + calls[0].command
  expect(splitEvidenceLines(text, calls)).toEqual([{ text, callId: 'id0' }])
})

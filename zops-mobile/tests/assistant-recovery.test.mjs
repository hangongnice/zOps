import test from 'node:test'
import { createStreamParser, parseMarkdown } from '../src/lib/assistant/markdown.ts'
import assert from 'node:assert/strict'
import { findTurns, historyWindow, draftScope, shouldPollAttachment, attachmentStatus } from '../src/lib/assistant/runtime.ts'

test('resume temporary attachment failures without retrying terminal states', () => {
  for (const status of ['PARSING', 'STAGING']) assert(shouldPollAttachment(status, 4))
  assert(shouldPollAttachment('UNKNOWN', 3))
  assert.equal(shouldPollAttachment('UNKNOWN', 4), false)
  assert(shouldPollAttachment('UNKNOWN', 0))
  for (const status of ['BOUND', 'MISSING', 'OK', 'FAILED', 'UNSUPPORTED']) {
    assert.equal(shouldPollAttachment(status, 0), false)
    assert.notEqual(attachmentStatus(status), '待核对')
  }
})

test('draft keys separate accounts, origins, sessions and host/group targets', () => {
  const key = draftScope('https://ops.example.org', 1, 9, '9007199254740993')
  assert.equal(key, draftScope('https://ops.example.org', '1', '9', '9007199254740993', null))
  for (const other of [
    draftScope('https://ops.example.org/team-edition', 1, 9, '9007199254740993'),
    draftScope('https://ops.example.org', 2, 9, '9007199254740993'),
    draftScope('https://ops.example.org', 1, null, '9007199254740993'),
    draftScope('https://ops.example.org', 1, 9, '9007199254740992'),
    draftScope('https://ops.example.org', 1, 9, null, '9007199254740993')
  ]) assert.notEqual(key, other)
})

test('search saved turns newest first without hidden reasoning or repeated snippets', () => {
  const rows = [
    { kind: 'me', text: '请求磁盘报告' },
    { kind: 'ai', text: '读取磁盘' },
    { kind: 'tool', purpose: '磁盘检查', command: 'df -h', stdout: '磁盘 80%' },
    { kind: 'think', text: '内部磁盘信息' },
    { kind: 'report', report: { evidence: 'A'.repeat(32000) + '磁盘证据' } }
  ]
  assert.equal(findTurns(rows, '  ', 40).count, 0)
  assert.equal(findTurns(rows, '内部', 40).count, 0)
  const result = findTurns(rows, ' 磁盘 ', 3)
  assert.equal(result.count, 4)
  assert.deepEqual(result.hits.map(h => h.index), [4, 2, 1])
  assert.equal(result.hits[0].before, '…' + 'A'.repeat(22))
  assert.equal(result.hits[0].after, '证据')
  assert.equal(findTurns(rows, 'DF -H', 40).hits[0].match, 'df -h')
})

test('history window keeps the original offsets and skips hidden steps in compact mode', () => {
  const rows = Array.from({length: 123}, (_, i) => ({kind: i % 2 ? 'tool' : 'ai'}))
  const start = historyWindow(rows, rows.length, false)
  assert.equal(start, 83)
  assert.equal(historyWindow(rows, start, false), 43)
  assert.equal(historyWindow(rows, rows.length, true), 44)
  assert.equal(historyWindow(rows, 44, true), 0)
  assert.equal(historyWindow([], 0, true), 0)
  assert.equal(historyWindow(rows, 0, false, true), 40)
  assert.equal(historyWindow(rows, 40, true, true), 119)
  assert.equal(historyWindow(rows, 119, true, true), 123)
  assert.equal(historyWindow(rows, 123, false, true), 123)
  assert.equal(historyWindow([], 0, true, true), 0)
})

test('stream parser reuses complete blocks and stays equivalent across replay boundaries', () => {
  const parse = createStreamParser()
  const text = [
    '## 报告', '', '第一段 **含粗体**', '  ', '---PLAN---', '步骤', '', '继续', '---END---', '',
    '```sh', 'echo hello', '', '## 仍在代码块', '```', '', '| A | B |', '|---|---|', '| 1 | 2 |', '',
    '- 列表', '  缩进续行', '', '> 引用', '', '```genui', '{', '', '}', '```'
  ].join('\r\n')
  for (let i = 1; i <= text.length; i++) {
    const part = text.slice(0, i)
    assert.deepEqual(parse(part), parseMarkdown(part))
  }
  assert.equal(parse(text)[0], parse(text + '\n结束')[0])
  for (const current of ['重放', text.slice(20), '', text]) {
    assert.deepEqual(parse(current), parseMarkdown(current))
  }
})

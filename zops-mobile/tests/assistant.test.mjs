import test from 'node:test'
import assert from 'node:assert/strict'
import { transcript } from '../src/lib/assistant/runtime.ts'
import { parseMarkdown } from '../src/lib/assistant/markdown.ts'
import { buildFullMarkdown, buildSummaryMarkdown } from '../src/lib/assistant/exportReport.ts'
import { opsShortcuts, THINK_OPTIONS } from '../src/lib/assistant/scenarios.ts'
test('matches the web assistant task menu and preserves explicit mode choices', () => {
  assert.deepEqual(
    opsShortcuts.slice(0, 4).map((v) => v.label),
    ['故障排查', '服务部署', '项目上线', '主机巡检']
  )
  assert.equal(opsShortcuts.length, 11)
  assert.deepEqual(
    opsShortcuts.filter((v) => v.deploy).map((v) => v.label),
    ['服务部署', '项目上线']
  )
  assert.deepEqual(
    THINK_OPTIONS.map((o) => o.value),
    ['low', 'medium', 'high', 'max']
  )
})
test('tool results appear once and report links retain server IDs', () => {
  const id = '9223372036854775806'
  const items = transcript({
    messages: [
      { role: 'user', content: '排查日志' },
      { role: 'assistant', content: '已核对' }
    ],
    events: [
      { type: 'ToolCall', data: { callId: 't', purpose: '读取日志', pending: true } },
      { type: 'ToolCall', data: { callId: 't', readOnly: true } },
      { type: 'ToolResult', data: { callId: 't', ok: true, stdout: 'record', exitCode: 0 } },
      { type: 'Report', data: { reportId: id, severity: 'low', rootCause: '已确认异常' } }
    ]
  })
  assert.deepEqual(
    items.map((i) => i.kind),
    ['me', 'ai', 'tool', 'report']
  )
  assert.equal(items[2].stdout, 'record')
  assert.equal(items[2].readOnly, true)
  assert.equal(items[3].reportId, id)
  assert(!transcript({ events: [{ type: 'Report', data: { rootCause: '旧报告' } }] })[0].reportId)
  const input = { hostLabel: 'demo', model: 'test-model', msgs: items }
  assert.match(buildFullMarkdown(input), /record/)
  assert.doesNotMatch(buildSummaryMarkdown(input), /record/)
})
test('structured replies render markup as text and separate code and lists', () => {
  const items = parseMarkdown('**标题**\n\n- 一\n- 二\n\n```log\n<test>\n```')
  assert.deepEqual(
    items.map((i) => i.type),
    ['p', 'ul', 'code']
  )
  assert.equal(items[0].inlines[0].t, 'b')
  assert.equal(items.at(-1).text, '<test>')
})

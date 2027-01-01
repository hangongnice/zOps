import test from 'node:test'
import assert from 'node:assert/strict'
import { transcript } from '../src/lib/assistant/runtime.ts'
import { restoreSessionHistory } from '../src/lib/assistant/sessionHistory.ts'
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
test('cancellation affects only started, unfinished calls and keeps later results', () => {
  const calls = ['completed', 'interrupted', 'late', 'future', 'message-only'].map(id => ({
    id, function: { name: 'metrics', arguments: { hostId: 42 } }
  }))
  const items = transcript({
    messages: [{ role: 'assistant', toolCallsJson: JSON.stringify(calls) }],
    events: [
      { type: 'ToolCall', data: { callId: 'completed' } },
      { type: 'ToolResult', data: { callId: 'completed', ok: true } },
      { type: 'ToolCall', data: { callId: 'interrupted', pending: true, readOnly: true } },
      { type: 'ToolCall', data: { callId: 'late' } },
      { type: 'Cancelled', data: {} },
      { type: 'ToolResult', data: { callId: 'late', ok: true, stdout: 'done' } },
      { type: 'Cancelled', data: {} },
      { type: 'ToolCall', data: { callId: 'future', pending: true } }
    ]
  })
  const tools = items.filter(t => t.kind === 'tool')
  assert.deepEqual(tools.map(t => [t.callId, t.done, t.cancelled]), [
    ['completed', true, false], ['interrupted', true, true], ['late', true, false],
    ['future', false, undefined], ['message-only', false, undefined]
  ])
  assert.equal(tools[1].readOnly, undefined)
  assert.equal(tools[2].stdout, 'done')
  assert.equal(tools[3].hostId, 42)
})
const command = (command, pending = true, hostId = 1) => ({
  type: 'ToolCall', data: { callId: 'r', toolName: 'exec_command', command, hostId, pending, readOnly: !pending }
})
const receipt = (changes = {}) => ({
  type: 'ToolResult', data: { callId: 'r', ok: true, exitCode: 0, stdout: 'old output', ...changes }
})
const declaration = command => ({
  role: 'assistant', toolCallsJson: JSON.stringify([
    { id: 'r', function: { name: 'exec_command', arguments: { command, hostId: 1 } } }
  ])
})
const success = { role: 'tool', toolCallId: 'r', content: '退出码：0' }
const cards = (events, messages = []) => transcript({ messages, events }).filter(t => t.kind === 'tool')

test('a reused ID starts a fresh card, merging only its pending and decision events', () => {
  const events = [command('first'), command('first', false), receipt(), command('second')]
  const [first, second] = cards(events)
  assert.equal(first.command, 'first')
  assert.equal(first.stdout, 'old output')
  assert(first.ok && first.readOnly)
  assert.equal(second.command, 'second')
  assert(!second.done && !second.ok && !second.stdout)
  assert.equal(second.readOnly, undefined)
  const failed = receipt({ ok: false, exitCode: 1, stdout: '', stderr: 'failed' })
  const results = cards([...events, command('second', false), failed])
  assert.deepEqual(results.map(t => [t.command, t.ok, t.exitCode, t.readOnly]), [
    ['first', true, 0, true], ['second', false, 1, true]
  ])
  assert.equal(results[1].stderr, 'failed')
  assert.equal(cards([command('same'), receipt(), command('same')]).length, 2)
  assert.equal(cards([command('same'), command('same', false, 2)]).length, 2)
})

test('withoutCall and stray receipts cannot rewrite a completed call', () => {
  const ignored = receipt({ withoutCall: true, ok: false, stdout: 'unrelated' })
  const [old, current] = cards([command('old'), receipt(), ignored, receipt({ ok: false }),
    command('current'), ignored])
  assert(old.ok && old.stdout === 'old output')
  assert(!current.done && !current.ok)
})

test('message receipts follow occurrences, with event failure or cancellation taking precedence', () => {
  const messages = [declaration('first'), success, declaration('second'), success]
  const firstOnly = cards([], messages.slice(0, 3))
  assert.deepEqual(firstOnly.map(t => t.ok), [true, false])
  for (const end of [{ type: 'Failed', data: {} }, { type: 'Cancelled', data: {} },
    receipt({ ok: false, exitCode: 2, stdout: '', errorMessage: '执行失败' })]) {
    const pair = cards([command('first'), receipt(), command('second'), end], messages)
    assert.deepEqual(pair.map(t => [t.command, t.done, t.ok]), [['first', true, true], ['second', true, false]])
    assert.equal(pair[1].stdout, '')
    assert.equal(!!pair[1].cancelled, end.type === 'Cancelled')
  }
})

test('truncated and ambiguous histories cannot attribute old success to a new command', () => {
  const partial = cards([command('second')], [declaration('first'), success, declaration('second')])
  assert.deepEqual(partial.map(t => [t.command, t.ok]), [['first', true], ['second', false]])
  const ambiguous = cards([command('first'), { type: 'Cancelled', data: {} }, command('second'), receipt()])
  assert.equal(ambiguous.length, 2)
  assert(ambiguous.every(t => !t.ok && !t.stdout))
  const delayed = cards([command('first'), { type: 'Cancelled', data: {} }, command('first', false), receipt()])
  assert.equal(delayed.length, 1)
  assert(delayed[0].ok && delayed[0].readOnly && !delayed[0].cancelled)
})

test('repeated ambiguous receipts never become successes or block a distinct tool name', () => {
  const events = []
  for (let i = 0; i < 20; i++) {
    events.push(command('task-' + i), { type: 'Cancelled', data: {} }, receipt())
  }
  events.push({ type: 'ToolCall', data: { callId: 'r', toolName: 'metrics' } },
    receipt({ toolName: 'metrics', stdout: 'fresh' }))
  const tools = cards([{ ...command('initial') }, { type: 'Cancelled', data: {} }, ...events])
  assert.equal(tools.length, 22)
  assert(tools.slice(0, -1).every(t => t.cancelled && !t.ok && !t.stdout))
  assert.equal(tools.at(-1).stdout, 'fresh')
})

test('cancellation text wins over an apparent zero exit code', () => {
  const cancelled = { ...success, content: '任务已停止，退出码：0' }
  const [tool] = cards([command('first')], [declaration('first'), cancelled])
  assert(tool.cancelled && !tool.ok)
  const [eventTool] = cards([command('first'), receipt({ errorMessage: '命令已取消' })])
  assert(eventTool.cancelled && !eventTool.ok)
})

test('a late decision and named receipt find the cancelled call behind a different tool', () => {
  const tools = cards([
    command('A'), { type: 'Cancelled', data: {} },
    { type: 'ToolCall', data: { callId: 'r', toolName: 'metrics', pending: true } },
    command('A', false), receipt({ toolName: 'exec_command', auditUnconfirmed: true })
  ])
  assert.equal(tools.length, 2)
  assert.equal(tools[0].command, 'A')
  assert(tools[0].ok && tools[0].readOnly && !tools[0].cancelled && tools[0].auditUnconfirmed)
  assert.equal(tools[1].name, 'metrics')
  assert(!tools[1].done && !tools[1].ok && !tools[1].readOnly && !tools[1].auditUnconfirmed)
})

test('a decision with two matching pending calls cannot identify either one', () => {
  const tools = cards([
    command('A'), { type: 'Cancelled', data: {} }, command('A'), command('A', false),
    receipt({ toolName: 'exec_command' })
  ])
  assert.equal(tools.length, 2)
  assert(tools.every(t => t.readOnly === undefined && !t.ok))
})

test('a legacy readOnly decision without a pending flag finds only the compatible call', () => {
  const tools = cards([
    command('A'), { type: 'Cancelled', data: {} },
    { type: 'ToolCall', data: { callId: 'r', toolName: 'metrics' } },
    { type: 'ToolCall', data: { callId: 'r', toolName: 'exec_command', readOnly: false } },
    receipt({ toolName: 'exec_command' })
  ])
  assert.deepEqual(tools.map(t => [t.name, t.ok, t.readOnly]), [
    ['exec_command', true, false], ['metrics', false, false]
  ])
})

test('one non-coercible command cannot discard a valid call with the same ID', () => {
  const bad = { id: 'r', function: { arguments: { command: { toString: null } } } }
  const valid = JSON.parse(declaration('valid').toolCallsJson)[0]
  for (const items of [[bad, valid], [valid, bad]]) {
    const messages = [{ role: 'assistant', toolCallsJson: JSON.stringify(items) }, success]
    const tools = cards([], messages)
    assert.deepEqual(tools.map(t => [t.command, t.ok]), [['valid', true]])
  }
  const tools = cards([command({ toString: null }), command('valid'), receipt()])
  assert.deepEqual(tools.map(t => [t.command, t.ok]), [['valid', true]])
})

test('audit state belongs only to the corresponding actual receipt', () => {
  const tools = cards([
    command('first'), receipt({ auditUnconfirmed: true }),
    receipt({ withoutCall: true, auditUnconfirmed: false }),
    command('second'), receipt({ auditUnconfirmed: false }),
    command('third'), receipt({ withoutCall: true, auditUnconfirmed: true })
  ])
  assert.deepEqual(tools.map(t => t.auditUnconfirmed), [true, false, undefined])
  assert.equal(tools[2].done, false)
})

test('damaged arguments do not hide valid calls and their outputs in the same message', () => {
  const items = transcript({
    messages: [
      { role: 'assistant', toolCallsJson: JSON.stringify([
        { id: 'bad', function: { arguments: '{' } },
        { id: 'valid', function: { name: 'metrics', arguments: '{"hostId":7}' } }
      ]) },
      { role: 'tool', toolCallId: 'valid', content: '退出码：0' },
      { role: 'assistant', content: '已核对' }
    ]
  })
  assert.deepEqual(items.map(t => t.kind), ['tool', 'ai'])
  assert.equal(items[0].callId, 'valid')
  assert.equal(items[0].hostId, 7)
  assert.equal(items[0].ok, true)
})
test('report boundaries keep events in order and still link choices to the matching report', () => {
  const items = transcript({
    messages: [
      { role: 'assistant', content: '正在分析' },
      { role: 'assistant', content: '```genui\n{"type":"choice","options":["确认","稍后"]}\n```' }
    ],
    events: [
      { type: 'MemoryUsed', data: { count: 1 } },
      { type: 'Report', data: { reportId: 41, options: ['确认', '稍后'] } },
      { type: 'Failed', data: { message: '连接失败' } },
      { type: 'Report', data: { reportId: 42 } },
      { type: 'Cancelled', data: {} }
    ]
  })
  assert.deepEqual(items.map(t => t.kind), ['ai', 'ai', 'memory-used', 'report', 'error', 'report', 'sys'])
  assert.equal(items[1].text, '')
  assert.equal(items[3].reportId, 41)
  assert.equal(items[5].reportId, 42)
})
test('legacy unordered events keep ID boundaries and suppress duplicate IDs', () => {
  const items = restoreSessionHistory([], [
    { id: 4, type: 'ToolCall', data: { callId: 'future' } },
    { id: 1, type: 'ToolCall', data: { callId: 'before' } },
    { id: 2, type: 'Cancelled', data: {} },
    { id: 2, type: 'Cancelled', data: {} },
    { id: 3, type: 'Report', data: {} }
  ])
  assert.deepEqual(items.map(t => t.kind), ['tool', 'sys', 'report', 'tool'])
  assert.equal(items[0].cancelled, true)
  assert.equal(items[3].done, false)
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

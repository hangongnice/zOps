import { describe, expect, it } from 'vitest'
import { restoreSessionHistory, type StoredEvent } from './sessionHistory'
describe('会话恢复', () => {
  it('批次内损坏的参数不吞掉前后两条正常命令及回执', () => {
    const calls = ['first','broken','last'].map(id => ({id, function: {
      name:'exec_command', arguments:id==='broken' ? '{' : JSON.stringify({command:id}),
    }}))
    calls.splice(1, 0, {id:'invalid',function:{name:'exec_command',arguments:'{"command":{"toString":null}}'}})
    const rows = restoreSessionHistory([
      {role:'assistant', toolCallsJson: JSON.stringify(calls)},
      {role:'tool', toolCallId:'first', content:'退出码：0'},
      {role:'tool', toolCallId:'last', content:'退出码：1'},
    ])
    expect(rows.filter(r=>r.kind==='tool')).toMatchObject([
      {command:'first', exitCode:0, ok:true}, {command:'last', exitCode:1, ok:false},
    ])
  })
  it('联查回放保留每台主机的状态，部分失败不会显示为全部成功', () => {
    const rows = [{hostId:2,name:'节点甲',status:'ok',detail:'空间充足'},{hostId:3,name:'节点乙',status:'failed',detail:'连接超时'}]
    const result=restoreSessionHistory([],[
      {id:1,type:'ToolCall',data:{callId:'lib',toolName:'library_script',readOnly:true}},
      {id:2,type:'ToolResult',data:{callId:'lib',toolName:'library_script',ok:false,hostOutcomes:rows}},
    ])
    expect(result.find(m => m.kind === 'tool')).toMatchObject({ok:false,hostOutcomes:rows})
  })
  it('回看会话保留具体引用的经验编号与版本', () => {
    const restored = restoreSessionHistory([], [{ id: 12, type: 'MemoryReferenced',
      data: { memories: [{ id: 4, title: 'Nginx 配置挂载', revision: 2 }] } }])
    expect(restored).toContainEqual({ kind: 'memory-referenced', memories: [{ id: 4, title: 'Nginx 配置挂载', revision: 2 }] })
  })
  const text = '---REPORT---\n严重度: high\n根因: nginx failed\n修复命令: systemctl restart nginx\n复查命令: curl -fsS localhost\n复查标准: 返回 healthy\n---END---'
  const events: StoredEvent[] = [
    { id: 1, type: 'PanelPlan', data: {roles: ['system'], reason: '诊断'} },
    { id: 2, type: 'ExpertOpinion', data: {role: '系统专家', text: '发现错误', ok: true} },
    { id: 3, type: 'ToolCall', data: {callId: 'a', toolName: 'exec_command', command: 'systemctl status nginx', hostId: 7} },
    { id: 4, type: 'ToolResult', data: {callId: 'a', exitCode: 3, stdout: 'failed', stderr: 'details', ok: false} },
    { id: 5, type: 'Report', data: {rootCause: 'nginx failed', fixCommand: 'systemctl restart nginx', fixExecuted: false} },
  ]
  it('恢复真实工具输出、专家意见及修复状态，不重复生成工具卡', () => {
    const messages = [
      {role: 'user', content: 'nginx 不可用'},
      {role: 'assistant', toolCallsJson: JSON.stringify([{id: 'a', function: {name: 'exec_command', arguments: '{"command":"systemctl status nginx","hostId":7}'}}])},
      {role: 'tool', toolCallId: 'a', content: '退出码：3\n标准输出：\nfailed'},
      {role: 'assistant', content: text},
    ]
    const restored = restoreSessionHistory(messages, events, [{reportId: 5, stage: 'VERIFY_OK', message: '复查成功',
      fix: {exitCode: 0, stdout: 'done'}, verify: {exitCode: 0, stdout: 'healthy'}}])
    const tools = restored.filter(m => m.kind === 'tool')
    expect(tools).toHaveLength(1)
    expect(tools[0]).toMatchObject({stdout: 'failed', stderr: 'details', hostId: 7, exitCode: 3})
    expect(restored.find(m => m.kind === 'expert')).toMatchObject({text: '发现错误'})
    expect(restored.some(m => (m as { kind: string }).kind === 'plan')).toBe(false)
    expect(restored.find(m => m.kind === 'report')).toMatchObject({reportId: 5, fixExecuted: true,
      report: {verify: 'curl -fsS localhost', verifyExpected: '返回 healthy'}})
    expect(JSON.stringify(restored)).toContain('healthy')
  })
  it('旧结论无服务端标识，不能伪造为可执行任务', () => {
    const report = restoreSessionHistory([{role: 'assistant', content: text}]).find(m => m.kind === 'report')
    expect(report).toMatchObject({reportId: undefined, fixExecuted: false})
  })
  it('回看材料会话时，回复中的报告示例保留为正文', () => {
    expect(restoreSessionHistory([{role: 'assistant', content: text}], [], [], true)).toEqual([{kind: 'ai', text}])
  })
  it('保留 AI 本轮参考的记忆数量', () => {
    const restored = restoreSessionHistory([], [{ id: 1, type: 'MemoryUsed', data: { count: 2 } }])
    expect(restored).toEqual([{ kind: 'memory-used', count: 2 }])
  })
  it('transcript 未写入时仍从落库事件恢复结论和执行状态', () => {
    const restored = restoreSessionHistory([{role: 'user', content: '检查服务'}], events,
      [{reportId: 5, stage: 'UNKNOWN', message: '结果待核对'}])
    expect(restored[0]).toMatchObject({kind: 'me'})
    expect(restored.find(m => m.kind === 'report')).toMatchObject({reportId: 5, fixExecuted: true,
      fixOutcome: {stage: 'unknown'}})
  })
  it('优先使用事件的真实主机，补齐 transcript 未保存的默认主机', () => {
    const restored = restoreSessionHistory([{role: 'assistant', toolCallsJson: JSON.stringify([
      {id: 'a', function: {name: 'exec_command', arguments: '{"command":"systemctl status nginx"}'}}
    ])}], events)
    expect(restored.find(m => m.kind === 'tool')).toMatchObject({hostId: 7})
  })

})

it('停止事件在历史中保留，并区分停止前未完成和停止后新发起的命令', () => {
  const events: StoredEvent[] = [
    { id: 1, type: 'ToolCall', data: { callId: 'old', toolName: 'exec_command', command: 'journalctl' } },
    { id: 2, type: 'Cancelled', data: { message: '已停止' } },
    { id: 3, type: 'ToolCall', data: { callId: 'new', toolName: 'exec_command', command: 'df -h' } },
  ]
  const restored = restoreSessionHistory([], events)
  expect(restored.find(m => m.kind === 'tool' && m.callId === 'old')).toMatchObject({ done: true, cancelled: true })
  expect(restored.find(m => m.kind === 'tool' && m.callId === 'new')).toMatchObject({ done: false })
  expect(restored.filter(m => m.kind === 'sys')).toEqual([{ kind: 'sys', text: '已停止' }])
})
it('明确未执行的回执已结案，不抢下一轮同号命令的结果', () => {
  const call = {callId:'repeat',toolName:'exec_command'}
  const tools = restoreSessionHistory([], [
    {id:1,type:'ToolCall',data:call},
    {id:2,type:'ToolResult',data:{...call,ok:false,errorMessage:'任务已停止，此工具未执行。'}},
    {id:3,type:'ToolCall',data:call},
    {id:4,type:'ToolResult',data:{...call,ok:true,exitCode:0,stdout:'new',auditUnconfirmed:true}},
    {id:4,type:'ToolResult',data:{...call,ok:true,exitCode:0,stdout:'new',auditUnconfirmed:true}},
  ]).filter(m=>m.kind==='tool')
  expect(tools).toMatchObject([{cancelled:true,ok:false,exitCode:null,auditUnconfirmed:false},
    {done:true,ok:true,exitCode:0,stdout:'new',auditUnconfirmed:true}])
})

it('中止时还没有回执的工具仍可以接收唯一的迟到结果', () => {
  const tools = restoreSessionHistory([], [
    {id:1,type:'ToolCall',data:{callId:'late'}},
    {id:2,type:'Cancelled',data:{}},
    {id:3,type:'ToolResult',data:{callId:'late',ok:true,exitCode:0}},
  ]).filter(m=>m.kind==='tool')
  expect(tools).toMatchObject([{done:true,ok:true,cancelled:false,unconfirmed:false}])
})

it('历史结论跟随对应交互正文，已回复的方案不再出现在末尾让用户重选', () => {
  const card = '```genui\n' + JSON.stringify({ type: 'choice', options: [
    { label: '观察', desc: '记录增量' }, { label: '核对内核', desc: '检查已知问题' },
  ] }) + '\n```'
  const restored = restoreSessionHistory([
    { role: 'user', content: '检查服务器' }, { role: 'assistant', content: '正常说明\n' + card },
    { role: 'user', content: '核对内核' }, { role: 'assistant', content: '继续检查已知问题' },
  ], [{ id: 20, type: 'Report', data: { severity: 'medium', rootCause: '内核异常', options: ['观察', '核对内核'] } }])
  const index = restored.findIndex(m => m.kind === 'report')
  expect(index).toBeLessThan(restored.findIndex(m => m.kind === 'me' && m.text === '核对内核'))
  expect(restored[index]).toMatchObject({ reportId: 20, report: { selectedOption: '核对内核', optionDescriptions: { 观察: '记录增量' } } })
  expect(restored.filter(m => m.kind === 'ai').some(m => m.text.includes('```genui'))).toBe(false)
})

it('失败只结束当时未确认的调用，迟到的真实回执可纠正状态', () => {
  const events: StoredEvent[] = [
    { id: 1, type: 'ToolCall', data: { callId: 'a' } },
    { id: 2, type: 'Failed', data: {} },
    { id: 3, type: 'ToolCall', data: { callId: 'b' } },
  ]
  const tools = () => restoreSessionHistory([], events).filter(m => m.kind === 'tool')
  expect(tools()[0]).toMatchObject({ done: true, unconfirmed: true })
  expect(tools()[1]).toMatchObject({ done: false })
  events.push({ id: 4, type: 'ToolResult', data: { callId: 'a', ok: true, exitCode: 0, auditUnconfirmed: true } })
  expect(tools()[0]).toMatchObject({ done: true, ok: true, unconfirmed: false, auditUnconfirmed: true })
})

it('相同 ID 的两轮调用按各自的消息和事件恢复，不把旧成功带给新命令', () => {
  const declaration = (command: string) => ({ role: 'assistant', toolCallsJson: JSON.stringify([
    { id: 'x', function: { name: 'exec_command', arguments: { command } } },
  ]) })
  const messages = [declaration('first'), { role: 'tool', toolCallId: 'x', content: '退出码：0' },
    { role: 'user', content: '下一轮' }, declaration('second')]
  const call = { callId: 'x', command: 'first', toolName: 'exec_command', pending: true }
  const events: StoredEvent[] = [
    { id: 1, type: 'ToolCall', data: call },
    { id: 2, type: 'ToolCall', data: { ...call, pending: false, readOnly: true } },
    { id: 3, type: 'ToolResult', data: { callId: 'x', exitCode: 0, ok: true, stdout: 'old' } },
    { id: 4, type: 'ToolCall', data: { ...call, command: 'second' } },
    { id: 5, type: 'Failed', data: {} },
  ]
  const cards = (rows: typeof messages, log: StoredEvent[]) =>
    restoreSessionHistory(rows, log).filter(m => m.kind === 'tool')
  expect(cards(messages, [])).toMatchObject([{ exitCode: 0 }, { done: false }])
  for (const rows of [[], messages]) {
    expect(cards(rows, events)).toMatchObject([{ command: 'first', ok: true, stdout: 'old' },
      { command: 'second', unconfirmed: true, stdout: '' }])
    const late = { id: 6, type: 'ToolResult', data: { callId: 'x', exitCode: 1, ok: false } }
    expect(cards(rows, [...events, late])).toMatchObject([{ exitCode: 0 }, { exitCode: 1, unconfirmed: false }])
  }
})

it('两个同名同 ID 调用均无回执时不猜测迟到成功归属', () => {
  const call = { callId: 'x', toolName: 'exec_command', command: 'check' }
  const events = [
    { id: 1, type: 'ToolCall', data: call }, { id: 2, type: 'Failed', data: {} },
    { id: 3, type: 'ToolCall', data: call },
    { id: 4, type: 'ToolResult', data: { callId: 'x', ok: true, exitCode: 0 } },
  ]
  expect(restoreSessionHistory([], events).filter(m => m.kind === 'tool'))
    .toMatchObject([{ unconfirmed: true }, { unconfirmed: true }])
})

it('只剩消息记录时，两次同 ID 的未完成调用也不能认领无轮次的成功回执', () => {
  const call = { role: 'assistant', toolCallsJson: JSON.stringify([{ id: 'x', function: { name: 'exec_command' } }]) }
  const messages = [call, { role: 'user', content: '再次检查' }, { ...call },
    { role: 'tool', toolCallId: 'x', content: '退出码：0' }]
  expect(restoreSessionHistory(messages).filter(m => m.kind === 'tool'))
    .toMatchObject([{ unconfirmed: true, ok: false }, { unconfirmed: true, ok: false }])
})

it('重复事件按事件编号去重，同一命令在第二轮重新执行仍产生独立回执', () => {
  const call = { callId: 'x', command: 'check', toolName: 'exec_command' }
  const first = { id: 1, type: 'ToolCall', data: call }
  const success = { id: 2, type: 'ToolResult', data: { callId: 'x', ok: true, exitCode: 0 } }
  const events = [first, success, { ...first, id: 3 }, first, success,
    { id: 4, type: 'ToolResult', data: { callId: 'x', ok: false, exitCode: 1 } }]
  expect(restoreSessionHistory([], events).filter(m => m.kind === 'tool'))
    .toMatchObject([{ ok: true, exitCode: 0 }, { ok: false, exitCode: 1 }])
})

it('历史中没有开始事件的跳过结果不能认领先前失败的同号调用', () => {
  const data = { callId: 'x', toolName: 'exec_command' }
  const events = [
    { id: 1, type: 'ToolCall', data: { ...data, command: 'check' } },
    { id: 2, type: 'Failed', data: {} },
    { id: 3, type: 'ToolResult', data: { ...data, withoutCall: true, ok: false, errorMessage: '已跳过' } },
  ]
  expect(restoreSessionHistory([], events).filter(m => m.kind === 'tool'))
    .toMatchObject([{ command: 'check', unconfirmed: true, exitCode: null }])
})

it('同号事件乱序重放时只展示一份结论及对应处置，保留事件顺序和输入', () => {
  const report = { id: 4, type: 'Report', data: { rootCause: '过载', fixCommand: '无' } }
  const events = [
    report,
    { id: 3, type: 'ToolResult', data: { callId: 'a', ok: true, exitCode: 0, auditUnconfirmed: true } },
    { id: 1, type: 'MemoryUsed', data: { count: 1 } },
    { id: 2, type: 'ToolCall', data: { callId: 'a', command: 'check' } },
    report,
  ]
  const rows = restoreSessionHistory([], events, [{ reportId: 4, stage: 'VERIFY_OK', message: '已复核' }])
  expect(rows.map(m => m.kind)).toEqual(['memory-used', 'tool', 'report'])
  expect(rows[1]).toMatchObject({ ok: true, auditUnconfirmed: true })
  expect(rows[2]).toMatchObject({ reportId: 4, fixExecuted: true })
  expect(events.map(e => e.id)).toEqual([4, 3, 1, 2, 4])
})

it('失败后补到护栏判定和真实回执时仍只恢复同一条命令', () => {
  const call = { callId: 'late', toolName: 'exec_command', command: 'check', hostId: 7 }
  const tools = restoreSessionHistory([], [
    { id: 1, type: 'ToolCall', data: { ...call, pending: true } },
    { id: 2, type: 'Failed', data: {} },
    { id: 3, type: 'ToolCall', data: { ...call, pending: false, readOnly: true } },
    { id: 4, type: 'ToolResult', data: { ...call, ok: false, exitCode: 2, auditUnconfirmed: true } },
  ]).filter(m => m.kind === 'tool')
  expect(tools).toMatchObject([{ readOnly: true, exitCode: 2, unconfirmed: false, auditUnconfirmed: true }])
})

it('截断后仅合并双向唯一的调用，缺主机号不跨主机认领成功', () => {
  const declaration = { role: 'assistant', toolCallsJson: JSON.stringify([
    { id: 'x', function: { name: 'exec_command', arguments: { command: 'check' } } },
  ]) }
  const a = { callId: 'x', toolName: 'exec_command', command: 'check' }
  const tools = restoreSessionHistory([declaration], [
    { id: 1, type: 'ToolCall', data: { ...a, hostId: 1 } },
    { id: 2, type: 'ToolResult', data: { ...a, exitCode: 0, ok: true } },
    { id: 3, type: 'ToolCall', data: { ...a, hostId: 2 } },
  ]).filter(m => m.kind === 'tool')
  expect(tools).toMatchObject([{ done: false }, { hostId: 1, ok: true }, { hostId: 2, done: false }])
})

it('正文报告与交互选项交替出现时每份报告只认领一次，重复摘要按顺序匹配', () => {
  const data = { rootCause: '慢', fixCommand: '无', options: ['检查磁盘', '继续观察'] }
  const card = '```genui\n' + JSON.stringify({ type: 'choice', options: data.options }) + '\n```'
  const text = '---REPORT---\n根因: 慢\n修复命令: 无\n---END---'
  const out = restoreSessionHistory([
    { role: 'assistant', content: card }, { role: 'user', content: '检查磁盘' },
    { role: 'assistant', content: text }, { role: 'assistant', content: text },
  ], [7, 8, 9].map(id => ({ id, type: 'Report', data })))
  const reports = out.filter(m => m.kind === 'report')
  expect(reports.map(m => m.reportId)).toEqual([7, 8, 9])
  expect(reports[0].report.selectedOption).toBe('检查磁盘')
})

it('取消后隔着同号的另一工具补发命令判定和具名回执，只更新原命令', () => {
  const a = { callId: 'x', toolName: 'exec_command', command: 'check', hostId: 7 }
  const b = { callId: 'x', toolName: 'list_hosts', command: 'list' }
  const tools = restoreSessionHistory([], [
    { id: 1, type: 'ToolCall', data: { ...a, pending: true } },
    { id: 2, type: 'Cancelled', data: {} },
    { id: 3, type: 'ToolCall', data: b },
    { id: 4, type: 'ToolCall', data: { ...a, pending: false, readOnly: true } },
    { id: 5, type: 'ToolResult', data: { ...a, ok: true, exitCode: 0, stdout: 'A', auditUnconfirmed: true } },
  ]).filter(m => m.kind === 'tool')
  expect(tools).toMatchObject([
    { name: a.toolName, readOnly: true, ok: true, stdout: 'A', cancelled: false, unconfirmed: false, auditUnconfirmed: true },
    { name: b.toolName, done: false, ok: false, stdout: '' },
  ])
})

it('同号同命令有两份待确认记录时不把迟到判定归给最近一张', () => {
  const call = { callId: 'x', toolName: 'exec_command', command: 'check', pending: true }
  const tools = restoreSessionHistory([], [
    { id: 1, type: 'ToolCall', data: call }, { id: 2, type: 'Failed', data: {} },
    { id: 3, type: 'ToolCall', data: call },
    { id: 4, type: 'ToolCall', data: { ...call, pending: false, readOnly: true } },
    { id: 5, type: 'ToolResult', data: { ...call, ok: true, exitCode: 0 } },
  ]).filter(m => m.kind === 'tool')
  expect(tools).toHaveLength(2)
  expect(tools.every(t => t.readOnly == null && t.unconfirmed && !t.ok)).toBe(true)
})

it('已拿到护栏判定的旧调用不参与下一次判定的匹配', () => {
  const data = { callId: 'x', toolName: 'exec_command', command: 'check', pending: true }
  const tools = restoreSessionHistory([], [
    { id: 1, type: 'ToolCall', data },
    { id: 2, type: 'ToolCall', data: { ...data, pending: false, readOnly: true } },
    { id: 3, type: 'ToolCall', data: { ...data, command: 'other' } },
    { id: 4, type: 'ToolCall', data },
    { id: 5, type: 'ToolCall', data: { ...data, pending: false, readOnly: false } },
  ]).filter(m => m.kind === 'tool')
  expect(tools.map(tool => tool.readOnly)).toEqual([true, undefined, false])
})

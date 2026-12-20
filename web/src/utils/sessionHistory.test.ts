import { describe, expect, it } from 'vitest'
import { restoreSessionHistory, type StoredEvent } from './sessionHistory'
describe('会话恢复', () => {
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

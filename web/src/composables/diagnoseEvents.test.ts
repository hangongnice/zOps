import { expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { reactive } from 'vue'
import DiagnoseToolCard from '@/components/diagnose/DiagnoseToolCard.vue'
import { applyCancelled, applyFailed, applyToolCall, applyToolResult, type DiagnoseEventCtx } from './diagnoseEvents'
import { toolOutcome, type Msg, type ToolMsg } from './diagnoseTypes'

it('停止回执不再等待结果，下一轮同号命令独占退出码与审计标记', () => {
  const first: ToolMsg = {id:'1', kind:'tool', callId:'same', name:'exec_command', command:'first',
    purpose:'', done:false, ok:false, exitCode:null, execMs:0, stdout:'', stderr:'', errorMessage:''}
  const second = {...first, id:'2', command:'second'}
  const messages = [first]
  const ctx = {msgs:{value:messages},admitTool:()=>true,scrollToBottom:vi.fn()} as unknown as DiagnoseEventCtx
  const receipt = {callId:'same',toolName:first.name,exitCode:0,ok:true,durationMs:4,stdout:'second result',
    stderr:'',errorMessage:null,auditUnconfirmed:true}
  applyToolResult(ctx,{...receipt,exitCode:null,ok:false,stdout:'',errorMessage:'任务已停止，此工具未执行。',auditUnconfirmed:false})
  messages.push(second)
  applyToolResult(ctx,receipt)
  applyToolResult(ctx,receipt)
  expect(first).toMatchObject({done:true,cancelled:true,exitCode:null,stdout:'',auditUnconfirmed:false})
  expect(second).toMatchObject({done:true,ok:true,exitCode:0,stdout:'second result',auditUnconfirmed:true})
})

it.each([0, 1])('失败结束等待，保留已完成调用，迟到退出码 %i 和审计状态独立显示', async code => {
  const tool = reactive<ToolMsg>({ id: '1', kind: 'tool', callId: 'a', name: 'exec_command',
    command: 'check', purpose: '', done: false, ok: false, exitCode: null, execMs: 0,
    stdout: '', stderr: '', errorMessage: '' })
  const previous = { ...tool, id: '0', callId: 'b', done: true, ok: true, exitCode: 0 }
  const ctx = { msgs: { value: [previous, tool] }, admitTool: () => true, running: { value: true },
    approval: { reset: vi.fn() }, pushFromStream: vi.fn(), scrollToBottom: vi.fn() } as unknown as DiagnoseEventCtx
  const card = mount(DiagnoseToolCard, { props: { tool } })
  expect(card.text()).toContain('执行中')
  applyFailed(ctx, { message: '中断' })
  await card.vm.$nextTick()
  expect(ctx.running.value).toBe(false)
  expect(ctx.approval.reset).toHaveBeenCalledOnce()
  expect(toolOutcome(previous)).toBe('success')
  expect(toolOutcome(tool)).toBe('unknown')
  expect(card.text()).toContain('结果待核对')
  expect(card.find('.pulse').exists()).toBe(false)
  applyToolResult(ctx, { callId: 'a', toolName: tool.name, exitCode: code, ok: code === 0, durationMs: 15,
    stdout: 'output', stderr: '', errorMessage: null, auditUnconfirmed: true })
  await card.vm.$nextTick()
  expect(toolOutcome(tool)).toBe(code === 0 ? 'success' : 'failed')
  expect(card.text()).toContain(code === 0 ? '执行完成' : '执行失败')
  expect(card.text()).toContain('审计未确认')
  card.unmount()
})

it('历史数组切换后不沿用旧同号索引，补发只能更新当前唯一未确认卡', () => {
  const make = (id: string): ToolMsg => ({ id, kind: 'tool', callId: 'same', name: 'exec_command',
    command: 'check', purpose: '', done: false, ok: false, exitCode: null, execMs: 0,
    stdout: '', stderr: '', errorMessage: '' })
  const old = make('old')
  const next = make('new')
  const ctx = { msgs: { value: [old] }, admitTool: () => true, scrollToBottom: vi.fn() } as unknown as DiagnoseEventCtx
  const result = { callId: 'same', toolName: 'exec_command', exitCode: 0, ok: true, durationMs: 1,
    stdout: 'ok', stderr: '', errorMessage: null }
  applyToolResult(ctx, { ...result, toolName: 'another' })
  ctx.msgs.value = [next]
  applyToolResult(ctx, result)
  expect(next).toMatchObject({ done: true, ok: true, stdout: 'ok' })
  expect(old).toMatchObject({ done: false, stdout: '' })
  const fresh = make('fresh')
  ctx.msgs.value.splice(0, 1, fresh)
  applyToolResult(ctx, { ...result, auditUnconfirmed: true })
  expect(fresh).toMatchObject({ done: true, auditUnconfirmed: true })
})

it.each(['same', 'queued', 'next', 'ambiguous'])('迟到判定遵守用户轮次，隔着同号另一工具仍能认领唯一命令：%s', turn => {
  const messages: Msg[] = []
  const ctx = {
    msgs: { value: messages }, subagents: { value: [] }, running: { value: true },
    approval: { reset: vi.fn() }, pushFromStream: vi.fn(), scrollToBottom: vi.fn(), admitTool: () => true,
    push: (m: ToolMsg) => messages.push({ ...m, id: String(messages.length) }),
    findTool: (id: string) => messages.slice().reverse().find(m => m.kind === 'tool' && m.callId === id),
  } as unknown as DiagnoseEventCtx
  const call = { callId: 'x', toolName: 'exec_command', command: 'check', hostId: 7, purpose: '', pending: true, readOnly: false }
  applyToolCall(ctx, call)
  applyCancelled(ctx, { message: '已停止' })
  if (turn === 'queued' || turn === 'next') {
    messages.push({ kind: 'me', text: '继续', queued: turn === 'queued', id: 'me' })
  }
  applyToolCall(ctx, { ...call, toolName: 'list_hosts', command: 'list', pending: false })
  if (turn === 'ambiguous') applyToolCall(ctx, call)
  applyToolCall(ctx, { ...call, pending: false, readOnly: true })
  const ignored = { ...call, ok: false, exitCode: null, durationMs: 0, stdout: '', stderr: '', errorMessage: '未执行' }
  applyToolResult(ctx, { ...ignored, withoutCall: true })
  applyToolResult({ ...ctx, admitTool: () => false }, ignored)
  expect(messages[0]).toMatchObject({ cancelled: true, unconfirmed: true })
  applyToolResult(ctx, { ...call, ok: true, exitCode: 0, durationMs: 1, stdout: 'A', stderr: '',
    errorMessage: null, auditUnconfirmed: true })
  const cards = messages.filter(m => m.kind === 'tool')
  expect(cards[1]).toMatchObject({ name: 'list_hosts', done: false, ok: false, stdout: '' })
  if (turn === 'next' || turn === 'ambiguous') {
    expect(cards).toHaveLength(3)
    if (turn === 'ambiguous') expect(cards[2].readOnly).toBeUndefined()
    expect(cards[0].readOnly).toBeUndefined()
    expect(cards.every(t => !t.ok)).toBe(true)
  } else {
    expect(cards).toHaveLength(2)
    expect(cards[0]).toMatchObject({ readOnly: true, ok: true, stdout: 'A', cancelled: false, auditUnconfirmed: true })
  }
})

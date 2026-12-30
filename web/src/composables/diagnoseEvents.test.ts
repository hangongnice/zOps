import { expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { reactive } from 'vue'
import DiagnoseToolCard from '@/components/diagnose/DiagnoseToolCard.vue'
import { applyFailed, applyToolResult, type DiagnoseEventCtx } from './diagnoseEvents'
import { toolOutcome, type ToolMsg } from './diagnoseTypes'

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

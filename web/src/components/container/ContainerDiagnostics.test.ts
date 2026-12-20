import { describe, expect, it, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ContainerDiagnostics from './ContainerDiagnostics.vue'
const api = vi.hoisted(() => ({diagnostic:vi.fn(),raw:vi.fn()}))
vi.mock('@/api/container', () => ({getContainerDiagnostics:api.diagnostic, getContainerRawOutput:api.raw}))
beforeEach(() => { vi.resetAllMocks() })
describe('Docker 连接诊断与原始输出', () => {
  it('将诊断分项呈现，点击前不读取原始清单；切主机后迟到的原文无效',async()=>{
    api.diagnostic.mockResolvedValue({code:0,data:{text:'@@WHO\nops\n@@INFO\nname=alpha'}})
    let finish!:(v:unknown)=>void;api.raw.mockReturnValueOnce(new Promise(r=>{finish=r}))
    const w=mount(ContainerDiagnostics,{props:{hostId:1,hostName:'甲'}})
    await flushPromises()
    expect(w.get('dl').text()).toContain('SSH 身份ops')
    expect(api.raw).not.toHaveBeenCalled()
    await w.findAll('button').find(b=>b.text()==='读取原始输出')!.trigger('click')
    expect(api.raw).toHaveBeenCalledWith(1)
    await w.setProps({hostId:2,hostName:'乙'})
    finish({code:0,data:{text:'甲的原始输出'}});await flushPromises()
    expect(w.text()).not.toContain('甲的原始输出');expect(api.diagnostic).toHaveBeenLastCalledWith(2)
    w.unmount()
  })
  it('失败的接口不伪装成诊断数据，仍然可单独查看原始输出',async()=>{
    api.diagnostic.mockResolvedValue({code:502,message:'主机断线'})
    api.raw.mockResolvedValue({code:0,data:{text:'@@PS\nfixture'}})
    const w=mount(ContainerDiagnostics,{props:{hostId:1,hostName:'甲'}})
    await flushPromises();expect(w.get('[role=alert]').text()).toContain('主机断线')
    await w.findAll('button').find(b=>b.text()==='读取原始输出')!.trigger('click');await flushPromises()
    expect(w.get('pre').text()).toContain('fixture');w.unmount()
  })
})

import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
const api=vi.hoisted(()=>({ load:vi.fn(), save:vi.fn(), error:vi.fn(), success:vi.fn() }))
vi.mock('@/api/terminal',()=>({getBlockedCommandSettings:api.load,saveBlockedCommands:api.save}))
vi.mock('@/plugins/element-plus',()=>({ElMessage:{error:api.error,success:api.success}}))
import TerminalBlocklistSetting from './TerminalBlocklistSetting.vue'
beforeEach(()=>vi.resetAllMocks())
describe('受控命令拦截配置',()=>{
  it('无编辑能力时不展示共享写入口',async()=>{
    api.load.mockResolvedValue({code:0,data:{canEdit:false,items:['restricted']}})
    const w=mount(TerminalBlocklistSetting);await flushPromises()
    expect(w.find('textarea').exists()).toBe(false)
    expect(w.find('form').exists()).toBe(false);w.unmount()
  })
  it('读取失败时关闭写入口，重试通过后才允许保存',async()=>{
    api.load.mockRejectedValueOnce(new Error('网络错误')).mockResolvedValueOnce({code:0,data:{canEdit:true,items:['old']}})
    api.save.mockResolvedValue({code:0,data:['old','new']})
    const w=mount(TerminalBlocklistSetting);await flushPromises()
    expect(w.get('[role="alert"]').text()).toContain('网络错误')
    expect(w.find('textarea').exists()).toBe(false)
    await w.get('button').trigger('click');await flushPromises()
    expect(w.get('textarea').element.value).toBe('old')
    expect(w.text()).toContain('交互终端不适用')
    await w.get('textarea').setValue('old\nnew')
    await w.get('form').trigger('submit');await flushPromises()
    expect(api.save).toHaveBeenCalledWith(['old','new']);w.unmount()
  })
})

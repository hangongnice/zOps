import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import AlertPushSettings from './AlertPushSettings.vue'

const api = vi.hoisted(() => ({ get: vi.fn(), save: vi.fn() }))
vi.mock('@/api/alertPush', () => ({ getAlertPush:api.get, saveAlertPush:api.save }))
vi.mock('@/stores/auth', () => ({useAuthStore:()=>({username:'operator'})}))

const initial = () => ({channels:[
  {id:'f', provider:'feishu', enabled:true, configured:true, supported:true, recipients:['peer-1','peer-2']},
  {id:'q', provider:'qq', enabled:true, configured:true, supported:false, recipients:['peer-1'], reason:'QQ 不支持主动推送'},
],routes:[],deliveries:[]})
function mountPage() { return mount(AlertPushSettings,{global:{stubs:{RouterLink:{template:'<a><slot/></a>'}}}}) }
beforeEach(() => { vi.resetAllMocks(); api.get.mockResolvedValue({code:0,data:initial()}) })
it('保存精确的等级与接收人组合；未勾选的接收人和 QQ 不被加入',async()=>{
  const w=mountPage(); await flushPromises()
  expect(w.text()).toContain('QQ 不支持主动推送')
  expect(w.findAll('input[type=checkbox]')).toHaveLength(2)
  await w.get('[aria-label="P0 飞书 peer-1"]').setValue(true)
  await w.findAll('nav button')[2]!.trigger('click')
  await w.get('[aria-label="P2 飞书 peer-2"]').setValue(true)
  api.save.mockImplementation(async routes=>({code:0,data:{...initial(),routes}}))
  await w.get('footer button').trigger('click'); await flushPromises()
  expect(api.save).toHaveBeenCalledExactlyOnceWith([{priority:'P0',channelId:'f',recipient:'peer-1'},{priority:'P2',channelId:'f',recipient:'peer-2'}])
  expect(w.text()).toContain('推送设置已保存')
  w.unmount()
})
it('刷新回执保留未保存的勾选，请求失败后可重试且排队不显示已送达',async()=>{
  const w=mountPage(); await flushPromises()
  await w.get('[aria-label="P0 飞书 peer-1"]').setValue(true)
  api.get.mockResolvedValueOnce({code:0,data:{...initial(),deliveries:[{id:1,alertId:3,priority:'P0',provider:'feishu',recipient:'peer-1',status:'QUEUED',updatedAt:'2026-11-23T12:00:00'}]}})
  await w.get('.receipt-panel header button').trigger('click');await flushPromises()
  expect(w.get('.receipt-panel article').text()).toContain('已排队')
  expect(w.get('[aria-label="P0 飞书 peer-1"]').element).toHaveProperty('checked',true)
  api.save.mockRejectedValueOnce(new Error('目标已变更'))
  await w.get('footer button').trigger('click');await flushPromises()
  expect(w.get('[role=alert]').text()).toContain('目标已变更')
  expect(w.get('footer button').attributes('disabled')).toBeUndefined()
  w.unmount()
})

import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import GatewaySettings from './GatewaySettings.vue'
import WeixinGatewayBinding from './WeixinGatewayBinding.vue'

const mocks = vi.hoisted(() => ({
  listChannels:vi.fn(),recentGatewayDeliveries:vi.fn(),saveChannel:vi.fn(),unlinkChannel:vi.fn(),
  createBindingQr:vi.fn(),checkBindingQr:vi.fn(),submitBindingPin:vi.fn(),confirm:vi.fn(),
}))
vi.mock('@/api/messageGateway',()=>mocks)
vi.mock('@/stores/auth',()=>({useAuthStore:()=>({username:'owner',session:'test-session'})}))
vi.mock('@/plugins/element-plus',()=>({ElMessageBox:{confirm:mocks.confirm}}))
const view={id:'stub-channel',provider:'feishu',appId:'app-one',enabled:true,configured:true,allowedSender:'ou_demo',status:'待接收消息'}
beforeEach(()=>{
  vi.clearAllMocks()
  mocks.listChannels.mockResolvedValue({code:0,data:[view]})
  mocks.saveChannel.mockResolvedValue({code:0})
  mocks.createBindingQr.mockResolvedValue({code:0,data:{ticket:'test-qr',qrUrl:'weixin://fixture/本地绑定',status:'wait'}})
})
afterEach(()=>vi.useRealTimers())

it('可以按渠道与接收人核对投递状态，回执读取失败可原地重试',async()=>{
  mocks.recentGatewayDeliveries.mockResolvedValueOnce({code:503,message:'读取记录失败'})
    .mockResolvedValueOnce({code:0,data:[{id:1,provider:'feishu',recipient:'ou_test',category:'schedule',eventKey:'task-run',
      state:'UNKNOWN',reason:'等待核对',attempts:1,updatedAt:1000}]})
  const w=mount(GatewaySettings);await flushPromises()
  await w.findAll('button').find(b=>b.text()==='刷新记录')!.trigger('click');await flushPromises()
  expect(w.text()).toContain('读取记录失败')
  await w.findAll('button').find(b=>b.text()==='刷新记录')!.trigger('click');await flushPromises()
  expect(w.text()).toContain('结果未知')
  expect(w.text()).toContain('ou_test')
  expect(w.text()).toContain('task-run')
  w.unmount()
})

it('进入设置不申请二维码，保存同一应用沿用服务端密钥，回调保持当前站点',async()=>{
  const w=mount(GatewaySettings);await flushPromises()
  expect(mocks.createBindingQr).not.toHaveBeenCalled()
  await w.findAll('nav button')[1]!.trigger('click')
  const fields=w.findAll('form input[type=password]')
  expect(fields.map(i=>(i.element as HTMLInputElement).value)).toEqual(['','',''])
  expect((w.get('input[readonly]').element as HTMLInputElement).value).toBe(location.origin+'/api/gateway-events/feishu/stub-channel')
  await w.get('form').trigger('submit');await flushPromises()
  expect(mocks.saveChannel).toHaveBeenCalledWith('feishu',expect.objectContaining({appId:'app-one',secret:'',allowedSender:'ou_demo'}))
  await w.get('form label input').setValue('new-app')
  await w.get('form').trigger('submit');await flushPromises()
  expect(mocks.saveChannel).toHaveBeenCalledTimes(1)
  w.unmount()
})

it('扫码图在本地生成，切换渠道中止待处理轮询，迟到成功不影响另一个渠道',async()=>{
  vi.useFakeTimers()
  let resolve!: (v:unknown)=>void
  mocks.checkBindingQr.mockImplementation(()=>new Promise(done=>{resolve=done}))
  const w=mount(GatewaySettings);await flushPromises()
  await w.getComponent(WeixinGatewayBinding).get('button').trigger('click');await flushPromises()
  expect(w.get('img').attributes('src')).toMatch(/^data:image\/gif;base64,/)
  await vi.advanceTimersByTimeAsync(1800)
  const signal=mocks.checkBindingQr.mock.calls[0]![1] as AbortSignal
  await w.findAll('nav button')[2]!.trigger('click');expect(signal.aborted).toBe(true)
  resolve({code:0,data:{ticket:'test-qr',status:'confirmed'}});await flushPromises()
  expect(mocks.listChannels).toHaveBeenCalledTimes(1);expect(w.text()).not.toContain('微信账号已绑定')
  w.unmount()
})

it('等待手机验证码时暂停轮询，仅主动提交后报告绑定',async()=>{
  vi.useFakeTimers()
  mocks.checkBindingQr.mockResolvedValue({code:0,data:{ticket:'test-qr',status:'need_pin'}})
  mocks.submitBindingPin.mockResolvedValue({code:0,data:{ticket:'test-qr',status:'confirmed'}})
  const w=mount(WeixinGatewayBinding)
  await w.get('button').trigger('click');await flushPromises()
  await vi.advanceTimersByTimeAsync(20000);expect(mocks.checkBindingQr).toHaveBeenCalledTimes(1)
  await w.get('input').setValue('123456');await w.get('form').trigger('submit');await flushPromises()
  expect(mocks.submitBindingPin).toHaveBeenCalledWith('test-qr','123456',expect.any(AbortSignal))
  expect(w.emitted('bound')).toHaveLength(1);expect(w.find('img').exists()).toBe(false)
  w.unmount()
})

it('飞书切换为 WebSocket 长连接后隐藏回调地址和校验密钥，并支持保存主动推送订阅',async()=>{
  const w=mount(GatewaySettings);await flushPromises()
  await w.findAll('nav button')[1]!.trigger('click')
  await w.get('button[data-transport="websocket"]').trigger('click')
  expect(w.findAll('form input[type=password]')).toHaveLength(1)
  expect(w.find('input[readonly]').exists()).toBe(false)
  const checks = w.findAll('.gw-notify input[type=checkbox]')
  await checks[1]!.trigger('change')
  await checks[3]!.trigger('change')
  await w.get('form').trigger('submit');await flushPromises()
  expect(mocks.saveChannel).toHaveBeenCalledWith('feishu',expect.objectContaining({
    appId:'app-one',
    transportMode:'websocket',
    notifyEvents:'alert,inspection,approval',
  }))
  w.unmount()
})

it('重复点选当前渠道保留输入，切换渠道清空私有字段，切回时使用已存状态',async()=>{
  const w=mount(GatewaySettings);await flushPromises()
  await w.get('[data-channel=feishu]').trigger('click')
  const field=w.get<HTMLInputElement>('.gw-credentials input[type=password]')
  await field.setValue('fixture-typed')
  await w.get('[data-channel=feishu]').trigger('click')
  expect(field.element.value).toBe('fixture-typed')
  await w.get('[data-channel=qq]').trigger('click')
  expect(w.get<HTMLInputElement>('.gw-credentials input[type=password]').element.value).toBe('')
  expect(w.text()).toContain('C2C_MESSAGE_CREATE')
  expect(w.find('.gw-notify').exists()).toBe(false)
  await w.get('[data-channel=feishu]').trigger('click')
  expect(w.get<HTMLInputElement>('.gw-credentials input[type=password]').element.value).toBe('')
  expect(mocks.saveChannel).not.toHaveBeenCalled()
  w.unmount()
})

it('长连接不提交已隐藏的事件凭据，人数限制按去重结果执行',async()=>{
  const w=mount(GatewaySettings);await flushPromises()
  await w.get('[data-channel=feishu]').trigger('click')
  const privateFields=w.findAll('.gw-credentials input[type=password]')
  await privateFields[1]!.setValue('fixture-token')
  await privateFields[2]!.setValue('fixture-encrypt')
  await w.get('[data-transport=websocket]').trigger('click')
  await w.get('textarea').setValue(Array.from({length:31},(_,i)=>'u'+i).join(','))
  expect(w.get('.gw-allow small').text()).toContain('31 / 30')
  await w.get('form').trigger('submit')
  expect(mocks.saveChannel).not.toHaveBeenCalled()
  await w.get('textarea').setValue('user1,user1，user2')
  expect(w.get('.gw-allow small').text()).toContain('2 / 30')
  await w.get('form').trigger('submit')
  expect(mocks.saveChannel).toHaveBeenCalledWith('feishu',expect.objectContaining({
    transportMode:'websocket', verification:'', encryptKey:''
  }))
  w.unmount()
})

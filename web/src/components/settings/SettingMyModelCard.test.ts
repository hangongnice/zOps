import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import type { LlmConfig } from '@/api/llm'
import { useSettingsLlm } from '@/composables/useSettingsLlm'
import SettingMyModelCard from './SettingMyModelCard.vue'

const api = vi.hoisted(() => ({
  get:vi.fn(), save:vi.fn(), models:vi.fn(), test:vi.fn(), clear:vi.fn(), reset:vi.fn(), resetProvider:vi.fn(), import:vi.fn(),
  search:vi.fn(), searchKey:vi.fn(), confirm:vi.fn(), error:vi.fn(), warning:vi.fn(), info:vi.fn(), success:vi.fn(),
}))
vi.mock('@/api/llm', () => ({
  getMyLlmConfig:api.get, updateMyLlmConfig:api.save, listMyLlmModels:api.models, testMyLlm:api.test,
  clearMyLlmKey:api.clear, resetMyLlm:api.reset, resetMyLlmProvider:api.resetProvider, importMyLlmFromGlobal:api.import,
  setMyWebSearch:api.search, saveMyWebSearchKey:api.searchKey,
}))
vi.mock('@/plugins/element-plus', () => ({
  ElMessage:{error:api.error,warning:api.warning,info:api.info,success:api.success}, ElMessageBox:{confirm:api.confirm},
}))

function snapshot(provider='minimax', model='M1'): LlmConfig {
  const entry = { model,customBaseUrl:'',hasKey:true,maskedKey:'sk-***',contextWindow:131072,effort:'high' }
  return { provider,model,customBaseUrl:'',contextWindow:131072,contextWindows:{},effort:'high',efforts:{},
    hasKey:true,keySource:'user',maskedKey:'sk-***',webSearchSupported:true,webSearchEnabled:true,webSearchRawEnabled:true,webSearchMasterEnabled:true,webSearchMaskedKey:'sk-***',
    providers:['minimax','custom'].map(id => ({id,displayName:id==='custom'?'自定义':'MiniMax',baseUrl:'',usable:id!=='custom',note:''})),
    saved:{},savedByUser:{ provider,saved:{minimax:entry,custom:{...entry,model:'other',customBaseUrl:'https://example.test/v1',contextWindow:262144,effort:'medium'}} },
    userConfigured:true,
  }
}
function card(llm: ReturnType<typeof useSettingsLlm>) {
  return mount(SettingMyModelCard, {props:{llm,isAdmin:false},global:{stubs:{ElSwitch:true}}})
}
async function selectCustom(w: ReturnType<typeof card>) {
  await w.get('#model-provider').trigger('click')
  await flushPromises()
  const option = document.querySelector<HTMLElement>('.vendor-picker [data-provider="custom"]')!
  expect(option.textContent).toContain('自定义')
  expect(option.textContent).toContain('已存密钥')
  option.click()
  await flushPromises()
}

beforeEach(() => {
  vi.resetAllMocks()
  api.get.mockResolvedValue({code:0,data:snapshot()})
  api.models.mockResolvedValue({code:0,data:{ok:true,models:['M1']}})
  api.test.mockResolvedValue({code:0,data:{ok:true,stage:'chat',chatProbe:true,currentModelAvailable:true,count:1,durationMs:12}})
  api.confirm.mockResolvedValue('ok')
})
describe('模型连接工作台', () => {
  it('初始只给出当前模型，主动查询后可快捷选择且不会提前切换生效模型', async () => {
    const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
    await llm.loadMyModels(true)
    const w=card(llm)
    expect(api.models).not.toHaveBeenCalled()
    expect(w.find('#my-model-options').exists()).toBe(false)
    expect(w.find('.model-chip').exists()).toBe(false)
    expect(w.find('.draft-state').exists()).toBe(false)
    const longName = 'vendor/' + 'long-model-name-'.repeat(9)
    const models = ['M1',longName,...Array.from({length:93},(_,i)=>'model-'+i)]
    let release!: (r:unknown)=>void
    api.models.mockReturnValueOnce(new Promise(resolve=>{release=resolve}))
    await w.get('.input-actions > button').trigger('click')
    expect(w.get('.input-actions > button').attributes('disabled')).toBeDefined()
    await w.get('.input-actions > button').trigger('click')
    expect(api.models).toHaveBeenCalledOnce()
    release({code:0,data:{ok:true,models}}); await flushPromises()
    await w.get('.model-toggle').trigger('click')
    expect(w.findAll('[role=option]').map(b=>b.text())).toEqual(models)
    await w.get('#model-id').setValue('MODEL-92')
    expect(w.findAll('[role=option]').map(b=>b.text())).toEqual(['model-92'])
    await w.get('#model-id').trigger('keydown',{key:'ArrowDown'})
    await w.get('#model-id').trigger('keydown',{key:'Enter'})
    expect(llm.myLlmForm.model).toBe('model-92')
    await w.get('#model-id').trigger('click')
    expect(w.findAll('[role=option]')).toHaveLength(95)
    await w.get('#model-option-1').trigger('click')
    expect(w.find('#my-model-options').exists()).toBe(false)
    expect(llm.myLlmForm.model).toBe(longName)
    expect(w.get('.active-connection h2').text()).toBe('M1')
    expect(w.get('.draft-state').text()).toContain('未保存')
    expect(w.get('#model-test-hint').text()).toContain('消耗额度')
    expect(w.get('.connect-actions button[type=button]').attributes('disabled')).toBeDefined()
    await w.get('#model-id').setValue('M1')
    expect(w.find('.draft-state').exists()).toBe(false)
    expect(api.save).not.toHaveBeenCalled()
    w.unmount()
  })
  it('高级参数摘要随预设变化，测试只使用已保存的配置', async () => {
    const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
    const w=card(llm)
    await w.get('.presets button:last-child').trigger('click')
    await w.get('.effort input[value=max]').setValue()
    expect(w.get('.summary-meta').text()).toContain('上下文 自动')
    expect(w.get('.summary-meta').text()).toContain('推理强度 最高')
    expect(w.get('#model-test-hint').text()).toContain('已保存的参数')
    expect(w.get('.connect-actions button[type=button]').attributes('disabled')).toBeUndefined()
    expect(w.get('.active-connection h2').text()).toBe('M1')
    w.unmount()
  })
  it('联网检索独立保存密钥，保留主表单草稿与计费说明', async () => {
    const cfg=snapshot()
    cfg.webSearchSupported=false; cfg.webSearchEnabled=false; cfg.webSearchMaskedKey=''
    api.get.mockResolvedValueOnce({code:0,data:cfg})
    api.searchKey.mockResolvedValueOnce({code:0,data:snapshot()})
    const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
    const w=card(llm)
    await w.get('#model-id').setValue('draft')
    expect(w.get('#model-search-key').attributes('type')).toBe('password')
    await w.get('#model-search-key').setValue('fixture-search-key')
    await w.get('#web-search form').trigger('submit'); await flushPromises()
    expect(api.searchKey).toHaveBeenCalledExactlyOnceWith('fixture-search-key')
    expect(api.save).not.toHaveBeenCalled()
    expect(w.get('#web-search-billing').text()).toContain('个人 DeepSeek 账号计费')
    expect(w.get('.search-key-box').text()).toContain('sk-***')
    expect(w.text()).not.toContain('fixture-search-key')
    expect(llm.myWebSearchKey).toBe('')
    expect(llm.myLlmForm.model).toBe('draft')
    expect(w.get('.active-connection h2').text()).toBe('M1')
    w.unmount()
  })
  it('模型厂商只保留一个选择入口，未连接时折叠检索配置', async () => {
    const cfg=snapshot();cfg.hasKey=false;cfg.webSearchSupported=false
    api.get.mockResolvedValue({code:0,data:cfg})
    const llm=useSettingsLlm(vi.fn());await llm.loadMyLlm()
    const w=card(llm)
    expect(w.find('[aria-label="快速选择模型厂商"]').exists()).toBe(false)
    expect(w.find('#model-provider').exists()).toBe(true)
    expect(w.get('#web-search').element.tagName).toBe('DETAILS')
    expect(w.get('#web-search').attributes('open')).toBeUndefined()
    w.unmount()
  })
  it('切厂商仍显示生效连接，未保存前禁止测试及跨厂商清除密钥', async () => {
    const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
    const w=card(llm)
    await selectCustom(w)
    await w.get('#model-window').setValue('131072')
    await w.get('#model-key').setValue('fixture-secret')
    expect(w.get('.active-connection').text()).toContain('M1')
    expect(w.get('.connect-actions button[type=button]').attributes('disabled')).toBeDefined()
    expect(w.find('.text-button.danger').exists()).toBe(false)
    await llm.doClearMyKey(); await llm.doTestMyLlm()
    expect(api.clear).not.toHaveBeenCalled();expect(api.test).not.toHaveBeenCalled()
    api.save.mockResolvedValue({code:0,data:snapshot('custom','other')})
    await w.get('.connection-form').trigger('submit'); await flushPromises()
    expect(api.save).toHaveBeenCalledWith(expect.objectContaining({provider:'custom',contextWindow:131072,apiKey:'fixture-secret'}))
    expect((w.get('#model-key').element as HTMLInputElement).value).toBe('')
    expect(w.text()).not.toContain('fixture-secret')
    await w.get('.connect-actions button[type=button]').trigger('click');await flushPromises()
    expect(api.test).toHaveBeenCalledOnce()
    expect(w.get('.test-result').text()).toContain('测试通过')
    w.unmount()
  })
  it('查询模型失败可重试，实际使用免费模型时显示其真实用量与身份', async () => {
    const llm=useSettingsLlm(vi.fn()); api.get.mockResolvedValueOnce({code:403,message:'配置访问失败'})
    await llm.loadMyLlm(); const w=card(llm)
    expect(w.get('[role=alert]').text()).toContain('配置访问失败')
    const next=snapshot(); next.keySource='free'
    next.freeModel={usingFree:true,provider:'minimax',model:'free-123',available:true,dailyRequests:15,todayRequests:4,dailyTokens:800,todayTokens:20,ratePerMinute:3}
    api.get.mockResolvedValueOnce({code:0,data:next})
    await w.get('[role=alert] button').trigger('click');await flushPromises()
    await llm.loadMyModels(true)
    expect(w.get('.source-info').text()).toContain('free-123')
    expect(w.get('.active-connection').text()).not.toContain('sk-***')
    expect(w.text()).not.toContain('已读取平台免费模型列表')
    expect(api.models).not.toHaveBeenCalled()
    expect(w.get('.quota').text()).toContain('11');expect(w.get('.quota').text()).toContain('780')
    expect(w.get('#web-search').attributes('tabindex')).toBe('-1')
    w.unmount()
  })
  it('厂商更改前发起的慢测试不会挂到新表单', async () => {
    const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
    let done!:(r:unknown)=>void
    api.test.mockImplementationOnce(()=>new Promise(resolve=>{done=resolve}))
    const pending=llm.doTestMyLlm()
    llm.myLlmForm.provider='custom';llm.onMyProviderChange()
    done({code:0,data:{ok:true,models:['stale']}});await pending
    expect(llm.myLlmTest).toBeNull();expect(llm.myModels).not.toContain('stale')
  })
  it('按用户确认的厂商清除密钥', async () => {
    const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
    api.clear.mockResolvedValue({code:0,data:clearedMiniMax()})
    await llm.doClearMyKey()
    expect(api.confirm.mock.calls[0]![0]).toContain('MiniMax')
    expect(api.clear).toHaveBeenCalledWith('minimax')
  })

  /** MiniMax 已被单独清空、当前厂商退回部署默认 deepseek（没 Key）的快照 */
  function clearedMiniMax(): LlmConfig {
    const next=snapshot('deepseek','')
    next.hasKey=false;next.maskedKey='';next.keySource='none'
    next.savedByUser!.provider=''
    next.savedByUser!.saved.minimax={model:'',customBaseUrl:'',hasKey:false,maskedKey:'',contextWindow:0,effort:''}
    return next
  }
  it('配置管理按厂商逐条列出：只清当前厂商 MiniMax，表单里别的厂商未保存输入保留', async () => {
    const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
    const w=card(llm)
    const rows=w.findAll('.saved-providers li')
    expect(rows.map(r=>r.text())).toEqual([expect.stringContaining('MiniMax'),expect.stringContaining('自定义')])
    expect(rows[0]!.text()).toContain('当前使用');expect(rows[0]!.text()).toContain('M1')
    expect(w.get('.maintenance-body > p').text()).toContain('所有')
    // 切到自定义厂商并输入尚未保存的模型名（MiniMax 仍是当前生效厂商）
    await selectCustom(w)
    await w.get('#model-id').setValue('draft-model')
    api.resetProvider.mockResolvedValue({code:0,data:clearedMiniMax()})
    await w.findAll('.saved-providers li')[0]!.get('button').trigger('click'); await flushPromises()
    expect(api.resetProvider).toHaveBeenCalledOnce();expect(api.resetProvider).toHaveBeenCalledWith('minimax')
    expect(api.reset).not.toHaveBeenCalled()
    expect(api.confirm.mock.calls[0]![0]).toContain('MiniMax')
    expect(api.confirm.mock.calls[0]![0]).toContain('其它厂商不受影响')
    expect(api.confirm.mock.calls[0]![0]).toContain('当前使用的厂商')
    expect(llm.myLlmForm.provider).toBe('custom')
    expect((w.get('#model-id').element as HTMLInputElement).value).toBe('draft-model')
    expect(w.findAll('.saved-providers li').length).toBe(1)
    expect(w.get('.saved-providers').text()).toContain('自定义')
    expect(w.get('.active-connection').text()).toContain('缺少可用凭据')
    expect(api.success).toHaveBeenCalledWith('MiniMax 配置已清空')
    w.unmount()
  })
  it('清的不是当前厂商：确认框不提退回默认，当前生效连接与表单输入都不变', async () => {
    const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
    const w=card(llm)
    await w.get('#model-id').setValue('draft-model')
    const next=snapshot(); next.savedByUser!.saved.custom={model:'',customBaseUrl:'',hasKey:false,maskedKey:'',contextWindow:0,effort:''}
    api.resetProvider.mockResolvedValue({code:0,data:next})
    await w.findAll('.saved-providers li')[1]!.get('button').trigger('click'); await flushPromises()
    expect(api.resetProvider).toHaveBeenCalledWith('custom')
    expect(api.confirm.mock.calls[0]![0]).toContain('自定义')
    expect(api.confirm.mock.calls[0]![0]).not.toContain('当前使用的厂商')
    expect(llm.myLlmForm.provider).toBe('minimax')
    expect((w.get('#model-id').element as HTMLInputElement).value).toBe('draft-model')
    expect(w.get('.active-connection').text()).toContain('M1')
    expect(w.findAll('.saved-providers li').length).toBe(1)
    expect(w.get('.saved-providers').text()).toContain('MiniMax')
    w.unmount()
  })
  it('清空的正是表单正在编辑的厂商：确认框提醒退回默认厂商，表单按新快照回填；整体清空改为「全部清空」', async () => {
    const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
    const w=card(llm)
    await w.get('#model-id').setValue('draft-model')
    api.resetProvider.mockResolvedValue({code:0,data:clearedMiniMax()})
    await w.findAll('.saved-providers li')[0]!.get('button').trigger('click'); await flushPromises()
    expect(api.resetProvider).toHaveBeenCalledWith('minimax')
    expect(api.confirm.mock.calls[0]![0]).toContain('当前使用的厂商')
    expect((w.get('#model-id').element as HTMLInputElement).value).toBe('')
    // 用户没有自己的「当前厂商」时，表单回落到厂商列表的第一项（当前生效的仍是部署默认 deepseek）
    expect(llm.myLlmForm.provider).toBe('minimax')
    expect(llm.myLlm?.provider).toBe('deepseek')
    expect(w.get('.saved-providers').text()).not.toContain('MiniMax')
    api.reset.mockResolvedValue({code:0,data:snapshot()})
    await w.get('.maintenance-acts button').trigger('click'); await flushPromises()
    expect(api.confirm.mock.calls[1]![0]).toContain('全部厂商')
    expect(api.confirm.mock.calls[1]![2]).toEqual(expect.objectContaining({confirmButtonText:'全部清空'}))
    expect(api.reset).toHaveBeenCalledOnce();expect(api.resetProvider).toHaveBeenCalledOnce()
    w.unmount()
  })
})
it('首次输入密钥直接获取，选定模型后只保存一次', async () => {
  const cfg=snapshot()
  cfg.hasKey=false
  cfg.savedByUser={provider:'',saved:{}}
  api.get.mockResolvedValue({code:0,data:cfg})
  api.models.mockResolvedValue({code:0,data:{ok:true,models:['new-model'],contextWindows:{'new-model':65536}}})
  const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
  const w=card(llm)
  expect(w.get('.input-actions > button').attributes('disabled')).toBeDefined()
  await w.get('#model-key').setValue(' fixture-key ')
  await w.get('.input-actions > button').trigger('click'); await flushPromises()
  expect(api.models).toHaveBeenCalledWith({provider:'minimax',apiKey:'fixture-key'})
  expect(api.save).not.toHaveBeenCalled()
  expect(llm.myModels).toEqual([])
  await w.get('#model-id').trigger('click')
  await w.get('#model-option-0').trigger('click')
  expect(llm.myLlmForm.model).toBe('new-model')
  expect(llm.windowOfModel('new-model')).toBe(65536)
  api.save.mockResolvedValue({code:0,data:snapshot('minimax','new-model')})
  await w.get('form').trigger('submit'); await flushPromises()
  expect(api.save).toHaveBeenCalledExactlyOnceWith({provider:'minimax',apiKey:'fixture-key',model:'new-model'})
  w.unmount()
})
it('换厂商后可以使用本人的已存凭据，换地址或密钥丢弃过期列表', async () => {
  const llm=useSettingsLlm(vi.fn()); await llm.loadMyLlm()
  const w=card(llm)
  await selectCustom(w)
  await llm.fetchMyModels()
  expect(api.models).toHaveBeenCalledWith({provider:'custom',customBaseUrl:'https://example.test/v1'})
  expect(llm.formModels).toEqual(['M1'])
  await w.get('#model-url').setValue('https://other.test/v1')
  expect(llm.formModels).toEqual([])
  expect(w.get('.input-actions > button').attributes('disabled')).toBeDefined()
  await w.get('#model-key').setValue('first')
  let finish!: (v:unknown)=>void
  api.models.mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
  const pending=llm.fetchMyModels()
  await w.get('#model-key').setValue('second')
  finish({code:0,data:{ok:true,models:['stale']}})
  await pending
  expect(llm.formModels).toEqual([])
  api.models.mockRejectedValueOnce(new Error('offline'))
  await llm.fetchMyModels()
  expect(llm.myLlmForm.apiKey).toBe('second')
  expect(api.save).not.toHaveBeenCalled()
  w.unmount()
})

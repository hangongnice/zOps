import { flushPromises, shallowMount, type VueWrapper } from '@vue/test-utils'
import { reactive } from 'vue'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import ModelSettingsView from '@/views/agent/ModelSettingsView.vue'
import SettingMyModelCard from '@/components/settings/SettingMyModelCard.vue'
import SettingVoiceCard from '@/components/settings/SettingVoiceCard.vue'
import SettingApprovalModeCard from '@/components/settings/SettingApprovalModeCard.vue'
import SettingSubagentsCard from '@/components/settings/SettingSubagentsCard.vue'
import GatewaySettings from '@/components/settings/GatewaySettings.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
const state = vi.hoisted(() => ({ replace: vi.fn(), load: vi.fn(), models: vi.fn(), approval: vi.fn(), subs: vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => ({ replace: state.replace }), useRoute: () => route }))
vi.mock('@/composables/useSettingsLlm', () => ({ useSettingsLlm: () => llm }))
vi.mock('@/composables/useSettingsApprovalMode', () => ({ useSettingsApprovalMode: () => approval }))
vi.mock('@/composables/useSettingsSubagents', () => ({ useSettingsSubagents: () => subs }))
const route = reactive({ name: 'model-settings', query: { tab: 'model', keep: 'yes' }, hash: '' })
const llm = reactive({ myLlm: null as null | Record<string, unknown>, myLlmLoading: false, myLlmError: '', myModels: [] as string[], loadMyLlm: state.load, loadMyModels: state.models })
const approval = reactive({ modes: [] as string[], reloadMyMode: state.approval })
const subs = reactive({ sub: { enabled: false }, subReady: false, loadSubagents: state.subs })
let page: VueWrapper | undefined
beforeEach(() => {
  vi.resetAllMocks(); route.name = 'model-settings'; route.query = { tab: 'model', keep: 'yes' }; route.hash = ''
  Object.assign(llm, { myLlm: null, myLlmLoading: false, myLlmError: '', myModels: [] })
  approval.modes = []; subs.sub.enabled = false; subs.subReady = false
  for (const fn of [state.load, state.models, state.approval, state.subs]) fn.mockResolvedValue(undefined)
})
afterEach(() => { page?.unmount(); page = undefined })
async function view() { page = shallowMount(ModelSettingsView, { global: { stubs: { ModuleTabs: false, ResourceHeading: false, RouterLink: true } } }); await flushPromises(); return page }
it('默认模型页加载配置，限定个人模型权限并展示全部分类', async () => {
  const w = await view()
  expect(w.get('[aria-label="模型设置"]').text()).toContain('模型设置')
  expect(w.findComponent(SettingMyModelCard).props('isAdmin')).toBe(false)
  expect(w.findComponent(SettingMyModelCard).props('llm')).toBe(llm)
  expect(w.findComponent(ModuleTabs).props('tabs').map((t: { label: string }) => t.label)).toEqual(['模型连接', '语音输入', '审批模式', '子专家', 'AI 消息网关'])
  expect(state.load).toHaveBeenCalledOnce(); expect(state.models).not.toHaveBeenCalled()
})
it('进入后仅加载一次本地模型，切换不自动请求上游目录', async () => {
  await view(); llm.myLlm = { model: 'test' }; await flushPromises()
  expect(state.models).toHaveBeenCalledWith(true)
  route.query.tab = 'voice'; await flushPromises(); route.query.tab = 'model'; await flushPromises()
  expect(state.models).toHaveBeenCalledOnce()
})
it('选择分类保留其它查询参数，选择当前分类不导航', async () => {
  const w = await view()
  await w.findAll('button').find(b => b.text() === '模型连接')!.trigger('click')
  expect(state.replace).not.toHaveBeenCalled()
  await w.findAll('button').find(b => b.text() === '语音输入')!.trigger('click')
  expect(state.replace).toHaveBeenCalledExactlyOnceWith({ name: 'model-settings', query: { keep: 'yes', tab: 'voice' } })
  route.query.tab = 'voice'; await flushPromises()
  expect(w.findComponent(SettingVoiceCard).isVisible()).toBe(true)
  expect(w.findComponent(SettingMyModelCard).attributes('style')).toContain('display: none')
})
it('未知分类回退模型连接', async () => {
  route.query.tab = 'invalid'; const w = await view()
  expect(w.findComponent(ModuleTabs).props('modelValue')).toBe('model')
})
it('语音页传递空配置、加载与错误状态，重试回调重新加载', async () => {
  route.query.tab = 'voice'; llm.myLlmLoading = true; const w = await view()
  const voice = w.findComponent(SettingVoiceCard)
  expect(voice.props('config')).toBeNull(); expect(voice.props('loading')).toBe(true)
  expect(state.load).not.toHaveBeenCalled()
  llm.myLlmLoading = false; llm.myLlmError = '配置加载失败'; await flushPromises()
  expect(voice.props('error')).toBe('配置加载失败')
  state.load.mockClear(); voice.vm.$emit('retry'); await flushPromises()
  expect(state.load).toHaveBeenCalledOnce()
})
it('语音保存事件更新共享配置的语音和搜索字段，保留模型设置', async () => {
  route.query.tab = 'voice'; llm.myLlm = { model: 'original', speechEnabled: false }; const w = await view()
  w.findComponent(SettingVoiceCard).vm.$emit('saved', { model: 'other', speechEnabled: true, speechKeyConfigured: true, webSearchMaskedKey: '***', webSearchSupported: true, webSearchEnabled: true })
  await flushPromises()
  expect(llm.myLlm).toEqual({ model: 'original', speechEnabled: true, speechKeyConfigured: true, webSearchMaskedKey: '***', webSearchSupported: true, webSearchEnabled: true })
})
it('配置尚未加载时忽略语音保存事件', async () => {
  route.query.tab = 'voice'; const w = await view()
  w.findComponent(SettingVoiceCard).vm.$emit('saved', { speechEnabled: true }); await flushPromises()
  expect(llm.myLlm).toBeNull()
})
it('审批分类按需加载，已有模式不重新请求', async () => {
  route.query.tab = 'approval'; const w = await view()
  expect(w.findComponent(SettingApprovalModeCard).isVisible()).toBe(true)
  expect(state.approval).toHaveBeenCalledOnce(); expect(state.load).not.toHaveBeenCalled()
  approval.modes = ['default']; route.query.tab = 'voice'; await flushPromises(); route.query.tab = 'approval'; await flushPromises()
  expect(state.approval).toHaveBeenCalledOnce()
})
it('子专家按需加载，启用后加载目录并传入子组件', async () => {
  route.query.tab = 'subagents'; const w = await view()
  expect(state.subs).toHaveBeenCalledOnce(); expect(state.load).not.toHaveBeenCalled()
  subs.sub.enabled = true; await flushPromises(); expect(state.load).toHaveBeenCalledOnce()
  llm.myLlm = { model: 'test' }; llm.myModels = ['model-a']; await flushPromises()
  expect(state.models).toHaveBeenCalledOnce()
  expect(w.findComponent(SettingSubagentsCard).props('models')).toEqual(['model-a'])
  subs.subReady = true; route.query.tab = 'approval'; await flushPromises(); route.query.tab = 'subagents'; await flushPromises()
  expect(state.subs).toHaveBeenCalledOnce()
})
it('网关只在对应分类挂载且不请求模型配置', async () => {
  route.query.tab = 'gateway'; const w = await view()
  expect(w.findComponent(GatewaySettings).exists()).toBe(true); expect(state.load).not.toHaveBeenCalled()
  route.query.tab = 'voice'; await flushPromises(); expect(w.findComponent(GatewaySettings).exists()).toBe(false)
})



it('桌面竖排选择和窄屏下拉共用路由，保留其他查询参数',async()=>{
  const w=await view()
  expect(w.getComponent(ModuleTabs).props('vertical')).toBe(true)
  const picker=w.get<HTMLSelectElement>('.settings-compact select')
  expect(picker.element.value).toBe('model')
  await picker.setValue('gateway')
  expect(state.replace).toHaveBeenCalledWith({name:'model-settings',query:{tab:'gateway',keep:'yes'}})
  route.query.tab='gateway'
  await flushPromises()
  expect(w.get('.p-tab.is-on').text()).toBe('AI 消息网关')
  expect(picker.element.value).toBe('gateway')
})

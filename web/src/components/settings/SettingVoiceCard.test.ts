import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import { ElInput } from 'element-plus/es/components/input/index'
import type { LlmConfig } from '@/api/llm'
import SettingVoiceCard from './SettingVoiceCard.vue'

const api=vi.hoisted(()=>({configureSpeech:vi.fn()}))
vi.mock('@/api/llm',()=>api)
const config={speechEnabled:false,speechKeyConfigured:false} as LlmConfig
function render() {
  return mount(SettingVoiceCard,{props:{config,loading:false,error:''},global:{stubs:{
    ElInput:{props:['modelValue'],emits:['update:modelValue','input'],template:'<input :value="modelValue" @input="$emit(\'update:modelValue\',$event.target.value);$emit(\'input\')" />'},
  }}})
}
beforeEach(()=>api.configureSpeech.mockReset())
it('启用和换钥在保存时一起提交；失败保留草稿，成功清空输入',async()=>{
  const w=render()
  await w.get('[aria-label="启用语音输入"]').setValue(true)
  expect(w.get('button[type=submit]').attributes('disabled')).toBeDefined()
  await w.get('#speech-key').setValue('synthetic-asr')
  expect(api.configureSpeech).not.toHaveBeenCalled()
  api.configureSpeech.mockResolvedValueOnce({code:400,message:'测试拒绝'}).mockResolvedValueOnce({code:0,data:{...config,speechEnabled:true,speechKeyConfigured:true}})
  await w.get('form').trigger('submit'); await flushPromises()
  expect(w.get('[role=alert]').text()).toContain('测试拒绝')
  expect(w.get<HTMLInputElement>('#speech-key').element.value).toBe('synthetic-asr')
  await w.get('form').trigger('submit'); await flushPromises()
  expect(api.configureSpeech).toHaveBeenLastCalledWith(true,'synthetic-asr')
  expect(w.emitted('saved')).toHaveLength(1)
  expect(w.get<HTMLInputElement>('#speech-key').element.value).toBe('')
  w.unmount()
})
it('沿用已有个人密钥时不回传掩码',async()=>{
  const w=render()
  await w.setProps({config:{...config,speechKeyConfigured:true}})
  await w.get('[aria-label="启用语音输入"]').setValue(true)
  api.configureSpeech.mockResolvedValue({code:0,data:{...config,speechEnabled:true,speechKeyConfigured:true}})
  await w.get('form').trigger('submit');await flushPromises()
  expect(api.configureSpeech).toHaveBeenCalledWith(true,undefined)
  w.unmount()
})
it('开关与换钥仅展示待保存状态，失败信息不显示填入的密钥', async () => {
  const w = render()
  expect(w.get('#speech-key').attributes('type')).toBe('password')
  expect(w.get('#speech-key').attributes('autocomplete')).toBe('new-password')
  expect(w.text()).toContain('已关闭')
  await w.get('[aria-label="启用语音输入"]').setValue(true)
  expect(w.text()).toContain('待开启')
  expect(w.text()).toContain('需先填写个人密钥')
  await w.get('#speech-key').setValue('  synthetic-api-key  ')
  expect(w.text()).toContain('新密钥待保存')
  expect(w.text()).toContain('同步更新联网检索密钥')
  api.configureSpeech.mockResolvedValue({ code: 400, message: '密钥 synthetic-api-key 无效' })
  await w.get('form').trigger('submit')
  await flushPromises()
  expect(api.configureSpeech).toHaveBeenCalledExactlyOnceWith(true, 'synthetic-api-key')
  expect(w.get('[role=alert]').text()).toContain('无效')
  expect(w.text()).not.toContain('synthetic-api-key')
  w.unmount()
})

it('加载期间禁止回车提交，关闭语音时仍允许单独保存检索密钥', async () => {
  const w = render()
  await w.get('#speech-key').setValue('synthetic-search-key')
  await w.setProps({ loading: true })
  await w.get('form').trigger('submit')
  expect(api.configureSpeech).not.toHaveBeenCalled()
  await w.setProps({ loading: false })
  api.configureSpeech.mockResolvedValue({ code: 0, data: { ...config, speechKeyConfigured: true } })
  await w.get('form').trigger('submit')
  await flushPromises()
  expect(api.configureSpeech).toHaveBeenCalledExactlyOnceWith(false, 'synthetic-search-key')
  expect(w.get<HTMLInputElement>('#speech-key').element.value).toBe('')
  expect(w.text()).toContain('语音设置已保存')
  w.unmount()
})

it('只有新填入的密钥可以查看，离开输入区域时恢复遮挡且不丢失草稿', async () => {
  const w = mount(SettingVoiceCard, {
    props: { config: { ...config, speechKeyConfigured: true, webSearchMaskedKey: 'mock-masked-key' }, loading: false, error: '' },
    global: { components: { ElInput } },
  })
  await flushPromises()
  const input = w.get<HTMLInputElement>('#speech-key')
  expect(input.element.value).toBe('')
  expect(w.find('[aria-label="显示新密钥"]').exists()).toBe(false)
  expect(w.text()).not.toContain('mock-masked-key')
  await input.setValue('test-key')
  await w.get('[aria-label="显示新密钥"]').trigger('click')
  expect(input.element.type).toBe('text')
  await input.trigger('focusout')
  expect(input.element.type).toBe('password')
  expect(input.element.value).toBe('test-key')
  expect(api.configureSpeech).not.toHaveBeenCalled()
  w.unmount()
})

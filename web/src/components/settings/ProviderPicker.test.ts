import { afterEach, describe, expect, it } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import ProviderPicker from './ProviderPicker.vue'

const providers = [
  ['deepseek','DeepSeek'], ['openai','OpenAI'], ['gemini','Google Gemini'],
  ['bailian','阿里云百炼'], ['mimo','小米 MiMo'], ['kimi','Kimi'], ['custom','自定义 OpenAI 兼容'],
].map(([id,displayName]) => ({
  id, displayName, saved:id === 'deepseek', unreadable:id === 'kimi', usable:id !== 'custom',
}))
function setup() {
  return mount(ProviderPicker, {attachTo:document.body,
    props:{ providers, modelValue:'openai', activeId:'deepseek', disabled:false }})
}
let picker: ReturnType<typeof setup>
async function open() {
  picker=setup()
  const trigger=picker.get('button')
  ;(trigger.element as HTMLButtonElement).focus()
  await trigger.trigger('click')
  await flushPromises()
  return document.querySelector<HTMLInputElement>('.vendor-picker [role=combobox]')!
}
afterEach(()=>{ picker.unmount();document.body.innerHTML='' })
describe('模型厂商选择器',()=>{
  it.each([['小米','mimo'],['月之暗面','kimi'],['QWEN','bailian'],['谷歌','gemini'],['ChatGPT','openai']])('搜索 %s 只显示对应的厂商',async(q,id)=>{
    const input=await open()
    input.value=q
    input.dispatchEvent(new Event('input',{bubbles:true}))
    await flushPromises()
    const rows=document.querySelectorAll<HTMLElement>('.vendor-picker [role=option]')
    expect(rows).toHaveLength(1)
    expect(rows[0].dataset.provider).toBe(id)
    input.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true}))
    await flushPromises()
    expect(picker.emitted('change')).toEqual(id==='openai'?undefined:[[id]])
    expect(document.activeElement).toBe(picker.get('button').element)
  })
  it('把草稿、活动厂商及已存密钥分开，同时支持 Esc 取消',async()=>{
    const input=await open()
    expect(document.querySelector('[data-provider=deepseek]')?.textContent).toContain('当前使用 · 已存密钥')
    expect(document.querySelector('[data-provider=openai]')?.getAttribute('aria-selected')).toBe('true')
    expect(document.querySelector('[data-provider=kimi]')?.textContent).toContain('密钥无法解密')
    document.querySelectorAll<HTMLButtonElement>('.vendor-picker .p-filters button')[1].click()
    await flushPromises()
    expect(document.querySelectorAll('.vendor-picker [role=option]')).toHaveLength(1)
    input.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}))
    await flushPromises()
    expect(picker.emitted('change')).toBeUndefined()
    expect(document.querySelector('.vendor-picker')).toBeNull()
    expect(document.activeElement).toBe(picker.get('button').element)
  })
  it('只渲染后端下发的平台，禁用或卸载后关闭浮层', async()=>{
    await open()
    await picker.setProps({providers:providers.slice(0,1)})
    expect(document.querySelectorAll('.vendor-picker [role=option]')).toHaveLength(1)
    await picker.setProps({disabled:true})
    expect(document.querySelector('.vendor-picker')).toBeNull()
  })
})

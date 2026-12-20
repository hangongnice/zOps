import { afterEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { nextTick } from 'vue'
import { navSelection, navTarget, menuGroups } from './navigation'
import { ElMessageBox } from '@/plugins/element-plus'
import SwipeConfirm from '@/components/SwipeConfirm.vue'
import ModelPicker from '@/components/ModelPicker.vue'

afterEach(()=>{vi.restoreAllMocks();document.body.innerHTML=''})

describe('消息网关入口',()=>{
  it('使用同一个模型配置页，切换到网关时激活日志与消息',()=>{
    const withModels = menuGroups([{title:'模型',items:[['model-settings','模型设置']]}])
    expect(withModels.find(g=>g.name==='日志与消息')?.items.some(i=>i.key==='message-gateway')).toBe(true)
    expect(navTarget('message-gateway')).toEqual({name:'model-settings',query:{tab:'gateway'}})
    expect(navSelection(navTarget('message-gateway'))).toBe('message-gateway')
    expect(navSelection({name:'model-settings',query:{tab:'approval'}})).toBe('model-settings')
    expect(menuGroups([]).flatMap(g=>g.items).some(i=>i.key==='message-gateway')).toBe(false)
  })
})
describe('注册滑动确认',()=>{
  it('不能点轨道或直接回车提交，键盘到达终点后只触发一次',async()=>{
    const w=mount(SwipeConfirm,{props:{label:'滑动确认'}})
    const knob=w.get('[role=slider]')
    await w.trigger('click')
    await knob.trigger('keydown',{key:'Enter'})
    expect(w.emitted('confirm')).toBeUndefined()
    await knob.trigger('keydown',{key:'End'})
    await knob.trigger('keydown',{key:'Enter'})
    await knob.trigger('keydown',{key:'Enter'})
    expect(w.emitted('confirm')).toHaveLength(1)
    w.unmount()
  })
  it('中途松开和触摸取消都复位，拖到底才完成',async()=>{
    const w=mount(SwipeConfirm,{props:{label:'滑动确认'}})
    const knob=w.get('[role=slider]')
    Object.defineProperty(w.element,'clientWidth',{value:244})
    Object.defineProperty(knob.element,'offsetWidth',{value:36})
    Object.defineProperty(knob.element,'setPointerCapture',{value:vi.fn()})
    for(const type of ['pointerup','pointercancel']){
      await knob.trigger('pointerdown',{button:0,pointerId:3,clientX:20})
      await knob.trigger('pointermove',{pointerId:3,clientX:150})
      await knob.trigger(type,{pointerId:3,clientX:150})
      expect(knob.attributes('aria-valuenow')).toBe('0')
    }
    expect(w.emitted('confirm')).toBeUndefined()
    await knob.trigger('pointerdown',{button:0,pointerId:4,clientX:20})
    await knob.trigger('pointerup',{pointerId:4,clientX:219})
    expect(w.emitted('confirm')).toHaveLength(1)
    w.unmount()
  })
})

describe('操作弹窗',()=>{
  it('清除密钥弹窗保留警告与两个按钮，点击一次即可确认',async()=>{
    const result=ElMessageBox.confirm('清除当前厂商已保存的 API Key？','清除我保存的 Key',{
      type:'warning',confirmButtonText:'确定清除',cancelButtonText:'取消',
    })
    await nextTick();await nextTick()
    const box=document.querySelector<HTMLElement>('.el-message-box')!
    expect(box.textContent).toContain('清除当前厂商已保存的 API Key？')
    expect(box.querySelector('[role=slider]')).toBeNull()
    const buttons=Array.from(box.querySelectorAll<HTMLButtonElement>('.el-message-box__btns button'))
    expect(buttons.map(button=>button.textContent?.trim())).toEqual(['取消','确定清除'])
    expect(buttons[1]!.disabled).toBe(false)
    buttons[1]!.click()
    await expect(result).resolves.toBe('confirm')
  })
  it('重启操作可以直接取消',async()=>{
    const result=ElMessageBox.confirm('验收操作','重启演示服务',{confirmButtonText:'确认重启'})
    await nextTick();await nextTick()
    expect(document.querySelector('.el-message-box [role=slider]')).toBeNull()
    document.querySelector<HTMLButtonElement>('.el-message-box__btns button')!.click()
    await expect(result).rejects.toBe('cancel')
  })
  it('输入弹窗去掉滑块后仍校验输入',async()=>{
    const result=ElMessageBox.prompt('请输入名称','删除主机',{
      inputPattern:/^demo$/,inputErrorMessage:'名称不匹配',
    })
    await nextTick();await nextTick()
    const box=document.querySelector<HTMLElement>('.el-message-box')!
    expect(box.querySelector('[role=slider]')).toBeNull()
    const confirm=box.querySelector<HTMLButtonElement>('.el-message-box__btns button:last-child')!
    confirm.click()
    await nextTick()
    expect(box.textContent).toContain('名称不匹配')
    const input=box.querySelector('input')!
    input.value='demo'
    input.dispatchEvent(new Event('input',{bubbles:true}))
    await nextTick()
    confirm.click()
    await expect(result).resolves.toMatchObject({action:'confirm',value:'demo'})
  })
})
it('思考滑杆沿用模型现有选项，并上报真实档位',async()=>{
  const w=mount(ModelPicker,{attachTo:document.body,props:{model:'local',models:['local'],thinkingIndex:1,
   thinkingOptions:['低','中','高','最高'].map(label=>({value:label,label})),displayMode:'standard'}})
  await w.get('.model-tag').trigger('click')
  await nextTick()
  const slider=document.querySelector<HTMLInputElement>('input[aria-label="思考强度"]')!
  expect(slider.max).toBe('3')
  expect(slider.getAttribute('aria-valuetext')).toBe('中')
  slider.value='3'
  slider.dispatchEvent(new Event('input',{bubbles:true}))
  expect(w.emitted('think')).toEqual([[3]])
  w.unmount()
})

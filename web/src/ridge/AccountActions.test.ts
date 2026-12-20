import {flushPromises, mount} from '@vue/test-utils'
import {createMemoryHistory, createRouter} from 'vue-router'
import {describe,expect,it} from 'vitest'
import AccountActions from './AccountActions.vue'

async function setup(){
 const router=createRouter({history:createMemoryHistory(),routes:[
  {path:'/settings',name:'settings',component:{template:'<div/>'}},
  {path:'/',name:'overview',component:{template:'<div/>'}}
 ]})
 await router.push('/')
 return {router, w:mount(AccountActions,{props:{account:'验收用户'},attachTo:document.body,global:{plugins:[router]}})}
}

describe('账号快捷菜单',()=>{
 it('保留头像直达，键盘可定位菜单首尾，Esc 收起并归还焦点',async()=>{
  const {w}=await setup()
  expect(w.get('.rz-profile').attributes('href')).toBe('/settings?section=account')
  const trigger=w.get('.account-trigger')
  await trigger.trigger('keydown',{key:'ArrowDown'})
  await flushPromises()
  expect(document.activeElement?.textContent).toContain('账号安全')
  await w.get('[role=menu]').trigger('keydown',{key:'End'})
  expect(document.activeElement?.textContent).toContain('退出登录')
  await w.get('[role=menu]').trigger('keydown',{key:'Escape'})
  await flushPromises()
  expect(trigger.attributes('aria-expanded')).toBe('false')
  expect(document.activeElement).toBe(trigger.element)
  expect(w.emitted('logout')).toBeUndefined()
  w.unmount()
 })
 it('外观入口正确跳转，点击外部关闭，不自动退出',async()=>{
  const {w,router}=await setup()
  await w.get('.account-trigger').trigger('click')
  document.body.dispatchEvent(new Event('pointerdown',{bubbles:true}))
  await flushPromises()
  expect(w.find('[role=menu]').exists()).toBe(false)
  await w.get('.account-trigger').trigger('click')
  await w.findAll('[role=menuitem]')[1].trigger('click')
  await flushPromises()
  expect(router.currentRoute.value.query.section).toBe('appearance')
  expect(w.emitted('logout')).toBeUndefined()
  await w.get('.account-trigger').trigger('click')
  await w.get('button[role=menuitem]').trigger('click')
  expect(w.emitted('logout')).toHaveLength(1)
  w.unmount()
 })
})

import { mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import Finder from './Finder.vue'

const navigate = vi.hoisted(() => vi.fn())
vi.mock('vue-router',()=>({useRouter:()=>({push:navigate})}))
vi.mock('@/stores/host',()=>({useHostStore:()=>({
  hosts:[{id:9,name:'service',host:'local.invalid',port:2201},{id:11,name:'cache',host:'local.invalid',port:2202}],
  loading:false,reload:async()=>{}
})}))
afterEach(()=>{vi.clearAllMocks();document.body.innerHTML=''})
it('在截取前一百项前优先匹配完整主机名，同级保留原序', async()=>{
 const items=Array.from({length:101},(_,i)=>({key:'service-'+i,title:'service '+i,icon:'server'}))
 const w=mount(Finder,{attachTo:document.body,props:{items}})
 try {
  const dialog=document.querySelector('dialog')!
  const input=dialog.querySelector('input')!
  input.value='SERVICE'
  input.dispatchEvent(new Event('input',{bubbles:true}))
  await nextTick()
  const rows=dialog.querySelectorAll('[role=option]')
  expect(rows).toHaveLength(100)
  expect(rows[0].textContent).toContain('local.invalid:2201')
  expect(rows[1].textContent).toContain('service 0')
  expect(dialog.querySelector('[role=status]')?.textContent).toContain('102')
  input.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true,isComposing:true}))
  expect(navigate).not.toHaveBeenCalled()
 } finally {w.unmount()}
})
it('区分文件管理和主机条目，同地址主机可按端口检索并用回车打开',async()=>{
 const w=mount(Finder,{attachTo:document.body,props:{items:[{key:'host-exec',icon:'folder-open',title:'文件管理'}]}})
 const dialog=document.querySelector('dialog')!
 Object.defineProperty(dialog,'showModal',{value:()=>dialog.setAttribute('open','')})
 Object.defineProperty(dialog,'close',{value:()=>dialog.removeAttribute('open')})
 await w.get('.rz-search').trigger('click')
 await nextTick()
 const groups=Array.from(dialog.querySelectorAll('.result-section')).map(s=>s.textContent)
 expect(groups.slice(0,2)).toEqual(['工作台','主机'])
 expect(dialog.querySelector('[role="option"] small')?.textContent).toContain('local.invalid:2201')
 const input=dialog.querySelector('input')!
 input.value='2202'
 input.dispatchEvent(new Event('input',{bubbles:true}))
 await nextTick()
 expect(dialog.querySelectorAll('[role="option"]')).toHaveLength(1)
 input.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true}))
 expect(navigate).toHaveBeenCalledWith({name:'host-detail',params:{id:11}})
 w.unmount()
})

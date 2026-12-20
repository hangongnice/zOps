import { afterEach, describe, it, vi, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import MotionSettings from './MotionSettings.vue'
import { animateSurface, cancelSurface, initMotion, MOTION_KEY, useMotion } from './motion'

let dispose: undefined | (()=>void)
function start(reduced:boolean){
  const query = new EventTarget() as EventTarget & {matches:boolean}
  query.matches = reduced
  vi.stubGlobal('matchMedia',()=>query)
  dispose=initMotion()
  return query
}
afterEach(()=>{
  dispose?.()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  localStorage.removeItem(MOTION_KEY)
  delete document.documentElement.dataset.motion
})
describe('动效档位',()=>{
 it.each([null,'system','other'])('无选择或旧设置 %s 时默认舒适，不跟随系统切换',value=>{
   if(value) localStorage.setItem(MOTION_KEY,value)
   const query=start(true)
   expect(useMotion().effective.value).toBe('comfort')
   query.dispatchEvent(new Event('change'))
   expect(document.documentElement.dataset.motion).toBe('comfort')
 })
 it('设置页可切换、预览动效，支持跨标签同步',async()=>{
   start(false)
   const w=mount(MotionSettings)
   const options=w.findAll('.motion-options button')
   expect(options.map(b=>b.text())).toEqual(['舒适','精简'])
   await options[1].trigger('click')
   expect(options[1].attributes('aria-pressed')).toBe('true')
   expect(document.documentElement.dataset.motion).toBe('reduced')
   localStorage.setItem(MOTION_KEY,'comfort')
   window.dispatchEvent(new StorageEvent('storage',{key:MOTION_KEY}))
   expect(document.documentElement.dataset.motion).toBe('comfort')
   await w.get('.motion-stage').trigger('click')
   await options[0].trigger('click')
   expect(localStorage.getItem(MOTION_KEY)).toBe('comfort')
   w.unmount()
 })
 it('连续预览会中断上一段动画，后续预览仍可正常启动',async()=>{
   start(false)
   const node=document.createElement('div')
   const first=animateSurface(node,[{opacity:0},{opacity:1}])!
   const next=animateSurface(node,[{opacity:1},{opacity:0}])!
   expect(first.playState).toBe('idle')
   expect(next).not.toBe(first)
   next.finish()
   await next.finished
 })
 it('侧栏快速切换时取消离开的高亮，重复取消不会影响下一项',()=>{
   start(false)
   const first=document.createElement('i')
   const next=document.createElement('i')
   const a=animateSurface(first,[{opacity:0},{opacity:1}])!
   const b=animateSurface(next,[{opacity:0},{opacity:1}])!
   cancelSurface(first)
   cancelSurface(first)
   expect(a.playState).toBe('idle')
   expect(b.playState).toBe('running')
   b.finish()
 })
 it('已有精简偏好继续生效，不启动额外动画',()=>{
   localStorage.setItem(MOTION_KEY,'reduced')
   start(true)
   const node=document.createElement('div')
   node.animate=vi.fn()
   animateSurface(node,[{opacity:1}])
   expect(node.animate).not.toHaveBeenCalled()
 })
})

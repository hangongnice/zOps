import { readonly, ref } from 'vue'
import { workspaceKey } from '@/utils/workspace'

export type MotionChoice = 'comfort' | 'reduced'
export const MOTION_KEY = workspaceKey('ridge.motion')
const preference = ref<MotionChoice>('comfort')
const saved = ref(true)
function refresh() {
  try {
    preference.value = localStorage.getItem(MOTION_KEY) === 'reduced' ? 'reduced' : 'comfort'
  } catch { preference.value = 'comfort' }
  document.documentElement.dataset.motion = preference.value
}
function choose(value: MotionChoice) {
  preference.value = value
  document.documentElement.dataset.motion = value
  try {
    localStorage.setItem(MOTION_KEY,value)
    saved.value = true
  } catch { saved.value = false }
}
export function useMotion() {
  return { preference:readonly(preference), effective:readonly(preference), saved:readonly(saved), choose }
}
export function initMotion() {
  function handleStorage(event:StorageEvent) {
    if (event.key === MOTION_KEY || event.key === null) refresh()
  }
  refresh()
  window.addEventListener('storage',handleStorage)
  return () => window.removeEventListener('storage',handleStorage)
}

export const motionEnabled = () => typeof document !== 'undefined' &&
  document.documentElement.dataset.motion === 'comfort' && !document.hidden

/** One active movement per element. A newer interaction interrupts the previous one. */
const moving = new WeakMap<Element, Animation>()
export function cancelSurface(element?:Element | null) {
  if (!element) return
  const previous = moving.get(element)
  if (previous) {
    // 快速重播会取消上一段动画，finished 在这种情况下按规范拒绝。
    void previous.finished?.catch(error => {
      if (error?.name !== 'AbortError') throw error
    })
    moving.delete(element)
    previous.cancel()
  }
}

export function animateSurface(element:Element | undefined | null, frames:Keyframe[], duration=300,
    easing='cubic-bezier(.2,.84,.23,1)') {
  if (!element || !element.animate || !motionEnabled()) return
  cancelSurface(element)
  const anim = element.animate(frames,{duration,easing})
  moving.set(element,anim)
  const release = () => { if(moving.get(element) === anim) moving.delete(element) }
  anim.onfinish = release
  anim.oncancel = release
  return anim
}

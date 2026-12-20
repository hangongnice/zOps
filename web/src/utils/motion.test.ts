import { afterEach, describe, expect, it, vi } from 'vitest'
import { animateWhenVisible } from './motion'
afterEach(() => { vi.restoreAllMocks(); vi.unstubAllGlobals() })
describe('装饰动画', () => {
  it('后台标签页暂停，回到前台继续；滚动始终平滑', () => {
    let hidden = false
    vi.spyOn(document, 'hidden', 'get').mockImplementation(() => hidden)
    let next = 0
    const frames = new Map<number, FrameRequestCallback>()
    vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => { frames.set(++next, callback); return next })
    vi.stubGlobal('cancelAnimationFrame', (id: number) => frames.delete(id))
    const frame = vi.fn(); const still = vi.fn()
    vi.stubGlobal('matchMedia', vi.fn(() => ({ matches:true })))
    const stop = animateWhenVisible(frame, still)
    expect(frames.size).toBe(1)
    const [id, callback] = [...frames.entries()][0]!
    frames.delete(id); callback(16)
    expect(frame).toHaveBeenCalledOnce()

    hidden = true; document.dispatchEvent(new Event('visibilitychange'))
    expect(frames.size).toBe(0)
    hidden = false; document.dispatchEvent(new Event('visibilitychange'))
    expect(frames.size).toBe(1)
    stop(); expect(frames.size).toBe(0)
  })
})

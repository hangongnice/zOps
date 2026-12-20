/** 装饰动画在后台标签页暂停，回到前台继续。 */
export function animateWhenVisible(frame: () => void, still: () => void): () => void {
  let raf = 0
  let stopped = false
  const pause = () => { if (raf) cancelAnimationFrame(raf); raf = 0 }
  const tick = () => {
    raf = 0
    if (stopped || document.hidden) return
    frame()
    raf = requestAnimationFrame(tick)
  }
  const sync = () => {
    pause()
    if (stopped) return
    if (!document.hidden) raf = requestAnimationFrame(tick)
    else still()
  }
  document.addEventListener('visibilitychange', sync)
  sync()
  return () => {
    stopped = true; pause()
    document.removeEventListener('visibilitychange', sync)
  }
}

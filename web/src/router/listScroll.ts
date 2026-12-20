import type { NavigationHookAfter, RouterScrollBehavior } from 'vue-router'

// 这些列表滚动的是工作区里的页面容器。终端、聊天、监控图表自行管理滚动。
const selectors = new Map([
  ['hosts', '.host-workspace'],
  ['processes', '.proc-page'],
  ['alerts', '.alert-workspace'],
])
const positions = new Map<string, number>()
let cancel: (() => void) | undefined

function container(name: unknown) {
  const selector = selectors.get(String(name))
  return selector ? document.querySelector<HTMLElement>('#main-content > ' + selector + ':not(.workspace-flow-leave-active)') : null
}

export const rememberListScroll: NavigationHookAfter = (to, from, failure) => {
  if (failure || to.path === from.path) return
  cancel?.()
  if (!to.meta.requiresAuth) { positions.clear(); return }
  const page = container(from.name)
  if (!page) return
  positions.delete(from.fullPath)
  positions.set(from.fullPath, page.scrollTop)
  if (positions.size > 40) positions.delete(positions.keys().next().value!)
}

export const scrollBehavior: RouterScrollBehavior = (to, from, saved) => {
  if (to.path === from.path) return false
  const top = saved && positions.get(to.fullPath)
  const page = container(to.name)
  if (page && top != null) {
    // 列表可能仍在读数据。内容就绪后再定位，用户主动操作则停止等待。
    const observer = new MutationObserver(restore)
    const controller = new AbortController()
    const timer = window.setTimeout(stop, 5000)
    function stop() {
      observer.disconnect()
      controller.abort()
      window.clearTimeout(timer)
      if (cancel === stop) cancel = undefined
    }
    function restore() {
      if (!page?.isConnected || top == null) { stop(); return }
      page.scrollTop = top
      if (Math.abs(page.scrollTop - top) < 1) stop()
    }
    cancel = stop
    for (const event of ['wheel', 'pointerdown', 'touchstart', 'keydown']) {
      page.addEventListener(event, stop, { passive:true, signal:controller.signal })
    }
    observer.observe(page, { childList:true, subtree:true })
    restore()
  }
  return saved || (to.hash ? false : { top:0, left:0 })
}

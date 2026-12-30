import { reactive, watch } from 'vue'
import type { Router } from 'vue-router'
import { auth, hostName, tell } from './state'
import { ask } from './ui'
import { rememberHost } from './hostPreferences'
export const sessions = reactive(new Map<string, string>())
let minimize = false
export function park(router: Router) {
  minimize = true
  router.back()
}
export function terminalRouting(router: Router) {
  watch(() => {
    const page = router.currentRoute.value
    const id = String(page.params.id)
    return page.name === 'terminal' && sessions.get(id) === 'ready' ? id : null
  }, id => {
    if (id) rememberHost(id, true)
  })
  router.beforeEach(async (to, from) => {
    if (!auth.value) return true
    if (to.name === 'terminal') {
      if (!sessions.has(String(to.params.id)) && sessions.size >= 4) {
        const closed = [...sessions].find(([, state]) => state === 'closed')?.[0]
        if (!closed) {
          tell('已打开 4 个终端，请先关闭不再使用的会话')
          return false
        }
        if (!await ask('释放已断开的终端？', hostName(closed) + ' 已断开。清除该窗口的本地回显后打开新终端。', '释放并打开'))
          return false
        if (sessions.get(closed) !== 'closed') return false
        sessions.delete(closed)
      }
      return true
    }
    if (from.name === 'terminal' && !minimize && sessions.get(String(from.params.id)) === 'ready')
      return ask('退出终端？', '离开将断开当前会话。要保留连接，请取消并点右上角的“收起”。', '断开并返回')
  })
  router.afterEach((to, from, failed) => {
    const keep = minimize
    minimize = false
    if (failed || !auth.value) return
    if (to.path.startsWith('/host/') || to.path.startsWith('/files/')) rememberHost(String(to.params.id))
    if (to.path === '/ai' && to.query.host) rememberHost(String(to.query.host))
    if (to.name === 'terminal') {
      const id = String(to.params.id)
      if (!sessions.has(id)) sessions.set(id, 'connecting')
    } else if (from.name === 'terminal' && !keep) sessions.delete(String(from.params.id))
  })
}

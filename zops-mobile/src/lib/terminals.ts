import { reactive } from 'vue'
import type { Router } from 'vue-router'
import { auth, tell } from './state'
import { ask } from './ui'
export const sessions = reactive(new Map<string, string>())
let minimize = false
export function park(router: Router) {
  minimize = true
  router.back()
}
export function terminalRouting(router: Router) {
  router.beforeEach(async (to, from) => {
    if (!auth.value) return true
    if (to.name === 'terminal') {
      if (!sessions.has(String(to.params.id)) && sessions.size >= 4) {
        tell('已打开 4 个终端，请先关闭不再使用的会话')
        return false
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
    if (to.name === 'terminal') {
      const id = String(to.params.id)
      if (!sessions.has(id)) sessions.set(id, 'connecting')
    } else if (from.name === 'terminal' && !keep) sessions.delete(String(from.params.id))
  })
}

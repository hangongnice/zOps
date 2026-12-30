import { loadRouteLocation, type Router } from 'vue-router'
import { ElMessageBox } from '@/plugins/element-plus'

function isChunkFailure(error: unknown) {
  if (!(error instanceof Error)) return false
  return /^(Failed to fetch dynamically imported module|error loading dynamically imported module|Importing a module script failed)(?:[.: ]|$)/i.test(error.message)
    || /^Unable to preload CSS for \S+/.test(error.message)
}

export function installChunkRecovery(router: Router) {
  let prompting = false

  async function offerReload() {
    if (prompting) return
    prompting = true
    try {
      const action = await ElMessageBox.confirm(
        '页面资源加载失败，可能是网络中断或版本更新。刷新会丢失未保存的输入。请先保存，检查网络后再刷新并重新打开目标页。',
        '无法打开目标页',
        { type: 'warning', confirmButtonText: '刷新当前页', cancelButtonText: '留在当前页', autofocus: false },
      )
      if (action === 'confirm') window.location.reload()
    } catch {
      // 取消或关闭时保留当前页面。
    } finally {
      prompting = false
    }
  }

  // 权限检查之后加载分包。仅监听 onError 仍会让 push 拒绝，触发 Vue 全页错误兜底。
  router.beforeEach(async (to, from) => {
    if (!to.matched.some(record => typeof record.components?.default === 'function')) return
    try {
      await loadRouteLocation(to)
    } catch (error) {
      if (!isChunkFailure(error)) throw error
      if (router.currentRoute.value === from) void offerReload()
      return false
    }
  })
}

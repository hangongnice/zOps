import { ref } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, type NavigationGuard } from 'vue-router'
import { api, auth, tell, useAction } from './state'
import { locked, type LockTarget } from './changes'
import type { EntityId } from './entityId'
import { ApiError } from './api'

export function withLock<T>(kind: LockTarget, id: EntityId, label: string, task: () => Promise<T>) {
  return locked(api(), !!auth.value?.enterprise, kind, id, label, task, tell)
}
// App 按完整路径重建页面，同一条路由的参数或查询变化也会丢掉当前表单。
export function beforePageChange(guard: NavigationGuard) {
  onBeforeRouteLeave(guard)
  onBeforeRouteUpdate(guard)
}
export function useWrite() {
  const action = useAction(),
    uncertain = ref(false)
  beforePageChange(() => {
    if (auth.value && action.busy.value) {
      tell('正在提交操作，请稍候')
      return false
    }
  })
  async function commit<T>(task: () => Promise<T>) {
    if (uncertain.value) throw Error('请先核对上次操作结果')
    try {
      return await task()
    } catch (e) {
      if (!(e instanceof ApiError && e.code >= 400 && e.code < 500)) {
        uncertain.value = true
        throw Error('未取得有效回执，结果待核对。请返回查看最新状态，不要重复提交。')
      }
      throw e
    }
  }
  return { ...action, uncertain, commit }
}

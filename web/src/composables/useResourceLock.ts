import { ref, computed, watch, onMounted, onBeforeUnmount, onActivated, onDeactivated } from 'vue'
import { getLock, getLocksBatch, type ResourceLock, type ResourceType } from '@/api/collaboration'

/** 单个与批量查询共用挂载、KeepAlive 和页面可见性处理。 */
function useLockPolling(interval: number, refresh: () => Promise<void>, invalidate: () => void) {
  let active = true
  let timer: number | undefined

  function tick() {
    if (active && document.visibilityState === 'visible') void refresh()
  }
  function start() {
    if (!active || timer != null) return
    tick()
    timer = window.setInterval(tick, interval)
  }
  function stop() {
    if (timer != null) window.clearInterval(timer)
    timer = undefined
  }
  function pause() {
    active = false
    stop()
    invalidate()
  }
  function visibility() {
    if (document.visibilityState === 'visible') tick()
    else invalidate()
  }
  onMounted(() => {
    document.addEventListener('visibilitychange', visibility)
    start()
  })
  onActivated(() => { active = true; start() })
  onDeactivated(pause)
  onBeforeUnmount(() => {
    pause()
    document.removeEventListener('visibilitychange', visibility)
  })
  return { start, stop, get active() { return active } }
}

/**
 * 资源锁状态管理 Composable（企业版）
 *
 * 用于实时查询和显示资源的占用状态
 */
export function useResourceLock(resourceType: ResourceType, resourceId: number) {
  const lock = ref<ResourceLock | null>(null)
  const loading = ref(false)
  const error = ref<string | null>(null)

  /** 是否被锁定 */
  const isLocked = ref(false)

  /** 锁定者用户名 */
  const lockedBy = ref<string | null>(null)

  /** 操作描述 */
  const action = ref<string | null>(null)

  let request = 0
  const poll = useLockPolling(15_000, checkLock, () => { request++; loading.value = false })
  /** 查询锁定状态 */
  async function checkLock() {
    if (!poll.active) return
    const current = ++request
    loading.value = true
    error.value = null
    try {
      const resp = await getLock(resourceType, resourceId)
      if (!poll.active || current !== request) return
      if (resp.code === 0 && resp.data) {
        lock.value = resp.data
        isLocked.value = true
        lockedBy.value = resp.data.username
        action.value = resp.data.action
      } else {
        lock.value = null
        isLocked.value = false
        lockedBy.value = null
        action.value = null
      }
    } catch (e: any) {
      if (!poll.active || current !== request) return
      error.value = e.message || '查询失败'
      // 查询失败时假设未锁定，避免误报
      isLocked.value = false
    } finally {
      if (poll.active && current === request) loading.value = false
    }
  }

  return {
    lock,
    loading,
    error,
    isLocked,
    lockedBy,
    action,
    checkLock,
    startAutoRefresh: poll.start,
    stopAutoRefresh: poll.stop,
  }
}

/**
 * 批量查询多个资源的锁状态。
 *
 * <p>{@code resourceIds} 既可以是数组，也可以是 getter；列表页的主机是异步加载的，
 * 传 getter 才能每次都按当前列表查询。
 */
export function useResourceLocks(
  resourceType: ResourceType,
  resourceIds: number[] | (() => number[])
) {
  const locks = ref<Map<number, ResourceLock | null>>(new Map())
  const loading = ref(false)

  const ids = computed(() => new Set(typeof resourceIds === 'function' ? resourceIds() : resourceIds))
  const sameIds = (a: Set<number>, b: Set<number>) =>
    a.size === b.size && Array.from(a).every(id => b.has(id))
  let request = 0
  let pending: { version: number; ids: Set<number>; done: Promise<void> } | undefined

  function invalidate() {
    request++
    pending = undefined
    loading.value = false
  }
  const poll = useLockPolling(20_000, checkLocks, invalidate)

  async function readLocks(requested: Set<number>, version: number) {
    const keys = [...requested]
    const next = new Map<number, ResourceLock | null>(keys.map(id => [id, null]))
    let offset = 0
    // 每批最多 200 个资源。慢响应不应覆盖已经切换的团队或离开的页面。
    async function worker() {
      while (version === request && offset < keys.length) {
        const batch = keys.slice(offset, offset + 200)
        offset += batch.length
        const result = await getLocksBatch(resourceType, batch)
        if (result.code !== 0) throw new Error('资源锁读取失败')
        for (const lock of result.data || []) {
          if (lock.resourceType === resourceType && requested.has(lock.resourceId)) next.set(lock.resourceId, lock)
        }
      }
    }
    try {
      await Promise.all(Array.from({ length: Math.min(4, Math.ceil(keys.length / 200)) }, worker))
      if (version === request) locks.value = next
    } catch {
      // 保留已有状态，停止本轮后续批次。
      offset = keys.length
    } finally {
      if (version === request) {
        loading.value = false
        pending = undefined
      }
    }
  }

  function checkLocks(): Promise<void> {
    if (!poll.active || document.visibilityState !== 'visible') return Promise.resolve()
    const keys = ids.value
    if (pending?.version === request && (pending.ids === keys || sameIds(pending.ids, keys))) return pending.done
    const version = ++request
    if (!keys.size) {
      locks.value = new Map()
      loading.value = false
      pending = undefined
      return Promise.resolve()
    }
    loading.value = true
    const done = readLocks(keys, version)
    pending = { version, ids: keys, done }
    return done
  }

  watch(ids, (keys, previous) => {
    if (sameIds(keys, previous)) return
    if (locks.value.size) locks.value = new Map([...locks.value].filter(([id]) => keys.has(id)))
    if (poll.active && document.visibilityState === 'visible') void checkLocks()
    else invalidate()
  })

  /** 判断某个资源是否被锁定 */
  function isLocked(resourceId: number): boolean {
    return locks.value.has(resourceId) && locks.value.get(resourceId) !== null
  }

  /** 获取某个资源的锁信息 */
  function getLockInfo(resourceId: number): ResourceLock | null {
    return locks.value.get(resourceId) || null
  }

  return {
    locks,
    loading,
    isLocked,
    getLockInfo,
    checkLocks,
    startAutoRefresh: poll.start,
    stopAutoRefresh: poll.stop,
  }
}

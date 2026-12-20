import { workspaceKey } from '@/utils/workspace'
import { ref, type Ref } from 'vue'
import { listSessions } from '@/api/agent'

// ==================== 多会话标签 ====================
// 每个标签是一个独立会话：切走不影响后台运行，切回来继续看进度。
export interface OpenTab {
  id: number
  title: string
}

const TAB_STORE_KEY = workspaceKey('aiops.openTabs')
const MAX_TABS = 8

function loadTabs(): OpenTab[] {
  try {
    const raw = localStorage.getItem(TAB_STORE_KEY)
    const arr = raw ? JSON.parse(raw) : []
    return Array.isArray(arr)
      ? arr.filter((t) => t && typeof t.id === 'number').slice(0, MAX_TABS)
      : []
  } catch {
    return []
  }
}

export function useSessionTabs(options: {
  sessionId: Ref<number | null>
  switchTo: (id: number) => void
  newSession: () => Promise<void>
}) {
  const openTabs = ref<OpenTab[]>(loadTabs())
  const runningMap = ref<Record<number, boolean>>({})
  let timer: number | null = null

  function persistTabs() {
    try {
      localStorage.setItem(TAB_STORE_KEY, JSON.stringify(openTabs.value))
    } catch {
      // 隐私模式等场景写不进去，不影响使用
    }
  }

  function openOrFocusTab(id: number, title: string) {
    const hit = openTabs.value.find((t) => t.id === id)
    if (hit) {
      if (title) hit.title = title
    } else {
      openTabs.value.push({ id, title: title || `会话 #${id}` })
      if (openTabs.value.length > MAX_TABS) openTabs.value.shift()
    }
    persistTabs()
  }

  function switchTab(id: number) {
    if (id === options.sessionId.value) return
    options.switchTo(id)
  }

  async function closeTab(id: number) {
    openTabs.value = openTabs.value.filter((t) => t.id !== id)
    persistTabs()
    if (id !== options.sessionId.value) return
    const next = openTabs.value[openTabs.value.length - 1]
    if (next) {
      options.switchTo(next.id)
    } else {
      await options.newSession()
    }
  }

  /** 标签上的绿点：哪几个会话还在后台跑。 */
  async function refreshTabStatus() {
    if (!openTabs.value.length) return
    try {
      const r = await listSessions()
      if (r.code !== 0) return
      const map: Record<number, boolean> = {}
      for (const s of r.data || []) map[s.id] = s.running === true
      runningMap.value = map
    } catch {
      // 刷新失败不影响使用
    }
  }

  function startPolling() {
    refreshTabStatus()
    timer = window.setInterval(refreshTabStatus, 8000)
  }

  function stopPolling() {
    if (timer != null) {
      clearInterval(timer)
      timer = null
    }
  }

  return {
    openTabs,
    runningMap,
    openOrFocusTab,
    switchTab,
    closeTab,
    refreshTabStatus,
    startPolling,
    stopPolling,
  }
}

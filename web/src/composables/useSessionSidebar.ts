import { computed, reactive, ref } from 'vue'
import type { Router } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { deleteSession, deleteSessions, listSessions, type AgentSession } from '@/api/agent'
import type { MenuItem } from '@/components/ContextMenu.vue'

interface SessionSidebarOptions {
  router: Router
  activeSessionId: () => number | null
  historyOpen: { value: boolean }
}

/** 布局页的会话业务：加载、选择、右键菜单、批量删除与时间显示。 */
export function useSessionSidebar(options: SessionSidebarOptions) {
  const sessions = ref<AgentSession[]>([])
  const showAllSessions = ref(false)
  const selectMode = ref(false)

  const visibleSessions = computed(() =>
    selectMode.value || showAllSessions.value ? sessions.value : sessions.value.slice(0, 8),
  )

  const menu = ref<{ x: number; y: number; session: AgentSession } | null>(null)
  const MENU_ITEMS: MenuItem[] = [
    { key: 'delete', label: '删除会话', danger: true },
    { key: 'batch', label: '批量删除' },
  ]

  const selectedIds = ref<Set<number>>(new Set())
  const selectedCount = computed(() => selectedIds.value.size)
  const allSelected = computed(
    () => sessions.value.length > 0 && selectedIds.value.size >= sessions.value.length,
  )

  async function loadSessions() {
    try {
      const r = await listSessions()
      if (r.code === 0) {
        const all = r.data || []
        sessions.value = all.filter((s) => {
          const n = s.roundCount === undefined || s.roundCount === null ? 0 : s.roundCount
          return n > 0
        })

        if (selectMode.value && sessions.value.length === 0) {
          exitBatch()
        }
        return true
      }
    } catch (e) {
      console.error('侧栏加载会话失败', e)
    }
    return false
  }

  function selectSession(s: AgentSession) {
    options.historyOpen.value = false
    options.router.push({ name: 'diagnose', query: { session: String(s.id) } })
  }

  function openMenu(e: MouseEvent, s: AgentSession, fromButton = false) {
    if (selectMode.value) return
    e.preventDefault()
    const trigger = fromButton ? e.currentTarget : (e.target instanceof Element ? e.target.closest('button') : null)
    if (trigger instanceof HTMLElement) trigger.focus({ preventScroll: true })
    const rect = fromButton && trigger instanceof HTMLElement ? trigger.getBoundingClientRect() : null
    menu.value = { x: rect ? rect.left : e.clientX, y: rect ? rect.bottom : e.clientY, session: s }
  }

  function closeMenu() {
    menu.value = null
  }

  function menuX(): number {
    return menu.value ? menu.value.x : 0
  }

  function menuY(): number {
    return menu.value ? menu.value.y : 0
  }

  function onMenuSelect(key: string) {
    const target = menu.value ? menu.value.session : null
    closeMenu()
    if (!target) return
    if (key === 'delete') deleteOne(target)
    else if (key === 'batch') startBatch(target)
  }

  function startBatch(from?: AgentSession) {
    closeMenu()
    options.historyOpen.value = true
    selectMode.value = true
    selectedIds.value = new Set(from ? [from.id] : [])
  }

  function exitBatch() {
    selectMode.value = false
    selectedIds.value = new Set()
  }

  function toggleSelect(id: number) {
    const next = new Set(selectedIds.value)
    if (next.has(id)) next.delete(id)
    else next.add(id)
    selectedIds.value = next
  }

  function toggleSelectAll() {
    selectedIds.value = allSelected.value
      ? new Set()
      : new Set(sessions.value.map((s) => s.id))
  }

  function leaveIfActive(ids: number[]) {
    const current = options.activeSessionId()
    if (current !== null && ids.includes(current)) {
      options.router.push({ name: 'diagnose', query: { new: String(Date.now()) } })
    }
  }

  async function deleteOne(s: AgentSession) {
    try {
      await ElMessageBox.confirm(
        `删除会话「${s.title}」？会话记录会一并消失，无法恢复。`,
        '删除会话',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消', autofocus: false },
      )
    } catch {
      return
    }
    try {
      const r = await deleteSession(s.id)
      if (r.code !== 0) {
        ElMessage.error(r.message || '删除失败')
        return
      }
      ElMessage.success('已删除')
      leaveIfActive([s.id])
      await loadSessions()
    } catch (e) {
      ElMessage.error(toErrorText(e, '删除失败'))
    }
  }

  async function doBatchDelete() {
    const ids = [...selectedIds.value]
    if (!ids.length) return
    try {
      await ElMessageBox.confirm(
        `删除选中的 ${ids.length} 个会话？会话记录会一并消失，无法恢复。`,
        '批量删除',
        { type: 'warning', confirmButtonText: `删除 ${ids.length} 项`, cancelButtonText: '取消', autofocus: false },
      )
    } catch {
      return
    }
    try {
      const r = await deleteSessions(ids)
      if (r.code !== 0) {
        ElMessage.error(r.message || '批量删除失败')
        return
      }
      const { deleted, skipped } = r.data

      if (skipped > 0) {
        ElMessage.warning(`已删除 ${deleted} 个，${skipped} 个未能删除`)
      } else {
        ElMessage.success(`已删除 ${deleted} 个会话`)
      }
      exitBatch()
      if (skipped === 0) leaveIfActive(ids)
      if (await loadSessions() && skipped > 0) {
        leaveIfActive(ids.filter(id => !sessions.value.some(s => s.id === id)))
      }
    } catch (e) {
      ElMessage.error(toErrorText(e, '批量删除失败'))
    }
  }

  function relTime(iso: string): string {
    if (!iso) return ''
    const t = new Date(iso).getTime()
    if (Number.isNaN(t)) return ''
    const diff = Date.now() - t
    const min = Math.floor(diff / 60000)
    if (min < 1) return '刚刚'
    if (min < 60) return `${min}分`
    const hr = Math.floor(min / 60)
    if (hr < 24) return `${hr}小时`
    const day = Math.floor(hr / 24)
    if (day < 30) return `${day}天`
    return `${Math.floor(day / 30)}个月`
  }

  return reactive({
    sessions,
    showAllSessions,
    visibleSessions,
    menu,
    MENU_ITEMS,
    selectMode,
    selectedIds,
    selectedCount,
    allSelected,
    loadSessions,
    selectSession,
    openMenu,
    closeMenu,
    menuX,
    menuY,
    onMenuSelect,
    startBatch,
    exitBatch,
    toggleSelect,
    toggleSelectAll,
    leaveIfActive,
    deleteOne,
    doBatchDelete,
    relTime,
  })
}

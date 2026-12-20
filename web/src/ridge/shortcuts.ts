import { computed, ref, type ComputedRef, type InjectionKey } from 'vue'
import { workspaceKey } from '@/utils/workspace'
import type { Destination } from './navigation'

// 只保留二级页面标识。主机地址、会话名和搜索内容不写入浏览器缓存。
export function useShortcuts(username: string, pages: ComputedRef<Destination[]>) {
  const storageKey = workspaceKey('ridge.quick.' + username)
  const order = ref<string[]>([])
  const persisted = ref(true)
  try {
    const saved: unknown = JSON.parse(localStorage.getItem(storageKey) ?? '[]')
    if (Array.isArray(saved)) order.value = Array.from(new Set(saved.filter((k): k is string => typeof k === 'string')))
  } catch { /* Storage can be unavailable in private windows. */ }
  const shortcuts = computed(() => {
    const targets = new Map(pages.value.map(p => [p.key,p]))
    return order.value.flatMap(k => targets.has(k) ? [targets.get(k)!] : [])
  })
  function toggle(key: string) {
    if (!pages.value.some(p => p.key === key)) return
    order.value = order.value.includes(key) ? order.value.filter(k => k !== key) : [key, ...order.value]
    try {
      localStorage.setItem(storageKey, JSON.stringify(order.value))
      persisted.value = true
    } catch { persisted.value = false }
  }
  return { shortcuts, toggle, persisted }
}
export const shortcutKey: InjectionKey<ReturnType<typeof useShortcuts>> = Symbol('workbench-shortcuts')

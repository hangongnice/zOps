import { inject, onActivated, onDeactivated, onMounted, onScopeDispose, watch } from 'vue'
import { routerKey, type LocationQuery } from 'vue-router'
import { useActiveTeam } from './useActiveTeam'
import { useEdition } from './useEdition'
import type { Host } from '@/api/host'

// undefined 表示未指定，null 表示链接有歧义。两者不能共用默认主机。
export function requestedHost(query: LocationQuery): number | null | undefined {
  const ids = [query.host, query.hostId].filter(v => v !== undefined)
  if (!ids.length) return undefined
  const raw = ids[0]
  if (typeof raw !== 'string' || !/^[1-9]\d*$/.test(raw) || !Number.isSafeInteger(Number(raw))
      || ids.some(v => v !== raw)) return null
  return Number(raw)
}

export function useHostRoute(name: string | string[], enter: () => void, invalidate: () => void) {
  const matches = (current: unknown) => Array.isArray(name) ? name.includes(String(current)) : name === current
  const router = inject(routerKey, null)
  const route = () => router?.currentRoute.value
  const { activeTeamId } = useActiveTeam()
  const { personal } = useEdition()
  const team = () => personal.value ? null : activeTeamId.value
  let active = false
  const target = () => requestedHost(route()?.query ?? {})
  const refresh = () => {
    if (active && (!router || matches(route()?.name))) enter()
  }
  function activate() {
    if (active) return
    active = true
    refresh()
  }
  function leave() {
    if (!active) return
    active = false
    invalidate()
  }
  onMounted(activate)
  onActivated(activate)
  onDeactivated(leave)
  onScopeDispose(leave)
  watch(team, refresh, {flush:'sync'})
  watch(() => route(), (to, from) => {
    if (!active || !to || !matches(to.name) || !from || !matches(from.name)) return
    if (requestedHost(to.query) !== requestedHost(from.query) || to.query.draft !== from.query.draft) refresh()
  }, {flush:'sync'})

  // 路由变化统一走上面的校验，避免手选后旧 URL 在缓存激活时重新抢回目标。
  function navigate(id: number | null) {
    const current = route()
    if (!router || !current || !matches(current.name)) return false
    if (id == null ? target() === undefined && !current.query.draft : target() === id) return false
    const query = {...current.query}
    delete query.host
    delete query.hostId
    delete query.draft
    if (id != null) query.hostId = String(id)
    void router.replace({query,hash:current.hash})
    return true
  }
  return { target, navigate, visible: (h: Host) => !team() || !h.teamId || h.teamId === team() }
}

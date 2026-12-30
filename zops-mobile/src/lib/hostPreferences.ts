import { computed, ref, shallowRef, watch } from 'vue'
import { auth, liveHosts, hosts, tell } from './state'
import { touch } from './touch'
import { routeId } from './entityId'

export type HostOrder = '' | 'cpu' | 'mem' | 'disk' | 'openAlerts'
export const hostOrder = ref<HostOrder>('')
export const hostScope = ref('')
export const visibleHosts = ref(40)
export const favoriteIds = shallowRef(new Set<string>())
export const recentHosts = shallowRef<string[]>([])
export const recentTerminals = shallowRef<string[]>([])
export const unverified = computed(() => {
  const ids = new Set(liveHosts.value.keys())
  for (const h of hosts.value) if (h.hostKeyFp) ids.delete(String(h.id))
  return ids
})

// 仅持久化收藏编号，名称、地址与最近访问不写入设备存储。
let key = ''
watch(auth, account => {
  visibleHosts.value = 40
  hostScope.value = hostOrder.value = ''
  recentHosts.value = []
  recentTerminals.value = []
  favoriteIds.value = new Set()
  key = account ? 'host-favorites:' + JSON.stringify([account.client.base, account.enterprise, String(account.me.id)]) : ''
  if (!key) return
  try {
    const ids: unknown = JSON.parse(localStorage.getItem(key) || '[]')
    if (Array.isArray(ids)) favoriteIds.value = new Set(ids.filter(id => routeId(id) != null).map(String))
  } catch { /* 存储不可用时仍支持本次登录内收藏。 */ }
}, { immediate: true, flush: 'sync' })

export function toggleFavorite(id: string) {
  if (!key || !liveHosts.value.has(id)) return
  const next = new Set(favoriteIds.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  touch('select')
  favoriteIds.value = next
  try { localStorage.setItem(key, JSON.stringify([...next])) }
  catch { tell('本机存储不可用，收藏仅本次登录有效') }
}

export function rememberHost(id: string, terminal = false) {
  if (!liveHosts.value.has(id)) return
  const list = terminal ? recentTerminals : recentHosts
  list.value = [id, ...list.value.filter(previous => previous !== id)].slice(0, 8)
}

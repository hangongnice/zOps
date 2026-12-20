import { onMounted, ref } from 'vue'
import { useHostRoute } from './useHostRoute'
import { toErrorText } from '@/api/http'
import { listHosts, type Host } from '@/api/host'
import { lastHost, rememberHost } from '@/utils/hostPreference'

/**
 * 主机选择器：拉取主机列表、默认选中第一台、在选好后回调一次加载。
 *
 * <p>容器、进程、磁盘、监控这几个页面都是"选一台主机看它的东西"，
 * 复制四遍的话，哪天要改（比如记住上次选择）就得改四处。
 *
 * <p>这里显式区分「主机列表加载中」「加载失败」「确实没有主机」：
 * 后端用 4xx/5xx 返回业务错误时，页面不能把失败伪装成"还没有主机"。
 */
export function useHostSelector(onResolved: () => Promise<void> | void, options?: 'vms' | { page: string | string[] }, initialHost?: () => number | null) {
  const hosts = ref<Host[]>([])
  const hostId = ref<number | null>(null)
  const currentHost = ref<Host | null>(null)
  const hostsLoading = ref(false)
  const hostsError = ref('')

  let generation = 0
  function invalidate() {
    generation++
    hostId.value = null
    currentHost.value = null
  }
  const preference = options === 'vms' ? options : undefined
  const route = typeof options === 'object' ? useHostRoute(options.page, reloadHosts, invalidate) : null

  async function reloadHosts() {
    if (route) invalidate()
    const version = ++generation
    hostsLoading.value = true
    hostsError.value = ''
    try {
      const r = await listHosts()
      if (version !== generation) return
      if (r.code !== 0) {
        hostsError.value = r.message || '加载主机列表失败'
        return
      }
      hosts.value = route ? (r.data ?? []).filter(route.visible) : r.data ?? []
      const requested = route?.target()
      if (requested !== undefined && !hosts.value.some(h => h.id === requested)) {
        hostsError.value = '链接中的主机无效或不可访问，请重新选择主机。'
        return
      }
      if (!hosts.value.length) {
        hostId.value = null
        currentHost.value = null
        return
      }
      // 刷新后尽量保持当前选择；原来选中的主机不在了就回到第一台。
      const preferred = requested ?? hostId.value ?? initialHost?.() ?? (preference ? Number(lastHost(preference)) : null)
      const next = hosts.value.find((h) => h.id === preferred) || hosts.value[0]!
      hostId.value = next.id
      currentHost.value = next
      // 主机列表已经拿到了：先结束"列表加载中"，页面再显示目标数据的加载态。
      // 不能等 onResolved() 才清，否则切换主机会一直被初次的 loading 挡住。
      hostsLoading.value = false
      await onResolved()
    } catch (e) {
      if (version === generation) hostsError.value = toErrorText(e, '加载主机列表失败')
    } finally {
      if (version === generation) hostsLoading.value = false
    }
  }

  if (!route) onMounted(reloadHosts)

  async function selectHost(id: number) {
    if (route && (!hosts.value.some(h => h.id === id) || route.navigate(id))) return
    hostsError.value = ''
    hostId.value = id
    currentHost.value = hosts.value.find((h) => h.id === id) || null
    if (preference && currentHost.value) rememberHost(preference, id)
    await onResolved()
  }

  return {
    hosts,
    hostId,
    currentHost,
    hostsLoading,
    hostsError,
    reloadHosts,
    selectHost,
  }
}

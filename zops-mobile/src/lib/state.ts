import { onScopeDispose, ref, shallowRef, watch, computed, reactive } from 'vue'
import type { MeInfo, Team, HostSummary, MonitorSummary, Host, AlertItem, AlertStats } from './models'
import { ApiError, Client, forgetLogin, message } from './api'
import { byRisk, same } from './rules'
const prefs = document.documentElement.dataset
export const skin = ref<'prism' | 'tide'>(prefs.skin === 'tide' ? 'tide' : 'prism')
export const nights = reactive({ prism: prefs.prism === 'dark', tide: prefs.tide === 'dark' })
export const dark = computed({
  get: () => nights[skin.value],
  set: (night: boolean) => {
    nights[skin.value] = night
    localStorage.setItem(skin.value === 'prism' ? 'v2.theme' : 'v2.theme.' + skin.value, night ? 'dark' : 'light')
  }
})
watch(skin, (id) => localStorage.setItem('v2.skin', id))
watch([skin, dark], ([id, night]) => {
  prefs.skin = id
  prefs.theme = night ? 'dark' : 'light'
})
export const toast = ref('')
let timer: number
export function tell(s: string) {
  toast.value = s
  clearTimeout(timer)
  timer = window.setTimeout(() => (toast.value = ''), 3800)
}
export const auth = shallowRef<{ client: Client; me: MeInfo; enterprise: boolean }>()
export const team = shallowRef<Team>()
export const teams = shallowRef<Team[]>([])
export const pending = ref<number>(),
  unread = ref<number>(),
  epoch = ref(0)
export const hostScroll = ref(0)
export const search = ref(''),
  filter = ref('全部')
export const feed = shallowRef<AlertItem[]>([])
export const activeAlert = shallowRef<AlertItem>()
export const stats = shallowRef<AlertStats>()
export const fleet = shallowRef<MonitorSummary>()
export const hosts = shallowRef<Host[]>([])
export const updated = ref('')
export const errors = ref<string[]>([])
export const refreshing = ref(false)
export const hostName = (id: unknown) =>
  fleet.value?.hosts.find((h) => same(h.hostId, id))?.name ||
  hosts.value.find((h) => same(h.id, id))?.name ||
  '主机 #' + id
export const env = (h: HostSummary) => hosts.value.find((t) => same(t.id, h.hostId))?.env
export const api = () => {
  if (!auth.value) throw Error('请重新登录')
  return auth.value.client
}
export function reset() {
  if (localStorage.getItem('v2.session')) forgetLogin()
  auth.value?.client.end()
  auth.value = undefined
  team.value = undefined
  teams.value = []
  pending.value = unread.value = undefined
  hosts.value = []
  fleet.value = stats.value = activeAlert.value = undefined
  feed.value = []
  errors.value = []
  updated.value = ''
  filter.value = '全部'
  search.value = ''
  hostScroll.value = 0
  epoch.value++
  serial++
  refreshing.value = false
  toast.value = ''
}
let serial = 0
export async function sync() {
  if (!auth.value) return
  const version = ++serial,
    c = api(),
    fail: string[] = []
  refreshing.value = true
  async function read<T>(name: string, task: Promise<T>, set: (v: T | undefined) => void) {
    try {
      const v = await task
      if (version === serial) set(v)
    } catch (e) {
      if (version === serial) {
        set(undefined)
        fail.push(name + ' · ' + message(e))
      }
    }
  }
  await Promise.all([
    read('监控', c.get<MonitorSummary>('/monitor/summary'), (v) => {
      fleet.value = v
      updated.value = v ? new Date().toLocaleTimeString('zh-CN', { hour12: false }) : ''
    }),
    read('资产', c.get<Host[]>('/hosts'), (v) => (hosts.value = v || [])),
    read(
      '告警',
      c.get<AlertItem[]>('/alerts/overview').catch(async e => {
        if (!(e instanceof ApiError) || e.code !== 404) throw e
        const old = await Promise.all(['open', 'ack'].map(s => c.get<AlertItem[]>('/alerts?limit=100&status=' + s)))
        return old.flat().sort(byRisk).slice(0, 3)
      }),
      (v) => (feed.value = v ?? [])
    ),
    read('告警统计', c.get<AlertStats>('/alerts/stats'), (v) => (stats.value = v)),
    read('消息', c.get<{ count: number }>('/notifications/unread-count'), (v) => (unread.value = v?.count)),
    auth.value.enterprise &&
      read('团队', c.get<Team[]>('/teams/my'), (v) => {
        teams.value = v || []
        team.value = teams.value.find((t) => same(t.id, team.value?.id)) || teams.value[0]
      })
  ])
  if (version !== serial) return
  if (team.value?.myRole === 'ADMIN')
    await read(
      '审批',
      c.get<{ count: number }>('/teams/' + team.value.id + '/approvals/pending-count'),
      (v) => (pending.value = v?.count)
    )
  else pending.value = undefined
  if (version === serial) {
    errors.value = fail
    refreshing.value = false
  }
}
export function useLoad<T>(request: () => Promise<T>, auto = true) {
  const data = shallowRef<T>(),
    error = ref(''),
    loading = ref(false)
  let n = 0,
    disposed = false
  async function refresh(keep = false) {
    if (disposed) return
    const id = ++n
    if (!keep) data.value = undefined
    loading.value = true
    error.value = ''
    try {
      const result = await request()
      if (n === id) data.value = result
    } catch (e) {
      if (n === id) {
        data.value = undefined
        error.value = message(e)
      }
    } finally {
      if (n === id) loading.value = false
    }
  }
  onScopeDispose(() => {
    disposed = true
    n++
  })
  if (auto) void refresh()
  return { data, error, loading, refresh }
}
export function useAction() {
  const busy = ref(false),
    error = ref('')
  async function run(task: () => Promise<void>) {
    if (busy.value) return
    busy.value = true
    error.value = ''
    try {
      await task()
    } catch (e) {
      error.value = message(e)
    } finally {
      busy.value = false
    }
  }
  return { busy, error, run }
}

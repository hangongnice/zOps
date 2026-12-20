import { watch } from 'vue'
import type { Router } from 'vue-router'

type Filters = Record<string, string | undefined>

export function positiveInt(value: string | undefined, fallback = 1) {
  if (!value || !/^[1-9]\d*$/.test(value)) return fallback
  const n = Number(value)
  return Number.isSafeInteger(n) ? n : fallback
}

/** 只读写本列表声明的字段，保留其它入口参数和 hash。缓存的非活动页不能写入当前路由。 */
export function useListQuery(
  router: Router | undefined,
  snapshot: () => Filters,
  restore: (filters: Filters, initial: boolean) => void,
) {
  if (!router?.currentRoute) return
  const current = router.currentRoute
  const name = current.value.name
  const keys = Object.keys(snapshot())
  const collect = () => Object.fromEntries(keys.map(key => {
    const value = current.value.query[key]
    return [key, typeof value === 'string' ? value : undefined]
  }))
  const equal = (a: Filters, b: Filters) => keys.every(key => a[key] === b[key])
  restore(collect(), true)
  let last = snapshot()
  watch(current, to => {
    if (to.name !== name) return
    const next = collect()
    if (!equal(next, snapshot())) restore(next, false)
    last = snapshot()
  })
  watch(snapshot, next => {
    const route = current.value
    if (route.name !== name || equal(next, last)) return
    last = next
    if (equal(next, collect())) return
    void router.replace({ path: route.path, query: { ...route.query, ...next }, hash: route.hash })
  })
}

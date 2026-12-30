import { provide, reactive, toRefs, watch, type InjectionKey } from 'vue'
import { useRouter } from 'vue-router'
import { epoch } from './state'

// 只跟随当前内存历史项。重新进入同一路径、退出账号后都不带回上次的搜索词。
let entries = new WeakMap<object, { filters: object; top: number }>()
watch(epoch, () => { entries = new WeakMap() }, { flush: 'sync' })
export const listPosition: InjectionKey<{ top: number }> = Symbol('listPosition')

export function useListState<T extends object>(defaults: T) {
  const key = useRouter().options.history.state
  const entry = entries.get(key) ?? { filters: defaults, top: 0 }
  entries.set(key, entry)
  provide(listPosition, entry)
  return toRefs(reactive(entry.filters) as T)
}

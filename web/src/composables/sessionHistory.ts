import type { InjectionKey, Ref, ComputedRef } from 'vue'
export const sessionHistoryKey: InjectionKey<{
  open: Ref<boolean>
  count: ComputedRef<number>
  enabled: ComputedRef<boolean>
  toggle: (anchor: HTMLElement) => void
}> = Symbol('session-history')

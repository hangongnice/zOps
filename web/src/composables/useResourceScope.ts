import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { useActiveTeam } from './useActiveTeam'
import { useEdition } from './useEdition'

export type ResourceScope = 'all' | 'team' | 'private' | 'builtin'

// 只对接口已授权的资源作二次筛选。没有团队时，本组范围始终为空。
export function useResourceScope(withBuiltins = false) {
  const router = useRouter()
  const { activeTeamId } = useActiveTeam()
  const { personal } = useEdition()
  const scope = computed<ResourceScope>(() => {
    const key = router?.currentRoute?.value?.query?.scope
    if (personal.value) return 'all'
    if (key === 'team' || key === 'private' || (withBuiltins && key === 'builtin')) return key
    return 'all'
  })
  const scopeKey = computed(() => scope.value + '/' + (personal.value ? '' : activeTeamId.value ?? ''))
  function within(row: {teamId?: number | null; isSystem?: boolean}) {
    if (scope.value === 'all') return true
    if (row.isSystem || scope.value === 'builtin') return !!row.isSystem && scope.value === 'builtin'
    return scope.value === 'private' ? row.teamId == null : activeTeamId.value != null && row.teamId === activeTeamId.value
  }
  function selectScope(value: ResourceScope) {
    const route = router.currentRoute.value
    return router.replace({ path: route.path, hash: route.hash, query: {...route.query, scope: value === 'all' ? undefined : value} })
  }
  return { scope, scopeKey, within, selectScope }
}

import { workspaceKey } from '@/utils/workspace'
import { routeId, type EntityId } from '@/utils/entityId'
import { ref } from 'vue'

const STORAGE_KEY = workspaceKey('aiops.activeTeamId')

function readActiveTeam(): EntityId | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    return routeId(raw)
  } catch {
    return null
  }
}

const activeTeamId = ref<EntityId | null>(readActiveTeam())

/**
 * 当前团队（前端上下文）。
 *
 * <p>团队切换会影响团队总览、审批中心等团队页面；主机、脚本和巡检可选择仅查看本组。
 * 个人版不读取这个值。
 */
export function useActiveTeam() {
  function setActiveTeam(id: EntityId | null) {
    activeTeamId.value = id
    try {
      if (id == null) localStorage.removeItem(STORAGE_KEY)
      else localStorage.setItem(STORAGE_KEY, String(id))
    } catch {
      // 存不了就只在本次会话生效
    }
  }

  return { activeTeamId, setActiveTeam }
}

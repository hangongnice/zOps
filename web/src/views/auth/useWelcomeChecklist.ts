import { computed, onActivated, onBeforeUnmount, onDeactivated, ref, shallowRef, watch } from 'vue'
import type { ApiResult } from '@/api/http'
import { listHosts } from '@/api/host'
import { listSessions } from '@/api/agent'
import { getMyLlmConfig, getFreeLlmConfig } from '@/api/llm'
import { getTeamOverview, type TeamSummary } from '@/api/team'
import { getMe } from '@/api/user'
import { useEdition } from '@/composables/useEdition'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useTeamOnboarding } from '@/composables/useTeamOnboarding'

export type CheckStatus = 'ok' | 'todo' | 'unknown' | 'pending' | 'blocked'
export type StepKey = 'team' | 'members' | 'host' | 'tested' | 'model' | 'diagnose'
export interface GuideStep {
  key: StepKey
  label: string
  status: CheckStatus
}

type Snapshot = {
  admin: boolean
  teams?: TeamSummary[]
  hosts?: { id: number; name: string; teamId: number | null; verified: boolean }[]
  model?: boolean
  free?: boolean
  diagnosed?: boolean
}

async function read<T>(api: () => Promise<ApiResult<T>>) {
  try {
    const result = await api()
    if (result?.code === 0) return result.data ?? undefined
  } catch { /* 对应检查项单独显示读取失败，其他项仍可使用。 */ }
}

function status(value: boolean | undefined): CheckStatus {
  return value == null ? 'unknown' : value ? 'ok' : 'todo'
}

async function readModel(admin: boolean) {
  if (admin) {
    const config = (await read(getFreeLlmConfig))?.config
    return { model: config && config.enabled && config.configured }
  }
  const config = await read(getMyLlmConfig)
  const free = config?.freeModel?.usingFree
  return { model: free || config?.hasKey, free }
}

export function useWelcomeChecklist() {
  const { edition, enterprise } = useEdition()
  const { activeTeamId } = useActiveTeam()
  const registration = useTeamOnboarding()
  const snapshot = shallowRef<Snapshot>()
  const checking = ref(false)
  const identityError = ref(false)
  let request = 0
  let inactive = false

  async function refresh() {
    if (!edition.value || checking.value || inactive) return
    const seq = ++request
    checking.value = true
    identityError.value = false
    const shared = enterprise.value
    const initialRegistration = registration.state.value
    try {
      const me = shared ? await read(getMe) : undefined
      if (seq !== request) return
      if (shared && typeof me?.admin !== 'boolean') {
        snapshot.value = undefined
        identityError.value = true
        return
      }
      const admin = me?.admin === true
      // 角色请求期间，布局中的选组弹窗可能已经取得新状态或刚提交申请。
      const checkRegistration = shared && !admin && registration.state.value === initialRegistration
      const [overview, hosts, model, sessions] = await Promise.all([
        shared ? read(getTeamOverview) : undefined,
        read(listHosts), readModel(admin), admin ? undefined : read(listSessions),
        checkRegistration ? registration.load() : undefined,
      ])
      if (seq !== request) return
      const teams = Array.isArray(overview?.teams) ? overview.teams : undefined
      snapshot.value = {
        admin, teams, ...model,
        hosts: Array.isArray(hosts) ? hosts.map(h => ({
          id: h.id, name: h.name, teamId: h.teamId, verified: !!h.sshVerifiedAt,
        })) : undefined,
        diagnosed: Array.isArray(sessions) ? sessions.some(s => s.roundCount > 0) : undefined,
      }
      if (teams?.length && (initialRegistration?.pendingTeam || !teams.some(t => t.id === activeTeamId.value))) {
        window.dispatchEvent(new Event('zops:teams-changed'))
      }
    } finally {
      if (seq === request) checking.value = false
    }
  }

  function cancel() {
    request++
    checking.value = false
  }
  watch(edition, () => {
    cancel()
    snapshot.value = undefined
    identityError.value = false
    void refresh()
  }, { immediate: true })
  onDeactivated(() => { inactive = true; cancel() })
  onActivated(() => {
    if (!inactive) return
    inactive = false
    void refresh()
  })
  onBeforeUnmount(cancel)

  const admin = computed(() => snapshot.value?.admin === true)
  const team = computed(() => {
    const teams = snapshot.value?.teams
    return teams?.find(t => t.id === activeTeamId.value) ?? teams?.[0]
  })
  const readonly = computed(() => team.value?.myRole === 'READONLY')
  const pending = computed(() => enterprise.value && !admin.value && !team.value && !registration.error.value
    ? registration.state.value?.pendingTeam : null)
  const required = computed(() => enterprise.value && !admin.value && !team.value && registration.state.value?.required)
  const hosts = computed(() => snapshot.value?.hosts?.filter(h => !enterprise.value || (!!team.value && h.teamId === team.value.id)))
  const verified = computed(() => hosts.value?.filter(h => h.verified) ?? [])
  const teamError = computed(() => enterprise.value && !!snapshot.value && (
    !snapshot.value.teams || (team.value ? !team.value.myRole : !admin.value && !!registration.error.value)
  ))
  const steps = computed<GuideStep[]>(() => {
    const data = snapshot.value
    if (!data) return []
    const list: GuideStep[] = []
    if (enterprise.value) {
      list.push({
        key: 'team', label: admin.value && (!team.value || team.value.myRole === 'ADMIN') ? '创建运维组' : '加入运维组',
        status: teamError.value ? 'unknown' : team.value ? 'ok' : pending.value ? 'pending' : 'todo',
      })
      if (team.value?.myRole === 'ADMIN' || (admin.value && !team.value)) {
        list.push({ key: 'members', label: '邀请成员入组',
          status: teamError.value ? 'unknown' : !team.value ? 'blocked' : status(team.value.memberCount > 1) })
      }
    }
    const blocked = enterprise.value && !team.value
    const hostStatus = (ready: boolean): CheckStatus =>
      teamError.value || !hosts.value ? 'unknown' : blocked ? 'blocked' : status(ready)
    list.push({
      key: 'host', label: !enterprise.value ? '添加第一台主机' : readonly.value ? '确认共享主机' : '接入共享主机',
      status: hostStatus(!!hosts.value?.length),
    })
    if (!readonly.value) list.push({ key: 'tested', label: '完成主机连通验证', status: hostStatus(verified.value.length > 0) })
    if (!readonly.value || admin.value) {
      list.push({ key: 'model', label: admin.value ? '配置平台模型' : '配置诊断模型', status: status(data.model) })
      if (!admin.value) list.push({ key: 'diagnose', label: '发起首次诊断', status: blocked && data.diagnosed === false ? 'blocked' : status(data.diagnosed) })
    }
    return list
  })
  return { edition, enterprise, checking, identityError, refresh, snapshot, team, admin, readonly,
    pending, required, teamError, hosts, verified, steps }
}

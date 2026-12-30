import type { ComputedRef, Ref } from 'vue'
import { onBeforeUnmount, ref } from 'vue'
import type { Router } from 'vue-router'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { createSession, getSession, type UsageStat } from '@/api/agent'
import type { PanelRole } from '@/api/panel'
import {
  restoreSessionHistory,
  type StoredEvent,
  type StoredRemediation,
} from '@/utils/sessionHistory'
import type { ExecutorInfo, Msg } from '@/composables/diagnoseTypes'
import { restoreMaterialSource, type MaterialSource } from '@/utils/resourceChat'

/** 后端 AgentRole 未给颜色时的兜底；与 AgentRole.java 的默认值保持一致。 */
export const DEFAULT_EXPERT_COLOR = '#64748b'

export interface DiagnoseSessionCtx {
  router: Router
  openOrFocusTab: (id: number, title: string) => void
  replaceMessages: (next: Msg[], events?: StoredEvent[]) => void
  resetSubagents: () => void
  scrollToBottom: (force?: boolean) => void
  subscribe: (id: number, expectReplay?: boolean, replayMayRender?: boolean, wire?: (stream: EventSource, id: number) => void) => void
  closeStream: () => void
  nextMsgId: () => string
  sessionId: Ref<number | null>
  sessionModel: Ref<string>
  running: Ref<boolean>
  groupId: Ref<number | null>
  hostId: Ref<number | null>
  allHosts: Ref<boolean>
  taskMode: Ref<'DIAGNOSE' | 'DEPLOY'>
  materialSource?: Ref<MaterialSource | null>
  onCaseDenied?: (message: string) => void
  collabMode: Ref<'SOLO' | 'PANEL'>
  workspaceId: Ref<number | null>
  currentExecutor: Ref<ExecutorInfo | null>
  summonedKeys: Ref<string[]>
  summonedExpert: Ref<string>
  panelRoles: Ref<PanelRole[]>
  liveUsage: Ref<UsageStat | null>
  input: Ref<string>
  hasTarget: ComputedRef<boolean>
  /** startNewSession 需要把审批弹窗一起复位；实现放在页面，避免模块互相依赖 */
  onResetApproval: () => void
  /**
   * 停掉「结论超时自动选择」的倒计时。
   *
   * <p>新建会话时必须一起停：页面已经清空，倒计时却还在跑，归零后 `perform()`
   * 会往一个刚建的空会话里发出一条自动选择的消息 —— 用户没点任何东西。
   */
  cancelAutoChoose: () => void
}

/** 会话加载/切换/新建：令牌作废旧响应，创建进行中复用同一个 Promise。 */
export function useDiagnoseSession(ctx: DiagnoseSessionCtx) {
  let switchToken = 0
  let sessionCreating: Promise<number | null> | null = null
  let loadAbort: AbortController | null = null
  const loading = ref(false)

  function invalidate() {
    ++switchToken
    sessionCreating = null
    loadAbort?.abort()
    loadAbort = null
    loading.value = false
  }
  onBeforeUnmount(invalidate)

  /**
   * 拉历史消息；返回该会话当前是否还有诊断在跑。
   * 快速连点两个会话时，先发起的请求可能后返回；令牌对不上就整段放弃。
   */
  async function load(sid: number): Promise<{ running: boolean } | null> {
    invalidate()
    const token = switchToken
    const abort = new AbortController()
    loadAbort = abort
    loading.value = true
    ctx.cancelAutoChoose()
    try {
      const r = await getSession(sid, abort.signal)
      if (token !== switchToken) return null
      if (r.code !== 0) {
        if ([403, 404, 409].includes(r.code)) clearInaccessibleCase(sid, r.message)
        ElMessage.error(r.message || '加载会话失败')
        return null
      }
      const payload = r.data as { messages?: Array<Record<string, unknown>>; running?: boolean }
      const wasRunning = payload.running === true
      // 会话记录了当时选的是「单机 / 全部主机 / 资源对象」，切回来时恢复目标
      const meta = r.data as {
        hostId?: number | null
        groupId?: number | null
        taskMode?: string
        collabMode?: string
        activeExpertKey?: string
        title?: string
        modelUsed?: string
      }
      const stored = r.data as { events?: StoredEvent[]; remediations?: StoredRemediation[] }
      const out: Msg[] = restoreSessionHistory(payload.messages || [], stored.events, stored.remediations, meta.taskMode === 'MATERIAL')
        .map((message) => ({ ...message, id: ctx.nextMsgId() }))
      const executor = stored.events?.filter((event) => event.type === 'Executor').at(-1)?.data
      const material = meta.taskMode === 'MATERIAL'
        ? restoreMaterialSource(r.data.events, meta.hostId) ?? { kind: 'logs' } as const
        : null
      if (ctx.sessionId.value !== sid && (ctx.materialSource?.value || material)) {
        ctx.input.value = ''
      }
      if (ctx.materialSource) ctx.materialSource.value = material
      ctx.sessionModel.value = (meta.modelUsed || '').trim()
      ctx.taskMode.value = meta.taskMode === 'DEPLOY' ? 'DEPLOY' : 'DIAGNOSE'
      ctx.collabMode.value = meta.collabMode === 'PANEL' ? 'PANEL' : 'SOLO'
      // 会话记录着当前接管会话的专家，切回来要恢复成「由这位专家负责」，
      // 否则界面上看不出是谁在说话，跟后端人格对不上。
      const expertKey = (meta.activeExpertKey || '').trim()
      if (expertKey) {
        const role = ctx.panelRoles.value.find((r) => r.key === expertKey)
        ctx.summonedKeys.value = [expertKey]
        ctx.summonedExpert.value = role?.name || expertKey
      } else {
        ctx.summonedKeys.value = []
        ctx.summonedExpert.value = ''
      }
      // 历史消息里没有执行人信息，先清掉；本次若还有部署专家带队，SSE 会重新推 Executor
      if (meta.groupId != null) {
        ctx.groupId.value = meta.groupId
        ctx.hostId.value = null
        ctx.allHosts.value = false
      } else if (meta.hostId != null) {
        ctx.groupId.value = null
        ctx.hostId.value = meta.hostId
        ctx.allHosts.value = false
      } else {
        ctx.groupId.value = null
        ctx.hostId.value = null
        ctx.allHosts.value = !material
      }
      // 回到一个还在跑的会话：界面要恢复成「进行中」的样子（转圈、可停止）
      ctx.running.value = wasRunning
      ctx.currentExecutor.value = executor ? {
        key: String(executor.key || ''),
        name: String(executor.name || '专家'),
        color: String(executor.color || DEFAULT_EXPERT_COLOR),
      } : null
      ctx.onResetApproval()
      ctx.resetSubagents()
      ctx.replaceMessages(out, stored.events)
      ctx.sessionId.value = sid
      ctx.openOrFocusTab(sid, meta.title || '')
      ctx.scrollToBottom(true)
      return { running: wasRunning }
    } catch (e) {
      if (token === switchToken) {
        const response = (e as { response?: { status?: number; data?: { code?: number } } })?.response
        const code = response?.data?.code ?? response?.status ?? (e as {code?: number})?.code
        if (code && [403, 404, 409].includes(code)) clearInaccessibleCase(sid, toErrorText(e))
        ElMessage.error(toErrorText(e, '加载会话失败'))
      }
      return null
    } finally {
      if (loadAbort === abort) {
        loadAbort = null
        loading.value = false
      }
    }
  }

  /**
   * 正在创建的会话：缓存进行中的 Promise，
   * 避免长按回车连发两次时建出两个会话、AI 被调用两遍。
   */
  async function ensure(): Promise<number | null> {
    if (loading.value) return null
    if (ctx.sessionId.value) return ctx.sessionId.value
    if (!ctx.hasTarget.value) return null
    if (sessionCreating) return sessionCreating

    const token = switchToken
    const { hostId, groupId, allHosts, taskMode, collabMode, workspaceId, materialSource } = ctx
    const host = hostId.value
    const group = groupId.value
    const all = allHosts.value
    const task = taskMode.value
    const collab = collabMode.value
    const workspace = workspaceId.value
    const material = materialSource?.value
    const isCurrent = () => token === switchToken && host === hostId.value && group === groupId.value
      && all === allHosts.value && task === taskMode.value && collab === collabMode.value
      && workspace === workspaceId.value && material === materialSource?.value
    const creation = (async () => {
      try {
        const resp = await createSession(
          group != null || all ? null : host,
          group,
          material ? 'MATERIAL' : task,
          material ? 'SOLO' : collab,
          workspace,
          ...(material ? [material] : []),
        )
        if (!isCurrent() || ctx.sessionId.value != null) return null
        if (resp.code !== 0) {
          ElMessage.error(resp.message)
          return null
        }
        ctx.sessionId.value = resp.data.id
        ctx.sessionModel.value = (resp.data.modelUsed || '').trim()
        ctx.openOrFocusTab(resp.data.id, resp.data.title || '新建会话')
        ctx.subscribe(resp.data.id)
        return resp.data.id
      } catch (e) {
        if (isCurrent()) ElMessage.error(toErrorText(e, '创建会话失败'))
        return null
      }
    })()
    sessionCreating = creation
    try { return await creation }
    finally { if (sessionCreating === creation) sessionCreating = null }
  }

  function clearInaccessibleCase(sid: number, message?: string): boolean {
    const source = ctx.materialSource?.value
    if (source?.kind !== 'k8s' || ctx.sessionId.value !== sid) return false
    reset()
    ctx.hostId.value = null
    ctx.groupId.value = null
    ctx.allHosts.value = false
    ctx.materialSource!.value = source
    ctx.onCaseDenied?.(message || '请返回排查证据，重新核对可用材料。')
    return true
  }

  function reset() {
    if (ctx.materialSource) ctx.materialSource.value = null
    invalidate()
    ctx.closeStream()
    // 倒计时是挂在旧会话的结论卡上的，页面清空后它必须一起停。
    ctx.cancelAutoChoose()
    ctx.sessionId.value = null
    ctx.sessionModel.value = ''
    ctx.replaceMessages([])
    ctx.resetSubagents()
    ctx.currentExecutor.value = null
    ctx.liveUsage.value = null
    ctx.onResetApproval()
    ctx.running.value = false
    ctx.input.value = ''
  }

  return { load, ensure, reset, invalidate, clearInaccessibleCase, loading, generation: () => switchToken }
}

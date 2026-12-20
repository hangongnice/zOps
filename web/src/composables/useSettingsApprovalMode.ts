import { computed, onScopeDispose, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  cancelFullAutoAccessRequest, checkFileProtection, type FileProtectionCheck,
  getMySetting,
  submitFullAutoAccessRequest,
  updateMyApprovalMode,
  type ApprovalModeOption,
  type FullAutoAccessSummary,
} from '@/api/setting'

export function useSettingsApprovalMode() {
  const modes = ref<ApprovalModeOption[]>([])
  const fullAutoAccess = ref<FullAutoAccessSummary | null>(null)
  const myModesError = ref('')
  const modeRenderKey = ref(0)
  const modeSaving = ref(false)
  const modeLoading = ref(false)
  const approvalMode = ref('')
  const currentMode = computed(() => modes.value.find(m => m.value === approvalMode.value))
  const protection = ref<FileProtectionCheck | null>(null)
  async function checkProtection() {
    try {
      const res = await checkFileProtection()
      if (!active) return false
      if (res.code !== 0 || typeof res.data?.ready !== 'boolean') throw new Error(res.message || '无法核实自动备份状态')
      protection.value = res.data
      return res.data.ready
    } catch (e) {
      if (active) protection.value = { ready: false, hostId: null, message: toErrorText(e, '无法核实自动备份状态，请重试') }
      return false
    }
  }
  let active = true
  onScopeDispose(() => { active = false })

  async function reloadMyMode() {
    if (modeSaving.value || modeLoading.value) return
    modeLoading.value = true
    myModesError.value = ''
    try {
      const my = await getMySetting()
      if (!active) return
      if (my.code !== 0 || !my.data?.approvalModes?.length) throw new Error(my.message || '未取得可用的审批模式')
      modes.value = my.data.approvalModes
      approvalMode.value = my.data.approvalMode
      fullAutoAccess.value = my.data.fullAutoAccess ?? null
      if (approvalMode.value === 'fullAuto' || protection.value) await checkProtection()
    } catch (e) { if (active) myModesError.value = toErrorText(e, '读取审批模式失败') }
    finally { modeLoading.value = false }
  }

  async function pickMyMode(value: string) {
    if (!active || modeSaving.value || modeLoading.value || value === approvalMode.value || !modes.value.some(m => m.value === value)) return
    modeSaving.value = true
    try {
      if (value === 'fullAuto') {
        const access = fullAutoAccess.value
        if (access && !access.personalMode && !access.allowed) {
          if (access.pendingRequest) {
            try {
              await ElMessageBox.confirm(
                `你的「全自动完全放行」权限申请正在等待平台管理员审批。\n申请理由：${access.pendingRequest.reason}`,
                '权限审批中',
                { type: 'info', confirmButtonText: '撤回申请', cancelButtonText: '知道了' },
              )
              const res = await cancelFullAutoAccessRequest(access.pendingRequest.id)
              if (res.code === 0) {
                ElMessage.success('已撤回申请')
                modeSaving.value = false
                await reloadMyMode()
              } else {
                ElMessage.error(res.message || '撤回失败')
              }
            } catch { /* 取消 */ }
            return
          }
          try {
            const { value: reasonRaw } = await ElMessageBox.prompt(
              '团队版「全自动完全放行」需要平台管理员审批通过后才开放，请填写申请理由：',
              '申请「全自动完全放行」权限',
              { confirmButtonText: '提交申请', cancelButtonText: '取消' },
            )
            const reason = (reasonRaw || '').trim()
            if (!reason) {
              ElMessage.warning('请填写申请理由')
              return
            }
            const res = await submitFullAutoAccessRequest(reason)
            if (res.code === 0) {
              ElMessage.success('申请已提交，请等待平台管理员审批')
              modeSaving.value = false
              await reloadMyMode()
            } else {
              ElMessage.error(res.message || '提交申请失败')
            }
          } catch { /* 取消 */ }
          return
        }
        if (!await checkProtection()) return
        try {
          await ElMessageBox.confirm(
            '「全自动完全放行」将跳过 AI 自审与人工审批弹窗直接执行部署变更。使用该模式执行任何写操作前，目标主机必须先开启「文件版本」自动保护以便回滚，未开启保护的主机将被拦截。',
            '启用「全自动完全放行」',
            { type: 'warning', confirmButtonText: '确认启用', cancelButtonText: '取消' },
          )
        } catch { return }
      } else if (value === 'auto') {
        try {
          await ElMessageBox.confirm(
            'AI 将评估写操作。符合规则的低风险变更可直接执行，中风险操作取决于本轮授权。必须人工确认的操作仍会请求您确认。',
            '启用自动执行', {type:'warning',confirmButtonText:'确认启用',cancelButtonText:'取消'})
        } catch { return }
      }
      if (!active) return
      const r = await updateMyApprovalMode(value)
      if (!active) return
      if (r.code !== 0 || !r.data?.approvalMode) throw new Error(r.message || '切换审批模式失败')
      approvalMode.value = r.data.approvalMode
      if (r.data.approvalModes?.length) modes.value = r.data.approvalModes
      if (r.data.fullAutoAccess) fullAutoAccess.value = r.data.fullAutoAccess
      ElMessage.success('审批模式已切换为' + (currentMode.value?.label || approvalMode.value))
    } catch (e) { if (active) ElMessage.error(toErrorText(e, '切换审批模式失败')) }
    finally { modeSaving.value = false; modeRenderKey.value++ }
  }
  return reactive({ protection, modes, fullAutoAccess, myModesError, modeRenderKey, modeSaving, approvalMode, currentMode, reloadMyMode, pickMyMode })
}

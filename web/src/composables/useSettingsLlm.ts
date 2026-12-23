import type { EntityId } from '@/utils/entityId'
import { setTeamWebSearch, type WebSearchMode } from '@/api/llm'
import { computed, reactive, ref, watch } from 'vue'
import type { SettingsDraftKey } from './settingsDraftKeys'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  clearMyLlmKey,
  getMyLlmConfig,
  importMyLlmFromGlobal,
  listMyLlmModels,
  resetMyLlm,
  resetMyLlmProvider,
  saveMyWebSearchKey, clearMyWebSearchKey,
  setMyWebSearch,
  testMyLlm,
  updateMyLlmConfig,
  type LlmConfig,
  type LlmTestResult,
} from '@/api/llm'

/** 个人 AI 模型配置：加载、差异保存、测试、清空与联网检索。 */
export function useSettingsLlm(notifySaved: (key: SettingsDraftKey) => void) {
  const myLlm = ref<LlmConfig | null>(null)
  const myLlmForm = reactive({
    provider: '',
    model: '',
    apiKey: '',
    customBaseUrl: '',
    contextWindow: '' as number | '',
    effort: '',
  })
  /** 加载时用户自己保存的值，保存时只提交和它不同的字段 */
  const myInitial = ref({
    provider: '',
    model: '',
    customBaseUrl: '',
    contextWindow: '' as number | '',
    effort: '',
  })
  const myLlmLoading = ref(false)
  const myLlmError = ref('')
  const myLlmSaving = ref(false)
  let configRequest = 0
  let listRequest = 0
  let testRequest = 0
  const connectionDirty = computed(() => myLlmForm.provider !== myInitial.value.provider
    || !!myLlmForm.apiKey.trim() || myLlmForm.customBaseUrl !== myInitial.value.customBaseUrl)
  const modelDirty = computed(() => connectionDirty.value || myLlmForm.model !== myInitial.value.model)
  const settingsDirty = computed(() => modelDirty.value || myLlmForm.effort !== myInitial.value.effort
    || myLlmForm.contextWindow !== myInitial.value.contextWindow)
  const myLlmTesting = ref(false)
  const myLlmTest = ref<LlmTestResult | null>(null)
  const myModels = ref<string[]>([])
  /** 上游声明的上下文窗口：模型名 → token 数。只在上游真的给了才有值。 */
  const myModelWindows = ref<Record<string, number>>({})
  const myModelsLoading = ref(false)
  // 草稿目录仅用于当前表单，子专家继续使用已生效的目录。
  const preview = ref<{ models: string[]; contextWindows?: Record<string, number> } | null>(null)
  const formModels = computed(() => preview.value?.models ??
    (!connectionDirty.value && myLlmForm.provider === myLlm.value?.provider ? myModels.value : []))
  let fetchRequest = 0
  function invalidatePreview() {
    ++fetchRequest
    preview.value = null
    myModelsLoading.value = false
  }
  watch(() => [myLlmForm.provider, myLlmForm.apiKey, myLlmForm.customBaseUrl], invalidatePreview, { flush: 'sync' })
  const listHint = computed(() => {
    if (!connectionDirty.value && (myLlm.value?.hasKey || myLlm.value?.freeModel?.usingFree)) return ''
    if (myLlmForm.provider === 'custom') {
      if (!myLlmForm.customBaseUrl.trim()) return '请先填写接口地址。'
      if (!myLlmForm.apiKey.trim() && mySelectedSaved.value?.hasKey &&
          myLlmForm.customBaseUrl.trim() !== mySelectedSaved.value.customBaseUrl?.trim()) return '更换接口地址后，请重新输入 API Key。'
    }
    return myLlmForm.apiKey.trim() || (mySelectedSaved.value?.hasKey && !mySelectedSaved.value.keyUnreadable)
      ? '' : '填写 API Key 后即可获取模型列表。'
  })
  const myWebSearchKey = ref('')
  const myWebSearchSaving = ref(false)

  function providersOf(snapshot: LlmConfig | null) {
    if (!snapshot) return []
    return snapshot.providers || []
  }

  function hasKeyOf(entry: { hasKey?: boolean } | undefined) {
    if (!entry) return false
    return entry.hasKey === true
  }

  function formatWindow(n: number): string {
    if (!n || n <= 0) return '未知'
    if (n >= 1048576) {
      const m = n / 1048576
      return `${Number.isInteger(m) ? m : m.toFixed(1)}M`
    }
    return `${Math.round(n / 1024)}k`
  }

  function mySavedOf(providerId: string) {
    if (!myLlm.value || !myLlm.value.savedByUser) return undefined
    return myLlm.value.savedByUser.saved[providerId]
  }

  const mySelectedSaved = computed(() => mySavedOf(myLlmForm.provider))

  function providerName(id: string) {
    return myLlm.value?.providers?.find(p => p.id === id)?.displayName || id
  }

  /**
   * 「配置管理」面板用：本人真正存了东西的厂商（Key / 模型 / 地址任一非空）。
   *
   * <p>每家一行，带单独的「清空」入口 —— 以前这里只有「清空我的模型配置」一个按钮，
   * 点下去所有厂商一起没了，想单独清掉 MiniMax 之类的那一家根本做不到。
   */
  const savedProviders = computed(() => {
    if (!myLlm.value) return []
    const usingFree = myLlm.value.freeModel?.usingFree === true
    return providersOf(myLlm.value)
      .map(p => {
        const saved = mySavedOf(p.id)
        const parts = [
          saved?.model || '',
          saved?.keyUnreadable ? '密钥无法解密' : saved?.hasKey ? (saved.maskedKey || '已存密钥') : '',
          saved?.customBaseUrl || '',
        ].filter(Boolean)
        return {
          id: p.id,
          displayName: p.displayName,
          active: !usingFree && p.id === myLlm.value?.provider,
          summary: parts.join(' · '),
        }
      })
      .filter(p => p.summary)
  })

  /**
   * 上下文窗口占位提示。
   *
   * <p>三级来源，优先展示更可信的那个：
   * 上游在 {@code GET /models} 里声明的值 > 模型名自带的「128k / 1m」标记 > 部署默认值。
   * 上游没说时明确讲「上游未声明」，而不是给一个看起来像事实的猜测值。
   */
  const myContextWindowHint = computed(() => {
    const declared = windowOfModel(myLlmForm.model)
    if (declared > 0) {
      return `上游声明 ${formatWindow(declared)}`
    }
    const fromName = /(\d+)\s*([mk])(?![a-z0-9])/i.exec(myLlmForm.model || '')
    if (fromName) {
      const n = Number(fromName[1])
      const mul = fromName[2]!.toLowerCase() === 'm' ? 1048576 : 1024
      return `按模型名推断 ${formatWindow(n * mul)}`
    }
    const w = myLlm.value ? myLlm.value.contextWindow || 0 : 0
    return w > 0 ? `上游未声明，按默认 ${formatWindow(w)}` : '上游未声明，按部署默认值'
  })

  const freeRemainingRequests = computed(() => {
    const f = myLlm.value?.freeModel
    return f ? Math.max(0, f.dailyRequests - f.todayRequests) : 0
  })

  const freeRemainingTokens = computed(() => {
    const f = myLlm.value?.freeModel
    return f ? Math.max(0, f.dailyTokens - f.todayTokens) : 0
  })

  function onMyProviderChange() {
    const saved = mySavedOf(myLlmForm.provider)
    myLlmForm.model = saved && saved.model ? saved.model : ''
    myLlmForm.customBaseUrl = saved && saved.customBaseUrl ? saved.customBaseUrl : ''
    myLlmForm.apiKey = ''
    myLlmForm.contextWindow = saved && saved.contextWindow > 0 ? saved.contextWindow : ''
    myLlmForm.effort = saved && saved.effort ? saved.effort : ''
    myLlmTest.value = null
    ++testRequest
    myLlmTesting.value = false
  }

  async function loadMyModels(localOnly = false, reportFailure = false) {
    if (!myLlm.value) {
      if (reportFailure) throw new Error('请先在模型连接中配置可用模型。')
      return
    }
    if (localOnly) {
      const saved = myLlm.value
      const current = saved.freeModel?.usingFree ? saved.freeModel.model : saved.model
      if (current && !myModels.value.length) myModels.value = [current]
      return
    }
    const request = ++listRequest
    try {
      const r = await listMyLlmModels()
      if (request === listRequest && r.code === 0 && r.data.ok) {
        myModels.value = r.data.models || []
        myModelWindows.value = r.data.contextWindows || {}
      }
      if (reportFailure && request !== listRequest) throw new Error('连接已更新，请重新刷新模型列表。')
      if (reportFailure && (r.code !== 0 || !r.data?.ok)) {
        throw new Error(r.data?.error || r.message || '模型目录暂时不可用')
      }
    } catch (error) {
      if (reportFailure) throw error
      // 目录不可用时仍可使用当前模型。
    }
  }

  /**
   * 「获取模型列表」按钮。
   *
   * <p>和「测试连接」分开：测试会真发一条 ping 消耗一次调用，这里只拉
   * {@code GET /models}，不花额度。顺手把上游声明的上下文窗口带回来，
   * 用户在模型下拉里选一个就能看到它支持多少 token。
   */
  function connectionSaved(checkModel: boolean) {
    const init = myInitial.value
    if (myLlmForm.provider === init.provider && !myLlmForm.apiKey.trim()
      && myLlmForm.customBaseUrl === init.customBaseUrl && (!checkModel || myLlmForm.model === init.model)) return true
    ElMessage.warning('请先保存当前连接配置')
    return false
  }

  async function fetchMyModels() {
    if (myModelsLoading.value || listHint.value || myLlmSaving.value) return
    const request = ++fetchRequest
    const draft = connectionDirty.value ? {
      provider: myLlmForm.provider,
      apiKey: myLlmForm.apiKey.trim() || undefined,
      customBaseUrl: myLlmForm.provider === 'custom' ? myLlmForm.customBaseUrl.trim() : undefined,
    } : undefined
    if (!draft) ++listRequest
    myModelsLoading.value = true
    try {
      const r = await listMyLlmModels(draft)
      if (request !== fetchRequest) return
      if (r.code !== 0) {
        ElMessage.error(r.message || '获取模型列表失败')
        return
      }
      if (!r.data.ok) {
        ElMessage.error(r.data.error || '获取模型列表失败')
        return
      }
      const models = r.data.models || []
      const contextWindows = r.data.contextWindows || {}
      if (draft) preview.value = { models, contextWindows }
      else {
        myModels.value = models
        myModelWindows.value = contextWindows
      }
      if (!models.length) return ElMessage.info('厂商未返回可选模型，请手动输入模型标识')
      const withWindow = Object.keys(contextWindows).length
      ElMessage.success(
        `已获取 ${models.length} 个模型`
          + (withWindow ? `，其中 ${withWindow} 个带上下文窗口信息` : ''),
      )
    } catch (e) {
      if (request === fetchRequest) ElMessage.error(toErrorText(e, '获取模型列表失败'))
    } finally {
      if (request === fetchRequest) myModelsLoading.value = false
    }
  }

  /** 选中的模型上游声明了多少上下文；没声明返回 0。 */
  function windowOfModel(model: string): number {
    if (!model) return 0
    if (preview.value) return preview.value.contextWindows?.[model] || 0
    return connectionDirty.value || myLlmForm.provider !== myLlm.value?.provider ? 0 : myModelWindows.value[model] || 0
  }

  function applySnapshot(snapshot: LlmConfig) {
    invalidatePreview()
    ++listRequest
    ++testRequest
    myModelsLoading.value = myLlmTesting.value = false
    myLlmTest.value = null
    myModels.value = []
    myModelWindows.value = {}
    myLlm.value = snapshot
    myLlmError.value = ''
    const savedByUser = snapshot.savedByUser
    const savedMap = savedByUser?.saved || {}
    // savedMap 本身就是本人保存的数据，不再依赖 provider 非空才回填
    const ownProvider = savedByUser?.provider || ''
    const provider = ownProvider || snapshot.providers?.[0]?.id || 'deepseek'
    const own = savedMap[provider]
    const loaded = {
      provider,
      model: own?.model || '',
      apiKey: '',
      customBaseUrl: own?.customBaseUrl || '',
      contextWindow: own && own.contextWindow > 0 ? own.contextWindow : ('' as number | ''),
      effort: own?.effort || '',
    }
    Object.assign(myLlmForm, loaded)
    notifySaved('model')
    myInitial.value = {
      provider: loaded.provider,
      model: loaded.model,
      customBaseUrl: loaded.customBaseUrl,
      contextWindow: loaded.contextWindow,
      effort: loaded.effort,
    }
  }

  async function loadMyLlm() {
    const request = ++configRequest
    myLlmLoading.value = true
    myLlmError.value = ''
    try {
      const r = await getMyLlmConfig()
      if (request !== configRequest) return
      if (r.code !== 0 || !r.data) throw new Error(r.message || '读取模型配置失败')
      myWebSearchKey.value = ''
      applySnapshot(r.data)
    } catch (e) {
      if (request === configRequest) myLlmError.value = toErrorText(e, '读取模型配置失败')
    } finally {
      if (request === configRequest) myLlmLoading.value = false
    }
  }

  async function changeTeamWebSearch(id: EntityId, mode: WebSearchMode) {
    if (myWebSearchSaving.value || myLlmSaving.value || !myLlm.value?.webSearchTeams?.[id]?.canManage) return
    const team = myLlm.value.webSearchTeams[id]
    myWebSearchSaving.value = true
    try {
      const r = await setTeamWebSearch(id, mode)
      if (r.code !== 0) throw new Error(r.message)
      // 只合并权限字段，避免覆盖尚未保存的模型和密钥草稿。
      if (myLlm.value) Object.assign(myLlm.value, {
        webSearchTeams: r.data.webSearchTeams,
        webSearchPlatformMode: r.data.webSearchPlatformMode,
        webSearchMasterEnabled: r.data.webSearchMasterEnabled,
      })
      ElMessage.success('已更新「' + team.name + '」的联网检索权限')
    } catch (e) {
      ElMessage.error(toErrorText(e, '团队检索权限保存失败'))
    } finally { myWebSearchSaving.value = false }
  }

  async function toggleMyWebSearch(enabled: boolean) {
    if (myWebSearchSaving.value) return
    myWebSearchSaving.value = true
    try {
      const r = await setMyWebSearch(enabled)
      if (r.code !== 0) throw new Error(r.message || '更新联网检索失败')
      myLlm.value = r.data
      ElMessage.success(enabled ? '已开启联网检索' : '已关闭联网检索')
    } catch (e) {
      ElMessage.error(toErrorText(e, '更新联网检索失败'))
    } finally {
      myWebSearchSaving.value = false
    }
  }

  async function clearSearchCredential() {
    if (myWebSearchSaving.value || !window.confirm('清除个人搜索密钥并关闭联网检索？模型密钥将保留。共用此密钥的语音输入可能需要重新配置。')) return
    myWebSearchSaving.value = true
    try {
      const r = await clearMyWebSearchKey()
      if (r.code !== 0) throw new Error(r.message)
      myLlm.value = r.data
      myWebSearchKey.value = ''
      ElMessage.success('已清除个人搜索密钥并关闭检索')
    } catch (e) { ElMessage.error(toErrorText(e,'清除失败')) }
    finally { myWebSearchSaving.value = false }
  }

  async function saveMyWebSearchKeyValue() {
    const key = myWebSearchKey.value.trim()
    if (!key || myWebSearchSaving.value) return
    myWebSearchSaving.value = true
    try {
      const r = await saveMyWebSearchKey(key)
      if (r.code === 0) {
        myLlm.value = r.data
        myWebSearchKey.value = ''
        ElMessage.success('搜索 API Key 已保存')
      } else {
        ElMessage.error(r.message)
      }
    } catch (e) {
      ElMessage.error(toErrorText(e, '保存失败'))
    } finally {
      myWebSearchSaving.value = false
    }
  }

  async function saveMyLlm() {
    if (!myLlm.value || myLlmSaving.value) return
    if (myLlmForm.provider === 'custom') {
      // 地址必须按当前表单校验：清空后不能借用之前保存的旧地址
      if (!myLlmForm.customBaseUrl.trim()) {
        ElMessage.warning('使用自定义接口地址时，必须填写自有接口地址')
        return
      }
      const savedNow = mySavedOf('custom')
      if (!myLlmForm.apiKey.trim() && !savedNow?.hasKey) {
        ElMessage.warning('使用自定义接口地址时，必须填写自有 API Key')
        return
      }
    }
    const init = myInitial.value
    const body: {
      provider?: string
      model?: string
      apiKey?: string
      customBaseUrl?: string
      contextWindow?: number
      effort?: string
    } = {}
    if (myLlmForm.provider !== init.provider) body.provider = myLlmForm.provider
    // 首次使用：下拉里默认的厂商还没落库，保存时一并写入，避免实际调用仍走部署默认厂商
    if (!myLlm.value?.savedByUser?.provider) body.provider = myLlmForm.provider
    const prior = myLlmForm.provider === init.provider ? init : mySavedOf(myLlmForm.provider)
    if (myLlmForm.model !== (prior?.model || '')) body.model = myLlmForm.model
    if (myLlmForm.customBaseUrl !== (prior?.customBaseUrl || '')) body.customBaseUrl = myLlmForm.customBaseUrl
    if (myLlmForm.contextWindow !== (prior?.contextWindow || '')) {
      body.contextWindow = myLlmForm.contextWindow === '' ? 0 : Number(myLlmForm.contextWindow)
    }
    if (myLlmForm.effort !== (prior?.effort || '')) body.effort = myLlmForm.effort
    if (myLlmForm.apiKey.trim()) body.apiKey = myLlmForm.apiKey.trim()

    if (Object.keys(body).length === 0) {
      ElMessage.info('内容未修改')
      return
    }

    myLlmSaving.value = true
    try {
      const r = await updateMyLlmConfig(body)
      if (r.code === 0) {
        ++configRequest
        myLlmLoading.value = false
        applySnapshot(r.data)
        ElMessage.success('模型配置已保存')
        // 换了厂商/模型后，子专家授权列表也要跟着刷新，否则会继续展示旧厂商的模型
        await loadMyModels()
      } else {
        ElMessage.error(r.message)
      }
    } catch (e) {
      ElMessage.error(toErrorText(e, '保存失败'))
    } finally {
      myLlmSaving.value = false
    }
  }

  async function doResetMyLlm() {
    if (myLlmSaving.value) return
    try {
      await ElMessageBox.confirm(
        '将清空本账号下全部厂商的密钥、模型与参数？只想清某一家时，请用上方列表里该厂商旁的「清空」。'
          + '平台免费模型可用时将按平台配置接续。',
        '清空我的模型配置',
        { type: 'warning', confirmButtonText: '全部清空', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    if (myLlmSaving.value) return
    myLlmSaving.value = true
    try {
      const r = await resetMyLlm()
      if (r.code !== 0) throw new Error(r.message || '清空失败')
      applySnapshot(r.data)
      await loadMyModels()
      ElMessage.success('个人模型配置已清空')
    } catch (e) {
      ElMessage.error(toErrorText(e, '清空失败'))
    } finally { myLlmSaving.value = false }
  }

  /**
   * 只清空某一个厂商（Key / 模型 / 地址 / 窗口 / 强度），其它厂商原样保留。
   *
   * <p>清的恰好是表单正在编辑的厂商时按新快照整体回填；清的是别家时只换快照，
   * 用户在当前厂商上还没保存的输入不能被顺手抹掉。
   */
  async function doResetMyProvider(providerId: string) {
    if (myLlmSaving.value || !providerId) return
    const name = providerName(providerId)
    const isActive = savedProviders.value.find(p => p.id === providerId)?.active === true
    try {
      await ElMessageBox.confirm(
        `只清空 ${name} 已保存的密钥、模型与参数，其它厂商不受影响。`
          + (isActive ? `${name} 是当前使用的厂商，清空后将退回部署默认厂商。` : ''),
        `清空 ${name} 配置`,
        { type: 'warning', confirmButtonText: `清空 ${name}`, cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    if (myLlmSaving.value) return
    myLlmSaving.value = true
    try {
      const r = await resetMyLlmProvider(providerId)
      if (r.code !== 0) throw new Error(r.message || '清空失败')
      if (myLlmForm.provider === providerId) {
        applySnapshot(r.data)
      } else {
        myLlm.value = r.data
        myLlmError.value = ''
      }
      await loadMyModels()
      ElMessage.success(`${name} 配置已清空`)
    } catch (e) {
      ElMessage.error(toErrorText(e, '清空失败'))
    } finally { myLlmSaving.value = false }
  }

  async function doImportGlobal() {
    try {
      await ElMessageBox.confirm(
        '将把旧版全局的厂商、模型、接口地址和 API Key 复制到您的个人配置，复制后仅您本人可用。是否继续？',
        '导入旧全局配置',
        { type: 'warning', confirmButtonText: '确定导入', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    try {
      const r = await importMyLlmFromGlobal()
      if (r.code === 0) {
        await loadMyLlm()
        ElMessage.success('已导入至个人配置')
      } else {
        ElMessage.error(r.message)
      }
    } catch (e) {
      ElMessage.error(toErrorText(e, '导入失败'))
    }
  }

  async function doTestMyLlm() {
    if (myLlmTesting.value || !connectionSaved(true)) return
    const request = ++testRequest
    myLlmTesting.value = true
    myLlmTest.value = null
    try {
      const r = await testMyLlm()
      if (request !== testRequest || modelDirty.value) return
      if (r.code === 0) {
        myLlmTest.value = r.data
        if (r.data.models) myModels.value = r.data.models
      } else {
        ElMessage.error(r.message)
      }
    } catch (e) {
      if (request === testRequest) ElMessage.error(toErrorText(e, '测试失败'))
    } finally {
      if (request === testRequest) myLlmTesting.value = false
    }
  }

  async function doClearMyKey() {
    const provider = myLlm.value?.provider
    if (!provider || myLlmForm.provider !== provider || connectionDirty.value || myLlmSaving.value) return
    try {
      await ElMessageBox.confirm(
        `清除 ${providerName(provider)} 已保存的 API Key？`
          + (provider === 'custom' ? '自定义接口地址也会清除。' : '') + '其他厂商配置不变。',
        '清除我保存的 Key',
        { type: 'warning', confirmButtonText: '确定清除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    if (provider !== myLlm.value?.provider || provider !== myLlmForm.provider || connectionDirty.value || myLlmSaving.value) return
    myLlmSaving.value = true
    try {
      const r = await clearMyLlmKey(provider)
      if (r.code !== 0) throw new Error(r.message || '清除密钥失败')
      applySnapshot(r.data)
      await loadMyModels()
      ElMessage.success('密钥已清除')
    } catch (e) { ElMessage.error(toErrorText(e, '清除密钥失败')) }
    finally { myLlmSaving.value = false }
  }

  return reactive({
    myLlm,
    myLlmForm,
    myLlmLoading,
    myLlmError,
    modelDirty,
    settingsDirty,
    connectionDirty,
    myLlmSaving,
    myLlmTesting,
    myLlmTest,
    myModels,
    myModelWindows,
    myModelsLoading,
    formModels,
    listHint,
    fetchMyModels,
    windowOfModel,
    myWebSearchKey,
    myWebSearchSaving,
    providersOf,
    hasKeyOf,
    formatWindow,
    mySavedOf,
    mySelectedSaved,
    providerName,
    savedProviders,
    myContextWindowHint,
    freeRemainingRequests,
    freeRemainingTokens,
    onMyProviderChange,
    loadMyModels,
    refreshSavedModels: () => loadMyModels(false, true),
    loadMyLlm,
    changeTeamWebSearch,
    toggleMyWebSearch,
    saveMyWebSearchKeyValue, clearSearchCredential,
    saveMyLlm,
    doResetMyLlm,
    doResetMyProvider,
    doImportGlobal,
    doTestMyLlm,
    doClearMyKey,
    snapshot: () => ({ ...myLlmForm }),
  })
}

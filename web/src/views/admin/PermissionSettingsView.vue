<script setup lang="ts">
import { useDraftGuard } from '@/composables/useDraftGuard'
import '@/styles/pages/permissions.css'
import ResourceHeading from "@/components/panel/ResourceHeading.vue"
import { toErrorText } from '@/api/http'
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { listUsers, updateUser, type PlatformUser } from '@/api/user'
import {
  adviseGuardRules,
  approveFullAutoAccessRequest,
  getFullSetting,
  listFullAutoAccessRequests,
  rejectFullAutoAccessRequest,
  revokeFullAutoAccessRequest,
  updateSetting,
  type FullAutoAccessRequestView,
  type GuardRuleSuggestion,
} from '@/api/setting'
import { getLlmConfig, toggleWebSearch, delegateWebSearch } from '@/api/llm'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import NavIcon from '@/components/NavIcon.vue'

type PermTab = 'accounts' | 'policies' | 'fullAuto'
const VALID_TABS: readonly PermTab[] = ['accounts', 'policies', 'fullAuto']
let route: ReturnType<typeof useRoute> | null = null
let router: ReturnType<typeof useRouter> | null = null
try {
  route = useRoute()
  router = useRouter()
} catch {
  route = null
  router = null
}
const activeTab = ref<PermTab>('accounts')
if (route?.query.tab && VALID_TABS.includes(route.query.tab as PermTab)) {
  activeTab.value = route.query.tab as PermTab
}
function selectTab(next: string) {
  if (!VALID_TABS.includes(next as PermTab)) return
  activeTab.value = next as PermTab
  if (route && router && route.query.tab !== next) {
    void router.replace({ query: { ...route.query, tab: next === 'accounts' ? undefined : next } })
  }
}
if (route) {
  watch(
    () => route?.query.tab,
    (tab) => {
      if (tab && VALID_TABS.includes(tab as PermTab)) {
        activeTab.value = tab as PermTab
      }
    },
  )
}

const BASE_MODES = [
  { value: 'plan', label: '只读规划' },
  { value: 'dontAsk', label: '免询问' },
  { value: 'default', label: '默认' },
  { value: 'auto', label: '自动 + AI 自审' },
]
const FULL_AUTO_MODE = { value: 'fullAuto', label: '全自动完全放行' }
const teamFullAutoEnabled = ref(false)
const teamFullAutoSaving = ref(false)
const MODES = computed(() =>
  teamFullAutoEnabled.value ? [...BASE_MODES, FULL_AUTO_MODE] : BASE_MODES,
)

const fullAutoRequests = ref<FullAutoAccessRequestView[]>([])
const fullAutoLoading = ref(false)
const fullAutoError = ref('')
const fullAutoActingId = ref<number | null>(null)
const pendingFullAutoCount = computed(() =>
  fullAutoRequests.value.filter((r) => r.status === 'PENDING').length,
)

const users = ref<PlatformUser[]>([])
const savingId = ref<number | null>(null)
const usersLoading = ref(true)
const usersError = ref('')

const rules = reactive({
  guardAsk: '',
  guardAllow: '',
  guardDeny: '',
})
const rulesSaving = ref(false)
/** 读取成功之前不许保存：初始值全是空串，误保存等于把现有规则清空。 */
const settingsLoaded = ref(false)
const settingsLoading = ref(false)
const settingsError = ref('')

const searchMode = ref<'TEAMS' | 'ENABLED' | 'DISABLED'>('TEAMS')
const webSearchSaving = ref(false)
const webSearchLoaded = ref(false)
const webSearchError = ref('')

/**
 * 轻堡垒机能力。默认全部关闭：这套系统主要面向个人使用，
 * 会话录像、在线监管、文件传输这些是企业/合规场景才需要的。
 */
const fortress = reactive({
  recording: false,
  liveSessions: false,
  sessionLimits: false,
  sessionMaxMinutes: 0,
  allowedHours: '0-24',
  sftp: false,
})
const fortressSaving = ref(false)

const FORTRESS_ITEMS = [
  {
    key: 'recording' as const,
    label: '会话录像',
    desc: '终端回放 · 单场上限 20 MB',
  },
  {
    key: 'liveSessions' as const,
    label: '在线会话监管',
    desc: '查看在线终端 · 强制断开',
  },
  {
    key: 'sessionLimits' as const,
    label: '会话限制',
    desc: '单次时长 · 每日可用时段',
  },
  {
    key: 'sftp' as const,
    label: '文件传输',
    desc: '按权限上传与下载 · 传输审计',
  },
]



function labelOf(value?: string) {
  return [...BASE_MODES, FULL_AUTO_MODE].find((m) => m.value === value)?.label || '未设置'
}

function fmtLogin(iso?: string | null) {
  return iso ? new Date(iso).toLocaleString('zh-CN') : '从未登录'
}

/** 管理员修改/解绑用户邮箱。 */
async function editEmail(u: PlatformUser) {
  try {
    const { value } = await ElMessageBox.prompt(
      '输入要绑定的邮箱；留空表示解绑。该地址会用于找回密码和邮件通知。',
      u.email ? '修改绑定邮箱' : '绑定邮箱',
      {
        inputValue: u.email || '',
        inputPlaceholder: 'name@example.com',
        confirmButtonText: '保存',
        cancelButtonText: '取消',
      },
    )
    const r = await updateUser(u.id, { email: (value || '').trim() })
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success('邮箱已更新')
    await loadUsers()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(toErrorText(e,'保存失败，请重试'))
  }
}

async function loadUsers() {
  usersLoading.value = true
  usersError.value = ''
  try {
    const r = await listUsers()
    if (r.code === 0) users.value = r.data || []
    else usersError.value = r.message || '读取账号失败'
  } catch (e) {
    usersError.value = toErrorText(e, '读取账号失败')
  } finally {
    usersLoading.value = false
  }
}

async function changeLimit(u: PlatformUser, select: HTMLSelectElement) {
  const value = select.value
  if (savingId.value != null) { select.value = u.maxPermissionMode || 'auto'; return }
  savingId.value = u.id
  try {
    const r = await updateUser(u.id, { maxPermissionMode: value })
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    u.maxPermissionMode = value
    ElMessage.success(`已将「${u.nickname || u.username}」的上限设为 ${labelOf(value)}`)
    void loadFullAutoRequests()
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    select.value = u.maxPermissionMode || 'auto'
    savingId.value = null
  }
}

// ---------------- 用 AI 生成护栏规则 ----------------
const aiRequirement = ref('')
const aiThinking = ref(false)
const aiSuggestion = ref<GuardRuleSuggestion | null>(null)
const aiPicked = ref<string[]>([])

const aiGroups = [
  { key: 'deny' as const, label: '永不执行', desc: '任何模式都拒绝' },
  { key: 'ask' as const, label: '必须确认', desc: '危险但有时确实要做' },
  { key: 'allow' as const, label: '预先放行', desc: '仅「免询问」模式使用' },
]

async function askAi() {
  const text = aiRequirement.value.trim()
  if (!text || aiThinking.value) return
  aiThinking.value = true
  aiSuggestion.value = null
  aiPicked.value = []
  try {
    const r = await adviseGuardRules(text)
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    aiSuggestion.value = r.data
    // 默认全选：AI 已经按「宁缺毋滥」生成，管理员取消不需要的即可
    aiPicked.value = aiGroups.flatMap((g) =>
      (r.data[g.key] || []).map((rule) => g.key + '\n' + rule),
    )
  } catch (e) {
    ElMessage.error(toErrorText(e, '生成失败'))
  } finally {
    aiThinking.value = false
  }
}

/** 把勾选的候选追加到对应的规则框里（已有内容保留，不覆盖）。 */
function applyAiRules() {
  const s = aiSuggestion.value
  if (!s) return
  const addTo = { deny: [] as string[], ask: [] as string[], allow: [] as string[] }
  for (const item of aiPicked.value) {
    const [key, rule] = item.split('\n')
    if (key === 'deny' || key === 'ask' || key === 'allow') addTo[key].push(rule)
  }
  const merge = (cur: string, add: string[]) => {
    const lines = cur.split('\n').map((l) => l.trim()).filter(Boolean)
    for (const a of add) if (!lines.includes(a)) lines.push(a)
    return lines.join('\n')
  }
  rules.guardDeny = merge(rules.guardDeny, addTo.deny)
  rules.guardAsk = merge(rules.guardAsk, addTo.ask)
  rules.guardAllow = merge(rules.guardAllow, addTo.allow)
  aiSuggestion.value = null
  aiRequirement.value = ''
  ElMessage.success('已加入规则，确认无误后点「保存规则」生效')
}

// ---------------- 文件权限（按操作细分） ----------------
const FILE_PERMS = [
  { key: 'list', label: '浏览目录', desc: '查看远端目录和文件列表' },
  { key: 'download', label: '下载', desc: '把远端文件下载到本地' },
  { key: 'upload', label: '上传', desc: '把本地文件上传到远端' },
  { key: 'compress', label: '压缩', desc: '在远端打包 tar.gz / zip' },
  { key: 'extract', label: '解压', desc: '在远端解开压缩包' },
] as const

const permTarget = ref<PlatformUser | null>(null)
const permChecked = ref<string[]>([])
const fileDialog = ref<HTMLDialogElement | null>(null)
let filePermTrigger: HTMLElement | null = null

function restoreFilePermFocus() {
  if (permTarget.value) return
  filePermTrigger?.focus()
  filePermTrigger = null
}

function closeFileBackdrop(event: MouseEvent) {
  if (!fileDialog.value || event.target !== fileDialog.value) return
  const bounds = fileDialog.value.getBoundingClientRect()
  if (event.clientX < bounds.left || event.clientX > bounds.right || event.clientY < bounds.top || event.clientY > bounds.bottom) closeFilePerms()
}

watch(permTarget, async (target) => {
  if (!target) return
  await nextTick()
  fileDialog.value?.showModal?.()
})

function permsOf(u: PlatformUser): string[] {
  if (u.fileAccess === false) return []
  const raw = u.filePerms
  if (!raw) return FILE_PERMS.map((p) => p.key)
  return raw.split(',').map((s) => s.trim()).filter(Boolean)
}

function permSummary(u: PlatformUser): string {
  const n = permsOf(u).length
  if (n === 0) return '未授权'
  if (n === FILE_PERMS.length) return '全部'
  return `${n} 项`
}

function openFilePerms(u: PlatformUser) {
  // 保存中不允许换目标，避免勾选状态与正在提交的请求不一致。
  if (permSaving.value) return
  filePermTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : null
  permTarget.value = u
  permChecked.value = [...permsOf(u)]
}

/** 实时勾选只改界面状态；提交时一律按 permChecked 当时的快照生成。 */
function togglePerm(key: string) {
  if (permSaving.value) return
  const i = permChecked.value.indexOf(key)
  if (i >= 0) permChecked.value.splice(i, 1)
  else permChecked.value.push(key)
}

/** 保存中的标记单独一份：它同时要锁住弹窗里的勾选，savingId 只用于行内下拉。 */
const permSaving = ref(false)

/**
 * 提交文件权限。
 *
 * <p>目标用户与勾选项在点击的瞬间定格：之后弹窗被关闭、切到别的用户或继续勾选，
 * 都不会改变这次请求提交的对象与内容，回调也只写回那个用户自己的行。
 */
async function clickFilePerm() {
  const target = permTarget.value
  if (!target || savingId.value || permSaving.value) return
  const userId = target.id
  const perms = FILE_PERMS.filter((p) => permChecked.value.includes(p.key))
    .map((p) => p.key).join(',')
  permSaving.value = true
  savingId.value = userId
  try {
    const resp = await updateUser(userId, { filePerms: perms })
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    const u = users.value.find((x) => x.id === userId)
    if (u) {
      u.filePerms = perms
      u.fileAccess = perms.length > 0
    }
    ElMessage.success('文件权限已更新')
    // 只有还停在同一个用户上才关弹窗；已经切走的话保持现状，不打断新的操作
    if (permTarget.value?.id === userId) permTarget.value = null
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    permSaving.value = false
    savingId.value = null
  }
}

function closeFilePerms() {
  if (permSaving.value) return
  permTarget.value = null
}

async function loadSettings() {
  settingsLoading.value = true
  settingsError.value = ''
  try {
    const r = await getFullSetting()
    if (r.code !== 0) {
      settingsError.value = r.message || '读取系统设置失败'
      return
    }
    applySettings(r.data as unknown as Record<string, unknown>)
    settingsLoaded.value = true
  } catch (e) {
    settingsError.value = toErrorText(e, '读取系统设置失败')
  } finally {
    settingsLoading.value = false
  }
}

const draftGuard = useDraftGuard({rules: () => ({...rules}), fortress: () => ({...fortress})})

function applySettings(d: Record<string, unknown>) {
  rules.guardAsk = String(d.guardAsk || '')
  rules.guardAllow = String(d.guardAllow || '')
  rules.guardDeny = String(d.guardDeny || '')
  fortress.recording = String(d['fortress.recording_enabled']) === 'true'
  fortress.liveSessions = String(d['fortress.live_sessions_enabled']) === 'true'
  fortress.sessionLimits = String(d['fortress.session_limits_enabled']) === 'true'
  fortress.sessionMaxMinutes = Number(d['fortress.session_max_minutes'] || 0) || 0
  fortress.allowedHours = String(d['fortress.allowed_hours'] || '0-24')
  fortress.sftp = String(d['fortress.sftp_enabled']) === 'true'
  teamFullAutoEnabled.value =
    d.teamFullAutoEnabled === true || String(d['agent.team_full_auto_enabled']) === 'true'
  draftGuard.markAllSaved()
}

async function toggleTeamFullAuto() {
  if (saveBlocked() || teamFullAutoSaving.value) return
  const next = !teamFullAutoEnabled.value
  if (next) {
    try {
      await ElMessageBox.confirm(
        '开启后，团队成员可申请「全自动完全放行」权限，经平台管理员逐一审批通过后才开放使用。该模式会跳过 AI 自审与弹窗，每次写操作仍强制校验目标主机已开启「文件版本」自动保护。',
        '开启团队版「全自动完全放行」',
        { type: 'warning', confirmButtonText: '确认开启', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
  }
  teamFullAutoSaving.value = true
  try {
    const r = await updateSetting({ teamFullAutoEnabled: next })
    if (r.code !== 0) {
      ElMessage.error(r.message || '操作失败')
      return
    }
    teamFullAutoEnabled.value = next
    ElMessage.success(next ? '已开启团队版「全自动完全放行」（按成员审批开放）' : '已关闭团队版「全自动完全放行」')
  } catch (e) {
    ElMessage.error(toErrorText(e, '操作失败'))
  } finally {
    teamFullAutoSaving.value = false
  }
}

async function loadFullAutoRequests() {
  if (typeof listFullAutoAccessRequests !== 'function') return
  fullAutoLoading.value = true
  fullAutoError.value = ''
  try {
    const r = await listFullAutoAccessRequests('ALL')
    if (r && r.code === 0) {
      fullAutoRequests.value = r.data?.items || []
    } else if (r) {
      fullAutoError.value = r.message || '读取放行权限申请失败'
    }
  } catch (e) {
    fullAutoError.value = toErrorText(e, '读取放行权限申请失败')
  } finally {
    fullAutoLoading.value = false
  }
}

async function onApproveFullAuto(req: FullAutoAccessRequestView) {
  if (fullAutoActingId.value) return
  try {
    const { value } = await ElMessageBox.prompt(
      `批准「${req.username}」使用全自动完全放行模式。输入授权小时数（0 或留空表示长期，直到管理员收回）：`,
      '批准全自动完全放行权限',
      {
        inputValue: req.requestedHours ? String(req.requestedHours) : '24',
        inputPlaceholder: '例如 24（小时），0 表示长期',
        confirmButtonText: '批准开通',
        cancelButtonText: '取消',
      },
    )
    const raw = (value || '').trim()
    const hours = raw === '' ? 0 : Number(raw)
    if (!Number.isInteger(hours) || hours < 0 || hours > 8760) {
      ElMessage.warning('请输入 0–8760 之间的整数小时数')
      return
    }
    fullAutoActingId.value = req.id
    const r = await approveFullAutoAccessRequest(req.id, { hours })
    if (r.code !== 0) {
      ElMessage.error(r.message || '审批失败')
      return
    }
    ElMessage.success(`已批准「${req.username}」的全自动完全放行权限`)
    await Promise.all([loadFullAutoRequests(), loadUsers()])
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(toErrorText(e,'保存失败，请重试'))
  } finally {
    fullAutoActingId.value = null
  }
}

async function onRejectFullAuto(req: FullAutoAccessRequestView) {
  if (fullAutoActingId.value) return
  try {
    const { value } = await ElMessageBox.prompt(
      `拒绝「${req.username}」的全自动完全放行申请，可填写拒绝原因：`,
      '拒绝申请',
      { inputPlaceholder: '可选：说明原因', confirmButtonText: '确认拒绝', cancelButtonText: '取消' },
    )
    fullAutoActingId.value = req.id
    const r = await rejectFullAutoAccessRequest(req.id, (value || '').trim())
    if (r.code !== 0) {
      ElMessage.error(r.message || '操作失败')
      return
    }
    ElMessage.success('已拒绝申请')
    await loadFullAutoRequests()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(toErrorText(e,'保存失败，请重试'))
  } finally {
    fullAutoActingId.value = null
  }
}

async function onRevokeFullAuto(req: FullAutoAccessRequestView) {
  if (fullAutoActingId.value) return
  try {
    await ElMessageBox.confirm(
      `确定收回「${req.username}」的全自动完全放行权限吗？收回后该账号的执行模式上限将立刻恢复为「自动 + AI 自审」。`,
      '收回权限',
      { type: 'warning', confirmButtonText: '确认收回', cancelButtonText: '取消' },
    )
    fullAutoActingId.value = req.id
    const r = await revokeFullAutoAccessRequest(req.id, '平台管理员手动收回')
    if (r.code !== 0) {
      ElMessage.error(r.message || '收回失败')
      return
    }
    ElMessage.success(`已收回「${req.username}」的全自动完全放行权限`)
    await Promise.all([loadFullAutoRequests(), loadUsers()])
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(toErrorText(e,'保存失败，请重试'))
  } finally {
    fullAutoActingId.value = null
  }
}

function fullAutoStatusLabel(r: FullAutoAccessRequestView) {
  if (r.status === 'PENDING') return '待审批'
  if (r.status === 'APPROVED') return r.expired ? '已过期' : '已生效'
  if (r.status === 'REJECTED') return '已拒绝'
  if (r.status === 'REVOKED') return '已收回'
  return '已撤回'
}

function saveBlocked() {
  if (!settingsLoaded.value) {
    ElMessage.warning('当前配置尚未加载完成，请重新加载后再保存')
    return true
  }
  return false
}

async function saveFortress() {
  if (saveBlocked() || fortressSaving.value) return
  const minutes = fortress.sessionMaxMinutes
  const span = /^(\d{1,2})-(\d{1,2})$/.exec(fortress.allowedHours.trim().replace(/[–—]/g,'-'))
  if (!Number.isInteger(minutes) || minutes < 0 || minutes > 1440 || !span || +span[1]! >= +span[2]! || +span[2]! > 24) {
    ElMessage.warning('时长须为 0 至 1440 的整数，时段示例 8-20')
    return
  }
  fortress.allowedHours = span[0]
  fortressSaving.value = true
  try {
    const r = await updateSetting({
      fortressRecording: fortress.recording,
      fortressLiveSessions: fortress.liveSessions,
      fortressSessionLimits: fortress.sessionLimits,
      fortressSessionMaxMinutes: fortress.sessionMaxMinutes,
      fortressAllowedHours: fortress.allowedHours,
      fortressSftp: fortress.sftp,
    })
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    draftGuard.markSaved('fortress')
    ElMessage.success('轻堡垒机设置已保存，立即生效')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    fortressSaving.value = false
  }
}

async function saveRules() {
  if (saveBlocked() || rulesSaving.value) return
  rulesSaving.value = true
  try {
    const r = await updateSetting({
      guardAsk: rules.guardAsk,
      guardAllow: rules.guardAllow,
      guardDeny: rules.guardDeny,
    })
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    draftGuard.markSaved('rules')
    ElMessage.success('命令权限规则已保存')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    rulesSaving.value = false
  }
}

async function loadWebSearch() {
  webSearchError.value = ''
  try {
    const r = await getLlmConfig()
    if (r.code === 0) {
      searchMode.value = r.data.webSearchPlatformMode ?? (r.data.webSearchRawEnabled ? 'ENABLED' : 'DISABLED')
      webSearchLoaded.value = true
    } else {
      webSearchError.value = r.message || '读取联网检索设置失败'
    }
  } catch (e) {
    webSearchError.value = toErrorText(e, '读取联网检索设置失败')
  }
}

const searchLevels = [
  { value:'TEAMS', text:'由组长决定', hint:'本组需明确开放。未设置的团队和个人主机默认关闭。' },
  { value:'ENABLED', text:'默认开放', hint:'未单独关闭的团队和个人主机可使用。成员仍需自行开启。' },
  { value:'DISABLED', text:'全部关闭', hint:'所有团队暂停联网检索，保留各组已选策略。' },
] as const
async function setPlatformSearch(next: typeof searchMode.value) {
  if (webSearchSaving.value || !webSearchLoaded.value || searchMode.value === next) return
  webSearchSaving.value = true
  try {
    const r = await (next === 'TEAMS' ? delegateWebSearch() : toggleWebSearch(next === 'ENABLED'))
    if (r.code !== 0) throw new Error(r.message)
    searchMode.value = r.data?.webSearchPlatformMode ?? next
    ElMessage.success('平台联网检索策略已更新')
  } catch (e) {
    ElMessage.error(toErrorText(e, '策略保存失败'))
  } finally {
    webSearchSaving.value = false
  }
}
function revealSearch() {
  if (route?.hash === '#web-search-policy') void nextTick(() =>
    document.getElementById('web-search-policy')?.scrollIntoView?.({ block:'center' }))
}
watch(() => route?.fullPath, revealSearch)

const ruleFields = [
  { key: 'guardAsk' as const, id: 'permissionsettingsview-field-1', label: '必须确认', hint: '执行前审批', placeholder: 'systemctl restart\ndocker restart', tone: 'ask' },
  { key: 'guardAllow' as const, id: 'permissionsettingsview-field-2', label: '预先放行', hint: '仅免询问模式', placeholder: '每行一条普通写操作', tone: 'allow' },
  { key: 'guardDeny' as const, id: 'permissionsettingsview-field-3', label: '永不执行', hint: '所有模式拒绝', placeholder: '每行一条禁止执行的命令', tone: 'deny' },
]
const ruleCount = (value: string) => value.split('\n').filter((line) => line.trim()).length
const totalRules = computed(() => ruleFields.reduce((total, field) => total + ruleCount(rules[field.key]), 0))
const fortressEnabledCount = computed(() =>
  FORTRESS_ITEMS.filter((item) => fortress[item.key]).length,
)
const permTabs = computed(() => [
  { key: 'accounts', label: '账号权限', count: users.value.length || undefined },
  { key: 'policies', label: '命令规则与安全策略', count: totalRules.value || undefined },
  { key: 'fullAuto', label: '全自动放行审批', count: pendingFullAutoCount.value || undefined },
])
const userSearch = ref('')
const filteredUsers = computed(() => {
  const kw = userSearch.value.trim().toLowerCase()
  if (!kw) return users.value
  return users.value.filter((u) =>
    `${u.username} ${u.nickname || ''} ${u.email || ''}`.toLowerCase().includes(kw),
  )
})
const AI_RULE_PRESETS = [
  '禁止删库、清空数据目录或递归删除根目录',
  '重启 Nginx、Docker、MySQL 等核心服务前必须确认',
  '允许只读查看磁盘、内存与服务状态命令在免询问模式放行',
]

onMounted(async () => {
  await Promise.all([loadUsers(), loadSettings(), loadWebSearch(), loadFullAutoRequests()])
  revealSearch()
})
</script>

<template>
  <div class="sk-page perm-page">
    <div class="sk-body permission-body">
      <ResourceHeading title="用户权限">
        <template #badge>
              <button type="button" class="ps-pill ps-pill-btn" @click="selectTab('accounts')">{{ users.length }} 个账号</button>
              <button type="button" class="ps-pill ps-pill-btn is-accent" @click="selectTab('policies')">{{ totalRules }} 条护栏规则</button>
              <button type="button" class="ps-pill ps-pill-btn" @click="selectTab('policies')">轻堡垒机 {{ fortressEnabledCount }} / {{ FORTRESS_ITEMS.length }}</button>
              <button v-if="pendingFullAutoCount" type="button" class="ps-pill ps-pill-btn is-warn" @click="selectTab('fullAuto')">{{ pendingFullAutoCount }} 条全自动放行待审批</button></template>
        <template #meta>精细控制账号审批模式上限、远程文件细粒度权限、AI 辅助护栏规则与轻堡垒机能力</template>
      </ResourceHeading>

      <ModuleTabs
        :model-value="activeTab"
        :tabs="permTabs"
        aria-label="用户权限分区"
        @update:model-value="selectTab"
      />

      <PanelCard v-show="activeTab === 'accounts'" title="账号权限" class="account-panel" flush>
        <template #actions>
          <input v-model="userSearch" type="search" class="ps-search" placeholder="搜索账号、昵称或邮箱…" aria-label="搜索账号权限" />
          <span class="section-meta">{{ users.length }} 个账号</span>
        </template>
        <PanelState v-if="usersError" kind="error" title="读取账号失败" :message="usersError" @retry="loadUsers" />
        <div v-else class="account-table-wrap" :aria-busy="usersLoading">
          <table class="perm-table compact-accounts">
            <thead>
              <tr>
                <th scope="col">账号</th>
                <th scope="col">邮箱</th>
                <th scope="col">角色</th>
                <th scope="col">审批模式上限</th>
                <th scope="col">文件管理</th>
                <th scope="col">最近登录</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="u in filteredUsers" :key="u.id" :class="{ 'is-saving': savingId === u.id }">
                <td data-field="账号">
                  <div class="account-identity">
                    <span class="account-avatar" aria-hidden="true">{{ (u.nickname || u.username).slice(0, 1).toUpperCase() }}</span>
                    <div><div class="uname">{{ u.nickname || u.username }}</div><div class="ulogin">{{ u.username }}</div></div>
                  </div>
                </td>
                <td data-field="邮箱">
                  <div class="email-cell">
                    <span class="secondary">{{ u.email || '未绑定' }}</span>
                    <button type="button" class="mail-edit" :aria-label="`${u.nickname || u.username}：${u.email ? '修改' : '绑定'}邮箱`" @click="editEmail(u)">{{ u.email ? '修改' : '绑定' }}</button>
                  </div>
                </td>
                <td data-field="角色"><span class="role-label" :class="{ admin: u.role === 'ADMIN' }">{{ u.role === 'ADMIN' ? '管理员' : '普通用户' }}</span></td>
                <td data-field="审批模式上限">
                  <span v-if="u.role === 'ADMIN'" class="unlimited">不受限</span>
                  <div v-else class="mode-control">
                    <select class="mode-select" :value="u.maxPermissionMode || 'auto'" :disabled="savingId === u.id" :aria-label="`${u.nickname || u.username}的审批模式上限（选择后立即保存）`" @change="changeLimit(u, $event.target as HTMLSelectElement)">
                      <option v-for="m in MODES" :key="m.value" :value="m.value">{{ m.label }}</option>
                    </select>
                    <span v-if="savingId === u.id" class="saving-dot" role="status" aria-label="保存中" />
                  </div>
                </td>
                <td data-field="文件管理">
                  <button type="button" class="perm-btn" :class="{ on: permsOf(u).length > 0 }" :disabled="savingId === u.id" :aria-label="`${u.nickname || u.username}的文件管理权限：${permSummary(u)}`" @click="openFilePerms(u)">
                    {{ permSummary(u) }}<span class="chevron" aria-hidden="true">›</span>
                  </button>
                </td>
                <td data-field="最近登录" class="last-login">{{ fmtLogin(u.lastLoginAt) }}</td>
              </tr>
              <tr v-if="!filteredUsers.length"><td colspan="6" class="empty">{{ usersLoading ? '正在读取账号…' : '暂无用户' }}</td></tr>
            </tbody>
          </table>
        </div>
      </PanelCard>

      <div v-show="activeTab === 'fullAuto'" class="full-auto-tab-stack">
        <div class="full-auto-status-banner">
          <div class="full-auto-banner-copy">
            <strong>团队版「全自动完全放行」总开关：</strong>
            <span class="req-badge" :class="teamFullAutoEnabled ? 'approved' : 'pending'">
              {{ !settingsLoaded ? '读取中…' : teamFullAutoEnabled ? '已开启（按成员审批开放）' : '已关闭（默认）' }}
            </span>
            <span class="section-meta">开启后成员可提交权限申请；目标主机执行写操作前仍强制要求开启「文件版本」自动保护。</span>
          </div>
          <div class="full-auto-banner-actions">
            <button type="button" class="btn-ghost req-btn" :disabled="teamFullAutoSaving || !settingsLoaded" @click="toggleTeamFullAuto">
              {{ teamFullAutoSaving ? '处理中…' : teamFullAutoEnabled ? '关闭总开关' : '立即开启总开关' }}
            </button>
            <button type="button" class="btn-ghost req-btn" @click="selectTab('policies')">前往安全策略</button>
          </div>
        </div>

        <PanelCard title="全自动完全放行权限审批" class="account-panel" flush>
        <template #actions>
          <span class="section-meta">{{ pendingFullAutoCount }} 条待审批 · 共 {{ fullAutoRequests.length }} 条</span>
          <button type="button" class="btn-ghost" :disabled="fullAutoLoading" @click="loadFullAutoRequests">刷新</button>
        </template>
        <PanelState v-if="fullAutoError" kind="error" title="读取申请列表失败" :message="fullAutoError" @retry="loadFullAutoRequests" />
        <div v-else class="account-table-wrap" :aria-busy="fullAutoLoading">
          <table class="perm-table">
            <thead>
              <tr>
                <th scope="col">成员</th>
                <th scope="col">申请理由</th>
                <th scope="col">状态</th>
                <th scope="col">有效期 / 审批人</th>
                <th scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="req in fullAutoRequests" :key="req.id">
                <td><span class="uname">{{ req.username }}</span><div class="ulogin">{{ fmtLogin(req.createdAt) }}</div></td>
                <td class="reason-cell">{{ req.reason }}</td>
                <td><span class="req-badge" :class="req.status.toLowerCase()">{{ fullAutoStatusLabel(req) }}</span></td>
                <td>
                  <span class="secondary">{{ req.expiresAt ? fmtLogin(req.expiresAt) : (req.status === 'APPROVED' ? '长期（直到收回）' : '—') }}</span>
                  <div v-if="req.reviewerName" class="ulogin">审批：{{ req.reviewerName }}</div>
                </td>
                <td>
                  <div class="req-actions">
                    <template v-if="req.status === 'PENDING'">
                      <button type="button" class="btn-primary req-btn" :disabled="!teamFullAutoEnabled || fullAutoActingId === req.id" @click="onApproveFullAuto(req)">批准</button>
                      <button type="button" class="btn-ghost req-btn" :disabled="fullAutoActingId === req.id" @click="onRejectFullAuto(req)">拒绝</button>
                    </template>
                    <button v-else-if="req.status === 'APPROVED' && req.active" type="button" class="btn-ghost req-btn" :disabled="fullAutoActingId === req.id" @click="onRevokeFullAuto(req)">收回</button>
                    <span v-else class="secondary">—</span>
                  </div>
                </td>
              </tr>
              <tr v-if="!fullAutoRequests.length">
                <td colspan="5" class="empty">
                  {{ fullAutoLoading ? '正在读取审批记录…' : (teamFullAutoEnabled ? '暂无成员申请记录' : '团队版「全自动完全放行」当前处于默认关闭状态，开启上方总开关后成员可提交申请') }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </PanelCard>
      </div>

      <Transition name="permission-dialog" @after-leave="restoreFilePermFocus">
        <dialog v-if="permTarget" ref="fileDialog" class="perm-dialog" aria-labelledby="file-permission-title" :aria-busy="permSaving" @cancel.prevent="closeFilePerms" @click="closeFileBackdrop">
          <div class="perm-dialog-head">
            <div><h2 id="file-permission-title">文件管理权限</h2><span class="secondary">{{ permTarget.nickname || permTarget.username }}</span></div>
            <button type="button" class="perm-close" aria-label="关闭文件权限" :disabled="permSaving" @click="closeFilePerms">×</button>
          </div>
          <div class="perm-list">
            <label v-for="p in FILE_PERMS" :key="p.key" class="perm-item" :class="{ selected: permChecked.includes(p.key) }">
              <input type="checkbox" :checked="permChecked.includes(p.key)" :disabled="permSaving" @change="togglePerm(p.key)" />
              <span class="perm-label">{{ p.label }}<span class="perm-desc">{{ p.desc }}</span></span>
            </label>
          </div>
          <div class="perm-actions">
            <button type="button" class="btn-ghost" :disabled="permSaving" @click="permChecked = []">全不选</button>
            <button type="button" class="btn-ghost" :disabled="permSaving" @click="permChecked = FILE_PERMS.map((p) => p.key)">全选</button>
            <button type="button" class="btn-primary" :disabled="permSaving" @click="clickFilePerm">{{ permSaving ? '保存中…' : '保存' }}</button>
          </div>
        </dialog>
      </Transition>

      <div v-show="activeTab === 'policies'" class="permission-workspace">
        <PanelCard title="命令规则" class="rules-panel">
          <template #actions><span class="section-meta">{{ totalRules }} 条规则</span></template>
          <PanelState v-if="settingsError" kind="error" title="读取系统设置失败" :message="settingsError" @retry="loadSettings" />
          <form v-else aria-label="命令权限规则" :aria-busy="settingsLoading || rulesSaving" @submit.prevent="saveRules">
            <div class="section-context"><span>每行一条 · 仅部署变更生效</span><span>规则只加严</span></div>
            <div class="rule-grid">
              <div v-for="field in ruleFields" :key="field.key" class="rule-editor" :class="field.tone">
                <div class="rule-heading"><label :for="field.id">{{ field.label }}</label><span class="rule-count">{{ ruleCount(rules[field.key]) }}</span></div>
                <span class="rule-scope">{{ field.hint }}</span>
                <textarea :id="field.id" v-model="rules[field.key]" :name="field.key" class="rule-input" rows="7" :placeholder="field.placeholder" :disabled="settingsLoading || !settingsLoaded" spellcheck="false" autocapitalize="none" autocorrect="off" />
              </div>
            </div>

            <div class="ai-rule">
              <div class="ai-rule-head"><NavIcon name="robot" :size="16" /><label for="ai-rule-requirement">AI 生成规则</label><span class="section-meta">生成后审核，保存后生效</span></div>
              <div class="ai-rule-presets">
                <button v-for="p in AI_RULE_PRESETS" :key="p" type="button" class="ai-preset-chip" :disabled="aiThinking || !settingsLoaded" @click="aiRequirement = p">{{ p }}</button>
              </div>
              <div class="ai-rule-row">
                <input id="ai-rule-requirement" v-model="aiRequirement" name="requirement" class="ai-rule-input" placeholder="例如：重启 Nginx 前必须确认" :disabled="aiThinking || settingsLoading || !settingsLoaded" @keydown.enter="if (!$event.isComposing) { $event.preventDefault(); askAi() }" />
                <button type="button" class="btn-ghost" :disabled="aiThinking || !aiRequirement.trim() || !settingsLoaded" @click="askAi"><span v-if="aiThinking" class="saving-dot" aria-hidden="true" />{{ aiThinking ? '生成中…' : '生成' }}</button>
              </div>
              <Transition name="permission-reveal">
                <div v-if="aiSuggestion" class="ai-suggest" aria-live="polite">
                  <p v-if="aiSuggestion.explain" class="ai-explain">{{ aiSuggestion.explain }}</p>
                  <div v-for="group in aiGroups" :key="group.key" class="ai-group">
                    <template v-if="aiSuggestion[group.key].length">
                      <div class="ai-group-head"><strong>{{ group.label }}</strong><span>{{ group.desc }}</span></div>
                      <label v-for="rule in aiSuggestion[group.key]" :key="group.key + rule" class="ai-item"><input v-model="aiPicked" type="checkbox" :value="group.key + '\n' + rule" /><code>{{ rule }}</code></label>
                    </template>
                  </div>
                  <div class="ai-actions"><button type="button" class="btn-ghost" @click="aiSuggestion = null">放弃</button><button type="button" class="btn-ghost" :disabled="!aiPicked.length" @click="applyAiRules">加入规则（{{ aiPicked.length }} 条）</button></div>
                </div>
              </Transition>
            </div>
            <div class="panel-footer"><button type="submit" class="btn-primary" :disabled="rulesSaving || settingsLoading || !settingsLoaded"><span v-if="rulesSaving" class="saving-dot" aria-hidden="true" />{{ rulesSaving ? '保存中…' : '保存规则' }}</button></div>
          </form>
        </PanelCard>

        <div class="capability-column">
          <PanelCard title="全自动完全放行（团队版）" class="full-auto-panel">
            <div class="setting-row web-search-row">
              <span class="capability-icon"><NavIcon name="terminal" :size="20" /></span>
              <div class="setting-copy">
                <span class="setting-label">按成员审批开放</span>
                <span class="setting-detail" role="status">
                  {{ !settingsLoaded ? '读取中…' : teamFullAutoSaving ? '保存中…' : teamFullAutoEnabled ? '已开启（成员需审批）' : '已关闭（默认）' }}
                </span>
              </div>
              <button
                type="button"
                class="toggle-switch"
                role="switch"
                :aria-checked="teamFullAutoEnabled"
                :aria-label="teamFullAutoEnabled ? '关闭团队版全自动完全放行' : '开启团队版全自动完全放行'"
                :disabled="teamFullAutoSaving || !settingsLoaded"
                @click="toggleTeamFullAuto"
              ><span /></button>
            </div>
            <div class="billing-note">默认关闭；开启后成员须经平台管理员审批通过，且目标主机必须开启「文件版本」自动保护。</div>
          </PanelCard>

          <PanelCard title="联网检索" class="search-panel">
            <PanelState v-if="webSearchError" kind="error" title="读取联网检索失败" :message="webSearchError" @retry="loadWebSearch" />
            <template v-else>
              <section id="web-search-policy" tabindex="-1" aria-label="平台联网检索策略">
                <div class="policy-levels">
                  <button v-for="level in searchLevels" :key="level.value" :data-mode="level.value" type="button"
                    :disabled="!webSearchLoaded || webSearchSaving" :aria-pressed="searchMode === level.value"
                    @click="setPlatformSearch(level.value)">{{ level.text }}</button>
                </div>
                <p role="status">{{ webSearchSaving ? '正在保存…' : searchLevels.find(level => level.value === searchMode)?.hint }}</p>
                <small>组长在「模型设置」管理本组权限。检索使用成员自己的 DeepSeek 密钥。</small>
              </section>
            </template>
          </PanelCard>

          <PanelCard title="轻堡垒机" class="fortress-panel">
            <PanelState v-if="settingsError" kind="error" title="读取系统设置失败" :message="settingsError" @retry="loadSettings" />
            <form v-else aria-label="轻堡垒机设置" :aria-busy="settingsLoading || fortressSaving" @submit.prevent="saveFortress">
              <div class="fortress-list">
                <div v-for="item in FORTRESS_ITEMS" :key="item.key" class="fortress-item">
                  <label class="setting-row fortress-row" :for="`fortress-${item.key}`">
                    <span class="setting-copy"><span class="setting-label">{{ item.label }}</span><span class="setting-detail">{{ item.desc }}</span></span>
                    <span class="toggle-control"><input :id="`fortress-${item.key}`" v-model="fortress[item.key]" type="checkbox" role="switch" :aria-label="item.label" :disabled="settingsLoading || fortressSaving || !settingsLoaded" :aria-controls="item.key === 'sessionLimits' ? 'fortress-limits' : undefined" /><span class="toggle-switch" aria-hidden="true"><span /></span></span>
                  </label>
                  <Transition name="permission-reveal">
                    <div v-if="item.key === 'sessionLimits' && fortress.sessionLimits" id="fortress-limits" class="fortress-limits">
                      <label class="fortress-field" for="session-max-minutes">单次最长 · 分钟<input id="session-max-minutes" v-model.number="fortress.sessionMaxMinutes" name="sessionMaxMinutes" type="number" min="0" max="1440" :disabled="fortressSaving" /><span>0 为不限</span></label>
                      <label class="fortress-field" for="session-allowed-hours">每日可用时段<input id="session-allowed-hours" v-model="fortress.allowedHours" name="allowedHours" type="text" placeholder="8-20" :disabled="fortressSaving" /><span>0-24 为全天</span></label>
                    </div>
                  </Transition>
                </div>
              </div>
              <div class="panel-footer"><button type="submit" class="btn-ghost" :disabled="fortressSaving || settingsLoading || !settingsLoaded"><span v-if="fortressSaving" class="saving-dot" aria-hidden="true" />{{ fortressSaving ? '保存中…' : '保存设置' }}</button></div>
            </form>
          </PanelCard>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.ps-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding: 16px 20px;
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: linear-gradient(120deg, color-mix(in srgb, var(--accent-soft) 55%, var(--bg-card)) 0%, var(--bg-card) 60%);
  box-shadow: var(--shadow-card);
}
.ps-hero-left { display: flex; align-items: center; gap: 14px; min-width: 0; }
.ps-hero-ico {
  width: 44px;
  height: 44px;
  flex: none;
  border-radius: 11px;
  background: linear-gradient(135deg, var(--accent) 0%, #3b82f6 100%);
  color: #fff;
  display: grid;
  place-items: center;
  box-shadow: 0 6px 14px rgb(0 94 235 / 0.22);
}
.ps-hero-title { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.ps-hero-title h1 { margin: 0; font-size: 18px; font-weight: 650; color: var(--text); }
.ps-hero-left p { margin: 4px 0 0; font-size: 12.5px; color: var(--text-muted); }
.ps-pill { padding: 2px 9px; border-radius: 999px; background: var(--bg-card); border: 1px solid var(--border); color: var(--text-muted); font-size: 12px; font-weight: 500; }
.ps-pill-btn { font-family: inherit; cursor: pointer; transition: border-color var(--dur-fast), background-color var(--dur-fast), color var(--dur-fast); }
.ps-pill-btn:hover { border-color: var(--accent); color: var(--accent); }
.ps-pill.is-accent { border-color: var(--accent-border); background: var(--accent-soft); color: var(--accent); font-weight: 600; }
.ps-pill.is-warn { border-color: var(--warn); background: color-mix(in srgb, var(--warn) 12%, transparent); color: var(--warn); font-weight: 600; }
.full-auto-tab-stack { display: flex; flex-direction: column; gap: 12px; }
.full-auto-status-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 16px;
  border: 1px solid var(--card-border);
  border-radius: 6px;
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
}
.full-auto-banner-copy { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 13px; color: var(--text); }
.full-auto-banner-actions { display: flex; align-items: center; gap: 8px; flex: none; }
.reason-cell { white-space: normal; max-width: 340px; line-height: 1.5; }
.req-badge { display: inline-flex; padding: 2px 8px; border-radius: 999px; font-size: 12px; font-weight: 500; background: var(--bg-subtle); color: var(--text-muted); }
.req-badge.pending { background: color-mix(in srgb, var(--warn) 15%, transparent); color: var(--warn); }
.req-badge.approved { background: color-mix(in srgb, var(--success) 15%, transparent); color: var(--success-text, var(--success)); }
.req-badge.rejected, .req-badge.revoked { background: color-mix(in srgb, var(--danger) 12%, transparent); color: var(--danger); }
.req-actions { display: flex; gap: 6px; align-items: center; }
.req-btn { min-height: 30px; padding: 0 11px; font-size: 12px; }
.ps-search { width: 210px; height: 30px; padding: 0 10px; border: 1px solid var(--border-strong); border-radius: 6px; background: var(--bg-input); color: var(--text); font: inherit; font-size: 12.5px; }
.ps-search:focus { outline: none; border-color: var(--accent); }
.ai-rule-presets { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 10px; }
.ai-preset-chip { padding: 3px 10px; border: 1px solid var(--accent-border); border-radius: 999px; background: var(--bg-card); color: var(--text-muted); font: inherit; font-size: 12px; cursor: pointer; }
.ai-preset-chip:hover:not(:disabled) { border-color: var(--accent); color: var(--accent); background: var(--accent-soft); }

.perm-page { font-size: 14px; }
.permission-body { gap: 12px; container: permissions / inline-size; }
.permission-body > * { animation: none; }
.permission-body :deep(.p-card) { border-radius: 6px; box-shadow: var(--shadow-card); }
.permission-body :deep(.p-card-head) { padding: 16px 20px 0; }
.permission-body :deep(.p-card-body) { padding: 16px 20px 20px; }
.account-panel :deep(.p-card-head) { padding: 16px 20px; border-bottom: 1px solid var(--border); }
.account-panel :deep(.p-card-body) { padding: 0; }
.section-meta, .section-context, .rule-scope, .rule-count, .setting-detail, .billing-note { color: var(--text-faint); font-size: 12px; line-height: 1.6; }
.secondary { color: var(--text-muted); }
.account-table-wrap { overflow-x: auto; }
.perm-table { width: 100%; border-collapse: collapse; text-align: left; white-space: nowrap; }
.perm-table th { height: 44px; background: var(--bg-subtle); color: var(--text-muted); font-size: 13.5px; font-weight: 500; }
.perm-table th, .perm-table td { padding: 12px 20px; border-bottom: 1px solid var(--border); }
.perm-table tbody tr:last-child td { border-bottom: 0; }
.perm-table td { font-size: 13px; }
.perm-table tbody tr { transition: background-color var(--dur-fast) var(--ease-out); }
.perm-table tbody tr:hover { background: var(--bg-subtle); }
.perm-table tbody tr.is-saving { background: var(--accent-soft); }
.account-identity, .email-cell, .mode-control { display: flex; align-items: center; gap: 12px; }
.account-avatar { display: grid; place-items: center; width: 36px; height: 36px; border: 1px solid var(--border); border-radius: 10px; background: var(--bg-subtle); color: var(--text-muted); font-weight: 500; }
.uname { color: var(--text); font-weight: 500; }
.ulogin { margin-top: 4px; color: var(--text-faint); font-size: 12px; font-family: var(--font-mono); }
.role-label { color: var(--text-muted); font-size: 12px; }
.role-label.admin { color: var(--accent); }
.unlimited { color: var(--text-muted); }
.last-login { font-variant-numeric: tabular-nums; color: var(--text-faint); font-size: 12px !important; }
.mail-edit { padding: 4px; border: 0; background: transparent; color: var(--accent); font: inherit; font-size: 12px; cursor: pointer; }
.mail-edit:hover { text-decoration: underline; }
.mode-select { width: 176px; min-height: 36px; padding: 0 8px; border: 1px solid var(--border-strong); border-radius: 8px; background: var(--bg-input); color: var(--text); font: inherit; }
.perm-btn { display: inline-flex; align-items: center; justify-content: space-between; gap: 20px; min-width: 88px; min-height: 36px; padding: 0 12px; border: 1px solid var(--border); border-radius: 8px; background: var(--bg-card); color: var(--text-muted); font: inherit; cursor: pointer; }
.perm-btn.on { color: var(--accent); }
.chevron { font-size: 20px; line-height: 1; color: var(--text-faint); }
.perm-btn:hover { border-color: var(--accent); background: var(--accent-soft); }
.empty { text-align: center; color: var(--text-faint); padding: 32px !important; }
.permission-workspace { display: grid; grid-template-columns: minmax(0, 1fr) 360px; gap: 12px; align-items: start; }
.capability-column { display: grid; gap: 12px; min-width: 0; }
.rules-panel, .rule-editor { min-width: 0; }
.section-context { display: flex; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-bottom: 14px; }
.rule-grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 12px; }
.rule-editor { padding: 14px; border: 1px solid var(--border); border-radius: 6px; background: var(--bg-subtle); transition: border-color var(--dur-fast) var(--ease-out), background-color var(--dur-fast) var(--ease-out); }
.rule-editor:focus-within { border-color: var(--accent); background: var(--bg-card); }
.rule-heading { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.rule-heading label { display: flex; align-items: center; gap: 8px; color: var(--text); font-size: 14px; font-weight: 500; }
.rule-heading label::before { content: ''; width: 6px; height: 6px; border-radius: 50%; background: var(--warn); }
.allow .rule-heading label::before { background: var(--success); }
.deny .rule-heading label::before { background: var(--danger); }
.rule-count { font-family: var(--font-mono); font-variant-numeric: tabular-nums; }
.rule-scope { display: block; margin: 8px 0 16px 14px; }
.rule-input { display: block; box-sizing: border-box; width: 100%; height: 192px; min-height: 128px; padding: 12px; border: 1px solid var(--border-strong); border-radius: 8px; background: var(--bg-input); color: var(--text); font-family: var(--font-mono); font-size: 13px; line-height: 1.8; resize: vertical; }
.rule-input::placeholder { color: var(--text-faint); font-size: 12px; }
.ai-rule { margin-top: 24px; padding-top: 24px; border-top: 1px solid var(--border); }
.ai-rule-head { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; color: var(--text-muted); font-size: 13px; }
.ai-rule-head label { color: var(--text); font-weight: 500; }
.ai-rule-head .section-meta { margin-left: auto; }
.ai-rule-row { display: flex; gap: 8px; }
.ai-rule-input { flex: 1; min-width: 0; height: 40px; padding: 0 12px; border: 1px solid var(--border-strong); border-radius: 8px; background: var(--bg-input); color: var(--text); font: inherit; font-size: 13px; }
.ai-rule-input::placeholder { color: var(--text-faint); }
.ai-rule-row .btn-ghost { min-height: 40px; }
.ai-suggest { margin-top: 16px; padding: 16px; border: 1px solid var(--border); border-radius: 8px; background: var(--bg-subtle); }
.ai-explain { margin: 0 0 16px; color: var(--text-muted); line-height: 1.6; font-size: 13px; }
.ai-group + .ai-group { margin-top: 12px; }
.ai-group-head { display: flex; align-items: baseline; flex-wrap: wrap; gap: 8px; font-size: 12px; }
.ai-group-head strong { font-weight: 500; }
.ai-group-head span { color: var(--text-faint); }
.ai-item { display: flex; align-items: center; gap: 8px; padding-block: 8px; font-size: 12px; cursor: pointer; }
.ai-item code { overflow-wrap: anywhere; font-family: var(--font-mono); }
.ai-actions, .panel-footer, .perm-actions { display: flex; align-items: center; justify-content: flex-end; flex-wrap: wrap; gap: 8px; }
.ai-actions { margin-top: 16px; }
.panel-footer { margin-top: 24px; }
.btn-primary, .btn-ghost { display: inline-flex; align-items: center; justify-content: center; gap: 8px; min-height: 36px; padding: 0 16px; border: 1px solid var(--border-strong); border-radius: 8px; background: var(--bg-card); color: var(--text-muted); font: inherit; font-size: 13px; cursor: pointer; transition: color var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out), background-color var(--dur-fast) var(--ease-out); }
.btn-primary { color: var(--brand-on); border-color: var(--accent); background: var(--accent); }
.btn-primary:hover:not(:disabled) { background: var(--accent-hover); border-color: var(--accent-hover); }
.btn-ghost:hover:not(:disabled) { background: var(--bg-hover); color: var(--text); border-color: var(--text-faint); }
.perm-page :is(button, input, select, textarea):focus-visible, .perm-dialog :is(button, input):focus-visible { outline: 2px solid var(--accent); outline-offset: 3px; }
.perm-page :is(button, input, select, textarea):disabled, .perm-dialog :disabled { opacity: 0.5; cursor: not-allowed; }
.setting-row { display: flex; align-items: center; gap: 12px; }
.setting-copy { display: flex; flex: 1; flex-direction: column; gap: 4px; min-width: 0; }
.setting-label { color: var(--text); font-size: 13px; font-weight: 500; }
.capability-icon { display: grid; place-items: center; width: 40px; height: 40px; border: 1px solid var(--border); border-radius: 12px; background: var(--bg-subtle); color: var(--text-muted); }
.billing-note { margin-top: 16px; padding-top: 16px; border-top: 1px solid var(--border); }
.toggle-control { display: inline-flex; position: relative; flex: none; }
.toggle-control input { position: absolute; width: 1px; height: 1px; margin: -1px; clip-path: inset(50%); overflow: hidden; white-space: nowrap; }
.toggle-switch { position: relative; display: inline-flex; align-items: center; box-sizing: border-box; flex: none; width: 36px; height: 22px; padding: 3px; border: 1px solid var(--border-strong); border-radius: 20px; background: var(--border-strong); cursor: pointer; transition: background-color var(--dur-base) var(--ease-out), border-color var(--dur-base) var(--ease-out); }
.toggle-switch > span { display: block; width: 14px; height: 14px; border-radius: 50%; background: var(--bg-input); box-shadow: 0 1px 2px rgb(var(--shadow-color) / 0.16); }
.web-search-row > .toggle-switch::after { content: ''; position: absolute; inset: -13px -6px; }
.toggle-switch[aria-checked='true'], .toggle-control input:checked + .toggle-switch { background: var(--accent); border-color: var(--accent); }
.toggle-switch[aria-checked='true'] > span, .toggle-control input:checked + .toggle-switch > span { transform: translateX(14px); }
.toggle-control input:focus-visible + .toggle-switch { outline: 2px solid var(--accent); outline-offset: 3px; }
.toggle-control input:disabled + .toggle-switch { opacity: 0.5; cursor: not-allowed; }
.fortress-list { margin-top: -8px; }
.fortress-item + .fortress-item { border-top: 1px solid var(--border); }
.fortress-row { min-height: 72px; cursor: pointer; }
.fortress-row:hover .setting-label { color: var(--accent); }
.fortress-panel .panel-footer { margin-top: 12px; padding-top: 16px; border-top: 1px solid var(--border); }
.fortress-limits { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; padding-bottom: 16px; }
.fortress-field { display: flex; flex-direction: column; gap: 8px; min-width: 0; font-size: 12px; color: var(--text-muted); }
.fortress-field input { box-sizing: border-box; width: 100%; min-height: 36px; padding: 0 8px; border: 1px solid var(--border-strong); border-radius: 8px; background: var(--bg-input); color: var(--text); font: inherit; }
.fortress-field > span { color: var(--text-faint); font-size: 12px; }
.perm-dialog { box-sizing: border-box; width: min(440px, calc(100% - 32px)); max-height: calc(100dvh - 48px); padding: 24px; border: 1px solid var(--border); border-radius: 16px; background: var(--bg-card); color: var(--text); box-shadow: var(--shadow-lift); overscroll-behavior: contain; }
/* 原生 backdrop 不继承页面主题变量。 */
.perm-dialog::backdrop { background: rgb(0 0 0 / 35%); }
.perm-dialog-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; margin-bottom: 24px; }
.perm-dialog-head h2 { margin: 0 0 8px; font-size: 18px; font-weight: 500; }
.perm-dialog-head .secondary { font-size: 13px; }
.perm-close { display: grid; place-items: center; width: 32px; height: 32px; border: 0; border-radius: 8px; background: var(--bg-subtle); color: var(--text-muted); font: inherit; font-size: 24px; cursor: pointer; }
.perm-list { display: grid; gap: 8px; }
.perm-item { display: flex; align-items: center; gap: 12px; padding: 12px; border: 1px solid var(--border); border-radius: 8px; cursor: pointer; transition: background-color var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out); }
.perm-item:hover, .perm-item.selected { background: var(--bg-subtle); border-color: var(--border-strong); }
.perm-label { display: flex; flex-direction: column; gap: 4px; font-size: 14px; }
.perm-desc { color: var(--text-faint); font-size: 12px; }
.perm-dialog input, .ai-item input { accent-color: var(--accent); width: 16px; height: 16px; flex: none; }
.perm-actions { margin-top: 24px; padding-top: 20px; border-top: 1px solid var(--border); }
.perm-actions .btn-primary { margin-left: auto; }
.saving-dot { display: inline-block; width: 12px; height: 12px; border: 2px solid currentColor; border-right-color: transparent; border-radius: 50%; }
@container permissions (max-width: 1120px) {
  .permission-workspace { grid-template-columns: minmax(0, 1fr); }
  .capability-column { grid-template-columns: minmax(0, 1fr) minmax(0, 1.5fr); align-items: start; }
}
@container permissions (max-width: 640px) {
  .rule-grid, .capability-column { grid-template-columns: minmax(0, 1fr); }
  .rule-editor { padding: 16px; }
  .rule-input { height: 144px; min-height: 112px; }
  .rule-scope { margin-bottom: 12px; }
  .ai-rule-head .section-meta { width: 100%; margin-left: 24px; }
}
.permission-body { animation: permissions-enter var(--dur-slow) var(--ease-out) both; }
.toggle-switch > span { transition: transform var(--dur-base) var(--ease-out); }
.btn-primary, .btn-ghost, .perm-btn, .perm-close { transition: color var(--dur-fast) var(--ease-out), background-color var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out), transform var(--dur-fast) var(--ease-out); }
:is(.btn-primary, .btn-ghost, .perm-btn, .perm-close):active:not(:disabled) { transform: scale(0.97); }
.permission-reveal-enter-active, .permission-reveal-leave-active, .permission-dialog-enter-active, .permission-dialog-leave-active { transition: opacity var(--dur-base) var(--ease-out), transform var(--dur-base) var(--ease-out); }
.permission-reveal-enter-from, .permission-reveal-leave-to { opacity: 0; transform: translateY(-6px); }
.permission-dialog-enter-from, .permission-dialog-leave-to { opacity: 0; transform: translateY(8px) scale(0.98); }
.perm-dialog[open] { animation: permissions-enter var(--dur-base) var(--ease-out); }
.saving-dot { animation: permissions-spin var(--dur-loop-spin) linear infinite; }
@keyframes permissions-enter { from { opacity: 0; transform: translateY(8px); } to { opacity: 1; transform: translateY(0); } }
@keyframes permissions-spin { to { transform: rotate(360deg); } }
#web-search-policy { display:grid; gap:10px; font-size:13px; line-height:1.65; color:var(--text-secondary) }
#web-search-policy small { font-size:12.5px; color:var(--text-muted) }
#web-search-policy p { margin:0 }
.policy-levels { display:flex; flex-wrap:wrap; gap:4px; padding:4px; border-radius:11px; background:var(--bg-subtle) }
.policy-levels button { flex:1 1 auto; padding:7px 8px; border:none; border-radius:8px; font:inherit; color:var(--text-secondary); background:transparent; cursor:pointer }
.policy-levels button[aria-pressed=true] { background:var(--bg-card); color:var(--accent); box-shadow:var(--rz-shadow); font-weight:600 }
</style>

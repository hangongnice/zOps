<script setup lang="ts">
import { firstBy } from '@/utils/rowIndex'
import { useDraftGuard } from '@/composables/useDraftGuard'
import '@/styles/pages/memory.css'
import PageMark from '@/ridge/PageMark.vue' 
import { toErrorText } from '@/api/http'
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import LoadNotice from '@/components/LoadNotice.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import MemoryExperience from '@/components/MemoryExperience.vue'
import MemoryRecall from '@/components/MemoryRecall.vue'
import MemoryIndex from '@/components/MemoryIndex.vue'
import MemoryEnvironment from '@/components/MemoryEnvironment.vue'
import MemoryActivity from '@/components/MemoryActivity.vue'
import { useRoute, useRouter } from 'vue-router'
import { faultReviewDraft, resourceChat, takeTeamKnowledgeDraft } from '@/utils/resourceChat'
import NavIcon from '@/components/NavIcon.vue'
import { useEdition } from '@/composables/useEdition'
import { useActiveTeam } from '@/composables/useActiveTeam'
import {
  addMyMemory,
  createFaultMemory,
  deleteFaultMemory,
  deleteMyMemory,
  getMemoryAccess,
  listFaultMemories,
  listMyMemory,
  listMemoryActivity, listMemoryReviews, retryMemoryReview, type MemoryReview,
  memoryStatus,
  setFaultMemoryEnabled,
  updateFaultMemory,
  updateMyMemory,
  verifyFaultMemory,
  type FaultMemory,
  type UserMemoryItem,
  type MemoryEvent,
} from '@/api/memory'

const router = useRouter()
const { personal } = useEdition()
const { activeTeamId } = useActiveTeam()
const memoryTeamId = computed(() => personal.value ? undefined : activeTeamId.value)
const canManage = ref(false)
const accessLoading = ref(false)
const accessError = ref('')
let contextVersion = 0

const tab = ref<'faults' | 'mine' | 'activity'>('faults')
const faults = ref<FaultMemory[]>([])
const mine = ref<UserMemoryItem[]>([])
const preferenceHost = ref<number | null>(null)
const environmentHosts = ref<Array<{ hostId: number; name: string; os: string | null }>>([])
const hostIndex = computed(() => firstBy(environmentHosts.value, h => h.hostId))
const selectedHost = computed(() => preferenceHost.value == null ? undefined : hostIndex.value.get(preferenceHost.value))
const commonItems = computed(() => mine.value.filter(m => m.hostId == null))
const hostItems = computed(() => preferenceHost.value == null ? commonItems.value : mine.value.filter(m => m.hostId === preferenceHost.value))
function choosePreferenceHost(id: number | null) {
  preferenceHost.value = id
  newContent.value = ''
}
const activity = ref<MemoryEvent[]>([])
const reviews = ref<MemoryReview[]>([])
const recentPreferences = ref<UserMemoryItem[]>([])
const preferenceFilter = ref<'all' | 'enabled' | 'disabled'>('all')
const shownPreferences = computed(() => hostItems.value.filter(m => preferenceFilter.value === 'all'
  || (preferenceFilter.value === 'enabled' ? !!m.enabled : !m.enabled)))
const retrying = ref<number | null>(null)
async function retryReview(id: number) {
  if (retrying.value != null) return
  const version = contextVersion
  retrying.value = id
  try {
    const r = await retryMemoryReview(id,memoryTeamId.value)
    if (version !== contextVersion) return
    if (r.code === 403) { denyAccess(r.message); return }
    if (r.code !== 0) throw new Error(r.message || '重新复盘失败')
    await load()
  } catch (err) { if (version === contextVersion) ElMessage.error(toErrorText(err,'重新复盘失败')) }
  finally { if (version === contextVersion) retrying.value = null }
}
const selectedId = ref<number | null>(null)
const statusFilter = ref('全部')
const faultSource = ref<'all'|'auto'|'manual'>('all')
const filteredFaults = computed(() => faults.value.filter(m =>
  (statusFilter.value === '全部' || memoryStatus(m) === statusFilter.value)
  && (faultSource.value === 'all' || (faultSource.value === 'auto' ? m.sourceSessionId != null : m.sourceSessionId == null))))
function resetFaultFilters() {
  statusFilter.value = '全部'
  faultSource.value = 'all'
}
const missingLink = computed(() => !!selectedId.value && snapshots.faults.lastSuccessAt &&
  Number(router?.currentRoute?.value?.query?.memory) === selectedId.value && !faults.value.some(m => m.id === selectedId.value))
const selected = computed(() => missingLink.value ? null : filteredFaults.value.find(m => m.id === selectedId.value) || filteredFaults.value[0] || null)
const dossier = ref<HTMLElement | null>(null)
async function revealMatch(id: number) {
  const context = contextVersion
  if (!faults.value.some(m => m.id === id)) await load()
  if (context !== contextVersion || tab.value !== 'faults') return
  if (!faults.value.some(m => m.id === id)) { ElMessage.warning('该经验已更新，请重新验证'); return }
  resetFaultFilters()
  await showFault(id)
}
async function showFault(id: number) {
  selectedId.value = id
  await nextTick()
  dossier.value?.focus()
}
try {
  const route = useRoute()
  watch(() => route.query.memory, (id) => {
    const value = Number(id)
    if (Number.isSafeInteger(value) && value > 0) {
      selectedId.value = value
      resetFaultFilters()
      if (tab.value !== 'faults') void switchTab('faults')
    }
  }, { immediate: true })
} catch { /* Standalone mounts can omit the router. */ }
const snapshots = reactive({
  faults: { loading: false, error: '', lastSuccessAt: null as Date | null, sequence: 0 },
  mine: { loading: false, error: '', lastSuccessAt: null as Date | null, sequence: 0 },
  activity: { loading: false, error: '', lastSuccessAt: null as Date | null, sequence: 0 },
})
const loading = computed(() => snapshots[tab.value].loading)
const loadError = computed(() => snapshots[tab.value].error)
const lastSuccessAt = computed(() => snapshots[tab.value].lastSuccessAt)
const newContent = ref('')
const newCategory = ref('HABIT')
const saving = ref(false)
const review = ref<FaultMemory | null>(null)
const reviewForm = reactive({ note: '' })
/** 手动录入与编辑共用同一个弹窗；editing 为 null 表示新增。 */
const manual = ref<{ editing: FaultMemory | null } | null>(null)
const manualForm = reactive({ symptom: '', rootCause: '', fixCommand: '', verifyCommand: '' })
const showManualCommands = ref(false)
const mineBusy = reactive(new Set<number>())
const faultBusy = reactive(new Set<number>())
const editingNorm = ref<UserMemoryItem | null>(null)
const normForm = reactive({ content: '', category: 'HABIT', hostId: null as number | null })
const normOpen = computed({
  get: () => editingNorm.value !== null,
  set: (open: boolean) => { if (!open && !saving.value) editingNorm.value = null },
})

const {markSaved} = useDraftGuard({
  norm: () => editingNorm.value ? normForm : null,
  manual: () => manual.value ? manualForm : null,
  review: () => review.value ? reviewForm.note : '',
  preference: () => newContent.value,
}, () => !!(editingNorm.value || manual.value || review.value || newContent.value))
function editNorm(m: UserMemoryItem) {
  editingNorm.value = m
  Object.assign(normForm, { content: m.content, category: m.category, hostId: m.hostId ?? null })
  markSaved('norm')
}

async function submitNorm() {
  if (!canManage.value || !editingNorm.value || saving.value) return
  if (!normForm.content.trim()) { ElMessage.warning('请填写团队规范'); return }
  const context = contextVersion
  const teamId = memoryTeamId.value
  const target = editingNorm.value
  saving.value = true
  try {
    const r = await updateMyMemory(target.id, { content: normForm.content.trim(), category: normForm.category,
      ...(normForm.hostId !== (target.hostId ?? null) ? { hostId: normForm.hostId } : {}) }, teamId)
    if (context !== contextVersion) return
    if (r.code !== 0) { ElMessage.error(r.message); return }
    editingNorm.value = null
    ElMessage.success('已保存')
    await load()
  } catch (e) { ElMessage.error(toErrorText(e, '保存失败')) }
  finally { saving.value = false }
}

function openManual(m: FaultMemory | null) {
  showManualCommands.value = Boolean(m?.fixCommand || m?.verifyCommand)
  manual.value = { editing: m }
  Object.assign(manualForm, {
    symptom: m?.symptom ?? '',
    rootCause: m?.rootCause ?? '',
    fixCommand: m?.fixCommand ?? '',
    verifyCommand: m?.verifyCommand ?? '',
  })
  markSaved('manual')
}

function recheckPrompt(m: FaultMemory) {
  return `请用只读方式复查下面这条历史故障经验，根据当前主机的证据判断是否复现。\n历史症状：${m.symptom}\n历史根因：${m.rootCause}`
}

function recheck(m: FaultMemory) {
  const text = recheckPrompt(m)
  void router.push(m.hostId == null ? faultReviewDraft(text) : resourceChat({ hostId: m.hostId }, text))
}

function scopeLabel(m: FaultMemory) {
  if (m.hostId == null) return '通用经验'
  return hostIndex.value.get(m.hostId)?.name ?? `主机 #${m.hostId}`
}

function openReview(m: FaultMemory) {
  review.value = m
  reviewForm.note = m.verificationNote || ''
}

async function submitReview() {
  if (!canManage.value || !review.value || saving.value) return
  if (reviewForm.note.trim().length < 10) {
    ElMessage.warning('请填写至少 10 字的实际验证过程和结果'); return
  }
  // 慢请求期间用户可能按 Esc 关掉再打开另一条：响应回来只关自己那一个弹窗
  const target = review.value
  const context = contextVersion
  const teamId = memoryTeamId.value
  saving.value = true
  try {
    const r = await verifyFaultMemory(target.id, reviewForm.note, teamId)
    if (context !== contextVersion) return
    if (r.code !== 0) { ElMessage.error(r.message); return }
    if (review.value === target) review.value = null
    reviewForm.note = ''
    ElMessage.success('已保存')
    await load()
  } catch (e) { ElMessage.error(toErrorText(e, '保存失败')) }
  finally { saving.value = false }
}

async function submitManual() {
  if (!canManage.value || !manual.value || saving.value) return
  const symptom = manualForm.symptom.trim()
  const rootCause = manualForm.rootCause.trim()
  if (!symptom || !rootCause) {
    ElMessage.warning('请填写症状和根因'); return
  }
  const target = manual.value
  const context = contextVersion
  const teamId = memoryTeamId.value
  saving.value = true
  try {
    const body = {
      symptom,
      rootCause,
      fixCommand: manualForm.fixCommand.trim(),
      verifyCommand: manualForm.verifyCommand.trim(),
    }
    const editing = target.editing
    const r = editing
      ? await updateFaultMemory(editing.id, body, teamId)
      : await createFaultMemory(body, teamId)
    if (context !== contextVersion) return
    if (r.code !== 0) { ElMessage.error(r.message); return }
    if (manual.value === target) manual.value = null
    if (r.data?.id) { selectedId.value = r.data.id; resetFaultFilters() }
    ElMessage.success(editing ? '已保存修改' : '已添加')
    await load()
  } catch (e) { ElMessage.error(toErrorText(e, '保存失败')) }
  finally { saving.value = false }
}

/** 保存中不响应 Esc：否则请求还在路上，弹窗已经关了，回包会把后来打开的弹窗一起关掉。 */
function closeReview() {
  if (saving.value) return
  review.value = null
  reviewForm.note = ''
}

function closeManual() {
  if (saving.value) return
  manual.value = null
  Object.assign(manualForm, { symptom: '', rootCause: '', fixCommand: '', verifyCommand: '' })
}

/** 弹窗的开关直接跟随 review / manual：关掉弹窗等于清空当前条目。 */
const reviewOpen = computed({
  get: () => !!review.value,
  set: (open: boolean) => { if (!open) closeReview() },
})
const manualOpen = computed({
  get: () => !!manual.value,
  set: (open: boolean) => { if (!open) closeManual() },
})

const CATEGORY_LABEL: Record<string, string> = {
  ENV: '环境',
  STYLE: '表达',
  HABIT: '习惯',
}

function categoryLabel(c: string) {
  return CATEGORY_LABEL[c] || '习惯'
}

function fmt(iso?: string | null) {
  return iso ? new Date(iso).toLocaleString('zh-CN') : '—'
}

/** 已有数据时刷新失败 → 保留旧数据并标为过期；首次失败 → 显示错误与重试。 */
const hasData = computed(() =>
  tab.value === 'faults' ? faults.value.length > 0 : tab.value === 'activity' ? activity.value.length + reviews.value.length > 0 : mine.value.length > 0,
)

function lastSuccessLabel() {
  return lastSuccessAt.value ? lastSuccessAt.value.toLocaleString('zh-CN') : ''
}

function denyAccess(message: string) {
  contextVersion++
  canManage.value = false
  accessLoading.value = false
  accessError.value = message
  faults.value = []
  mine.value = []
  activity.value = []
  reviews.value = []
  recentPreferences.value = []
  retrying.value = null
  preferenceFilter.value = 'all'
  review.value = null
  manual.value = null
  editingNorm.value = null
  for (const state of Object.values(snapshots)) {
    state.sequence++
    state.loading = false
  }
}

async function load() {
  if (!canManage.value) return
  const teamId = memoryTeamId.value
  const target = tab.value
  const state = snapshots[target]
  const sequence = ++state.sequence
  state.loading = true
  try {
    if (target === 'faults') {
      const r = await listFaultMemories(teamId)
      if (sequence !== state.sequence) return
      if (r.code === 403) { denyAccess(r.message); return }
      if (r.code !== 0) {
        state.error = r.message || '加载失败'
        return
      }
      faults.value = Array.isArray(r.data) ? r.data : []
    } else if (target === 'mine') {
      const r = await listMyMemory(teamId)
      if (sequence !== state.sequence) return
      if (r.code === 403) { denyAccess(r.message); return }
      if (r.code !== 0) {
        state.error = r.message || '加载失败'
        return
      }
      mine.value = r.data?.items || []
    } else {
      const [response, ledger, prefs] = await Promise.all([listMemoryActivity(teamId), listMemoryReviews(teamId), listMyMemory(teamId)])
      if (sequence !== state.sequence) return
      const denied = [response,ledger,prefs].find(result => result.code === 403)
      if (denied) { denyAccess(denied.message); return }
      if (prefs.code !== 0) { state.error = prefs.message || '读取偏好变更失败'; return }
      recentPreferences.value = [...(prefs.data?.items || [])].sort((a,b) =>
        b.updatedAt.localeCompare(a.updatedAt) || b.id - a.id).slice(0,5)
      if (ledger.code !== 0) { state.error = ledger.message || '读取复盘记录失败'; return }
      reviews.value = ledger.data || []
      if (response.code !== 0) { state.error = response.message || '学习记录加载失败'; return }
      activity.value = response.data || []
    }
    state.error = ''
    state.lastSuccessAt = new Date()
  } catch (e) {
    if (sequence === state.sequence) state.error = toErrorText(e, '加载失败，请稍后重试；如持续失败，请联系管理员')
  } finally {
    if (sequence === state.sequence) state.loading = false
  }
}

async function switchTab(t: 'faults' | 'mine' | 'activity') {
  if (tab.value === t) return
  tab.value = t
  await load()
}

async function openEventMemory(id: number) {
  const context = contextVersion
  await switchTab('faults')
  if (context === contextVersion) await revealMatch(id)
}

async function addMine() {
  // 入口防重：回车和按钮共用这个函数，连按回车会并发提交出多条重复画像
  if (!canManage.value || saving.value) return
  const text = newContent.value.trim()
  if (!text) {
    ElMessage.warning(personal.value ? '请填写偏好内容' : '请填写团队规范')
    return
  }
  saving.value = true
  const context = contextVersion
  const teamId = memoryTeamId.value
  try {
    const targetHost = preferenceHost.value
    const r = await addMyMemory({ content: text, category: newCategory.value, ...(targetHost != null ? {hostId: targetHost} : {}) }, teamId)
    if (context !== contextVersion) return
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    if (preferenceHost.value === targetHost && newContent.value.trim() === text) newContent.value = ''
    ElMessage.success('已添加')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '添加失败'))
  } finally {
    saving.value = false
  }
}

async function toggleMine(m: UserMemoryItem) {
  if (!canManage.value || mineBusy.has(m.id)) return
  const context = contextVersion
  const teamId = memoryTeamId.value
  mineBusy.add(m.id)
  try {
    const r = await updateMyMemory(m.id, { enabled: m.enabled ? 0 : 1 }, teamId)
    if (context !== contextVersion) return
    if (r.code !== 0) {
      ElMessage.error(r.message || '操作失败，请重试')
      return
    }
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '操作失败，请重试'))
    // 超时/断网不代表服务端没提交：重新拉一次权威状态，别让列表和库里相反
    await load()
  } finally {
    mineBusy.delete(m.id)
  }
}

async function removeMine(m: UserMemoryItem) {
  if (!canManage.value || mineBusy.has(m.id)) return
  mineBusy.add(m.id)
  const context = contextVersion
  const teamId = memoryTeamId.value
  try {
    await ElMessageBox.confirm(personal.value ? '删除该偏好？删除后不再参与诊断。' : '删除该团队规范？删除后不再参与本组诊断。', personal.value ? '删除偏好' : '删除团队规范', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
    if (!canManage.value || context !== contextVersion) return
    const r = await deleteMyMemory(m.id, teamId)
    if (context !== contextVersion) return
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    if (e === 'cancel' || e === 'close') return
    ElMessage.error(toErrorText(e, '删除失败，请稍后再试'))
  } finally { mineBusy.delete(m.id) }
}

async function toggleFault(m: FaultMemory) {
  if (!canManage.value || faultBusy.has(m.id)) return
  const context = contextVersion
  const teamId = memoryTeamId.value
  faultBusy.add(m.id)
  try {
    const r = await setFaultMemoryEnabled(m.id, !m.enabled, teamId)
    if (context !== contextVersion) return
    if (r.code !== 0) {
      ElMessage.error(r.message || '操作失败，请重试')
      return
    }
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '操作失败，请重试'))
    // 超时/断网不代表服务端没提交：重新拉一次权威状态，别让列表和库里相反
    await load()
  } finally {
    faultBusy.delete(m.id)
  }
}

async function removeFault(m: FaultMemory) {
  if (!canManage.value || faultBusy.has(m.id)) return
  faultBusy.add(m.id)
  const context = contextVersion
  const teamId = memoryTeamId.value
  try {
    await ElMessageBox.confirm('删除该故障经验？删除后不再参与检索。', '删除经验', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
    if (!canManage.value || context !== contextVersion) return
    const r = await deleteFaultMemory(m.id, teamId)
    if (context !== contextVersion) return
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    if (e === 'cancel' || e === 'close') return
    ElMessage.error(toErrorText(e, '删除失败，请稍后再试'))
  } finally { faultBusy.delete(m.id) }
}

async function initialize() {
  preferenceHost.value = null
  environmentHosts.value = []
  const context = ++contextVersion
  canManage.value = false
  resetFaultFilters()
  accessError.value = ''
  faults.value = []
  mine.value = []
  activity.value = []
  reviews.value = []
  recentPreferences.value = []
  retrying.value = null
  preferenceFilter.value = 'all'
  newContent.value = ''
  review.value = null
  manual.value = null
  editingNorm.value = null
  for (const state of Object.values(snapshots)) {
    state.sequence++
    state.loading = false
    state.error = ''
    state.lastSuccessAt = null
  }
  accessLoading.value = true
  try {
    if (!personal.value) {
      if (activeTeamId.value == null) {
        accessError.value = '请先选择运维组'
        return
      }
      const r = await getMemoryAccess(activeTeamId.value)
      if (context !== contextVersion) return
      if (r.code === 0 && !r.data?.shared) {
        accessError.value = '平台已切换到个人版，请刷新页面'
        return
      }
      if (r.code !== 0 || !r.data?.canManage) {
        accessError.value = r.code !== 0 ? r.message : '只有本运维组的组长可以查看和管理共享记忆库'
        return
      }
    }
    canManage.value = true
    await load()
    if (context === contextVersion) openInspectionDraft()

  } catch (e) {
    if (context === contextVersion) accessError.value = toErrorText(e, '记忆库权限加载失败，请重试')
  } finally {
    if (context === contextVersion) accessLoading.value = false
  }
}

function openInspectionDraft() {
  const key = router?.currentRoute?.value?.query?.fromInspection
  if (!key || !canManage.value || personal.value || activeTeamId.value == null || manual.value) return
  const symptom = takeTeamKnowledgeDraft(key, activeTeamId.value)
  if (!symptom) { ElMessage.warning('该巡检草稿已失效或属于其他团队'); return }
  openManual(null)
  manualForm.symptom = symptom.slice(0, 2000)
  ElMessage.info('请检查摘要并删除敏感信息，补充已核实的根因后再保存到当前团队。')
}
watch(() => router?.currentRoute?.value?.query?.fromInspection, openInspectionDraft)
watch([personal, activeTeamId], initialize)
onMounted(initialize)
</script>

<template>
  <div class="sk-page memory-page">
    <div class="memory-masthead">
      <header class="memory-head ledger-head">
        <div class="resource-identity"><PageMark/><div class="head-copy">
          <div class="head-title">
            <h1 id="experience-title">记忆库</h1>
            <span class="scope-pill">{{ personal ? '个人空间' : '运维组 #' + memoryTeamId }}</span>
          </div>
          <p>{{ personal ? '沉淀运维经验，保留环境与诊断偏好' : '沉淀本组运维经验，统一协作规范' }}</p>
        </div>
        </div><div v-if="canManage" class="head-side">
          <div v-if="snapshots.faults.lastSuccessAt" class="head-kpis" aria-label="经验统计">
            <span class="head-kpi"><i class="kpi-dot is-ready" aria-hidden="true" />可复用 <b>{{ faults.filter(m => memoryStatus(m) === '可复用').length }}</b></span>
            <span class="head-kpi-sep" aria-hidden="true" />
            <span class="head-kpi"><i class="kpi-dot is-pending" aria-hidden="true" />待复核 <b>{{ faults.filter(m => memoryStatus(m) === '待复核').length }}</b></span>
          </div>
          <div class="ledger-actions">
            <button type="button" class="sk-btn sk-btn-ghost" :disabled="loading" @click="load">刷新</button>
            <button type="button" class="sk-btn sk-btn-primary" @click="openManual(null)">添加经验</button>
          </div>
        </div>
      </header>
      <ModuleTabs
        v-if="canManage"
        class="module-tabs"
        :model-value="tab"
        :tabs="[{ key: 'faults', label: '运维经验' }, { key: 'mine', label: personal ? '环境与偏好' : '团队规范' }, { key: 'activity', label: '经验动态' }]"
        aria-label="记忆库分类"
        @update:model-value="(v: string) => switchTab(v as 'faults' | 'mine' | 'activity')"
      />
    </div>

    <div v-if="accessError" class="sk-card hint" role="alert">
      <p>{{ accessError }}</p>
      <button class="sk-btn" :disabled="accessLoading" @click="initialize">重试</button>
    </div>
    <LoadNotice
      v-else
      :error="loadError"
      :stale="hasData"
      :updated-at="lastSuccessLabel()"
      :loading="accessLoading || loading"
      @retry="canManage ? load() : initialize()"
    />

    <div v-if="accessLoading || loading && !hasData" class="sk-card hint">加载中…</div>

    <!-- 故障经验 -->
    <template v-else-if="canManage && tab === 'faults'">
      <template v-if="!loadError || hasData">
        <section class="ledger" aria-labelledby="experience-title">
          <MemoryRecall :key="memoryTeamId ?? 'personal'" :memories="faults" :team-id="memoryTeamId"
            @select="revealMatch" @denied="denyAccess" @hosts="environmentHosts = $event" />
          <p v-if="missingLink" role="alert">该经验已移除或当前团队无法访问。<button class="link-btn" @click="selectedId = null">查看其他经验</button></p>
          <div v-else-if="!faults.length" class="empty-library">
            <span class="empty-file" aria-hidden="true"><NavIcon name="log" :size="24" /></span>
            <div class="empty-copy">
              <h2>暂无运维经验</h2>
              <p>完成有执行证据的对话后会自动复盘。待复核经验可在这里验证，已验证且启用的经验可供下次诊断引用。</p>
              <div class="empty-links">
                <RouterLink class="link-btn" :to="{ name: 'diagnose', query: { new: '1', mode: 'DIAGNOSE' } }">开始诊断 ↗</RouterLink>
                <button type="button" class="link-btn" @click="switchTab('activity')">查看复盘结果</button>
              </div>
            </div>
          </div>
          <div v-else class="memory-workspace">
            <MemoryIndex :memories="faults" :items="filteredFaults" :filter="statusFilter" :source="faultSource" :selected-id="selected?.id" :hosts="environmentHosts"
              @filter="statusFilter = $event" @source="faultSource = $event" @select="showFault" @reset="resetFaultFilters" />
            <div v-if="selected" ref="dossier" class="dossier" tabindex="-1" role="region" aria-label="经验详情">
              <MemoryExperience :key="selected.id" :memory="selected" :team-id="memoryTeamId" :scope="scopeLabel(selected)">
                <div class="row-acts dossier-acts">
                  <button type="button" class="link-btn link-btn-ai accent" @click="recheck(selected)">AI 复查</button>
                  <RouterLink v-if="personal && selected.sourceSessionId != null" class="link-btn"
                    :to="{ name: 'diagnose', query: { session: String(selected.sourceSessionId) } }">来源会话</RouterLink>
                  <button v-if="!selected.verified" class="link-btn primary" @click="openReview(selected)">验证</button>
                  <button class="link-btn" @click="openManual(selected)">编辑</button>
                  <button v-if="selected.verified" class="link-btn" :disabled="faultBusy.has(selected.id)" @click="toggleFault(selected)">
                    {{ faultBusy.has(selected.id) ? '处理中…' : selected.enabled ? '停用' : '启用' }}
                  </button>
                  <button class="link-btn danger" @click="removeFault(selected)">删除</button>
                </div>
              </MemoryExperience>
            </div>
          </div>
        </section>
      </template>
    </template>

    <!-- 经验动态 -->
    <section v-else-if="canManage && tab === 'activity'" class="activity-body" aria-label="经验动态">
      <MemoryActivity v-if="!loadError || activity.length || reviews.length" :events="activity" :reviews="reviews" :preferences="recentPreferences" :retrying="retrying" @retry="retryReview" @select="openEventMemory" @create="switchTab('faults'); openManual(null)" />
    </section>

    <!-- 环境与偏好 / 团队规范 -->
    <div v-else-if="canManage" class="environment-grid">
      <div class="scope-panel">
        <MemoryEnvironment :items="mine" :personal="personal" :team-id="memoryTeamId" :selected="preferenceHost" @select="choosePreferenceHost" @loaded="environmentHosts = $event" />
      </div>
      <PanelCard class="list-card preference-panel" toolbar flush>
        <template #leading>
          <h2 class="section-title pref-title">{{ selectedHost ? selectedHost.name + (personal ? ' · 专属偏好' : ' · 专属规范') : personal ? '通用诊断偏好' : '通用团队规范' }}
            <RouterLink v-if="selectedHost" class="link-btn" :to="{name:'host-detail',params:{id:selectedHost.hostId}}">主机详情</RouterLink>
          </h2>
        </template>
        <template #actions>
          <div class="pref-summary">
            <span class="pref-count">当前范围 <strong>{{ hostItems.length }}</strong> 条</span>
            <label class="pref-filter">状态 <select v-model="preferenceFilter" aria-label="筛选偏好状态"><option value="all">全部</option><option value="enabled">已启用</option><option value="disabled">已停用</option></select></label>
          </div>
        </template>
        <div class="rule-composer">
          <el-select v-model="newCategory" class="composer-cat" :aria-label="personal ? '偏好类别' : '团队规范类别'" :disabled="saving">
            <el-option label="环境" value="ENV" />
            <el-option label="表达" value="STYLE" />
            <el-option label="习惯" value="HABIT" />
          </el-select>
          <input
            v-model="newContent"
            class="add-input"
            maxlength="200"
            :placeholder="personal ? '添加环境或偏好' : '添加团队规范'"
            :aria-label="personal ? '偏好内容' : '团队规范内容'"
            :disabled="saving"
            @keyup.enter="addMine"
          />
          <el-button type="primary" :disabled="saving" @click="addMine">
            {{ saving ? '添加中…' : '添加' }}
          </el-button>
        </div>

        <div class="list-body">
          <div v-if="!hostItems.length" class="hint pref-empty">
            {{ loadError ? '数据加载失败，请重试' : selectedHost ? '该主机暂无专属偏好' : personal ? '暂无通用偏好' : '暂无团队规范' }}
          </div>
          <p v-else-if="!shownPreferences.length" class="hint pref-empty">{{ personal ? '当前筛选下没有偏好。' : '当前筛选下没有团队规范。' }}</p>
          <el-table v-else :data="shownPreferences" row-key="id" class="pref-table" aria-label="当前范围偏好" :scrollbar-tabindex="0" style="width: 100%">
            <el-table-column label="类别" width="76">
              <template #default="{ row }">
                <el-tag size="small" type="info" class="pref-cat">{{ categoryLabel(row.category) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="内容" min-width="260">
              <template #default="{ row }">
                <div class="pref-content">{{ row.content }}</div>
                <small class="pref-origin">{{ row.sourceSessionId ? '对话提取' : '人工维护' }}</small>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="96">
              <template #default="{ row }">
                <span class="badge" :class="{ off: !row.enabled }"><i aria-hidden="true" />{{ row.enabled ? '已启用' : '已停用' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="更新时间" width="154">
              <template #default="{ row }">
                <span class="time">{{ fmt(row.updatedAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="164" fixed="right" align="right">
              <template #default="{ row }">
                <div class="row-acts table-acts">
                  <button class="link-btn" :disabled="mineBusy.has(row.id)" @click="toggleMine(row)">
                    {{ mineBusy.has(row.id) ? '处理中…' : (row.enabled ? '停用' : '启用') }}
                  </button>
                  <button class="link-btn" @click="editNorm(row)">编辑</button>
                  <button class="link-btn danger" @click="removeMine(row)">删除</button>
                </div>
              </template>
            </el-table-column>
          </el-table>
          <details v-if="preferenceHost != null" class="shared-prefs">
            <summary>{{ personal ? '通用偏好' : '通用规范' }}（自动生效） · {{ commonItems.filter(m => m.enabled).length }} 条</summary>
            <ul><li v-for="m in commonItems.filter(m => m.enabled)" :key="m.id">{{ m.content }}</li></ul>
          </details>
        </div>
      </PanelCard>
    </div>

    <el-dialog v-model="normOpen" :title="personal ? '编辑诊断偏好' : '编辑团队规范'" width="min(520px, 92vw)" align-center append-to-body>
      <div class="mem-form">
        <label>适用范围 <select v-model="normForm.hostId" aria-label="偏好适用范围" :disabled="saving"><option :value="null">通用 · 所有主机</option>
          <option v-for="h in environmentHosts" :key="h.hostId" :value="h.hostId">{{ h.name }}</option></select></label>
        <el-select v-model="normForm.category" :aria-label="personal ? '偏好类别' : '团队规范类别'" :disabled="saving">
          <el-option label="环境" value="ENV" />
          <el-option label="表达" value="STYLE" />
          <el-option label="习惯" value="HABIT" />
        </el-select>
        <textarea v-model="normForm.content" :aria-label="personal ? '偏好内容' : '团队规范内容'" :placeholder="personal ? '偏好内容' : '团队规范'" maxlength="200" rows="5" :disabled="saving" />
      </div>
      <template #footer>
        <button class="sk-btn" :disabled="saving" @click="normOpen = false">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="saving" @click="submitNorm">{{ saving ? '保存中…' : '确认保存' }}</button>
      </template>
    </el-dialog>

    <!-- 验证故障经验 -->
    <el-dialog v-model="reviewOpen" title="验证故障经验" width="min(520px, 92vw)" align-center append-to-body>
      <div class="mem-form">
        <div class="field">
          <span class="field-label">曾用修复命令</span>
          <pre class="cmd">{{ review?.fixCommand || '无' }}</pre>
        </div>
        <div class="field">
          <span class="field-label">复查命令</span>
          <pre class="cmd">{{ review?.verifyCommand || '无' }}</pre>
        </div>
        <div class="field">
          <label for="review-note">实际验证过程与结果（10–1000 字）</label>
          <textarea id="review-note" v-model="reviewForm.note" minlength="10" maxlength="1000" rows="5" />
        </div>
      </div>
      <template #footer>
        <button class="sk-btn" :disabled="saving" @click="closeReview">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="saving" @click="submitReview">
          {{ saving ? '保存中…' : '确认保存' }}
        </button>
      </template>
    </el-dialog>

    <!-- 手动录入 / 编辑 -->
    <el-dialog
      v-model="manualOpen"
      :title="manual?.editing ? '编辑故障经验' : '添加故障经验'"
      width="min(620px, 94vw)"
      align-center
      append-to-body>
      <div class="mem-form">
        <div class="field">
          <label for="manual-symptom">故障症状</label>
          <textarea id="manual-symptom" v-model="manualForm.symptom" required maxlength="2000" rows="2" placeholder="现场看到了什么异常？" />
        </div>
        <div class="field">
          <label for="manual-cause">已确认的根因</label>
          <textarea id="manual-cause" v-model="manualForm.rootCause" required maxlength="4000" rows="3" placeholder="最终确认是什么导致了故障？" />
        </div>
        <details :key="manual?.editing?.id ?? 'new'" class="command-fields" :open="showManualCommands" @toggle="showManualCommands = ($event.target as HTMLDetailsElement).open">
          <summary>命令（选填）</summary>
          <div class="field">
            <label for="manual-fix">修复命令</label>
            <textarea id="manual-fix" v-model="manualForm.fixCommand" maxlength="2000" rows="3" />
          </div>
          <div class="field">
            <label for="manual-verify">复查命令</label>
            <textarea id="manual-verify" v-model="manualForm.verifyCommand" maxlength="2000" rows="3" />
          </div>
        </details>
      </div>
      <template #footer>
        <button class="sk-btn" :disabled="saving" @click="closeManual">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="saving" @click="submitManual">
          {{ saving ? '保存中…' : '确认保存' }}
        </button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.memory-page {
  container: memory-page / inline-size;
  display: flex !important;
  flex-direction: column;
  overflow: hidden !important;
  color: var(--text);
  font-size: var(--fs-sm);
}

.memory-page > * {
  flex: none;
}

.memory-page > .ledger,
.memory-page > .activity-body,
.memory-page > .environment-grid {
  flex: 1;
  min-height: 0;
}

.memory-page > * + * {
  margin-top: 10px;
}

/* ==================== 统一顶栏 + 页签一体化外壳 ==================== */
.memory-masthead {
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-inline-start: 3px solid var(--accent);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
}

.memory-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px 20px;
  padding: 12px 20px 10px;
}

.head-copy {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.head-title,
.head-side,
.head-kpis,
.ledger-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.head-side {
  gap: 16px;
  margin-inline-start: auto;
}

h1 {
  margin: 0;
  font-size: var(--fs-xl);
  font-weight: var(--fw-strong);
  letter-spacing: -0.015em;
  line-height: 1.3;
}

.head-copy p {
  margin: 0;
  color: var(--text-muted);
  font-size: var(--fs-xs);
  line-height: 1.45;
}

.scope-pill {
  padding: 2px 8px;
  border: 1px solid var(--accent-border);
  border-radius: var(--r-pill);
  background: var(--accent-soft);
  color: var(--accent);
  font-size: var(--fs-2xs);
  font-weight: var(--fw-medium);
  line-height: 1.4;
}

.head-kpis {
  gap: 12px;
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.head-kpi {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.head-kpi b {
  color: var(--text);
  font-weight: var(--fw-strong);
  font-variant-numeric: tabular-nums;
}

.kpi-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: none;
}

.kpi-dot.is-ready {
  background: var(--success);
}

.kpi-dot.is-pending {
  background: var(--warn);
}

.head-kpi-sep {
  width: 1px;
  height: 12px;
  background: var(--border-strong);
}

.module-tabs {
  margin: 0;
}

.memory-masthead :deep(.p-tabs) {
  flex-wrap: nowrap;
  overflow-x: auto;
  scrollbar-width: none;
  padding: 0 20px;
  gap: 20px;
  border: 0;
  border-top: 1px solid var(--border);
  border-radius: 0;
  background: transparent;
  box-shadow: none;
}

.memory-masthead :deep(.p-tabs::-webkit-scrollbar) {
  display: none;
}

.memory-masthead :deep(.p-tab) {
  flex: none;
  min-width: auto;
  height: 40px;
  padding: 0 4px;
  border: 0;
  border-bottom: 2px solid transparent;
  border-radius: 0;
  background: transparent;
  box-shadow: none;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.memory-masthead :deep(.p-tab:hover:not(.is-on)) {
  background: transparent;
  color: var(--text);
}

.memory-masthead :deep(.p-tab.is-on) {
  border-bottom-color: var(--accent);
  color: var(--accent);
  font-weight: var(--fw-strong);
  background: transparent;
  box-shadow: none;
}

/* ==================== 运维经验工作台 ==================== */
.ledger {
  min-width: 0;
  display: grid;
  gap: 10px;
  grid-template-rows: auto minmax(0, 1fr);
}

.memory-workspace {
  display: grid;
  grid-template-columns: 340px minmax(0, 1fr);
  min-height: 0;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
  overflow: hidden;
}

.dossier {
  min-width: 0;
  min-height: 0;
  overflow-y: auto;
  background: var(--bg-card);
}

.dossier:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -2px;
}

.empty-library {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  padding: 24px 24px;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
}

.empty-file {
  display: grid;
  place-items: center;
  width: 44px;
  height: 44px;
  flex: none;
  color: var(--accent);
  background: var(--accent-soft);
  border-radius: var(--r-md);
}

.empty-copy {
  display: grid;
  gap: 8px;
}

.empty-library h2,
.section-title {
  margin: 0;
  color: var(--text);
  font-size: var(--fs-lg);
  font-weight: var(--fw-strong);
}

.empty-library p {
  margin: 0;
  max-width: 56ch;
  color: var(--text-muted);
  line-height: 1.65;
}

.empty-links {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 4px;
}

/* ==================== 环境与偏好一体化分栏 ==================== */
.environment-grid {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
  /* 行轨道必须钉死为容器高度：默认 auto 行会按内容撑高，
     左栏主机列表比右栏长时整块溢出并被 overflow:hidden 裁掉底部。 */
  grid-template-rows: minmax(0, 1fr);
  align-items: stretch;
  min-height: 0;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
  overflow: hidden;
}

.scope-panel {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: var(--bg-subtle);
  border-inline-end: 1px solid var(--border);
}

.preference-panel {
  display: flex;
  flex-direction: column;
  min-height: 0;
  border: 0;
  border-radius: 0;
  box-shadow: none;
  background: var(--bg-card);
}

.section-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  font-size: var(--fs-base);
}

.preference-panel :deep(.p-card-head) {
  padding: 12px 20px;
  border-bottom: 1px solid var(--border);
}

.preference-panel :deep(.p-card-leading) {
  min-width: 0;
}

.pref-summary {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.pref-count strong {
  color: var(--text);
  font-weight: var(--fw-strong);
  font-variant-numeric: tabular-nums;
}

.pref-filter {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.rule-composer {
  flex: none;
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 20px;
  border-bottom: 1px solid var(--border);
  background: var(--bg-subtle);
}

.composer-cat {
  width: 96px;
  flex: none;
}

.add-input {
  flex: 1 1 200px;
  min-width: 0;
  height: 32px;
}

.add-input,
.mem-form textarea,
.mem-form select,
.pref-summary select {
  box-sizing: border-box;
  padding: 0 10px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--bg-card);
  color: var(--text);
  font: inherit;
  font-size: var(--fs-sm);
}

.pref-summary select {
  height: 30px;
  font-size: var(--fs-xs);
}

.mem-form textarea,
.mem-form select {
  padding: 8px 10px;
}

.add-input:focus-visible,
.mem-form textarea:focus-visible,
.mem-form select:focus-visible,
.pref-summary select:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 1px;
  border-color: var(--accent);
}

.preference-panel :deep(.p-card-body) {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  padding: 0;
}

.list-body {
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow-y: auto;
  padding-bottom: 8px;
}

.pref-empty {
  padding: 28px 20px;
  text-align: center;
  margin: 0;
}

.pref-table :deep(th.el-table__cell) {
  background: var(--bg-subtle);
  height: 40px;
  font-size: var(--fs-2xs);
  font-weight: var(--fw-strong);
  color: var(--text-muted);
}

.pref-table :deep(td.el-table__cell) {
  padding-block: 8px;
  vertical-align: top;
}

.pref-cat {
  border-color: var(--border);
  background: var(--bg-subtle);
  color: var(--text-muted);
}

.pref-content {
  overflow-wrap: anywhere;
  color: var(--text);
  font-size: var(--fs-sm);
  line-height: 1.55;
}

.pref-origin,
.time {
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  font-variant-numeric: tabular-nums;
}

.pref-origin {
  display: inline-block;
  margin-top: 3px;
}

.badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--success-text, var(--success));
  white-space: nowrap;
  font-size: var(--fs-2xs);
  font-weight: var(--fw-medium);
}

.badge i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--success);
  flex: none;
}

.badge.off {
  color: var(--text-faint);
}

.badge.off i {
  background: var(--border-strong);
}

/* ==================== 动作按钮：清爽去边框，消除按钮墙 ==================== */
.row-acts {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 4px;
}

.row-acts .link-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  height: 28px;
  padding: 0 8px;
  border: 1px solid transparent;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-xs);
  font-weight: var(--fw-medium);
  white-space: nowrap;
  text-decoration: none;
  cursor: pointer;
  transition: background-color var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out);
}

.row-acts .link-btn:hover:not(:disabled) {
  background: var(--bg-hover);
  color: var(--text);
}

.dossier-acts .link-btn.accent {
  color: var(--accent);
}

.dossier-acts .link-btn.accent:hover:not(:disabled) {
  background: var(--accent-soft);
  color: var(--accent);
}

.dossier-acts .link-btn.primary {
  padding-inline: 10px;
  color: var(--accent);
  border-color: var(--accent-border);
  background: var(--accent-soft);
}

.dossier-acts .link-btn.primary:hover:not(:disabled) {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--bg-card);
}

.row-acts .link-btn.danger {
  color: var(--danger-text, var(--danger));
}

.row-acts .link-btn.danger:hover:not(:disabled) {
  background: var(--danger-soft);
  color: var(--danger-text, var(--danger));
}

.row-acts .link-btn:disabled,
.add-input:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.row-acts .link-btn:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

.shared-prefs {
  margin: 14px 20px 10px;
  border-top: 1px solid var(--border);
  color: var(--text-muted);
}

.shared-prefs summary {
  padding: 10px 0;
  cursor: pointer;
  font-size: var(--fs-xs);
  font-weight: var(--fw-medium);
  color: var(--text-muted);
}

.shared-prefs summary:hover {
  color: var(--text);
}

.shared-prefs ul {
  margin: 4px 0 8px;
  padding-inline-start: 18px;
}

.shared-prefs li {
  padding: 3px 0;
  font-size: var(--fs-xs);
  overflow-wrap: anywhere;
}

.activity-body {
  container: activity / inline-size;
  min-width: 0;
}

.hint {
  color: var(--text-muted);
  padding: 20px;
  border-radius: var(--r-md);
}

.mem-form,
.field {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.field {
  gap: 6px;
}

.field label,
.field-label {
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.mem-form textarea {
  width: 100%;
  resize: vertical;
  line-height: 1.6;
}

.command-fields {
  border-top: 1px solid var(--border);
}

.command-fields summary {
  padding: 12px 0 4px;
  cursor: pointer;
}

.command-fields .field {
  margin-top: 12px;
}

.command-fields textarea,
.cmd {
  font-family: var(--font-mono);
}

.cmd {
  margin: 0;
  padding: 12px 14px;
  border: 1px solid var(--term-border);
  border-radius: var(--r-md);
  background: var(--term-bg);
  color: var(--term-text);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

@container memory-page (max-width: 980px) {
  .memory-workspace {
    grid-template-columns: minmax(0, 1fr);
    min-height: auto;
  }
  .environment-grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .scope-panel {
    border-inline-end: 0;
    border-bottom: 1px solid var(--border);
  }
}

@container memory-page (max-width: 560px) {
  .memory-head {
    padding: 14px 16px;
  }
  .head-side {
    width: 100%;
    justify-content: space-between;
    margin-inline-start: 0;
  }
  .head-kpi-sep {
    display: none;
  }
  .rule-composer {
    padding: 12px 14px;
  }
  .empty-library {
    padding: 20px 16px;
  }
}

/* 窄屏或矮屏下不再撑满视口：回到整页滚动，避免内部面板被压到不可用 */
@media (max-width: 1080px), (max-height: 620px) {
  .memory-page {
    display: block !important;
    overflow: auto !important;
  }

  .memory-page > .ledger,
  .memory-page > .activity-body,
  .memory-page > .environment-grid {
    flex: none;
  }

  .ledger {
    grid-template-rows: auto auto;
  }
}


</style>

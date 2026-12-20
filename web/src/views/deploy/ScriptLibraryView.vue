<script setup lang="ts">
import TeamScopeTabs from '@/components/TeamScopeTabs.vue'
import { useResourceScope } from '@/composables/useResourceScope'
import '@/styles/pages/list-check.css'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { resourceChat, takeLibraryDraft } from '@/utils/resourceChat'
import { listHostGroups, type HostGroup } from '@/api/hostGroup'
import LibraryScopeSelect from '@/components/LibraryScopeSelect.vue'
import { getMySetting } from '@/api/setting'
import { toErrorText } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  cloneScript,
  getScript,
  createScript,
  deleteScript,
  importScripts,
  listScripts,
  restoreBuiltinScripts,
  runScript,
  updateScript,
  type ScriptItem,
  type ScriptRunResult,
} from '@/api/script'
import { listHosts, type Host } from '@/api/host'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import RIcon from '@/ridge/RIcon.vue'
import ScriptPreview from './ScriptPreview.vue'
import PanelPager from '@/components/panel/PanelPager.vue'
import PanelState from '@/components/panel/PanelState.vue'

import { automationTabs as tabs, automationRoutes as routeMap } from './automation'

const { scope, scopeKey, within, selectScope } = useResourceScope(true)
const items = ref<ScriptItem[]>([])
const scopedItems = computed(() => items.value.filter(within))
const targets = computed(() => scope.value === 'builtin' ? hosts.value : hosts.value.filter(within))
const groupedTargets = computed(() => {
  if (scope.value === 'all' || scope.value === 'builtin') return aiGroups.value
  const ids = new Set(targets.value.map(h => h.id))
  return aiGroups.value.filter(g => g.hostIds.length && g.hostIds.every(id => ids.has(id)))
})
const hosts = ref<Host[]>([])
const router = useRouter()
const route = useRoute()
const aiScript = ref<ScriptItem | null>(null)
const aiTarget = ref('')
const aiGroups = ref<HostGroup[]>([])
const aiScopeError = ref('')
const fromChat = ref(false)
const aiDialog = computed({ get: () => !!aiScript.value, set: (open: boolean) => { if (!open) aiScript.value = null } })
const chosenGroup = computed(() => groupedTargets.value.find(g => aiTarget.value === 'g:' + g.id))
const chosenHost = computed(() => targets.value.find(h => aiTarget.value === 'h:' + h.id))
async function currentScript(row: ScriptItem) {
  const origin = scopeKey.value
  try {
    const response = await getScript(row.id)
    if (origin !== scopeKey.value || (response.code === 0 && !within(response.data))) return null
    if (response.code !== 0) throw new Error(response.message)
    return response.data
  } catch (e) {
    ElMessage.error(toErrorText(e, '脚本已不可见或读取失败'))
    return null
  }
}
async function openScriptAi(row: ScriptItem) {
  const item = await currentScript(row)
  if (!item) return
  aiScript.value = item
  aiTarget.value = ''
  aiGroups.value = []
  aiScopeError.value = ''
  if (!hosts.value.length) await loadHosts()
  try {
    const r = await listHostGroups()
    if (aiScript.value?.id !== item.id) return
    if (r.code !== 0) throw new Error(r.message)
    aiGroups.value = r.data || []
  } catch (e) { if (aiScript.value?.id === item.id) aiScopeError.value = toErrorText(e, '资源组暂时无法读取') }
}
async function discussScript(s?: ScriptItem | null) {
  if (s) {
    s = await currentScript(s)
    if (!s) return
  }
  const prompt = s
    ? `请解释「${s.name}」的用途、输入和输出，并用 bash 代码块给出改写草稿。\n\n脚本原文：\n${s.script}`
    : '请根据以下需求编写 Shell 脚本，用 bash 代码块给出草稿。\n\n需求：'
  aiScript.value = null
  void router.push(resourceChat({ scriptOnly: true }, prompt))
}
function startScriptCheck() {
  const s = aiScript.value
  const target = chosenHost.value ? { hostId: chosenHost.value.id } : chosenGroup.value?.hostIds.length ? { groupId: chosenGroup.value.id, hostIds: [...chosenGroup.value.hostIds] } : null
  if (!s || !target) return
  const name = chosenHost.value?.name || chosenGroup.value?.name
  const prompt = `请用「${s.name}」检查「${name}」，逐台列出结果、差异和未完成的原因。仅用所选版本做只读检查。版本变化或只读校验未通过时停止，不改用其他命令。`
    + `\n所选脚本：编号 ${s.id}，版本 ${s.updatedAt}。`
  aiScript.value = null
  void router.push(resourceChat(target, prompt, true))
}
const loading = ref(false)
const error = ref('')

const keyword = ref('')
const groupFilter = ref('')
const page = ref(0)
const pageSize = ref(20)
const pageSizes = [20, 50, 100]
const selectedIds = ref(new Set<number>())
const selected = computed(() => paged.value.filter(s => selectedIds.value.has(s.id)))
const canManageBuiltins = ref(false)
const restoringBuiltins = ref(false)

function canDelete(row: ScriptItem) {
  return row.isSystem ? canManageBuiltins.value : row.canEdit === true
}

const groupOptions = computed(() => {
  const names = new Set<string>()
  for (const s of scopedItems.value) {
    if (s.groupName) names.add(s.groupName)
  }
  return [...names].sort((a, b) => a.localeCompare(b, 'zh-CN'))
})

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return scopedItems.value.filter((s) => {
    if (groupFilter.value && s.groupName !== groupFilter.value) return false
    if (!kw) return true
    return (
      s.name.toLowerCase().includes(kw) ||
      (s.description ?? '').toLowerCase().includes(kw) ||
      (s.groupName ?? '').toLowerCase().includes(kw) ||
      s.script.toLowerCase().includes(kw)
    )
  })
})

const paged = computed(() =>
  filtered.value.slice(page.value * pageSize.value, (page.value + 1) * pageSize.value),
)

watch([keyword, groupFilter, pageSize], () => {
  page.value = 0
})

const hasFilter = computed(() => !!keyword.value.trim() || !!groupFilter.value)
const selectable = computed(() => paged.value.filter(s => canDelete(s) || (!s.isSystem && s.canEdit)))
const allChecked = computed(() => selectable.value.length > 0 && selected.value.length === selectable.value.length)
function toggleAll() {
  selectedIds.value = new Set(allChecked.value ? [] : selectable.value.map(s => s.id))
}
watch(paged, () => { selectedIds.value.clear() })
watch(filtered, rows => {
  page.value = Math.min(page.value, Math.max(0, Math.ceil(rows.length / pageSize.value) - 1))
})

// 以内容区实际宽度切换预览，侧栏折叠及窄窗下仍可通过名称查看全文。
const workspace = ref<HTMLElement>()
const wide = ref(false)
const activeId = ref<number>()
const activeRow = computed(() => paged.value.find(s => s.id === activeId.value) ?? paged.value[0])
let widthObserver: ResizeObserver | undefined
onMounted(() => {
  if (!workspace.value || !window.ResizeObserver) return
  widthObserver = new ResizeObserver(([entry]) => { wide.value = entry.contentRect.width >= 1050 })
  widthObserver.observe(workspace.value)
})
onBeforeUnmount(() => widthObserver?.disconnect())
function selectScript(row: ScriptItem) {
  activeId.value = row.id
  if (!wide.value) void showScript(row)
}
const builtinIcons = new Map([
  ['最近登录', 'history'], ['系统信息', 'server'], ['监听端口', 'network'], ['内存占用前 10 进程', 'chart-no-axes-combined'],
  ['CPU 占用前 10 进程', 'cpu'], ['系统负载', 'activity'], ['内存占用', 'memory-stick'], ['磁盘使用情况', 'hard-drive'],
])
function scriptIcon(row: ScriptItem) {
  return (row.isSystem && builtinIcons.get(row.name)) || 'file-code'
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const r = await listScripts()
    if (r.code !== 0) throw new Error(r.message || '读取脚本库失败')
    items.value = r.data ?? []
  } catch (e) {
    error.value = toErrorText(e, '读取脚本库失败')
  } finally {
    loading.value = false
  }
}

async function loadHosts() {
  try {
    const r = await listHosts()
    if (r.code === 0) hosts.value = r.data ?? []
  } catch {
    // 主机列表拉不到只影响执行弹窗，不影响脚本管理
  }
}

// ---------------- 新建 / 编辑 ----------------
const editorOpen = ref(false)
const editingId = ref<number | null>(null)
const saving = ref(false)
const shareTeam = ref<number | null>(null)
const editableScope = ref(true)
const form = ref({ name: '', description: '', groupName: '', script: '' })

function openCreate() {
  shareTeam.value = null; editableScope.value = true
  fromChat.value = false
  editingId.value = null
  form.value = { name: '', description: '', groupName: groupFilter.value, script: '#!/bin/bash\n' }
  editorOpen.value = true
}

async function openEdit(selected: ScriptItem) {
  const row = await currentScript(selected)
  if (!row || !row.canEdit) return
  shareTeam.value = row.teamId ?? null; editableScope.value = !!row.canShare
  fromChat.value = false
  editingId.value = row.id
  form.value = {
    name: row.name,
    description: row.description ?? '',
    groupName: row.groupName ?? '',
    script: row.script,
  }
  editorOpen.value = true
}

async function save() {
  if (saving.value) return
  if (!form.value.name.trim()) {
    ElMessage.warning('脚本名称不能为空')
    return
  }
  if (!form.value.script.trim()) {
    ElMessage.warning('脚本内容不能为空')
    return
  }
  saving.value = true
  try {
    const body = { ...form.value, ...(editableScope.value ? { visibility: shareTeam.value == null ? 'PRIVATE' as const : 'TEAM' as const, teamId: shareTeam.value } : {}) }
    const r = editingId.value ? await updateScript(editingId.value, body) : await createScript(body)
    if (r.code !== 0) throw new Error(r.message || '保存失败')
    ElMessage.success('已保存')
    editorOpen.value = false
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    saving.value = false
  }
}

// ---------------- 克隆 / 删除 / 分组 ----------------
async function loadBuiltinPermission() {
  try {
    const result = await getMySetting()
    canManageBuiltins.value = result.code === 0 && result.data?.canWriteSharedSettings === true
  } catch {
    canManageBuiltins.value = false
  }
}

async function restoreDefaults() {
  if (!canManageBuiltins.value || restoringBuiltins.value) return
  restoringBuiltins.value = true
  try {
    const result = await restoreBuiltinScripts()
    if (result.code !== 0) throw new Error(result.message || '恢复默认内置脚本失败')
    ElMessage.success(result.data ? `已恢复 ${result.data} 个默认内置脚本` : '没有可补齐的默认内置脚本')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '恢复默认内置脚本失败'))
  } finally {
    restoringBuiltins.value = false
  }
}
async function clone(row: ScriptItem) {
  try {
    const r = await cloneScript(row.id)
    if (r.code !== 0) throw new Error(r.message || '克隆失败')
    ElMessage.success(`已克隆为「${r.data?.name ?? '副本'}」`)
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '克隆失败'))
  }
}

async function remove(row: ScriptItem) {
  try {
    const message = row.isSystem
      ? `删除系统内置脚本「${row.name}」？所有账号的脚本库都会移除该项，可通过「恢复默认内置脚本」找回。`
      : `删除脚本「${row.name}」？`
    await ElMessageBox.confirm(message, '确认删除', {
      autofocus: false,
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    const r = await deleteScript(row.id)
    if (r.code !== 0) throw new Error(r.message || '删除失败')
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  }
}

const batchActing = ref(false)

async function removeSelected() {
  const rows = selected.value.filter(canDelete)
  if (!rows.length) {
    ElMessage.warning('所选项中没有可删除的脚本')
    return
  }
  try {
    const shared = rows.some(row => row.isSystem) ? '内置脚本会从所有账号的脚本库移除。' : ''
    await ElMessageBox.confirm(`删除选中的 ${rows.length} 个脚本？${shared}`, '确认删除', {
      autofocus: false,
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  batchActing.value = true
  let failed = 0
  for (const row of rows) {
    try {
      const r = await deleteScript(row.id)
      if (r.code !== 0) failed++
    } catch {
      failed++
    }
  }
  batchActing.value = false
  selectedIds.value.clear()
  if (failed) ElMessage.warning(`有 ${failed} 个脚本删除失败`)
  else ElMessage.success('已删除')
  await load()
}

/** 给选中的脚本批量设置分组；内置脚本不参与（不能改）。 */
async function batchGroup() {
  const rows = selected.value.filter(s => !s.isSystem && s.canEdit)
  if (!rows.length) {
    ElMessage.warning('所选项中无可修改的脚本（内置脚本不支持修改）')
    return
  }
  let group = ''
  try {
    const r = await ElMessageBox.prompt('输入分组名（留空表示不分组）', '设置分组', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      inputValue: rows[0]?.groupName ?? '',
      inputPlaceholder: '例如：日常巡检',
    })
    group = (r.value ?? '').trim()
  } catch {
    return
  }
  batchActing.value = true
  let failed = 0
  for (const row of rows) {
    try {
      const r = await updateScript(row.id, {
        name: row.name,
        description: row.description ?? '',
        groupName: group,
        script: row.script,
      })
      if (r.code !== 0) failed++
    } catch {
      failed++
    }
  }
  batchActing.value = false
  selectedIds.value.clear()
  if (failed) ElMessage.warning(`有 ${failed} 个脚本设置失败`)
  else ElMessage.success('已设置分组')
  await load()
}

// ---------------- 导入 / 导出 ----------------
const fileInput = ref<HTMLInputElement | null>(null)

function pickFile() {
  fileInput.value?.click()
}

async function onFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  try {
    const raw = JSON.parse(await file.text())
    const list = Array.isArray(raw) ? raw : Array.isArray(raw?.scripts) ? raw.scripts : null
    if (!list) throw new Error('文件中未找到脚本数组')
    const body = (list as Array<Record<string, unknown>>)
      .map((x) => ({
        name: String(x.name ?? '').trim(),
        description: String(x.description ?? ''),
        groupName: String(x.groupName ?? ''),
        script: String(x.script ?? ''),
      }))
      .filter((x) => x.name && x.script)
    if (!body.length) throw new Error('无可导入的脚本')
    const r = await importScripts(body)
    if (r.code !== 0) throw new Error(r.message || '导入失败')
    ElMessage.success(`已导入 ${r.data?.imported ?? 0} 条`)
    const skipped = r.data?.skipped ?? []
    if (skipped.length) {
      await ElMessageBox.alert(skipped.join('、'), `有 ${skipped.length} 条被跳过（同名或内容不合法）`, {
        confirmButtonText: '知道了',
      })
    }
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '导入失败，请确认是 JSON 文件'))
  }
}

async function exportAll() {
  let visible: ScriptItem[]
  try {
    const response = await listScripts()
    if (response.code !== 0) throw new Error(response.message)
    visible = response.data.filter(within)
  } catch (e) { ElMessage.error(toErrorText(e, '导出前无法核对脚本权限')); return }
  const body = visible.map((s) => ({
    name: s.name,
    description: s.description ?? '',
    groupName: s.groupName ?? '',
    script: s.script,
  }))
  const url = URL.createObjectURL(
    new Blob([JSON.stringify(body, null, 2)], { type: 'application/json' }),
  )
  const a = document.createElement('a')
  a.href = url
  a.download = 'scripts.json'
  a.click()
  URL.revokeObjectURL(url)
}

// ---------------- 查看全文 ----------------
const detailOpen = ref(false)
const detail = ref<ScriptItem | null>(null)

async function showScript(row: ScriptItem) {
  detail.value = await currentScript(row)
  if (!detail.value) return
  detailOpen.value = true
}

/** 从详情弹窗直接执行：先关弹窗再开执行窗，避免两层弹层叠在一起。 */
function runFromDetail() {
  const row = detail.value
  if (!row) return
  detailOpen.value = false
  void openRun(row)
}

// ---------------- 执行 ----------------
const runOpen = ref(false)
const runTarget = ref<ScriptItem | null>(null)
const runHostId = ref<number | null>(null)
const running = ref(false)
const runResult = ref<ScriptRunResult | null>(null)
const runError = ref('')
watch(runHostId, () => {
  runSeq++
  runResult.value = null
  runError.value = ''
  running.value = false
}, { flush: 'sync' })
/**
 * 执行序号：每次点「执行」绑定脚本 + 主机 + 序号。
 *
 * <p>弹窗可以关掉再打开另一个脚本，旧请求返回时 runTarget/runHostId 已经变了；
 * 没有序号的话，A 脚本的输出会出现在 B 脚本的窗口里，看起来像 B 的真实结果。
 */
let runSeq = 0

// 标题栏、遮罩、Esc 和底部关闭都经由同一个状态作废请求；关闭不撤销后端执行。
watch(runOpen, (open) => {
  if (!open) {
    runSeq += 1
    running.value = false
  }
}, { flush: 'sync' })

async function openRun(row: ScriptItem) {
  const request = ++runSeq
  running.value = false
  runTarget.value = row
  runResult.value = null
  runError.value = ''
  if (!hosts.value.length) await loadHosts()
  if (request !== runSeq) return
  if (!targets.value.some(h => h.id === runHostId.value)) runHostId.value = targets.value[0]?.id ?? null
  runOpen.value = true
}

function closeRun() {
  runOpen.value = false
}

async function doRun() {
  const script = runTarget.value
  const hostId = runHostId.value
  // 执行期间固定脚本与主机快照：之后换脚本、关弹窗都不影响这一次提交
  if (!script || !hostId || running.value || !within(script) || !targets.value.some(h => h.id === hostId)) return
  const seq = ++runSeq
  running.value = true
  runResult.value = null
  runError.value = ''
  try {
    const r = await runScript(hostId, script.id)
    if (seq !== runSeq) return
    if (r.code !== 0) throw new Error(r.message || '执行失败')
    runResult.value = r.data ?? null
  } catch (e) {
    if (seq === runSeq) runError.value = toErrorText(e, '执行失败')
  } finally {
    if (seq === runSeq) running.value = false
  }
}

const runOutput = computed(() => {
  const r = runResult.value
  if (!r) return ''
  const parts: string[] = []
  if (r.stdout) parts.push(r.stdout.trimEnd())
  if (r.stderr) parts.push('[stderr]\n' + r.stderr.trimEnd())
  // 后端会给出退出码之外的原因（护栏拒绝、超时等），只显示“无输出”会把失败说成空结果
  if (r.error) parts.push('[错误] ' + r.error)
  if (!parts.length) parts.push('（无输出）')
  return parts.join('\n')
})

function fmtTime(s: string | null) {
  if (!s) return '—'
  const d = new Date(s)
  return Number.isNaN(d.getTime()) ? s : d.toLocaleString('zh-CN', { hour12: false })
}

onMounted(() => {
  void load()
  void loadHosts()
  void loadBuiltinPermission()
})
watch(() => route?.name === 'script-library' ? route.query.draft : undefined, key => {
  if (!key) return
  const text = takeLibraryDraft(key)
  if (text == null) return
  openCreate()
  fromChat.value = true
  form.value.script = text
}, { immediate: true })
watch(scopeKey, () => {
  selectedIds.value.clear()
  page.value = 0
  groupFilter.value = ''
  ++runSeq
  running.value = false
  runOpen.value = false
  runHostId.value = null
  detailOpen.value = false
  aiScript.value = null
  aiTarget.value = ''
  editorOpen.value = false
}, { flush: 'sync' })
</script>

<template>
  <div ref="workspace" class="sk-page script-lib-page">
    <ResourceHeading title="脚本执行">
      <template #meta>在指定主机上执行只读脚本，或在计划任务中复用。</template>
      <template #actions>
        <button class="sk-btn lib-action" @click="discussScript()"><RIcon name="sparkles" :size="16" />AI 编写脚本</button>
        <button class="sk-btn sk-btn-primary lib-action" @click="openCreate"><RIcon name="plus" :size="17" />新建脚本</button>
      </template>
      <template #tabs>
        <ModuleTabs class="module-tabs" :tabs="tabs" :route-map="routeMap" />
      </template>
    </ResourceHeading>
    <TeamScopeTabs :scope="scope" :count="scopedItems.length" builtins @change="selectScope">
      <span v-if="scope === 'team'">新脚本默认仅自己可见，可在编辑时选择共享团队</span>
    </TeamScopeTabs>

    <PanelState v-if="error" kind="error" title="读取脚本库失败" :message="error" @retry="load" />

    <PanelState v-else-if="loading && !items.length" kind="loading" title="正在加载脚本库…" />

    <div v-else class="script-workspace" :class="{ split: wide && activeRow }">
      <section class="script-list" aria-label="脚本库" :aria-busy="loading">
        <div class="lib-tools">
          <h2>脚本库 <span>{{ filtered.length }}</span></h2>
          <label class="lib-search">
            <RIcon name="search" :size="16" />
            <input v-model="keyword" type="search" aria-label="搜索脚本名称、用途或内容" placeholder="搜索名称、用途或内容" />
          </label>
          <el-select v-model="groupFilter" class="lib-group-filter" aria-label="按分组筛选" placeholder="全部分组" clearable>
            <el-option v-for="g in groupOptions" :key="g" :label="g" :value="g" />
          </el-select>
          <button class="lib-icon" :disabled="loading" title="刷新" aria-label="刷新脚本列表" @click="load">
            <RIcon name="refresh-cw" :size="16" />
          </button>
          <el-dropdown trigger="click" placement="bottom-end">
            <button class="lib-icon" aria-label="脚本库管理" title="脚本库管理"><RIcon name="ellipsis" /></button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item @click="pickFile"><RIcon name="upload" :size="15" />导入</el-dropdown-item>
                <el-dropdown-item @click="exportAll"><RIcon name="download" :size="15" />导出全部</el-dropdown-item>
                <el-dropdown-item v-if="canManageBuiltins" divided :disabled="restoringBuiltins || loading || batchActing" @click="restoreDefaults">
                  <RIcon name="rotate-ccw" :size="15" />{{ restoringBuiltins ? '恢复中…' : '恢复默认内置脚本' }}
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
        <template v-if="paged.length">
          <div class="lib-grid lib-columns" :class="{ batching: selected.length }">
            <label v-if="selectable.length" class="lib-check">
              <input type="checkbox" class="list-check" aria-label="全选本页可管理的脚本" :checked="allChecked"
                :indeterminate="!!selected.length && !allChecked" :disabled="!selectable.length || batchActing" @change="toggleAll" />
            </label>
            <span v-else />
            <div v-if="selected.length" class="lib-batch">
              <span role="status">已选 {{ selected.length }} 项</span>
              <button v-if="selected.some(s => !s.isSystem && s.canEdit)" :disabled="batchActing" @click="batchGroup">分组</button>
              <button v-if="selected.some(canDelete)" class="danger" :disabled="batchActing" @click="removeSelected">删除</button>
              <button :disabled="batchActing" @click="selectedIds.clear()">取消选择</button>
            </div>
            <template v-else>
              <span>脚本名称 / 用途</span>
              <span class="lib-group">分组</span>
              <span class="lib-source">来源</span>
              <span class="lib-end">操作</span>
            </template>
          </div>
          <ul class="lib-rows">
            <li v-for="row in paged" :key="row.id" class="lib-grid lib-row"
              :class="{ 'is-active': wide && row === activeRow, 'is-checked': selectedIds.has(row.id) }">
              <label v-if="selectable.length" class="lib-check">
                <input v-model="selectedIds" type="checkbox" class="list-check" :value="row.id" :aria-label="'选择脚本 ' + row.name"
                  :disabled="batchActing || !selectable.includes(row)" />
              </label>
              <span v-else />
              <div class="script-name">
                <span class="script-glyph"><RIcon :name="scriptIcon(row)" :size="19" /></span>
                <div class="script-summary">
                  <button class="name-link" :title="row.name" :aria-pressed="wide ? row === activeRow : undefined"
                    @click="selectScript(row)">{{ row.name }}</button>
                  <span v-if="row.description" class="script-desc" :title="row.description">{{ row.description }}</span>
                  <span class="mobile-meta">{{ row.isSystem ? '系统内置' : row.teamId ? '团队共享' : '私有' }} · {{ row.groupName || '未分组' }}</span>
                </div>
              </div>
              <span class="lib-group" :title="row.groupName || '未分组'">
                <RIcon name="folder" :size="15" /><span>{{ row.groupName || '未分组' }}</span>
              </span>
              <span class="lib-source">
                <RIcon :name="row.isSystem ? 'shield-check' : row.teamId ? 'users' : 'lock'" :size="15" />
                {{ row.isSystem ? '系统内置' : row.teamId ? '团队共享' : '私有' }}
              </span>
              <div class="row-acts">
                <button class="lib-run" :aria-label="'执行 ' + row.name" @click="openRun(row)">
                  <RIcon name="play" :size="14" />执行
                </button>
                <button v-if="!wide" class="lib-icon ai-tool" title="AI 脚本助手" :aria-label="'AI 脚本助手 · ' + row.name" @click="openScriptAi(row)">
                  <RIcon name="sparkles" :size="16" /><span class="visually-hidden">AI 脚本助手</span>
                </button>
                <el-dropdown trigger="click" placement="bottom-end">
                  <button class="lib-icon" :aria-label="row.name + ' 的更多操作'" title="更多操作"><RIcon name="ellipsis" /></button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item @click="showScript(row)"><RIcon name="eye" :size="15" />查看全文</el-dropdown-item>
                      <el-dropdown-item v-if="wide" @click="openScriptAi(row)"><RIcon name="sparkles" :size="15" />AI 脚本助手</el-dropdown-item>
                      <el-dropdown-item @click="clone(row)"><RIcon name="copy" :size="15" />克隆</el-dropdown-item>
                      <el-dropdown-item v-if="!row.isSystem && row.canEdit" @click="openEdit(row)"><RIcon name="square-pen" :size="15" />编辑</el-dropdown-item>
                      <el-dropdown-item v-if="canDelete(row)" class="danger" divided @click="remove(row)"><RIcon name="trash-2" :size="15" />删除</el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </div>
            </li>
          </ul>
          <PanelPager v-if="filtered.length > pageSizes[0]" v-model:page="page" v-model:page-size="pageSize"
            :total="filtered.length" :sizes="pageSizes" :show-jump="filtered.length > pageSize" />
        </template>
        <div v-else class="lib-empty">
          <RIcon name="file-search" :size="30" />
          <strong>{{ hasFilter ? '没有匹配的脚本' : '脚本库为空' }}</strong>
          <button v-if="hasFilter" class="sk-btn" @click="keyword = ''; groupFilter = ''">清空筛选</button>
          <button v-else class="sk-btn" @click="pickFile">导入脚本</button>
        </div>
      </section>
      <ScriptPreview v-if="wide && activeRow" :row="activeRow" @expand="showScript" @run="openRun" @ai="openScriptAi" />
    </div>

    <input ref="fileInput" type="file" accept=".json,application/json" hidden @change="onFileChange" />

    <el-dialog v-model="aiDialog" :title="`AI 脚本助手 · ${aiScript?.name ?? ''}`"
      width="min(600px, 94vw)" align-center append-to-body>
      <div v-if="aiScript" class="script-handoff">
        <pre class="console">{{ aiScript.script }}</pre>
        <section class="script-ai-option">
          <h3>解释与改写</h3>
          <button type="button" class="sk-btn sk-btn-ghost" @click="discussScript(aiScript)">打开分析对话</button>
        </section>
        <section class="script-ai-option">
          <h3>排查主机</h3>
          <div class="script-ai-controls">
            <select v-model="aiTarget" aria-label="排查目标">
              <option value="">选择主机或资源组</option>
              <optgroup v-if="hosts.length" label="主机">
                <option v-for="h in targets" :key="h.id" :value="'h:' + h.id">{{ h.name }}</option>
              </optgroup>
              <optgroup v-if="groupedTargets.length" label="资源组">
                <option v-for="g in groupedTargets" :key="g.id" :value="'g:' + g.id" :disabled="!g.hostIds.length">
                  {{ g.name }} · {{ g.hostIds.length }} 台
                </option>
              </optgroup>
            </select>
            <button type="button" class="sk-btn sk-btn-primary" :disabled="!chosenHost && !chosenGroup?.hostIds.length"
              @click="startScriptCheck">开始只读排查</button>
          </div>
          <p v-if="chosenGroup" class="muted">{{ chosenGroup.hosts.map(h => h.name).join('、') }}</p>
          <p v-if="aiScopeError" role="alert">{{ aiScopeError }}</p>
        </section>
      </div>
    </el-dialog>

    <!-- 查看全文 -->
    <el-dialog v-model="detailOpen" :title="detail?.name ?? '脚本'" width="min(720px, 94vw)" align-center append-to-body>
      <div v-if="detail" class="detail">
        <div class="detail-meta">
          <el-tag v-if="detail.groupName" size="small" type="info">{{ detail.groupName }}</el-tag>
          <el-tag v-if="detail.isSystem" size="small" type="warning">内置</el-tag>
          <span class="muted">{{ detail.description || '' }}</span>
          <span class="muted">创建于 {{ fmtTime(detail.createdAt) }}</span>
        </div>
        <pre class="console">{{ detail.script }}</pre>
      </div>
      <template #footer>
        <div class="footer-acts">
          <button class="sk-btn" @click="detailOpen = false">关闭</button>
          <button v-if="detail" class="sk-btn sk-btn-ai" @click="detailOpen = false; openScriptAi(detail)">AI 脚本助手</button>
          <button v-if="detail" class="sk-btn sk-btn-primary" @click="runFromDetail">执行</button>
        </div>
      </template>
    </el-dialog>

    <!-- 新建 / 编辑 -->
    <el-dialog
      v-model="editorOpen"
      :title="fromChat ? '将对话草稿存入脚本库' : editingId ? '编辑脚本' : '新建脚本'"
      width="min(680px, 92vw)"
     align-center append-to-body>
      <div class="script-form">
        <LibraryScopeSelect v-if="editorOpen && editableScope" v-model="shareTeam" />
        <label>
          <span>名称</span>
          <input v-model="form.name" maxlength="100" placeholder="例如：检查日志" />
        </label>
        <label>
          <span>分组</span>
          <input
            v-model="form.groupName"
            list="script-groups"
            maxlength="64"
            placeholder="可选，输入或选择已有分组"
          />
          <datalist id="script-groups">
            <option v-for="g in groupOptions" :key="g" :value="g" />
          </datalist>
        </label>
        <label>
          <span>描述</span>
          <input v-model="form.description" maxlength="255" placeholder="可选" />
        </label>
        <label>
          <span>脚本内容</span>
          <textarea v-model="form.script" rows="14" spellcheck="false" placeholder="#!/bin/bash" />
        </label>
      </div>
      <template #footer>
        <button class="sk-btn" @click="editorOpen = false">取消</button>
        <button class="sk-btn sk-btn-primary" :disabled="saving" @click="save">
          {{ saving ? '保存中…' : fromChat ? '保存到脚本库' : '保存' }}
        </button>
      </template>
    </el-dialog>

    <!-- 执行 -->
    <el-dialog v-model="runOpen" :title="`执行 · ${runTarget?.name ?? ''}`" width="min(760px, 94vw)" align-center append-to-body>
      <div class="run-bar">
        <el-select v-model="runHostId" placeholder="选择主机" style="width: 240px" :disabled="running">
          <el-option v-for="h in targets" :key="h.id" :label="h.name" :value="h.id" />
        </el-select>
        <button class="sk-btn sk-btn-primary" :disabled="running || !runHostId" @click="doRun">
          {{ running ? '执行中…' : '执行' }}
        </button>
        <span v-if="runResult" class="run-status" :class="runResult.success ? 'ok' : 'bad'">
          {{ runResult.success ? '执行成功' : '执行失败' }}
          · 退出码 {{ runResult.exitCode ?? '—' }} · {{ runResult.durationMs }}ms
          <template v-if="runResult.error"> · {{ runResult.error }}</template>
        </span>
      </div>
      <pre class="console run-console">{{
        runError || runOutput || '选择主机后点「执行」'
      }}</pre>
      <template #footer>
        <button class="sk-btn" @click="closeRun">关闭</button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.script-handoff { display: grid; gap: 14px; }
.script-handoff pre { margin: 0; max-height: 175px; overflow: auto; font-size: 0.875rem; }
.script-ai-option { display: grid; grid-template-columns: 1fr auto; align-items: center; gap: 8px 12px; padding: 12px 0 0; border-top: 1px solid var(--border); }
.script-ai-option h3 { margin: 0; color: var(--text); font-size: 0.9375rem; }
.script-ai-option p { grid-column: 1 / -1; margin: 0; overflow-wrap: anywhere; }
.script-ai-controls { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; min-width: 0; }
.script-ai-controls select { min-width: 0; max-width: 100%; padding: 7px 10px; color: var(--text); background: var(--bg-input); border: 1px solid var(--border-strong); border-radius: var(--r-sm); font: inherit; }
@media (max-width: 530px) {
  .script-ai-option:has(.script-ai-controls) { grid-template-columns: 1fr; }
  .script-ai-controls { justify-content: flex-start; }
}
.script-lib-page { display:flex;flex-direction:column;gap:18px;min-width:0 }
.lib-action { display:inline-flex;align-items:center;gap:7px }
.module-tabs { margin-bottom:0 }
.muted { color:var(--text-muted) }
.script-workspace { display:grid;grid-template-columns:minmax(0,1fr);align-items:start;gap:18px }
.script-workspace.split { grid-template-columns:minmax(0,1fr) clamp(348px,29%,450px) }
.script-list {
  container-type:inline-size;min-width:0;overflow:hidden;
  background:var(--bg-card);border:1px solid var(--border);border-radius:16px;box-shadow:var(--rz-shadow);
}
.lib-tools,.lib-tools h2,.lib-search,.lib-icon,.lib-check,.lib-batch,.lib-group,.lib-source,
.script-name,.script-glyph,.row-acts,.lib-run,.lib-empty { display:flex;align-items:center }
.lib-tools { gap:8px;padding:16px 18px 16px 22px }
.lib-tools h2 { margin:0 auto 0 0;color:var(--text);font-size:16px;font-weight:620;gap:8px;white-space:nowrap }
.lib-tools h2 span {
  font:550 12px/21px var(--font-sans);font-variant-numeric:tabular-nums;min-width:23px;padding:0 6px;
  border-radius:7px;text-align:center;background:var(--bg-subtle);color:var(--text-muted);
}
.lib-search {
  gap:8px;width:clamp(190px,31%,310px);padding:0 10px;height:35px;
  border:1px solid var(--border);border-radius:9px;background:var(--bg-input);color:var(--text-muted);
}
.lib-search:focus-within { box-shadow:0 0 0 3px var(--accent-soft);border-color:var(--accent) }
.lib-search input { min-width:0;width:100%;background:none;border:none;padding:0;outline:none;color:var(--text);font:inherit;font-size:13px }
.lib-search input::placeholder { color:var(--text-muted) }
.lib-group-filter { width:128px;min-width:0 }
.lib-icon,.lib-run,.lib-batch button,.name-link {
  font:inherit;cursor:pointer;background:none;border:0;padding:0;color:inherit;
  transition:color .16s,background-color .16s;
}
.lib-icon { justify-content:center;width:34px;height:34px;border-radius:8px;color:var(--text-muted) }
.lib-tools .lib-icon { border:1px solid var(--border) }
.lib-icon:hover,.lib-icon[aria-expanded=true],.lib-batch button:hover { color:var(--accent);background:var(--accent-soft) }
.lib-icon:disabled,.lib-batch button:disabled { cursor:default;opacity:.55 }
.lib-grid { display:grid;grid-template-columns:52px minmax(0,1fr) minmax(98px,16%) minmax(110px,17%) 157px;align-items:center;padding-right:14px }
.split .lib-grid { grid-template-columns:52px minmax(0,1fr) minmax(98px,17%) minmax(110px,18%) 118px }
.lib-columns { background:var(--bg-subtle);min-height:40px;font-size:12px;font-weight:550;color:var(--text-muted);border-block:1px solid var(--border) }
.lib-end { text-align:center;padding-left:14px }
.lib-check { position:relative;z-index:1;align-self:stretch;justify-content:center;cursor:pointer }
.lib-check:has(input:disabled) { cursor:default }
.lib-columns.batching { background:var(--accent-soft);color:var(--accent) }
.lib-batch { gap:8px;grid-column:2/-1 }
.lib-batch button { min-height:32px;padding:0 9px;border-radius:7px }
.lib-batch .danger,.danger { color:var(--danger) }
.lib-rows { list-style:none;margin:0;padding:0 }
.lib-row { position:relative;min-height:68px;color:var(--text-muted);font-size:13px;transition:background-color .16s }
.lib-row + .lib-row { border-top:1px solid color-mix(in srgb,var(--border) 72%,transparent) }
.lib-row:hover,.lib-row.is-checked { background:var(--bg-hover) }
.lib-row.is-active { background:color-mix(in srgb,var(--accent) 6%,var(--bg-card));box-shadow:inset 3px 0 var(--accent) }
.script-name { min-width:0;gap:12px;padding:10px 16px 10px 0 }
.script-glyph {
  flex:none;width:36px;height:36px;justify-content:center;border-radius:11px;
  color:var(--text-muted);background:var(--bg-subtle);border:1px solid var(--border);
}
.is-active .script-glyph { color:var(--accent);background:var(--bg-card);border-color:var(--accent-border) }
.script-summary { min-width:0;display:grid;gap:3px }
.name-link,.script-desc,.mobile-meta,.lib-group span { min-width:0;overflow:hidden;white-space:nowrap;text-overflow:ellipsis }
.name-link { font-size:14px;font-weight:600;line-height:1.5;text-align:left;color:var(--text) }
.name-link::after { content:'';position:absolute;inset:0 }
.name-link:hover,.is-active .name-link { color:var(--accent) }
.script-desc,.mobile-meta { font-size:12.5px;line-height:1.55 }
.mobile-meta { display:none }
.lib-group,.lib-source { gap:7px;padding-right:12px;min-width:0 }
.lib-source .rz-i,.lib-group .rz-i { opacity:.8 }
.row-acts { justify-content:flex-end;gap:4px;position:relative }
.lib-run { justify-content:center;gap:6px;height:32px;padding:0 10px;color:var(--text);font-weight:500;border-radius:8px }
.lib-run:hover,.is-active .lib-run { color:var(--accent);background:var(--accent-soft) }
.lib-empty { flex-direction:column;justify-content:center;gap:14px;min-height:250px;color:var(--text-muted);border-top:1px solid var(--border) }
.lib-empty strong { font-size:15px;color:var(--text) }
.visually-hidden { position:absolute;width:1px;height:1px;clip-path:inset(50%);overflow:hidden }
.script-list :deep(.p-pager) { flex-wrap:wrap;padding:12px 16px;border-top:1px solid var(--border) }
@container (max-width:655px) {
  .lib-tools { display:grid;grid-template-columns:minmax(0,1fr) 24px 34px 34px;padding:12px;gap:7px }
  .lib-tools h2 { grid-column:1/3;margin-left:4px }
  .lib-search { grid-area:2/1/3/2;width:100%;min-width:0 }
  .lib-group-filter { grid-area:2/2/3/-1;width:100% }
  .lib-end { padding-right:10px }
  .lib-grid { grid-template-columns:42px minmax(0,1fr) auto;padding-right:8px }
  .lib-group,.lib-source,.script-glyph { display:none }
  .mobile-meta { display:block;font-size:11px }
  .script-name { padding-right:4px }
  .row-acts { gap:0 }
  .row-acts .lib-icon { width:35px;height:44px }
  .lib-run { height:44px;padding:0 5px }
  .lib-run .rz-i { display:none }
  .lib-batch { gap:2px }
  .lib-batch button { padding:0 6px }
}
@container (max-width:337px) {
  .lib-search { grid-column:1/-1 }
  .lib-group-filter { grid-area:3/1/4/-1 }
}

.detail {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.detail-meta {
  display: flex;
  flex-wrap: wrap;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-sm);
}

.footer-acts {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}

/* 控制台：与安装日志保持同一套深底等宽样式 */
.console {
  margin: 0;
  padding: 12px 14px;
  border-radius: var(--r-sm);
  background: var(--term-bg);
  color: var(--term-text);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  line-height: 1.7;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-height: 60vh;
  overflow: auto;
}

.run-console {
  min-height: 220px;
  max-height: 55vh;
}

.run-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
  flex-wrap: wrap;
}

.run-status {
  font-size: 13px;
}

.run-status.ok {
  color: var(--success);
}

.run-status.bad {
  color: var(--danger);
}

.script-form { display: flex; flex-direction: column; gap: 14px; }
.script-form label { display: flex; flex-direction: column; gap: 6px; font-size: var(--fs-sm); }
.script-form input,
.script-form textarea {
  width: 100%;
  box-sizing: border-box;
  padding: 9px 12px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--text);
  background: var(--bg-input);
}
.script-form textarea {
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 1.6;
  resize: vertical;
}
</style>

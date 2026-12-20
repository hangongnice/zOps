<script lang="ts">
// 离开编辑器进入对话后，只在本窗口暂存原稿；SQL 正文不进入会话、URL 或浏览器存储。
const editorBackups = new Map<string, string>()
</script>
<script setup lang="ts">
import '@/styles/pages/engine.css'
import DbQueryCatalog from '@/components/database/DbQueryCatalog.vue'
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import HostSetupLink from '@/components/HostSetupLink.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import ServiceBlockedStage from '@/components/panel/ServiceBlockedStage.vue'
import { computed, nextTick, reactive, ref, watch } from 'vue'
import { useHostRoute } from '@/composables/useHostRoute'
import { useRoute, useRouter } from 'vue-router'
import NavIcon from '@/components/NavIcon.vue'
import RIcon from '@/ridge/RIcon.vue'
import { resourceChat, takeQueryDraft, type SqlContext } from '@/utils/resourceChat'
import { workspaceKey } from '@/utils/workspace'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { listHosts, type Host } from '@/api/host'
import {
  controlDbService,
  createDatabase,
  createDbInstance,
  deleteDbInstance,
  detectDatabases,
  dropDatabase,
  getDbOverview,
  hostDbAddGrant,
  hostDbControlService,
  hostDbCreateDatabase,
  hostDbDropDatabase,
  hostDbOverview,
  hostDbQuery,
  hostDbRedisExec,
  hostDbRevokeGrant,
  hostDbTables,
  hostDbUpdateDescription,
  hostDbUsers,
  listDatabases,
  listDbInstances,
  listTables,
  runQuery,
  testDbInstance,
  updateDbDescription,
  updateDbInstance,
  type DbEngine,
  type DbInstance,
  type DbInstanceForm,
  type DbOverviewRow,
  type DetectedDatabase,
  type HostDbTarget,
  type HostDbUser,
  type QueryResult,
} from '@/api/database'
import type { ModuleTab } from '@/components/panel/moduleTab'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import PanelPager from '@/components/panel/PanelPager.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import DbSettingPanel from '@/components/database/DbSettingPanel.vue'
import DbConnDrawer from '@/components/database/DbConnDrawer.vue'
import DbUsersDrawer from '@/components/database/DbUsersDrawer.vue'
import DbTerminalDrawer from '@/components/database/DbTerminalDrawer.vue'
import DbBackupDrawer from '@/components/database/DbBackupDrawer.vue'

const router = useRouter()
const route = useRoute()

const instances = ref<DbInstance[]>([])
const hosts = ref<Host[]>([])
const loading = ref(false)
const loadError = ref('')
const hostsLoading = ref(false)
const hostsError = ref('')
const targetReady = ref(false)

const NAME_MAX = 64
const DB_USER_MAX = 64
const NOTE_MAX = 255

const ENGINE_LABEL: Record<DbEngine, string> = {
  mysql: 'MySQL',
  postgres: 'PostgreSQL',
  redis: 'Redis',
  mongodb: 'MongoDB',
}
const DEFAULT_PORT: Record<DbEngine, number> = {
  mysql: 3306,
  postgres: 5432,
  redis: 6379,
  mongodb: 27017,
}

const engineTab = ref<DbEngine>('mysql')
const engineLabel = computed(() => ENGINE_LABEL[engineTab.value])

/** 当前筛选的主机 ID（默认自动选中第一台受管主机以即时识别该主机的数据库进程）。 */
const hostFilter = ref<number | null>(null)
const detected = ref<DetectedDatabase[]>([])
const detectionWarnings = ref<string[]>([])
const detecting = ref(false)
const detectionError = ref('')
const detectionRefresh = ref(0)

/** 统一的可选项：把自动识别到的主机本地服务与已登记实例合并为本地/远程分组下拉。 */
interface DbOptionItem {
  key: string
  from: 'local' | 'remote'
  engine: DbEngine
  vendor: string
  name: string
  hostId: number
  hostName: string
  hostAddress: string
  port: number | null
  internalPort: number | null
  bindIp: string
  status: string
  version: string
  source: 'docker' | 'process' | 'systemd' | null
  containerName: string
  unit: string
  instance: DbInstance | null
  detected: DetectedDatabase | null
}

const engineDetected = computed(() => detected.value.filter((s) => s.engine === engineTab.value))

const engineInstances = computed(() =>
  instances.value.filter(
    (i) => i.engine === engineTab.value && (hostFilter.value == null ? hosts.value.some(h => h.id === i.hostId) : i.hostId === hostFilter.value),
  ),
)

const dbOptions = computed<DbOptionItem[]>(() => {
  const out: DbOptionItem[] = []
  if (!targetReady.value) return out
  const matchedInstIds = new Set<number>()
  const curHost = hosts.value.find((h) => h.id === hostFilter.value) ?? null

  if (curHost) {
    for (const s of engineDetected.value) {
      const matched = engineInstances.value.find(
        (i) => i.hostId === curHost.id && i.engine === s.engine && (
          (s.port != null && i.port === s.port) || i.name === s.name
        ),
      ) ?? null
      if (matched) matchedInstIds.add(matched.id)
      out.push({
        key: JSON.stringify(['local', curHost.id, s.engine, s.source, s.name, s.unit, s.port, matched?.id]),
        from: 'local',
        engine: s.engine,
        vendor: s.vendor || s.engine,
        name: s.name,
        hostId: curHost.id,
        hostName: curHost.name,
        hostAddress: curHost.host || curHost.name,
        port: s.port ?? matched?.port ?? null,
        internalPort: s.internalPort ?? DEFAULT_PORT[s.engine],
        bindIp: s.bindIp || '',
        status: s.status || 'running',
        version: s.version || '',
        source: s.source,
        containerName: s.containerName || (s.source === 'docker' ? s.name : ''),
        unit: s.unit || '',
        instance: matched,
        detected: s,
      })
    }
  }

  for (const inst of engineInstances.value) {
    if (matchedInstIds.has(inst.id)) continue
    const h = hosts.value.find((x) => x.id === inst.hostId)
    out.push({
      key: `inst:${inst.id}`,
      from: 'remote',
      engine: inst.engine,
      vendor: inst.engine,
      name: inst.name,
      hostId: inst.hostId,
      hostName: inst.hostName || h?.name || '',
      hostAddress: h?.host || inst.hostName || '',
      port: inst.port,
      internalPort: inst.port,
      bindIp: '',
      status: 'running',
      version: '',
      source: null,
      containerName: '',
      unit: '',
      instance: inst,
      detected: null,
    })
  }
  return out
})

const localOptions = computed(() => dbOptions.value.filter((o) => o.from === 'local'))
const remoteOptions = computed(() => dbOptions.value.filter((o) => o.from === 'remote'))

const selectedOptionKey = ref('')
const activeId = ref<number | null>(null)

const currentOption = computed<DbOptionItem | null>(() => {
  const list = dbOptions.value
  if (!list.length) return null
  if (selectedOptionKey.value) {
    const byKey = list.find((o) => o.key === selectedOptionKey.value)
    if (byKey) return byKey
  }
  if (activeId.value != null) {
    const byInst = list.find((o) => o.instance?.id === activeId.value)
    if (byInst) return byInst
  }
  return list[0] ?? null
})

const activeInstance = computed(() => currentOption.value?.instance ?? null)

const activeHostTarget = computed<HostDbTarget | null>(() => {
  const opt = currentOption.value
  if (!opt || opt.from !== 'local' || !opt.source) return null
  return {
    engine: opt.engine,
    source: opt.source,
    name: opt.name,
    port: opt.port,
    unit: opt.unit || undefined,
    instanceId: opt.instance?.id ?? null,
  }
})

const backupMode = computed(() => {
  if (currentOption.value?.engine === 'mysql') return 'mysql' as const
  if (activeHostTarget.value?.engine === 'postgres' && activeHostTarget.value.source === 'docker') return 'postgres-export' as const
  return null
})

const targetHost = computed<Host | null>(() => {
  if (!targetReady.value) return null
  const id = currentOption.value?.hostId ?? activeInstance.value?.hostId ?? hostFilter.value ?? hosts.value[0]?.id ?? null
  return hosts.value.find((h) => h.id === id) ?? hosts.value[0] ?? null
})

const engineTabs = computed<ModuleTab[]>(() =>
  (Object.keys(ENGINE_LABEL) as DbEngine[]).map((key) => {
    const detCount = detected.value.filter((s) => s.engine === key).length
    const instCount = instances.value.filter(
      (i) => i.engine === key && (hostFilter.value == null || i.hostId === hostFilter.value),
    ).length
    return {
      key,
      label: ENGINE_LABEL[key],
      count: Math.max(detCount, instCount),
    }
  }),
)

const isCurrentRunning = computed(() => {
  const opt = currentOption.value
  if (!opt) return false
  if (opt.from === 'remote') return true
  const st = (opt.status || '').toLowerCase()
  return st === 'running' || st === 'active' || st.startsWith('up')
})

const displayVendorLabel = computed(() => {
  const opt = currentOption.value
  if (!opt) return engineLabel.value
  if (opt.vendor === 'mariadb') return 'MariaDB'
  return ENGINE_LABEL[opt.engine]
})

const displayVersion = computed(() =>
  overviewVersionText.value || currentOption.value?.version || '',
)

function onSelectOption(val: string) {
  selectedOptionKey.value = val
  const opt = dbOptions.value.find((o) => o.key === val)
  activeId.value = opt?.instance?.id ?? null
  if (subView.value === 'setting') subView.value = 'main'
}

// ---------------- 子视图切换（主表 / 设置 / 远程服务器 / 只读查询） ----------------
type SubView = 'main' | 'setting' | 'remote' | 'query'
const subView = ref<SubView>('main')

function onEngineTab(next: string) {
  engineTab.value = next as DbEngine
  subView.value = 'main'
  selectedOptionKey.value = ''
}

// ---------------- 实时主机数据库进程识别 ----------------
watch([hostFilter, detectionRefresh], async ([id], _, onCleanup) => {
  const controller = new AbortController()
  onCleanup(() => controller.abort())
  detected.value = []
  detectionWarnings.value = []
  detectionError.value = ''
  detecting.value = !!id
  if (!id) return
  try {
    const r = await detectDatabases(id, controller.signal)
    if (controller.signal.aborted || hostFilter.value !== id) return
    if (r.code !== 0) throw new Error(r.message)
    detected.value = r.data?.services ?? []
    detectionWarnings.value = r.data?.warnings ?? []
  } catch (e) {
    if (!controller.signal.aborted) detectionError.value = toErrorText(e, '读取主机数据库服务失败')
  } finally {
    if (!controller.signal.aborted) detecting.value = false
  }
})

// ---------------- 数据库列表（自动加载，兼顾主机本地识别 + 已登记实例） ----------------
const dbRows = ref<Array<DbOverviewRow & { owner?: string; size?: string }>>([])
const overviewVersionText = ref('')
const overviewRemoteAccess = ref(false)
const overviewHostAddress = ref('')
const overviewAuthRequired = ref(false)
const overviewAuthHint = ref('')
const overviewLoading = ref(false)
const overviewError = ref('')
const dbSearch = ref('')
const dbSort = ref<{ prop: string; order: 'ascending' | 'descending' | null }>({ prop: 'name', order: null })
const dbPage = ref(0)
const dbPageSize = ref(20)

let overviewReqId = 0

async function loadOverview() {
  const opt = currentOption.value
  if (!opt) {
    overviewReqId += 1
    dbRows.value = []
    overviewVersionText.value = ''
    overviewAuthRequired.value = false
    overviewAuthHint.value = ''
    overviewError.value = ''
    overviewLoading.value = false
    return
  }

  if (opt.from === 'local' && !isCurrentRunning.value) {
    overviewReqId += 1
    dbRows.value = []
    overviewAuthRequired.value = false
    overviewAuthHint.value = ''
    overviewError.value = ''
    overviewLoading.value = false
    return
  }

  const reqId = ++overviewReqId
  overviewLoading.value = true
  overviewError.value = ''
  overviewAuthRequired.value = false
  overviewAuthHint.value = ''

  try {
    // 若当前选中项为主机自动识别到的本地服务，优先走主机直连接口（免手工登记即可自动读取库表/状态）
    if (opt.from === 'local' && opt.source) {
      const target: HostDbTarget = {
        engine: opt.engine,
        source: opt.source,
        name: opt.name,
        port: opt.port,
        unit: opt.unit || undefined,
        instanceId: opt.instance?.id ?? null,
      }
      const r = await hostDbOverview(opt.hostId, target)
      if (reqId !== overviewReqId || currentOption.value?.key !== opt.key) return
      if (r.code !== 0) {
        overviewError.value = r.message || '读取数据库信息失败'
        return
      }
      const d = r.data
      overviewVersionText.value = d?.version || opt.version || ''
      overviewRemoteAccess.value = !!d?.remoteAccess
      overviewHostAddress.value = d?.hostAddress || opt.hostAddress
      overviewAuthRequired.value = !d?.connected && !!d?.authRequired
      overviewAuthHint.value = !d?.connected ? (d?.authHint || '') : ''
      dbRows.value = d?.databases ?? []
      return
    }

    // 远程或纯已登记实例：保持原有实例接口行为，确保与所有旧测试与流程 100% 兼容
    const inst = opt.instance
    if (!inst) return
    if (inst.engine !== 'mysql' && inst.engine !== 'postgres') {
      dbRows.value = []
      overviewVersionText.value = ''
      return
    }
    if (inst.engine === 'postgres') {
      const r = await listDatabases(inst.id)
      if (reqId !== overviewReqId || currentOption.value?.key !== opt.key) return
      if (r.code !== 0) {
        overviewError.value = r.message || '读取库列表失败'
        return
      }
      dbRows.value = (r.data ?? []).map((name) => ({
        name, tables: -1, users: [], description: null, createdAt: null,
      }))
      return
    }
    const r = await getDbOverview(inst.id)
    if (reqId !== overviewReqId || currentOption.value?.key !== opt.key) return
    if (r.code !== 0) {
      overviewError.value = r.message || '读取库列表失败'
      return
    }
    overviewVersionText.value = r.data?.version || ''
    dbRows.value = r.data?.databases ?? []
  } catch (e) {
    if (reqId !== overviewReqId || currentOption.value?.key !== opt.key) return
    overviewError.value = toErrorText(e, '读取库列表失败')
  } finally {
    if (reqId === overviewReqId) overviewLoading.value = false
  }
}

watch(
  () => currentOption.value?.key,
  (nextKey) => {
    selectedOptionKey.value = nextKey || ''
    activeId.value = currentOption.value?.instance?.id ?? null
    dbRows.value = []
    overviewVersionText.value = currentOption.value?.version || ''
    overviewError.value = ''
    overviewAuthRequired.value = false
    overviewAuthHint.value = ''
    dbPage.value = 0
    void loadOverview()
    if ((queryHostTarget.value || current.value) && !queryMatches.value && !activeInstance.value) resetQuery()
    if (subView.value === 'query' && activeInstance.value && current.value?.id !== activeInstance.value.id) {
      void startBrowse(activeInstance.value)
    }
  },
)

watch(dbSearch, () => { dbPage.value = 0 })

const visibleDbs = computed(() => {
  const k = dbSearch.value.trim().toLowerCase()
  let rows = !k
    ? [...dbRows.value]
    : dbRows.value.filter(
        (d) => d.name.toLowerCase().includes(k) || (d.description || '').toLowerCase().includes(k),
      )
  if (dbSort.value.order && dbSort.value.prop === 'name') {
    const dir = dbSort.value.order === 'ascending' ? 1 : -1
    rows.sort((a, b) => a.name.localeCompare(b.name) * dir)
  }
  return rows
})

const pagedDbs = computed(() =>
  visibleDbs.value.slice(dbPage.value * dbPageSize.value, (dbPage.value + 1) * dbPageSize.value),
)

function onSortChange(e: { prop: string; order: 'ascending' | 'descending' | null }) {
  dbSort.value = { prop: e.prop || 'name', order: e.order || null }
}

function fmtDateTime(iso: string | null): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return '—'
  const p2 = (v: number) => String(v).padStart(2, '0')
  return `${d.getFullYear()}-${p2(d.getMonth() + 1)}-${p2(d.getDate())} ${p2(d.getHours())}:${p2(d.getMinutes())}:${p2(d.getSeconds())}`
}

// ---------------- 从服务器同步 ----------------
async function syncFromServer() {
  try {
    await ElMessageBox.confirm('将从当前主机实时同步数据库服务、库列表与授权信息，确认同步？', '从服务器同步', {
      confirmButtonText: '确认',
      cancelButtonText: '取消',
      type: 'info',
    })
  } catch {
    return
  }
  detectionRefresh.value += 1
  await Promise.all([load(), loadOverview()])
  ElMessage.success('已从服务器同步最新状态')
}

// ---------------- AppStatus 服务启停 ----------------
const controlling = ref(false)

async function controlService(action: 'start' | 'stop' | 'restart') {
  if (writeBlocked.value) return
  const opt = currentOption.value
  if (!opt) return
  const label = action === 'stop' ? '停止' : action === 'restart' ? '重启' : '启动'
  try {
    await ElMessageBox.confirm(
      action === 'stop'
        ? `停止 ${opt.name} 后现有数据库连接将断开，确认停止？`
        : action === 'restart'
          ? `重启 ${opt.name} 期间连接将短暂中断，确认重启？`
          : `确认启动 ${opt.name}？`,
      `确认${label}`,
      { confirmButtonText: '确定', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  controlling.value = true
  try {
    if (opt.from === 'local' && opt.source) {
      const r = await hostDbControlService(opt.hostId, {
        engine: opt.engine,
        source: opt.source,
        name: opt.name,
        port: opt.port,
        unit: opt.unit || undefined,
        instanceId: opt.instance?.id ?? null,
      }, action)
      if (r.code !== 0) {
        ElMessage.error(r.message || `${label}失败`)
        return
      }
      ElMessage.success(`已执行${label}`)
      detectionRefresh.value += 1
      setTimeout(() => void loadOverview(), 800)
    } else if (opt.instance) {
      const r = await controlDbService(opt.instance.id, action)
      if (r.code !== 0) {
        ElMessage.error(r.message || `${label}失败`)
        return
      }
      ElMessage.success(`已执行${label}`)
      void loadOverview()
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, `${label}失败`))
  } finally {
    controlling.value = false
  }
}

// ---------------- 描述编辑 ----------------
async function saveDesc(row: DbOverviewRow, value: string) {
  if (writeBlocked.value) return
  const opt = currentOption.value
  if (!opt || (row.description || '') === value) return
  try {
    const r = opt.from === 'local' && opt.source
      ? await hostDbUpdateDescription(opt.hostId, activeHostTarget.value!, row.name, value)
      : opt.instance
        ? await updateDbDescription(opt.instance.id, row.name, value)
        : null
    if (!r || r.code !== 0) {
      ElMessage.error(r?.message || '保存描述失败')
      return
    }
    row.description = r.data
    ElMessage.success('描述已保存')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存描述失败'))
  }
}

// ---------------- 创建数据库 Drawer ----------------
const createDbOpen = ref(false)
const creatingDb = ref(false)
const existingUsersForCreate = ref<HostDbUser[]>([])
const newDb = reactive({
  name: '',
  charset: 'utf8mb4',
  collation: '',
  userMode: 'none' as 'none' | 'select' | 'create',
  userKey: '',
  username: '',
  host: '%',
  password: '',
  description: '',
})

async function openCreateDb() {
  newDb.name = ''
  newDb.charset = 'utf8mb4'
  newDb.collation = ''
  newDb.userMode = 'none'
  newDb.userKey = ''
  newDb.username = ''
  newDb.host = '%'
  newDb.password = ''
  newDb.description = ''
  createDbOpen.value = true
  if (currentOption.value?.from === 'local' && activeHostTarget.value && engineTab.value === 'mysql') {
    try {
      const r = await hostDbUsers(currentOption.value.hostId, activeHostTarget.value)
      if (r.code === 0) existingUsersForCreate.value = r.data || []
    } catch {
      existingUsersForCreate.value = []
    }
  } else {
    existingUsersForCreate.value = []
  }
}

function randomCreatePwd() {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789'
  let s = ''
  for (let i = 0; i < 16; i++) s += chars[Math.floor(Math.random() * chars.length)]
  newDb.password = s
}

async function submitCreateDb() {
  if (writeBlocked.value) return
  const opt = currentOption.value
  if (!opt) return
  const name = newDb.name.trim()
  if (!/^[A-Za-z0-9_$]{1,64}$/.test(name)) {
    ElMessage.warning('库名只能是字母、数字、下划线或 $，最长 64 位')
    return
  }
  creatingDb.value = true
  try {
    if (opt.from === 'local' && activeHostTarget.value) {
      let username = newDb.username.trim()
      let host = newDb.host.trim() || '%'
      if (newDb.userMode === 'select' && newDb.userKey) {
        const idx = newDb.userKey.lastIndexOf('@')
        if (idx > 0) {
          username = newDb.userKey.slice(0, idx)
          host = newDb.userKey.slice(idx + 1)
        }
      }
      const r = await hostDbCreateDatabase(opt.hostId, {
        target: activeHostTarget.value,
        name,
        charset: newDb.charset,
        collation: newDb.collation || undefined,
        userMode: newDb.userMode,
        username: username || undefined,
        host,
        password: newDb.password || undefined,
        description: newDb.description.trim() || undefined,
      })
      if (r.code !== 0) {
        ElMessage.error(r.message || '建库失败')
        return
      }
    } else if (opt.instance) {
      const r = await createDatabase(opt.instance.id, name, newDb.charset)
      if (r.code !== 0) {
        ElMessage.error(r.message || '建库失败')
        return
      }
    }
    createDbOpen.value = false
    ElMessage.success('已创建数据库 ' + name)
    await loadOverview()
  } catch (e) {
    ElMessage.error(toErrorText(e, '建库失败'))
  } finally {
    creatingDb.value = false
  }
}

// ---------------- 删库（确认期间锁定发起时的目标实例/服务） ----------------
const droppingDatabases = reactive(new Set<string>())
const dropKey = (opt: DbOptionItem, name: string) => JSON.stringify([opt.hostId, opt.engine, opt.key, name])
const isDropping = (name: string) => !!currentOption.value && droppingDatabases.has(dropKey(currentOption.value, name))

async function removeDbByName(name: string) {
  if (writeBlocked.value) return
  const opt = currentOption.value
  if (!opt) return
  const key = dropKey(opt, name)
  if (droppingDatabases.has(key)) return
  droppingDatabases.add(key)
  const lockedHostId = opt.hostId
  const lockedTarget = activeHostTarget.value ? { ...activeHostTarget.value } : null
  const lockedInstanceId = opt.instance?.id ?? null
  const lockedFrom = opt.from
  try {
    const confirmed = await ElMessageBox.prompt(
      `实例「${opt.name}」（${opt.hostName}:${opt.port ?? DEFAULT_PORT[opt.engine]}）上的库 ${name} 所有数据和表都会一起删除，且不可恢复。请输入库名 ${name} 确认。`,
      '删除数据库',
      {
        confirmButtonText: '删除',
        cancelButtonText: '取消',
        type: 'warning',
        inputValidator: (v: string) => (v === name ? true : '库名不一致'),
      },
    ).then(() => true, () => false)
    if (!confirmed) return
    const r = lockedFrom === 'local' && lockedTarget
      ? await hostDbDropDatabase(lockedHostId, lockedTarget, name)
      : lockedInstanceId
        ? await dropDatabase(lockedInstanceId, name)
        : null
    if (!r || r.code !== 0) {
      ElMessage.error(r?.message || '删除失败')
      return
    }
    ElMessage.success('已删除数据库 ' + name)
    await loadOverview()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  } finally {
    droppingDatabases.delete(key)
  }
}

// ---------------- 授权管理弹窗（点击「1 个用户」） ----------------
const authDialogOpen = ref(false)
const authDbName = ref('')
const authUsers = ref<HostDbUser[]>([])
const authLoading = ref(false)
const addGrantUserKey = ref('')
const addingGrant = ref(false)

const authorizedForDb = computed(() =>
  authUsers.value.filter((u) => u.databases.includes(authDbName.value)),
)
const availableForDb = computed(() =>
  authUsers.value.filter((u) => !u.databases.includes(authDbName.value)),
)

async function openAuthDialog(dbName: string) {
  const opt = currentOption.value
  if (!opt) return
  if (opt.from !== 'local' || !activeHostTarget.value) {
    usersDrawerOpen.value = true
    return
  }
  authDbName.value = dbName
  addGrantUserKey.value = ''
  authDialogOpen.value = true
  authLoading.value = true
  try {
    const r = await hostDbUsers(opt.hostId, activeHostTarget.value)
    if (r.code === 0) authUsers.value = r.data || []
  } catch (e) {
    ElMessage.error(toErrorText(e, '读取授权用户失败'))
  } finally {
    authLoading.value = false
  }
}

async function grantSelectedUser() {
  if (writeBlocked.value) return
  const opt = currentOption.value
  if (!opt || !activeHostTarget.value || !addGrantUserKey.value) return
  const idx = addGrantUserKey.value.lastIndexOf('@')
  if (idx <= 0) return
  const user = addGrantUserKey.value.slice(0, idx)
  const host = addGrantUserKey.value.slice(idx + 1)
  addingGrant.value = true
  try {
    const r = await hostDbAddGrant(opt.hostId, activeHostTarget.value, user, host, authDbName.value)
    if (r.code !== 0) {
      ElMessage.error(r.message || '添加授权失败')
      return
    }
    ElMessage.success('已添加授权')
    addGrantUserKey.value = ''
    await openAuthDialog(authDbName.value)
    await loadOverview()
  } catch (e) {
    ElMessage.error(toErrorText(e, '添加授权失败'))
  } finally {
    addingGrant.value = false
  }
}

async function revokeUserGrant(row: HostDbUser) {
  if (writeBlocked.value) return
  const opt = currentOption.value
  if (!opt || !activeHostTarget.value) return
  try {
    await ElMessageBox.confirm(`确认取消 ${row.user}@${row.host} 对库 ${authDbName.value} 的授权？`, '取消授权', {
      confirmButtonText: '确认',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    const r = await hostDbRevokeGrant(opt.hostId, activeHostTarget.value, row.user, row.host, authDbName.value)
    if (r.code !== 0) {
      ElMessage.error(r.message || '取消授权失败')
      return
    }
    ElMessage.success('已取消授权')
    await openAuthDialog(authDbName.value)
    await loadOverview()
  } catch (e) {
    ElMessage.error(toErrorText(e, '取消授权失败'))
  }
}

// ---------------- 四个功能抽屉 ----------------
const writeBlocked = computed(() => targetHost.value?.canWriteManaged === false)
const canManageCurrentHost = computed(() => {
  if (!targetReady.value) return false
  const id = currentOption.value?.hostId ?? activeInstance.value?.hostId ?? hostFilter.value ?? null
  if (id == null) return false
  const h = hosts.value.find((x) => x.id === id)
  return !!h && h.canManage !== false
})

const connDrawerOpen = ref(false)
const usersDrawerOpen = ref(false)
const terminalDrawerOpen = ref(false)
const backupDrawerOpen = ref(false)
const backupTargetDb = ref('')

function openBackupDrawer(dbName = '') {
  if (!backupMode.value) return
  backupTargetDb.value = dbName
  backupDrawerOpen.value = true
}

// ---------------- Redis 控制台 ----------------
const redisCmd = ref('')
const redisRunning = ref(false)
const redisHistory = ref<Array<{ cmd: string; out: string; ok: boolean }>>([])
const REDIS_QUICK_CMDS = [
  { label: '连接测试 (PING)', cmd: 'PING' },
  { label: '内存统计 (INFO memory)', cmd: 'INFO memory' },
  { label: '键总数 (DBSIZE)', cmd: 'DBSIZE' },
  { label: '服务信息 (INFO server)', cmd: 'INFO server' },
  { label: '客户端列表 (CLIENT LIST)', cmd: 'CLIENT LIST' },
  { label: '慢日志前 10 (SLOWLOG GET 10)', cmd: 'SLOWLOG GET 10' },
  { label: '内存上限配置 (CONFIG GET maxmemory*)', cmd: 'CONFIG GET maxmemory*' },
]

let redisGeneration = 0
watch([() => currentOption.value?.hostId, () => currentOption.value?.key, engineTab], () => {
  redisGeneration++
  redisHistory.value = []
  redisCmd.value = ''
  redisRunning.value = false
}, { flush: 'sync' })
async function execRedisCmd(custom?: string) {
  const cmd = (custom ?? redisCmd.value).trim()
  const opt = currentOption.value
  if (!cmd || !opt || !activeHostTarget.value || redisRunning.value) return
  const request = ++redisGeneration
  redisRunning.value = true
  try {
    const r = await hostDbRedisExec(opt.hostId, activeHostTarget.value, cmd)
    if (request !== redisGeneration) return
    if (r.code !== 0) {
      redisHistory.value.push({ cmd, out: r.message || '执行失败', ok: false })
    } else {
      redisHistory.value.push({ cmd, out: r.data?.output || '(empty)', ok: true })
    }
    if (!custom) redisCmd.value = ''
  } catch (e) {
    if (request !== redisGeneration) return
    redisHistory.value.push({ cmd, out: toErrorText(e, '执行失败'), ok: false })
  } finally {
    if (request === redisGeneration) redisRunning.value = false
  }
}

// ---------------- 远程服务器子视图 ----------------
const remoteSearch = ref('')
const filteredRemoteInstances = computed(() => {
  const k = remoteSearch.value.trim().toLowerCase()
  if (!k) return engineInstances.value
  return engineInstances.value.filter((i) =>
    [i.name, i.hostName, String(i.port), i.dbUser, i.note || ''].some((v) => v.toLowerCase().includes(k)),
  )
})

// ---------------- 实例登记 / 编辑表单 ----------------
const formOpen = ref(false)
const saving = ref(false)
const editingId = ref<number | null>(null)
const form = reactive<DbInstanceForm>({
  name: '',
  hostId: null,
  engine: 'mysql',
  port: 3306,
  dbUser: '',
  password: '',
  note: '',
})
let formTrigger: HTMLElement | null = null

watch(() => form.engine, (engine, previous) => {
  if (editingId.value === null && form.port === DEFAULT_PORT[previous]) form.port = DEFAULT_PORT[engine]
})

function openCreate(prefill?: { name?: string; port?: number | null }) {
  formTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : null
  editingId.value = null
  Object.assign(form, {
    name: prefill?.name ?? '',
    hostId: hostFilter.value ?? hosts.value[0]?.id ?? null,
    engine: engineTab.value,
    port: prefill?.port ?? DEFAULT_PORT[engineTab.value],
    dbUser: '',
    password: '',
    note: '',
  })
  formOpen.value = true
}

function openEdit(row: DbInstance) {
  formTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : null
  editingId.value = row.id
  Object.assign(form, {
    name: row.name,
    hostId: row.hostId,
    engine: row.engine,
    port: row.port,
    dbUser: row.dbUser,
    password: '',
    note: row.note ?? '',
  })
  formOpen.value = true
}

function openBindCredentialsForCurrent() {
  const opt = currentOption.value
  if (!opt) {
    openCreate()
    return
  }
  if (opt.instance) {
    openEdit(opt.instance)
    return
  }
  openCreate({ name: opt.name, port: opt.port ?? opt.internalPort ?? DEFAULT_PORT[opt.engine] })
}

function restoreFormFocus() {
  void nextTick(() => formTrigger?.focus({ preventScroll: true }))
}

async function save() {
  const name = form.name.trim()
  if (!name) return ElMessage.warning('请填写名称')
  if (name.length > NAME_MAX) return ElMessage.warning(`名称最多 ${NAME_MAX} 个字符`)
  if (!form.hostId) return ElMessage.warning('请选择所在主机')
  if (form.engine !== 'redis' && !form.dbUser.trim()) return ElMessage.warning('请填写登录账号')
  if (form.dbUser.trim().length > DB_USER_MAX) return ElMessage.warning(`登录账号最多 ${DB_USER_MAX} 个字符`)
  if (form.port === null || form.port < 1 || form.port > 65535) return ElMessage.warning('端口须为 1~65535 之间的整数')
  if ((form.note ?? '').length > NOTE_MAX) return ElMessage.warning(`备注最多 ${NOTE_MAX} 个字符`)
  if (editingId.value === null && form.engine !== 'redis' && !form.password) return ElMessage.warning('请填写口令')

  saving.value = true
  try {
    const payload: DbInstanceForm = {
      name,
      hostId: form.hostId,
      engine: form.engine,
      port: form.port,
      dbUser: form.dbUser.trim(),
      note: (form.note ?? '').trim(),
    }
    if (form.password) payload.password = form.password

    const r = editingId.value === null
      ? await createDbInstance(payload)
      : await updateDbInstance(editingId.value, payload)
    if (r.code !== 0) {
      ElMessage.error(r.message || '保存失败')
      return
    }
    ElMessage.success(editingId.value === null ? '已登记' : '已保存')
    formOpen.value = false
    await load()
    await loadOverview()
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    saving.value = false
  }
}

async function remove(row: DbInstance) {
  try {
    await ElMessageBox.confirm(`删除登记「${row.name}」？数据库本身不受影响。`, '确认删除', { type: 'warning' })
  } catch {
    return
  }
  try {
    const r = await deleteDbInstance(row.id)
    if (r.code !== 0) {
      ElMessage.error(r.message || '删除失败')
      return
    }
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  }
}

async function testConn(row: DbInstance) {
  try {
    const r = await testDbInstance(row.id)
    if (r.code !== 0) {
      ElMessage.error(r.message || '连接失败')
      return
    }
    if (!r.data?.ok) {
      ElMessage.error('连接测试未通过，请检查主机、端口和账号')
      return
    }
    ElMessage.success(`连接正常（${r.data.tookMs ?? 0} ms）`)
  } catch (e) {
    ElMessage.error(toErrorText(e, '连接失败'))
  }
}

// ---------------- AI 场景联动 ----------------
type DbAiAction = 'discover' | 'deploy' | 'readonly-user' | 'health' | 'schema' | 'backup-plan' | 'user-audit' | 'sql-error' | 'redis-mem' | 'redis-persist' | 'mongo-index'

const AI_SQL_PRESETS = [
  '预览前 20 条记录并按主键倒序查看最新数据',
  '按常见状态或分类字段分组统计行数',
  '查看表结构（SHOW CREATE TABLE / 列定义与索引）',
  '统计各表行数与存储占用，找出最大的数据表',
]

function launchAiOps(action: DbAiAction, targetDb?: string) {
  const host = targetHost.value
  if (!host) {
    ElMessage.warning('请先在「主机管理」添加受管主机')
    return
  }
  const opt = currentOption.value
  const eng = opt ? ENGINE_LABEL[opt.engine] : engineLabel.value
  const port = opt?.port ?? DEFAULT_PORT[engineTab.value]
  const scopeDesc = opt
    ? `实例「${opt.name}」（引擎 ${eng}，主机 ${opt.hostName}，端口 ${port}${displayVersion.value ? `，版本 ${displayVersion.value}` : ''}）`
    : `主机「${host.name}」上的 ${eng} 服务（默认端口 ${port}）`

  let prompt = ''
  switch (action) {
    case 'discover':
      prompt = `请只读巡检主机「${host.name}」上运行的数据库服务（Docker 容器、systemd 服务及监听端口），整理引擎类型、服务名、端口和运行状态，不做任何修改。`
      break
    case 'deploy':
      prompt = `请在主机「${host.name}」上给出部署生产可用 ${eng}（端口 ${port}）的推荐方案，包含数据持久化、内存限制和只读账号建议，仅给方案不直接变更。`
      break
    case 'readonly-user':
      prompt = `请为 ${scopeDesc} 拟写创建最小权限只读账号的标准命令（仅授予 SELECT / SHOW VIEW 等权限）。`
      break
    case 'health':
      prompt = `请对 ${scopeDesc} 进行全面只读健康体检：检查存活状态、资源占用、连接数、锁等待、慢查询和缓存命中率，按风险等级给出优化建议。`
      break
    case 'schema':
      prompt = `请针对 ${scopeDesc}${targetDb ? ` 中的数据库「${targetDb}」` : ''} 提供表结构健康度与索引优化建议，给出可复用的只读核验 SQL。`
      break
    case 'backup-plan':
      prompt = `请为 ${scopeDesc} 评估备份现状（只读检查 /var/backups/opsmind-db 空间与文件），并拟写一条定时备份与恢复演练脚本。`
      break
    case 'user-audit':
      prompt = `请针对 ${scopeDesc} 进行数据库账号与访问权限安全审计，重点核查任意来源（%）的高权限账号并给出低影响整改建议。`
      break
    case 'sql-error':
      prompt = `我在 ${scopeDesc}${currentDb.value ? ` 的库「${currentDb.value}」` : ''} 运行只读 SQL 时遇到报错：${queryError.value}\n请解释原因并给出修正后的只读 SQL。`
      break
    case 'redis-mem':
      prompt = `请对 ${scopeDesc} 进行 Redis 内存、碎片率、淘汰策略、慢日志与连接数只读巡检，并给出优化建议。`
      break
    case 'redis-persist':
      prompt = `请检查 ${scopeDesc} 的 Redis 持久化（RDB / AOF）配置、最近 BGSAVE 状态与磁盘余量，评估数据安全风险。`
      break
    case 'mongo-index':
      prompt = `请对 ${scopeDesc} 进行 MongoDB 存储引擎状态、连接数、慢查询与索引使用情况只读巡检。`
      break
  }
  void router.push(resourceChat({ hostId: host.id }, prompt))
}

function goAppStore() {
  void router?.push({ name: 'apps', query: targetHost.value ? { hostId: String(targetHost.value.id) } : {} })
}

// ---------------- 只读 SQL 工作台（保留 100% 既有能力与草稿回填逻辑） ----------------
const current = ref<DbInstance | null>(null)
const queryHostTarget = ref<{ hostId: number; key: string; target: HostDbTarget } | null>(null)
const databases = ref<string[]>([])
const tables = ref<string[]>([])
const currentDb = ref('')
const sql = ref('SELECT 1')
const tableDraft = ref<{ before: string; inserted: string } | null>(null)
const aiOpen = ref(false)
const aiContext = ref<SqlContext | null>(null)
const aiTable = ref('')
const aiRequest = ref('')
const aiNotice = ref('')
const aiLeaving = ref(false)
const result = ref<QueryResult | null>(null)
const querying = ref(false)
const browseLoading = ref(false)
const tablesLoading = ref(false)
const browseError = ref('')
const tablesError = ref('')
const queryError = ref('')

let listVersion = 0
let browseVersion = 0
let queryVersion = 0
// 草稿只在本页实例中按主机、服务和库保存，不把 SQL 写入浏览器存储。
const sqlDrafts = new Map<string, string>()
let editingTarget = ''
const queryMatches = computed(() => {
  const opt = currentOption.value
  if (!opt || !targetReady.value) return false
  if (current.value) return opt.instance?.id === current.value.id && opt.hostId === current.value.hostId
    && opt.engine === current.value.engine
  return queryHostTarget.value?.key === opt.key && queryHostTarget.value.hostId === opt.hostId
})
const queryReady = computed(() => queryMatches.value && !browseLoading.value && !browseError.value
  && !!currentDb.value && databases.value.includes(currentDb.value))
function saveEditor() {
  if (!editingTarget) return
  restoreSqlDraft()
  sqlDrafts.set(editingTarget, sql.value)
  editingTarget = ''
}
function resetQuery() {
  saveEditor()
  browseVersion++
  queryVersion++
  current.value = queryHostTarget.value = null
  databases.value = []
  tables.value = []
  currentDb.value = ''
  sql.value = 'SELECT 1'
  result.value = null
  querying.value = browseLoading.value = tablesLoading.value = aiOpen.value = false
  queryError.value = browseError.value = tablesError.value = ''
  if (subView.value === 'query') subView.value = 'main'
}

const canAskAi = computed(() => {
  const inst = activeInstance.value
  return !!inst && current.value?.id === inst.id && !!currentDb.value
    && (inst.engine === 'mysql' || inst.engine === 'postgres')
    && !browseLoading.value && !browseError.value && !querying.value
})
function fillTableQuery(name: string) {
  if (!tables.value.includes(name) || !currentDb.value || querying.value) return
  const eng = current.value?.engine ?? queryHostTarget.value?.target.engine ?? engineTab.value
  const pg = eng === 'postgres'
  const quote = pg ? '"' : '`'
  const identifier = quote + name.replaceAll(quote, quote + quote) + quote
  const inserted = 'SELECT * FROM ' + (pg ? 'public.' : '') + identifier + ' LIMIT 50'
  if (inserted !== sql.value) {
    insertSqlDraft(inserted, tableDraft.value?.inserted === sql.value ? tableDraft.value.before : sql.value)
  }
}

function insertSqlDraft(inserted: string, before: string) {
  queryVersion++
  querying.value = false
  tableDraft.value = { before, inserted }
  sql.value = inserted
  result.value = null
  queryError.value = ''
}

function restoreSqlDraft() {
  if (tableDraft.value?.inserted === sql.value) {
    sql.value = tableDraft.value.before
    result.value = null
    queryError.value = ''
    aiNotice.value = ''
  }
  tableDraft.value = null
}

watch([activeId, currentDb], () => {
  restoreSqlDraft()
  aiOpen.value = false
  if (!returning.value) aiNotice.value = ''
})

function backupKey(c: SqlContext) {
  return JSON.stringify([localStorage.getItem(workspaceKey('aiops.username')), c.hostId, c.instanceId, c.engine, c.database])
}

function openAiQuery(presetRequest = '', presetTable = '') {
  const inst = activeInstance.value
  if (!canAskAi.value || !inst || (inst.engine !== 'mysql' && inst.engine !== 'postgres')) return
  aiContext.value = { instanceId: inst.id, hostId: inst.hostId, database: currentDb.value, engine: inst.engine }
  aiRequest.value = presetRequest
  aiTable.value = presetTable && tables.value.includes(presetTable) ? presetTable : ''
  aiOpen.value = true
}

async function askAiQuery() {
  const scope = aiContext.value
  const inst = activeInstance.value
  if (aiLeaving.value || !aiOpen.value || !scope || !canAskAi.value || !aiRequest.value.trim()
    || inst?.id !== scope.instanceId || inst.hostId !== scope.hostId || inst.engine !== scope.engine || currentDb.value !== scope.database) return
  if (aiTable.value && !tables.value.includes(aiTable.value)) {
    ElMessage.warning('所选数据表已变化，请重新选择')
    return
  }
  const prompt = [
    '请拟写一条只读 SQL，以 sql 代码块返回。仅拟稿，无需执行。使用单条 SELECT、SHOW、DESC 或 DESCRIBE，查询明细时最多取 50 行。',
    '数据库对象：' + JSON.stringify({ 引擎: ENGINE_LABEL[scope.engine], 实例: inst.name, 库: scope.database, ...(aiTable.value ? { 表: aiTable.value } : {}) }),
    '没有提供列定义。若需要确认字段，请先询问。',
    '查询需求：' + aiRequest.value.trim(),
  ].join('\n')
  const before = tableDraft.value?.inserted === sql.value ? tableDraft.value.before : sql.value
  editorBackups.set(backupKey(scope), before)
  aiLeaving.value = true
  try {
    const failure = await router.push(resourceChat({ hostId: scope.hostId }, prompt, false, scope))
    if (!failure) aiOpen.value = false
  } catch (error) {
    ElMessage.error(toErrorText(error, '无法打开 AI 对话'))
  } finally {
    aiLeaving.value = false
  }
}

function openDbQuery(dbName?: string) {
  subView.value = 'query'
  const inst = activeInstance.value
  const opt = currentOption.value
  if (inst) {
    queryHostTarget.value = null
    if (current.value?.id !== inst.id) {
      void startBrowse(inst, undefined, dbName)
    } else if (dbName && dbName !== currentDb.value && databases.value.includes(dbName)) {
      void selectDb(dbName)
    }
    return
  }
  if (opt && opt.from === 'local' && activeHostTarget.value) {
    current.value = null
    queryHostTarget.value = { hostId: opt.hostId, key: opt.key, target: { ...activeHostTarget.value } }
    databases.value = dbRows.value.map((r) => r.name)
    browseError.value = ''
    browseLoading.value = false
    const pick = dbName || databases.value[0] || ''
    if (pick) void selectDb(pick)
  }
}

async function startBrowse(row: DbInstance, requiredDb?: string, preferredDb?: string) {
  saveEditor()
  const version = ++browseVersion
  queryVersion += 1
  current.value = row
  queryHostTarget.value = null
  databases.value = []
  tables.value = []
  currentDb.value = ''
  result.value = null
  browseError.value = ''
  tablesError.value = ''
  queryError.value = ''
  browseLoading.value = true
  tablesLoading.value = false
  querying.value = false
  try {
    const r = await listDatabases(row.id)
    if (version !== browseVersion || current.value?.id !== row.id) return
    if (r.code !== 0) {
      browseError.value = r.message || '读取库列表失败'
      return
    }
    databases.value = r.data ?? []
    browseLoading.value = false
    if (requiredDb && !databases.value.includes(requiredDb)) {
      browseError.value = '原数据库已不存在或无权访问'
      return
    }
    const targetDb = requiredDb
      ?? (preferredDb && databases.value.includes(preferredDb) ? preferredDb : databases.value[0])
    if (targetDb) await selectDb(targetDb, version)
  } catch (e) {
    if (version === browseVersion) browseError.value = toErrorText(e, '读取库列表失败')
  } finally {
    if (version === browseVersion) browseLoading.value = false
  }
}

async function selectDb(db: string, version = ++browseVersion) {
  const row = current.value
  const hostTarget = queryHostTarget.value
  if (!queryMatches.value || !databases.value.includes(db) || (!row && !hostTarget)) return
  queryVersion += 1
  querying.value = false
  result.value = null
  queryError.value = ''
  const key = JSON.stringify([currentOption.value?.hostId, currentOption.value?.key, engineTab.value, db])
  if (key !== editingTarget) {
    saveEditor()
    editingTarget = key
    sql.value = sqlDrafts.get(key) ?? 'SELECT 1'
  }
  currentDb.value = db
  tables.value = []
  tablesError.value = ''
  if (!sql.value.trim()) sql.value = 'SELECT 1'
  if (row && !returning.value && sql.value === 'SELECT 1' && (row.engine === 'mysql' || row.engine === 'postgres')) {
    const key = backupKey({ instanceId: row.id, hostId: row.hostId, engine: row.engine, database: db })
    const backup = editorBackups.get(key)
    if (backup !== undefined) {
      sql.value = backup
      editorBackups.delete(key)
    }
  }
  tablesLoading.value = true
  try {
    const r = row
      ? await listTables(row.id, db)
      : await hostDbTables(hostTarget!.hostId, hostTarget!.target, db)
    if (version !== browseVersion || currentDb.value !== db) return
    if (row && current.value?.id !== row.id) return
    if (r.code !== 0) {
      tablesError.value = r.message || '读取表列表失败'
      return
    }
    tables.value = r.data ?? []
  } catch (e) {
    if (version === browseVersion && currentDb.value === db) {
      tablesError.value = toErrorText(e, '读取表列表失败')
    }
  } finally {
    if (version === browseVersion && currentDb.value === db) tablesLoading.value = false
  }
}

async function doQuery() {
  const row = current.value
  const hostTarget = queryHostTarget.value
  if (!queryReady.value || querying.value || returning.value) return
  if (row && row.id !== activeInstance.value?.id) return
  aiNotice.value = ''
  const version = ++queryVersion
  querying.value = true
  queryError.value = ''
  result.value = null
  try {
    const r = row
      ? await runQuery(row.id, currentDb.value || null, sql.value)
      : await hostDbQuery(hostTarget!.hostId, hostTarget!.target, currentDb.value || null, sql.value)
    if (version !== queryVersion) return
    if (row && current.value?.id !== row.id) return
    if (r.code !== 0) {
      queryError.value = r.message || '查询失败'
      return
    }
    if (!r.data) {
      queryError.value = '查询未返回结果'
      return
    }
    result.value = r.data
  } catch (e) {
    if (version === queryVersion) queryError.value = toErrorText(e, '查询失败')
  } finally {
    if (version === queryVersion) querying.value = false
  }
}

function onSqlKeydown(e: KeyboardEvent) {
  if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
    e.preventDefault()
    void doQuery()
  }
}

async function copyResultCsv() {
  if (!result.value) return
  const esc = (v: unknown) => {
    const s = v == null ? '' : String(v)
    return /[",\n\r]/.test(s) ? `"${s.replaceAll('"', '""')}"` : s
  }
  const csv = [result.value.columns.map(esc).join(','), ...result.value.rows.map((r) => r.map(esc).join(','))].join('\n')
  try {
    await navigator.clipboard.writeText(csv)
    ElMessage.success('结果已复制为 CSV')
  } catch {
    ElMessage.warning('复制失败，请手动复制')
  }
}

function onManageCommand(cmd: string) {
  if (cmd === 'sync') {
    if (currentOption.value && engineTab.value !== 'redis' && (currentOption.value.from !== 'local' || isCurrentRunning.value)) {
      void syncFromServer()
    }
    return
  }
  if (cmd === 'terminal') {
    if (currentOption.value?.from === 'local' && canManageCurrentHost.value) terminalDrawerOpen.value = true
    return
  }
  if (cmd === 'query') openDbQuery()
  else if (cmd === 'ai-health') launchAiOps(engineTab.value === 'redis' ? 'redis-mem' : engineTab.value === 'mongodb' ? 'mongo-index' : 'health')
  else if (cmd === 'ai-sql') {
    if (subView.value === 'query' && canAskAi.value) openAiQuery()
    else openDbQuery()
  } else if (cmd === 'backups') openBackupDrawer('')
  else if (cmd === 'register') openBindCredentialsForCurrent()
  else if (cmd === 'test' && activeInstance.value) void testConn(activeInstance.value)
}

// ---------------- 初始化与路由草稿回填 ----------------
let arrival = 0
const returning = ref(false)

async function enterPage(key?: unknown) {
  const turn = ++arrival
  const draft = key ? takeQueryDraft(key) : null
  const live = () => turn === arrival && route?.name === 'databases' && route?.query.draft === key
  returning.value = Boolean(key)
  aiNotice.value = key && !draft ? '此 SQL 草稿已使用或已过期，请从原对话再次带回。' : ''
  const previous = draft && current.value?.id === draft.context.instanceId && current.value.hostId === draft.context.hostId
    && current.value.engine === draft.context.engine && currentDb.value === draft.context.database
    ? (tableDraft.value?.inserted === sql.value ? tableDraft.value.before : sql.value) : undefined
  try {
    invalidateHost()
    await Promise.all([load(), loadHosts()])
    if (!draft || !live()) return
    const { context, text } = draft
    const inst = instances.value.find((i) => i.id === context.instanceId && i.hostId === context.hostId && i.engine === context.engine)
    if (loadError.value || hostsError.value || !inst || !hosts.value.some((h) => h.id === context.hostId)) {
      aiNotice.value = '原实例或主机暂不可用，未填入 SQL。'
      return
    }
    if (!/^\s*(?:select|show|desc|describe)\b/i.test(text)) {
      aiNotice.value = '请从对话中选择只读查询语句。'
      return
    }
    subView.value = 'main'
    hostFilter.value = inst.hostId
    engineTab.value = inst.engine
    await nextTick()
    if (!live()) return
    activeId.value = inst.id
    const hitOpt = dbOptions.value.find((o) => o.instance?.id === inst.id)
    if (hitOpt) selectedOptionKey.value = hitOpt.key
    await nextTick()
    if (!live() || activeInstance.value?.id !== inst.id) return
    subView.value = 'query'
    const lookup = startBrowse(inst, context.database)
    const version = browseVersion
    await lookup
    if (!live() || version !== browseVersion || subView.value !== 'query' || activeInstance.value?.id !== inst.id) return
    if (browseError.value || tablesError.value || currentDb.value !== context.database) {
      aiNotice.value = '原数据库无法核验，未填入 SQL。'
      return
    }
    const k = backupKey(context)
    const saved = editorBackups.get(k)
    const original = previous ?? saved ?? 'SELECT 1'
    insertSqlDraft(text, original)
    editorBackups.delete(k)
    aiNotice.value = `AI 草稿已填入 ${inst.name} / ${context.database}，等待执行。`
    await nextTick()
    document.getElementById('db-sql-input')?.focus({ preventScroll: true })
  } finally {
    if (turn === arrival) returning.value = false
  }
}

async function loadHosts() {
  const request = ++hostRequest
  hostsLoading.value = true
  hostsError.value = ''
  try {
    const r = await listHosts()
    if (request !== hostRequest) return
    if (r.code !== 0) {
      hostsError.value = r.message || '加载主机列表失败'
      return
    }
    hosts.value = (r.data ?? []).filter(hostRoute.visible)
    const id = hostRoute.target()
    if (id !== undefined && !hosts.value.some(h => h.id === id)) {
      hostsError.value = '链接中的主机无效或不可访问，请重新选择主机。'
      return
    }
    if (id !== undefined) allHosts = false
    hostFilter.value = id ?? (allHosts ? null : hosts.value[0]?.id ?? null)
    targetReady.value = true
  } catch (e) {
    if (request === hostRequest) hostsError.value = toErrorText(e, '加载主机列表失败')
  } finally {
    if (request === hostRequest) hostsLoading.value = false
  }
}

async function load() {
  const version = ++listVersion
  loading.value = true
  loadError.value = ''
  try {
    const r = await listDbInstances()
    if (version !== listVersion) return
    if (r.code !== 0) {
      loadError.value = r.message || '加载数据库实例失败'
      return
    }
    instances.value = r.data ?? []
    activeId.value = activeInstance.value?.id ?? null
  } catch (e) {
    if (version === listVersion) loadError.value = toErrorText(e, '加载数据库实例失败')
  } finally {
    if (version === listVersion) loading.value = false
  }
}

let hostRequest = 0
let allHosts = false
function invalidateHost() {
  ++hostRequest
  ++listVersion
  ++overviewReqId
  targetReady.value = false
  hostFilter.value = null
  selectedOptionKey.value = ''
  activeId.value = null
  detected.value = []
  instances.value = []
  resetQuery()
  subView.value = 'main'
  formOpen.value = createDbOpen.value = authDialogOpen.value = false
  connDrawerOpen.value = usersDrawerOpen.value = terminalDrawerOpen.value = backupDrawerOpen.value = false
}
const hostRoute = useHostRoute('databases', () => void enterPage(route?.query.draft), () => {
  arrival++
  returning.value = false
  invalidateHost()
})
function chooseHost(id: number | null) {
  if (id !== null && !hosts.value.some(h => h.id === id)) return
  allHosts = id === null
  if (hostRoute.navigate(id)) return
  hostsError.value = ''
  resetQuery()
  subView.value = 'main'
  hostFilter.value = id
  targetReady.value = true
}
</script>

<template>
  <div class="sk-page database-page" v-loading="returning" :aria-busy="loading || returning">
    <RefreshProgress :pending="loading && !!(instances.length || detected.length)" />
    <div class="sk-body db-stack">
      <ResourceHeading title="数据库管理">
        <template #meta>
          {{ engineLabel }}<template v-if="displayVersion"> {{ displayVersion }}</template><template v-if="currentOption"> · {{ currentOption.name }} · {{ currentOption.hostName }}:{{ currentOption.port ?? currentOption.internalPort ?? '—' }}</template><template v-else> · 统一识别主机数据库服务、连接实例与只读 SQL 查询</template>
        </template>
        <template #actions>
          <router-link :to="{ name: 'database-wall' }" class="sk-btn database-wall-link">
            <NavIcon name="monitor" :size="18" />数据库负载大屏
          </router-link>
          <HostSelect
            v-if="hosts.length"
            class="db-host-select"
            :model-value="hostFilter"
            :hosts="hosts"
            aria-label="按主机筛选"
            all-option="全部主机"
            all-value=""
            @change="chooseHost"
            @select-all="chooseHost(null)"
          />
          <el-button
            :loading="detecting"
            :disabled="!hostFilter"
            title="重新识别主机上的数据库进程"
            @click="detectionRefresh++"
          >
            {{ detecting ? '识别中' : '刷新识别' }}
          </el-button>
          <button type="button" class="sk-btn" :disabled="loading" @click="load">刷新</button>
        </template>
        <template #tabs>
          <ModuleTabs
            :model-value="engineTab"
            :tabs="engineTabs"
            aria-label="数据库引擎"
            @update:model-value="onEngineTab"
          />
        </template>
      </ResourceHeading>
    <p v-if="writeBlocked" class="notice" role="status">当前主机的托管写入已关闭或未授权，可继续查看。</p>
      <p v-if="aiNotice" class="query-notice" role="status">{{ aiNotice }}</p>

      <PanelState v-if="hostsLoading" kind="loading" title="正在加载主机列表…" />
      <PanelState v-else-if="hostsError" kind="error" title="主机列表加载失败" :message="hostsError" @retry="loadHosts" />
      <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，系统会识别可用的数据库实例。" icon="server">
        <HostSetupLink />
      </PanelState>
      <PanelState v-else-if="loading && !instances.length && !detected.length" kind="loading" title="正在加载数据库服务…" />
      <PanelState v-else-if="loadError" kind="error" title="加载数据库实例失败" :message="loadError" @retry="load" />

      <template v-else>
        <p v-if="detectionError" class="db-probe-alert" role="alert">{{ detectionError }}</p>
        <p v-for="w in detectionWarnings" :key="w" class="db-probe-warn" role="status">{{ w }}</p>

        <!-- ============ Row 2：服务状态条 ============ -->
        <section v-if="currentOption" class="db-status-card" aria-label="数据库服务状态">
          <div class="db-status-left">
            <PanelStatus
              :status="isCurrentRunning ? 'started' : 'stopped'"
              :label="isCurrentRunning ? '已启动' : '已停止'"
            />
            <span v-if="displayVersion" class="db-ver-tag">版本 {{ displayVersion }}</span>
            <span v-else-if="currentOption.port" class="db-ver-tag mono">端口 {{ currentOption.port }}</span>

            <div class="db-status-ops">
              <template v-if="currentOption.from === 'local'">
                <button type="button" class="db-st-link" :aria-pressed="subView === 'setting'"
                  @click="subView = subView === 'setting' ? 'main' : 'setting'">
                  <RIcon name="settings-2" :size="15"/>{{ subView === 'setting' ? '返回列表' : '设置' }}
                </button>
                <el-dropdown trigger="click" placement="bottom-start" :disabled="writeBlocked || controlling" popper-class="db-service-popup">
                  <button type="button" class="db-st-link" :disabled="writeBlocked || controlling">
                    {{ controlling ? '处理中…' : '服务操作' }} <RIcon name="chevron-down" :size="14"/>
                  </button>
                  <template #dropdown>
                    <el-dropdown-menu>
                      <el-dropdown-item v-if="!isCurrentRunning" :disabled="writeBlocked || controlling" @click="controlService('start')">启动服务</el-dropdown-item>
                      <el-dropdown-item :disabled="writeBlocked || controlling" @click="controlService('restart')">重启服务</el-dropdown-item>
                      <el-dropdown-item v-if="isCurrentRunning" divided class="db-stop-action" :disabled="writeBlocked || controlling" @click="controlService('stop')">停止服务</el-dropdown-item>
                    </el-dropdown-menu>
                  </template>
                </el-dropdown>
              </template>
              <template v-else-if="currentOption.instance">
                <button type="button" class="db-st-link" @click="testConn(currentOption.instance)">测试连接</button>
                <span class="db-st-sep" aria-hidden="true" />
                <button type="button" class="db-st-link" @click="openEdit(currentOption.instance)">编辑</button>
                <span class="db-st-sep" aria-hidden="true" />
                <button type="button" class="db-st-link" @click="subView = subView === 'setting' ? 'main' : 'setting'">设置</button>
              </template>
            </div>
          </div>

          <div class="db-status-meta">
            <span class="db-meta-chip">
              {{ currentOption.from === 'local' ? (currentOption.source === 'docker' ? 'Docker 自动识别' : '系统进程自动识别') : '已登记实例' }}
            </span>
            <span class="db-meta-host mono">{{ currentOption.hostName }}:{{ currentOption.port ?? currentOption.internalPort ?? '—' }}</span>
          </div>
        </section>

        <!-- ============ Row 3A：设置子视图 ============ -->
        <DbSettingPanel
          :read-only="writeBlocked"
          v-if="subView === 'setting' && currentOption && currentOption.from === 'local' && activeHostTarget"
          :host-id="currentOption.hostId"
          :target="activeHostTarget"
          :service-name="currentOption.name"
          :running="isCurrentRunning"
          :port="currentOption.port"
          :internal-port="currentOption.internalPort"
          :bind-ip="currentOption.bindIp"
          :version="displayVersion"
          @back="subView = 'main'"
          @refresh="detectionRefresh++; loadOverview()"
        />

        <!-- 远程/纯实例设置视图 -->
        <PanelCard v-else-if="subView === 'setting' && activeInstance" toolbar title="实例设置">
          <template #leading>
            <button type="button" class="db-back-btn" @click="subView = 'main'">← 返回</button>
            <el-divider direction="vertical" />
            <span class="db-sub-title">{{ activeInstance.name }} · 实例设置</span>
          </template>
          <template #actions>
            <el-button @click="openEdit(activeInstance)">编辑</el-button>
            <el-button @click="connDrawerOpen = true">连接信息</el-button>
            <el-button type="danger" plain @click="remove(activeInstance)">删除实例</el-button>
          </template>
          <dl class="cfg">
            <div><dt>名称</dt><dd>{{ activeInstance.name }}</dd></div>
            <div><dt>主机</dt><dd>{{ activeInstance.hostName }}</dd></div>
            <div><dt>端口</dt><dd class="mono">{{ activeInstance.port }}</dd></div>
            <div><dt>登录账号</dt><dd class="mono">{{ activeInstance.dbUser || 'default' }}</dd></div>
            <div><dt>口令</dt><dd>已加密保存（出于安全不回显，编辑时可重设）</dd></div>
            <div><dt>备注</dt><dd>{{ activeInstance.note || '—' }}</dd></div>
          </dl>
        </PanelCard>

        <!-- ============ Row 3B：远程服务器子视图 ============ -->
        <PanelCard v-else-if="subView === 'remote'" toolbar flush>
          <template #leading>
            <button type="button" class="db-back-btn" @click="subView = 'main'">← 返回</button>
            <el-divider direction="vertical" />
            <el-button type="primary" @click="openCreate()">添加远程服务器</el-button>
          </template>
          <template #actions>
            <PanelSearch v-model="remoteSearch" placeholder="搜索名称 / 地址 / 用户名" style="width: 220px" />
          </template>
          <el-table :data="filteredRemoteInstances" style="width: 100%" empty-text="暂无远程服务器登记">
            <el-table-column prop="name" label="名称" min-width="140" show-overflow-tooltip />
            <el-table-column label="数据库地址" min-width="170" show-overflow-tooltip>
              <template #default="{ row }"><span class="mono">{{ row.hostName }}:{{ row.port }}</span></template>
            </el-table-column>
            <el-table-column label="用户名" min-width="120" show-overflow-tooltip>
              <template #default="{ row }"><span class="mono">{{ row.dbUser || 'default' }}</span></template>
            </el-table-column>
            <el-table-column label="密码" width="130">
              <template #default>••••••••（已加密）</template>
            </el-table-column>
            <el-table-column label="描述" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">{{ row.note || '—' }}</template>
            </el-table-column>
            <el-table-column label="时间" width="168">
              <template #default="{ row }"><span class="mono">{{ fmtDateTime(row.createdAt) }}</span></template>
            </el-table-column>
            <el-table-column label="操作" width="250" fixed="right">
              <template #default="{ row }">
                <div class="row-acts">
                  <button class="link-btn" @click="activeId = row.id; selectedOptionKey = 'inst:' + row.id; subView = 'main'">切换使用</button>
                  <button class="link-btn" @click="testConn(row)">测试连接</button>
                  <button class="link-btn" @click="openEdit(row)">编辑</button>
                  <button class="link-btn danger" @click="remove(row)">删除</button>
                </div>
              </template>
            </el-table-column>
          </el-table>
        </PanelCard>

        <!-- ============ Row 3C：只读 SQL 与 AI 拟写工作台 ============ -->
        <PanelCard v-else-if="subView === 'query'" toolbar>
          <template #leading>
            <button type="button" class="db-back-btn" @click="subView = 'main'">← 返回列表</button>
            <el-divider direction="vertical" />
            <span class="db-sub-title">只读 SQL 工作台{{ currentDb ? ` · ${currentDb}` : '' }}</span>
          </template>
          <template #actions>
            <el-button :disabled="browseLoading" @click="current ? startBrowse(current) : openDbQuery(currentDb)">重新读取</el-button>
          </template>

          <PanelState v-if="browseLoading" kind="loading" title="正在读取库列表…" />
          <PanelState v-else-if="browseError" kind="error" title="读取库列表失败" :message="browseError" @retry="current && startBrowse(current)" />
          <div v-else class="query-workbench">
            <DbQueryCatalog
              :key="activeId ?? 'local'"
              :databases="databases" :current-db="currentDb" :tables="tables"
              :tables-loading="tablesLoading" :tables-error="tablesError" :querying="querying"
              @select="selectDb" @preview="fillTableQuery"
            />

            <div class="query-editor">
              <div class="query-editor-head">
                <label class="field-label" for="db-sql-input">SQL 查询（Ctrl + Enter 快捷运行）</label>
                <span class="db-safe-pill">只读保护 · 最多 500 行</span>
              </div>
              <div class="sql-editor-shell" @keydown="onSqlKeydown">
                <el-input
                  id="db-sql-input"
                  v-model="sql"
                  aria-label="SQL 查询"
                  type="textarea"
                  :rows="6"
                  placeholder="SELECT * FROM your_table LIMIT 50"
                  @input="aiNotice = ''"
                />
              </div>
              <div class="query-actions">
                <el-button type="primary" :loading="querying" :disabled="returning || !queryReady" @click="doQuery">{{ querying ? '执行中…' : '执行' }}</el-button>
                <el-button class="sk-btn-ai" :disabled="!canAskAi || returning" @click="openAiQuery()">AI 拟写 SQL</el-button>
                <button v-if="tableDraft && sql === tableDraft.inserted" class="link-btn" :disabled="querying" @click="restoreSqlDraft">还原草稿</button>
                <button v-if="queryError" type="button" class="link-btn link-btn-ai" @click="launchAiOps('sql-error')">AI 排查报错</button>
              </div>
              <div v-if="canAskAi" class="sql-ai-presets">
                <span>AI 快捷提问：</span>
                <button v-for="p in AI_SQL_PRESETS" :key="p" type="button" class="sql-preset-chip" @click="openAiQuery(p)">{{ p }}</button>
              </div>
              <PanelState v-if="queryError" kind="error" title="查询失败" :message="queryError" @retry="doQuery" />
              <template v-else-if="result">
                <div class="result-meta">
                  <span>{{ result.rowCount }} 行 · {{ result.columns.length }} 列{{ result.truncated ? '（已截断）' : '' }}</span>
                  <button v-if="result.columns.length" type="button" class="link-btn" @click="copyResultCsv">复制 CSV</button>
                </div>
                <el-table :data="result.rows" size="small" max-height="380" style="width: 100%" stripe>
                  <el-table-column v-for="(c, i) in result.columns" :key="i" :label="c" min-width="120" show-overflow-tooltip>
                    <template #default="{ row }">{{ row[i] }}</template>
                  </el-table-column>
                </el-table>
              </template>
            </div>
          </div>
        </PanelCard>

        <!-- ============ Row 3D：主内容卡片（工具栏 + 表/Redis控制台/空态） ============ -->
        <PanelCard v-else toolbar flush class="db-main-card">
          <template #leading>
            <template v-if="currentOption">
              <el-button
                v-if="engineTab !== 'redis' && (currentOption.from !== 'local' || isCurrentRunning)"
                type="primary"
                :disabled="writeBlocked" @click="openCreateDb"
              ><RIcon name="plus" :size="16"/>创建</el-button>
              <el-button @click="connDrawerOpen = true">连接信息</el-button>
              <el-button v-if="engineTab === 'mysql'" @click="usersDrawerOpen = true">用户</el-button>
              <el-button @click="subView = 'remote'">远程服务器</el-button>
              <el-dropdown trigger="click" placement="bottom-start" @command="onManageCommand" popper-class="db-more-popup">
                <el-button class="db-more" aria-label="更多数据库操作">更多 <RIcon name="chevron-down" :size="14"/></el-button>
                <template #dropdown>
                  <el-dropdown-menu>
                    <el-dropdown-item v-if="engineTab !== 'redis' && (currentOption.from !== 'local' || isCurrentRunning)" command="sync">从服务器同步</el-dropdown-item>
                    <el-dropdown-item command="terminal" :disabled="currentOption.from !== 'local' || !canManageCurrentHost"
                      :title="!canManageCurrentHost ? '团队共享主机仅限团队管理员使用数据库直连终端' : undefined">终端</el-dropdown-item>
                    <el-dropdown-item v-if="engineTab === 'mysql' || engineTab === 'postgres'" command="query" divided>SQL 只读查询</el-dropdown-item>
                    <el-dropdown-item v-if="engineTab === 'mysql' || engineTab === 'postgres'" command="ai-sql">AI 拟写 SQL</el-dropdown-item>
                    <el-dropdown-item v-if="backupMode" command="backups">{{ backupMode === 'postgres-export' ? 'SQL 导出记录' : '备份列表管理' }}</el-dropdown-item>
                    <el-dropdown-item command="ai-health" divided>AI 实例体检</el-dropdown-item>
                    <el-dropdown-item v-if="activeInstance" command="test">测试连接</el-dropdown-item>
                    <el-dropdown-item command="register">{{ activeInstance ? '编辑登记凭据' : '登记实例凭据' }}</el-dropdown-item>
                  </el-dropdown-menu>
                </template>
              </el-dropdown>
            </template>
            <template v-else>
              <el-button type="primary" plain @click="subView = 'remote'">远程服务器</el-button>
              <el-button @click="openCreate()">登记实例</el-button>
            </template>
          </template>

          <template #actions>
            <el-select
              v-if="currentOption"
              :model-value="currentOption.key"
              class="db-type-select"
              aria-label="选择实例"
              @update:model-value="onSelectOption"
            >
              <template #prefix><span class="db-type-prefix">实例</span></template>
              <el-option-group label="本地">
                <el-option
                  v-for="item in localOptions"
                  :key="item.key"
                  :label="item.name"
                  :value="item.key"
                >
                  <div class="db-opt-row">
                    <span>{{ item.name }}</span>
                    <el-tag size="small" type="info">{{ item.vendor === 'mariadb' ? 'MariaDB' : ENGINE_LABEL[item.engine] }}</el-tag>
                  </div>
                </el-option>
                <div class="db-opt-action">
                  <button type="button" class="link-btn" @click="goAppStore">↗ 去安装</button>
                </div>
              </el-option-group>
              <el-option-group label="远程">
                <el-option
                  v-for="item in remoteOptions"
                  :key="item.key"
                  :label="item.name"
                  :value="item.key"
                >
                  <div class="db-opt-row">
                    <span>{{ item.name }}</span>
                    <el-tag size="small">{{ ENGINE_LABEL[item.engine] }}</el-tag>
                  </div>
                </el-option>
                <div class="db-opt-action">
                  <button type="button" class="link-btn" @click="openCreate()">↗ 添加远程服务器</button>
                </div>
              </el-option-group>
            </el-select>

            <PanelSearch v-if="currentOption && engineTab !== 'redis'" v-model="dbSearch" placeholder="搜索" style="width: 200px" />
            <el-button
              v-if="currentOption"
              class="db-refresh-btn"
              :loading="overviewLoading"
              title="刷新"
              @click="loadOverview"
            >↻</el-button>
          </template>

          <!-- 空态：未检测到已安装或已登记实例 -->
          <ServiceBlockedStage
            v-if="!currentOption"
            :title="detecting ? `正在识别所选主机上的 ${engineLabel} 进程…` : `未检测到已安装的 ${engineLabel}，请进入应用商店点击安装！`"
            :action-text="!detecting ? '去应用商店安装' : ''"
            retry-text="重新识别进程"
            :loading="!hostFilter || detecting"
            :columns="engineTab === 'redis' ? ['实例名', '主机', '端口', '版本', '状态', '操作'] : ['数据库名', '用户名', '字符集', '权限', '描述', '操作']"
            :primary-ghost-label="engineTab === 'redis' ? '快捷命令' : '创建数据库'"
            secondary-ghost-label="远程服务器"
            search-placeholder="搜索数据库 / 实例"
            @action="goAppStore"
            @retry="detectionRefresh++"
          >
            <template #extra>
              <button type="button" class="link-btn" @click="openCreate()">登记外部 / 远程实例</button>
              <button type="button" class="link-btn link-btn-ai" @click="launchAiOps('deploy')">AI 部署指导</button>
            </template>
          </ServiceBlockedStage>

          <!-- Redis 专属：控制台 + 快捷命令 -->
          <div v-else-if="engineTab === 'redis'" class="db-redis-stage">
            <div v-if="!isCurrentRunning" class="db-stopped-box">
              <p>Redis 服务未启动，请点击上方状态栏的「启动」按钮。</p>
            </div>
            <template v-else>
              <aside class="redis-instance" aria-label="当前 Redis 实例">
                <h3>当前实例</h3><strong>{{ currentOption.name }}</strong>
                <span>{{ currentOption.hostName }} · {{ currentOption.port ?? currentOption.internalPort ?? '端口未采集' }}</span>
                <h3>常用命令</h3>
                <button v-for="q in REDIS_QUICK_CMDS.slice(0,3)" :key="q.cmd" type="button" class="sk-btn" :disabled="redisRunning || !activeHostTarget" @click="redisCmd = q.cmd">{{ q.cmd }}</button>
                <details class="redis-more"><summary>更多命令</summary>
                  <button v-for="q in REDIS_QUICK_CMDS.slice(3)" :key="q.cmd" type="button" class="sk-btn" :disabled="redisRunning || !activeHostTarget" @click="redisCmd = q.cmd">{{ q.cmd }}</button>
                </details>
              </aside>
              <div class="redis-console">
              <div class="db-redis-out" role="log" aria-label="Redis 控制台输出">
                <h3>Redis 命令记录</h3>
                <div v-if="!redisHistory.length" class="db-redis-welcome">
                  当前实例 {{ currentOption.name }}（{{ currentOption.hostName }}:{{ currentOption.port ?? currentOption.internalPort }}）。从左侧选择常用命令，或在下方输入只读命令。
                </div>
                <div v-for="(entry, idx) in redisHistory" :key="idx" class="db-redis-entry">
                  <div class="db-redis-cmd">&gt; {{ entry.cmd }}</div>
                  <pre class="db-redis-res" :class="{ 'is-err': !entry.ok }">{{ entry.out }}</pre>
                </div>
              </div>
              <div class="db-redis-input-bar">
                <el-input
                  v-model="redisCmd"
                  placeholder="输入 Redis 只读命令（例如 INFO memory / DBSIZE / PING）"
                  :disabled="redisRunning || !activeHostTarget"
                  @keydown.enter.prevent="execRedisCmd()"
                />
                <el-button type="primary" :loading="redisRunning" :disabled="!activeHostTarget" @click="execRedisCmd()">执行</el-button>
              </div>
              </div>
            </template>
          </div>

          <!-- MySQL / PostgreSQL / MongoDB：库表格 + 分页 -->
          <div v-else class="db-table-stage" :class="{ 'is-masked': currentOption.from === 'local' && !isCurrentRunning }">
            <div v-if="currentOption.from === 'local' && !isCurrentRunning" class="db-mask-overlay">
              <div class="db-mask-card">
                <span>{{ displayVendorLabel }} 服务未启动</span>
                <el-button type="primary" size="small" :loading="controlling" :disabled="writeBlocked" @click="controlService('start')">立即启动</el-button>
              </div>
            </div>

            <div v-else-if="overviewAuthRequired" class="db-auth-banner">
              <div>
                <strong>已自动识别主机上的 {{ displayVendorLabel }}{{ displayVersion ? ` (${displayVersion})` : '' }} 进程</strong>
                <p>{{ overviewAuthHint || '该数据库开启了独立密码认证，补充一次管理账号与口令即可直接查看全部库、用户与性能参数；日志、配置与终端已可直接使用。' }}</p>
              </div>
              <div class="db-auth-acts">
                <el-button type="primary" @click="openBindCredentialsForCurrent">补充连接凭据</el-button>
                <el-button type="primary" plain @click="subView = 'setting'">查看日志与配置</el-button>
              </div>
            </div>

            <PanelState v-else-if="overviewLoading && !dbRows.length" kind="loading" title="正在读取数据库列表…" />
            <PanelState v-else-if="overviewError" kind="error" title="读取数据库列表失败" :message="overviewError" @retry="loadOverview" />

            <template v-else>
              <el-table
                :data="pagedDbs"
                style="width: 100%"
                :empty-text="dbSearch ? '无匹配的数据库' : '暂无业务数据库，点击左上角「创建」新建'"
                @sort-change="onSortChange"
              >
                <el-table-column prop="name" label="名称" sortable="custom" min-width="170" show-overflow-tooltip>
                  <template #default="{ row }">
                    <button
                      v-if="engineTab === 'mysql' || engineTab === 'postgres'"
                      type="button"
                      class="db-name"
                      @click="openDbQuery(row.name)"
                    >
                      <span>{{ row.name }}</span>
                      <i class="db-name-go" aria-hidden="true">查询 ↗</i>
                    </button>
                    <span v-else class="mono">{{ row.name }}</span>
                  </template>
                </el-table-column>

                <el-table-column v-if="engineTab === 'mysql'" label="已授权用户" min-width="130">
                  <template #default="{ row }">
                    <button type="button" class="link-btn" @click="openAuthDialog(row.name)">
                      {{ row.users?.length || 0 }} 个用户
                    </button>
                  </template>
                </el-table-column>

                <el-table-column v-else-if="engineTab === 'postgres'" label="所有者" min-width="130">
                  <template #default="{ row }"><span class="mono">{{ row.owner || row.users?.[0] || '—' }}</span></template>
                </el-table-column>

                <el-table-column v-else-if="engineTab === 'mongodb'" label="占用空间" min-width="120">
                  <template #default="{ row }"><span class="mono">{{ row.size || '—' }}</span></template>
                </el-table-column>

                <el-table-column label="描述" min-width="190">
                  <template #default="{ row }">
                    <input
                      class="db-desc" :disabled="writeBlocked"
                      :value="row.description || ''"
                      placeholder="-"
                      maxlength="255"
                      @change="saveDesc(row, ($event.target as HTMLInputElement).value)"
                    >
                  </template>
                </el-table-column>

                <el-table-column label="时间" width="176">
                  <template #default="{ row }"><span class="mono">{{ fmtDateTime(row.createdAt) }}</span></template>
                </el-table-column>

                <el-table-column label="操作" width="230" fixed="right">
                  <template #default="{ row }">
                    <div class="row-acts">
                      <button v-if="backupMode" class="link-btn" @click="openBackupDrawer(row.name)">{{ backupMode === 'postgres-export' ? 'SQL 导出记录' : '备份列表' }}</button>
                      <button v-if="backupMode === 'mysql'" class="link-btn" @click="openBackupDrawer(row.name)">导入备份</button>
                      <button class="link-btn danger" :disabled="writeBlocked || isDropping(row.name)" @click="removeDbByName(row.name)">删除</button>
                    </div>
                  </template>
                </el-table-column>
              </el-table>

              <PanelPager
                v-model:page="dbPage"
                v-model:page-size="dbPageSize"
                :total="visibleDbs.length"
                :sizes="[10, 20, 50, 100]"
                show-jump
                always
              />
            </template>
          </div>
        </PanelCard>
      </template>
    </div>

    <!-- ============ 功能抽屉组件 ============ -->
    <DbConnDrawer
      v-model="connDrawerOpen"
      :engine="engineTab"
      :from="currentOption?.from || 'remote'"
      :host-id="currentOption?.hostId ?? null"
      :host-address="overviewHostAddress || currentOption?.hostAddress || ''"
      :host-name="currentOption?.hostName || ''"
      :container-name="currentOption?.containerName"
      :port="currentOption?.port ?? null"
      :internal-port="currentOption?.internalPort"
      :db-user="activeInstance?.dbUser || (engineTab === 'postgres' ? 'postgres' : 'root')"
      :running="isCurrentRunning"
      :remote-access="overviewRemoteAccess"
      :target="activeHostTarget"
      :can-manage="canManageCurrentHost && !writeBlocked"
      @updated="loadOverview"
      @bind-credentials="connDrawerOpen = false; openBindCredentialsForCurrent()"
    />

    <DbUsersDrawer
          :read-only="writeBlocked"
      v-model="usersDrawerOpen"
      :host-id="currentOption?.hostId ?? null"
      :target="activeHostTarget"
      :instance-id="activeInstance?.id ?? null"
      :databases="dbRows.map((d) => d.name)"
      @changed="loadOverview"
      @ai-audit="usersDrawerOpen = false; launchAiOps('user-audit')"
    />

    <DbTerminalDrawer
      v-model="terminalDrawerOpen"
      :host-id="currentOption?.hostId ?? null"
      :engine="engineTab"
      :service-name="currentOption?.name || engineLabel"
      :target="activeHostTarget"
      :can-manage="canManageCurrentHost"
    />

    <DbBackupDrawer
          :read-only="writeBlocked"
      v-if="backupMode"
      :mode="backupMode"
      v-model="backupDrawerOpen"
      :host-id="currentOption?.hostId ?? null"
      :target="activeHostTarget"
      :instance-id="activeInstance?.id ?? null"
      :database="backupTargetDb"
      :databases="dbRows.map((d) => d.name)"
      @ai-plan="backupDrawerOpen = false; launchAiOps('backup-plan')"
    />

    <!-- ============ 创建数据库弹窗 ============ -->
    <el-dialog v-model="createDbOpen" title="创建数据库" width="min(520px, 94vw)" append-to-body align-center destroy-on-close>
      <el-form label-position="top">
        <el-form-item label="名称" required>
          <el-input v-model="newDb.name" maxlength="64" placeholder="例如：prod_orders" />
        </el-form-item>
        <el-form-item v-if="engineTab === 'mysql'" label="字符集">
          <el-select v-model="newDb.charset" style="width: 100%">
            <el-option value="utf8mb4" label="utf8mb4（推荐）" />
            <el-option value="utf8" label="utf8" />
            <el-option value="gbk" label="gbk" />
            <el-option value="latin1" label="latin1" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="engineTab === 'mysql' && activeHostTarget" label="用户授权">
          <el-radio-group v-model="newDb.userMode">
            <el-radio-button value="none">不授权</el-radio-button>
            <el-radio-button value="select" :disabled="!existingUsersForCreate.length">选择</el-radio-button>
            <el-radio-button value="create">创建</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="newDb.userMode === 'select'" label="选择已有用户">
          <el-select v-model="newDb.userKey" filterable style="width: 100%">
            <el-option
              v-for="u in existingUsersForCreate"
              :key="`${u.user}@${u.host}`"
              :label="`${u.user}@${u.host}`"
              :value="`${u.user}@${u.host}`"
            />
          </el-select>
        </el-form-item>
        <template v-if="newDb.userMode === 'create'">
          <el-form-item label="新用户名" required>
            <el-input v-model="newDb.username" maxlength="32" placeholder="例如：app_user" />
          </el-form-item>
          <el-form-item label="密码" required>
            <div class="db-inline-row">
              <el-input v-model="newDb.password" type="password" show-password />
              <el-button @click="randomCreatePwd">随机</el-button>
            </div>
          </el-form-item>
          <el-form-item label="访问主机">
            <el-input v-model="newDb.host" placeholder="% 表示允许任意主机" />
          </el-form-item>
        </template>
        <el-form-item label="类型">
          <el-tag>{{ currentOption?.name }} [{{ displayVendorLabel }}]</el-tag>
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="newDb.description" type="textarea" :rows="2" maxlength="255" placeholder="业务用途备注（可选）" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createDbOpen = false">取消</el-button>
        <el-button type="primary" :loading="creatingDb" :disabled="writeBlocked" @click="submitCreateDb">确认</el-button>
      </template>
    </el-dialog>

    <!-- ============ 授权管理弹窗（点击「1 个用户」） ============ -->
    <el-dialog v-model="authDialogOpen" :title="`授权管理 - ${authDbName}`" width="min(620px, 94vw)" append-to-body align-center>
      <div class="db-auth-bar">
        <el-select v-model="addGrantUserKey" placeholder="选择未授权用户添加到此库" filterable style="flex: 1">
          <el-option
            v-for="u in availableForDb"
            :key="`${u.user}@${u.host}`"
            :label="`${u.user}@${u.host}`"
            :value="`${u.user}@${u.host}`"
          />
        </el-select>
        <el-button type="primary" :loading="addingGrant" :disabled="writeBlocked || !addGrantUserKey" @click="grantSelectedUser">添加授权</el-button>
      </div>
      <el-table v-loading="authLoading" :data="authorizedForDb" style="width: 100%" empty-text="当前库暂无已授权业务用户">
        <el-table-column label="用户" min-width="200">
          <template #default="{ row }"><span class="mono">{{ row.user }}@{{ row.host }}</span></template>
        </el-table-column>
        <el-table-column label="已授权库" min-width="200">
          <template #default="{ row }">
            <div class="db-tag-list">
              <el-tag v-for="db in row.databases" :key="db" size="small">{{ db }}</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <button class="link-btn danger" :disabled="writeBlocked" @click="revokeUserGrant(row)">取消授权</button>
          </template>
        </el-table-column>
      </el-table>
      <template #footer>
        <el-button @click="authDialogOpen = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- ============ AI 拟写只读 SQL 弹窗 ============ -->
    <el-dialog v-model="aiOpen" title="AI 拟写只读 SQL" width="min(560px, 94vw)" align-center append-to-body>
      <form v-if="aiOpen && aiContext" id="ai-query-form" class="ai-query-form" aria-label="拟写查询需求" @submit.prevent="askAiQuery">
        <p class="query-context">{{ ENGINE_LABEL[aiContext.engine] }} · {{ activeInstance?.name }} / {{ aiContext.database }}</p>
        <label for="ai-query-table">参考数据表</label>
        <select id="ai-query-table" v-model="aiTable" aria-label="参考数据表">
          <option value="">不指定表</option>
          <option v-for="name in tables" :key="name" :value="name">{{ name }}</option>
        </select>
        <label for="ai-query-request">查询需求</label>
        <textarea id="ai-query-request" v-model="aiRequest" aria-label="查询需求" rows="3" maxlength="1000" required placeholder="例如：预览所选表的前 20 行" />
        <div class="ai-dialog-chips">
          <button v-for="p in AI_SQL_PRESETS" :key="p" type="button" class="sql-preset-chip" @click="aiRequest = p">{{ p }}</button>
        </div>
        <p class="db-hint">隐私保护：仅发送引擎、库名与明确勾选的表名，不上传查询结果、手写草稿或数据库账号密码。</p>
      </form>
      <template #footer>
        <el-button :disabled="aiLeaving" @click="aiOpen = false">取消</el-button>
        <el-button class="sk-btn-ai" native-type="submit" form="ai-query-form" :disabled="!aiRequest.trim() || aiLeaving">带到 AI 对话</el-button>
      </template>
    </el-dialog>

    <!-- ============ 实例登记 / 远程服务器表单 ============ -->
    <el-dialog
      v-model="formOpen"
      :title="editingId === null ? '新增数据库实例' : '编辑数据库实例'"
      width="min(520px, 92vw)"
      append-to-body
      align-center
      @closed="restoreFormFocus"
    >
      <el-form :model="form" label-width="96px">
        <el-form-item label="名称" required>
          <el-input v-model="form.name" :maxlength="NAME_MAX" placeholder="例如：生产订单库" />
        </el-form-item>
        <el-form-item label="所在主机" required>
          <el-select v-model="form.hostId" style="width: 100%" placeholder="选择主机">
            <el-option v-for="h in hosts" :key="h.id" :label="h.name" :value="h.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="form.engine" style="width: 100%">
            <el-option label="MySQL / MariaDB" value="mysql" />
            <el-option label="PostgreSQL" value="postgres" />
            <el-option label="Redis" value="redis" />
            <el-option label="MongoDB" value="mongodb" />
          </el-select>
        </el-form-item>
        <el-form-item label="端口">
          <el-input-number v-model="form.port" :min="1" :max="65535" />
        </el-form-item>
        <el-form-item label="登录账号" :required="form.engine !== 'redis'">
          <el-input
            v-model="form.dbUser"
            :maxlength="DB_USER_MAX"
            :placeholder="form.engine === 'redis' ? '可选，默认 default' : '建议使用只有查询权限的账号'"
          />
        </el-form-item>
        <el-form-item :label="editingId === null ? (form.engine === 'redis' ? '口令（可选）' : '口令') : '口令（留空不改）'" :required="editingId === null && form.engine !== 'redis'">
          <el-input v-model="form.password" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.note" :maxlength="NOTE_MAX" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formOpen = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped src="./DatabaseView.css"></style>

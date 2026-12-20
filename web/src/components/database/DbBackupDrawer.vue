<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  createBackup,
  deleteBackup,
  hostDbCreateBackup,
  hostDbDeleteBackup,
  hostDbListBackups,
  hostDbRestoreBackup,
  listBackups,
  restoreBackup,
  type BackupFile,
  type HostDbTarget,
} from '@/api/database'
import PanelState from '@/components/panel/PanelState.vue'

const props = defineProps<{
  readOnly?: boolean
  modelValue: boolean
  mode: 'mysql' | 'postgres-export'
  hostId: number | null
  target?: HostDbTarget | null
  instanceId?: number | null
  database: string
  databases: string[]
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'ai-plan'): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v),
})

const loading = ref(false)
const backingUp = ref(false)
const error = ref('')
const items = ref<BackupFile[]>([])
const pickedDb = ref('')
let reqVer = 0

const useHostApi = computed(() => !!(props.hostId && props.target))

function fmtSize(n: number): string {
  if (n < 1024) return `${n} B`
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`
  if (n < 1024 * 1024 * 1024) return `${(n / 1024 / 1024).toFixed(1)} MB`
  return `${(n / 1024 / 1024 / 1024).toFixed(1)} GB`
}

function fmtTime(sec: number): string {
  if (!sec) return '—'
  const d = new Date(sec * 1000)
  const p = (v: number) => String(v).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

async function load() {
  const ver = ++reqVer
  loading.value = true
  error.value = ''
  try {
    if (useHostApi.value && props.hostId && props.target) {
      const r = await hostDbListBackups(props.hostId, props.target, props.database || '')
      if (ver !== reqVer) return
      if (r.code !== 0) {
        error.value = r.message || '读取备份失败'
        return
      }
      items.value = r.data || []
    } else if (props.instanceId) {
      const r = await listBackups(props.instanceId)
      if (ver !== reqVer) return
      if (r.code !== 0) {
        error.value = r.message || '读取备份失败'
        return
      }
      const all = r.data || []
      items.value = props.database ? all.filter((f) => f.name.startsWith(props.database + '-')) : all
    }
  } catch (e) {
    if (ver !== reqVer) return
    error.value = toErrorText(e, '读取备份失败')
  } finally {
    if (ver === reqVer) loading.value = false
  }
}

watch(() => [props.hostId, props.target?.name, props.target?.port, props.target?.engine, props.instanceId, props.database], () => {
  reqVer += 1
  items.value = []
  error.value = ''
  loading.value = false
  if (props.modelValue) void load()
})

watch(() => props.modelValue, (open) => {
  if (open) {
    pickedDb.value = props.database || props.databases[0] || ''
    void load()
  }
})

async function doBackup() {
  if (props.readOnly) return
  const db = pickedDb.value || props.database
  if (!db) {
    ElMessage.warning('请选择要备份的数据库')
    return
  }
  backingUp.value = true
  try {
    const r = useHostApi.value && props.hostId && props.target
      ? await hostDbCreateBackup(props.hostId, props.target, db)
      : props.instanceId
        ? await createBackup(props.instanceId, db)
        : null
    if (!r || r.code !== 0) {
      ElMessage.error(r?.message || '备份失败')
      return
    }
    items.value = r.data || []
    ElMessage.success('备份完成')
  } catch (e) {
    ElMessage.error(toErrorText(e, '备份失败'))
  } finally {
    backingUp.value = false
  }
}

async function doRestore(row: BackupFile) {
  if (props.readOnly) return
  if (props.mode !== 'mysql') return
  const source = row.name.match(/^(.+)-\d{8}-\d{6}(?:-[a-f0-9]{12})?\.sql$/)?.[1]
  if (!source) {
    ElMessage.warning('无法确认备份来源库')
    return
  }
  const ver = reqVer
  try {
    await ElMessageBox.confirm(
      `将 ${row.name} 恢复到数据库 ${source}，同名表将被覆盖。`,
      '恢复备份',
      { confirmButtonText: '恢复', cancelButtonText: '取消', autofocus: false, type: 'warning' },
    )
    if (ver !== reqVer || !props.modelValue) return
    const targetDb = source
    const r = useHostApi.value && props.hostId && props.target
      ? await hostDbRestoreBackup(props.hostId, props.target, row.name, targetDb, props.database)
      : props.instanceId
        ? await restoreBackup(props.instanceId, row.name, targetDb)
        : null
    if (!r || r.code !== 0) {
      ElMessage.error(r?.message || '导入失败')
      return
    }
    ElMessage.success('导入完成')
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(toErrorText(e, '导入失败'))
  }
}

async function doDelete(row: BackupFile) {
  if (props.readOnly) return
  try {
    await ElMessageBox.confirm(`确认删除备份文件 ${row.name}？`, '删除备份', {
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    const r = useHostApi.value && props.hostId && props.target
      ? await hostDbDeleteBackup(props.hostId, props.target, row.name, props.database)
      : props.instanceId
        ? await deleteBackup(props.instanceId, row.name)
        : null
    if (!r || r.code !== 0) {
      ElMessage.error(r?.message || '删除失败')
      return
    }
    items.value = r.data || []
    ElMessage.success('备份已删除')
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="[mode === 'mysql' ? '备份列表' : 'PostgreSQL 导出记录', database].filter(Boolean).join(' · ')"
    width="min(760px, 94vw)"
    append-to-body
    align-center
    destroy-on-close
  >
    <div class="db-bk-bar">
      <el-select v-if="!database" v-model="pickedDb" placeholder="选择数据库" style="width: 180px">
        <el-option v-for="d in databases" :key="d" :label="d" :value="d" />
      </el-select>
      <el-button type="primary" :loading="backingUp" :disabled="readOnly" @click="doBackup">{{ mode === 'mysql' ? '备份' : '导出 SQL' }}</el-button>
      <el-button @click="load" :loading="loading">刷新</el-button>
      <el-button type="primary" plain @click="emit('ai-plan')">AI 定时策略</el-button>
      <span class="db-bk-dir">目录：/var/backups/opsmind-db</span>
    </div>

    <PanelState v-if="loading && !items.length" kind="loading" title="正在读取备份列表…" />
    <PanelState v-else-if="error" kind="error" title="读取备份失败" :message="error" @retry="load" />
    <el-table v-else :data="items" style="width: 100%" empty-text="暂无记录">
      <el-table-column prop="name" label="备份文件" min-width="220" show-overflow-tooltip>
        <template #default="{ row }"><span class="mono">{{ row.name }}</span></template>
      </el-table-column>
      <el-table-column label="大小" width="100" align="right">
        <template #default="{ row }"><span class="mono">{{ fmtSize(row.size) }}</span></template>
      </el-table-column>
      <el-table-column label="时间" width="160">
        <template #default="{ row }"><span class="mono">{{ fmtTime(row.mtime) }}</span></template>
      </el-table-column>
      <el-table-column label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <div class="row-acts">
            <button v-if="mode === 'mysql'" class="link-btn" :disabled="readOnly" @click="doRestore(row)">恢复</button>
            <button class="link-btn danger" :disabled="readOnly" @click="doDelete(row)">删除</button>
          </div>
        </template>
      </el-table-column>
    </el-table>
  </el-dialog>
</template>

<style scoped>
.db-bk-bar { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 14px; }
.db-bk-dir { margin-left: auto; font-size: 12px; color: var(--text-faint); font-family: var(--font-mono); }
.row-acts { display: flex; gap: 10px; }
.mono { font-family: var(--font-mono, ui-monospace, Consolas, monospace); }
</style>

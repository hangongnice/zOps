<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  createDbUser,
  dropDbUser,
  hostDbCreateUser,
  hostDbDropUser,
  hostDbUpdateUser,
  hostDbUsers,
  listDbUsers,
  type HostDbTarget,
  type HostDbUser,
} from '@/api/database'
import PanelState from '@/components/panel/PanelState.vue'

const props = defineProps<{
  readOnly?: boolean
  modelValue: boolean
  hostId: number | null
  target?: HostDbTarget | null
  instanceId?: number | null
  databases: string[]
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'changed'): void
  (e: 'ai-audit'): void
}>()

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v),
})

const loading = ref(false)
const error = ref('')
const users = ref<HostDbUser[]>([])
let reqVer = 0

const useHostApi = computed(() => !!(props.hostId && props.target))

async function load() {
  const ver = ++reqVer
  const boundInst = props.instanceId ?? null
  const boundTarget = props.target?.name ?? null
  loading.value = true
  error.value = ''
  try {
    if (useHostApi.value && props.hostId && props.target) {
      const r = await hostDbUsers(props.hostId, props.target)
      if (ver !== reqVer || props.target?.name !== boundTarget) return
      if (r.code !== 0) {
        error.value = r.message || '读取用户失败'
        return
      }
      users.value = r.data || []
    } else if (props.instanceId) {
      const r = await listDbUsers(props.instanceId)
      if (ver !== reqVer || (props.instanceId ?? null) !== boundInst) return
      if (r.code !== 0) {
        error.value = r.message || '读取用户失败'
        return
      }
      users.value = (r.data || []).map((u) => ({ user: u.user, host: u.host, databases: [] }))
    }
  } catch (e) {
    if (ver !== reqVer) return
    error.value = toErrorText(e, '读取用户失败')
  } finally {
    if (ver === reqVer) loading.value = false
  }
}

watch(() => [props.hostId, props.target?.name, props.instanceId], () => {
  reqVer += 1
  users.value = []
  error.value = ''
  loading.value = false
  if (props.modelValue) void load()
})

watch(() => props.modelValue, (open) => {
  if (open) void load()
})

// 创建 / 编辑弹窗
const dialogOpen = ref(false)
const dialogMode = ref<'create' | 'edit'>('create')
const saving = ref(false)
const form = reactive({
  user: '',
  permission: '%',
  host: '%',
  password: '',
  databases: [] as string[],
  privilege: 'ALL PRIVILEGES',
})

function openCreate() {
  if (props.readOnly) return
  dialogMode.value = 'create'
  form.user = ''
  form.permission = '%'
  form.host = '%'
  form.password = ''
  form.databases = props.databases[0] ? [props.databases[0]] : []
  form.privilege = 'ALL PRIVILEGES'
  dialogOpen.value = true
}

function openEdit(row: HostDbUser) {
  if (props.readOnly) return
  dialogMode.value = 'edit'
  form.user = row.user
  form.permission = row.host === '%' ? '%' : 'ip'
  form.host = row.host
  form.password = ''
  form.databases = [...(row.databases || [])]
  dialogOpen.value = true
}

function randomPassword() {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789'
  let out = ''
  for (let i = 0; i < 16; i++) out += chars[Math.floor(Math.random() * chars.length)]
  form.password = out
}

async function submit() {
  if (props.readOnly) return
  const user = form.user.trim()
  const host = form.permission === '%' ? '%' : form.host.trim()
  if (!/^[A-Za-z0-9_$]{1,32}$/.test(user)) {
    ElMessage.warning('用户名只能是字母、数字、下划线或 $')
    return
  }
  if (!host) {
    ElMessage.warning('请填写允许访问的主机或 IP')
    return
  }
  if (dialogMode.value === 'create' && form.password.length < 4) {
    ElMessage.warning('密码长度至少 4 位')
    return
  }
  saving.value = true
  try {
    if (useHostApi.value && props.hostId && props.target) {
      const r = dialogMode.value === 'create'
        ? await hostDbCreateUser(props.hostId, {
            target: props.target,
            user,
            host,
            password: form.password,
            databases: form.databases,
            privilege: form.privilege,
          })
        : await hostDbUpdateUser(props.hostId, {
            target: props.target,
            user,
            host,
            password: form.password || undefined,
            databases: form.databases,
          })
      if (r.code !== 0) {
        ElMessage.error(r.message || '操作失败')
        return
      }
      users.value = r.data || []
    } else if (props.instanceId) {
      if (!form.databases[0]) {
        ElMessage.warning('请选择要授权的库')
        return
      }
      const r = await createDbUser(props.instanceId, {
        user,
        host,
        password: form.password,
        database: form.databases[0],
        privilege: form.privilege,
      })
      if (r.code !== 0) {
        ElMessage.error(r.message || '操作失败')
        return
      }
      users.value = (r.data || []).map((u) => ({ user: u.user, host: u.host, databases: [] }))
    }
    dialogOpen.value = false
    ElMessage.success(dialogMode.value === 'create' ? '用户已创建' : '用户已更新')
    emit('changed')
  } catch (e) {
    ElMessage.error(toErrorText(e, '操作失败'))
  } finally {
    saving.value = false
  }
}

async function removeUser(row: HostDbUser) {
  if (props.readOnly) return
  const identity = `${row.user}@${row.host}`
  try {
    await ElMessageBox.prompt(
      `将永久删除用户 ${identity} 及其授权。请输入 ${identity} 确认删除。`,
      '删除用户',
      {
        confirmButtonText: '删除',
        cancelButtonText: '取消',
        type: 'warning',
        inputValidator: (v: string) => (v === identity ? true : '输入不一致'),
      },
    )
  } catch {
    return
  }
  try {
    if (useHostApi.value && props.hostId && props.target) {
      const r = await hostDbDropUser(props.hostId, props.target, row.user, row.host)
      if (r.code !== 0) {
        ElMessage.error(r.message || '删除失败')
        return
      }
      users.value = r.data || []
    } else if (props.instanceId) {
      const r = await dropDbUser(props.instanceId, row.user, row.host)
      if (r.code !== 0) {
        ElMessage.error(r.message || '删除失败')
        return
      }
      users.value = (r.data || []).map((u) => ({ user: u.user, host: u.host, databases: [] }))
    }
    ElMessage.success('用户已删除')
    emit('changed')
  } catch (e) {
    ElMessage.error(toErrorText(e, '删除失败'))
  }
}
</script>

<template>
  <el-dialog v-model="visible" title="数据库用户" width="min(780px, 94vw)" append-to-body align-center destroy-on-close>
    <div class="db-user-toolbar">
      <el-button type="primary" :disabled="readOnly" @click="openCreate">创建</el-button>
      <el-button @click="load" :loading="loading">刷新</el-button>
      <el-button type="primary" plain @click="emit('ai-audit')">AI 权限审计</el-button>
    </div>

    <PanelState v-if="loading && !users.length" kind="loading" title="正在读取用户列表…" />
    <PanelState v-else-if="error" kind="error" title="读取用户失败" :message="error" @retry="load" />
    <el-table v-else :data="users" style="width: 100%" empty-text="暂无业务用户，点击上方「创建」新建">
      <el-table-column label="用户" min-width="170" show-overflow-tooltip>
        <template #default="{ row }">
          <span class="mono">{{ row.user }}@{{ row.host }}</span>
        </template>
      </el-table-column>
      <el-table-column label="密码" width="130">
        <template #default>
          <span class="db-pwd-mask">••••••••</span>
        </template>
      </el-table-column>
      <el-table-column label="数据库" min-width="180">
        <template #default="{ row }">
          <span v-if="!row.databases?.length" class="muted">—</span>
          <div v-else class="db-tag-list">
            <el-tag v-for="db in row.databases.slice(0, 2)" :key="db" size="small">{{ db }}</el-tag>
            <el-popover v-if="row.databases.length > 2" trigger="click" placement="right" :width="220">
              <template #reference>
                <el-tag size="small" type="info" style="cursor: pointer">+{{ row.databases.length - 2 }}</el-tag>
              </template>
              <div class="db-tag-list">
                <el-tag v-for="db in row.databases" :key="db" size="small">{{ db }}</el-tag>
              </div>
            </el-popover>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <div class="row-acts">
            <button v-if="useHostApi" class="link-btn" :disabled="readOnly" @click="openEdit(row)">编辑</button>
            <button class="link-btn danger" :disabled="readOnly" @click="removeUser(row)">删除</button>
          </div>
        </template>
      </el-table-column>
    </el-table>
  </el-dialog>

  <el-dialog v-model="dialogOpen" :title="dialogMode === 'create' ? '创建用户' : '编辑用户'" width="min(480px, 92vw)" append-to-body align-center>
    <el-form label-position="top">
      <el-form-item label="用户名" required>
        <el-input v-model="form.user" :disabled="dialogMode === 'edit'" maxlength="32" placeholder="例如：app_user" />
      </el-form-item>
      <el-form-item label="访问权限">
        <el-select v-model="form.permission" :disabled="dialogMode === 'edit'" style="width: 100%">
          <el-option value="%" label="所有人 (%)" />
          <el-option value="ip" label="指定 IP / 主机" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="form.permission === 'ip'" label="允许来源主机">
        <el-input v-model="form.host" :disabled="dialogMode === 'edit'" placeholder="例如：127.0.0.1 或 10.0.0.%" />
      </el-form-item>
      <el-form-item :label="dialogMode === 'create' ? '密码' : '新密码（留空不修改）'" :required="dialogMode === 'create'">
        <div class="db-pwd-row">
          <el-input v-model="form.password" type="password" show-password clearable autocomplete="new-password" />
          <el-button @click="randomPassword">随机</el-button>
        </div>
      </el-form-item>
      <el-form-item label="授权数据库">
        <el-select v-model="form.databases" multiple filterable placeholder="选择要授权的数据库" style="width: 100%">
          <el-option v-for="db in databases" :key="db" :label="db" :value="db" />
        </el-select>
      </el-form-item>
      <el-form-item v-if="dialogMode === 'create'" label="权限范围">
        <el-select v-model="form.privilege" style="width: 100%">
          <el-option value="ALL PRIVILEGES" label="ALL PRIVILEGES（全部权限）" />
          <el-option value="SELECT" label="SELECT（只读权限）" />
          <el-option value="INSERT" label="INSERT" />
          <el-option value="UPDATE" label="UPDATE" />
          <el-option value="DELETE" label="DELETE" />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dialogOpen = false">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="readOnly" @click="submit">确认</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.db-user-toolbar { display: flex; align-items: center; gap: 8px; margin-bottom: 14px; }
.db-pwd-mask { color: var(--text-faint); letter-spacing: 1px; }
.db-tag-list { display: flex; flex-wrap: wrap; gap: 4px; }
.db-pwd-row { display: flex; gap: 6px; width: 100%; }
.row-acts { display: flex; align-items: center; gap: 10px; }
.mono { font-family: var(--font-mono, ui-monospace, Consolas, monospace); }
.muted { color: var(--text-faint); }
</style>

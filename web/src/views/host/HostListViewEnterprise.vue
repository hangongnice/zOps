<script setup lang="ts">
import { useDelayedLoading } from '@/composables/useDelayedLoading'
/**
 * 主机管理页面（企业版增强）
 *
 * 新增功能：
 * - 显示资源占用状态（谁正在使用哪台主机）
 * - 实时刷新锁状态
 * - 区分团队主机和个人主机
 */
import { toErrorText } from '@/api/http'
import { useDraftGuard } from '@/composables/useDraftGuard'
import { useResourceLocks } from '@/composables/useResourceLock'
import { computed, onBeforeUnmount, onDeactivated, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  testHost,
  type Host,
  type HostForm,
  type TestResult,
} from '@/api/host'
import { useHostStore } from '@/stores/host'
import { getMe } from '@/api/user'
import ResourceLockBadge from '@/components/ResourceLockBadge.vue'
import HostAuthFields from '@/components/HostAuthFields.vue'

const router = useRouter()
const hostStore = useHostStore()

// 与侧栏共用同一份主机列表
const hosts = computed(() => hostStore.hosts)
const loading = computed(() => hostStore.loading)
const delayedLoading = useDelayedLoading(loading)
const hostPage = ref(1)
const hostPageSize = 30
const hostPageCount = computed(() => Math.ceil(hosts.value.length / hostPageSize))
const visibleHosts = computed(() => hosts.value.length <= 60 ? hosts.value : hosts.value.slice((hostPage.value - 1) * hostPageSize, hostPage.value * hostPageSize))
watch(hostPageCount, count => { hostPage.value = Math.max(1, Math.min(hostPage.value, count)) })
const testingId = ref<number | null>(null)

// 当前登录人：用于按「谁添加的谁才能改」隐藏编辑/删除按钮（后端仍是硬校验）
const myUsername = ref('')
const isAdmin = ref(false)

// 企业版：资源锁状态管理
const hostIds = computed(() => hosts.value.map((h) => h.id))
const {
  loading: locksLoading,
  getLockInfo,
  checkLocks,
} = useResourceLocks('HOST', () => hostIds.value)

// 当主机列表变化时，重新查询锁状态
watch(hostIds, () => {
  checkLocks()
})

const dialogVisible = ref(false)
const editingId = ref<number | null>(null)
const editingHost = ref<Host>()
const submitting = ref(false)
/** 表单实例与规则：required 星号必须配真校验，否则「点了才知道错」。 */
const formRef = ref()
const formRules = {
  name: [{ required: true, message: '请填写名称', trigger: 'blur' }],
  host: [{ required: true, message: '请填写 IP 或域名', trigger: 'blur' }],
  username: [{ required: true, message: '请填写用户名', trigger: 'blur' }],
}

const form = reactive<HostForm>({
  name: '',
  host: '',
  port: 22,
  username: '',
  password: '', authType: 'PASSWORD', privateKey: '', passphrase: '', clearPassphrase: false,
  hostKeyFp: '',
  note: '',
  env: '',
  room: '',
  tags: '',
  owner: '',
  specCpu: null,
  specMemMb: null,
  specDiskGb: null,
  expireAt: '',
})
function clearCredentials() {
  Object.assign(form, { password: '', privateKey: '', passphrase: '', clearPassphrase: false })
}
watch(() => form.authType, clearCredentials, { flush: 'sync' })
onBeforeUnmount(clearCredentials)
onDeactivated(() => {
  clearCredentials()
  dialogVisible.value = false
  markSaved('host')
})
const { dirty: formDirty, markSaved } = useDraftGuard({ host: () => ({ ...form }) }, () => dialogVisible.value)

const lastTest = ref<TestResult | null>(null)

async function load() {
  try {
    await hostStore.reload()
  } catch (e) {
    ElMessage.error(toErrorText(e, '加载失败'))
  }
}

function openCreate() {
  editingId.value = null
  editingHost.value = undefined
  Object.assign(form, {
    name: '',
    host: '',
    port: 22,
    username: '',
    password: '', authType: 'PASSWORD', privateKey: '', passphrase: '', clearPassphrase: false,
    hostKeyFp: '',
    note: '',
    env: '',
    room: '',
    tags: '',
    owner: '',
    specCpu: null,
    specMemMb: null,
    specDiskGb: null,
    expireAt: '',
  })
  lastTest.value = null
  markSaved('host')
  dialogVisible.value = true
}

function openEdit(h: Host) {
  editingId.value = h.id
  editingHost.value = h
  Object.assign(form, {
    name: h.name,
    host: h.host,
    port: h.port,
    username: h.username,
    password: '', authType: h.authType ?? 'PASSWORD', privateKey: '', passphrase: '', clearPassphrase: false,
    hostKeyFp: h.hostKeyFp || '',
    note: h.note === null ? '' : h.note,
    env: h.env || '',
    room: h.room || '',
    tags: h.tags || '',
    owner: h.owner || '',
    specCpu: h.specCpu,
    specMemMb: h.specMemMb,
    specDiskGb: h.specDiskGb,
    expireAt: h.expireAt || '',
  })
  lastTest.value = null
  markSaved('host')
  dialogVisible.value = true
}

async function closeEditor(done?: () => void) {
  if (submitting.value) return
  if (formDirty.value) {
    try {
      await ElMessageBox.confirm('当前主机信息尚未保存，关闭后将丢失。', '未保存的修改', {
        type: 'warning', confirmButtonText: '放弃修改', cancelButtonText: '继续编辑',
      })
    } catch { return }
  }
  clearCredentials()
  if (done) done()
  else dialogVisible.value = false
  markSaved('host')
}

async function submit() {
  if (submitting.value) return
  submitting.value = true
  try {
    try {
      await formRef.value?.validate()
    } catch {
      return
    }
    const payload: HostForm = { ...form }

    for (const field of ['password', 'privateKey', 'passphrase'] as const) {
      if (!payload[field]) delete payload[field]
    }
    if (!payload.clearPassphrase) delete payload.clearPassphrase
    // 空字符串会被后端当成日期解析，直接不传（表示"不设到期日"）
    if (!payload.expireAt) {
      delete payload.expireAt
    }
    const resp =
      editingId.value === null ? await hostStore.create(payload) : await hostStore.update(editingId.value, payload)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    ElMessage.success(editingId.value === null ? '已添加主机' : '已保存')
    dialogVisible.value = false
    clearCredentials()
    markSaved('host')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    submitting.value = false
  }
}

async function onTest(h: Host) {
  testingId.value = h.id
  lastTest.value = null
  try {
    const resp = await testHost(h.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    lastTest.value = resp.data
    if (resp.data.connected) {
      ElMessage.success(`连接成功（${resp.data.durationMs}ms）`)
      await load()
    } else {
      ElMessage.warning('连接失败，详情见下方')
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '测试失败'))
  } finally {
    testingId.value = null
  }
}

async function onDelete(h: Host) {
  try {
    await ElMessageBox.confirm(
      `确定删除主机「${h.name}」（${h.host}:${h.port}）吗？\n历史命令审计记录会保留。`,
      '删除主机',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  const resp = await hostStore.remove(h.id)
  if (resp.code === 0) {
    ElMessage.success('已删除')
  } else {
    ElMessage.error(resp.message)
  }
}

function gotoDetail(h: Host) {
  router.push(`/hosts/${h.id}`)
}

onMounted(async () => {
  const r = await getMe()
  myUsername.value = r.data.username
  isAdmin.value = r.data.admin
  await load()
})

/**
 * 判断主机是否可以编辑/删除
 */
function canModify(h: Host): boolean {
  return isAdmin.value || h.createdBy === myUsername.value
}

/**
 * 获取主机的占用状态徽章
 */
function getHostLockBadge(hostId: number) {
  return getLockInfo(hostId)
}
</script>

<template>
  <div class="host-list-view">
    <div class="view-header">
      <h1>主机管理</h1>
      <el-button type="primary" @click="openCreate">
        <el-icon><Plus /></el-icon>
        添加主机
      </el-button>
    </div>

    <div class="view-body">
      <el-alert
        v-if="locksLoading"
        type="info"
        :closable="false"
        style="margin-bottom: 16px"
      >
        正在加载资源占用状态...
      </el-alert>

      <el-table :data="visibleHosts" v-loading="delayedLoading" stripe>
        <el-table-column label="名称" prop="name" width="180" />
        <el-table-column label="地址" width="200">
          <template #default="{ row }">
            {{ row.host }}:{{ row.port }}
          </template>
        </el-table-column>
        <el-table-column label="用户名" prop="username" width="120" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <span v-if="row.status === 1" style="color: var(--el-color-success)">● 在线</span>
            <span v-else style="color: var(--el-color-danger)">● 离线</span>
          </template>
        </el-table-column>
        <!-- 企业版新增：占用状态列 -->
        <el-table-column label="占用状态" width="200">
          <template #default="{ row }">
            <ResourceLockBadge
              :lock="getHostLockBadge(row.id)"
              :loading="locksLoading"
              size="small"
            />
          </template>
        </el-table-column>
        <el-table-column label="备注" prop="note" show-overflow-tooltip />
        <el-table-column label="操作" width="250" fixed="right">
          <template #default="{ row }">
            <el-button
              type="primary"
              size="small"
              link
              @click="gotoDetail(row)"
            >
              详情
            </el-button>
            <el-button
              type="primary"
              size="small"
              link
              @click="onTest(row)"
              :loading="testingId === row.id"
            >
              测试连接
            </el-button>
            <el-button
              v-if="canModify(row)"
              type="primary"
              size="small"
              link
              @click="openEdit(row)"
            >
              编辑
            </el-button>
            <el-button
              v-if="canModify(row)"
              type="danger"
              size="small"
              link
              @click="onDelete(row)"
            >
              删除
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <nav v-if="hosts.length > 60" aria-label="主机分页" class="host-pagination">
        <button type="button" :disabled="hostPage === 1" @click="hostPage--">上一页</button>
        <span role="status">第 {{ hostPage }} / {{ hostPageCount }} 页，共 {{ hosts.length }} 台</span>
        <button type="button" :disabled="hostPage === hostPageCount" @click="hostPage++">下一页</button>
      </nav>
    </div>

    <!-- 编辑对话框（保持原有逻辑） -->
    <el-dialog
      v-model="dialogVisible"
      :title="editingId === null ? '添加主机' : '编辑主机'"
      width="600px"
      :before-close="closeEditor"
      :close-on-click-modal="false"
     align-center append-to-body>
      <el-form ref="formRef" :model="form" :rules="formRules" label-width="100px">
        <el-form-item label="名称" prop="name">
          <el-input v-model="form.name" placeholder="请输入主机名称" maxlength="64" show-word-limit />
        </el-form-item>
        <el-form-item label="IP/域名" prop="host">
          <el-input v-model="form.host" placeholder="如 192.168.1.10 或 example.com" maxlength="128" />
        </el-form-item>
        <el-form-item label="端口" prop="port">
          <el-input-number v-model="form.port" :min="1" :max="65535" />
        </el-form-item>
        <el-form-item label="用户名" prop="username">
          <el-input v-model="form.username" placeholder="SSH 登录用户名" maxlength="64" />
        </el-form-item>
        <HostAuthFields :form="form" :host="editingHost" />
        <el-form-item label="备注">
          <el-input v-model="form.note" type="textarea" :rows="3" placeholder="选填" maxlength="255" show-word-limit />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="closeEditor()">取消</el-button>
        <el-button type="primary" @click="submit" :loading="submitting">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.host-list-view {
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--bg);
}

.view-header {
  padding: 20px 24px;
  background: var(--bg-card);
  border-bottom: 1px solid var(--border);
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.view-header h1 {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  color: var(--text);
}

.host-pagination { display: flex; align-items: center; justify-content: flex-end; gap: 12px; margin-top: 16px; }

.view-body {
  flex: 1;
  padding: 20px 24px;
  overflow-y: auto;
}
</style>

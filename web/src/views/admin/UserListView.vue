<script setup lang="ts">
import { useDelayedLoading } from '@/composables/useDelayedLoading'
import { workspacePath } from '@/utils/workspace'
import { toErrorText } from '@/api/http'
import { computed, onActivated, onDeactivated, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import {
  changeOwnPassword,
  createUser,
  deleteUser,
  getMe,
  listUsers,
  resetUserPassword,
  updateUser,
  type MeInfo,
  type PlatformUser,
} from '@/api/user'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import { useEdition } from '@/composables/useEdition'
import RegistrationInvitationCard from '@/components/RegistrationInvitationCard.vue'

const auth = useAuthStore()
const { personal } = useEdition()
const router = useRouter()
const users = ref<PlatformUser[]>([])
const me = ref<MeInfo | null>(null)
const loading = ref(false)
const changingStatus = ref<number | null>(null)
let inactive = false
onDeactivated(() => { inactive = true })
onActivated(() => { if (inactive) void load(); inactive = false })
const delayedLoading = useDelayedLoading(loading)

const loadError = ref('')

const isAdmin = computed(() => {
  if (!me.value) return false
  return !personal.value && me.value.admin === true
})

const search = ref('')
const statusFilter = ref<'ALL' | 'ADMIN' | 'ENABLED' | 'DISABLED'>('ALL')
const userStats = computed(() => ({
  total: users.value.length,
  admins: users.value.filter((u) => u.role === 'ADMIN').length,
  enabled: users.value.filter((u) => u.status === 1).length,
  disabled: users.value.filter((u) => u.status !== 1).length,
}))
const filteredUsers = computed(() => {
  const kw = search.value.trim().toLowerCase()
  return users.value.filter((u) => {
    if (statusFilter.value === 'ADMIN' && u.role !== 'ADMIN') return false
    if (statusFilter.value === 'ENABLED' && u.status !== 1) return false
    if (statusFilter.value === 'DISABLED' && u.status === 1) return false
    if (!kw) return true
    return `${u.username} ${u.nickname || ''}`.toLowerCase().includes(kw)
  })
})

const createOpen = ref(false)
const creating = ref(false)
const form = reactive({ username: '', nickname: '', password: '', role: 'USER' })

function openCreate() {
  Object.assign(form, { username: '', nickname: '', password: '', role: 'USER' })
  createOpen.value = true
}

async function submitCreate() {
  creating.value = true
  try {
    const r = await createUser({ ...form })
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success(`已创建账号 ${form.username}`)
    createOpen.value = false
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '创建失败'))
  } finally {
    creating.value = false
  }
}

const editOpen = ref(false)
const editTarget = ref<PlatformUser | null>(null)
const editForm = reactive({ username: '', nickname: '' })

function openEdit(u: PlatformUser) {
  editTarget.value = u
  editForm.username = u.username
  editForm.nickname = u.nickname || ''
  editOpen.value = true
}

const submitting = ref(false)
async function submitOnce(operation: () => Promise<void>) {
  if (submitting.value) return
  submitting.value = true
  try { await operation() }
  catch (e) { ElMessage.error(toErrorText(e,'操作失败，请重试')) }
  finally { submitting.value = false }
}
async function submitEdit() {
  if (!editTarget.value) return
  const changingLoginName = editForm.username !== editTarget.value.username

  if (changingLoginName) {
    try {
      await ElMessageBox.confirm(
        `确认将登录名「${editTarget.value.username}」修改为「${editForm.username}」？

` +
          '历史审计记录保留原登录名，本次变更将记录至审计日志。',
        '修改登录名',
        { type: 'warning', confirmButtonText: '确认修改', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
  }

  const r = await updateUser(editTarget.value.id, {
    username: editForm.username,
    nickname: editForm.nickname,
  })
  if (r.code !== 0) {
    ElMessage.error(r.message)
    return
  }
  if (r.data.selfRenamed) {
    ElMessage.success('登录名已修改，请重新登录')
    editOpen.value = false
    setTimeout(() => {
      auth.clear()
      window.location.href = workspacePath('/login')
    }, 1500)
    return
  }
  ElMessage.success('已保存')
  editOpen.value = false
  await load()
}

async function toggleStatus(u: PlatformUser) {
  if (changingStatus.value != null) return
  if (u.activeBan) { await router.push({name:'punishments'}); return }
  changingStatus.value = u.id
  const next = u.status === 1 ? 0 : 1
  const verb = next === 1 ? '启用' : '停用'
  try {
    try {
      await ElMessageBox.confirm('确认' + verb + '账号「' + u.username + '」？此操作不会创建或解除定时封禁。',
        verb + '账号', { type: 'warning', confirmButtonText: verb, cancelButtonText: '取消' })
    } catch { return }
    const r = await updateUser(u.id, { status: next })
    if (r.code !== 0) throw new Error(r.message || '账号状态修改失败')
    ElMessage.success('已' + verb)
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '账号状态修改失败'))
    await load()
  } finally {
    changingStatus.value = null
  }
}

const resetOpen = ref(false)
const resetTarget = ref<PlatformUser | null>(null)
const newPassword = ref('')
const resetSelf = computed(
  () => !!resetTarget.value && resetTarget.value.username === auth.username,
)

function openReset(u: PlatformUser) {
  resetTarget.value = u
  newPassword.value = ''
  resetOpen.value = true
}

async function submitReset() {
  if (!resetTarget.value) return
  const r = await resetUserPassword(resetTarget.value.id, newPassword.value)
  if (r.code === 0) {
    resetOpen.value = false
    if (resetSelf.value) {
      ElMessage.success('密码已修改，请用新密码重新登录')
      auth.clear()
      router.push('/login')
      return
    }
    ElMessage.success('密码已重置')
  } else {
    ElMessage.error(r.message)
  }
}

async function remove(u: PlatformUser) {
  try {
    await ElMessageBox.confirm(
      `确定要删除账号「${u.username}」吗？\n\n` +
        '该账号将被永久删除且无法恢复，其历史操作记录会保留。\n' +
        '如需临时封禁，请前往账号限制页面。',
      '删除账号',
      { type: 'error', confirmButtonText: '确认删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  const r = await deleteUser(u.id)
  if (r.code === 0) {
    ElMessage.success('已删除')
    await load()
  } else {
    ElMessage.error(r.message)
  }
}

const pwdOpen = ref(false)
const pwdForm = reactive({ oldPassword: '', newPassword: '', confirm: '' })

function openPwd() {
  Object.assign(pwdForm, { oldPassword: '', newPassword: '', confirm: '' })
  pwdOpen.value = true
}

async function submitPwd() {
  if (pwdForm.newPassword !== pwdForm.confirm) {
    ElMessage.error('两次输入的新密码不一致')
    return
  }
  const r = await changeOwnPassword(pwdForm.oldPassword, pwdForm.newPassword)
  if (r.code === 0) {
    ElMessage.success('密码已修改，请重新登录')
    pwdOpen.value = false
    auth.clear()
    await router.replace('/login')
  } else {
    ElMessage.error(r.message)
  }
}

async function load() {
  if (!isAdmin.value) return
  loading.value = true
  loadError.value = ''
  try {
    const r = await listUsers()
    if (r.code === 0) {
      users.value = r.data || []
    } else {
      loadError.value = r.message || '账号列表读取失败'
    }
  } catch (e) {
    loadError.value = toErrorText(e, '账号列表读取失败')
  } finally {
    loading.value = false
  }
}

const loadingMe = ref(true)
const meError = ref('')
async function loadMe() {
  loadingMe.value = true
  meError.value = ''
  try {
    const r = await getMe()
    if (r.code !== 0 || !r.data) throw Error(r.message || '读取身份失败')
    me.value = r.data
  } catch (e) {
    meError.value = toErrorText(e,'读取身份失败')
  } finally { loadingMe.value = false }
}

function fmtTime(iso: string | null) {
  if (!iso) return '从未登录'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return '—'
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')} ${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
}

async function init() {
  await loadMe()
  if (!meError.value) await load()
}
onMounted(init)
</script>

<template>
  <div class="sk-page account-page">
    <div class="sk-body">
      <ResourceHeading title="账号管理">
        <template #badge>
          <span v-if="isAdmin" class="ul-pill">共 {{ userStats.total }} 个账号</span>
          <span v-if="isAdmin && userStats.disabled" class="ul-pill is-danger">已停用 {{ userStats.disabled }}</span>
        </template>
        <template #meta>管理团队版平台登录账号、注册邀请码、封禁状态与密码重置</template>
        <template #actions>
          <button class="sk-btn" @click="openPwd">修改密码</button>
          <button v-if="isAdmin && !personal" class="sk-btn sk-btn-primary" @click="openCreate">新增账号</button>
        </template>
      </ResourceHeading>

      <PanelState v-if="loadingMe" kind="loading" title="正在读取账号身份…" />
      <PanelState v-else-if="meError" kind="error" title="读取身份失败" :message="meError" @retry="init" />
      <PanelState
        v-else-if="!isAdmin"
        kind="blocked"
        title="当前账号无管理员权限"
        message="仅可修改本账号密码。账号管理需要管理员权限。"
      />

      <template v-else>
        <div class="ul-kpi-strip">
          <button type="button" class="ul-kpi" :class="{ on: statusFilter === 'ALL' }" @click="statusFilter = 'ALL'">
            <span>全部账号</span>
            <strong>{{ userStats.total }}</strong>
            <small>平台总注册数</small>
          </button>
          <button type="button" class="ul-kpi is-blue" :class="{ on: statusFilter === 'ADMIN' }" @click="statusFilter = statusFilter === 'ADMIN' ? 'ALL' : 'ADMIN'">
            <span>平台管理员</span>
            <strong>{{ userStats.admins }}</strong>
            <small>全局治理权限</small>
          </button>
          <button type="button" class="ul-kpi is-ok" :class="{ on: statusFilter === 'ENABLED' }" @click="statusFilter = statusFilter === 'ENABLED' ? 'ALL' : 'ENABLED'">
            <span>正常启用</span>
            <strong>{{ userStats.enabled }}</strong>
            <small>允许登录使用</small>
          </button>
          <button type="button" class="ul-kpi is-danger" :class="{ on: statusFilter === 'DISABLED' }" @click="statusFilter = statusFilter === 'DISABLED' ? 'ALL' : 'DISABLED'">
            <span>已停用账号</span>
            <strong>{{ userStats.disabled }}</strong>
            <small>保留历史审计</small>
          </button>
        </div>

        <RegistrationInvitationCard />
        <PanelState v-if="loadError" kind="error" title="账号列表读取失败" :message="loadError" @retry="load" />

        <PanelCard
          v-else
          title="账号列表"
          :hint="`共 ${users.length} 个账号`"
          flush
        >
          <template #actions>
            <input v-model="search" type="search" class="ul-search" placeholder="搜索账号名或昵称…" aria-label="搜索账号" />
            <button class="sk-btn" :disabled="loading" @click="load">刷新</button>
          </template>
          <div class="account-directory" v-loading="delayedLoading">
            <p v-if="!filteredUsers.length" class="account-empty">{{ loading ? '正在读取账号…' : users.length ? '没有符合条件的账号' : '暂无账号' }}</p>
            <table v-else class="responsive-records user-table" aria-label="平台账号">
              <thead><tr><th scope="col">账号</th><th scope="col">平台角色</th><th scope="col">状态</th><th scope="col">最后登录</th><th scope="col">操作</th></tr></thead>
              <tbody>
                <tr v-for="row in filteredUsers" :key="row.id">
                  <th scope="row">
                    <div class="uname">
                      <span class="uname-text">{{ row.nickname || row.username }}</span>
                      <span v-if="me && row.id === me.id" class="me-tag">当前账号</span>
                    </div>
                    <div v-if="row.nickname && row.nickname !== row.username" class="ulogin">{{ row.username }}</div>
                  </th>
                  <td class="platform-role"><span class="role" :class="{ admin: row.role === 'ADMIN' }">{{ row.role === 'ADMIN' ? '平台管理员' : '普通账号' }}</span></td>
                  <td class="account-state"><PanelStatus :status="row.status === 1 ? 'enabled' : 'disabled'" /></td>
                  <td class="account-login"><span>最后登录</span>{{ fmtTime(row.lastLoginAt) }}</td>
                  <td>
                    <div class="row-acts" role="group" :aria-label="row.username + ' 的账号操作'">
                      <button class="link-btn" @click="openEdit(row)">编辑</button>
                      <button v-if="!personal" class="link-btn" @click="router.push({ name: 'teams' })">团队角色</button>
                      <button class="link-btn" @click="openReset(row)">重置密码</button>
                      <button class="link-btn" :disabled="row.id === me?.id || changingStatus !== null" @click="toggleStatus(row)">
                        {{ row.activeBan ? '管理封禁' : row.status === 1 ? '停用' : '启用' }}
                      </button>
                      <span class="ops-sep" />
                      <button class="link-btn danger" :disabled="row.id === me?.id || submitting" @click="submitOnce(() => remove(row))">删除</button>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>

        </PanelCard>
      </template>
    </div>

    <el-dialog v-model="createOpen" title="新增账号" width="440px" align-center append-to-body>
      <div class="form-row">
        <label for="userlistview-field-1">账号名</label>
        <input id="userlistview-field-1" v-model="form.username" class="ipt" placeholder="字母、数字、下划线，3–32 位" />
      </div>
      <div class="form-row">
        <label for="userlistview-field-2">显示名</label>
        <input id="userlistview-field-2" v-model="form.nickname" class="ipt" placeholder="留空则用账号名" />
      </div>
      <div class="form-row">
        <label for="userlistview-field-3">初始密码</label>
        <input id="userlistview-field-3" v-model="form.password" class="ipt" type="password" autocomplete="new-password" placeholder="至少 8 位，不能是纯数字" />
      </div>
      <template #footer>
        <el-button @click="createOpen = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="resetOpen" :title="resetSelf ? '修改密码' : '重置密码'" width="420px" align-center append-to-body>
      <p class="dlg-desc">
        {{ resetSelf
          ? '修改当前账号的登录密码，修改后需使用新密码重新登录。'
          : `为「${resetTarget ? resetTarget.username : ''}」设置新的登录密码，保存后立即生效。` }}
      </p>
      <div class="form-row">
        <label for="userlistview-field-4">新密码</label>
        <input id="userlistview-field-4" v-model="newPassword" class="ipt" type="password" autocomplete="new-password" placeholder="至少 8 位，不能是纯数字" />
      </div>
      <template #footer>
        <el-button @click="resetOpen = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitOnce(submitReset)">重置</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editOpen" title="修改账号资料" width="440px" align-center append-to-body>
      <div class="form-row">
        <label for="userlistview-field-5">登录名</label>
        <input id="userlistview-field-5" v-model="editForm.username" class="ipt" placeholder="字母、数字、下划线，3–32 位" />
        <p class="fhint">
          历史审计记录保留原登录名，本次变更将记录至审计日志。
        </p>
      </div>
      <div class="form-row">
        <label for="userlistview-field-6">显示名</label>
        <input id="userlistview-field-6" v-model="editForm.nickname" class="ipt" placeholder="显示名称" />
      </div>
      <template #footer>
        <el-button @click="editOpen = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitOnce(submitEdit)">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="pwdOpen" title="修改密码" width="420px" align-center append-to-body>
      <div class="form-row">
        <label for="userlistview-field-7">当前密码</label>
        <input id="userlistview-field-7" v-model="pwdForm.oldPassword" class="ipt" type="password" />
      </div>
      <div class="form-row">
        <label for="userlistview-field-8">新密码</label>
        <input id="userlistview-field-8" v-model="pwdForm.newPassword" class="ipt" type="password" placeholder="至少 8 位" />
      </div>
      <div class="form-row">
        <label for="userlistview-field-9">确认新密码</label>
        <input id="userlistview-field-9" v-model="pwdForm.confirm" class="ipt" type="password" />
      </div>
      <template #footer>
        <el-button @click="pwdOpen = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitOnce(submitPwd)">确认修改</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.ul-pill { padding: 2px 9px; border-radius: 999px; background: var(--bg-subtle); border: 1px solid var(--accent-border); color: var(--accent); font-size: 12px; font-weight: 500; }
.ul-pill.is-danger { border-color: var(--danger-border); background: var(--danger-soft); color: var(--danger-text, var(--danger)); }

.ul-kpi-strip { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.ul-kpi {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 14px 16px;
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
  text-align: left;
  font: inherit;
  cursor: pointer;
  transition: border-color 150ms ease, transform 160ms ease;
}
.ul-kpi:hover { border-color: var(--accent-border); transform: translateY(-2px); }
.ul-kpi.on { border-color: var(--accent); background: color-mix(in srgb, var(--accent-soft) 55%, var(--bg-card)); }
.ul-kpi span { font-size: 12.5px; color: var(--text-muted); }
.ul-kpi strong { font: 700 24px/1.15 var(--font-mono); color: var(--text); font-variant-numeric: tabular-nums; }
.ul-kpi.is-blue strong { color: var(--accent); }
.ul-kpi.is-ok strong { color: var(--success); }
.ul-kpi.is-danger strong { color: var(--danger); }
.ul-kpi small { font-size: 11.5px; color: var(--text-faint); }
.ul-search { width: 200px; height: 30px; padding: 0 10px; border: 1px solid var(--border-strong); border-radius: 6px; background: var(--bg-input); color: var(--text); font: inherit; font-size: 12.5px; }
.ul-search:focus { outline: none; border-color: var(--accent); }

.account-page :deep(.page-toolbar-actions) { justify-content: flex-end; }
.account-directory { container: record-list / inline-size; }
.account-empty { padding: 28px; text-align: center; color: var(--text-muted); }
.user-table thead th:nth-child(2) { width: 140px; }
.user-table thead th:nth-child(3) { width: 100px; }
.user-table thead th:nth-child(4) { width: 170px; }
.user-table thead th:last-child { width: 340px; }
.account-login span { display: none; }
.uname {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: nowrap;
  min-width: 0;
  font-weight: 600;
  color: var(--text);
}

.uname-text {
  overflow-wrap: anywhere;
  min-width: 0;
}

.me-tag {
  flex: none;
  font-size: var(--fs-xs);
  font-weight: var(--fw-medium);
  background: var(--accent-soft);
  color: var(--accent);
  border-radius: var(--r-pill);
  padding: 2px 8px;
}

.ulogin {
  font-size: var(--fs-xs);
  color: var(--text-faint);
  font-family: var(--font-mono);
  margin-top: 2px;
}

.role {
  display: inline-block;
  padding: 3px 10px;
  border-radius: var(--r-pill);
  background: var(--bg-inset);
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.role.admin {
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: var(--fw-strong);
}

.row-acts {
  display: flex;
  align-items: center;
  justify-content: flex-start;
  gap: 16px;
  white-space: nowrap;
}

.ops-sep {
  width: 1px;
  height: 12px;
  background: var(--border);
  flex: none;
  margin: 0 4px;
}

.row-acts .link-btn { padding: 4px 0; font-size: 13px; }
@container record-list (max-width: 960px) {
  .user-table tbody tr {
    display: grid;
    grid-template-columns: minmax(0,1fr) auto;
    gap: 8px;
    align-items: center;
    padding: 14px 16px;
    border-top: 1px solid var(--border);
  }
  .account-state { grid-area: 1 / 2; }
  .platform-role { grid-area: 2 / 1; }
  .account-login { color: var(--text-muted); text-align: right; font-size: 12px; }
  .account-login span { display: block; }
  .user-table tbody td:last-child { grid-column: 1 / -1; }
  .user-table .row-acts { flex-wrap: wrap; gap: 0 14px; }
  .user-table .link-btn { min-height: 36px; }
  .ops-sep { display: none; }
  .uname { flex-wrap: wrap; }
}
@container record-list (max-width: 370px) {
  .user-table .row-acts { display: grid; grid-template-columns: repeat(3,minmax(0,1fr)); gap: 3px 6px; }
  .user-table .link-btn { background: var(--bg-subtle); border-radius: 8px; }
}
.row-acts .link-btn:disabled { color: var(--text-faint); cursor: not-allowed; }
.row-acts .link-btn:focus-visible { outline: 2px solid var(--accent); outline-offset: 4px; }

.form-row {
  margin-bottom: 14px;
}

.form-row label {
  display: block;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  margin-bottom: 6px;
}

.ipt {
  background: var(--bg-input);
  width: 100%;
  height: 36px;
  padding: 0 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  font-size: var(--fs-sm);
  font-family: inherit;
  color: var(--text);
  outline: none;
  box-sizing: border-box;
  transition: border-color var(--dur-fast) var(--ease-out), box-shadow var(--dur-fast) var(--ease-out);
}

.ipt:focus {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px var(--accent-soft);
}

.fhint {
  margin: 6px 0 0;
  font-size: var(--fs-sm);
  color: var(--text-faint);
}

.dlg-desc {
  margin: 0 0 16px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
  line-height: 1.7;
}

@media (max-width: 960px) {
  .ul-kpi-strip { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 520px) {
  .ul-kpi-strip { grid-template-columns: minmax(0, 1fr); }
}
</style>

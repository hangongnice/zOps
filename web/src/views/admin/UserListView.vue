<script setup lang="ts">
import { useDelayedLoading } from '@/composables/useDelayedLoading'
import { workspacePath } from '@/utils/workspace'
import { toErrorText } from '@/api/http'
import { computed, nextTick, onActivated, onDeactivated, onMounted, reactive, ref, watch } from 'vue'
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
import RIcon from '@/ridge/RIcon.vue'
import PanelState from '@/components/panel/PanelState.vue'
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
const onlyAdmins = ref(false)
const invitesOpen = ref(false)
const statusFilter = ref<'ALL' | 'ENABLED' | 'DISABLED'>('ALL')
const filtering = computed(() => onlyAdmins.value || statusFilter.value !== 'ALL' || search.value.trim() !== '')
const userStats = computed(() => ({
  total: users.value.length,
  admins: users.value.filter((u) => u.role === 'ADMIN').length,
  enabled: users.value.filter((u) => u.status === 1).length,
  disabled: users.value.filter((u) => u.status !== 1).length,
}))
const filteredUsers = computed(() => {
  const kw = search.value.trim().toLowerCase()
  return users.value.filter((u) => {
    if (onlyAdmins.value && u.role !== 'ADMIN') return false
    if (statusFilter.value === 'ENABLED' && u.status !== 1) return false
    if (statusFilter.value === 'DISABLED' && u.status === 1) return false
    if (!kw) return true
    return `${u.username} ${u.nickname || ''}`.toLowerCase().includes(kw)
  })
})

const filters = computed(() => [
  { value: 'ALL', label: '全部', count: userStats.value.total },
  { value: 'ENABLED', label: '已启用', count: userStats.value.enabled },
  { value: 'DISABLED', label: '已停用', count: userStats.value.disabled },
] as const)
const pageSize = 10
const current = ref(1)
const pageCount = computed(() => Math.max(1, Math.ceil(filteredUsers.value.length / pageSize)))
const pageRows = computed(() => filteredUsers.value.slice((current.value - 1) * pageSize, current.value * pageSize))
const directoryTop = ref<HTMLElement | null>(null)
const searchInput = ref<HTMLInputElement | null>(null)
watch([search, statusFilter, onlyAdmins], () => { current.value = 1 })
watch(pageCount, pages => { current.value = Math.min(current.value, pages) })

function goPage(page: number) {
  current.value = page
  directoryTop.value?.scrollTo({ top: 0 })
}

function clearFilter() {
  onlyAdmins.value = false
  statusFilter.value = 'ALL'
  search.value = ''
}

function initial(row: PlatformUser) {
  const name = row.nickname?.trim() || row.username
  return name.match(/[\p{L}\p{N}]/u)?.[0]?.toLocaleUpperCase() || '·'
}
function moreAction(cmd: string, row: PlatformUser) {
  if (cmd === 'password') return openReset(row)
  if (row.id === me.value?.id) return
  if (cmd === 'status') return toggleStatus(row)
  if (cmd === 'delete') return submitOnce(() => remove(row))
}

const createOpen = ref(false)
const creating = ref(false)
const form = reactive({ username: '', nickname: '', password: '', role: 'USER' })

function openCreate() {
  Object.assign(form, { username: '', nickname: '', password: '', role: 'USER' })
  createOpen.value = true
}

async function submitCreate() {
  if (creating.value) return
  creating.value = true
  try {
    const r = await createUser({ ...form })
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success(`已创建账号 ${form.username}`)
    createOpen.value = false
    clearFilter()
    await load()
    if (loadError.value) return
    const index = users.value.findIndex(user => user.id === r.data?.id)
    if (index >= 0) {
      current.value = Math.floor(index / pageSize) + 1
      await nextTick()
      directoryTop.value?.querySelector<HTMLElement>(`[data-account-id="${r.data.id}"]`)?.focus()
    }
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
<div class="sk-page account-page directory-v2" ref="directoryTop">
    <div class="sk-body">
      <ResourceHeading title="账号管理">
        <template #actions>
          <button class="sk-btn" @click="openPwd"><RIcon name="key-round" :size="16" />修改密码</button>
          <button v-if="isAdmin" class="sk-btn invitation-toggle" aria-controls="invites" :aria-expanded="invitesOpen" @click="invitesOpen = !invitesOpen">
            <RIcon name="mail" :size="16" />注册邀请码<RIcon name="chevron-down" :size="14" />
          </button>
          <button v-if="isAdmin" class="sk-btn sk-btn-primary" @click="openCreate"><RIcon name="plus" :size="17" />新增账号</button>
        </template>
      </ResourceHeading>
      <PanelState v-if="loadingMe" kind="loading" title="正在读取账号身份…" />
      <PanelState v-else-if="meError" kind="error" title="读取身份失败" :message="meError" @retry="init" />
      <PanelState v-else-if="!isAdmin" kind="blocked" title="当前账号无管理员权限" message="仅可修改本账号密码。账号管理需要管理员权限。" />
      <template v-else>
        <div id="invites" v-show="invitesOpen"><RegistrationInvitationCard /></div>
        <PanelState v-if="loadError" kind="error" title="账号列表读取失败" :message="loadError" @retry="load" />
        <section v-else class="directory-card" aria-label="账号列表" :aria-busy="loading">
          <div class="directory-tools">
            <div class="directory-types" role="group" aria-label="账号状态">
              <button v-for="item in filters" :key="item.value" :aria-pressed="statusFilter === item.value"
                @click="statusFilter = statusFilter === item.value ? 'ALL' : item.value">
                {{ item.label }}<span>{{ loading ? '–' : item.count }}</span>
              </button>
            </div>
            <label class="admin-check">
              <input type="checkbox" v-model="onlyAdmins" />仅管理员<span>{{ loading ? '–' : userStats.admins }}</span>
            </label>
            <div class="directory-search">
              <label class="search-field">
                <RIcon name="search" :size="17"/>
                <input ref="searchInput" v-model="search" type="search" placeholder="搜索账号名或昵称" aria-label="搜索账号" />
              </label>
              <button class="sk-btn reload" :disabled="loading" title="刷新列表" aria-label="刷新" @click="load"><RIcon name="refresh-cw" :size="16" /></button>
            </div>
          </div>
          <div v-if="filtering && !loading" class="filter-result">
            <span role="status">匹配 <strong>{{ filteredUsers.length }}</strong> 个账号，共 {{ users.length }} 个</span>
            <button @click="clearFilter(); searchInput?.focus()"><RIcon name="x" :size="14"/>清空筛选</button>
          </div>
          <div class="account-directory" v-loading="delayedLoading">
            <div v-if="!filteredUsers.length" class="directory-empty" role="status">
              <RIcon :name="users.length ? 'search' : 'users'" :size="27" />
              <strong>{{ loading ? '正在读取账号…' : users.length ? '没有符合条件的账号' : '暂无账号' }}</strong>
              <span v-if="!loading">{{ users.length ? '请更换关键词或清空筛选。' : '使用上方“新增账号”创建第一个账号。' }}</span>
            </div>
            <table v-else class="user-table" aria-label="平台账号">
              <thead><tr><th scope="col">账号</th><th scope="col">平台角色</th><th scope="col">状态</th><th scope="col">最后登录</th><th scope="col">操作</th></tr></thead>
              <tbody>
                <tr v-for="row in pageRows" :key="row.id" :data-account-id="row.id" tabindex="-1">
                  <th scope="row">
                    <div class="member">
                      <span class="portrait" aria-hidden="true" :class="'tone-'+(row.id%6)">{{ initial(row) }}</span>
                      <div class="identity">
                        <div class="username"><bdi>{{ row.nickname || row.username }}</bdi><span v-if="row.id === me?.id">当前账号</span></div>
                        <bdi v-if="row.nickname && row.nickname !== row.username" class="login-id">{{ row.username }}</bdi>
                      </div>
                    </div>
                  </th>
                  <td class="directory-role">
                    <span :class="{admin:row.role==='ADMIN'}"><RIcon :name="row.role==='ADMIN' ? 'shield-check' : 'user-round'" :size="16"/>{{ row.role==='ADMIN' ? '平台管理员' : '普通账号' }}</span>
                  </td>
                  <td class="directory-state">
                    <span :class="{off:row.status!==1}">{{row.status===1?'已启用':'已停用'}}</span>
                    <small v-if="row.activeBan">封禁中</small>
                  </td>
                  <td class="login-date">
                    <RIcon name="clock-3" :size="13" />
                    <span>最后登录</span>{{ fmtTime(row.lastLoginAt) }}
                  </td>
                  <td class="actions-cell">
                    <div class="directory-ops" role="group" :aria-label="row.username+' 的账号操作'">
                      <button @click="openEdit(row)">编辑</button>
                      <button @click="router.push({name:'teams'})">团队角色</button>
                      <button v-if="row.activeBan" :disabled="row.id===me?.id || changingStatus!==null" @click="toggleStatus(row)">管理封禁</button>
                      <el-dropdown trigger="click" placement="bottom-end" :persistent="false" @command="(cmd:string)=>moreAction(cmd,row)">
                        <button class="row-more" :aria-label="row.username+' 的更多操作'" title="更多操作"><RIcon name="ellipsis" :size="19"/></button>
                        <template #dropdown>
                          <el-dropdown-menu>
                            <el-dropdown-item command="password">重置密码</el-dropdown-item>
                            <el-dropdown-item v-if="!row.activeBan" command="status" :disabled="row.id===me?.id || changingStatus!==null">{{ row.status===1?'停用':'启用' }}</el-dropdown-item>
                            <el-dropdown-item command="delete" divided :disabled="row.id===me?.id || submitting"><span :style="{color: row.id===me?.id || submitting ? 'inherit' : 'var(--danger)'}">删除</span></el-dropdown-item>
                          </el-dropdown-menu>
                        </template>
                      </el-dropdown>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <footer v-if="!loading && filteredUsers.length" class="directory-foot">
            <span>第 {{ (current - 1) * pageSize + 1 }}–{{ (current - 1) * pageSize + pageRows.length }} 条，共 {{ filteredUsers.length }} 条</span>
            <div v-if="pageCount>1">
              <button class="sk-btn" aria-label="上一页" :disabled="current===1" @click="goPage(current-1)"><RIcon name="chevron-left" :size="16"/></button>
              <label class="jump-page">{{ current }} / {{ pageCount }}<RIcon name="chevron-down" :size="14"/>
                <select :value="current" aria-label="跳转到页码" @change="goPage(Number(($event.target as HTMLSelectElement).value))">
                  <option v-for="page in pageCount" :key="page" :value="page">第 {{ page }} 页</option>
                </select>
              </label>
              <button class="sk-btn" aria-label="下一页" :disabled="current===pageCount" @click="goPage(current+1)"><RIcon name="chevron-right" :size="16"/></button>
            </div>
          </footer>
        </section>
      </template>
    </div>

    <el-dialog v-model="createOpen" title="新增账号" width="440px" align-center append-to-body>
      <div class="form-row">
        <label for="userlistview-field-1">账号名</label>
        <input id="userlistview-field-1" v-model="form.username" class="ipt" autocomplete="off" aria-describedby="create-name-hint" />
        <p id="create-name-hint" class="fhint">3–32 位，仅限英文字母、数字和下划线。</p>
      </div>
      <div class="form-row">
        <label for="userlistview-field-2">显示名</label>
        <input id="userlistview-field-2" v-model="form.nickname" class="ipt" placeholder="留空则用账号名" />
      </div>
      <div class="form-row">
        <label for="userlistview-field-3">初始密码</label>
        <input id="userlistview-field-3" v-model="form.password" class="ipt" type="password" autocomplete="new-password" aria-describedby="create-password-hint" />
        <p id="create-password-hint" class="fhint">8–64 位，不能全是数字或空白字符。</p>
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
        <input id="userlistview-field-4" v-model="newPassword" class="ipt" type="password" autocomplete="new-password" aria-describedby="reset-password-hint" />
        <p id="reset-password-hint" class="fhint">8–64 位，不能全是数字或空白字符。</p>
      </div>
      <template #footer>
        <el-button @click="resetOpen = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitOnce(submitReset)">重置</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editOpen" title="修改账号资料" width="440px" align-center append-to-body>
      <div class="form-row">
        <label for="userlistview-field-5">登录名</label>
        <input id="userlistview-field-5" v-model="editForm.username" class="ipt" autocomplete="off" aria-describedby="edit-name-hint" />
        <p id="edit-name-hint" class="fhint">
          3–32 位英文字母、数字或下划线。历史审计保留原登录名，本次更改会记录到审计日志。
        </p>
      </div>
      <div class="form-row">
        <label for="userlistview-field-6">显示名</label>
        <input id="userlistview-field-6" v-model="editForm.nickname" class="ipt" placeholder="留空保留原显示名" />
      </div>
      <template #footer>
        <el-button @click="editOpen = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitOnce(submitEdit)">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="pwdOpen" title="修改密码" width="420px" align-center append-to-body>
      <div class="form-row">
        <label for="userlistview-field-7">当前密码</label>
        <input id="userlistview-field-7" v-model="pwdForm.oldPassword" class="ipt" type="password" autocomplete="current-password" />
      </div>
      <div class="form-row">
        <label for="userlistview-field-8">新密码</label>
        <input id="userlistview-field-8" v-model="pwdForm.newPassword" class="ipt" type="password" autocomplete="new-password" aria-describedby="own-password-hint" />
        <p id="own-password-hint" class="fhint">8–64 位，不能全是数字或空白字符。</p>
      </div>
      <div class="form-row">
        <label for="userlistview-field-9">确认新密码</label>
        <input id="userlistview-field-9" v-model="pwdForm.confirm" class="ipt" type="password" autocomplete="new-password" />
      </div>
      <template #footer>
        <el-button @click="pwdOpen = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitOnce(submitPwd)">确认修改</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.directory-v2 { font-variant-numeric: tabular-nums; }
.directory-v2 .sk-body { gap:18px; }
.directory-v2 :deep(.resource-actions .sk-btn) { display:inline-flex; align-items:center; gap:7px; }
.invitation-toggle[aria-expanded=true] .rz-i:last-child { transform:rotate(180deg); }
.directory-card { min-width:0; background:var(--bg-card); border:1px solid var(--border); border-radius:16px; box-shadow:0 2px 4px #14386406; container:directory / inline-size; }
.directory-tools,.directory-types,.directory-types button,.directory-search,.search-field,.admin-check,.directory-ops,.directory-role span,.member,.username,.directory-foot,.directory-foot div,.directory-state>span { display:flex; align-items:center; }
.directory-v2 :is(.directory-types button,.directory-ops button) { font:inherit; border:0; color:var(--text-muted); background:none; cursor:pointer; }
.directory-v2 :is(button,input):focus-visible { outline:2px solid var(--accent); outline-offset:1px; }
.directory-tools { gap:26px; padding:0 22px; min-height:70px; }
.directory-types { gap:25px; align-self:stretch; }
.directory-types button { height:100%; gap:7px; padding:0; position:relative; white-space:nowrap; font-size:14px; font-weight:550; }
.directory-types button span,.admin-check span { font:550 12px/21px var(--font-sans); color:var(--text-muted); background:var(--bg-subtle); padding:0 7px; border-radius:7px; }
.directory-types button[aria-pressed=true]{color:var(--accent);font-weight:650;}
.directory-types button[aria-pressed=true] span {background:var(--accent);color:var(--bg-card)}
.directory-types button[aria-pressed=true]::after { content:""; height:3px; background:var(--accent); position:absolute; inset:auto 0 0; border-radius:3px 3px 0 0; }
.admin-check {position:relative;gap:7px;font-size:13px;color:var(--text-muted);cursor:pointer;white-space:nowrap;}
.admin-check::before {content:"";height:18px;width:1px;background:var(--border);margin-right:16px}
.admin-check input {accent-color:var(--accent);width:16px;height:16px;margin:0;cursor:pointer}
.admin-check:has(input:checked) { color:var(--accent); }
.directory-search {margin-left:auto;gap:10px;min-width:0;}
.search-field { gap:8px; padding:0 11px; width:clamp(180px,25cqw,292px); height:37px; border:1px solid var(--border-strong);border-radius:9px; color:var(--text-muted); background:var(--bg-input); }
.search-field:focus-within { outline:2px solid var(--accent);outline-offset:1px; }
.directory-v2 .search-field input { color:var(--text); font:400 14px/1.5 var(--font-sans); border:0;min-width:0; width:100%; background:none; outline:none; padding:0; }
.search-field input::placeholder { color:var(--text-faint); opacity:1 }
.directory-v2 .sk-btn.reload,.directory-v2 .directory-foot button { display:inline-grid; place-items:center; padding:0; height:37px; width:37px; flex:none; }
.account-directory {min-width:0;}
.filter-result {
  display:flex; align-items:center; justify-content:space-between; gap:8px;
  padding:4px 22px; background:var(--accent-soft); color:var(--text); font-size:13px;
}
.filter-result button {
  display:inline-flex; align-items:center; gap:4px; min-height:34px;
  border:0; background:transparent; font:inherit; color:var(--accent); cursor:pointer;
}
.user-table tr:focus {outline:2px solid var(--accent);outline-offset:-2px;background:var(--accent-soft)}
.directory-card .user-table {width:100%;table-layout:fixed;border-spacing:0;border-collapse:collapse;text-align:left;font:400 14px/1.5 var(--font-sans); color:var(--text);}
.user-table :is(th,td) {padding:12px 10px;vertical-align:middle; border-top:1px solid var(--border-faint,var(--border));text-align:left;font-weight:400}
.user-table thead th { font-size:13px; color:var(--text-muted);background:var(--bg-subtle);font-weight:550;padding-block:10px;border-block:1px solid var(--border) }
.user-table tr>*:first-child {padding-left:22px}
.user-table tr>*:last-child {padding-right:22px;text-align:right}
.user-table thead th:nth-child(2) {width:16%}
.user-table thead th:nth-child(3) {width:14%}
.user-table thead th:nth-child(4) {width:19%}
.user-table thead th:last-child {width:25%;padding-right:29px}
.member {gap:12px}
.portrait { flex:none; width:37px; height:37px; border-radius:50%; display:grid; place-items:center; color:#2550a3; background:#e2edff; font-size:15px; font-weight:600; }
.portrait.tone-2 { background:#e0f4ee;color:#186e5a }
.portrait.tone-3 { background:#eee9ff;color:#6142a8 }
.portrait.tone-4 { background:#ffefdc;color:#924d11 }
.portrait.tone-5 { background:#fbe7ee;color:#9a3a5d }
.portrait.tone-0 { background:#dff3f8;color:#16697b }
.identity,.username { min-width:0;overflow-wrap:anywhere; }
.username { flex-wrap:wrap; gap:3px 8px; color:var(--text);font-weight:600;line-height:1.5 }
.username span { font:500 12px/1.65 var(--font-sans);padding:0 6px;background:var(--accent-soft);color:var(--accent);border-radius:5px;white-space:nowrap; }
.login-id {display:block;color:var(--text-muted);font:400 12.5px/1.45 var(--font-mono);margin-top:2px;overflow-wrap:anywhere}
.directory-role span { gap:6px;color:var(--text-muted);font-size:13px; }
.directory-role .admin {color:var(--accent);font-weight:550}
.directory-state>span {display:inline-flex;gap:6px;min-height:24px;padding:2px 9px;border-radius:99px;font:500 12.5px/1.45 var(--font-sans);color:var(--success);background:var(--success-soft);white-space:nowrap}
.directory-state>span::before {content:"";width:6px;height:6px;border-radius:50%;background:currentColor}
.directory-state>span.off {background:var(--danger-soft);color:var(--danger)}
.directory-state small {display:block;font-size:12px;color:var(--danger);margin-top:2px}
.login-date {font-size:13px;color:var(--text-muted);white-space:nowrap;font-variant-numeric:tabular-nums}
.login-date span,.login-date .rz-i {display:none}
.directory-ops {justify-content:flex-end;flex-wrap:wrap;gap:2px 6px;white-space:nowrap;}
.directory-v2 .directory-ops button {display:inline-flex;align-items:center;justify-content:center;min-height:34px;font:500 13.5px/1.5 var(--font-sans);padding:0 8px;border-radius:7px;color:var(--accent)}
.directory-v2 .directory-ops .row-more {width:34px;color:var(--text-muted);border:1px solid var(--border)}
.directory-ops button:disabled {opacity:.55;cursor:not-allowed}
.directory-foot {padding:12px 22px;justify-content:space-between;color:var(--text-muted);font-size:13px;border-top:1px solid var(--border)}
.directory-foot div {gap:12px}
.jump-page {position:relative;display:inline-flex;align-items:center;gap:6px;min-height:36px}
.jump-page select {position:absolute;inset:0;width:100%;height:100%;opacity:0;cursor:pointer}
.jump-page:focus-within {outline:2px solid var(--accent);outline-offset:2px;border-radius:4px}
.directory-empty {display:grid;justify-items:center;gap:12px;padding:60px 12px;color:var(--text-muted);border-top:1px solid var(--border)}
@media (hover:hover) {
  .user-table tbody tr:hover {background:color-mix(in srgb,var(--accent-soft) 36%,transparent)}
  .directory-v2 .directory-ops button:hover:not(:disabled){background:var(--accent-soft);color:var(--accent)}
  .directory-types button:hover {color:var(--accent)}
}
:global(html[data-motion=comfort] .directory-v2 .directory-ops button) {transition:scale 180ms var(--ease-return),background-color 150ms ease-out}
:global(html[data-motion=comfort] .directory-v2 .directory-ops button:active:not(:disabled)) {scale:.97;transition-duration:75ms}
@container directory (max-width:840px){
  .filter-result {padding:0 13px}
  .filter-result button,.jump-page {min-height:44px}
  .directory-v2 .directory-foot button {min-height:44px;min-width:44px}
  .directory-tools {flex-wrap:wrap;gap:0 16px;padding:0 16px;}
  .directory-types {gap:18px;height:50px;}
  .directory-search {order:-1;width:100%;padding-top:14px;gap:8px;}
  .directory-v2 .search-field {min-width:0;width:100%;height:44px;}
  .directory-v2 .search-field input {font-size:16px}
  .directory-v2 .sk-btn.reload {width:44px;height:44px;}
  .admin-check {margin-left:auto;min-height:44px}
  .admin-check::before {display:none}
  .directory-card .user-table,.user-table tbody { display:block }
  .user-table thead {position:absolute;clip-path:inset(50%);width:1px;height:1px;overflow:hidden}
  .user-table tbody tr {display:grid;grid-template-columns:minmax(0,1fr) auto;gap:7px 8px;align-items:center;border-top:1px solid var(--border);padding:13px 16px 5px;}
  .directory-card .user-table tbody tr>:is(td,th) {display:block;padding:0;border:0;min-width:0}
  .directory-state {grid-area:1 / 2;text-align:right!important;align-self:start}
  .member {align-items:flex-start;gap:9px}
  .directory-role {grid-column:1}
  .user-table .login-date {text-align:right;white-space:normal;font-size:12px}
  .login-date span {display:inline;margin-right:6px}
  .user-table .actions-cell {grid-column:1/-1}
  .directory-ops {justify-content:flex-start;gap:4px}
  .directory-ops .el-dropdown {margin-left:auto;}
  .directory-v2 .directory-ops button {min-height:44px;min-width:44px;padding:0 7px;font-size:14px}
  .directory-v2 .directory-ops .row-more {border:0}
}
@container directory (max-width:520px){
  .directory-types {gap:15px;}
  .directory-types button {gap:4px;font-size:13px}
  .directory-types button span {padding:0 5px}
  .admin-check {margin-left:0;font-size:13px}
  .admin-check span {display:none}
  .directory-tools {padding-inline:13px;column-gap:12px;justify-content:space-between}
  .login-date span {position:absolute;width:1px;height:1px;overflow:hidden;clip-path:inset(50%)}
  .login-date .rz-i {display:inline-block;vertical-align:-2px;margin-right:5px}
  .directory-role span {font-size:12px;gap:4px}
  .directory-foot {padding:10px 13px}
}
@container directory (max-width:351px){
  .directory-foot {flex-wrap:wrap;row-gap:4px;justify-content:center;column-gap:8px}
  .directory-foot div {gap:6px}
  .directory-types {width:100%;justify-content:space-between;gap:4px}
  .admin-check {margin-top:-6px}
  .admin-check span {display:inline}
  .user-table tbody tr {grid-template-columns:minmax(0,1fr) auto;padding-inline:12px}
  .user-table .login-date {grid-column:1/-1;text-align:left}
  .login-date span {position:static;width:auto;height:auto;clip-path:none}
  .login-date .rz-i {display:none}
  .directory-state {align-self:start}
  .directory-role {grid-column:1/-1}
}
@media(max-width:767px){
  .account-page.directory-v2 .sk-body :deep(.resource-actions) {display:grid;grid-template-columns:auto 1fr auto;gap:7px;width:100%;margin:0}
  .account-page.directory-v2 .sk-body :deep(.resource-actions .sk-btn) {min-height:44px;padding-inline:10px;gap:5px;justify-content:center;min-width:0;}
  .account-page.directory-v2 .sk-body :deep(.resource-heading .resource-head-row) {gap:10px;}
  .account-page.directory-v2 .sk-body :deep(.resource-actions button:only-child) {grid-column:1/-1;justify-self:start}
}
@media(max-width:374px){
  .account-page.directory-v2 .sk-body :deep(.resource-actions .sk-btn) {padding-inline:7px}
  .account-page.directory-v2 .sk-body :deep(.resource-actions .sk-btn .rz-i:first-child) {display:none}
}
@media(max-width:540px){
  .form-row .ipt {font-size:16px}
}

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


</style>

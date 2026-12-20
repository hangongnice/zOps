<script setup lang="ts">
import { useDelayedLoading } from '@/composables/useDelayedLoading'
import { onMounted, ref } from 'vue'
import { listRegistrationInvitations, issueRegistrationInvitation, revokeRegistrationInvitation, type RegistrationInvitation } from '@/api/registration'
import { toErrorText } from '@/api/http'
import { ElMessage } from '@/plugins/element-plus'
const rows = ref<RegistrationInvitation[]>([])
const code = ref('')
const issuedId = ref<number | null>(null)
const loading = ref(false)
const delayedLoading = useDelayedLoading(loading)
const busy = ref(false)
const error = ref('')
async function load() {
  loading.value = true; error.value = ''
  try {
    const r = await listRegistrationInvitations()
    if (r.code !== 0) throw new Error(r.message)
    rows.value = r.data
  } catch (e) { error.value = toErrorText(e, '邀请码读取失败') }
  finally { loading.value = false }
}
async function issue() {
  busy.value = true
  try {
    const r = await issueRegistrationInvitation()
    if (r.code !== 0) throw new Error(r.message)
    code.value = r.data.code
    issuedId.value = r.data.invitation.id
    await load()
  } catch (e) { ElMessage.error(toErrorText(e, '邀请码生成失败')) }
  finally { busy.value = false }
}
async function revoke(id: number) {
  busy.value = true
  try {
    const r = await revokeRegistrationInvitation(id)
    if (r.code !== 0) throw new Error(r.message)
    if (issuedId.value === id) { code.value = ''; issuedId.value = null }
    await load()
  } catch (e) { ElMessage.error(toErrorText(e, '邀请码撤销失败')) }
  finally { busy.value = false }
}
async function copy() {
  try { await navigator.clipboard.writeText(code.value); ElMessage.success('邀请码已复制') }
  catch { ElMessage.error('复制失败，请手动复制') }
}
onMounted(load)
</script>

<template>
  <section class="sk-card invitation-card">
    <div class="invitation-head"><h3>注册邀请码</h3><button class="sk-btn sk-btn-primary" :disabled="busy || loading" @click="issue">生成邀请码</button></div>
    <div v-if="code" class="new-code"><input :value="code" readonly aria-label="新邀请码，仅本次显示" /><button class="sk-btn" @click="copy">复制</button></div>
    <p v-if="error" role="alert">{{ error }} <button class="sk-btn" @click="load">重试</button></p>
    <p v-if="!loading && !error && !rows.length" class="invitation-empty">暂无邀请码</p>
    <div v-if="rows.length || loading" class="invitation-list" v-loading="delayedLoading">
      <div v-if="rows.length" class="invitation-row invitation-labels" aria-hidden="true">
        <span>邀请码</span><span>状态</span><span>注册账号</span><span>操作</span>
      </div>
      <div v-for="row in rows" :key="row.id" class="invitation-row">
        <code>{{ row.maskedCode }}</code>
        <span>{{ { ACTIVE: '未使用', USED: '已使用', REVOKED: '已撤销' }[row.status as RegistrationInvitation['status']] }}</span>
        <span class="invite-user"><span>注册账号 · </span>{{ row.usedBy || '—' }}</span>
        <button v-if="row.status === 'ACTIVE'" class="sk-btn" :disabled="busy" @click="revoke(row.id)">撤销</button>
        <span v-else class="no-action">—</span>
      </div>
      <span v-if="loading && !rows.length" role="status">正在读取邀请码…</span>
    </div>
  </section>
</template>

<style scoped>
.invitation-empty { margin: 0; padding: 12px 14px; border-radius: 10px; color: var(--text-muted); background: var(--bg-subtle); font-size: 13px; }
.invitation-card { container: invitation / inline-size; padding: 18px 20px; }
.invitation-row {
  display: grid;
  grid-template-columns: minmax(150px,1fr) 120px minmax(0,1fr) 70px;
  align-items: center;
  gap: 10px;
  padding: 12px 14px;
  border-top: 1px solid var(--border);
  overflow-wrap: anywhere;
  font-size: 13px;
}
.invitation-labels { background: var(--bg-subtle); color: var(--text-muted); font-weight: 550; }
.invitation-row button { justify-self: start; }
.invite-user span { display: none; }
@container invitation (max-width: 580px) {
  .invitation-row { grid-template-columns: minmax(0,1fr) auto; padding-inline: 0; gap: 6px 10px; }
  .invitation-labels, .no-action { display: none; }
  .invite-user { color: var(--text-muted); font-size: 12px; }
  .invite-user span { display: inline; }
  .new-code { flex-wrap: wrap; }
}
.invitation-head, .new-code { display: flex; align-items: center; gap: 12px; }
.invitation-head { justify-content: space-between; margin-bottom: 12px; }
.invitation-head h3 { margin: 0; font-size: var(--fs-base); }
.new-code { margin-bottom: 12px; }
.new-code input { width: min(320px, 100%); padding: 8px 12px; border: 1px solid var(--border); border-radius: 6px; background: var(--bg-input); color: var(--text); font: inherit; }
</style>

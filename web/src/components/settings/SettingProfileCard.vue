<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import SettingAccountEmail from './SettingAccountEmail.vue'
import { useAuthStore } from '@/stores/auth'
import { toErrorText } from '@/api/http'
import { avatarPreview } from '@/utils/avatarPreview'

const props = defineProps<{
  username: string
  form: { nickname: string }
  saving: boolean
  email: string
  loaded: boolean
  saveNickname?: () => Promise<boolean>
}>()

const emit = defineEmits<{ emailSaved: [email: string] }>()
const auth = useAuthStore()
const avatarBusy = ref(false)
const avatarMessage = ref('')
const avatarError = ref('')
const pendingAvatar = ref<Awaited<ReturnType<typeof avatarPreview>> | null>(null)
const readingAvatar = ref(false)
let previewRequest = 0
function discardPreview() {
  ++previewRequest
  pendingAvatar.value = null
  readingAvatar.value = false
  avatarError.value = avatarMessage.value = ''
}

async function changeAvatar(file: File | null) {
  if (avatarBusy.value || !props.loaded || props.username !== auth.username) return
  avatarMessage.value = ''
  avatarError.value = ''
  const owner = props.username
  avatarBusy.value = true
  try {
    if (await auth.saveAvatar(file)) {
      discardPreview()
      avatarMessage.value = file ? '头像已更新' : '已恢复默认头像'
    }
  } catch (e) {
    if (owner === auth.username) avatarError.value = toErrorText(e, '头像保存失败')
  } finally { avatarBusy.value = false }
}
async function pickAvatar(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || avatarBusy.value || !props.loaded || props.username !== auth.username) return
  discardPreview()
  const request = previewRequest
  readingAvatar.value = true
  try {
    const preview = await avatarPreview(file)
    if (request === previewRequest) pendingAvatar.value = preview
  } catch (e) {
    if (request === previewRequest) avatarError.value = toErrorText(e, '无法生成头像预览')
  } finally { if (request === previewRequest) readingAvatar.value = false }
}
watch(() => props.username, discardPreview, {flush:'sync'})
onBeforeUnmount(discardPreview)
const baseline = ref('')
let timer: ReturnType<typeof setTimeout> | null = null

const retryNickname = ref(false)
function cancelNickname() {
  if (timer) clearTimeout(timer)
  timer = null
}
watch([() => props.username, () => props.loaded], () => {
  cancelNickname()
  baseline.value = props.form.nickname.trim()
  retryNickname.value = false
}, {immediate:true})
onBeforeUnmount(cancelNickname)
function scheduleNickname() {
  cancelNickname()
  retryNickname.value = false
  timer = setTimeout(commitNickname,600)
}
async function commitNickname() {
  cancelNickname()
  if (!props.loaded || props.saving || !props.saveNickname) return
  const value = props.form.nickname.trim()
  if (value === baseline.value) return
  const username = props.username
  const ok = await props.saveNickname()
  if (username !== props.username) return
  if (ok) baseline.value = value
  retryNickname.value = !ok
}
</script>

<template>
  <section data-settings-category="account" class="sk-card setting-card">
    <div class="card-head">
      <h3>个人资料</h3>
      <button v-if="retryNickname" class="link-btn" :disabled="saving" @click="commitNickname">重试保存昵称</button>
        <span v-else class="auto-save-hint">{{ saving ? '保存中…' : '修改后自动保存' }}</span>
    </div>
    <div class="profile-avatar">
      <span class="profile-avatar-picture" aria-label="当前头像">
        <img v-if="pendingAvatar" :src="pendingAvatar.image" alt="头像预览" width="56" height="56" />
        <img v-else-if="auth.avatar" :src="auth.avatar" alt="自定义头像" width="56" height="56" />
        <b v-else aria-hidden="true">{{ Array.from(form.nickname.trim() || username || '用')[0]?.toUpperCase() }}</b>
      </span>
      <div class="avatar-editor" :aria-busy="avatarBusy">
        <div class="avatar-actions">
          <input id="profile-avatar-file" type="file" name="avatar" accept="image/png,image/jpeg" class="avatar-file" aria-describedby="profile-avatar-formats"
            :disabled="avatarBusy || !loaded" @change="pickAvatar" />
          <label for="profile-avatar-file" class="sk-btn sk-btn-ghost">{{ pendingAvatar ? '重新选图' : auth.avatar ? '更换头像' : '上传头像' }}</label>
          <template v-if="pendingAvatar">
            <button type="button" class="sk-btn sk-btn-primary" :disabled="avatarBusy" @click="changeAvatar(pendingAvatar.file)">保存头像</button>
            <button type="button" class="sk-btn" :disabled="avatarBusy" @click="discardPreview">取消</button>
          </template>
          <button v-else-if="auth.avatar && !readingAvatar" type="button" class="sk-btn" :disabled="avatarBusy || !loaded" @click="changeAvatar(null)">恢复默认头像</button>
        </div>
        <small id="profile-avatar-formats">JPG、PNG · 最多 2 MiB · 最长边 4096 像素</small>
        <span v-if="avatarError || auth.avatarReadError" role="alert">{{ avatarError || auth.avatarReadError }}
          <button v-if="auth.avatarReadError && !avatarError" type="button" class="link-btn" @click="auth.loadAvatar()">重试读取</button>
        </span>
        <span role="status">{{ readingAvatar ? '正在生成预览…' : avatarBusy ? '保存中…' : avatarMessage }}</span>
      </div>
    </div>
    <div class="row">
      <label for="settingview-field-1">账号</label>
      <input id="settingview-field-1" class="ipt" :value="username" disabled />
    </div>
    <div class="row">
      <label for="settingview-field-2">昵称</label>
      <input id="settingview-field-2" v-model="form.nickname" @input="scheduleNickname" :disabled="!loaded || saving" class="ipt" maxlength="64" placeholder="界面显示名称" />
    </div>
    <SettingAccountEmail :email="email" :loaded="loaded" @saved="emit('emailSaved', $event)" />
  </section>
</template>

<style scoped>
.auto-save-hint {
  margin: 0;
  padding: 2px 10px;
  border-radius: 999px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--text-muted);
  font-size: var(--fs-2xs);
  white-space: nowrap;
}
.profile-avatar { display:flex; align-items:center; flex-wrap:wrap; gap:12px 16px; padding:14px 16px; margin-bottom:18px; border-radius:var(--r-md); background:var(--bg-subtle); border:1px solid var(--border); }
.profile-avatar-picture { display:grid; flex:none; place-items:center; width:56px; height:56px; border-radius:50%; overflow:hidden; background:var(--accent-soft); border:2px solid var(--bg-card); box-shadow:0 2px 8px rgb(0 0 0 / 0.08); color:var(--accent); font-size:22px; }
.profile-avatar-picture img { display:block; width:100%; height:100%; object-fit:cover; }
.avatar-editor { display:grid; gap:6px; min-inline-size:0; }
.avatar-actions { position:relative; display:flex; gap:8px; align-items:center; flex-wrap:wrap; }
.avatar-editor small,.avatar-editor [role=status] { color:var(--text-muted); font-size:var(--fs-xs); }
.avatar-editor [role=status]:empty { display:none; }
.avatar-editor [role=alert] { color:var(--danger-text,var(--danger)); }
.avatar-file { position:absolute; inline-size:1px; block-size:1px; clip-path:inset(50%); overflow:hidden; }
.avatar-file:focus-visible + label { outline:2px solid var(--accent); outline-offset:2px; }
.avatar-file:disabled + label { opacity:.55; cursor:default; }
</style>

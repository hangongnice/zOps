<script setup lang="ts">
import { ref } from 'vue'
import { changeOwnEmail } from '@/api/user'
import { toErrorText } from '@/api/http'
import { ElMessage } from '@/plugins/element-plus'

const props = defineProps<{ email: string; loaded: boolean }>()
const emit = defineEmits<{ saved: [email: string] }>()
const visible = ref(false)
const emailDraft = ref('')
const password = ref('')
const saving = ref(false)
const error = ref('')

function open() {
  emailDraft.value = props.email
  password.value = ''
  error.value = ''
  visible.value = true
}

async function save() {
  if (saving.value || !props.loaded) return
  const email = emailDraft.value.trim()
  if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email)) {
    error.value = '请输入有效的邮箱地址'
    return
  }
  if (!password.value) {
    error.value = '请输入当前密码'
    return
  }
  saving.value = true
  error.value = ''
  try {
    const r = await changeOwnEmail(email, password.value)
    if (r.code !== 0) {
      error.value = r.message || '修改邮箱失败'
      return
    }
    emit('saved', r.data.email || '')
    password.value = ''
    visible.value = false
    ElMessage.success('账号邮箱已修改')
  } catch (e) {
    error.value = toErrorText(e, '修改邮箱失败')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="row">
    <label>账号邮箱</label>
    <div class="account-email-value">
      <span>{{ loaded ? (email || '未绑定') : '加载中…' }}</span>
      <el-button :disabled="!loaded" @click="open">{{ email ? '修改邮箱' : '绑定邮箱' }}</el-button>
    </div>
  </div>
  <el-dialog
    v-model="visible"
    :title="email ? '修改账号邮箱' : '绑定账号邮箱'"
    width="480px"
    append-to-body
    :close-on-click-modal="false"
    :close-on-press-escape="!saving"
    :show-close="!saving"
    @closed="password = ''"
  >
    <form id="account-email-form" class="account-email-form" @submit.prevent="save">
      <input v-model="emailDraft" type="email" aria-label="新邮箱地址" placeholder="新邮箱地址" maxlength="120" autocomplete="email" required :disabled="saving" />
      <input v-model="password" type="password" aria-label="当前密码" placeholder="当前密码" maxlength="64" autocomplete="current-password" required :disabled="saving" />
      <p v-if="error" class="email-error" role="alert">{{ error }}</p>
    </form>
    <template #footer>
      <el-button :disabled="saving" @click="visible = false">取消</el-button>
      <el-button type="primary" native-type="submit" form="account-email-form" :loading="saving">保存</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.account-email-value { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; min-height: 32px; }
.account-email-value span { overflow-wrap: anywhere; }
.account-email-form { display: flex; flex-direction: column; gap: 16px; }
.account-email-form input { box-sizing: border-box; width: 100%; height: 32px; padding: 0 10px; border: 1px solid var(--border-strong); border-radius: 4px; background: var(--bg-input); color: var(--text); font: inherit; }
.account-email-form input:focus { outline: 2px solid var(--accent); outline-offset: 1px; }
.email-error { margin: 0; color: var(--danger); }
</style>

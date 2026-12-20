<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { applyRegistrationTeam } from '@/api/registration'
import { useTeamOnboarding } from '@/composables/useTeamOnboarding'
import { toErrorText } from '@/api/http'
import { ElMessage } from '@/plugins/element-plus'
import { logoutApi } from '@/api/auth'
import { useAuthStore } from '@/stores/auth'
import { useHostStore } from '@/stores/host'
import { useRouter } from 'vue-router'
const auth = useAuthStore()
const hosts = useHostStore()
const router = useRouter()
const { state, error: readError, loading, load, submitted } = useTeamOnboarding()
const open = computed(() => !!state.value?.required || (!state.value && !!readError.value))
const teams = computed(() => state.value?.teams ?? [])
const selected = ref<number | null>(null)
const submitting = ref(false)
const error = ref('')
const loggingOut = ref(false)
const busy = computed(() => submitting.value || loading.value || loggingOut.value)
watch(state, () => {
  error.value = ''
  if (!teams.value.some(team => team.id === selected.value)) selected.value = null
})
async function submit() {
  const team = teams.value.find(t => t.id === selected.value)
  if (!team || busy.value || readError.value) return
  submitting.value = true; error.value = ''
  try {
    const r = await applyRegistrationTeam(team.id)
    if (r.code !== 0) throw new Error(r.message)
    submitted(team.name)
    ElMessage.success('申请已提交，等待组长审核')
  } catch (e) { error.value = toErrorText(e, '入组申请提交失败') }
  finally { submitting.value = false }
}
async function logout() {
  if (busy.value) return
  loggingOut.value = true
  try {
    const r = await logoutApi()
    if (r.code !== 0) throw new Error(r.message || '退出失败')
  } catch (e) {
    error.value = toErrorText(e, '无法完成服务端退出，请检查网络后重试')
    loggingOut.value = false
    return
  }
  auth.clear()
  hosts.clear()
  await router.replace('/login')
}
onMounted(() => { if (!state.value) void load() })
</script>

<template>
  <el-dialog :model-value="open" title="选择所属运维组" width="min(480px, 94vw)" align-center append-to-body :show-close="false" :close-on-click-modal="false" :close-on-press-escape="false">
    <div class="onboard-body">
      <div class="onboard-intro">
        <span class="onboard-badge">团队版入组引导</span>
        <p>注册邀请码只用于创建账号。请与组长确认组名，提交申请后，在「快速上手」查看审核进度。</p>
      </div>

      <ol class="onboard-steps" aria-label="入组流程">
        <li class="is-on" aria-current="step"><b>1</b>选择组别</li>
        <li><b>2</b>组长审核</li>
        <li><b>3</b>开始协作</li>
      </ol>

      <p v-if="error || readError" class="onboard-err" role="alert">{{ error || readError }}</p>

      <div v-if="teams.length" class="onboard-field">
        <label class="onboard-label" for="onboard-team">目标运维组</label>
        <el-select id="onboard-team" v-model="selected" filterable aria-label="选择运维组" placeholder="搜索或选择运维组" :disabled="busy || !!readError" style="width: 100%">
          <el-option v-for="team in teams" :key="team.id" :label="team.name" :value="team.id" />
        </el-select>
        <small>一次只能提交一份申请。审核通过后，你将以组员身份访问该组的共享主机。</small>
      </div>
      <div v-else-if="!busy && !error && !readError" class="onboard-empty">
        <strong>暂无可申请的组别</strong>
        <p>请联系平台管理员先创建运维组，创建完成后点击「刷新」重试。</p>
      </div>
    </div>

    <template #footer>
      <div class="onboard-footer">
        <el-button :disabled="busy" @click="logout">退出登录</el-button>
        <div class="onboard-footer-right">
          <el-button :disabled="busy" :loading="loading" @click="error = ''; load()">刷新</el-button>
          <el-button type="primary" :disabled="!selected || busy || !!readError" :loading="submitting" @click="submit">申请加入</el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.onboard-body {
  display: grid;
  gap: 14px;
}
.onboard-intro {
  padding: 12px 14px;
  border-radius: 10px;
  background: color-mix(in srgb, var(--accent-soft) 60%, var(--bg-card));
  border: 1px solid var(--accent-border);
}
.onboard-badge {
  display: inline-block;
  margin-bottom: 6px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--bg-card);
  border: 1px solid var(--accent-border);
  color: var(--accent);
  font-size: 11.5px;
  font-weight: 600;
}
.onboard-intro p {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--text-muted);
}
.onboard-steps {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  list-style: none;
  margin: 0;
  padding: 0;
}
.onboard-steps li {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 7px 8px;
  border-radius: 8px;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--text-muted);
  font-size: 12.5px;
  font-weight: 500;
}
.onboard-steps li b {
  display: grid;
  place-items: center;
  width: 18px;
  height: 18px;
  border-radius: 50%;
  background: var(--border);
  color: var(--text-muted);
  font-size: 11px;
}
.onboard-steps li.is-on {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
  font-weight: 600;
}
.onboard-steps li.is-on b {
  background: var(--accent);
  color: #fff;
}
.onboard-field small {
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.55;
}
.onboard-err {
  margin: 0;
  padding: 9px 12px;
  border-left: 3px solid var(--danger);
  border-radius: 6px;
  background: var(--danger-soft);
  color: var(--danger);
  font-size: 13px;
}
.onboard-field {
  display: grid;
  gap: 6px;
}
.onboard-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--text);
}
.onboard-empty {
  padding: 14px;
  border-radius: 9px;
  border: 1px dashed var(--border-strong);
  background: var(--bg-subtle);
  text-align: center;
}
.onboard-empty strong {
  display: block;
  font-size: 13.5px;
  color: var(--text);
}
.onboard-empty p {
  margin: 5px 0 0;
  font-size: 12.5px;
  color: var(--text-muted);
  line-height: 1.55;
}
.onboard-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
}
.onboard-footer-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>

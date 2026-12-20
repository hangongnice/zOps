<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { getDeploymentMode, type DeploymentMode } from '@/api/system'
import { getTeamPortal, saveTeamPortal, type TeamPortalSetting } from '@/api/setting'
import { useEdition } from '@/composables/useEdition'

const props = defineProps<{ canManageTeamPortal?: boolean }>()
const { personal, setPlatformMode } = useEdition()
const mode = ref<DeploymentMode>()
const displayMode = computed<DeploymentMode | undefined>(() => {
  if (!mode.value) return undefined
  return personal.value ? 'personal' : mode.value
})
const manageTeamPortal = computed(() => props.canManageTeamPortal && mode.value === 'personal')
const teamPortal = ref<TeamPortalSetting>()
const draft = ref({ enabled: false, url: '' })
const saving = ref(false)
const checking = ref(false)
async function recheck() {
  if (checking.value || saving.value || !manageTeamPortal.value) return
  checking.value = true
  try {
    const r = await getTeamPortal()
    if (r.code !== 0) throw new Error(r.message)
    teamPortal.value = r.data
  } catch (e) { ElMessage.error(toErrorText(e, '读取团队版入口失败')) }
  finally { checking.value = false }
}
onMounted(async () => {
  try {
    const r = await getDeploymentMode()
    if (r.code !== 0) throw new Error(r.message)
    mode.value = r.data.mode || 'enterprise'
    setPlatformMode(mode.value)
  } catch (e) { ElMessage.error(toErrorText(e, '读取运行模式失败')) }
})

watch(manageTeamPortal, async (allowed) => {
  if (!allowed) return
  try {
    const r = await getTeamPortal()
    if (r.code !== 0) throw new Error(r.message)
    teamPortal.value = r.data
    draft.value = { enabled: r.data.enabled, url: r.data.url }
  } catch (e) { ElMessage.error(toErrorText(e, '读取团队版入口失败')) }
})

async function save() {
  if (!teamPortal.value || saving.value || checking.value) return
  saving.value = true
  try {
    const r = await saveTeamPortal(draft.value)
    if (r.code !== 0) throw new Error(r.message)
    teamPortal.value = r.data
    draft.value = { enabled: r.data.enabled, url: r.data.url }
    ElMessage.success('团队版入口设置已保存')
  } catch (e) { ElMessage.error(toErrorText(e, '保存团队版入口失败')) }
  finally { saving.value = false }
}
</script>

<template>
  <section v-if="displayMode" class="sk-card mode-card">
    <h2>运行模式</h2>
    <span class="mode-chip" :class="displayMode">{{ displayMode === 'personal' ? '个人版' : '团队版' }}</span>
  </section>
  <form v-if="manageTeamPortal && teamPortal" class="sk-card team-portal" aria-label="团队版登录入口" @submit.prevent="save">
    <label class="portal-toggle">
      <span>启用团队版登录入口</span>
      <input v-model="draft.enabled" name="enabled" type="checkbox" role="switch" :disabled="saving" />
    </label>
    <div class="portal-address">
      <label for="team-portal-url">团队版地址（选填）</label>
      <input id="team-portal-url" v-model.trim="draft.url" name="url" type="url" class="ipt"
         :placeholder="teamPortal.desktopTeam ? '留空使用本机团队版，外部站点请填 HTTPS 地址' : 'https://team.example.com'" :disabled="saving" maxlength="512" autocapitalize="none" spellcheck="false" />
    </div>
    <p class="portal-copy">控制个人版登录页上的团队版入口。团队版使用独立的账号、数据和注册设置。</p>
    <section v-if="draft.enabled && !draft.url && teamPortal.desktopTeam" class="portal-info">
      <div class="portal-info-head">
        <strong>本机团队版</strong>
        <span v-if="teamPortal.desktopTeam.phase === 'setup'">等待初始化</span>
        <span v-else-if="teamPortal.desktopTeam.phase === 'offline'">服务未连接</span>
        <span v-else>服务已就绪</span>
      </div>
      <p v-if="teamPortal.desktopTeam.phase === 'offline'">双击项目中的“启动团队版.cmd”后，点击重新检测。</p>
      <p v-else-if="teamPortal.desktopTeam.phase === 'setup'">首次使用需创建团队版管理员。请在“启动团队版.cmd”的窗口中查看部署安全口令。</p>
      <p v-else>{{teamPortal.desktopTeam.registrationEnabled ? '自助注册已开放，创建成员账号需邀请码。' : '自助注册未开放，已有团队账号可直接登录。'}}</p>
      <div class="portal-links">
        <a v-if="teamPortal.enabled && !teamPortal.url && teamPortal.desktopTeam.url" :href="teamPortal.desktopTeam.url" target="_blank" rel="noopener noreferrer">
          {{ teamPortal.desktopTeam.phase === 'setup' ? '初始化团队版' : '进入团队版' }} ↗
        </a>
        <button type="button" class="link-btn" :disabled="checking || saving" @click="recheck">{{checking ? '检测中…' : '重新检测'}}</button>
      </div>
    </section>
    <p v-if="draft.enabled && !draft.url && !teamPortal.fallbackConfigured" class="portal-status" role="status">
      {{ teamPortal.enabled && !teamPortal.url ? '开关已开启，登录入口待配置地址' : '登录入口待配置地址' }}
    </p>
    <button class="sk-btn sk-btn-primary" type="submit" :disabled="saving || checking">
      {{ saving ? '保存中…' : '保存' }}
    </button>
  </form>
</template>

<style scoped>
.mode-card { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 16px 20px; }
h2 { margin: 0; font-size: var(--fs-base); color: var(--text); }
.mode-chip { padding: 3px 12px; border-radius: 999px; background: var(--accent-soft); color: var(--accent); font-size: var(--fs-sm); }
.mode-chip.enterprise { background: var(--success-soft); color: var(--success); }
.team-portal { display: grid; gap: 12px; padding: 16px 20px; margin-top: 12px; }
.portal-toggle { display: flex; justify-content: space-between; align-items: center; min-height: 44px; cursor: pointer; }
.portal-toggle input { accent-color: var(--accent); width: 18px; height: 18px; }
.portal-address { display: grid; gap: 6px; }
.portal-status { margin: 0; color: var(--text-muted); }
.team-portal .sk-btn { justify-self: end; min-height: 44px; }
.portal-copy,.portal-info p{margin:0;color:var(--text-muted);font-size:13px;line-height:1.65}
.portal-info{display:grid;gap:8px;border:1px solid var(--border);background:var(--bg-subtle);padding:15px 17px;border-radius:12px}
.portal-info-head,.portal-links{display:flex;align-items:center;gap:12px;flex-wrap:wrap}
.portal-info-head strong{font-size:14px;color:var(--text)}
.portal-info-head span{font-size:12px;padding:3px 8px;border-radius:7px;color:var(--accent);background:var(--accent-soft)}
.portal-links :is(a,button){font-size:13px;color:var(--accent);text-decoration:none;min-height:28px;display:inline-flex;align-items:center}
.portal-links :is(a,button):hover{text-decoration:underline}
</style>

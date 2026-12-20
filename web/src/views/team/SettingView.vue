<script setup lang="ts">
import '@/styles/pages/settings.css'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { toErrorText } from '@/api/http'
import { getFullSetting, getMySetting, updateSetting, type ApprovalModeOption, type PlatformCapabilities } from '@/api/setting'
import { ElMessage } from '@/plugins/element-plus'
import { useDraftGuard } from '@/composables/useDraftGuard'
import { useAuthStore } from '@/stores/auth'
import { useSettingsProfile } from '@/composables/useSettingsProfile'
import { useSettingsPassword } from '@/composables/useSettingsPassword'
import { useSettingsBrand } from '@/composables/useSettingsBrand'
import { useSettingsMail } from '@/composables/useSettingsMail'
import { useSettingsLlm } from '@/composables/useSettingsLlm'
import type { SettingsDraftKey } from '@/composables/settingsDraftKeys'
import SettingAppearanceCard from '@/components/settings/SettingAppearanceCard.vue'
import SettingProfileCard from '@/components/settings/SettingProfileCard.vue'
import SettingPasswordCard from '@/components/settings/SettingPasswordCard.vue'
import SettingBrandCard from '@/components/settings/SettingBrandCard.vue'
import SettingEntranceCard from '@/components/settings/SettingEntranceCard.vue'
import SettingRegistrationCard from '@/components/settings/SettingRegistrationCard.vue'
import SettingDeploymentModeCard from '@/components/settings/SettingDeploymentModeCard.vue'
import SettingMailCard from '@/components/settings/SettingMailCard.vue'
import SettingMyMailCard from '@/components/settings/SettingMyMailCard.vue'
import SettingGlobalApprovalCard from '@/components/settings/SettingGlobalApprovalCard.vue'
import SettingTeamCard from '@/components/settings/SettingTeamCard.vue'
import RIcon from '@/ridge/RIcon.vue'
import PageHeader from '@/components/layout/PageHeader.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import { setWelcomeHidden, useWelcomeHidden } from '@/utils/welcomePreference'
import { useEdition } from '@/composables/useEdition'

const loading = ref(false)
const loaded = ref(false)
const isAdmin = ref(false)
const { personal } = useEdition()
type SettingsScope = 'personal' | 'platform'
const settingsScope = ref<SettingsScope>('personal')
const settingsCategory = ref('account')
const globalApprovalMode = ref('default')
const globalApprovalModes = ref<ApprovalModeOption[]>([])
const canWriteShared = ref(false)
const platformCapabilities = ref<PlatformCapabilities | null>(null)
const capabilitiesLoading = ref(true)
const capabilitiesError = ref('')
const mailReady = computed(() => platformCapabilities.value ? platformCapabilities.value.mailEnabled && platformCapabilities.value.mailConfigured : null)
const mailPending = computed(() => capabilitiesLoading.value)
const canEditGuard = computed(() => personal.value ? canWriteShared.value : isAdmin.value && loaded.value)
const guardPageVisible = computed(() => showSettingsCategory(personal.value ? 'shared-safety' : 'execution'))
const canManagePanel = computed(() => isAdmin.value || (personal.value && canWriteShared.value))
const sharedError = ref('')
const sharedLoading = ref(false)
const sharedSaving = ref(false)
const sharedRules = reactive({ guardAsk: '', guardAllow: '', guardDeny: '' })
const categoryIcons: Record<string, string> = {
  account: 'user-round', mode:'layers', system: 'monitor-cog', 'shared-safety':'shield-check',
  execution: 'shield-check', team: 'users-round',
  mail: 'mail', notifications: 'bell', appearance: 'sun',
}
const subtitles: Record<string, string> = {
  account:'管理个人资料、绑定邮箱和登录密码。',mode:'查看本机部署版本和工作空间模式。',
  system:'自定义平台标识，设置新账号的注册条件。','shared-safety':'管理默认审批策略、安全入口和共享命令护栏。',
  execution:'管理默认审批策略、安全入口和共享命令护栏。',team:'查看所属团队，设置新增共享主机时默认选中的团队。',
  mail:'配置平台发信服务，检查邮件发送状态。',notifications:'管理个人通知与收件方式。',appearance:'选择工作台的主题和显示偏好。',
}
const ruleTypes = [
  { key:'guardAsk', name:'必须确认', note:'执行前需要人工审批', icon:'circle-pause', tone:'ask', hint:'systemctl restart\ndocker rm' },
  { key:'guardAllow', name:'预先放行', note:'匹配后允许直接执行', icon:'circle-check', tone:'allow', hint:'docker ps\ndf -h' },
  { key:'guardDeny', name:'永不执行', note:'匹配后强制拦截', icon:'shield-alert', tone:'deny', hint:'rm -rf /\nmkfs' },
] as const
const savedRules = ref({ ...sharedRules })
const edited = computed(() => ruleTypes.some(r => savedRules.value[r.key] !== sharedRules[r.key]))
const countRules = (raw:string) => raw.split(/\r?\n/).filter(line=>line.trim()).length
const personalScopeCategories = [
  { id: 'account', label: '账号安全' },
  { id: 'notifications', label: '通知偏好' },
  { id: 'appearance', label: '外观设置' },
]
const platformScopeCategories = computed(() => [
  ...(canManagePanel.value ? [{ id: 'system', label: '品牌与注册' }] : []),
  ...(isAdmin.value ? [{ id: 'execution', label: '执行与插件' }] : []),
  ...(isAdmin.value ? [{ id: 'mail', label: '邮件服务' }] : []),
  { id: 'team', label: '团队设置' },
  ...(isAdmin.value ? [{ id: 'mode', label: '运行模式' }] : []),
])
const settingsCategories = computed(() => {
  if (personal.value) {
    return [
      { id: 'account', label: '账号安全' },
      { id: 'mode', label: '运行模式' },
      ...(canManagePanel.value ? [{ id: 'system', label: '品牌与注册' }] : []),
      ...(canWriteShared.value || sharedError.value ? [{ id: 'shared-safety', label: '共享安全' }] : []),
      ...(canManagePanel.value ? [{ id: 'mail', label: '邮件服务' }] : []),
      { id: 'notifications', label: '通知偏好' },
      { id: 'appearance', label: '外观设置' },
    ]
  }
  return settingsScope.value === 'platform' ? platformScopeCategories.value : personalScopeCategories
})
const pageTitle = computed(() => {
  if (loading.value) return '设置'
  if (personal.value) return isAdmin.value ? '面板设置' : '账号设置'
  if (settingsScope.value === 'platform') return isAdmin.value ? '面板设置' : '团队设置'
  return '账号设置'
})
function showSettingsCategory(category: string) {
  return settingsCategory.value === category && settingsCategories.value.some((c) => c.id === category)
}

const route = useRoute()
const router = useRouter()

function selectSettingsScope(scope: SettingsScope) {
  if (personal.value) return
  settingsScope.value = scope
  const valid = scope === 'platform' ? platformScopeCategories.value : personalScopeCategories
  if (!valid.some((c) => c.id === settingsCategory.value)) {
    settingsCategory.value = valid[0]?.id || 'account'
  }
  if (route.query.section === 'account' || route.query.section === 'appearance' || route.query.section === 'platform' || route.query.section === 'execution' || route.query.section === 'mail') {
    router.replace({ query: { ...route.query, section: undefined } })
  }
}

watch(() => route.query.section, section => {
  if (route.name !== 'settings') return
  if (section === 'mail' && (personal.value || isAdmin.value)) {
    if (!personal.value) settingsScope.value = 'platform'
    settingsCategory.value = section
    return
  }
  if (section === 'account' || section === 'appearance') {
    settingsScope.value = 'personal'
    settingsCategory.value = section
    return
  }
  if (section === 'execution' && (personal.value || isAdmin.value)) {
    if (!personal.value) settingsScope.value = 'platform'
    settingsCategory.value = personal.value ? 'shared-safety' : 'execution'
    return
  }
  if (section === 'platform' && !personal.value) {
    settingsScope.value = 'platform'
    const valid = platformScopeCategories.value
    if (!valid.some((c) => c.id === settingsCategory.value)) {
      settingsCategory.value = valid[0]?.id || 'team'
    }
  }
}, { immediate: true })

function selectSettingsCategory(category: string) {
  settingsCategory.value = category
  if (route.query.section === 'account' || route.query.section === 'appearance' || route.query.section === 'platform' || route.query.section === 'execution' || route.query.section === 'mail') {
    router.replace({ query: { ...route.query, section: undefined } })
  }
}

const auth = useAuthStore()
const welcomeIsHidden = useWelcomeHidden(() => auth.username)
function restoreWelcome() {
  if (setWelcomeHidden(false)) ElMessage.success('已恢复快速上手入口及自动显示')
  else ElMessage.error('设置未保存，请确认浏览器允许保存本地数据后重试。')
}

// 草稿守卫在子状态装配之后创建；先留一个可替换的出口，加载/保存时再真正写入基线
let notifySaved: (key: SettingsDraftKey) => void = () => {}
const notify = (key: SettingsDraftKey) => notifySaved(key)

const profile = useSettingsProfile(notify)
const canManageMail = computed(() => !!profile.me && (personal.value ? canWriteShared.value : isAdmin.value))
const password = useSettingsPassword()
const brand = useSettingsBrand(() => canManagePanel.value, () => loaded.value, notify)
const mail = useSettingsMail(notify, () => !personal.value)
const llm = useSettingsLlm(notify)

function accountEmailSaved(email: string) {
  if (profile.me) profile.me.email = email
  mail.myMail.defaultAddress = email
}

const { markSaved, markAllSaved } = useDraftGuard<SettingsDraftKey | 'sharedSafety'>({
  profile: profile.snapshot,
  system: brand.snapshot,
  model: llm.snapshot,
  mail: mail.adminSnapshot,
  myMail: mail.mySnapshot,
  password: password.snapshot,
  // 子专家已搬到「模型设置」，这里的草稿守卫不再需要它
  sub: () => ({}),
  search: () => llm.myWebSearchKey,
  sharedSafety: () => ({ ...sharedRules }),
}, () => auth.loggedIn)
notifySaved = markSaved

async function load() {
  loading.value = true
  loaded.value = false
  try {
    isAdmin.value = await profile.loadMe()
    if (!personal.value) {
      const section = route.query.section
      if (section === 'mail' && (personal.value || isAdmin.value)) {
        settingsScope.value = 'platform'
        settingsCategory.value = section
      } else if (section === 'account' || section === 'appearance') {
        settingsScope.value = 'personal'
        settingsCategory.value = section
      } else if (section === 'execution' && isAdmin.value) {
        settingsScope.value = 'platform'
        settingsCategory.value = 'execution'
      } else if (section === 'platform' || isAdmin.value) {
        settingsScope.value = 'platform'
        const valid = platformScopeCategories.value
        if (!valid.some((c) => c.id === settingsCategory.value)) {
          settingsCategory.value = valid[0]?.id || 'team'
        }
      } else {
        settingsScope.value = 'personal'
        if (!personalScopeCategories.some((c) => c.id === settingsCategory.value)) {
          settingsCategory.value = 'account'
        }
      }
    }

    // 「我的 AI 模型」只给普通用户；管理员不使用 AI
    if (!isAdmin.value) {
      loaded.value = true
      return
    }

    const r = await getFullSetting()
    if (r.code === 0) {
      brand.load(r.data)
      sharedRules.guardAsk = r.data.guardAsk || ''
      sharedRules.guardAllow = r.data.guardAllow || ''
      sharedRules.guardDeny = r.data.guardDeny || ''
      savedRules.value = { ...sharedRules }
      globalApprovalMode.value = r.data['agent.approval_mode'] || 'default'
      globalApprovalModes.value = r.data.approvalModes || []
      loaded.value = true
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '加载设置失败'))
  } finally {
    loading.value = false
  }
}

async function loadPlatformCapabilities() {
  capabilitiesLoading.value = true
  capabilitiesError.value = ''
  platformCapabilities.value = null
  try {
    const result = await getMySetting()
    if (result.code !== 0 || !result.data) throw new Error(result.message || '读取平台能力失败')
    platformCapabilities.value = result.data.platformCapabilities ?? null
    if (!platformCapabilities.value) capabilitiesError.value = '当前服务端未提供能力状态，请更新服务端后重试。'
    return result
  } catch (error) {
    capabilitiesError.value = toErrorText(error, '读取平台能力失败，请重试')
    return null
  } finally { capabilitiesLoading.value = false }
}

function openMailSettings() {
  if (!canManageMail.value) return
  if (!personal.value) settingsScope.value = 'platform'
  settingsCategory.value = 'mail'
  void router.replace({ name: 'settings', query: { ...route.query, section: 'mail' } })
}
watch(() => mail.mailSaving, (saving, previous) => {
  if (previous && !saving) void loadPlatformCapabilities()
})

async function loadSharedSafety() {
  if (!personal.value || sharedLoading.value) return
  sharedLoading.value = true
  sharedError.value = ''
  canWriteShared.value = false
  try {
    const capability = await loadPlatformCapabilities()
    if (!capability) throw new Error(capabilitiesError.value || '读取共享设置权限失败')
    if (capability.data.canWriteSharedSettings !== true) {
      if (settingsCategory.value === 'shared-safety') settingsCategory.value = 'account'
      return
    }
    const settings = await getFullSetting()
    if (settings.code !== 0 || !settings.data) throw new Error(settings.message || '读取共享设置失败')
    brand.load(settings.data, true)
    globalApprovalMode.value = settings.data['agent.approval_mode'] || 'default'
    globalApprovalModes.value = settings.data.approvalModes || []
    sharedRules.guardAsk = settings.data.guardAsk || ''
    sharedRules.guardAllow = settings.data.guardAllow || ''
    sharedRules.guardDeny = settings.data.guardDeny || ''
    canWriteShared.value = true
    savedRules.value = { ...sharedRules }
    markSaved('sharedSafety')
  } catch (error) {
    sharedError.value = toErrorText(error, '读取共享设置失败，请重试')
  } finally { sharedLoading.value = false }
}

async function saveSharedRules() {
  if (!canEditGuard.value || sharedSaving.value) return
  sharedSaving.value = true
  try {
    const result = await updateSetting({ ...sharedRules })
    if (result.code !== 0) throw new Error(result.message || '保存失败')
    savedRules.value = { ...sharedRules }
    markSaved('sharedSafety')
    ElMessage.success('共享护栏已保存')
  } catch (error) { ElMessage.error(toErrorText(error, '共享护栏保存失败')) }
  finally { sharedSaving.value = false }
}

onMounted(async () => {
  await load()
  if (personal.value) await loadSharedSafety()
  else await loadPlatformCapabilities()
  await mail.loadMyMail()
  // 个人版账号可管理本机 SMTP；团队版仅平台管理员可以配置。
  if (canManageMail.value) {
    await mail.loadMail()
  }
  // 所有数据都填好之后，把「现在的状态」记成基线。
  // 不这样做的话，setup 时记下的是空表单，数据一加载就变成「有未保存修改」，
  // 用户什么都没动，一离开设置页就弹提示。
  markAllSaved()
})
</script>

<template>
  <div class="sk-page settings-workspace" :class="{ 'guard-layout': guardPageVisible }">
    <PageHeader :title="personal ? '系统设置' : guardPageVisible ? '系统与安全设置' : pageTitle">
      <template #meta>{{ subtitles[settingsCategory] }}</template>
      <template v-if="!personal" #actions>
        <div class="settings-scope-switch" role="tablist" aria-label="设置分区" :data-scope="settingsScope">
          <button
            type="button"
            role="tab"
            class="scope-pill"
            :class="{ active: settingsScope === 'personal' }"
            :aria-selected="settingsScope === 'personal'"
            data-settings-scope="personal"
            @click="selectSettingsScope('personal')"
          >
            个人账号设置
          </button>
          <button
            type="button"
            role="tab"
            class="scope-pill"
            :class="{ active: settingsScope === 'platform' }"
            :aria-selected="settingsScope === 'platform'"
            data-settings-scope="platform"
            @click="selectSettingsScope('platform')"
          >
            {{ isAdmin ? '团队与平台设置' : '团队设置' }}
          </button>
        </div>
      </template>
      <template #tabs>
        <label class="settings-compact">
          <RIcon :name="categoryIcons[settingsCategory] || 'settings-2'" :size="17"/>
          <span>设置分类</span>
          <select aria-label="设置分类" :value="settingsCategory" @change="selectSettingsCategory(($event.target as HTMLSelectElement).value)">
            <option v-for="c in settingsCategories" :key="c.id" :value="c.id">{{c.label}}</option>
          </select>
        </label>
        <ModuleTabs vertical
          :model-value="settingsCategory"
          @update:model-value="selectSettingsCategory"
          :tabs="settingsCategories.map((c) => ({ key: c.id, label: c.label }))"
          aria-label="设置分类"
        >
          <template #icon="{tab}"><RIcon :name="categoryIcons[tab.key]" :size="16"/></template>
        </ModuleTabs>
      </template>
    </PageHeader>

    <div class="sk-body settings-content">
      <div v-show="showSettingsCategory('account')" class="settings-two-col">
        <PanelCard>
          <div class="settings-panels">
            <button v-if="welcomeIsHidden" type="button" class="sk-btn sk-btn-quiet" @click="restoreWelcome">恢复快速上手入口</button>
            <SettingProfileCard
              :username="profile.me?.username || auth.username"
              :form="profile.profileForm"
              :saving="profile.profileSaving"
              :email="profile.me?.email || ''"
              :loaded="!!profile.me"
              :save-nickname="profile.saveProfile"
              @email-saved="accountEmailSaved"
            />
          </div>
        </PanelCard>

        <PanelCard>
          <div class="settings-panels">
            <SettingPasswordCard
              :form="password.passwordForm"
              :saving="password.passwordSaving"
              @save="password.savePassword"
            />
          </div>
        </PanelCard>
      </div>

      <div v-show="showSettingsCategory('mode')" class="settings-narrow">
        <PanelCard>
          <div class="settings-panels">
            <SettingDeploymentModeCard :can-manage-team-portal="canWriteShared" />
          </div>
        </PanelCard>
      </div>

      <div v-if="!personal" v-show="showSettingsCategory('team')" class="settings-narrow">
        <PanelCard>
          <div class="settings-panels">
            <SettingTeamCard />
          </div>
        </PanelCard>
      </div>

      <div v-if="canManagePanel" v-show="showSettingsCategory('system')" class="settings-two-col">
        <PanelCard>
          <div class="settings-panels">
            <SettingBrandCard :brand="brand" />
          </div>
        </PanelCard>

        <div class="settings-stack-col">
          <PanelCard>
            <div class="settings-panels">
              <SettingEntranceCard v-if="!guardPageVisible" />
            </div>
          </PanelCard>

          <PanelCard>
            <div class="settings-panels">
              <SettingRegistrationCard :brand="brand" :loaded="loaded" :mail-ready="mailReady" :mail-pending="mailPending" :mail-required="personal || brand.registrationEmailVerify" :can-manage-mail="canManageMail" @configure-mail="openMailSettings" @refresh-capabilities="loadPlatformCapabilities" />
            </div>
          </PanelCard>
        </div>
      </div>

      <div v-if="isAdmin && personal" v-show="showSettingsCategory('execution')" class="settings-narrow">
        <PanelCard>
          <div class="settings-panels">
            <SettingGlobalApprovalCard v-model="globalApprovalMode" :modes="globalApprovalModes" />
          </div>
        </PanelCard>
      </div>

      <PanelCard v-if="personal && sharedError" v-show="showSettingsCategory('shared-safety')">
        <div role="alert">{{ sharedError }} <button type="button" class="sk-btn" :disabled="sharedLoading" @click="loadSharedSafety">重试</button></div>
      </PanelCard>
      <div v-if="canEditGuard" v-show="guardPageVisible" class="settings-safety-stack">
        <section class="safety-panel approval-panel">
          <header class="safety-heading"><i><RIcon name="shield-check" :size="19" /></i><h2>默认审批策略</h2></header>
          <SettingGlobalApprovalCard compact v-model="globalApprovalMode" :modes="globalApprovalModes" />
        </section>
        <section v-if="guardPageVisible" class="safety-panel entry-panel">
          <SettingEntranceCard compact />
        </section>
        <form id="shared-guard-form" class="safety-panel rules-panel" aria-label="共享命令护栏" @submit.prevent="saveSharedRules">
          <header class="safety-heading">
            <i><RIcon name="square-terminal" :size="19"/></i>
            <h2>共享命令护栏</h2>
            <small v-if="edited" role="status">有未保存的更改</small>
            <button type="submit" class="sk-btn sk-btn-primary" :disabled="sharedSaving">
              <RIcon name="save" :size="15"/>{{ sharedSaving ? '保存中…' : '保存护栏' }}
            </button>
          </header>
          <p class="rules-help">每行输入一条命令前缀或规则。保存后对所有账号生效。</p>
          <div class="guard-editors">
            <label v-for="rule in ruleTypes" :key="rule.key" class="guard-editor" :class="rule.tone">
              <span class="guard-label"><RIcon :name="rule.icon" :size="17"/><b>{{ rule.name }}</b><small>{{ countRules(sharedRules[rule.key]) }} 条</small></span>
              <span class="guard-note">{{ rule.note }}</span>
              <textarea v-model="sharedRules[rule.key]" :aria-label="rule.name" :name="rule.key" rows="6"
                :readonly="sharedSaving" autocapitalize="off" autocomplete="off" :spellcheck="false"
                :placeholder="'例如：\n' + rule.hint" />
            </label>
          </div>
        </form>
      </div>

      <div v-if="canManageMail" v-show="showSettingsCategory('mail')" class="settings-mail-layout">
        <PanelCard>
          <div class="settings-panels">
            <SettingMailCard :mail-store="mail" :show-template="!personal" />
          </div>
        </PanelCard>
        <PanelCard class="mail-aside-card">
          <div class="mail-aside">
            <div class="mail-aside-head">
              <h3>发信状态与联动</h3>
              <span
                class="mail-state-pill"
                :class="mailReady === true ? 'is-ok' : mailReady === false ? 'is-warn' : 'is-muted'"
              >
                {{ mailPending ? '检测中…' : mailReady === true ? '已就绪' : mailReady === false ? '未就绪' : '状态未确认' }}
              </span>
            </div>
            <p class="mail-aside-desc">
              {{ personal
                ? '个人版开启自助注册或找回密码前，需先完成 SMTP 发信配置并确保测试邮件可正常送达。'
                : '团队版在启用注册邮箱验证、密码找回与安全通知时依赖此处 SMTP 服务。' }}
            </p>
            <ul class="mail-aside-list">
              <li><b>保存即加密</b>：授权码经服务端加密落库，页面不回显明文。</li>
              <li><b>联动校验</b>：在「品牌与注册」开启邮箱验证时，会校验此处配置是否就绪。</li>
              <li><b>连通验收</b>：修改服务器或端口后，建议先发送一封测试邮件确认投递。</li>
            </ul>
          </div>
        </PanelCard>
      </div>

      <div v-show="showSettingsCategory('notifications')" class="settings-single-col settings-narrow">
        <PanelCard>
          <div class="settings-panels">
            <SettingMyMailCard :mail-store="mail" :can-manage-smtp="canManageMail" :can-receive-security="!personal && isAdmin" />
          </div>
        </PanelCard>
      </div>

      <div v-show="showSettingsCategory('appearance')" class="settings-narrow">
        <PanelCard>
          <div class="settings-panels">
            <SettingAppearanceCard />
          </div>
        </PanelCard>
      </div>
    </div>
  </div>
</template>

<style scoped>
.settings-scope-switch {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: var(--bg-subtle);
}
.scope-pill {
  height: 30px;
  padding: 0 12px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: background-color 140ms ease, color 140ms ease, box-shadow 140ms ease;
}
.scope-pill:hover {
  color: var(--text);
}
.scope-pill.active {
  background: var(--bg-card);
  color: var(--accent);
  font-weight: 600;
  box-shadow: 0 1px 2px rgb(0 0 0 / 0.08);
}
.scope-pill:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 1px;
}
.settings-two-col {
  display: grid;
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
}
.settings-two-col .settings-panels :deep(.row label) {
  width: 88px;
}
.settings-stack-col {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}
@media (max-width: 1080px) {
  .settings-two-col {
    grid-template-columns: minmax(0, 1fr);
  }
}
.settings-safety-stack,
.settings-single-col {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}
.settings-narrow {
  width: 100%;
  max-width: 1040px;
  min-width: 0;
}
.settings-mail-layout {
  width: 100%;
  max-width: 1120px;
  display: grid;
  grid-template-columns: minmax(0, 1.45fr) minmax(260px, 0.75fr);
  gap: 14px;
  align-items: start;
}
.mail-aside {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.mail-aside-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--border);
}
.mail-aside-head h3 {
  position: relative;
  margin: 0;
  padding-left: 11px;
  font-size: 15px;
  font-weight: 600;
  color: var(--text);
}
.mail-aside-head h3::before {
  content: '';
  position: absolute;
  left: 0;
  top: 50%;
  width: 3px;
  height: 14px;
  margin-top: -7px;
  border-radius: var(--r-pill);
  background: var(--accent);
}
.mail-state-pill {
  padding: 2px 9px;
  border-radius: var(--r-pill);
  font-size: var(--fs-2xs);
  font-weight: 500;
  border: 1px solid var(--border);
  background: var(--bg-subtle);
  color: var(--text-muted);
}
.mail-state-pill.is-ok {
  border-color: var(--success-border);
  background: var(--success-soft);
  color: var(--success-text, var(--success));
}
.mail-state-pill.is-warn {
  border-color: var(--warn-border);
  background: var(--warn-soft);
  color: var(--warn-text, var(--warn));
}
.mail-aside-desc {
  margin: 0;
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--text-muted);
}
.mail-aside-list {
  margin: 0;
  padding: 12px 14px 12px 28px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: var(--fs-xs);
  line-height: 1.55;
  color: var(--text-muted);
}
.mail-aside-list b {
  color: var(--text);
  font-weight: 600;
}
@media (max-width: 1020px) {
  .settings-mail-layout {
    grid-template-columns: minmax(0, 1fr);
  }
}
.settings-workspace :deep(.sk-btn) {
  height: 32px;
  min-height: 32px;
  border-radius: var(--r-sm);
  background: var(--bg-card);
  border-color: var(--border-strong);
  color: var(--text);
  font-size: 14px;
}
.settings-workspace :deep(.sk-btn:hover:not(:disabled)) {
  background: var(--bg-hover);
  border-color: var(--accent);
  color: var(--accent);
}
.settings-workspace :deep(.sk-btn-primary) {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--brand-on);
}
.settings-workspace :deep(.sk-btn-primary:hover:not(:disabled)) {
  background: var(--accent-hover);
  border-color: var(--accent-hover);
  color: var(--brand-on);
  box-shadow: none;
}

:deep(.mail-grid) {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 14px;
  margin-bottom: 12px;
  max-width: 860px;
}

:deep(.mail-field) {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

:deep(.mail-field label) {
  font-size: var(--fs-2xs);
  color: var(--text-muted);
}

:deep(.mail-field input), :deep(.mail-field select) {
  box-sizing: border-box;
  height: 32px;
  min-width: 0;
  width: 100%;
  padding: 0 10px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-input);
  color: var(--text);
  font: inherit;
}

:deep(.mail-actions) {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}

:deep(.mail-toggle) {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  cursor: pointer;
}
:deep(.mail-row) {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

:deep(.mail-check) {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  cursor: pointer;
  white-space: nowrap;
}

:deep(.mail-input) {
  flex: 1;
  min-width: 220px;
  box-sizing: border-box;
  height: 32px;
  padding: 0 10px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-input);
  color: var(--text);
  font: inherit;
}


/* 每个设置项外层包一张 PanelCard（SettingXxxCard 自己也是 sk-card，
   所以必须把它的底框与内边距压掉，只留内容，否则会出现双边框和叠加边距）。
   保留 .settings-panels 这层容器：主题里 .modern-layout .settings-panels .row
   那套「标签 150px、控件最宽 680px」的表单规则靠它生效 */
.settings-panels {
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.settings-workspace .settings-panels :deep(section.sk-card.setting-card),
.settings-workspace .settings-panels :deep(section.sk-card.team-card),
.settings-workspace .settings-panels :deep(section.sk-card.mode-card) {
  max-width: none;
  margin-bottom: 0;
  padding: 0;
  border: 0;
  border-radius: 0;
  background: transparent;
  box-shadow: none;
}

/* 子卡片的 .card-head 自带 margin-bottom:16px；外层的 PanelCard 已经有自己的
   内边距，这里补一条分割线，让「标题 + 内容」的层次和 PanelCard 一致。
   前缀 .settings-workspace .settings-panels 是为了压过子组件 scoped 里
   同特异性的 .card-head 规则（两套样式注入顺序不可靠） */
.settings-workspace .settings-panels :deep(.card-head) {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
  padding-bottom: 16px;
  border-bottom: 1px solid var(--border);
}

.settings-workspace .settings-panels :deep(.team-head),
.settings-workspace .settings-panels :deep(.mode-head) {
  padding-bottom: 14px;
  border-bottom: 1px solid var(--border-faint);
}

.settings-workspace .settings-panels :deep(:is(.card-head h3, .team-head h2, .mode-head h2)) {
  margin: 0;
  padding: 0;
  font-size: 16px;
  font-weight: 630;
  letter-spacing: 0;
  color: var(--text);
}

:deep(.detail-toggle) {
  background: transparent;
  border: 0;
  color: var(--accent);
  font-size: var(--fs-xs);
  font-family: inherit;
  cursor: pointer;
  padding: 0;
}

:deep(.detail-toggle:hover) { text-decoration: underline; }

:deep(.row) {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 14px;
}

:deep(.row:last-child) { margin-bottom: 0; }

:deep(.row label) {
  width: 88px;
  flex: none;
  font-size: var(--fs-sm);
  color: var(--text-muted);
  padding-top: 8px;
}

:deep(.ipt) {
  flex: 1 1 0;
  min-width: 0;
  max-width: 100%;
  height: 36px;
  padding: 0 12px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  font-size: var(--fs-sm);
  font-family: inherit;
  color: var(--text);
  outline: none;
  box-sizing: border-box;
  background: var(--bg-input);
  transition: border-color var(--dur-fast) var(--ease-out), box-shadow var(--dur-fast) var(--ease-out);
}

:deep(.ipt:focus) {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px var(--accent-soft);
}

:deep(.ipt:disabled) { background: var(--bg-subtle); color: var(--text-faint); }

:deep(.picker) { flex: 1; }

:deep(.logo-preview) {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 12px 14px;
  background: var(--bg-subtle);
  border-radius: var(--r-md);
  margin-bottom: 16px;
}

:deep(.lp-box) {
  width: 48px;
  height: 48px;
  flex: none;
  border-radius: var(--r-md);
  background: var(--bg-input);
  border: 1px solid var(--border);
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
}

:deep(.lp-img) {
  max-width: 100%;
  max-height: 100%;
  object-fit: contain;
}

:deep(.lp-emoji) { font-size: 24px; line-height: 1; }

:deep(.lp-info) { min-width: 0; }

:deep(.lp-type) {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text);
}

:deep(.lp-name) {
  font-size: var(--fs-sm);
  color: var(--text-faint);
  font-family: var(--font-mono);
  margin-top: 3px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

:deep(.opt-block) { margin-bottom: 14px; }
:deep(.opt-block:last-child) { margin-bottom: 0; }

:deep(.opt-label) {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  margin-bottom: 7px;
}

:deep(.emoji-row) {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

:deep(.hidden-file) { display: none; }

:deep(.upload-row) {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

:deep(.btn-sm) {
  height: 30px;
  padding: 0 13px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-input);
  color: var(--text-muted);
  font-size: var(--fs-xs);
  font-family: inherit;
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out),
    color var(--dur-fast) var(--ease-out), transform var(--dur-fast) var(--ease-out);
}

:deep(.btn-sm:not(:disabled):active) {
  transform: scale(0.97);
}

:deep(.btn-sm:hover:not(:disabled)) {
  background: var(--bg-hover);
  border-color: var(--border-strong);
  color: var(--text);
}

:deep(.btn-sm.primary) {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--bg-card);
}

:deep(.btn-sm.primary:hover:not(:disabled)) { background: var(--accent-hover); }

:deep(.btn-sm.danger) { color: var(--danger); border-color: var(--danger-border); }
:deep(.btn-sm.danger:hover:not(:disabled)) { background: var(--danger-soft); }

:deep(.btn-sm:disabled) { opacity: 0.5; cursor: not-allowed; }

:deep(.upload-hint) {
  margin: 8px 0 0;
  font-size: var(--fs-sm);
  color: var(--text-faint);
  line-height: 1.6;
}

:deep(.emoji-list) { display: flex; gap: 5px; flex-wrap: wrap; }

:deep(.emoji-btn) {
  width: 38px;
  height: 38px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-input);
  font-size: var(--fs-sm);
  cursor: pointer;
  transition: border-color var(--dur-fast) var(--ease-out), background var(--dur-fast) var(--ease-out);
}

:deep(.emoji-btn:hover:not(:disabled)) { background: var(--bg-hover); }

:deep(.emoji-btn.builtin) {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  padding: 4px;
}

:deep(.emoji-btn.builtin img) {
  display: block;
  width: 100%;
  height: 100%;
}
:deep(.emoji-btn.on) { border-color: var(--accent); background: var(--accent-soft); }
:deep(.emoji-btn:disabled) { opacity: 0.5; cursor: not-allowed; }

:deep(.danger-bar) {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 13px;
  background: var(--danger-soft);
  border: 1px solid var(--danger-border);
  border-radius: var(--r-md);
  font-size: var(--fs-sm);
  color: var(--danger);
  margin-bottom: 14px;
}

:deep(.db-icon) {
  display: inline-grid;
  flex: none;
  place-items: center;
  width: 17px;
  height: 17px;
  border-radius: 50%;
  background: var(--danger);
  color: var(--danger-soft);
  font-size: var(--fs-xs);
  font-weight: 700;
  line-height: 1;
}

:deep(.mode-current) {
  margin: 0 0 10px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

:deep(.mode-note) {
  margin: 12px 0 0;
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--text-faint);
}

:deep(.mode-error) {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 11px 14px;
  border: 1px solid var(--warn-border);
  border-radius: var(--r-md);
  background: var(--warn-soft);
  color: var(--warn);
  font-size: var(--fs-sm);
}

:deep(.modes) { display: grid; gap: 10px; }

:deep(.auto-choose) {
  margin-top: 14px;
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-subtle);
}

:deep(.auto-choose-row) {
  display: flex;
  align-items: center;
  gap: 8px;
}

:deep(.auto-choose-row + .auto-choose-row) {
  margin-top: 8px;
}

:deep(.auto-choose-label) {
  font-size: var(--fs-sm);
  color: var(--text);
}

:deep(.auto-choose-hint) {
  margin: 8px 0 0;
  font-size: var(--fs-xs);
  color: var(--text-faint);
  line-height: 1.6;
}

:deep(.mode) {
  display: flex;
  gap: 11px;
  padding: 13px 15px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  cursor: pointer;
  transition: border-color var(--dur-fast) var(--ease-out), background var(--dur-fast) var(--ease-out);
}

:deep(.mode:hover) { background: var(--bg-subtle); }

:deep(.mode.on) {
  border-color: var(--accent);
  background: var(--accent-soft);
}

:deep(.mode.danger.on) {
  border-color: var(--danger);
  background: var(--danger-soft);
}

:deep(.mode input) { margin-top: 3px; flex: none; }

:deep(.mode-body) { flex: 1; min-width: 0; }

:deep(.mode-title) {
  display: flex;
  align-items: center;
  gap: 7px;
  margin-bottom: 5px;
}

:deep(.mode-label) {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text);
}

:deep(.tag) {
  font-size: var(--fs-sm);
  font-weight: 600;
  border-radius: var(--r-pill);
  padding: 1px 8px;
}

:deep(.tag.rec) { background: var(--success-soft); color: var(--success); }
:deep(.tag.risk) { background: var(--danger-soft); color: var(--danger); }

:deep(.mode-desc) {
  margin: 0;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  line-height: 1.7;
}

:deep(.detail) {
  margin-top: 16px;
  padding-top: 15px;
  border-top: 1px solid var(--border);
  font-size: var(--fs-xs);
  color: var(--text-muted);
  line-height: 1.85;
}

:deep(.rules) {
  margin-top: 16px;
  padding-top: 15px;
  border-top: 1px solid var(--border);
}

:deep(.rules-head) {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-bottom: 12px;
  font-size: var(--fs-sm);
}

:deep(.rules-sub) {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  line-height: 1.8;
}

:deep(.rule-row) {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-bottom: 14px;
}

:deep(.rule-head) {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

:deep(.rule-label) {
  flex: none;
  font-size: var(--fs-sm);
  font-weight: 600;
}

:deep(.rule-label.deny) { color: var(--danger); }
:deep(.rule-label.ask) { color: var(--warn); }
:deep(.rule-label.allow) { color: var(--success); }

:deep(.rule-note) {
  color: var(--text-faint);
  font-size: var(--fs-xs);
}

:deep(.rule-area) {
  flex: 1;
  min-width: 0;
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 1.7;
  resize: vertical;
}

:deep(.quick-set) {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-left: 8px;
}

:deep(.quick-set button) {
  padding: 1px 8px;
  border: 1px solid var(--border);
  border-radius: var(--r-pill);
  background: var(--bg-input);
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out), border-color var(--dur-fast) var(--ease-out),
    color var(--dur-fast) var(--ease-out);
}

:deep(.quick-set button:hover:not(:disabled)) {
  background: var(--bg-hover);
  border-color: var(--border-strong);
  color: var(--text);
}

:deep(.quick-set button:disabled) {
  opacity: 0.5;
  cursor: not-allowed;
}

:deep(.rules-warn) {
  margin: 4px 0 0;
  font-size: var(--fs-xs);
  color: var(--warn);
}

:deep(.detail p) { margin: 0 0 10px; }
:deep(.detail p:last-child) { margin-bottom: 6px; }
:deep(.detail ul) { margin: 0; padding-left: 18px; }
:deep(.detail li) { margin-bottom: 7px; }
:deep(.detail b) { color: var(--text); }

:deep(code) {
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  border-radius: 4px;
  padding: 1px 5px;
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
  color: var(--text);
}

:deep(.key-box) {
  flex: 1;
  min-width: 0;
}

:deep(.key-hint) {
  margin-top: 7px;
  font-size: var(--fs-sm);
  color: var(--text-faint);
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

/* 联网检索开关行：说明文字多，hint 需要竖排不换行挤压 */
:deep(.ws-row .key-hint) {
  display: block;
  line-height: 1.75;
}
:deep(.ws-key-row) {
  display: flex;
  gap: 8px;
  margin-top: 10px;
}
:deep(.ws-key-row .ipt) { flex: 1; min-width: 0; }
:deep(.ws-key-ok) {
  margin-top: 10px;
  font-size: var(--fs-sm);
  color: var(--text-faint);
}
:deep(.ws-key-ok b) { color: var(--text-muted); font-family: var(--font-mono, monospace); }

:deep(.src) {
  font-size: var(--fs-sm);
  font-weight: 600;
  border-radius: var(--r-pill);
  padding: 1px 8px;
}

:deep(.src.db) { background: var(--accent-soft); color: var(--accent); }
:deep(.src.env) { background: var(--warn-soft); color: var(--warn); }
:deep(.src.none) { background: var(--danger-soft); color: var(--danger); }
:deep(.src.free) { background: var(--accent-soft); color: var(--accent); }

:deep(.link-danger) {
  background: transparent;
  border: 0;
  color: var(--danger);
  font-size: var(--fs-sm);
  font-family: inherit;
  cursor: pointer;
  padding: 0;
  text-decoration: underline;
}

:deep(select.ipt) {
  cursor: pointer;
  appearance: none;
  background-image: linear-gradient(45deg, transparent 50%, var(--text-faint) 50%),
    linear-gradient(135deg, var(--text-faint) 50%, transparent 50%);
  background-position: calc(100% - 16px) 15px, calc(100% - 11px) 15px;
  background-size: 5px 5px, 5px 5px;
  background-repeat: no-repeat;
  padding-right: 32px;
}

:deep(.test-result) {
  margin-top: 14px;
  padding: 11px 14px;
  border-radius: var(--r-md);
  font-size: var(--fs-xs);
  line-height: 1.7;
  animation: rise-in var(--dur-base) var(--ease-out) both;
}

:deep(.test-result.ok) {
  background: var(--success-soft);
  border: 1px solid var(--success-border);
  color: var(--success);
}

:deep(.test-result.bad) {
  background: var(--danger-soft);
  border: 1px solid var(--danger-border);
  color: var(--danger);
}

:deep(.tr-head) {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
}

:deep(.tr-icon) {
  font-size: var(--fs-sm);
}

:deep(.tr-warn) {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid var(--warn-border);
  color: var(--warn);
  font-weight: 400;
}

:deep(.card-actions) {
  margin-top: 16px;
  padding-top: 15px;
  border-top: 1px solid var(--border);
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

:deep(.foot) {
  max-width: 680px;
  margin: 0;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

:deep(.setting-hint) {
  margin: -2px 0 14px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

/* ---------------- 平台免费模型 ---------------- */

:deep(.free-hint) {
  margin: -4px 0 16px;
  padding: 10px 13px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-subtle);
  font-size: var(--fs-xs);
  color: var(--text-muted);
  line-height: 1.75;
}

:deep(.free-hint.on) {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent);
}

:deep(.free-title) {
  font-weight: 600;
  font-size: var(--fs-sm);
  color: var(--text);
}

:deep(.free-line) {
  margin-top: 2px;
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
  color: var(--text);
}

:deep(.free-meta) {
  margin-top: 6px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

:deep(.free-meta b) {
  color: var(--text);
  font-weight: 600;
}

:deep(.free-meta b.empty) {
  color: var(--danger);
}

:deep(.free-note) {
  margin-top: 6px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

:deep(.ws-toggle) {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  white-space: nowrap;
  font-size: var(--fs-sm);
  color: var(--text);
  cursor: pointer;
}

:deep(.free-toggle) {
  margin: 0 0 16px;
}

:deep(.free-row label) {
  width: 150px;
}

:deep(.free-today) {
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px solid var(--border);
}

:deep(.free-today-head) {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 12px;
  font-size: var(--fs-sm);
  color: var(--text);
}

:deep(.free-loading) {
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

:deep(.free-stats) {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}

:deep(.free-stat) {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-subtle);
}

:deep(.free-stat .n) {
  font-size: 20px;
  font-weight: 500;
  font-family: var(--font-mono);
  color: var(--text);
  font-variant-numeric: tabular-nums;
}

:deep(.free-stat .k) {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

:deep(.tbl-scroll) {
  overflow-x: auto;
  -webkit-overflow-scrolling: touch;
}

:deep(.usage-table) {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-sm);
}

:deep(.usage-table th) {
  text-align: left;
  padding: 10px 12px;
  background: var(--bg-subtle);
  border-bottom: 1px solid var(--border);
  color: var(--text-muted);
  font-weight: 600;
  font-size: var(--fs-xs);
  white-space: nowrap;
}

:deep(.usage-table td) {
  padding: 11px 12px;
  border-bottom: 1px solid var(--border);
  vertical-align: middle;
}

:deep(.usage-table tbody tr:hover td) {
  background: var(--bg-hover);
}

:deep(.usage-table tr:last-child td) {
  border-bottom: 0;
}

:deep(.usage-table .num) {
  text-align: right;
  font-family: var(--font-mono);
  color: var(--text);
  font-variant-numeric: tabular-nums;
}

:deep(.uname) {
  font-weight: 600;
  color: var(--text);
}

:deep(.ulogin) {
  font-size: var(--fs-xs);
  color: var(--text-faint);
  font-family: var(--font-mono);
  margin-top: 2px;
}

:deep(.empty) {
  padding: 24px 12px;
  text-align: center;
  color: var(--text-faint);
  font-size: var(--fs-xs);
}

:deep(.sub-row) {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 10px 0 14px;
}

:deep(.sub-label) {
  font-size: var(--fs-sm);
  color: var(--text);
  font-weight: 600;
}

:deep(.sub-state) {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

:deep(.toggle) {
  position: relative;
  width: 36px;
  height: 20px;
  padding: 0;
  border: 0;
  border-radius: 999px;
  background: var(--slate-200);
  cursor: pointer;
  transition: background var(--dur-base) var(--ease-out);
}

:deep(.toggle.on) {
  background: var(--brand-3);
}

:deep(.toggle-knob) {
  position: absolute;
  top: 2px;
  left: 2px;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: var(--bg-card);
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.25);
  transition: left var(--dur-base) var(--ease-out);
}

:deep(.toggle.on .toggle-knob) {
  left: 18px;
}

:deep(.sub-grid) {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 18px;
  transition: opacity var(--dur-base) var(--ease-out);
}

:deep(.sub-grid.off) {
  opacity: 0.45;
  pointer-events: none;
}

:deep(.sub-field) {
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

:deep(.sub-field input), :deep(.sub-field select) {
  height: 32px;
  padding: 0 8px;
  border: 1px solid var(--border);
  border-radius: 6px;
  background: var(--bg);
  color: var(--text);
  font: inherit;
  font-size: var(--fs-sm);
}

:deep(.sub-hint) {
  color: var(--text-faint);
  font-size: var(--fs-3xs);
}

.setting-card.card-flash {
  animation: card-flash var(--dur-flash) var(--ease-out);
}

@keyframes card-flash {
  :deep(0%), :deep(100%) {
    box-shadow: none;
  }
  25% {
    box-shadow: 0 0 0 3px color-mix(in srgb, var(--accent) 32%, transparent);
  }
}

</style>

<script setup lang="ts">
import '@/styles/pages/audit.css'
import RIcon from '@/ridge/RIcon.vue'
import ResourceHeading from "@/components/panel/ResourceHeading.vue"
/**
 * 日志审计：一级 5 个页签 —— 面板日志 / 主机日志 / 登录日志 / 网站日志 / 会话审计。
 *
 * <p>前四个是「谁在什么机器上、从哪来、做了什么」这条线索的不同侧面：
 * 面板日志查平台自己的动作，主机日志读目标机的系统日志，
 * 登录日志看面板自身的登录尝试，网站日志读 nginx 的访问与错误。
 * 第五个是自研的 AI 诊断会话回放，不属于上述任何一类，单独占一页。
 *
 * <p>「面板日志」下再挂 4 个二级页签（操作 / 访问 / 系统 / 任务），
 * 其余四个一级页签各自只有一个主体内容。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import AuditOperationsPanel from '@/components/audit/AuditOperationsPanel.vue'
import AuditAccessPanel from '@/components/audit/AuditAccessPanel.vue'
import AuditSystemPanel from '@/components/audit/AuditSystemPanel.vue'
import AuditTaskPanel from '@/components/audit/AuditTaskPanel.vue'
import AuditHostPanel from '@/components/audit/AuditHostPanel.vue'
import AuditLoginPanel from '@/components/audit/AuditLoginPanel.vue'
import AuditWebsitePanel from '@/components/audit/AuditWebsitePanel.vue'
import AuditSessionPanel from '@/components/AuditSessionPanel.vue'
import { auditStats, type AuditStats } from '@/api/audit'
import { getMySetting } from '@/api/setting'
import { useAuthStore } from '@/stores/auth'
import { useEdition } from '@/composables/useEdition'

type TopTab = 'panel' | 'host' | 'login' | 'website' | 'session'
type PanelTab = 'operation' | 'access' | 'system' | 'task'

const auth = useAuthStore()
const { platformPersonal } = useEdition()
/** 会话审计是管理能力：个人版只有一个账号，管理员本人也要能看；企业版仍按角色 */
const canSeeSessions = computed(() => auth.admin || platformPersonal.value)
const canWriteShared = ref(false)
/** 系统日志：团队版限平台管理员；个人版仅具备面板管理权限的账号可见，避免无权账号点开报错。 */
const canSeeSystemLogs = computed(() => auth.admin || (platformPersonal.value && canWriteShared.value))
const stats = ref<AuditStats | null>(null)

onMounted(() => {
  void auditStats()
    .then((res) => {
      if (res.code === 0 && res.data) stats.value = res.data
    })
    .catch(() => {
      /* 概览统计降级隐藏，不影响主审计列表 */
    })
})

// 部署模式可能晚于路由返回。只有当前模式下的权限响应可以显示系统日志入口。
watch([platformPersonal, () => auth.admin], async ([personal, admin], _, onCleanup) => {
  canWriteShared.value = false
  if (!personal || admin) return
  let current = true
  onCleanup(() => { current = false })
  try {
    const r = await getMySetting()
    if (current && r.code === 0 && r.data?.canWriteSharedSettings === true) {
      canWriteShared.value = true
    }
  } catch {
    /* 无法确认权限时不暴露系统日志页签 */
  }
}, { immediate: true })

const topTab = ref<TopTab>('panel')
const panelTab = ref<PanelTab>('operation')
const route = useRoute()
const hostFilter = computed(() => {
  const id = Number(route.query.hostId)
  return typeof route.query.hostId === 'string' && Number.isSafeInteger(id) && id > 0 ? id : undefined
})
watch(hostFilter, id => {
  if (id !== undefined) { topTab.value = 'panel'; panelTab.value = 'operation' }
})
const auditId = computed(() => {
  const value = Number(route.query.auditId)
  return typeof route.query.auditId === 'string' && Number.isSafeInteger(value) && value > 0 ? value : undefined
})
watch(auditId, id => {
  if (id !== undefined) { topTab.value = 'panel'; panelTab.value = 'operation' }
}, { immediate: true })

const topTabs = computed(() => {
  const list = [
    { key: 'panel', label: '面板日志' },
    { key: 'host', label: '主机日志' },
    { key: 'login', label: 'SSH 登录' },
    { key: 'website', label: '网站日志' },
  ]
  if (canSeeSessions.value) {
    list.push({ key: 'session', label: '会话审计' })
  }
  return list
})

/** 面板日志下的二级页签。「平台登录」限团队管理员，「系统日志」按面板管理权限开放。 */
const panelTabs = computed(() => {
  const list = [{ key: 'operation', label: '操作日志' }]
  if (auth.admin) {
    list.push({ key: 'access', label: '平台登录' })
  }
  if (canSeeSystemLogs.value) {
    list.push({ key: 'system', label: '系统日志' })
  }
  list.push({ key: 'task', label: '任务日志' })
  return list
})

const topModel = computed({
  get: () => topTab.value,
  set: (v: string) => {
    topTab.value = v as TopTab
  },
})

const panelModel = computed({
  get: () => panelTab.value,
  set: (v: string) => {
    panelTab.value = v as PanelTab
  },
})

watch(panelTabs, available => {
  if (!available.some(tab => tab.key === panelTab.value)) panelTab.value = 'operation'
})
watch(canSeeSessions, canSee => { if (!canSee && topTab.value === 'session') topTab.value = 'panel' })
</script>

<template>
  <div class="sk-page audit-page">
    <ResourceHeading title="日志审计">
      <template #meta>{{ platformPersonal ? '个人版' : auth.admin ? '平台管理' : '团队版' }} · 按来源、主机和执行结果追溯操作</template>
      <template v-if="stats && typeof stats.total === 'number'" #actions>
        <dl class="audit-summary" aria-label="审计概览统计">
          <div><dt><RIcon name="scroll-text" :size="15" />累计记录</dt><dd>{{ stats.total.toLocaleString('zh-CN') }}</dd></div>
          <div><dt><RIcon name="sparkles" :size="15" />AI 执行</dt><dd>{{ stats.agent?.toLocaleString('zh-CN') ?? '—' }}</dd></div>
          <div><dt><RIcon name="user-round" :size="15" />人工操作</dt><dd>{{ stats.manual?.toLocaleString('zh-CN') ?? '—' }}</dd></div>
          <div :class="{ blocked: stats.blocked > 0 }"><dt><RIcon name="shield-alert" :size="15" />拦截记录</dt><dd>{{ stats.blocked?.toLocaleString('zh-CN') ?? '—' }}</dd></div>
        </dl>
      </template>
      <template #tabs><ModuleTabs v-model="topModel" :tabs="topTabs" aria-label="日志类型" /></template>
    </ResourceHeading>
    <div class="audit-body">

      <!-- 面板日志：4 个二级页签 -->
      <template v-if="topTab === 'panel'">
        <ModuleTabs v-model="panelModel" class="audit-subnav" :tabs="panelTabs" aria-label="面板日志类型" />
        <AuditOperationsPanel v-if="panelTab === 'operation'" :audit-id="auditId" :host-id="hostFilter" />
        <AuditAccessPanel v-else-if="panelTab === 'access' && auth.admin" />
        <AuditSystemPanel v-else-if="panelTab === 'system' && canSeeSystemLogs" />
        <AuditTaskPanel v-else />
      </template>

      <AuditHostPanel v-else-if="topTab === 'host'" />
      <AuditLoginPanel v-else-if="topTab === 'login'" />
      <AuditWebsitePanel v-else-if="topTab === 'website'" />
      <AuditSessionPanel v-else-if="topTab === 'session' && canSeeSessions" />
    </div>
  </div>
</template>

<style scoped>
.audit-page { min-width:0;container:audit / inline-size }
.audit-body { min-width:0;display:grid;grid-template-columns:minmax(0,1fr);align-content:start;gap:14px;margin-top:18px }
.audit-summary { display:flex;align-items:center;margin:0;max-width:100%;color:var(--text) }
.audit-summary div { min-width:0;padding-inline:clamp(16px,1.7vw,36px) }
.audit-summary div + div { border-left:1px solid var(--border-strong) }
.audit-summary div:last-child { padding-right:6px }
.audit-summary dt { display:flex;align-items:center;gap:6px;font-size:12.5px;color:var(--text-muted);white-space:nowrap }
.audit-summary dd { margin:4px 0 0;font-size:23px;line-height:1.2;font-weight:620;font-variant-numeric:tabular-nums;letter-spacing:-.4px;overflow-wrap:anywhere }
.audit-summary .blocked :is(dd,svg) { color:var(--danger-text) }
.audit-page .audit-body .audit-subnav.p-tabs {
  display:flex;align-items:center;width:fit-content;max-width:100%;min-height:0;gap:3px;padding:4px;
  border-radius:10px;border:1px solid var(--border);background:var(--bg-subtle);box-shadow:none;
}
.audit-page .audit-body .audit-subnav.p-tabs :deep(.p-tab) {
  border:1px solid transparent;border-radius:7px;min-width:0;padding:0 15px;height:32px;
  font-size:13px;font-weight:500;color:var(--text-muted);box-shadow:none;
}
.audit-page .audit-body .audit-subnav.p-tabs :deep(.p-tab:is(.is-on,:hover)) { color:var(--text);box-shadow:none }
.audit-page .audit-body .audit-subnav.p-tabs :deep(.p-tab.is-on) {
  color:var(--accent);font-weight:600;background:var(--bg-card);box-shadow:0 1px 3px #10315c0d;border-color:var(--border);
}
.audit-subnav :deep(.p-tab::after),.audit-subnav.p-tabs::after { display:none }
@container audit (max-width:850px) {
  .audit-page :deep(.resource-actions) { width:100%;justify-content:flex-start }
  .audit-summary { display:grid;grid-template-columns:repeat(4,minmax(0,1fr));width:100% }
  .audit-summary div { padding-inline:14px }
  .audit-summary div:first-child { padding-left:0 }
}
@container audit (max-width:520px) {
  .audit-summary div { padding-inline:8px }
  .audit-summary dt { font-size:12px }
  .audit-summary dt .rz-i { display:none }
  .audit-summary dd { font-size:19px }
  .audit-page .audit-body .audit-subnav.p-tabs :deep(.p-tab) { padding-inline:10px;min-height:36px }
  .audit-page :deep(.resource-heading .resource-tabs .p-tabs) { gap:8px;justify-content:space-between;padding-inline:0 }
  .audit-page :deep(.resource-heading .resource-tabs .p-tabs .p-tab) { font-size:clamp(12px,4cqi,13px);padding-inline:1px }
}
</style>

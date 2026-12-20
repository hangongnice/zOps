<script setup lang="ts">
import '@/styles/pages/system-models.css'
import '@/styles/pages/settings.css'
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useSettingsLlm } from '@/composables/useSettingsLlm'
import { useSettingsSubagents } from '@/composables/useSettingsSubagents'
import { useSettingsApprovalMode } from '@/composables/useSettingsApprovalMode'
import SettingMyModelCard from '@/components/settings/SettingMyModelCard.vue'
import SettingVoiceCard from '@/components/settings/SettingVoiceCard.vue'
import GatewaySettings from '@/components/settings/GatewaySettings.vue'
import SettingApprovalModeCard from '@/components/settings/SettingApprovalModeCard.vue'
import SettingSubagentsCard from '@/components/settings/SettingSubagentsCard.vue'
import RIcon from '@/ridge/RIcon.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import type { LlmConfig } from '@/api/llm'

const tabs = [
  {key:'model',label:'模型连接'}, {key:'voice',label:'语音输入'}, {key:'approval',label:'审批模式'},
  {key:'subagents',label:'子专家'}, {key:'gateway',label:'AI 消息网关'},
]
const icons: Record<string,string> = {
  model:'layers', voice:'radio', approval:'shield-check', subagents:'users-round', gateway:'messages-square',
}
const purpose: Record<string,string> = {
  model:'选择服务商，填写连接信息后测试模型是否可用',
  voice:'设置语音识别服务，供助手输入框使用',
  approval:'选择哪些变更需要你先确认',
  subagents:'为不同任务指定专家和模型',
  gateway:'绑定聊天渠道，在私聊中查看告警、发起排查或处理审批。',
}
const route = useRoute()
const router = useRouter()
const category = ref('model')
const llm = useSettingsLlm(() => {})
const approval = useSettingsApprovalMode()
const subs = useSettingsSubagents(() => {})

watch(() => [route.name, route.query.tab], () => {
  if (route.name === 'model-settings') category.value = tabs.find(t => t.key === route.query.tab)?.key ?? 'model'
}, {immediate:true})
function pick(tab:string) {
  if (category.value !== tab) void router.replace({name:'model-settings', query:{...route.query,tab}})
}

const catalogNeeded = computed(() => category.value === 'model' || (category.value === 'subagents' && subs.sub.enabled))
watch(() => category.value === 'voice' || catalogNeeded.value, needed => {
  if (needed && !llm.myLlm && !llm.myLlmLoading) void llm.loadMyLlm()
}, {immediate:true})
let catalogRequested = false
watch(() => catalogNeeded.value && !!llm.myLlm, needed => {
  if (needed && !catalogRequested) { catalogRequested = true; void llm.loadMyModels(true) }
}, {immediate:true})
watch(category, tab => {
  if (tab === 'approval' && !approval.modes.length) void approval.reloadMyMode()
  if (tab === 'subagents' && !subs.subReady) void subs.loadSubagents()
}, {immediate:true})
watch(() => [route.hash, category.value, !!llm.myLlm], async ([hash, tab, loaded]) => {
  if (hash !== '#web-search' || tab !== 'model' || !loaded) return
  await nextTick()
  const section = document.getElementById('web-search')
  if (section instanceof HTMLDetailsElement) section.open = true
  section?.scrollIntoView({block:'center'})
  section?.focus({preventScroll:true})
}, {immediate:true})

function updateSpeech(saved:LlmConfig) {
  if (!llm.myLlm) return
  Object.assign(llm.myLlm, {speechEnabled:saved.speechEnabled, speechKeyConfigured:saved.speechKeyConfigured,
    webSearchMaskedKey:saved.webSearchMaskedKey, webSearchSupported:saved.webSearchSupported, webSearchEnabled:saved.webSearchEnabled})
}
</script>
<template>
  <div class="sk-page settings-workspace model-workspace" role="region" aria-label="模型设置">
    <ResourceHeading title="模型设置">
      <template #meta>{{ purpose[category] }}</template>
      <template #tabs>
        <label class="settings-compact">
          <RIcon :name="icons[category] || 'settings-2'" :size="17"/>
          <span>设置分类</span>
          <select aria-label="模型设置分类" :value="category" @change="pick(($event.target as HTMLSelectElement).value)">
            <option v-for="t in tabs" :key="t.key" :value="t.key">{{t.label}}</option>
          </select>
        </label>
        <ModuleTabs vertical :model-value="category" :tabs="tabs" aria-label="模型设置分类" @update:model-value="pick">
          <template #icon="{tab}"><RIcon :name="icons[tab.key]" :size="16"/></template>
        </ModuleTabs>
      </template>
    </ResourceHeading>
    <div class="sk-body settings-content model-content">
    <SettingMyModelCard v-show="category === 'model'" :llm="llm" :is-admin="false" />
    <SettingVoiceCard v-show="category === 'voice'" :config="llm.myLlm" :loading="llm.myLlmLoading" :error="llm.myLlmError" @saved="updateSpeech" @retry="llm.loadMyLlm" />
    <SettingApprovalModeCard v-show="category === 'approval'" :approval="approval" />
    <SettingSubagentsCard v-show="category === 'subagents'" :subs="subs" :models="llm.myModels" :highlight="false" :refresh-models="llm.refreshSavedModels" />
    <GatewaySettings v-if="category === 'gateway'" />
    </div>
  </div>
</template>
<style scoped>
.model-workspace { min-width:0; }
.model-content { min-width:0; container:model-form / inline-size; }
.model-workspace :deep(:is(.connection-workspace, .approval-panel, .subagents)) {
  --font-sans: "PingFang SC", "Microsoft YaHei UI", "Microsoft YaHei", "Noto Sans CJK SC", system-ui, sans-serif;
  --fs-xs: .8125rem;
  --fs-sm: .875rem;
  --fs-base: .9375rem;
  --fs-lg: 1.125rem;
  font-family: var(--font-sans);
  font-size: var(--fs-sm);
  line-height: 1.55;
}
.model-workspace :deep(:is(.connection-workspace, .approval-panel, .subagents) :is(h2, h3, b, strong)) {
  font-weight: 600;
}
.model-workspace :deep(.source-info h2) {
  font-family: var(--font-sans);
  font-size: clamp(1.25rem, 1.12rem + .55vw, 1.625rem);
}
.model-workspace :deep(:is(.connection-workspace, .approval-panel, .subagents) :is(input:not([type]), input[type=url], input[type=password], select, .sk-btn)) {
  font-family: inherit;
  font-size: inherit;
  line-height: 1.45;
  height: auto;
  min-block-size: 2.25rem;
  padding-block: .35rem;
}

.model-workspace :deep(.setting-switch) { appearance:none; box-sizing:border-box; display:inline-flex; align-items:center; flex:none; width:42px; height:24px; padding:2px; margin:0; border:1px solid var(--border-strong); border-radius:14px; background:var(--bg-inset); cursor:pointer; }
.model-workspace :deep(.setting-switch::before) { content:''; width:18px; height:18px; border-radius:50%; background:var(--bg-card); box-shadow:0 1px 3px rgb(0 0 0 / .22); transition:transform var(--dur-fast) ease; }
.model-workspace :deep(.setting-switch:checked) { background:var(--accent); border-color:var(--accent); }
.model-workspace :deep(.setting-switch:checked::before) { transform:translateX(17px); background:white; }
.model-workspace :deep(.setting-switch:focus-visible) { outline:2px solid var(--accent); outline-offset:2px; }
.model-workspace :deep(.setting-switch:disabled) { opacity:.6; cursor:wait; }
@media (forced-colors:active) { .model-workspace :deep(.setting-switch) { appearance:auto; } .model-workspace :deep(.setting-switch::before) { content:none; } }
</style>

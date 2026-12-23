<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import type { useSettingsLlm } from '@/composables/useSettingsLlm'
import RIcon from '@/ridge/RIcon.vue'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'
import ProviderPicker from './ProviderPicker.vue'
import PanelState from '@/components/panel/PanelState.vue'

const props = defineProps<{ llm: ReturnType<typeof useSettingsLlm>; isAdmin: boolean }>()
const effortLevels = [{ value:'low', label:'低' }, { value:'medium', label:'中' }, { value:'high', label:'高' }, { value:'max', label:'最高' }]
const windowOptions = [{ value:131072,label:'128k' }, { value:262144,label:'256k' }, { value:1048576,label:'1M' }]
const active = computed(() => props.llm.myLlm)
const { activeTeamId } = useActiveTeam()
const { personal } = useEdition()
const searchTeam = computed(() => !personal.value && activeTeamId.value
  ? active.value?.webSearchTeams?.[activeTeamId.value] : undefined)
const searchAllowed = computed(() => searchTeam.value?.allowed ?? active.value?.webSearchMasterEnabled === true)
const searchPreference = computed(() => active.value?.webSearchPreference ?? active.value?.webSearchEnabled ?? false)
const searchOn = computed(() => searchAllowed.value && !!active.value?.webSearchSupported && searchPreference.value)
const platformBlocked = computed(() => !personal.value && active.value?.webSearchPlatformMode === 'DISABLED')
function allowTeam(allowed: boolean) {
  const id = activeTeamId.value
  if (id && searchTeam.value?.canManage) void props.llm.changeTeamWebSearch(id, allowed ? 'ENABLED' : 'DISABLED')
}
const free = computed(() => active.value?.freeModel?.usingFree ? active.value.freeModel : null)
const providerOptions = computed(() => props.llm.providersOf(active.value).map(p => {
  const saved = props.llm.mySavedOf(p.id)
  return { id:p.id, displayName:p.displayName, usable:p.usable, saved:!!saved?.hasKey && !saved.keyUnreadable,
    unreadable:!!saved?.keyUnreadable }
}))
const providerNote = computed(() => active.value?.providers?.find(p => p.id === props.llm.myLlmForm.provider)?.note)
function changeProvider(id: string) {
  props.llm.myLlmForm.provider = id
  props.llm.onMyProviderChange()
}
const hasSource = computed(() => !!free.value || !!active.value?.hasKey)
const sourceName = computed(() => {
  const provider = free.value?.provider || active.value?.provider
  return active.value?.providers?.find(p => p.id === provider)?.displayName || provider || ''
})
const sourceModel = computed(() => free.value?.model || active.value?.model)
const canClearKey = computed(() => !props.llm.settingsDirty && active.value?.provider === props.llm.myLlmForm.provider
  && (props.llm.mySelectedSaved?.keyUnreadable || props.llm.mySelectedSaved?.hasKey))
const modelOpen = ref(false)
const modelFilter = ref('')
const modelIndex = ref(-1)
const modelAbove = ref(false)
const modelInput = ref<HTMLInputElement>()
const modelOptions = computed(() => props.llm.formModels.filter(m => m.toLowerCase().includes(modelFilter.value)))
function showModels(filter = '') {
  modelFilter.value = filter.trim().toLowerCase()
  modelIndex.value = -1
  const rect = modelInput.value?.getBoundingClientRect()
  modelAbove.value = !!rect && window.innerHeight - rect.bottom < 280 && rect.top > window.innerHeight - rect.bottom
  modelOpen.value = true
}
function chooseModel(model: string) {
  props.llm.myLlmForm.model = model
  modelOpen.value = false
}
function modelKey(event: KeyboardEvent) {
  if (event.isComposing) return
  const key = event.key
  if (key === 'ArrowDown' || key === 'ArrowUp') {
    if (!modelOpen.value) showModels()
    const n = modelOptions.value.length
    if (!n) return
    event.preventDefault()
    modelIndex.value = key === 'ArrowDown' ? (modelIndex.value + 1) % n : (modelIndex.value <= 0 ? n - 1 : modelIndex.value - 1)
    nextTick(() => document.getElementById('model-option-' + modelIndex.value)?.scrollIntoView({block:'nearest'}))
  } else if (modelOpen.value && key === 'Escape') {
    event.preventDefault()
    modelOpen.value = false
  } else if (modelOpen.value && key === 'Enter') {
    event.preventDefault()
    const selected = modelOptions.value[modelIndex.value]
    if (selected) chooseModel(selected)
    else modelOpen.value = false
  }
}
const advancedSummary = computed(() => {
  const { contextWindow, effort } = props.llm.myLlmForm
  const size = contextWindow ? `${contextWindow.toLocaleString()} Token` : '自动'
  const level = effortLevels.find(e => e.value === (effort || 'medium'))?.label || effort
  return `上下文 ${size} · 推理强度 ${level}`
})
</script>

<template>
  <section class="connection-workspace" data-settings-category="model" aria-label="模型连接">
    <PanelState v-if="llm.myLlmError" kind="error" title="读取模型配置失败" :message="llm.myLlmError" @retry="llm.loadMyLlm" />
    <PanelState v-else-if="!active" kind="loading" title="正在读取模型配置…" />

    <div v-if="active" class="connection-columns">
      <article class="connection-panel model-card">
        <header class="active-connection">
          <div class="source-row">
            <span class="source-icon"><RIcon :name="hasSource ? 'sparkles' : 'link-2'" :size="23" /></span>
            <div class="source-info">
              <span class="source-label">当前模型</span>
              <h2>{{ hasSource ? (sourceModel || '尚未选择模型') : '尚未连接模型' }}</h2>
            </div>
            <div v-if="hasSource" class="source-meta">
              <span>{{ sourceName }}</span>
              <span>{{ free ? '平台免费额度' : '个人 API Key' }}<code v-if="active.maskedKey && !free">{{ active.maskedKey }}</code></span>
            </div>
            <p v-else class="source-meta">缺少可用凭据</p>
          </div>
          <template v-if="free">
            <dl class="quota" aria-label="平台免费额度">
              <div><dt>今日剩余请求</dt><dd>{{ llm.freeRemainingRequests.toLocaleString() }}</dd></div>
              <div><dt>今日剩余 Token</dt><dd>{{ llm.freeRemainingTokens.toLocaleString() }}</dd></div>
              <div><dt>每分钟上限</dt><dd>{{ free.ratePerMinute }} 次</dd></div>
            </dl>
            <p class="billing-note">免费用量含预留的请求。请求中断或上游未返回用量时，按预留值计入。</p>
          </template>
        </header>

        <form method="post" class="connection-form" aria-labelledby="connection-fields" @submit.prevent="llm.saveMyLlm">
          <header class="form-heading">
            <h2 id="connection-fields">个人连接配置</h2>
            <span v-if="llm.settingsDirty" class="draft-state" role="status">草稿未保存</span>
          </header>
          <fieldset class="connection-fields" :disabled="llm.myLlmSaving || llm.myLlmLoading">
            <legend class="sr-only">个人连接参数</legend>

            <div class="field">
              <label for="model-provider">模型厂商</label>
              <ProviderPicker :model-value="llm.myLlmForm.provider" :providers="providerOptions"
                :active-id="hasSource ? (free?.provider || active.provider) : undefined"
                :disabled="llm.myLlmSaving || llm.myLlmLoading" @change="changeProvider" />
              <small v-if="providerNote && ['kimi','bailian','mimo','gemini','openai'].includes(llm.myLlmForm.provider)">{{ providerNote }}</small>
            </div>

            <div v-if="llm.myLlmForm.provider === 'custom'" class="field">
              <label for="model-url">接口地址</label>
              <input id="model-url" v-model="llm.myLlmForm.customBaseUrl" name="baseUrl" type="url" required placeholder="https://example.com/v1" spellcheck="false" autocapitalize="none" autocomplete="off" />
            </div>

            <div class="field">
              <div class="label-line">
                <label for="model-key">API Key</label>
                <button v-if="canClearKey" type="button" class="text-button danger" @click="llm.doClearMyKey">清除已存密钥</button>
              </div>
              <input id="model-key" v-model="llm.myLlmForm.apiKey" name="apiKey" type="password" :placeholder="llm.mySelectedSaved?.hasKey && !llm.mySelectedSaved.keyUnreadable ? '留空沿用已保存的密钥' : '输入个人 API Key'" autocomplete="off" spellcheck="false" autocapitalize="none" />
              <span v-if="llm.mySelectedSaved?.keyUnreadable" class="error-text" role="alert">原密钥无法解密，请输入新密钥后保存。</span>
            </div>

            <div class="field">
              <div class="label-line">
                <label for="model-id">模型标识</label>
                <small v-if="llm.formModels.length > 1">共 {{ llm.formModels.length }} 个可选模型</small>
              </div>
              <div class="input-actions">
                <div class="model-picker">
                  <input id="model-id" ref="modelInput" v-model="llm.myLlmForm.model" name="model" role="combobox"
                    aria-autocomplete="list" aria-controls="my-model-options" :aria-expanded="modelOpen && !!llm.formModels.length"
                    :aria-activedescendant="modelOpen && modelIndex >= 0 ? 'model-option-' + modelIndex : undefined"
                    placeholder="输入或选择模型标识" spellcheck="false" autocapitalize="none" autocomplete="off"
                    @click="showModels()" @input="showModels(($event.target as HTMLInputElement).value)"
                    @blur="modelOpen = false" @keydown="modelKey" />
                  <button v-if="llm.formModels.length" type="button" class="model-toggle" tabindex="-1"
                    aria-label="展开全部模型" :aria-expanded="modelOpen" aria-controls="my-model-options"
                    @mousedown.prevent @click="modelOpen ? modelOpen = false : (modelInput?.focus(), showModels())">
                    <RIcon :name="modelOpen ? 'chevron-up' : 'chevron-down'" :size="16" />
                  </button>
                  <div v-if="modelOpen && llm.formModels.length" id="my-model-options" role="listbox"
                    aria-label="可选模型" class="model-options" :class="{ above: modelAbove }" @mousedown.prevent>
                    <div v-for="(m,i) in modelOptions" :id="'model-option-' + i" :key="m" role="option"
                      :aria-selected="llm.myLlmForm.model === m" :class="{ highlighted: modelIndex === i }"
                      @click="chooseModel(m)">{{ m }}</div>
                    <small v-if="!modelOptions.length">没有匹配项，可直接使用输入的模型标识。</small>
                  </div>
                </div>
                <button type="button" class="sk-btn" :disabled="!!llm.listHint || llm.myModelsLoading || llm.myLlmTesting" @click="llm.fetchMyModels">
                  <RIcon name="refresh-cw" :size="15" :class="{ fetching: llm.myModelsLoading }" />
                  {{ llm.myModelsLoading ? '获取中…' : '获取模型列表' }}
                </button>
              </div>
              <small v-if="llm.listHint">{{ llm.listHint }}</small>
              <small v-else-if="llm.connectionDirty && !llm.formModels.length">可先获取模型列表，选好后一起保存。</small>
            </div>

            <details class="advanced">
              <summary>
                <RIcon name="sliders-horizontal" :size="16" />
                <span>高级参数</span>
                <small class="summary-meta">{{ advancedSummary }}</small>
                <RIcon name="chevron-down" class="chevron" :size="16" />
              </summary>
              <div class="advanced-fields">
                <div class="field">
                  <label for="model-window">上下文窗口（Token）</label>
                  <input id="model-window" v-model="llm.myLlmForm.contextWindow" name="window" type="number" min="1" step="1" :placeholder="llm.myContextWindowHint" />
                  <div class="presets" role="group" aria-label="上下文窗口预设">
                    <button v-for="option in windowOptions" :key="option.value" type="button" :aria-pressed="llm.myLlmForm.contextWindow === option.value" @click="llm.myLlmForm.contextWindow = option.value">{{ option.label }}</button>
                    <button type="button" :aria-pressed="llm.myLlmForm.contextWindow === ''" @click="llm.myLlmForm.contextWindow = ''">自动</button>
                  </div>
                  <small v-if="llm.windowOfModel(llm.myLlmForm.model)">上游声明 {{ llm.formatWindow(llm.windowOfModel(llm.myLlmForm.model)) }}</small>
                </div>
                <fieldset class="effort">
                  <legend>推理强度</legend>
                  <div class="effort-levels">
                    <label v-for="e in effortLevels" :key="e.value" :class="{ active: (llm.myLlmForm.effort || 'medium') === e.value }">
                      <input type="radio" name="effort" :value="e.value" :checked="(llm.myLlmForm.effort || 'medium') === e.value" @change="llm.myLlmForm.effort = e.value" />
                      {{ e.label }}
                    </label>
                  </div>
                  <small>仅对支持推理强度的模型生效。</small>
                </fieldset>
              </div>
            </details>
          </fieldset>

          <div v-if="llm.myLlmTest && !llm.modelDirty" class="test-result" :class="{ bad: !llm.myLlmTest.ok }" role="status">
            <strong>{{ llm.myLlmTest.ok ? '测试通过' : '测试失败' }}</strong>
            <span v-if="llm.myLlmTest.ok">已收到模型回复 · {{ llm.myLlmTest.durationMs }} ms</span>
            <span v-else>{{ llm.myLlmTest.error || '未能完成连接测试' }}</span>
            <small v-if="llm.myLlmTest.ok && llm.myLlmTest.currentModelAvailable === false">返回的模型清单中没有 {{ llm.myLlmTest.currentModel || '当前模型' }}。</small>
            <small v-else-if="llm.myLlmTest.hint">{{ llm.myLlmTest.hint }}</small>
          </div>

          <div class="connect-actions">
            <div class="connect-btns">
              <button type="submit" class="sk-btn sk-btn-primary" :disabled="llm.myLlmSaving || llm.myLlmLoading">
                <RIcon name="save" :size="16" />{{ llm.myLlmSaving ? '保存中…' : '保存配置' }}
              </button>
              <button type="button" class="sk-btn" :disabled="!hasSource || llm.modelDirty || llm.myLlmTesting || llm.myLlmSaving || llm.myLlmLoading" aria-describedby="model-test-hint" @click="llm.doTestMyLlm">
                <RIcon name="activity" :size="16" />{{ llm.myLlmTesting ? '测试中…' : '测试连接' }}
              </button>
            </div>
            <small id="model-test-hint">
              <span v-if="llm.modelDirty">请先保存连接再测试。</span>
              <span v-else-if="llm.settingsDirty">测试使用已保存的参数。</span>
              测试会发起真实模型请求，可能消耗额度。
            </small>
          </div>
        </form>
      </article>

      <aside class="auxiliary">
        <details id="web-search" class="model-card search-settings" :open="hasSource || !!searchTeam" tabindex="-1" aria-labelledby="model-search-title">
          <summary>
            <RIcon name="globe" :size="20" />
            <h2 id="model-search-title">联网检索</h2>
            <small class="search-state">{{ searchOn ? '已开启' : '未开启' }}</small>
            <RIcon name="chevron-down" class="chevron" :size="16" />
          </summary>
          <div class="search-body">
            <div v-if="searchTeam" class="team-search-rule">
              <div class="switch-line">
                <div><strong>{{ searchTeam.name }}</strong><small>{{ searchTeam.allowed ? '本组允许联网检索' : '本组未开放检索' }}</small></div>
                <el-switch v-if="searchTeam.canManage" aria-label="允许本组使用联网检索"
                  :model-value="searchTeam.allowed" :disabled="platformBlocked || llm.myWebSearchSaving || llm.myLlmSaving"
                  @change="allowTeam($event === true)" />
              </div>
              <small v-if="searchTeam.canManage && !platformBlocked">仅影响本组主机，成员仍需自行开启并使用个人密钥。</small>
              <button v-if="searchTeam.canManage && searchTeam.mode !== 'INHERIT' && !platformBlocked"
                type="button" class="text-button" :disabled="llm.myWebSearchSaving || llm.myLlmSaving"
                @click="activeTeamId && llm.changeTeamWebSearch(activeTeamId, 'INHERIT')">恢复平台默认</button>
            </div>
            <div class="switch-line">
              <span>{{ searchOn ? '个人检索已开启' : '个人检索未开启' }}</span>
              <el-switch aria-label="允许在会话中使用联网检索" :model-value="searchOn"
                aria-describedby="web-search-billing" :disabled="!active.webSearchSupported || !searchAllowed || llm.myWebSearchSaving || llm.myLlmSaving"
                @change="llm.toggleMyWebSearch($event === true)" />
            </div>
            <p v-if="!searchAllowed" class="notice">
              {{ platformBlocked ? '平台已统一关闭检索，请联系平台管理员。' : searchTeam?.canManage
                ? '先开启本组权限，再开启个人检索。' : '请联系组长或平台管理员开放联网检索。' }}
            </p>
            <RouterLink v-if="active.webSearchPlatformAdmin" class="text-button platform-policy"
              :to="{ name:'permissions', query:{tab:'policies'}, hash:'#web-search-policy' }">管理平台检索策略</RouterLink>
            <div v-if="active.webSearchSupported" class="search-key-box">
              <small>DeepSeek 搜索密钥</small>
              <button type="button" class="text-button" :disabled="llm.myWebSearchSaving" @click="llm.clearSearchCredential">清除检索密钥</button>
              <code>{{ active.webSearchMaskedKey || '已配置' }}</code>
            </div>
            <form method="post" aria-label="保存搜索密钥" @submit.prevent="llm.saveMyWebSearchKeyValue">
              <label for="model-search-key">个人 DeepSeek 搜索 API Key</label>
              <input id="model-search-key" v-model="llm.myWebSearchKey" name="searchKey" type="password" required autocomplete="off" spellcheck="false" maxlength="2048" :placeholder="active.webSearchSupported ? '输入新密钥以替换' : '输入 DeepSeek API Key'" />
              <button type="submit" class="sk-btn" :disabled="llm.myWebSearchSaving || !llm.myWebSearchKey.trim()">{{ llm.myWebSearchSaving ? '保存中…' : '保存搜索密钥' }}</button>
            </form>
            <small id="web-search-billing">检索成功按个人 DeepSeek 账号计费。</small>
          </div>
        </details>

        <div class="model-card references">
          <details class="security-tips" open>
            <summary>
              <RIcon name="shield-check" :size="20" />
              <h2>安全与使用说明</h2>
              <RIcon name="chevron-down" class="chevron" :size="16" />
            </summary>
            <ul>
              <li>各厂商的 API Key 独立加密存储，切换厂商不会覆盖已存密钥。</li>
              <li>可手动输入模型标识，也可点击「获取模型列表」向厂商查询。</li>
              <li>开启联网检索后，助手遇到未知错误码时可自动查找相关文档。</li>
            </ul>
          </details>
          <details v-if="active.userConfigured || (isAdmin && active.globalImportAvailable)" class="maintenance">
            <summary>
              <RIcon name="folder-cog" :size="20" />
              <h2>配置管理</h2>
              <small v-if="llm.savedProviders.length">{{ llm.savedProviders.length }} 家厂商</small>
              <RIcon name="chevron-down" class="chevron" :size="16" />
            </summary>
            <div class="maintenance-body">
              <template v-if="llm.savedProviders.length">
                <span class="muted">可单独清空一家厂商的配置。</span>
                <ul class="saved-providers" aria-label="已保存配置的厂商">
                  <li v-for="p in llm.savedProviders" :key="p.id" :class="{ active: p.active }">
                    <div class="saved-info">
                      <b>{{ p.displayName }}<small v-if="p.active">当前使用</small></b>
                      <small :title="p.summary">{{ p.summary }}</small>
                    </div>
                    <button type="button" class="sk-btn sk-btn-danger saved-clear" :disabled="llm.myLlmSaving" :aria-label="`清空 ${p.displayName} 配置`" @click="llm.doResetMyProvider(p.id)">清空</button>
                  </li>
                </ul>
              </template>
              <p v-if="active.userConfigured" class="muted">清空我的模型配置会移除<b>所有</b>厂商的密钥、模型与参数。</p>
              <div class="maintenance-acts">
                <button v-if="active.userConfigured" type="button" class="sk-btn sk-btn-danger" :disabled="llm.myLlmSaving" @click="llm.doResetMyLlm">清空我的模型配置</button>
                <button v-if="isAdmin && active.globalImportAvailable && !active.userConfigured" type="button" class="sk-btn" :disabled="llm.myLlmSaving" @click="llm.doImportGlobal">导入旧全局配置</button>
              </div>
            </div>
          </details>
        </div>
      </aside>
    </div>
  </section>
</template>

<style scoped>
.connection-workspace {
  container:model-connection / inline-size;
  min-width:0;
  color:var(--text);
  overflow-wrap:anywhere;
}
.connection-columns {
  --space:clamp(20px,2cqi,24px);
  --surface:linear-gradient(125deg, color-mix(in srgb, var(--bg-card) 52%, transparent), transparent 80%), var(--accent-soft);
  --selected-shadow:inset 0 1px 0 color-mix(in srgb, var(--bg-card) 80%, transparent), 0 2px 6px color-mix(in srgb, var(--accent) 8%, transparent);
  display:grid;
  grid-template-columns:minmax(0,1fr) clamp(310px,35%,460px);
  gap:var(--rz-gap,20px);
  align-items:start;
}
.model-card {
  min-width:0;
  border:1px solid var(--border);
  border-radius:16px;
  background:var(--bg-card);
  box-shadow:var(--rz-shadow);
}
.connection-panel { container:connection-panel / inline-size; }
h2,p,dl,dd,fieldset,ul { margin:0; }
h2 { font-size:18px; line-height:1.45; font-weight:600; }
small,.muted,.notice,.billing-note,.source-label { font-size:13px; line-height:1.55; color:var(--text-muted); }
code { font:13px/1.5 var(--font-mono); }
fieldset { margin:0; border:0; padding:0; min-width:0; }
summary,.label-line,.form-heading,.input-actions,.connect-actions,.connect-btns,.switch-line,.search-key-box {
  display:flex; align-items:center; gap:8px 10px;
}
.label-line,.form-heading,.connect-actions,.switch-line,.search-key-box { flex-wrap:wrap; justify-content:space-between; }

/* 生效信息只读，编辑厂商、模型时保持当前连接可见。 */
.connection-workspace .connection-panel.model-card .active-connection {
  padding:var(--space);
  border:0;
  border-bottom:1px solid var(--border);
  border-radius:15px 15px 0 0;
  box-shadow:none;
  background:linear-gradient(110deg, var(--accent-soft), color-mix(in srgb, var(--accent-soft) 20%, var(--bg-card)));
}
.source-row { display:grid; grid-template-columns:auto minmax(0,1fr) fit-content(42%); align-items:center; gap:14px; }
.source-icon {
  display:grid; place-items:center; width:46px; height:46px;
  color:var(--accent); background:color-mix(in srgb, var(--bg-card) 72%, transparent);
  border:1px solid color-mix(in srgb, var(--accent-border) 70%, transparent);
  border-radius:13px; box-shadow:var(--selected-shadow);
}
.source-info { min-width:0; }
.source-info h2 { margin-top:2px; }
.source-meta { min-width:0; display:grid; gap:3px; text-align:end; font-size:13px; color:var(--text-muted); }
.source-meta span:first-child { color:var(--text); font-size:14px; font-weight:500; }
.source-meta code { display:inline-block; max-width:100%; margin-inline-start:6px; }
.quota { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:12px; margin-top:18px; }
.quota dt { font-size:13px; color:var(--text-muted); }
.quota dd { font:600 17px/1.5 var(--font-mono); font-variant-numeric:tabular-nums; }
.billing-note { margin-top:10px; }

.connection-form { display:grid; grid-template-columns:minmax(0,1fr); gap:18px; padding:var(--space); }
.draft-state {
  font-size:13px; color:var(--warn-text,var(--warn)); background:var(--warn-soft);
  padding:2px 9px; border-radius:7px;
}
.connection-fields,.field,.advanced-fields,.search-body form {
  display:grid; grid-template-columns:minmax(0,1fr); min-width:0; gap:8px;
}
.connection-fields,.advanced-fields { gap:18px; }
label,legend,summary { font-weight:500; font-size:14px; color:var(--text); }
input:not([type=radio]),select {
  min-width:0; width:100%; min-height:40px; box-sizing:border-box;
  font:inherit; color:var(--text); background:var(--bg-input);
  border:1px solid var(--border-strong); border-radius:9px; padding:0 12px;
  transition:border-color .16s,box-shadow .16s;
}
select { text-overflow:ellipsis; padding-inline-end:32px; }
.input-actions { align-items:stretch; }
.model-picker { position:relative; min-width:0; flex:1 1 0; }
.model-picker #model-id { padding-right:40px; text-overflow:ellipsis; }
.model-picker .model-toggle { position:absolute; inset:0 0 0 auto; width:40px; background:none; border:0; color:var(--text-secondary); cursor:pointer; }
.model-options {
  position:absolute; inset:calc(100% + 5px) 0 auto; z-index:20; max-height:min(264px,38dvh);
  overflow:auto; overscroll-behavior:contain; background:var(--surface); border:1px solid var(--border);
  padding:5px; border-radius:10px; box-shadow:0 8px 24px #14234420;
}
.model-options.above { inset:auto 0 calc(100% + 5px); }
.model-options [role=option],.model-options small { display:block; padding:9px 10px; overflow-wrap:anywhere; font:13px/1.5 var(--font-mono); border-radius:6px; }
.model-options [role=option] { cursor:pointer; }
.model-options [aria-selected=true] { color:var(--accent); font-weight:600; }
.model-options [role=option]:hover,.model-options .highlighted { background:var(--bg-subtle); }
.input-actions button { flex:none; }
.connection-workspace .sk-btn { min-height:38px; }
.input-actions .sk-btn { min-width:136px; }
.presets,.effort-levels,.maintenance-acts { display:flex; flex-wrap:wrap; gap:7px; }
.presets button,.effort-levels label {
  display:inline-flex; align-items:center; justify-content:center; gap:6px;
  min-width:0; max-width:100%; min-height:32px; padding:4px 10px;
  background:var(--bg-subtle); border:1px solid var(--border); border-radius:8px;
  font:inherit; font-size:13px; color:var(--text-secondary); cursor:pointer;
  transition:border-color .16s,color .16s,box-shadow .16s;
}
.presets button[aria-pressed=true],.effort-levels label.active {
  background:var(--surface); border-color:var(--accent-border); color:var(--accent);
  box-shadow:var(--selected-shadow); font-weight:600;
}
.text-button {
  border:0; background:transparent; border-radius:5px; padding:0 4px;
  font:inherit; font-size:13px; cursor:pointer;
}
.danger,.error-text { color:var(--danger-text,var(--danger)); }
.error-text { font-size:13px; }

summary { list-style:none; cursor:pointer; }
summary::-webkit-details-marker { display:none; }
summary > .rz-i:first-child { color:var(--accent); }
summary small { font-weight:400; }
.chevron { flex:none; color:var(--text-muted); transition:transform .18s ease; }
details[open] > summary .chevron { transform:rotate(180deg); }
.advanced { border:1px solid var(--border); border-radius:11px; background:var(--bg-subtle); }
.advanced summary { padding:12px 14px; }
.advanced summary span { flex:none; }
.advanced .summary-meta { margin-inline-start:auto; text-align:end; }
.advanced-fields {
  background:var(--bg-card); border-radius:0 0 10px 10px;
  padding:16px; border-top:1px solid var(--border);
}
.effort legend { margin-bottom:8px; }
.effort-levels input { margin:0; accent-color:var(--accent); }
.effort small { display:block; margin-top:8px; }
.connect-actions { padding-top:18px; border-top:1px solid var(--border); }
.connect-btns { flex-wrap:wrap; }
#model-test-hint { flex:1 1 230px; text-align:end; }
#model-test-hint span { display:block; color:var(--text); }
.test-result {
  display:flex; flex-wrap:wrap; align-items:baseline; gap:4px 10px;
  padding:12px 14px; border-radius:9px;
  background:var(--success-soft); color:var(--success-text,var(--success));
}
.test-result.bad { background:var(--danger-soft); color:var(--danger-text,var(--danger)); }
.test-result small { color:inherit; }

.auxiliary { display:grid; grid-template-columns:minmax(0,1fr); gap:var(--rz-gap,20px); min-width:0; }
.auxiliary summary { padding:var(--space); }
.auxiliary h2 { flex:1; }
.auxiliary summary small { flex:none; }
.search-settings[open] .search-state { display:none; }
.search-body,.maintenance-body {
  display:grid; grid-template-columns:minmax(0,1fr); gap:14px;
  padding:0 var(--space) var(--space);
}
.search-key-box { border-radius:10px; padding:11px 13px; background:var(--bg-subtle); }
.search-body form button { justify-self:start; }
.security-tips ul {
  display:grid; gap:10px; padding:0 var(--space) var(--space) calc(var(--space) + 18px);
  color:var(--text-muted); line-height:1.65;
}
.security-tips li::marker { color:var(--accent); }
.maintenance { border-top:1px solid var(--border); }
.saved-providers { list-style:none; padding:0; display:grid; grid-template-columns:minmax(0,1fr); gap:8px; }
.saved-providers li {
  display:flex; align-items:center; gap:8px; padding:10px;
  border:1px solid var(--border); border-radius:10px;
}
.saved-providers li.active { border-color:var(--accent-border); background:var(--surface); }
.saved-info { flex:1; min-width:0; display:grid; gap:2px; }
.saved-info b { font-size:14px; }
.saved-info b small { color:var(--accent); margin-inline-start:8px; font-weight:500; }
.saved-info > small { font-family:var(--font-mono); overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.saved-clear { flex:none; }
.sr-only { position:absolute; width:1px; height:1px; overflow:hidden; clip-path:inset(50%); white-space:nowrap; }
:where(button,summary,input,select,details[tabindex]):focus-visible { outline:2px solid var(--accent); outline-offset:2px; }
@media (hover:hover) {
  .text-button:hover:not(:disabled) { background:var(--danger-soft); }
  summary:hover,.presets button:hover,.effort-levels label:hover { color:var(--accent); border-color:var(--accent-border); }
  input:not([type=radio]):hover,select:hover { border-color:var(--accent-border); }
}
[data-motion=comfort] .fetching { animation:refresh-models .9s linear infinite; }
  [data-motion=comfort] details[open] > :not(summary) { animation:model-reveal .18s ease-out; }
@keyframes refresh-models { to { transform:rotate(360deg); } }
@keyframes model-reveal { from { opacity:0; transform:translateY(-4px); } }
@container model-connection (max-width:795px) {
  .connection-columns { grid-template-columns:minmax(0,1fr); }
}
@container model-connection (max-width:480px) {
  .connection-columns { --space:16px; }
}
@container connection-panel (min-width:720px) {
  .advanced-fields { grid-template-columns:repeat(2,minmax(0,1fr)); }
}
@container connection-panel (max-width:560px) {
  .source-row { grid-template-columns:auto minmax(0,1fr); gap:6px 12px; }
  .source-meta { grid-column:2; display:flex; align-items:baseline; flex-wrap:wrap; gap:2px 8px; text-align:start; }
  #model-test-hint { flex-basis:100%; text-align:start; }
}
@container connection-panel (max-width:420px) {
  .input-actions { flex-direction:column; }
  .model-picker { flex:auto; }
  .input-actions > button { width:100%; }
  .connect-btns { width:100%; }
  .connect-btns button { flex:1 1 auto; }
  .advanced summary { display:grid; grid-template-columns:auto minmax(0,1fr) auto; gap:4px 8px; }
  .advanced .summary-meta { grid-area:2/1/3/-1; margin:0; text-align:start; }
  .quota { grid-template-columns:1fr; gap:4px; }
  .quota > div { display:flex; align-items:baseline; justify-content:space-between; gap:6px; }
}
@media (pointer:coarse) {
  input:not([type=radio]),select { min-height:44px; font-size:1rem; }
  .connection-workspace .sk-btn,.presets button,.effort-levels label { min-height:40px; }
}
.team-search-rule { display:grid; gap:9px; padding:12px; background:var(--bg-subtle); border:1px solid var(--border-faint); border-radius:11px }
.team-search-rule strong { display:block; overflow-wrap:anywhere; font-weight:600; color:var(--text) }
.team-search-rule small { display:block; font-size:12.5px; color:var(--text-muted); line-height:1.6 }
.team-search-rule button, .platform-policy { justify-self:start; color:var(--accent); font-size:13px; }
</style>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { toUserMessage } from '@/api/http'
import type { useSettingsSubagents } from '@/composables/useSettingsSubagents'
import PanelState from '@/components/panel/PanelState.vue'
import RIcon from '@/ridge/RIcon.vue'

const props = defineProps<{
  subs: ReturnType<typeof useSettingsSubagents>
  models: string[]
  highlight: boolean
  refreshModels?: () => Promise<void>
}>()
const limits = [
  { key:'max', id:'sub-max', label:'并行子专家', unit:'个', min:1, max:8, default:4 },
  { key:'rounds', id:'sub-rounds', label:'每位子专家轮次', unit:'轮', min:2, max:12, default:4 },
  { key:'depth', id:'sub-depth', label:'继续向下派发', unit:'层', min:0, max:2, default:0 },
] as const
const staleModels = computed(() => props.subs.sub.models.filter(m => !props.models.includes(m)))
const refreshing = ref(false)
const refreshError = ref('')
const refreshed = ref(false)
// 刚进入设置时，父页可能只提供本地已保存的一个模型。
const staleLabel = computed(() => props.models.length && (!props.refreshModels || refreshed.value)
  ? '已不在可用列表' : '已保存 · 目录待核对')
watch(() => props.models, () => {
  if (!refreshing.value) {
    refreshed.value = false
    refreshError.value = ''
  }
})

async function refresh() {
  if (!props.refreshModels || refreshing.value || !props.subs.sub.enabled || props.subs.subSaving) return
  refreshError.value = ''
  refreshed.value = false
  refreshing.value = true
  try {
    await props.refreshModels()
    refreshed.value = true
  } catch (error) {
    refreshError.value = toUserMessage(error, '刷新模型列表失败，请稍后重试')
  } finally {
    refreshing.value = false
  }
}
</script>
<template>
  <section data-settings-category="execution" class="subagents" :class="{ 'card-flash': highlight }" aria-labelledby="sub-title">
    <header>
      <span class="mark"><RIcon name="users-round" :size="22" /></span>
      <div class="heading">
        <h2 id="sub-title">子专家</h2>
        <p>主助手可以把排查任务分给子专家并行处理，再汇总结果。设置仅对当前账号生效。</p>
      </div>
      <label v-if="subs.subReady && !subs.subError" class="toggle">
        <span>{{ subs.sub.enabled ? '开启' : '关闭' }}</span>
        <input v-model="subs.sub.enabled" class="setting-switch" type="checkbox" role="switch"
          :disabled="subs.subSaving" aria-label="启用子专家" />
      </label>
    </header>
    <PanelState v-if="subs.subError" kind="error" title="读取子专家设置失败" :message="subs.subError" @retry="subs.loadSubagents" />
    <PanelState v-else-if="!subs.subReady" kind="loading" title="正在读取子专家设置…" />
    <template v-else>
      <fieldset v-if="subs.sub.enabled" class="settings-grid" :disabled="subs.subSaving">
        <section class="model-assignment">
          <div class="model-heading">
            <h3>模型分配</h3>
            <button v-if="refreshModels" class="link-btn refresh" type="button" aria-label="刷新模型列表"
              :aria-busy="refreshing" :disabled="refreshing || subs.subSaving" @click="refresh">
              <RIcon name="refresh-cw" :size="15" />{{ refreshing ? '正在刷新…' : '刷新模型列表' }}
            </button>
          </div>
          <p v-if="refreshError" role="alert">{{ refreshError }}</p>
          <p v-else-if="refreshing" role="status">正在读取已保存连接的模型列表…</p>
          <p v-else-if="refreshed" role="status">{{ models.length ? '模型列表已刷新，共 ' + models.length + ' 个可选模型。' : '已刷新，当前连接未返回可选模型。' }}</p>
          <p v-else-if="refreshModels">刷新可查看已保存连接提供的模型。</p>
          <fieldset class="strategy" :class="{ auto: subs.sub.autoModel }">
            <legend class="sr-only">选择模型分配方式</legend>
            <label><input v-model="subs.sub.autoModel" type="radio" name="sub-model-policy" :value="false" />固定模型</label>
            <label><input v-model="subs.sub.autoModel" type="radio" name="sub-model-policy" :value="true" />按任务选模型</label>
          </fieldset>
          <div v-if="!subs.sub.autoModel" class="fixed">
            <label for="sub-model">子专家使用的模型</label>
            <select id="sub-model" v-model="subs.sub.model" :title="subs.sub.model || '跟随主模型'">
              <option value="">跟随主模型</option>
              <option v-if="subs.sub.model && !models.includes(subs.sub.model)" :value="subs.sub.model">{{ subs.sub.model }}（当前）</option>
              <option v-for="model in models" :key="model" :value="model">{{ model }}</option>
            </select>
            <p v-if="subs.sub.model && !models.includes(subs.sub.model)" class="stale">{{ subs.sub.model }} · {{ staleLabel }}</p>
          </div>
          <fieldset v-else class="model-pool">
            <legend>授权模型 · 已选 {{ subs.sub.models.length }} / 20</legend>
            <p v-if="!subs.sub.models.length">当前沿用{{ subs.sub.model || '主模型' }}。</p>
            <p v-else-if="subs.sub.models.length >= 20">已达上限，取消一个模型后可重新选择。</p>
            <p v-else>主助手会从勾选的模型中为每个任务选择模型。</p>
            <div v-if="models.length || staleModels.length" class="pool-options">
              <label v-for="model in models" :key="model">
                <input v-model="subs.sub.models" type="checkbox" :value="model"
                  :disabled="subs.sub.models.length >= 20 && !subs.sub.models.includes(model)" />
                <span>{{ model }}</span>
              </label>
              <label v-for="model in staleModels" :key="'old-'+model">
                <input v-model="subs.sub.models" type="checkbox" :value="model" />
                <span>{{ model }} <small class="stale">{{ staleLabel }}</small></span>
              </label>
            </div>
          </fieldset>
          <p v-if="!models.length && !refreshing" class="catalog-tip">可在「模型连接」配置并保存可用模型。</p>
        </section>
        <section class="limits">
          <h3>运行限制</h3>
          <div v-for="field in limits" :key="field.key" class="limit">
            <div>
              <label :for="field.id">{{ field.label }}</label>
              <button v-if="subs.sub[field.key] !== field.default" type="button" class="link-btn"
                :aria-label="'恢复默认' + field.label" @click="subs.sub[field.key] = field.default">恢复默认</button>
            </div>
            <select :id="field.id" v-model.number="subs.sub[field.key]">
              <option v-for="offset in (field.max - field.min + 1)" :key="offset" :value="field.min + offset - 1">
                {{ field.min + offset - 1 }} {{ field.unit }}
              </option>
            </select>
          </div>
          <p class="usage"><RIcon name="info" :size="16" />提高并行数、轮次或派发层数，可能增加模型用量和费用。</p>
        </section>
      </fieldset>
      <p v-else class="disabled-tip"><RIcon name="info" :size="16" />开启后可分配模型并设置运行限制。子专家会额外调用模型，可能产生费用。</p>
      <footer>
        <button type="button" class="sk-btn sk-btn-primary" :disabled="!subs.subDirty || subs.subSaving" @click="subs.saveSubagents">
          {{ subs.subSaving ? '正在保存…' : '保存子专家设置' }}
        </button>
        <span v-if="subs.saveError" role="alert">{{ subs.saveError }}</span>
        <span v-else-if="subs.subDirty" role="status">有未保存的修改</span>
      </footer>
    </template>
  </section>
</template>
<style scoped>
.subagents {
  container: subs / inline-size;
  min-width: 0;
  color: var(--text);
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: var(--shell-radius);
  box-shadow: var(--rz-shadow);
  overflow-wrap: anywhere;
  accent-color: var(--accent);
  font-size: 14px;
}
h2, h3, p, fieldset { margin: 0; }
h2 { font-size: 18px; }
h3 { font-size: 16px; }
fieldset { min-width: 0; padding: 0; border: 0; }
header, .toggle, .model-heading, .limit, .limit > div, footer { display: flex; align-items: center; gap: 10px; }
header, .settings-grid, .disabled-tip, footer { padding: 22px 24px; }
header { gap: 14px; border-bottom: 1px solid var(--border); }
.mark {
  display: grid;
  place-items: center;
  flex: none;
  width: 42px;
  height: 42px;
  border-radius: 12px;
  background: var(--accent-soft);
  color: var(--accent);
}
p, small, .toggle, .link-btn, footer span { font-size: 13px; line-height: 1.65; color: var(--text-muted); }
.heading { flex: 1; }
.heading p { margin-top: 3px; }
.toggle, select, input { cursor: pointer; }
.toggle:has(:checked), .link-btn:not(:disabled) { color: var(--accent); }
.settings-grid { display: grid; grid-template-columns: minmax(0, 1.5fr) minmax(286px, 1fr); gap: 28px; }
.model-assignment { min-width: 0; }
.model-heading { justify-content: space-between; flex-wrap: wrap; gap: 4px 8px; }
.refresh { min-height: 32px; gap: 6px; margin: -4px 0; }
.strategy {
  position: relative;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  padding: 4px;
  margin: 15px 0;
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  border-radius: 12px;
}
.strategy::before {
  content: '';
  position: absolute;
  inset: 4px auto 4px 4px;
  width: calc(50% - 4px);
  border-radius: 8px;
  background: linear-gradient(115deg, var(--bg-card), color-mix(in srgb, var(--accent-soft) 65%, var(--bg-card)));
  box-shadow: inset 0 0 0 1px var(--accent-border), 0 2px 5px color-mix(in srgb, var(--accent) 8%, transparent);
}
.strategy.auto::before { transform: translateX(100%); }
.strategy label, .pool-options label {
  position: relative;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 8px;
  border-radius: 8px;
  color: var(--text-secondary);
  cursor: pointer;
}
.strategy label { justify-content: center; }
.strategy label:has(:checked), .pool-options label:has(:checked) { color: var(--accent); font-weight: 550; }
.strategy label:has(:focus-visible), .pool-options label:has(:focus-visible) { outline: 2px solid var(--accent); }
.strategy input, .pool-options input { margin: 0; flex: none; width: 15px; height: 15px; }
.fixed label, .model-pool legend { font-weight: 550; padding: 0; }
select {
  box-sizing: border-box;
  min-width: 0;
  max-width: 100%;
  padding: 6px 9px;
  border: 1px solid var(--border-strong);
  border-radius: 9px;
  background: var(--bg-input);
  font: inherit;
  color: var(--text);
  text-overflow: ellipsis;
}
#sub-model { width: 100%; margin-top: 7px; }
.fixed p, .catalog-tip, .model-heading + p, .pool-options { margin-top: 8px; }
.model-pool p { margin-top: 4px; }
.pool-options {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 210px), 1fr));
  gap: 4px;
  max-height: 230px;
  overflow-y: auto;
  padding: 2px;
}
.pool-options span { min-width: 0; }
.pool-options label:hover { background: var(--bg-hover); }
.pool-options label:has(:checked) { background: var(--accent-soft); }
.pool-options label:has(:disabled), select:disabled, input:disabled { cursor: not-allowed; color: var(--text-faint); }
.stale { color: var(--rz-orange); }
.limits { min-width: 0; border-inline-start: 1px solid var(--border); padding-inline-start: 26px; }
.limits h3 { margin-bottom: 6px; }
.limit { padding-block: 10px; justify-content: space-between; }
.limit + .limit { border-top: 1px solid var(--border-faint); }
.limit > div { flex-wrap: wrap; gap: 2px 6px; }
.limit select { width: 84px; flex: none; }
.limit .link-btn { padding: 3px; }
.usage, .disabled-tip { display: flex; align-items: flex-start; gap: 8px; }
.usage { margin-top: 6px; }
.usage .rz-i, .disabled-tip .rz-i { flex: none; margin-top: 3px; color: var(--accent); }
.sr-only { position: absolute; clip-path: inset(50%); width: 1px; height: 1px; overflow: hidden; }
footer { flex-wrap: wrap; gap: 8px 14px; border-top: 1px solid var(--border); padding-block: 15px; }
[role=alert] { color: var(--danger-text); }
[data-motion=comfort] .strategy::before { transition: transform .23s var(--ui-ease); }
[data-motion=comfort] .strategy label, [data-motion=comfort] .pool-options label {
  transition: color .16s, background-color .16s;
}
[data-motion=comfort] .refresh[aria-busy=true] .rz-i { animation: refreshing 1s linear infinite; }
@keyframes refreshing { to { transform: rotate(360deg); } }
@container subs (max-width: 740px) {
  header, .settings-grid, .disabled-tip, footer { padding: 16px; }
  .settings-grid { grid-template-columns: minmax(0, 1fr); gap: 20px; }
  .limits { padding: 16px 0 0; border-inline-start: 0; border-top: 1px solid var(--border); }
}
@container subs (max-width: 480px) {
  .mark { display: none; }
  header { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: 6px 10px; }
  .heading { display: contents; }
  .heading p { grid-column: 1 / -1; }
  .toggle { grid-row: 1; grid-column: 2; }
  .strategy label { gap: 5px; padding: 8px 3px; font-size: 13px; }
}
</style>

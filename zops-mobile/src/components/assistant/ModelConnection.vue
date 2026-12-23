<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, tell, useAction } from '../../lib/state'
import { ask } from '../../lib/ui'
import type { AiConfig } from '../../lib/assistant/runtime'
import { THINK_OPTIONS } from '../../lib/assistant/scenarios'

const props = defineProps<{ config: AiConfig; disabled: boolean }>()
const emit = defineEmits<{ updated: [value: AiConfig] }>()
const client = api()
const { busy, error, run } = useAction()
const provider = ref(''), model = ref(''), key = ref(''), base = ref(''), effort = ref(''), context = ref('')
const models = ref<string[]>([]), filter = ref(''), result = ref(''), searchKey = ref('')
const choices = computed(() => props.config.providers || [])
const selected = computed(() => choices.value.find(p => p.id === provider.value))
const saved = computed(() => props.config.savedByUser?.saved[provider.value])
const active = computed(() => props.config.savedByUser?.provider || props.config.provider || choices.value[0]?.id || '')
const custom = computed(() => provider.value === 'custom')
const visible = computed(() => models.value.filter(m => m.toLowerCase().includes(filter.value.trim().toLowerCase())))
const dirty = computed(() => provider.value !== active.value || !!key.value.trim() ||
  model.value.trim() !== (saved.value?.model ?? props.config.model ?? '') ||
  base.value.trim() !== (saved.value?.customBaseUrl || '') ||
  effort.value !== (saved.value?.effort || '') || Number(context.value) !== (saved.value?.contextWindow || 0))
function reset(id: string) {
  provider.value = id
  const own = saved.value
  model.value = own?.model ?? (id === active.value && !props.config.freeModel?.usingFree ? props.config.model || '' : '')
  base.value = own?.customBaseUrl || ''
  context.value = own?.contextWindow ? String(own.contextWindow) : ''
  effort.value = own?.effort || ''
  key.value = filter.value = result.value = error.value = ''
  models.value = []
}
watch(() => props.config, () => { reset(active.value); searchKey.value = '' }, { immediate: true })
watch([base, key], () => { models.value = []; filter.value = '' })
watch([model, base, key, effort, context], () => { result.value = '' })
function target() {
  if (!provider.value) throw Error('请选择模型厂商')
  const apiKey = key.value.trim()
  const customBaseUrl = base.value.trim()
  if (custom.value && !customBaseUrl) throw Error('请填写接口地址')
  if (!apiKey && custom.value && customBaseUrl !== saved.value?.customBaseUrl) throw Error('更换地址后请重新输入密钥')
  if (!apiKey && !saved.value?.hasKey && !(active.value === provider.value && props.config.hasKey && !props.config.freeModel?.usingFree))
    throw Error('请填写个人 API Key')
  if (apiKey && !client.base.startsWith('https:')) throw Error('请通过 HTTPS 连接服务器后再提交密钥')
  return { provider: provider.value, apiKey: apiKey || undefined, customBaseUrl: custom.value ? customBaseUrl : undefined }
}
function list() {
  void run(async () => {
    result.value = ''
    const data = await client.post<{ok:boolean;models:string[];error?:string}>('/llm/my/models',
      props.config.freeModel?.usingFree && !dirty.value ? null : target(), 70000)
    if (!data.ok) throw Error(data.error || '获取模型失败')
    models.value = data.models
    filter.value = ''
    if (!models.value.length) result.value = '厂商未返回模型，可手动填写标识。'
  })
}
function save() {
  void run(async () => {
    const connection = target()
    if (!model.value.trim()) throw Error('请选择或输入模型标识')
    const count = Number(context.value)
    if (!Number.isSafeInteger(count) || count < 0 || count > 2147483647) throw Error('上下文窗口应为正整数或留空')
    if (!(await ask('保存模型配置？', (selected.value?.displayName || provider.value) + ' · ' + model.value.trim() +
      '，将同步到当前账号网页版。', '确认保存'))) return
    const data = await client.post<AiConfig>('/llm/my', {
      ...connection, model: model.value.trim(), effort: effort.value, contextWindow: count
    })
    key.value = ''
    emit('updated',data)
    tell('模型配置已保存')
  })
}
function test() {
  void run(async () => {
    if (dirty.value) throw Error('请先保存修改再测试')
    if (!(await ask('测试连接？','将向已保存的模型发送一条消息，可能消耗额度。','开始测试'))) return
    result.value = ''
    const r = await client.post<{ok:boolean;durationMs:number;error?:string;hint?:string;models?:string[]}>('/llm/my/test',null,70000)
    if (r.models) models.value = r.models
    if (!r.ok) throw Error([r.error || '连接失败', r.hint].filter(Boolean).join(' '))
    result.value = '测试通过 · ' + r.durationMs + ' ms ' + (r.hint || '')
  })
}
function clearKey() {
  void run(async () => {
    const target = provider.value
    const name = selected.value?.displayName || target
    const note = target === 'custom' ? '自定义接口地址也会清除。' : ''
    if (!(await ask('清除 ' + name + ' 密钥？',note + '网页版也会同步清除。其他厂商配置不变。','清除密钥',true))) return
    emit('updated',await client.post<AiConfig>('/llm/my/clear-key?provider=' + encodeURIComponent(target)))
    tell('已清除 ' + name + ' 密钥')
  })
}
function updateSearch(remove: boolean) {
  void run(async () => {
    if (!remove && !client.base.startsWith('https:')) throw Error('提交密钥需要 HTTPS')
    if (!(await ask(remove?'清除搜索密钥？':'保存搜索密钥？','将同步到网页版的 DeepSeek 联网检索设置。','确认',remove))) return
    const path='/llm/my/web-search/key'
    const data = remove ? await client.remove<AiConfig>(path) : await client.post<AiConfig>(path,{apiKey:searchKey.value.trim()})
    searchKey.value=''
    emit('updated',data)
    tell('搜索配置已更新')
  })
}
</script>

<template>
  <fieldset class="stack model-config" :disabled="disabled || busy">
    <label v-if="choices.length">模型厂商
      <select :value="provider" @change="reset(($event.target as HTMLSelectElement).value)">
        <option v-for="p in choices" :key="p.id" :value="p.id" :disabled="!p.usable && p.id !== 'custom'">{{ p.displayName }}{{ config.savedByUser?.saved[p.id]?.hasKey ? ' · 已存密钥' : '' }}</option>
      </select>
    </label>
    <label v-if="custom">接口地址<input v-model="base" type="url" placeholder="https://…/v1" autocomplete="off" /></label>
    <small v-else-if="selected?.baseUrl" class="ai-muted">{{ selected.baseUrl }}</small>
    <label>个人 API Key<input v-model="key" autocomplete="new-password" type="password" maxlength="1024"
      :placeholder="saved?.maskedKey ? saved.maskedKey + ' · 留空沿用' : '输入当前厂商的密钥'" /></label>
    <button v-if="!dirty && saved?.hasKey" class="text-link red" @click="clearKey">清除已存密钥</button>
    <div class="between"><b>模型标识</b><button class="text-link" @click="list">获取可用模型</button></div>
    <input v-model="model" aria-label="模型标识" autocapitalize="none" autocomplete="off" placeholder="手动输入或从下方选择" />
    <div v-if="models.length" class="stack">
      <input v-model="filter" type="search" aria-label="搜索模型" :placeholder="'搜索全部 ' + models.length + ' 个模型'" />
      <div class="model-results">
        <button v-for="v in visible" :key="v" class="pick-row" :class="{active:v===model}" :aria-pressed="v===model" @click="model=v">{{ v }}</button>
        <small v-if="!visible.length">没有匹配的模型</small>
      </div>
    </div>
    <details>
      <summary>高级参数 · {{ context || '自动窗口' }} · {{ THINK_OPTIONS.find(o=>o.value===effort)?.label || '默认强度' }}</summary>
      <div class="stack">
        <label>上下文窗口（Token）<input v-model="context" inputmode="numeric" placeholder="留空自动识别" /></label>
        <label>账号默认思考强度<select v-model="effort"><option value="">默认</option>
          <option v-for="o in THINK_OPTIONS" :key="o.value" :value="o.value">{{o.label}}</option>
        </select></label>
      </div>
    </details>
    <div class="model-actions">
      <button class="btn primary" :disabled="!dirty" @click="save">保存配置</button>
      <button class="btn" :disabled="dirty || !(config.hasKey || config.freeModel?.usingFree)" @click="test">测试连接</button>
    </div>
    <small v-if="dirty" class="ai-muted">保存后同步到网页版，再测试连接。</small>
    <details>
      <summary>联网检索 · {{ config.webSearchMaskedKey ? '已存搜索密钥' : '未配置个人密钥' }}</summary>
      <label>DeepSeek 搜索密钥<input v-model="searchKey" type="password" autocomplete="new-password" :placeholder="config.webSearchMaskedKey || '独立于模型密钥'" /></label>
      <div class="model-actions">
        <button class="btn" :disabled="dirty || !searchKey.trim()" @click="updateSearch(false)">保存搜索密钥</button>
        <button v-if="config.webSearchMaskedKey" class="btn" :disabled="dirty" @click="updateSearch(true)">清除搜索密钥</button>
      </div>
    </details>
    <small v-if="busy" role="status">正在处理…</small>
    <small v-if="error" role="alert" class="red">{{ error }}</small>
    <small v-else-if="result" role="status">{{ result }}</small>
  </fieldset>
</template>
<style scoped>
.model-config { margin:0; padding:0; min-width:0; border:0; overflow-wrap:anywhere; }
.model-config summary { padding:10px 0; font-weight:600; }
.model-actions { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:10px; }
.model-results { max-height: min(26dvh,220px); overflow:auto; overscroll-behavior:contain; }
.model-results button { width:100%; text-align:left; overflow-wrap:anywhere; }
.model-config input,.model-config select { width:100%; min-width:0; }
</style>

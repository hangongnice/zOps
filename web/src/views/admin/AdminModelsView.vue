<script setup lang="ts">
import { useDraftGuard } from '@/composables/useDraftGuard'
import ProviderPicker from '@/components/settings/ProviderPicker.vue' 
import '@/styles/pages/system-models.css'
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import ResourceHeading from "@/components/panel/ResourceHeading.vue"
import { fmtNum } from '@/utils/format'
import { toErrorText } from '@/api/http'
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { getAdminModels, type AdminModelsOverview } from '@/api/admin'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import {
  clearFreeLlmKey,
  getFreeLlmConfig,
  getLlmConfig,
  testFreeLlmConfig,
  updateFreeLlmConfig,
  type FreeLlmTestResult,
  type FreeModelAdminView,
  type LlmConfig,
} from '@/api/llm'

const loading = ref(true)
let requestVersion = 0
const error = ref('')
const data = ref<AdminModelsOverview | null>(null)

async function load() {
  const version = ++requestVersion
  loading.value = true
  error.value = ''
  try {
    const r = await getAdminModels()
    if (version !== requestVersion) return
    if (r.code === 0) {
      data.value = r.data
    } else if (r.code === 403) {
      error.value = '只有管理员可以查看模型管理。'
    } else {
      error.value = r.message || '加载模型管理失败'
    }
  } catch (e) {
    if (version !== requestVersion) return
    error.value = toErrorText(e, '加载模型管理失败')
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

function quotaPct(used: number, limit: number): number {
  if (!limit) return 0
  return Math.min(100, Math.round((used / limit) * 100))
}

function quotaLevel(used: number, limit: number): string {
  const pct = quotaPct(used, limit)
  if (pct >= 95) return 'danger'
  if (pct >= 80) return 'warn'
  return 'ok'
}

const ownKeyCount = computed(
  () => (data.value?.users || []).filter((u) => u.hasOwnKey).length
)

const completeCount = computed(
  () => (data.value?.users || []).filter((u) => u.complete).length
)

const userKeyword = ref('')
const userModeFilter = ref<'all' | 'own' | 'free' | 'incomplete'>('all')
const filteredModelUsers = computed(() => {
  const list = data.value?.users || []
  const kw = userKeyword.value.trim().toLowerCase()
  return list.filter((u) => {
    if (userModeFilter.value === 'own' && !u.hasOwnKey) return false
    if (userModeFilter.value === 'free' && u.hasOwnKey) return false
    if (userModeFilter.value === 'incomplete' && (u.complete || !u.hasOwnKey)) return false
    if (!kw) return true
    return `${u.username} ${u.nickname || ''} ${u.provider || ''} ${u.model || ''}`.toLowerCase().includes(kw)
  })
})

function pickProvider(id: string) {
  if (freeForm.provider === id) return
  freeForm.provider = id
  onProviderChange()
}

// ---------------- 平台免费模型配置 ----------------

const llm = ref<LlmConfig | null>(null)
const freeLlm = ref<FreeModelAdminView | null>(null)
const freeLoading = ref(false)
const freeSaving = ref(false)
const freeTesting = ref(false)
const freeTestResult = ref<FreeLlmTestResult | null>(null)
const freeForm = reactive({
  enabled: false,
  provider: 'deepseek',
  model: '',
  apiKey: '',
  customBaseUrl: '',
  dailyRequests: 0,
  dailyTokens: 0,
  ratePerMinute: 0,
})

const freeProviderOptions = computed(() => {
  const list = llm.value?.providers || []
  const options = list.length ? list : [{ id: 'deepseek', displayName: 'DeepSeek' }]
  return options.map(p => ({
    id: p.id, displayName: p.displayName, usable: true, unreadable: false,
    saved: !!(savedProviders.value[p.id]?.maskedKey ||
      (p.id === freeLlm.value?.config.provider && freeLlm.value.config.maskedKey)),
  }))
})

/** 各厂商分别存着的模型与 Key（只回掩码）。后端放在响应顶层，不在 config 里。 */
const savedProviders = computed(() => freeLlm.value?.providers || {})

/** 下拉里选中厂商的 Key 掩码；后端没回这份映射时退回当前生效的配置。 */
const providerMaskedKey = computed(() => {
  const saved = savedProviders.value[freeForm.provider]
  if (saved) return saved.maskedKey
  return freeForm.provider === freeLlm.value?.config.provider
    ? freeLlm.value?.config.maskedKey || ''
    : ''
})

/** 切换厂商：回填那个厂商已保存的模型与地址，并清空待填的 Key 输入。 */
function onProviderChange() {
  const saved = savedProviders.value[freeForm.provider]
  freeForm.apiKey = ''
  freeForm.model = saved?.model || ''
  freeForm.customBaseUrl = saved?.customBaseUrl || ''
  freeTestResult.value = null
}

function applyFreeSnapshot(view: FreeModelAdminView) {
  freeLlm.value = view
  const c = view.config
  Object.assign(freeForm, {
    enabled: c.enabled,
    provider: c.provider || 'deepseek',
    model: c.model || '',
    apiKey: '',
    customBaseUrl: c.customBaseUrl || '',
    dailyRequests: Number(c.dailyRequests) || 0,
    dailyTokens: Number(c.dailyTokens) || 0,
    ratePerMinute: Number(c.ratePerMinute) || 0,
  })
}

async function testFreeLlm() {
  if (!freeForm.model.trim()) {
    ElMessage.warning('请先填写模型名')
    return
  }
  freeTesting.value = true
  freeTestResult.value = null
  try {
    const r = await testFreeLlmConfig({
      provider: freeForm.provider,
      model: freeForm.model.trim(),
      apiKey: freeForm.apiKey.trim(),
      customBaseUrl: freeForm.customBaseUrl.trim(),
    })
    if (r.code === 0) {
      freeTestResult.value = r.data
      if (r.data.ok) {
        ElMessage.success(
          `${freeForm.provider === 'custom' ? '自定义渠道' : freeForm.provider} 连接正常，${r.data.durationMs ?? 0} ms`
        )
      } else {
        ElMessage.error(r.data.error || '测试未通过')
      }
    } else {
      ElMessage.error(r.message)
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '测试连接失败'))
  } finally {
    freeTesting.value = false
  }
}

/** 上次测试的结论：成功给模型数和回复，失败给原因和排查提示。 */
const freeTestHint = computed(() => {
  const t = freeTestResult.value
  if (!t) return ''
  if (t.ok) {
    const parts = [
      `连接正常：${t.currentModel || freeForm.model}`,
      t.hint || '',
      t.count ? `${t.count} 个可用模型` : '',
      t.durationMs ? `${t.durationMs} ms` : '',
    ].filter(Boolean)
    return parts.join('，') + (t.chatReply ? `；模型回复「${t.chatReply}」` : '')
  }
  return ['测试未通过：' + (t.error || '未知原因'), t.hint || ''].filter(Boolean).join(' ')
})

/** 平台模型配置是否读取成功：没读成功时保存等于用默认值覆盖线上配置。 */
const freeLoaded = ref(false)
const freeDirty = computed(() => {
  const c = freeLlm.value?.config
  return !!c && (freeForm.apiKey !== '' || freeForm.enabled !== c.enabled ||
    freeForm.provider !== (c.provider || 'deepseek') || freeForm.model !== (c.model || '') ||
    freeForm.customBaseUrl !== (c.customBaseUrl || '') ||
    (['dailyRequests','dailyTokens','ratePerMinute'] as const).some(k => freeForm[k] !== (Number(c[k]) || 0)))
})
const freeLoadError = ref('')

useDraftGuard({free: () => freeDirty.value}, () => freeLoaded.value)

async function loadFreeLlm() {
  freeLoaded.value = false
  freeLoading.value = true
  freeLoadError.value = ''
  try {
    const [f, l] = await Promise.all([getFreeLlmConfig(), getLlmConfig()])
    if (f.code !== 0) {
      freeLoadError.value = f.message || '读取平台模型配置失败'
      return
    }
    applyFreeSnapshot(f.data)
    if (l.code === 0) llm.value = l.data
    freeLoaded.value = true
  } catch (e) {
    freeLoadError.value = toErrorText(e, '读取平台模型配置失败')
  } finally {
    freeLoading.value = false
  }
}

async function saveFreeLlm() {
  if (!freeLoaded.value) {
    ElMessage.warning('平台模型配置尚未加载完成，请重新加载后再保存')
    return
  }
  if (freeForm.enabled) {
    if (!freeForm.provider) {
      ElMessage.warning('请选择厂商')
      return
    }
    if (freeForm.provider === 'custom' && !freeForm.customBaseUrl.trim()) {
      ElMessage.warning('使用自定义厂商时必须填写接口地址')
      return
    }
    if (!freeForm.model.trim()) {
      ElMessage.warning('请填写模型名')
      return
    }
    if (!freeForm.apiKey.trim() && !providerMaskedKey.value) {
      ElMessage.warning('请填写 API Key')
      return
    }
    if (freeForm.dailyRequests <= 0 || freeForm.dailyTokens <= 0 || freeForm.ratePerMinute <= 0) {
      ElMessage.warning('三项限额都必须大于 0')
      return
    }
  }

  freeSaving.value = true
  try {
    const r = await updateFreeLlmConfig({
      ...freeForm,
      apiKey: freeForm.apiKey.trim() || undefined,
    })
    if (r.code === 0) {
      applyFreeSnapshot(r.data)
      ElMessage.success('免费模型配置已保存')
      load()
    } else {
      ElMessage.error(r.message)
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    freeSaving.value = false
  }
}

async function doClearFreeKey() {
  const active = freeForm.provider === freeLlm.value?.config.provider
  const name =
    freeProviderOptions.value.find((p) => p.id === freeForm.provider)?.displayName ||
    freeForm.provider
  try {
    await ElMessageBox.confirm(
      active
        ? '清除后，使用平台免费模型的普通用户将无法调用 AI，直至重新配置 Key 并启用该模型。确定继续吗？'
        : `只清除「${name}」保存的 Key，不影响当前正在使用的厂商。确定继续吗？`,
      active ? '清除免费模型 Key' : `清除「${name}」的 Key`,
      { type: 'warning', confirmButtonText: '确定清除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    if (freeSaving.value) return
    freeSaving.value = true
    const r = await clearFreeLlmKey(freeForm.provider)
    if (r.code === 0) {
      applyFreeSnapshot(r.data)
      freeTestResult.value = null
      ElMessage.success('已清除')
      load()
    } else {
      ElMessage.error(r.message)
    }
  } catch (e) {
    ElMessage.error(toErrorText(e, '清除失败'))
  } finally { freeSaving.value = false }
}

function refreshAll() {
  if (freeDirty.value && !window.confirm('刷新将丢弃未保存的免费模型设置，确定刷新？')) return
  void load(); void loadFreeLlm()
}

onMounted(() => {
  load()
  loadFreeLlm()
})
</script>

<template>
  <div class="sk-page models-workspace">
    <RefreshProgress :pending="loading && !!data" />
    <div class="sk-body" :aria-busy="loading">
      <ResourceHeading title="模型管理">
        <template #badge>
              <span v-if="data" class="am-pill" :class="{ ok: freeLlm?.config.enabled }">
                <i aria-hidden="true" />{{ freeLlm?.config.enabled ? '平台免费模型运行中' : '免费模型未启用' }}
              </span>
              <span v-if="data" class="am-pill">自有 Key {{ ownKeyCount }} / {{ data.users.length }}</span></template>
        <template #meta>统一管理团队版公共大模型凭据、单人日限额策略，并巡检全员模型接入状态</template>
        <template #actions>
        <div class="am-hero-actions">
          <button class="sk-btn" :disabled="freeSaving || freeLoading" @click="refreshAll">刷新</button>
        </div></template>
      </ResourceHeading>

      <PanelState v-if="loading && !data" kind="loading" title="正在读取数据…" />
      <PanelState v-else-if="error" kind="error" title="模型管理读取失败" :message="error" @retry="load" />

      <template v-else-if="data">
        <div class="top-grid">
          <!-- 免费模型配置 -->
          <PanelCard
            title="平台免费模型"
            hint="所有未配置个人 API Key 的用户默认使用这套模型"
          >
            <template #actions>
              <span v-if="freeDirty" class="am-pill">草稿未保存</span>
              <span v-else-if="freeLoaded" class="am-pill">{{ freeLlm?.config.maskedKey ? '已配置密钥' : '未配置密钥' }}</span>
            </template>
            <label class="free-switch">
              <span>启用平台免费模型</span>
              <input v-model="freeForm.enabled" type="checkbox" role="switch" :disabled="!freeLoaded || freeSaving" />
            </label>
            <div class="free-form">
              <div class="free-field field am-picker">
                <span id="model-provider-label">模型厂商</span>
                <ProviderPicker aria-labelledby="model-provider-label" :model-value="freeForm.provider" :providers="freeProviderOptions"
                  :active-id="freeLlm?.config.enabled ? freeLlm.config.provider : undefined"
                  :disabled="!freeLoaded || freeLoading || freeSaving || freeTesting" @change="pickProvider" />
              </div>

              <label v-if="freeForm.provider === 'custom'" class="free-field">
                <span>自定义接口地址</span>
                <input
                  v-model="freeForm.customBaseUrl"
                  class="ipt"
                  placeholder="https://example.com/v1"
                />
              </label>

              <label class="free-field">
                <span>API Key</span>
                <input
                  v-model="freeForm.apiKey"
                  class="ipt"
                  type="password"
                  :placeholder="
                    providerMaskedKey
                      ? `已配置（${providerMaskedKey}），留空不改动`
                      : '未配置 Key'
                  "
                />
              </label>

              <label class="free-field">
                <span>模型</span>
                <input v-model="freeForm.model" class="ipt" placeholder="例如 deepseek-chat" />
              </label>

              <div class="free-limits">
                <label class="free-field">
                  <span>每人每天请求数</span>
                  <input
                    v-model.number="freeForm.dailyRequests"
                    class="ipt"
                    type="number"
                    min="1"
                  />
                </label>
                <label class="free-field">
                  <span>每人每天 Token</span>
                  <input
                    v-model.number="freeForm.dailyTokens"
                    class="ipt"
                    type="number"
                    min="1"
                  />
                </label>
                <label class="free-field">
                  <span>每人每分钟请求</span>
                  <input
                    v-model.number="freeForm.ratePerMinute"
                    class="ipt"
                    type="number"
                    min="1"
                  />
                </label>
              </div>
            </div>

            <PanelState
              v-if="freeLoadError"
              kind="error"
              title="读取平台模型配置失败"
              :message="freeLoadError"
              @retry="loadFreeLlm"
            />

            <div class="free-actions">
              <span v-if="freeLoading" class="free-loading">加载中…</span>
              <button
                v-if="providerMaskedKey"
                class="sk-btn"
                :disabled="freeSaving || freeTesting"
                @click="doClearFreeKey"
              >
                清除 Key
              </button>
              <button
                class="sk-btn"
                :disabled="freeSaving || freeLoading || freeTesting"
                @click="testFreeLlm"
              >
                {{ freeTesting ? '测试中…' : '测试连接' }}
              </button>
              <button
                class="sk-btn sk-btn-primary"
                :disabled="freeSaving || freeLoading || freeTesting || !freeLoaded"
                @click="saveFreeLlm"
              >
                {{ freeSaving ? '保存中…' : '保存配置' }}
              </button>
            </div>
            <p v-if="freeTestHint" class="free-test-hint" :class="{ bad: freeTestResult && !freeTestResult.ok }">
              {{ freeTestHint }}
            </p>
          </PanelCard>

          <!-- 今日用量：平台合计与单人额度分开，限额按人发放 -->
          <PanelCard title="今日用量" hint="平台免费模型">
            <div class="today-grid">
              <div class="today-item">
                <span class="today-n">{{ fmtNum(data.today.requests) }}</span>
                <span class="today-k">请求数（平台合计）</span>
              </div>
              <div class="today-item">
                <span class="today-n">{{ fmtNum(data.today.tokens) }}</span>
                <span class="today-k">Token（平台合计）</span>
              </div>
            </div>

            <div class="quota-block">
              <div class="quota-head">
                <span>最高个人用量占比（请求）</span>
                <span>{{ fmtNum(data.today.maxUserRequests) }} / {{ data.free.dailyRequests > 0 ? fmtNum(data.free.dailyRequests) : '未设上限' }}</span>
              </div>
              <div class="quota-track">
                <div class="quota-fill"
                  :class="quotaLevel(data.today.maxUserRequests, data.free.dailyRequests)"
                  :style="{ width: quotaPct(data.today.maxUserRequests, data.free.dailyRequests) + '%' }" />
              </div>
            </div>

            <div class="quota-block">
              <div class="quota-head">
                <span>最高个人用量占比（Token）</span>
                <span>{{ fmtNum(data.today.maxUserTokens) }} / {{ data.free.dailyTokens > 0 ? fmtNum(data.free.dailyTokens) : '未设上限' }}</span>
              </div>
              <div class="quota-track">
                <div class="quota-fill"
                  :class="quotaLevel(data.today.maxUserTokens, data.free.dailyTokens)"
                  :style="{ width: quotaPct(data.today.maxUserTokens, data.free.dailyTokens) + '%' }" />
              </div>
            </div>
          </PanelCard>
        </div>

        <!-- 用户配置 -->
        <PanelCard
          title="用户模型配置"
          :hint="`共 ${data.users.length} 个账号，其中 ${ownKeyCount} 个配置了自有 Key，${completeCount} 个配置完整`"
          flush
        >
          <template #actions>
            <div class="am-filter-pills">
              <button type="button" :class="{ on: userModeFilter === 'all' }" @click="userModeFilter = 'all'">全部</button>
              <button type="button" :class="{ on: userModeFilter === 'own' }" @click="userModeFilter = 'own'">自有 Key</button>
              <button type="button" :class="{ on: userModeFilter === 'free' }" @click="userModeFilter = 'free'">免费模型</button>
              <button type="button" :class="{ on: userModeFilter === 'incomplete' }" @click="userModeFilter = 'incomplete'">未配齐</button>
            </div>
            <input v-model="userKeyword" type="search" class="am-search" placeholder="搜索用户或模型…" aria-label="搜索用户模型配置" />
          </template>
          <PanelState
            v-if="!filteredModelUsers.length"
            kind="empty"
            title="暂无用户"
            message="新建用户后会出现在这里"
          />
          <el-table v-else :data="filteredModelUsers" style="width: 100%">
            <el-table-column label="用户" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">
                <div class="uname">{{ row.nickname || row.username }}</div>
                <div class="ulogin">{{ row.username }}</div>
              </template>
            </el-table-column>
            <el-table-column label="自有 Key" width="140">
              <template #default="{ row }">
                <PanelStatus
                  :status="row.hasOwnKey ? 'active' : 'none'"
                  :label="row.hasOwnKey ? '已配置' : '用平台免费模型'"
                />
              </template>
            </el-table-column>
            <el-table-column label="厂商" width="140" show-overflow-tooltip>
              <template #default="{ row }">{{ row.provider || '—' }}</template>
            </el-table-column>
            <el-table-column label="模型" min-width="180" show-overflow-tooltip>
              <template #default="{ row }"><span class="mono">{{ row.model || '—' }}</span></template>
            </el-table-column>
            <el-table-column label="联网搜索" width="110">
              <template #default="{ row }">
                <PanelStatus
                  :status="row.webSearch ? 'enabled' : 'disabled'"
                  :label="row.webSearch ? '已开启' : '关闭'"
                />
              </template>
            </el-table-column>
            <el-table-column label="状态" width="130">
              <template #default="{ row }">
                <PanelStatus
                  :status="!row.hasOwnKey ? 'none' : row.complete ? 'ok' : 'failed'"
                  :label="!row.hasOwnKey ? '未使用自有密钥' : row.complete ? '可用' : '配置不完整'"
                />
              </template>
            </el-table-column>
          </el-table>
        </PanelCard>
      </template>
    </div>
  </div>
</template>

<style scoped>
.am-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  padding: 16px 20px;
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: linear-gradient(120deg, color-mix(in srgb, var(--accent-soft) 55%, var(--bg-card)) 0%, var(--bg-card) 60%);
  box-shadow: var(--shadow-card);
}
.am-hero-left { display: flex; align-items: center; gap: 14px; min-width: 0; }
.am-hero-ico {
  width: 44px;
  height: 44px;
  flex: none;
  border-radius: 11px;
  background: linear-gradient(135deg, var(--accent) 0%, #3b82f6 100%);
  color: #fff;
  display: grid;
  place-items: center;
  box-shadow: 0 6px 14px rgb(0 94 235 / 0.22);
}
.am-hero-title { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.am-hero-title h1 { margin: 0; font-size: 18px; font-weight: 650; color: var(--text); }
.am-hero-left p { margin: 4px 0 0; font-size: 12.5px; color: var(--text-muted); }
.am-hero-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.am-pill { display: inline-flex; align-items: center; gap: 5px; padding: 2px 9px; border-radius: 999px; background: var(--bg-card); border: 1px solid var(--border); color: var(--text-muted); font-size: 12px; font-weight: 500; }
.am-pill i { width: 6px; height: 6px; border-radius: 50%; background: var(--text-faint); }
.am-pill.ok { border-color: color-mix(in srgb, var(--success) 38%, transparent); background: var(--success-soft); color: var(--success); }
.am-pill.ok i { background: var(--success); }

 .am-picker{grid-column:1/-1;min-width:0}
.free-switch input{appearance:none;cursor:pointer;width:36px;height:20px;border-radius:12px;background:var(--border-strong);padding:3px;border:0}
.free-switch input:checked{background:var(--accent)}
.free-switch input::before{content:"";display:block;border-radius:50%;background:#fff;width:14px;height:14px;box-shadow:0 1px 4px #0002}
.free-switch input:checked::before{transform:translateX(16px)}
.free-switch input:disabled{cursor:not-allowed;opacity:.6}
.am-filter-pills { display: inline-flex; padding: 2px; border: 1px solid var(--border); border-radius: 6px; background: var(--bg-subtle); gap: 2px; }
.am-filter-pills button { height: 26px; padding: 0 9px; border: 1px solid transparent; border-radius: 4px; background: transparent; color: var(--text-muted); font: inherit; font-size: 12px; cursor: pointer; }
.am-filter-pills button.on { background: var(--bg-card); border-color: var(--accent-border); color: var(--accent); font-weight: 600; }
.am-search { width: 190px; height: 30px; padding: 0 10px; border: 1px solid var(--border-strong); border-radius: 6px; background: var(--bg-input); color: var(--text); font: inherit; font-size: 12.5px; }
.am-search:focus { outline: none; border-color: var(--accent); }

.free-switch {
  display:flex;
  justify-content:space-between;
  background:linear-gradient(118deg,var(--accent-soft),var(--bg-subtle) 70%,var(--bg-card));
  padding:12px 16px;
  border-radius:12px;
  align-items: center;
  gap: 8px;
  margin-bottom: 14px;
  font-size: var(--fs-sm);
  color: var(--text);
  cursor: pointer;
}

.free-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.free-field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.free-limits {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.free-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px solid var(--border);
}

.free-loading {
  margin-right: auto;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.free-test-hint {
  margin: 10px 0 0;
  font-size: var(--fs-xs);
  line-height: 1.6;
  color: var(--text-muted);
  word-break: break-word;
}

.free-test-hint.bad {
  color: var(--danger);
}

.ipt {
  width: 100%;
  height: 34px;
  padding: 0 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-sizing: border-box;
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--text);
  background: var(--bg-input);
  outline: none;
}

.ipt:focus {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px var(--accent-soft);
}

.status-row {
  display: inline-flex;
  gap: 6px;
  flex: none;
}

.top-grid {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(260px, 1fr);
  gap: 20px;
  align-items: start;
}

.today-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.today-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 16px;
  border: 1px solid var(--border-faint);
  border-radius: var(--r-md);
  background: var(--bg-inset);
}

.today-n {
  font-size: 28px;
  font-weight: var(--fw-num);
  font-family: var(--font-sans);
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
  line-height: 1.15;
  color: var(--text);
}

.today-k {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.quota-block {
  margin-top: 12px;
}

.quota-head {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.quota-track {
  height: 6px;
  border-radius: 3px;
  background: var(--bg-inset);
  overflow: hidden;
}

.quota-fill {
  height: 100%;
  border-radius: 3px;
  background: var(--success);
  transition: width var(--dur-base) var(--ease-out);
}

.quota-fill.warn { background: var(--warn); }
.quota-fill.danger { background: var(--danger); }

.mono {
  font-family: var(--font-mono);
}

.uname {
  font-weight: 600;
  color: var(--text);
}

.ulogin {
  margin-top: 2px;
  font-size: var(--fs-xs);
  font-family: var(--font-mono);
  color: var(--text-faint);
}

@media (max-width: 1100px) {
  .top-grid { grid-template-columns: minmax(0, 1fr); }
}
</style>

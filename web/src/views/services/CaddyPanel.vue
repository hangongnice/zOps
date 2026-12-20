<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import type { Host } from '@/api/host'
import { caddyState, saveCaddy, deleteCaddy, type CaddySite, type CaddyState } from '@/api/caddy'
import { toUserMessage } from '@/api/http'
import PanelCard from '@/components/panel/PanelCard.vue'
import ServiceBlockedStage from '@/components/panel/ServiceBlockedStage.vue'

const props = defineProps<{ host: Host }>()
const router = useRouter()
const state = ref<CaddyState | null>(null)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const notice = ref('')
const editing = ref(false)
const opened = ref(false)
const removingSite = ref<CaddySite | null>(null)
let sequence = 0
const form = reactive({
  name: '',
  domain: '',
  upstream: 'http://127.0.0.1:8080',
  scheme: 'https' as 'https' | 'http',
  revision: undefined as string | undefined,
})
const writable = computed(() => !!state.value?.ready && !!state.value.canWrite)
const notInstalled = computed(() => !!state.value && !state.value.installed)

/** 没装 Caddy 时跳到应用商店并带上当前主机，与 Nginx 未安装交互保持一致。 */
function goAppStore() {
  void router?.push({ name: 'apps', query: { hostId: String(props.host.id) } })
}
function close() {
  opened.value = false
  editing.value = false
  form.revision = undefined
}
function begin(site?: CaddySite) {
  removingSite.value = null
  editing.value = !!site
  Object.assign(
    form,
    site ?? { name: '', domain: '', upstream: 'http://127.0.0.1:8080', scheme: 'https', revision: undefined },
  )
  opened.value = true
  notice.value = ''
}
async function load() {
  const token = ++sequence
  const hostId = props.host.id
  loading.value = true
  error.value = ''
  state.value = null
  removingSite.value = null
  try {
    const value = await caddyState(hostId)
    if (token === sequence) state.value = value
  } catch (e) {
    if (token === sequence) error.value = toUserMessage(e, '读取Caddy状态失败')
  } finally {
    if (token === sequence) loading.value = false
  }
}
function confirmRemove(site: CaddySite) {
  if (saving.value || !writable.value) return
  close()
  removingSite.value = { ...site }
  error.value = ''
  notice.value = ''
}
async function remove() {
  const site = removingSite.value
  if (!site || saving.value || !writable.value) return
  const token = sequence,
    hostId = props.host.id
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    const value = await deleteCaddy(hostId, site)
    if (token !== sequence || props.host.id !== hostId) return
    state.value = value
    removingSite.value = null
    notice.value = '平台代理站点已撤下，配置校验通过并已重载Caddy。'
  } catch (e) {
    if (token === sequence) error.value = toUserMessage(e, '删除结果未确认，请刷新核对站点后再重试')
  } finally {
    if (token === sequence) saving.value = false
  }
}
async function save() {
  if (saving.value || !writable.value) return
  const token = sequence
  const hostId = props.host.id
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    const value = await saveCaddy(hostId, { ...form }, editing.value)
    if (token !== sequence || props.host.id !== hostId) return
    state.value = value
    close()
    notice.value = '上游已验证，配置校验通过并已重载Caddy。'
  } catch (e) {
    if (token === sequence) error.value = toUserMessage(e, '变更结果未确认，请刷新核对站点后再重试')
  } finally {
    if (token === sequence) saving.value = false
  }
}
watch(
  () => props.host.id,
  () => {
    close()
    saving.value = false
    notice.value = ''
    void load()
  },
  { immediate: true },
)
</script>

<template>
  <ServiceBlockedStage
    v-if="notInstalled && !loading && !error"
    title="未检测到 Caddy，请进入应用商店点击安装！"
    action-text="去应用商店安装"
    manual-hint="或手动安装：apt install caddy / dnf install caddy"
    :loading="loading"
    :columns="['站点名', '域名', '协议', '上游', '操作']"
    primary-ghost-label="新增反向代理"
    secondary-ghost-label="刷新"
    search-placeholder="搜索站点名 / 域名 / 上游"
    @action="goAppStore"
    @retry="load"
  />

  <PanelCard v-else>
    <section class="caddy-panel" aria-labelledby="caddy-heading" :aria-busy="loading || saving">
      <header class="caddy-toolbar">
        <div>
          <h2 id="caddy-heading">{{ host.name }} · {{ host.host }}</h2>
          <p v-if="state">
            {{ state.installed ? state.version || '已安装' : '未安装' }} · 服务：{{ state.active }} · 平台代理：{{
              state.sites.length
            }}个
          </p>
        </div>
        <div class="caddy-actions">
          <button type="button" class="sk-btn" :disabled="loading || saving" @click="load">刷新</button
          ><button type="button" class="sk-btn sk-btn-primary" :disabled="!writable || saving" @click="begin()">
            新增反向代理
          </button>
        </div>
      </header>
      <p v-if="loading" role="status">正在读取Caddy版本、服务状态与平台代理站点…</p>
      <p v-if="error" role="alert" class="caddy-error">{{ error }}</p>
      <p v-if="notice" role="status" class="caddy-notice">{{ notice }}</p>
      <template v-if="state">
        <p v-if="state.reason" class="caddy-hint">{{ state.reason }}</p>
        <p v-else-if="!state.canWrite" class="caddy-hint">当前账号无此主机的管理或部署权限，或实例未开启托管操作。</p>
        <p v-if="state.unknownFiles" class="caddy-hint">
          代理目录中有{{ state.unknownFiles }}个非平台代理配置，平台保留这些文件。
        </p>
      <div v-if="removingSite" class="caddy-form" role="region" aria-label="删除站点确认">
        <h3>撤下平台代理站点 {{ removingSite.name }}？</h3>
        <p class="caddy-hint">
          {{ removingSite.scheme }}://{{
            removingSite.domain
          }}
          将停止通过此配置提供代理。确认后会删除平台配置、校验并重载Caddy。
        </p>
        <div class="caddy-actions">
          <button type="button" class="sk-btn sk-btn-danger" :disabled="saving || !writable" @click="remove">
            {{ saving ? '删除并重载中…' : '确认删除并重载' }}</button
          ><button type="button" class="sk-btn" :disabled="saving" @click="removingSite = null">取消</button>
        </div>
      </div>
      <form v-if="opened" class="caddy-form" aria-labelledby="caddy-form-heading" @submit.prevent="save">
        <h3 id="caddy-form-heading">{{ editing ? '修改站点' : '新增反向代理站点' }}</h3>
        <label
          >站点名称<input
            v-model="form.name"
            name="name"
            required
            pattern="[a-z][a-z0-9-]{0,39}"
            maxlength="40"
            :readonly="editing"
            autocomplete="off"
            autocapitalize="none"
            :spellcheck="false"
            placeholder="web-app"
        /></label>
        <label
          >域名<input
            v-model="form.domain"
            name="domain"
            required
            maxlength="253"
            autocomplete="off"
            autocapitalize="none"
            :spellcheck="false"
            placeholder="app.example.com"
        /></label>
        <label
          >HTTP(S)上游<input
            v-model="form.upstream"
            name="upstream"
            type="url"
            required
            maxlength="300"
            autocomplete="off"
            autocapitalize="none"
            :spellcheck="false"
            placeholder="http://127.0.0.1:8080"
        /></label>
        <fieldset>
          <legend>站点协议</legend>
          <label class="caddy-radio"
            ><input v-model="form.scheme" type="radio" name="scheme" value="https" />HTTPS（Caddy自动管理证书）</label
          ><label class="caddy-radio"
            ><input v-model="form.scheme" type="radio" name="scheme" value="http" />HTTP</label
          >
        </fieldset>
        <p class="caddy-hint">
          保存会从此主机验证上游、校验完整配置并重载服务；失败会尝试恢复原配置。HTTPS域名需已解析到此主机并开放80/443端口。
        </p>
        <div class="caddy-actions">
          <button type="submit" class="sk-btn sk-btn-primary" :disabled="saving || !writable">
            {{ saving ? '校验并重载中…' : '保存、校验并重载' }}</button
          ><button type="button" class="sk-btn" :disabled="saving" @click="close">取消</button>
        </div>
      </form>
      <div v-if="state.sites.length" class="caddy-sites">
        <article v-for="site in state.sites" :key="site.name" class="caddy-site">
          <div>
            <h3>{{ site.name }}</h3>
            <p>{{ site.scheme }}://{{ site.domain }}</p>
            <p>上游：{{ site.upstream }}</p>
          </div>
          <div class="caddy-actions">
            <button type="button" class="sk-btn" :disabled="!writable || saving" @click="begin(site)">编辑</button
            ><button
              type="button"
              class="sk-btn sk-btn-danger"
              :disabled="!writable || saving"
              @click="confirmRemove(site)"
            >
              删除
            </button>
          </div>
        </article>
      </div>
      <p v-else-if="!opened && state.installed" class="caddy-empty">
        尚无平台代理站点。已有Caddy配置保持由原管理员维护。
      </p>
      </template>
    </section>
  </PanelCard>
</template>

<style scoped>
.caddy-panel {
  display: flex;
  flex-direction: column;
  gap: 1rem;
  color: var(--text);
}
.caddy-toolbar,
.caddy-actions,
.caddy-status,
.caddy-site {
  display: flex;
  align-items: center;
  gap: 0.75rem;
  flex-wrap: wrap;
}
.caddy-toolbar,
.caddy-site {
  justify-content: space-between;
}
h2,
h3,
p {
  margin: 0;
}
h2 {
  font-size: 1.15rem;
}
h3 {
  font-size: 1rem;
}
.caddy-toolbar p,
.caddy-site p,
.caddy-status,
.caddy-hint,
.caddy-empty {
  color: var(--text-muted);
  font-size: 0.875rem;
  line-height: 1.7;
  overflow-wrap: anywhere;
}
.caddy-status {
  padding: 0.75rem 1rem;
  background: var(--bg-subtle);
  border-radius: 8px;
}
.caddy-error {
  color: var(--danger-text, var(--danger));
  overflow-wrap: anywhere;
}
.caddy-notice {
  color: var(--success-text, var(--success));
}
.caddy-form,
.caddy-site {
  border: 1px solid var(--card-border);
  padding: 1rem;
  border-radius: 10px;
}
.caddy-form {
  display: flex;
  flex-direction: column;
  gap: 1rem;
  max-width: 42rem;
}
.caddy-form > label {
  display: flex;
  flex-direction: column;
  gap: 0.35rem;
  font-size: 0.875rem;
}
.caddy-form input:not([type='radio']) {
  font: inherit;
  font-size: 1rem;
  min-height: 2.75rem;
  width: 100%;
  box-sizing: border-box;
  padding: 0.6rem 0.75rem;
  border: 1px solid var(--card-border);
  border-radius: 6px;
  background: var(--bg-input);
  color: var(--text);
}
.caddy-form input:user-invalid {
  border-color: var(--danger);
}
.caddy-form fieldset {
  border: 0;
  margin: 0;
  padding: 0;
  display: flex;
  gap: 0.5rem;
  flex-wrap: wrap;
}
.caddy-form legend {
  font-size: 0.875rem;
  margin-bottom: 0.5rem;
}
.caddy-radio {
  display: flex;
  align-items: center;
  gap: 0.4rem;
  min-height: 2.5rem;
}
.caddy-sites {
  display: flex;
  flex-direction: column;
  gap: 0.75rem;
}
.caddy-panel button:focus-visible,
.caddy-panel input:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 3px;
}
.caddy-panel button {
  min-height: 2.5rem;
}
@media (max-width: 600px) {
  .caddy-toolbar {
    align-items: flex-start;
  }
  .caddy-actions {
    width: 100%;
  }
  .caddy-actions button {
    flex: 1;
  }
  .caddy-site {
    align-items: flex-start;
  }
}
</style>

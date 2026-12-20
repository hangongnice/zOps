<script setup lang="ts">
import RIcon from '@/ridge/RIcon.vue' 
defineProps<{ compact?: boolean }>()
import { workspacePath } from '@/utils/workspace'
/**
 * 面板安全入口。
 *
 * <p>启用后，只有访问正确入口路径才能看到登录页与认证接口；入口路径本身是
 * 访问凭据的一部分，界面上只在用户主动点「显示」时呈现，不写进任何日志。
 */
import { computed, onMounted, ref } from 'vue'
import { toErrorText } from '@/api/http'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  clearSecurityEntrance,
  getSecurityEntrance,
  saveSecurityEntrance,
} from '@/api/settingsEntrance'

const loading = ref(false)
const saving = ref(false)
const enabled = ref(false)
const path = ref('')
const draft = ref('')
const loadError = ref('')
/** 默认打码：肩窥屏幕上不该直接看到入口。 */
const revealed = ref(false)

const fullUrl = computed(() => {
  if (!enabled.value || !path.value) return ''
  const base = typeof window !== 'undefined' ? window.location.origin : ''
  return base + workspacePath((import.meta.env.DEV ? '/__entry' : '') + path.value)
})

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const r = await getSecurityEntrance()
    if (r.code !== 0) {
      loadError.value = r.message || '读取安全入口失败'
      return
    }
    enabled.value = r.data.enabled === true
    path.value = r.data.path || ''
    draft.value = path.value.replace(/^\//, '')
  } catch (e) {
    loadError.value = toErrorText(e, '读取安全入口失败')
  } finally {
    loading.value = false
  }
}

async function save() {
  if (saving.value || loading.value || loadError.value) return
  const value = draft.value.trim()
  if (!value) {
    ElMessage.warning('请填写入口路径；如需关闭请点「清除入口」')
    return
  }
  saving.value = true
  try {
    const r = await saveSecurityEntrance(value)
    if (r.code !== 0) {
      ElMessage.error(r.message || '保存失败')
      return
    }
    enabled.value = r.data.enabled === true
    path.value = r.data.path || ''
    draft.value = path.value.replace(/^\//, '')
    revealed.value = true
    ElMessage.success('入口已生效，请从新地址访问面板')
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    saving.value = false
  }
}

async function clear() {
  if (saving.value || loading.value || loadError.value) return
  try {
    await ElMessageBox.confirm(
      '关闭后任何人都能直接打开登录页。确认关闭安全入口？',
      '清除入口',
      { type: 'warning', confirmButtonText: '清除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  saving.value = true
  try {
    const r = await clearSecurityEntrance()
    if (r.code !== 0) {
      ElMessage.error(r.message || '清除失败')
      return
    }
    enabled.value = false
    path.value = ''
    draft.value = ''
    ElMessage.success('已关闭安全入口')
  } catch (e) {
    ElMessage.error(toErrorText(e, '清除失败'))
  } finally {
    saving.value = false
  }
}

async function copy() {
  if (!fullUrl.value) return
  try {
    await navigator.clipboard.writeText(fullUrl.value)
    ElMessage.success('入口地址已复制')
  } catch {
    ElMessage.warning('复制失败，请手动复制')
  }
}

onMounted(load)
</script>

<template>
  <section class="entrance-card">
    <header v-if="compact" class="safety-heading">
      <i><RIcon name="key-round" :size="19" /></i><h2>安全入口</h2>
      <span v-if="!loadError" class="entrance-state" :class="{on:enabled}">{{ loading ? '读取中…' : enabled ? '已启用' : '未启用' }}</span>
    </header>
    <h3 v-else class="entrance-title">安全入口</h3>

    <p v-if="loadError" class="entrance-error" role="alert">
      {{ loadError }}
      <button type="button" class="link-btn" @click="load">重试</button>
    </p>

    <template v-else>
      <p v-if="compact" class="compact-hint">为登录页设置专属访问路径。启用后请保存完整入口地址。</p>
      <div v-if="!compact || enabled" class="entrance-row">
        <span v-if="!compact" class="entrance-state" :class="{ on: enabled }">
          {{ enabled ? '已启用' : '未启用' }}
        </span>
        <span v-if="enabled" class="entrance-path">
          <code>{{ revealed ? fullUrl : '••••••••' }}</code>
          <button type="button" class="link-btn" @click="revealed = !revealed">
            {{ revealed ? '隐藏' : '显示' }}
          </button>
          <button type="button" class="link-btn" :disabled="saving || loading" @click="copy">复制完整地址</button>
        </span>
      </div>

      <component :is="compact ? 'details' : 'div'" class="entrance-editor">
        <summary v-if="compact">{{ enabled ? '修改入口' : '设置入口' }}<RIcon name="chevron-down" :size="14"/></summary>
      <div class="entrance-edit">
        <label class="entrance-label" for="security-entrance">入口路径</label>
        <div class="entrance-input-wrap">
          <span class="entrance-prefix">/</span>
          <input
            id="security-entrance"
            :type="enabled && !revealed ? 'password' : 'text'"
            autocomplete="off"
            v-model="draft"
            maxlength="32"
            placeholder="例如 panel-7k2x"
            :disabled="saving || loading"
          >
        </div>
        <button type="button" class="sk-btn sk-btn-primary" :disabled="saving || loading" @click="save">
          {{ saving ? '保存中…' : (enabled ? '修改入口' : '启用入口') }}
        </button>
        <button
          v-if="enabled"
          type="button"
          class="sk-btn"
          :disabled="saving || loading"
          @click="clear"
        >清除入口</button>
      </div>
      </component>
    </template>
  </section>
</template>

<style scoped>
.entrance-card { display: flex; flex-direction: column; gap: 12px; }
.entrance-title { margin: 0; font-size: var(--fs-base); font-weight: 600; }
.entrance-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.entrance-state {
  padding: 1px 9px;
  border-radius: 999px;
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-size: var(--fs-2xs);
}
.entrance-state.on { background: var(--accent-soft); color: var(--accent); }
.entrance-path { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.entrance-path code {
  padding: 2px 8px;
  border-radius: var(--r-sm);
  background: var(--bg-inset);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  overflow-wrap: anywhere;
}
.entrance-hint { color: var(--text-faint); font-size: var(--fs-xs); }
.entrance-edit { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.entrance-label { color: var(--text-muted); font-size: var(--fs-xs); }
.entrance-input-wrap { display: flex; align-items: center; gap: 0; }
.entrance-prefix {
  height: 34px;
  display: flex;
  align-items: center;
  padding: 0 8px;
  border: 1px solid var(--border);
  border-right: 0;
  border-radius: var(--r-sm) 0 0 var(--r-sm);
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
}
.entrance-input-wrap input {
  height: 34px;
  min-width: 220px;
  padding: 0 10px;
  border: 1px solid var(--border);
  border-radius: 0 var(--r-sm) var(--r-sm) 0;
  background: var(--bg-input);
  color: var(--text);
  font-family: var(--font-mono);
  font-size: var(--fs-sm);
}
.entrance-input-wrap input:focus { outline: none; border-color: var(--accent); }
.entrance-error {
  margin: 0;
  color: var(--danger);
  font-size: var(--fs-xs);
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>

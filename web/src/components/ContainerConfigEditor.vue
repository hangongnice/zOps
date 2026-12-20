<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  getContainerDaemonConfig, saveContainerDaemonConfig, restartContainerDaemon,
  type ContainerDaemonConfig, type ContainerSetting,
} from '@/api/container'
import { toErrorText } from '@/api/http'
import { ElMessageBox } from '@/plugins/element-plus'
import { useDraftGuard } from '@/composables/useDraftGuard'
import PanelState from './panel/PanelState.vue'

const props = defineProps<{ hostId: number; runtime: ContainerSetting; readOnly?: boolean }>()
const emit = defineEmits<{ busy: [value: boolean]; dirty: [value: boolean]; applied: [] }>()
const snapshot = ref<ContainerDaemonConfig | null>(null)
const text = ref('')
const mode = ref('base')
const loading = ref(false)
const saving = ref(false)
const restarting = ref(false)
const error = ref('')
const message = ref('')
const busy = computed(() => loading.value || saving.value || restarting.value)
let disposed = false
onBeforeUnmount(() => { disposed = true })
const editable = computed(() => !props.readOnly && !!snapshot.value?.writable && !busy.value)
const dirty = computed(() => !!snapshot.value && text.value !== snapshot.value.content)
const { markAllSaved } = useDraftGuard({ docker: () => text.value }, () => !!snapshot.value)
watch(busy, value => emit('busy', value), { immediate: true })
watch(dirty, value => emit('dirty', value), { immediate: true })

const config = computed<Record<string, unknown> | null>(() => {
  try {
    const value = JSON.parse(text.value)
    return value && !Array.isArray(value) && typeof value === 'object' ? value : null
  } catch { return null }
})

function patch(key: string, value: unknown) {
  if (config.value) text.value = JSON.stringify({ ...config.value, [key]: value }, null, 2)
}

function lines(key: string) {
  return computed({
    get: () => Array.isArray(config.value?.[key]) ? (config.value![key] as string[]).join('\n') : '',
    set: value => patch(key, value.split('\n')),
  })
}

const mirrors = lines('registry-mirrors')
const registries = lines('insecure-registries')
const cgroupDriver = computed({
  get: () => {
    const options = config.value?.['exec-opts']
    const entry = Array.isArray(options) ? options.find(value => typeof value === 'string' && value.startsWith('native.cgroupdriver=')) : null
    return entry?.split('=')[1] ?? props.runtime.cgroupDriver
  },
  set: value => {
    const options = config.value?.['exec-opts']
    patch('exec-opts', [
      ...(Array.isArray(options) ? options.filter(option => !String(option).startsWith('native.cgroupdriver=')) : []),
      'native.cgroupdriver=' + value,
    ])
  },
})

function setSnapshot(value: ContainerDaemonConfig) {
  snapshot.value = value
  text.value = value.content
  markAllSaved()
}

async function load() {
  if (busy.value) return
  if (dirty.value) {
    try {
      await ElMessageBox.confirm('重新读取会丢弃尚未保存的 Docker 配置。', '重新读取配置', {
        confirmButtonText: '丢弃并重新读取', cancelButtonText: '继续编辑', type: 'warning',
      })
    } catch { return }
  }
  loading.value = true
  error.value = ''
  message.value = ''
  try {
    const result = await getContainerDaemonConfig(props.hostId)
    if (result.code !== 0 || !result.data) throw new Error(result.message || '读取配置文件失败')
    setSnapshot(result.data)
  } catch (cause) {
    error.value = toErrorText(cause, '读取 Docker 配置失败')
  } finally { loading.value = false }
}

function changeMode(value: string | number | boolean | undefined) {
  if (value === 'base' && !config.value) {
    error.value = '配置必须是有效的 JSON 对象，请修正后切换到基础配置'
    return
  }
  mode.value = String(value)
  error.value = ''
}

async function save() {
  if (!snapshot.value || !editable.value || !dirty.value) return
  error.value = ''
  message.value = ''
  if (!config.value) {
    error.value = '保存失败，请输入有效的 JSON 对象'
    return
  }
  saving.value = true
  try {
    const candidate = { ...config.value }
    if (mode.value === 'base') {
      for (const key of ['registry-mirrors', 'insecure-registries']) {
        if (Array.isArray(candidate[key])) candidate[key] = candidate[key].map(value => String(value).trim()).filter(Boolean)
      }
    }
    const result = await saveContainerDaemonConfig(props.hostId, JSON.stringify(candidate, null, 2), snapshot.value.revision)
    if (result.code !== 0 || !result.data) throw new Error(result.message || '保存 Docker 配置失败')
    setSnapshot(result.data)
    message.value = '配置已保存并通过校验'
  } catch (cause) {
    error.value = toErrorText(cause, '保存 Docker 配置失败')
  } finally { saving.value = false }
}

async function restart() {
  if (props.readOnly) return
  if (!snapshot.value?.pendingRestart || busy.value || dirty.value) return
  const revision = snapshot.value.revision
  try {
    await ElMessageBox.confirm('重启 Docker 可能中断运行中的容器和连接。配置应用失败时会恢复备份并尝试恢复服务。', '重启 Docker 并应用配置', {
      confirmButtonText: '重启并应用', cancelButtonText: '取消', type: 'warning',
    })
  } catch { return }
  if (disposed || busy.value || dirty.value || !snapshot.value?.pendingRestart || snapshot.value.revision !== revision) return
  restarting.value = true
  error.value = ''
  message.value = ''
  try {
    const result = await restartContainerDaemon(props.hostId, snapshot.value.revision)
    if (result.code !== 0 || !result.data) throw new Error(result.message || '应用配置失败')
    setSnapshot(result.data)
    message.value = 'Docker 已重启，配置已应用'
    emit('applied')
  } catch (cause) {
    error.value = toErrorText(cause, '应用 Docker 配置失败')
    try {
      const current = await getContainerDaemonConfig(props.hostId)
      if (current.code === 0 && current.data) setSnapshot(current.data)
    } catch { /* 保留应用失败的具体原因 */ }
  } finally { restarting.value = false }
}

onMounted(load)
</script>

<template>
  <section class="docker-config-editor">
    <dl class="docker-config-runtime">
      <div><dt>数据目录</dt><dd>{{ runtime.dataRoot || '—' }}</dd></div>
      <div><dt>Socket 路径</dt><dd>{{ runtime.socketPath || '未探测到' }}</dd></div>
      <div><dt>运行版本</dt><dd>{{ runtime.version || '—' }}</dd></div>
    </dl>
    <div class="docker-config-toolbar">
      <el-radio-group :model-value="mode" :disabled="busy" aria-label="配置视图" @update:model-value="changeMode">
        <el-radio-button value="base">基础配置</el-radio-button>
        <el-radio-button value="all">全部配置</el-radio-button>
      </el-radio-group>
      <div class="docker-config-actions">
        <span v-if="dirty" class="docker-config-muted">有未保存的修改</span>
        <button type="button" class="sk-btn" :disabled="busy" @click="load">重新读取</button>
        <button type="submit" form="docker-config-form" class="sk-btn sk-btn-primary" :disabled="!editable || !dirty">{{ saving ? '保存中…' : '保存配置' }}</button>
      </div>
    </div>
    <PanelState v-if="loading" kind="loading" title="正在读取配置文件…" />
    <p v-if="error" id="docker-config-error" class="docker-config-error" role="alert">{{ error }}</p>
    <p v-if="message" class="docker-config-message" role="status">{{ message }}</p>
    <template v-if="snapshot && !loading">
      <div v-if="snapshot.pendingRestart" class="docker-config-pending">
        <span>配置已保存，等待重启 Docker 应用</span>
        <button class="sk-btn" :disabled="readOnly || busy || dirty" @click="restart">{{ restarting ? '正在重启…' : '重启并应用' }}</button>
      </div>
      <p v-if="!snapshot.writable" class="docker-config-error">当前 SSH 账号没有配置文件写权限</p>
      <form id="docker-config-form" :aria-describedby="error ? 'docker-config-error' : undefined" @submit.prevent="save">
        <div v-if="mode === 'base'" class="docker-config-fields">
          <div class="docker-config-field">
            <label for="docker-mirrors">镜像加速</label>
            <el-input id="docker-mirrors" v-model="mirrors" :disabled="!editable" type="textarea" :rows="3" placeholder="每行一个 https:// 加速地址，留空取消" />
          </div>
          <div class="docker-config-field">
            <label for="docker-registries">非安全仓库</label>
            <div>
              <el-input id="docker-registries" v-model="registries" :disabled="!editable" type="textarea" :rows="2" placeholder="每行一个受信任的地址，例如 registry.local:5000" />
              <p class="docker-config-muted">允许 HTTP 或未受信任的 TLS 证书</p>
            </div>
          </div>
          <div class="docker-config-field">
            <span id="docker-cgroup-label">Cgroup Driver</span>
            <div>
              <el-radio-group v-model="cgroupDriver" :disabled="!editable" aria-labelledby="docker-cgroup-label" aria-describedby="docker-cgroup-help">
                <el-radio value="cgroupfs">cgroupfs</el-radio>
                <el-radio value="systemd">systemd</el-radio>
              </el-radio-group>
              <p id="docker-cgroup-help" class="docker-config-muted">决定 Docker 如何管理容器的 CPU、内存等资源，通常保持当前选项。</p>
            </div>
          </div>
        </div>
        <div v-else class="docker-config-raw">
          <label for="docker-config-json">{{ snapshot?.path }}</label>
          <el-input id="docker-config-json" v-model="text" type="textarea" :rows="18" :disabled="!editable" spellcheck="false" />
        </div>
      </form>
      <details v-if="snapshot?.backupPath" class="docker-config-backup">
        <summary>备份位置</summary>
        <code>{{ snapshot?.backupPath }}</code>
      </details>
    </template>
  </section>
</template>

<style scoped>
.docker-config-toolbar,
.docker-config-actions,
.docker-config-pending {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.docker-config-toolbar {
  justify-content: space-between;
  margin-bottom: 20px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--border);
}

.docker-config-fields {
  max-width: 820px;
  display: grid;
  gap: 18px;
}

.docker-config-field {
  display: grid;
  grid-template-columns: 132px minmax(0, 1fr);
  align-items: start;
  gap: 18px;
}

.docker-config-field > label,
.docker-config-field > span {
  padding-top: 6px;
  color: var(--text-muted);
  font-size: var(--fs-sm);
  font-weight: var(--fw-medium);
}

.docker-config-muted {
  margin: 5px 0 0;
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  line-height: 1.6;
}

.docker-config-error {
  color: var(--danger-text, var(--danger));
  overflow-wrap: anywhere;
  font-size: var(--fs-xs);
}

.docker-config-message {
  color: var(--success-text, var(--success));
  font-size: var(--fs-xs);
}

.docker-config-pending {
  justify-content: space-between;
  margin-bottom: 18px;
  padding: 12px 16px;
  border: 1px solid var(--warn-border);
  border-radius: var(--r-sm);
  background: var(--warn-soft);
  color: var(--warn-text, var(--warn));
  font-size: var(--fs-xs);
}

.docker-config-raw {
  display: grid;
  gap: 10px;
}

.docker-config-raw label {
  overflow-wrap: anywhere;
  color: var(--text-muted);
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
}

.docker-config-raw :deep(textarea) {
  font-family: var(--font-mono, monospace);
}

.docker-config-backup {
  margin-top: 18px;
  padding-top: 12px;
  border-top: 1px solid var(--border);
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.docker-config-backup summary {
  cursor: pointer;
}

.docker-config-backup code {
  display: block;
  margin-top: 8px;
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  overflow-wrap: anywhere;
}

.docker-config-runtime {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(180px, 100%), 1fr));
  gap: 12px 18px;
  margin: 0 0 18px;
  padding: 14px 16px;
  font-size: var(--fs-xs);
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
}

.docker-config-runtime > div {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.docker-config-runtime dt {
  color: var(--text-faint);
  font-size: var(--fs-2xs);
}

.docker-config-runtime dd {
  margin: 0;
  color: var(--text);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  overflow-wrap: anywhere;
}

@media (max-width: 600px) {
  .docker-config-field {
    grid-template-columns: minmax(0, 1fr);
    gap: 8px;
  }
  .docker-config-actions {
    width: 100%;
    justify-content: flex-end;
  }
  .docker-config-runtime > div {
    gap: 2px;
  }
}
</style>

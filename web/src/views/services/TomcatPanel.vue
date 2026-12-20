<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import type { Host } from '@/api/host'
import { probeTomcat, operateTomcat, type TomcatState } from '@/api/tomcat'
import { toErrorText } from '@/api/http'
import { ElMessageBox } from '@/plugins/element-plus'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'
import { useK8sRead } from '../k8s/useK8sRead'
const p = defineProps<{ host: Host }>()
const selected = ref(''),
  busy = ref(false),
  error = ref(''),
  result = ref<TomcatState | null>(null)
const read = useK8sRead(
  (signal) => probeTomcat(p.host.id, signal),
  () => p.host.id,
)
const state = computed(() => result.value || read.data.value)
const current = computed(() => state.value?.instances.find((x) => x.unit === selected.value))
let generation = 0
watch(
  () => p.host.id,
  () => {
    generation++
    selected.value = ''
    result.value = null
    error.value = ''
    busy.value = false
  },
)
watch(
  () => state.value?.instances,
  (instances) => {
    if (!instances?.some((x) => x.unit === selected.value)) selected.value = instances?.[0]?.unit || ''
  },
)
onBeforeUnmount(() => {
  generation++
})
function refresh() {
  result.value = null
  read.refresh()
}
const actions = { start: '启动', stop: '停止', restart: '重启' }
async function operate(action: keyof typeof actions) {
  const instance = current.value,
    host = p.host.id,
    version = generation
  if (!instance || busy.value || !state.value?.canOperate) return
  try {
    await ElMessageBox.confirm(
      `${actions[action]}主机「${p.host.name}」上的 ${instance.unit}？${action === 'stop' || action === 'restart' ? '这会中断该实例的应用连接。' : ''}`,
      '确认 Tomcat 操作',
      { type: 'warning', confirmButtonText: `${actions[action]}实例`, cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  if (version !== generation || selected.value !== instance.unit) return
  busy.value = true
  error.value = ''
  try {
    const next = await operateTomcat(host, instance.unit, instance.identity, action)
    if (version === generation) result.value = next
  } catch (e) {
    if (version === generation) error.value = toErrorText(e)
  } finally {
    if (version === generation) busy.value = false
  }
}
</script>
<template>
  <div class="tomcat-panel">
    <PanelCard title="Tomcat 实例" :hint="host.name">
      <template #actions
        ><button type="button" class="sk-btn" :disabled="busy || read.loading.value" @click="refresh">
          重新检测
        </button></template
      >
      <PanelState v-if="read.loading.value && !state" kind="loading" title="正在检测外置 Tomcat…" />
      <PanelState
        v-else-if="read.error.value"
        kind="error"
        title="检测失败"
        :message="read.error.value"
        @retry="refresh"
      />
      <template v-else>
        <p class="tomcat-info">{{ state?.detail }}。未列出的 Java 进程不会作为 Tomcat 操作。</p>
        <label v-if="state?.instances.length" class="tomcat-field"
          >受支持实例<select v-model="selected" :disabled="busy">
            <option v-for="instance in state.instances" :key="instance.unit" :value="instance.unit">
              {{ instance.unit }}
            </option>
          </select></label
        >
        <p v-else class="tomcat-info">
          未发现受支持的实例。当前仅管理 Linux systemd 的外置 Tomcat，需要 Python 3 与可读取的实例配置；内嵌 Tomcat
          不列入。
        </p>
      </template>
      <p v-if="error" role="alert" class="tomcat-error">{{ error }}</p>
    </PanelCard>
    <PanelCard v-if="current" :title="current.unit" :hint="current.version">
      <div class="tomcat-meta">
        <span role="status">服务 {{ current.state }} / {{ current.subState }}</span
        ><span>PID {{ current.pid === '0' ? '未运行' : current.pid }}</span>
      </div>
      <p class="tomcat-path">CATALINA_BASE {{ current.base }}<br />CATALINA_HOME {{ current.home }}</p>
      <div class="tomcat-actions">
        <button
          v-for="(label, action) in actions"
          :key="action"
          type="button"
          class="sk-btn"
          :disabled="busy || !state?.canOperate"
          @click="operate(action)"
        >
          {{ label }}实例
        </button>
      </div>
      <p v-if="!state?.canOperate" class="tomcat-info">当前账号没有主机变更权限，或平台未启用托管操作。</p>
      <p v-if="busy" role="status">正在执行并回读服务状态…</p>
    </PanelCard>
    <PanelCard v-if="current" title="应用" :hint="current.managerDetail">
      <div class="tomcat-table-wrap">
        <table>
          <thead>
            <tr>
              <th>应用 / 目录</th>
              <th>运行状态</th>
              <th>依据</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="app in current.apps" :key="app.path + app.name">
              <td>
                {{ app.name }}<small>{{ app.path }}</small>
              </td>
              <td>{{ app.state === 'RUNNING' ? '运行中' : app.state === 'STOPPED' ? '已停止' : '未验证' }}</td>
              <td>{{ app.source }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-if="!current.apps.length" class="tomcat-info">当前没有可读取的应用记录。</p>
    </PanelCard>
  </div>
</template>
<style scoped>
.tomcat-panel {
  display: grid;
  gap: 14px;
  min-width: 0;
}
.tomcat-field {
  display: grid;
  gap: 6px;
  max-width: 420px;
  margin-top: 12px;
}
.tomcat-field select {
  font: inherit;
  color: var(--text);
  background: var(--bg-input);
  border: 1px solid var(--border-strong);
  padding: 8px;
  border-radius: var(--r-sm);
}
.tomcat-info {
  color: var(--text-muted);
  background: var(--bg-subtle);
  padding: 10px 12px;
  border-radius: var(--r-sm);
  font-size: var(--fs-sm);
}
.tomcat-meta,
.tomcat-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-block: 10px;
}
.tomcat-path {
  overflow-wrap: anywhere;
  color: var(--text-muted);
  line-height: 1.7;
}
.tomcat-error {
  color: var(--danger);
}
.tomcat-table-wrap {
  overflow: auto;
}
table {
  border-collapse: collapse;
  width: 100%;
  font-size: var(--fs-sm);
}
td,
th {
  text-align: left;
  border-bottom: 1px solid var(--border);
  padding: 10px 12px;
}
th {
  color: var(--text-muted);
  background: var(--bg-subtle);
}
small {
  display: block;
  color: var(--text-muted);
  overflow-wrap: anywhere;
}
</style>

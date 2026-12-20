<script setup lang="ts">
import HostSetupLink from '@/components/HostSetupLink.vue'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { probeRuntimes, listRuntimeInstances, installRuntime, createRuntimeInstance, deleteRuntimeInstance, installRuntimeDependency, type RuntimeState, type RuntimeInstance } from '@/api/runtime'
import { useHostSelector } from '@/composables/useHostSelector'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import HostSelect from '@/components/panel/HostSelect.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import ModuleTabs from '@/components/panel/ModuleTabs.vue'
import TomcatPanel from '@/views/services/TomcatPanel.vue'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { useEdition } from '@/composables/useEdition'

const data = ref<RuntimeState | null>(null)
const instances = ref<RuntimeInstance[]>([])
const loading = ref(false), busy = ref(false), error = ref(''), keyword = ref('')
const route = useRoute()
const router = useRouter()
const { activeTeamId } = useActiveTeam()
const { personal } = useEdition()
const version = ref('')
const dialog = ref(false), name = ref('')
let generation = 0
const { hosts, hostId, selectHost, hostsLoading, hostsError, reloadHosts } = useHostSelector(load)
const tabs = [{ key: 'php', label: 'PHP' }, { key: 'java', label: 'Java' }, { key: 'node', label: 'Node.js' }, { key: 'go', label: 'Go' }, { key: 'python', label: 'Python' }, { key: 'dotnet', label: '.NET' }]
const type = computed({
  get: () => tabs.find(t => t.key === route.query.type)?.key || 'php',
  set: value => navigate(value),
})
const tomcat = computed(() => type.value === 'java' && route.query.section === 'tomcat')
const serviceHosts = computed(() => !tomcat.value || personal.value || !activeTeamId.value
  ? hosts.value : hosts.value.filter(h => h.teamId === activeTeamId.value))
const selectedHost = computed(() => serviceHosts.value.find(h => h.id === hostId.value
  && (!route.query.host || h.id === Number(route.query.host))))
if (Number(route.query.host) > 0) hostId.value = Number(route.query.host)
function navigate(nextType: string, section?: string) {
  void router.push({ query: { ...route.query, type: nextType, section: section === 'tomcat' ? section : undefined,
    host: selectedHost.value ? String(selectedHost.value.id) : route.query.host } })
}
function changeHost(id: number) {
  void router.push({ query: { ...route.query, host: String(id) } })
}
watch(() => route.query.host, () => {
  if (hostsLoading.value || !hosts.value.length) return
  const next = route.query.host ? Number(route.query.host) : hosts.value[0]!.id
  if (hosts.value.some(h => h.id === next)) void selectHost(next)
  else hostId.value = null
})
watch(tomcat, value => { if (!value && !hostsLoading.value) void load() })
const current = computed(() => data.value?.types.find(t => t.type === type.value))
const rows = computed(() => instances.value.filter(i => i.type === type.value && `${i.name} ${i.path}`.toLowerCase().includes(keyword.value.trim().toLowerCase())))
const matchingVersion = computed(() => current.value?.installableVersions.find(v => current.value?.version === v || current.value?.version.startsWith(v + '.')))
watch(current, t => { version.value = matchingVersion.value || t?.installableVersions[0] || '' })
watch(type, () => { keyword.value = ''; dialog.value = false })
watch(hostId, () => { generation++; data.value = null; instances.value = []; dialog.value = false; busy.value = false }, { flush: 'sync' })
onBeforeUnmount(() => { generation++ })
async function load() {
  const requested = Number(route.query.host)
  if (requested !== hostId.value && hosts.value.some(h => h.id === requested)) {
    await selectHost(requested)
    return
  }
  const id = hostId.value, token = ++generation
  if (!id || tomcat.value || (route.query.host && Number(route.query.host) !== id)) return
  loading.value = true; error.value = ''
  try {
    const [state, list] = await Promise.all([probeRuntimes(id), listRuntimeInstances(id)])
    if (token !== generation) return
    if (state.hostId !== id || list.some(i => i.hostId !== id)) throw new Error('运行环境与所选主机不一致')
    data.value = state; instances.value = list
  } catch (e) { if (token === generation) error.value = toErrorText(e, '读取运行环境失败') }
  finally { if (token === generation) loading.value = false }
}
async function mutate(action: (id: number) => Promise<unknown>, message: string, confirmation?: string) {
  const id = hostId.value, token = generation
  if (!id || busy.value || loading.value || error.value) return
  if (confirmation) {
    try { await ElMessageBox.confirm(confirmation, '确认操作', { type: 'warning', confirmButtonText: '继续', cancelButtonText: '取消' }) } catch { return }
  }
  if (token !== generation || busy.value) return
  busy.value = true
  try {
    await action(id)
    if (token !== generation) return
    dialog.value = false; ElMessage.success(message)
    busy.value = false
    await load()
  } catch (e) { if (token === generation) ElMessage.error(toErrorText(e, '运行环境操作失败，请刷新核对实际结果')) }
  finally { if (token === generation) busy.value = false }
}
function install() {
  const chosenType = type.value, chosenVersion = version.value
  if (!chosenVersion || !current.value) return
  void mutate(id => installRuntime(id, chosenType, chosenVersion), '安装完成，已重新检测版本', `将在所选主机安装 ${current.value.label} ${chosenVersion}，可能需要几分钟。使用主机现有软件源；软件包不可用时会报错。`)
}
function create() {
  if (!/^[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}$/.test(name.value)) { ElMessage.error('环境名须以字母或数字开头，只包含字母、数字、短横线或下划线，最长 64 字符'); return }
  if (!matchingVersion.value) return
  const form = { name: name.value, type: type.value, version: matchingVersion.value }
  void mutate(id => createRuntimeInstance(id, form), '环境实例已创建')
}
function remove(row: RuntimeInstance) {
  void mutate(id => deleteRuntimeInstance(id, row.id), '环境实例已删除', `删除「${row.name}」将移除目录 ${row.path} 及其中全部文件和依赖，请确认已有备份。系统运行环境不会卸载。`)
}
async function dependency(row: RuntimeInstance) {
  const token = generation
  let packageName: string
  try {
    const result = await ElMessageBox.prompt('填写一个依赖包名。安装过程可能执行该依赖的安装脚本。', `为 ${row.name} 安装依赖`, { inputPlaceholder: row.type === 'php' ? 'vendor/package' : row.type === 'go' ? 'example.com/module' : 'package-name', confirmButtonText: '安装', cancelButtonText: '取消', inputPattern: /\S/, inputErrorMessage: '请填写依赖包名' })
    packageName = result.value.trim()
  } catch { return }
  if (token !== generation) return
  void mutate(id => installRuntimeDependency(id, row.id, packageName), '依赖已安装')
}
</script>

<template>
  <div class="sk-page"><div class="sk-body runtime-body">
    <ResourceHeading title="运行环境">
      <template #actions>
        <HostSelect
          class="runtime-host-picker"
          :model-value="selectedHost?.id ?? null"
          :hosts="serviceHosts"
          :disabled="hostsLoading || busy"
          :loading="hostsLoading"
          @change="changeHost"
        />
        <button v-if="!tomcat" class="sk-btn" :disabled="!selectedHost || loading || busy" @click="load">刷新</button>
      </template>
      
    </ResourceHeading>
    <PanelState v-if="hostsLoading" kind="loading" title="正在加载主机…" />
    <PanelState v-else-if="hostsError" kind="error" title="主机列表加载失败" :message="hostsError" @retry="reloadHosts" />
    <PanelState v-else-if="!hosts.length" kind="empty" title="暂无可管理的主机" message="接入主机后，可安装和管理网站运行环境。" icon="server">
        <HostSetupLink />
      </PanelState>
    <template v-else>
      <ModuleTabs v-model="type" :tabs="tabs.map(t => ({ ...t, disabled: busy }))" aria-label="运行环境类型" />
      <ModuleTabs v-if="type === 'java'" :model-value="tomcat ? 'tomcat' : 'environment'"
        :tabs="[{ key: 'environment', label: 'Java 环境', disabled: busy }, { key: 'tomcat', label: 'Tomcat 实例', disabled: busy }]"
        aria-label="Java 管理分区" @update:model-value="navigate('java', $event)" />
      <PanelState v-if="!selectedHost" kind="info" title="请选择可访问的主机" message="在页头选择目标主机后查看运行环境与实例。" />
      <TomcatPanel v-else-if="tomcat" :key="selectedHost.id" :host="selectedHost" />
      <PanelState v-else-if="loading" kind="loading" title="正在检测运行环境…" />
      <PanelState v-else-if="error" kind="error" :target-host="selectedHost?.id" title="运行环境读取失败" :message="error" @retry="load" />
      <template v-else-if="current && data">
        <PanelCard :title="current.label" :hint="data.osName">
          <div class="runtime-status">
            <span>{{ current.installed ? `已安装 ${current.version || '（版本未知）'}` : '未安装' }}</span>
            <code v-if="current.path">{{ current.path }}</code>
            <template v-if="!current.installed">
              <el-select v-model="version" aria-label="安装版本" placeholder="选择版本" :disabled="busy"><el-option v-for="v in current.installableVersions" :key="v" :label="v" :value="v" /></el-select>
              <button class="sk-btn sk-btn-primary" :disabled="busy || !version" @click="install">{{ busy ? '操作中…' : '安装环境' }}</button>
            </template>
          </div>
          <p v-if="current.note">{{ current.note }}</p>
          <p class="runtime-hint">使用主机现有软件源，实际可安装版本以软件源为准。环境实例用于管理项目目录与依赖，不会自动启动网站服务。</p>
        </PanelCard>
        <PanelCard toolbar flush>
          <template #leading><button class="sk-btn sk-btn-primary" :disabled="busy || !current.installed || !matchingVersion" @click="name = ''; dialog = true">创建实例</button><span v-if="current.installed && !matchingVersion">当前版本暂不支持创建实例</span></template>
          <template #actions><el-input v-model="keyword" aria-label="搜索环境实例" placeholder="搜索名称 / 目录" clearable /></template>
          <el-table :data="rows" empty-text="暂无环境实例">
            <el-table-column prop="name" label="名称" min-width="140" />
            <el-table-column prop="version" label="版本" width="110" />
            <el-table-column prop="path" label="目录" min-width="240" show-overflow-tooltip />
            <el-table-column prop="createdBy" label="创建人" width="120" />
            <el-table-column label="创建时间" min-width="180"><template #default="{ row }">{{ row.createdAt ? new Date(row.createdAt).toLocaleString() : '—' }}</template></el-table-column>
            <el-table-column label="操作" width="170"><template #default="{ row }"><div class="runtime-actions">
              <button v-if="['node', 'python', 'go', 'php'].includes(row.type)" class="link-btn" :disabled="busy" @click="dependency(row)">安装依赖</button>
              <button class="link-btn" :disabled="busy" @click="remove(row)">删除</button>
            </div></template></el-table-column>
          </el-table>
        </PanelCard>
      </template>
    </template>
    <el-dialog v-model="dialog" title="创建运行环境实例" width="min(520px, 94vw)" :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" append-to-body>
      <el-form id="runtime-create" label-position="top" :disabled="busy" @submit.prevent="create">
        <el-form-item label="环境类型 / 版本">{{ current?.label }} {{ matchingVersion }}</el-form-item>
        <el-form-item label="名称" required><el-input v-model="name" maxlength="64" placeholder="例如 my-app" /></el-form-item>
        <p>目录：/opt/aiops/runtimes/{{ name || '环境名' }}</p>
      </el-form>
      <template #footer><el-button :disabled="busy" @click="dialog = false">取消</el-button><el-button type="primary" :loading="busy" native-type="submit" form="runtime-create">创建</el-button></template>
    </el-dialog>
  </div></div>
</template>

<style scoped>
.runtime-body { display: flex; flex-direction: column; gap: 16px; }
.runtime-host-picker { width: 200px; }
.runtime-status, .runtime-actions { display: flex; align-items: center; gap: 16px; flex-wrap: wrap; }
.runtime-status .el-select { width: 140px; }
.runtime-hint { color: var(--text-secondary); margin-block: 14px 0; line-height: 1.6; }
</style>

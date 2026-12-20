<script setup lang="ts">
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
import RIcon from '@/ridge/RIcon.vue'
import HostSetupLink from '@/components/HostSetupLink.vue'
import EmptyState from '@/components/EmptyState.vue'
import HostManagementMasthead from '@/components/panel/HostManagementMasthead.vue'
import PanelState from '@/components/panel/PanelState.vue'
import { toErrorText } from '@/api/http'
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import ResourceLockBadge from '@/components/ResourceLockBadge.vue'
import { useDiagnoseLock } from '@/composables/useDiagnoseLock'
import { useResourceLocks } from '@/composables/useResourceLock'
import { useEdition } from '@/composables/useEdition'
import {
  createHostGroup,
  deleteHostGroup,
  listHostGroups,
  updateHostGroup,
  type HostGroup,
} from '@/api/hostGroup'
import { listHosts, type Host } from '@/api/host'

const groups = ref<HostGroup[]>([])
const hosts = ref<Host[]>([])
const visibleIds = computed(() => new Set(hosts.value.map(h => h.id)))
const loading = ref(false)
const loadError = ref('')

const dialogOpen = ref(false)
const editingId = ref<number | null>(null)
const submitting = ref(false)
// 企业版：资源对象占用标记
const opLock = useDiagnoseLock()
const { personal } = useEdition()
const { getLockInfo } = useResourceLocks('GROUP', () => groups.value.map((g) => g.id))

const form = reactive({
  name: '',
  description: '',
  type: 'GROUP' as 'GROUP' | 'CLUSTER',
  hostIds: new Set<number>(),
})

/**
 * 类型筛选：全部 / 业务对象 / 集群。
 *
 * <p>「集群」是「资源对象」的一种类型。以前两者是两个页面（集群管理是资源对象的
 * 严格子集），用户在资源对象页建了业务对象，回头去集群管理却找不到 ——
 * 导航暴露了子集，用户自然困惑。现在合成一个页面，用筛选区分。
 */
const typeFilter = ref<'ALL' | 'GROUP' | 'CLUSTER'>('ALL')
const visibleGroups = computed(() =>
  typeFilter.value === 'ALL'
    ? groups.value
    : groups.value.filter((g) => (g.type || 'GROUP') === typeFilter.value),
)
const CLUSTER_COUNT = computed(() => groups.value.filter((g) => g.type === 'CLUSTER').length)

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const [g, h] = await Promise.all([listHostGroups(), listHosts()])
    if (g.code !== 0) throw new Error(g.message || '读取资源对象失败')
    if (h.code !== 0) throw new Error(h.message || '读取可选主机失败')
    groups.value = g.data || []
    hosts.value = h.data || []
  } catch (e) {
    loadError.value = toErrorText(e, '加载资源对象失败')
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = null
  Object.assign(form, { name: '', description: '', type: 'GROUP', hostIds: new Set<number>() })
  dialogOpen.value = true
}

async function openEdit(g: HostGroup) {
  const locked = personal.value
    ? true
    : await opLock.tryLockResource('GROUP', g.id, '正在编辑')
  if (!locked) return
  editingId.value = g.id
  Object.assign(form, {
    name: g.name,
    description: g.description || '',
    type: g.type || 'GROUP',
    hostIds: new Set(g.hostIds),
  })
  dialogOpen.value = true
}

/** 弹窗关闭后释放编辑锁，避免别人一直看到「占用中」。 */
function releaseEditLock() {
  if (editingId.value == null) return
  const id = editingId.value
  editingId.value = null
  if (!personal.value) void opLock.unlockResource('GROUP', id)
}

async function submit() {
  if (!form.name.trim()) {
    ElMessage.error('请填写分组名称')
    return
  }
  if (!form.hostIds.size) {
    ElMessage.error('至少选择一台主机')
    return
  }
  submitting.value = true
  try {
    const body = {
      name: form.name.trim(),
      description: form.description.trim(),
      type: form.type,
      hostIds: [...form.hostIds],
    }
    const r = editingId.value
      ? await updateHostGroup(editingId.value, body)
      : await createHostGroup(body)
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success(editingId.value ? '已保存' : '已创建')
    dialogOpen.value = false
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '保存失败'))
  } finally {
    submitting.value = false
  }
}

const removing = ref(new Set<number>())
async function remove(g: HostGroup) {
  if (removing.value.has(g.id)) return
  removing.value.add(g.id)
  const label = g.type === 'CLUSTER' ? '集群' : '业务对象'
  try {
    await ElMessageBox.confirm(
      `确定删除${label}「${g.name}」吗？\n\n` +
        '仅删除该分组，不会删除分组内的主机，也不影响已有会话。',
      `删除${label}`,
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' }
    )
    const r = await deleteHostGroup(g.id)
    if (r.code !== 0) throw new Error(r.message)
    ElMessage.success('已删除')
    await load()
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(toErrorText(e, '删除分组失败'))
  } finally { removing.value.delete(g.id) }
}

onMounted(load)

onBeforeUnmount(() => {
  opLock.unlockAll()
})
</script>

<template>
  <div :aria-busy="loading" class="sk-page host-group-page">
    <RefreshProgress :pending="loading" />
    <HostManagementMasthead title="主机分组" subtitle="按业务或集群管理主机，支持整组巡检和 AI 联查">
      <template #actions>
        <button v-if="groups.length && hosts.length" class="sk-btn sk-btn-primary" :disabled="loading || !!loadError" @click="openCreate"><RIcon name="plus" :size="16"/>新建分组</button>
      </template>
    </HostManagementMasthead>
    <div v-if="groups.length && !loadError" class="page-bar">
      <div class="filter-bar">
        <button
          class="filter-chip"
          :class="{ on: typeFilter === 'ALL' }"
          @click="typeFilter = 'ALL'"
        >
          全部 <b>{{ groups.length }}</b>
        </button>
        <button
          class="filter-chip"
          :class="{ on: typeFilter === 'GROUP' }"
          @click="typeFilter = 'GROUP'"
        >
          业务对象 <b>{{ groups.length - CLUSTER_COUNT }}</b>
        </button>
        <button
          class="filter-chip"
          :class="{ on: typeFilter === 'CLUSTER' }"
          @click="typeFilter = 'CLUSTER'"
        >
          集群 <b>{{ CLUSTER_COUNT }}</b>
        </button>
      </div>
    </div>

    <div class="sk-body">
      <PanelState v-if="loadError" kind="error" title="无法加载资源对象" :message="loadError" @retry="load" />
      <div v-else-if="!visibleGroups.length && !loading" class="sk-card empty-card">
        <EmptyState v-if="groups.length" icon="filter-x" title="没有匹配的分组" sub="请切换分组类型，或清除筛选查看全部分组。">
          <button type="button" class="sk-btn" @click="typeFilter='ALL'">清除筛选</button>
        </EmptyState>
        <EmptyState v-else-if="!hosts.length" icon="server" title="暂无可管理的主机" sub="分组需要至少一台主机。接入主机后，可按业务或集群分组。">
          <HostSetupLink />
        </EmptyState>
        <EmptyState v-else icon="folder-tree" title="暂无主机分组" sub="将同一业务的主机加入分组，即可一起巡检和排查故障。">
          <button type="button" class="sk-btn sk-btn-primary" @click="openCreate"><RIcon name="plus" :size="16"/>新建分组</button>
        </EmptyState>
      </div>
      <div v-else class="group-grid">
        <section v-for="g in visibleGroups" :key="g.id" class="sk-card group-card">
          <div class="group-head">
            <h2 class="group-name">
              {{ g.name }}
              <span class="type-tag" :class="g.type === 'CLUSTER' ? 'cluster' : ''">
                {{ g.type === 'CLUSTER' ? '集群' : '业务对象' }}
              </span>
            </h2>
            <span class="group-count">{{ g.hosts.length }} 台主机</span>
            <ResourceLockBadge v-if="!personal" :lock="getLockInfo(g.id)" size="small" />
          </div>
          <p v-if="g.description" class="group-desc">{{ g.description }}</p>
          <div class="host-chips">
            <span v-for="h in g.hosts" :key="h.id" class="host-chip">
              {{ h.name }}
            </span>
            <span v-if="!g.hosts.length" class="host-chip muted">暂无关联主机</span>
          </div>
          <div class="group-ops">
            <template v-if="g.type === 'CLUSTER'">
              <RouterLink class="link" :aria-label="`管理${g.name}的网站集群`"
                :to="{ name: 'website-clusters', query: { groupId: String(g.id), host: g.hostIds.find(id => visibleIds.has(id))?.toString() } }">网站集群</RouterLink>
              <span class="ops-sep" />
            </template>
            <button class="link" @click="openEdit(g)">编辑</button>
            <span class="ops-sep" />
            <button class="link danger" :disabled="removing.has(g.id)" @click="remove(g)">删除</button>
          </div>
        </section>
      </div>
    </div>

    <el-dialog
      v-model="dialogOpen"
      @closed="releaseEditLock"
      :title="editingId ? '编辑主机分组' : '新建主机分组'"
      width="min(520px, 94vw)"
      append-to-body
     align-center>
      <div class="form-row">
        <label for="hostgroupview-field-1">分组名称</label>
        <input id="hostgroupview-field-1" v-model="form.name" class="ipt" placeholder="例如：官网系统" maxlength="64" />
      </div>
      <div class="form-row">
        <label for="hostgroupview-field-2">说明</label>
        <input id="hostgroupview-field-2"
          v-model="form.description"
          class="ipt"
          placeholder="业务用途或成员说明（选填）"
          maxlength="255"
        />
      </div>
      <div class="form-row">
        <label>类型</label>
        <el-select v-model="form.type" style="width: 100%">
          <el-option label="业务对象" value="GROUP" />
          <el-option label="集群" value="CLUSTER" />
        </el-select>
      </div>
      <div class="form-row">
        <label>包含主机</label>
        <div v-if="!hosts.length" class="pick-empty">
          暂无主机，请先去「主机管理」添加。
        </div>
        <div v-else class="host-pick">
          <label
            v-for="h in hosts"
            :key="h.id"
            class="host-pick-row"
            :class="{ on: form.hostIds.has(h.id) }"
          >
            <input v-model="form.hostIds" type="checkbox" :value="h.id" />
            <span class="hp-name">{{ h.name }}</span>
            <span class="hp-addr">{{ h.host }}:{{ h.port }}</span>
          </label>
        </div>
      </div>

      <template #footer>
        <el-button @click="dialogOpen = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.host-group-page {
  display: grid;
  grid-auto-rows: max-content;
  align-content: start;
  min-width: 0;
  gap: 12px;
  overflow-y: auto;
}

/* 顶部筛选卡：统一白卡容器 */
.page-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 16px;
  background: var(--bg-card);
  border: 1px solid var(--card-border);
  border-radius: 6px;
  box-shadow: var(--shadow-card);
}

/* 类型筛选：全部 / 业务对象 / 集群 */
.filter-bar {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.filter-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 12px;
  border: 1px solid var(--border);
  border-radius: 999px;
  background: var(--bg-input);
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
}

.filter-chip:hover {
  border-color: var(--accent);
  color: var(--text);
}

.filter-chip.on {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent);
}

.filter-chip b {
  font-weight: 600;
}

.group-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
  gap: 16px;
}

.group-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.group-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
}

.group-name {
  margin: 0;
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text);
}

.type-tag {
  padding: 1px 8px;
  border-radius: var(--r-pill);
  background: var(--bg-subtle);
  color: var(--text-faint);
  font-size: 12.5px;
  font-weight: 500;
}

.type-tag.cluster {
  background: var(--accent-soft);
  color: var(--accent);
}

.group-count {
  flex: none;
  font-size: var(--fs-xs);
  color: var(--text-faint);
}

.group-desc {
  margin: 0;
  font-size: var(--fs-xs);
  color: var(--text-muted);
  line-height: 1.6;
}

.host-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.host-chip {
  padding: 3px 9px;
  border-radius: var(--r-pill);
  background: var(--bg-subtle);
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.host-chip.muted {
  color: var(--text-faint);
}

.group-ops {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: auto;
  padding-top: 4px;
}

.ops-sep {
  width: 1px;
  height: 12px;
  background: var(--border);
}

.link {
  text-decoration: none;
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--accent);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
}

.link:hover {
  text-decoration: underline;
}

.link.danger {
  color: var(--danger-text);
}

.form-row {
  margin-bottom: 14px;
}

.form-row label {
  display: block;
  margin-bottom: 6px;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}

.ipt {
  width: 100%;
  height: 36px;
  padding: 0 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  box-sizing: border-box;
  font: inherit;
  font-size: var(--fs-sm);
  color: var(--text);
  outline: none;
}

.ipt:focus {
  border-color: var(--accent);
  box-shadow: 0 0 0 3px var(--accent-soft);
}

.host-pick {
  max-height: 260px;
  overflow-y: auto;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
}

.host-pick-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 12px;
  border-bottom: 1px solid var(--border);
  cursor: pointer;
  font-size: var(--fs-sm);
}

.host-pick-row:last-child {
  border-bottom: 0;
}

.host-pick-row:hover,
.host-pick-row.on {
  background: var(--bg-hover);
}

.hp-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--text);
}

.hp-addr {
  flex: none;
  font-size: var(--fs-xs);
  font-family: var(--font-mono);
  color: var(--text-faint);
}

.pick-empty {
  padding: 16px;
  border: 1px dashed var(--border);
  border-radius: var(--r-md);
  font-size: var(--fs-xs);
  color: var(--text-faint);
  text-align: center;
}
</style>

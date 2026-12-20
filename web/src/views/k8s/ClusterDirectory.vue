<script setup lang="ts">
import { ref, computed, watch, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getMyTeams, type Team } from '@/api/team'
import { useEdition } from '@/composables/useEdition'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { dateLabel } from './kubeObjects'
import { useK8sRead } from './useK8sRead'
import { toErrorText } from '@/api/http'
import {
  saveCluster,
  testConnection,
  testSavedCluster,
  detachCluster,
  type Cluster,
  type ConnectionTest,
} from '@/api/k8s'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'
import StatRow from '@/components/layout/StatRow.vue'
import MetricCard from '@/components/layout/MetricCard.vue'
import { ElMessageBox } from '@/plugins/element-plus'
const props = defineProps<{ clusters: Cluster[]; openConnect: boolean }>()
const emit = defineEmits<{ select: [Cluster]; updated: [] }>()
const { personal } = useEdition()
const { activeTeamId } = useActiveTeam()
const route = useRoute(),
  router = useRouter()
function blank() {
  return {
    name: '',
    endpoint: '',
    teamId: null as number | null,
    namespaces: 'default',
    token: '',
    caPem: '',
    canViewNodes: false,
    canCreateWorkloads: false,
    canWrite: false,
    logsEnabled: false,
  }
}
const editing = ref<number | null>(null),
  visible = ref(props.openConnect),
  form = ref(blank())
const error = ref(''),
  busy = ref(false),
  tested = ref<ConnectionTest | null>(null)
const checks = ref<Record<number, { ok: boolean; checkedAt: string }>>({})
const checked = computed(() => props.clusters.flatMap((c) => (checks.value[c.id] ? [checks.value[c.id]!] : [])))
const memberships = useK8sRead(
  async (): Promise<Team[]> => {
    if (personal.value) return []
    const response = await getMyTeams()
    if (response.code !== 0) throw new Error(response.message)
    return response.data
  },
  () => [personal.value, activeTeamId.value],
)
const teams = computed(() =>
  (memberships.data.value || []).filter(
    (t) => t.myRole === 'ADMIN' && (!activeTeamId.value || t.id === activeTeamId.value),
  ),
)
function teamName(id: number | null) {
  if (!id) return '个人空间'
  return memberships.data.value?.find((t) => t.id === id)?.name || '团队 #' + id
}
let active = true
onUnmounted(() => {
  active = false
  form.value = blank()
})
watch(
  form,
  () => {
    tested.value = null
  },
  { deep: true, flush: 'sync' },
)
watch(
  [teams, visible],
  () => {
    if (visible.value && !editing.value && !form.value.teamId && teams.value.length === 1)
      form.value.teamId = teams.value[0]!.id
  },
  { immediate: true },
)
watch(
  () => props.openConnect,
  (open) => {
    visible.value = open
    if (!open) {
      form.value = blank()
      tested.value = null
      error.value = ''
      editing.value = null
    }
  },
)
function open(c?: Cluster) {
  editing.value = c?.id ?? null
  form.value = c
    ? {
        ...blank(),
        name: c.name,
        endpoint: c.endpoint,
        teamId: c.teamId,
        canViewNodes: c.canViewNodes,
        canWrite: c.canWrite,
        logsEnabled: c.logsEnabled,
        namespaces: c.namespaces.join(', '),
      }
    : blank()
  visible.value = true
  void router.replace({ name: 'k8s', query: { connect: '1' } })
  error.value = ''
  tested.value = null
}
function close() {
  visible.value = false
  if (route.query.connect) void router.replace({ name: 'k8s' })
  form.value = blank()
  error.value = ''
  tested.value = null
}
async function submit(testOnly: boolean) {
  if (busy.value) return
  const data = {
    ...form.value,
    name: form.value.name.trim(),
    endpoint: form.value.endpoint.trim(),
    namespaces: [...new Set(form.value.namespaces.split(/[,，\s]+/).filter(Boolean))],
  }
  if (!personal.value && !data.teamId) {
    error.value = '请选择由你担任组长的团队。'
    return
  }
  if (!data.name || !data.endpoint || !data.namespaces.length || (!editing.value && !data.token.trim())) {
    error.value = '请填写连接名称、API 地址、命名空间和访问凭据。'
    return
  }
  busy.value = true
  error.value = ''
  try {
    if (testOnly) {
      tested.value = await testConnection(data)
    } else {
      await saveCluster(editing.value, data)
      if (active) {
        close()
        emit('updated')
      }
    }
  } catch (e) {
    error.value = toErrorText(e, '操作失败，请检查连接信息与授权范围')
  } finally {
    busy.value = false
  }
}
async function check(c: Cluster) {
  busy.value = true
  error.value = ''
  delete checks.value[c.id]
  try {
    const result = await testSavedCluster(c.id)
    checks.value[c.id] = {
      ok: result.reachable && result.authenticated && result.readable,
      checkedAt: result.checkedAt,
    }
  } catch (e) {
    error.value = toErrorText(e)
    checks.value[c.id] = { ok: false, checkedAt: new Date().toISOString() }
  } finally {
    busy.value = false
  }
}
async function remove(c: Cluster) {
  try {
    await ElMessageBox.confirm(
      '解除后，OpsMind 将无法通过这条连接管理 ' + c.name + '。集群及其资源会保留。',
      '解除集群接入',
      { type: 'warning', confirmButtonText: '解除接入' },
    )
  } catch {
    return
  }
  busy.value = true
  error.value = ''
  try {
    await detachCluster(c.id)
    if (active) emit('updated')
  } catch (e) {
    error.value = toErrorText(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <div class="k-stack">
    <p v-if="error" role="alert" class="k-warn">{{ error }}</p>
    <PanelCard v-if="visible" :title="editing ? '集群连接设置' : '接入已有集群'">
      <form class="k-form" @submit.prevent="submit(false)">
        <label>
          连接名称
          <input v-model="form.name" required maxlength="64" :disabled="busy" />
        </label>
        <label>
          API Server 地址
          <input
            v-model="form.endpoint"
            required
            type="url"
            placeholder="https://集群地址:6443"
            :disabled="busy || editing !== null"
          />
        </label>
        <label v-if="!personal">
          归属范围
          <select v-model="form.teamId" :disabled="busy || editing !== null">
            <option :value="null">选择团队</option>
            <option v-for="t in teams" :key="t.id" :value="t.id">{{ t.name }}</option>
          </select>
        </label>
        <p v-if="memberships.error.value" class="k-warn">
          {{ memberships.error.value }}
          <button type="button" class="k-link" @click="memberships.refresh">重新读取团队</button>
        </p>
        <p v-else-if="!personal && !teams.length && !memberships.loading.value" class="k-info">
          接入集群需要组长权限。请联系当前团队的组长登记连接。
        </p>
        <label>
          允许的命名空间
          <input v-model="form.namespaces" required placeholder="多个名称用逗号分隔" :disabled="busy" />
        </label>
        <label>
          访问令牌
          <input
            v-model="form.token"
            type="password"
            autocomplete="new-password"
            :required="!editing"
            :placeholder="editing ? '留空沿用已有令牌' : ''"
            :disabled="busy"
          />
        </label>
        <label>
          集群 CA 证书（PEM）
          <textarea
            v-model="form.caPem"
            :placeholder="editing ? '留空沿用已有证书' : '使用受信任公共证书时可留空'"
            :disabled="busy"
          ></textarea>
        </label>
        <div class="k-row">
          <label>
            <input v-model="form.canViewNodes" type="checkbox" :disabled="busy" />
            查看节点
          </label>
          <label>
            <input v-model="form.logsEnabled" type="checkbox" :disabled="busy" />
            读取容器日志
          </label>
          <label>
            <input v-model="form.canWrite" type="checkbox" :disabled="busy" />
            申请调整副本
          </label>
            <label v-if="editing === null">
              <input v-model="form.canCreateWorkloads" type="checkbox" :disabled="busy" />
              允许创建应用和一次性任务
            </label>
        </div>
        <p v-if="editing && !form.token" class="k-meta">
          保存设置时将沿用已存凭据并重新检测。集群列表的「测试」可检查已保存的连接。
        </p>
        <p v-if="tested" role="status" class="k-info">
          身份验证与资源读取通过 · {{ tested.namespace }} · {{ dateLabel(tested.checkedAt) }}
        </p>
        <div class="k-actions">
          <button
            type="button"
            class="sk-btn"
            :disabled="busy || !form.token || (!personal && !form.teamId)"
            @click="submit(true)"
          >
            测试连接
          </button>
          <button class="sk-btn sk-btn-primary" :disabled="busy || (!personal && !form.teamId)">
            {{ editing ? '保存设置' : '接入集群' }}
          </button>
          <button type="button" class="k-link" :disabled="busy" @click="close">取消</button>
        </div>
      </form>
    </PanelCard>
    <StatRow v-if="!visible" :columns="3">
      <MetricCard label="已接入集群" :value="clusters.length" hint="当前可见范围" />
      <MetricCard
        label="连接测试通过"
        :value="checked.length ? checked.filter((c) => c.ok).length : '—'"
        hint="本页最近一次测试"
      />
      <MetricCard
        label="连接测试失败"
        :value="checked.length ? checked.filter((c) => !c.ok).length : '—'"
        hint="本页最近一次测试"
      />
    </StatRow>
    <PanelCard title="集群列表" flush>
      <div v-if="clusters.length" class="k-wrap" role="region" aria-label="集群列表" tabindex="0">
        <table class="k-table">
          <thead>
            <tr>
              <th>集群</th>
              <th v-if="!personal">归属团队</th>
              <th>API 地址</th>
              <th>命名空间</th>
              <th>最近检测</th>
              <th>权限</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="c in clusters" :key="c.id">
              <td>
                <button class="k-link" @click="emit('select', c)">{{ c.name }}</button>
              </td>
              <td v-if="!personal">{{ teamName(c.teamId) }}</td>
              <td>{{ c.endpoint }}</td>
              <td>{{ c.namespaces.join('、') }}</td>
              <td>
                <PanelStatus
                  v-if="checks[c.id]"
                  :status="checks[c.id]?.ok ? 'online' : 'failed'"
                  :label="checks[c.id]?.ok ? '通过' : '失败'"
                  dot
                />
                <span v-else>本页尚未检测</span>
                <div v-if="checks[c.id]" class="k-meta">{{ dateLabel(checks[c.id]?.checkedAt) }}</div>
              </td>
                <td>{{ c.canManage ? '管理连接' : (c.canWrite || c.canCreateWorkloads) && c.managedEnabled ? '按命名空间授权' : '只读' }}</td>
              <td>
                <div class="k-actions">
                  <button class="k-link" :disabled="busy" @click="emit('select', c)">进入</button>
                  <button v-if="c.canManage" class="k-link" :disabled="busy" @click="check(c)">测试</button>
                  <button v-if="c.canManage" class="k-link" :disabled="busy" @click="open(c)">设置</button>
                  <button v-if="c.canManage" class="k-link" :disabled="busy" @click="remove(c)">解除接入</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-else class="k-empty">还没有可查看的集群。接入已有集群，或在主机上创建 K3s 集群后再接入。</p>
    </PanelCard>
  </div>
</template>

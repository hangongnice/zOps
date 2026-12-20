<script setup lang="ts">
import { toErrorText } from '@/api/http'
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { listUsers, type PlatformUser } from '@/api/user'
import {
  approveGrant,
  listPendingGrants,
  rejectGrant,
  revokeGrant,
  type DeployGrant,
} from '@/api/deploy'
import PageHeader from '@/components/layout/PageHeader.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'

const pending = ref<DeployGrant[]>([])
const approved = ref<DeployGrant[]>([])
const users = ref<PlatformUser[]>([])
const loading = ref(false)
/** 加载失败与「没有数据」是两回事：后端没起时不能显示成「暂无申请」。 */
const loadError = ref('')

function nameOf(userId: number) {
  const u = users.value.find((x) => x.id === userId)
  return u ? (u.nickname || u.username) : `用户 #${userId}`
}

function fmt(iso?: string | null) {
  return iso ? new Date(iso).toLocaleString('zh-CN') : '—'
}

/** 申请人期望的生效时间与时长：未填则显示「尽快 / 由审批人定」。 */
function windowOf(g: DeployGrant) {
  const start = g.requestedStart ? fmt(g.requestedStart) : '尽快'
  const hours = g.requestedHours && g.requestedHours > 0
    ? `${g.requestedHours} 小时`
    : '待审批人填写'
  return `${start} · ${hours}`
}

async function load() {
  loading.value = true
  try {
    const [u, p, a] = await Promise.all([
      listUsers(),
      listPendingGrants('PENDING'),
      listPendingGrants('APPROVED'),
    ])
    if (u.code === 0) users.value = u.data || []
    if (p.code === 0) pending.value = p.data || []
    if (a.code === 0) {
      approved.value = (a.data || []).filter((g) => g.valid)
    }
  } catch (e) {
    loadError.value = '加载失败，请稍后重试；如持续失败，请联系管理员'
    ElMessage.error(loadError.value)
  } finally {
    loading.value = false
  }
}

function askHours(title: string): Promise<string> {
  return ElMessageBox.prompt(
    '有效期填小时数，0 表示永久',
    title,
    {
      inputValue: '8',
      inputPlaceholder: '按小时填，0 = 永久',
      inputValidator: (v: string) => {
        const n = Number(v)
        return (!Number.isNaN(n) && n >= 0 && n <= 8760)
          || '请填 0–8760 之间的数字'
      },
      confirmButtonText: '确定',
      cancelButtonText: '取消',
    },
  ).then((r) => r.value)
}

async function approve(g: DeployGrant) {
  let value
  try {
    value = await askHours(`批准「${nameOf(g.userId)}」的部署授权`)
  } catch {
    return // 用户取消
  }
  try {
    const r = await approveGrant(g.id, Number(value))
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success('已批准')
    await load()
  } catch (e) {
    // 取消和请求失败分开：共用 catch 会把断网当成「用户取消」，审批静默失败
    ElMessage.error(toErrorText(e, '审批失败，请稍后再试'))
  }
}

async function reject(g: DeployGrant) {
  let value: string
  try {
    const res = await ElMessageBox.prompt(
      `拒绝「${nameOf(g.userId)}」的申请，请填写理由，申请人能看到`,
      '拒绝申请',
      {
        inputPlaceholder: '例如：该主机为生产集群节点，暂不开放部署',
        inputValidator: (v: string) => (v && v.trim() ? true : '请填写理由'),
        confirmButtonText: '拒绝',
        cancelButtonText: '取消',
      },
    )
    value = res.value
  } catch {
    return // 用户取消
  }
  try {
    const r = await rejectGrant(g.id, value.trim())
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success('已拒绝')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '操作失败，请稍后再试'))
  }
}

async function revoke(g: DeployGrant) {
  try {
    await ElMessageBox.confirm(
      `确定收回「${nameOf(g.userId)}」的部署授权？收回后对方下一条命令就会被拒绝。`,
      '收回授权',
      { type: 'warning', confirmButtonText: '收回', cancelButtonText: '取消' },
    )
  } catch {
    return // 用户取消
  }
  try {
    const r = await revokeGrant(g.id)
    if (r.code !== 0) {
      ElMessage.error(r.message)
      return
    }
    ElMessage.success('已收回')
    await load()
  } catch (e) {
    ElMessage.error(toErrorText(e, '收回失败，请稍后再试'))
  }
}

onMounted(load)
</script>

<template>
  <div class="sk-page">
    <PageHeader
      title="部署授权"
      desc="用户可在「运维助手」中申请部署授权。批准后可在授权范围内执行部署变更，授权到期失效，也可提前收回。"
    >
      <template #actions>
        <button class="sk-btn sk-btn-ghost" :disabled="loading" @click="load">刷新</button>
      </template>
    </PageHeader>

    <div class="sk-body">
      <PanelState v-if="loadError" kind="error" title="加载失败" :message="loadError" @retry="load" />

      <template v-else>
        <PanelCard title="待审批" :hint="`${pending.length} 条`" flush>
          <el-table :data="pending" style="width: 100%" empty-text="暂无待审批申请">
            <el-table-column label="申请人" width="140" show-overflow-tooltip>
              <template #default="{ row }">{{ nameOf(row.userId) }}</template>
            </el-table-column>
            <el-table-column prop="purpose" label="用途" min-width="180" show-overflow-tooltip />
            <el-table-column label="期望生效 · 时长" width="210">
              <template #default="{ row }">{{ windowOf(row) }}</template>
            </el-table-column>
            <el-table-column label="变更计划" min-width="240">
              <template #default="{ row }">
                <span class="plan">{{ row.planText || '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="申请时间" width="170">
              <template #default="{ row }">{{ fmt(row.requestedAt) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="130" fixed="right">
              <template #default="{ row }">
                <div class="row-acts">
                  <button class="link-btn" @click="approve(row)">批准</button>
                  <button class="link-btn danger" @click="reject(row)">拒绝</button>
                </div>
              </template>
            </el-table-column>
          </el-table>
        </PanelCard>

        <PanelCard title="有效授权" :hint="`${approved.length} 条`" flush>
          <el-table :data="approved" style="width: 100%" empty-text="暂无有效部署授权">
            <el-table-column label="用户" width="160" show-overflow-tooltip>
              <template #default="{ row }">{{ nameOf(row.userId) }}</template>
            </el-table-column>
            <el-table-column prop="purpose" label="说明" min-width="300" show-overflow-tooltip />
            <el-table-column label="到期时间" width="190">
              <template #default="{ row }">{{ row.expiresAt ? fmt(row.expiresAt) : '永久' }}</template>
            </el-table-column>
            <el-table-column label="操作" width="110" fixed="right">
              <template #default="{ row }">
                <button class="link-btn danger" @click="revoke(row)">收回</button>
              </template>
            </el-table-column>
          </el-table>
        </PanelCard>
      </template>
    </div>
  </div>
</template>

<style scoped>
/* 变更计划是多行文本：保留换行、长串折行 */
.plan {
  white-space: pre-wrap;
  word-break: break-word;
}

.row-acts {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
}
</style>

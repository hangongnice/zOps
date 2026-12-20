<script setup lang="ts">
import RefreshProgress from '@/components/panel/RefreshProgress.vue'
/**
 * 访问日志：面板自身的登录尝试。
 *
 * <p>区别于「登录日志」页签 —— 那一页是主机上的 SSH 登录历史，
 * 这一页是**谁登录了这个平台**。看着像同一件事，实际是两个完全不同的入口：
 * 一个是目标机的 sshd 记录，一个是本系统的 login_log 表。
 */
import { onMounted, reactive, ref } from 'vue'
import { toErrorText } from '@/api/http'
import { queryLoginLogs, type LoginLogItem } from '@/api/loginlog'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelPager from '@/components/panel/PanelPager.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import PanelState from '@/components/panel/PanelState.vue'
import PanelStatus from '@/components/panel/PanelStatus.vue'

const PAGE_SIZE = 20

const items = ref<LoginLogItem[]>([])
const total = ref(0)
const page = ref(0)
const loading = ref(false)
const error = ref('')

const filters = reactive({
  status: 'all' as 'all' | 'success' | 'failed',
  keyword: '',
})

async function load() {
  loading.value = true
  error.value = ''
  try {
    const r = await queryLoginLogs({
      status: filters.status,
      keyword: filters.keyword,
      page: page.value,
      size: PAGE_SIZE,
    })
    if (r.code === 0) {
      items.value = r.data.items
      total.value = r.data.total
    } else {
      error.value = r.message || '读取访问日志失败'
    }
  } catch (e) {
    error.value = toErrorText(e, '读取访问日志失败')
  } finally {
    loading.value = false
  }
}

function apply() {
  page.value = 0
  void load()
}

function goPage(p: number) {
  page.value = p
  void load()
}

function fmtTime(s: string | null): string {
  if (!s) return '—'
  const d = new Date(s)
  if (Number.isNaN(d.getTime())) return s
  return d.toLocaleString('zh-CN', { hour12: false })
}

onMounted(load)
</script>

<template>
  <PanelCard title="访问日志" :hint="`共 ${total} 条`" flush>
    <template #actions>
      <RefreshProgress inline :pending="loading && items.length > 0" />
      <el-select v-model="filters.status" style="width: 120px" placeholder="状态" @change="apply">
        <el-option label="全部状态" value="all" />
        <el-option label="成功" value="success" />
        <el-option label="失败" value="failed" />
      </el-select>
      <PanelSearch v-model="filters.keyword" placeholder="搜 IP / 账号 / 设备" style="width: 220px" @search="apply" />
      <button class="sk-btn sk-btn-ghost" @click="apply">查询</button>
    </template>

    <PanelState
      v-if="error && !loading"
      kind="error"
      title="读取访问日志失败"
      :message="error"
      @retry="load"
    />

    <PanelState v-if="loading && !items.length" kind="loading" title="正在读取日志…" />
    <el-table
      v-else
      :aria-busy="loading"
      :data="items"
      class="table-fill"
      :fit="false"
      :empty-text="error ? ' ' : '暂无登录记录'"
    >
      <el-table-column label="登录 IP" width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ row.ip || '—' }}</template>
      </el-table-column>
      <el-table-column label="登录地址" width="130">
        <template #default="{ row }">{{ row.address || '—' }}</template>
      </el-table-column>
      <el-table-column prop="username" label="账号" width="130" show-overflow-tooltip />
      <el-table-column label="用户代理" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <span>{{ row.uaName || '—' }}</span>
          <span v-if="row.userAgent" class="ua-raw" :title="row.userAgent">{{ row.userAgent }}</span>
        </template>
      </el-table-column>
      <el-table-column label="登录状态" width="120">
        <template #default="{ row }">
          <PanelStatus :status="row.success ? 'success' : 'failed'" />
          <div v-if="!row.success && row.reason" class="why">{{ row.reason }}</div>
        </template>
      </el-table-column>
      <el-table-column label="时间" width="180">
        <template #default="{ row }">{{ fmtTime(row.createdAt) }}</template>
      </el-table-column>
    </el-table>

    <PanelPager :page="page" :page-size="PAGE_SIZE" :total="total" @update:page="goPage" />
  </PanelCard>
</template>

<style scoped>
/* 原始 UA 串太长，压成一行小字跟着设备名，hover 看全文 */
.ua-raw {
  display: block;
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--text-faint);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 100%;
}

.why {
  margin-top: 2px;
  font-size: var(--fs-xs);
  color: var(--danger);
}
</style>

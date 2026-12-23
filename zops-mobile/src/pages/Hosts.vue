<script setup lang="ts">
import { hostTools, resources } from '../lib/catalog'
import SessionBar from '../components/SessionBar.vue'
import Frame from '../components/Frame.vue'
import I from '../components/I.vue'
import { useRoute, useRouter } from 'vue-router'
import { computed, onMounted } from 'vue'
import { hosts, fleet, filter, search, sync, refreshing, env, errors } from '../lib/state'
import { percent, reachable, statusLabel } from '../lib/rules'
import type { HostSummary } from '../lib/models'
const route = useRoute(),
  router = useRouter(),
  pick = String(route.query.pick || '')
const titles: Record<string, string> = { files: '选择文件主机', terminal: '选择终端主机', ai: '选择排查主机' }
const tool = hostTools.find((t) => t.key === pick)
const resource = resources.find((t) => t.key === pick)
if (pick === 'containers') titles.containers = '容器与日志 · 选主机'
if (resource) titles[pick] = resource.label + ' · 选主机'
const matches = (h: HostSummary, f: string) =>
  f === '告警'
    ? h.openAlerts > 0
    : f === '过期'
      ? h.stale || h.status === 'unknown'
      : f === '在线'
        ? h.status === 'online'
        : f === '离线'
          ? h.status === 'offline'
          : true
const pending = computed(() => new Set(hosts.value.filter(h => h.hostKeyFp === null || h.hostKeyFp === '').map(h => String(h.id))))
const items = computed(() =>
  (fleet.value?.hosts || []).filter(
    (h) =>
      matches(h, filter.value) &&
      [h.name, h.address].some((x) => x?.toLowerCase().includes(search.value.trim().toLowerCase()))
  )
)
const metrics = ['cpu', 'mem', 'disk'] as const
function clearFilters() {
  filter.value = '全部'
  search.value = ''
}
function open(h: HostSummary) {
  if (resource) return router.push('/resources/' + h.hostId + '/' + resource.key)
  if (pick === 'containers') return router.push('/records?kind=containers&host=' + h.hostId)
  if (tool) return router.push('/ops/' + h.hostId + '/' + tool.key)
  router.push(pick === 'ai' ? '/ai?host=' + h.hostId : '/' + (pick || 'host') + '/' + h.hostId)
}
onMounted(() => {
  if (!refreshing.value && !fleet.value) void sync()
})
</script>
<template>
  <Frame
    :title="tool ? tool.label + ' · 选主机' : titles[pick] || '主机'"
    :tab="pick ? undefined : '/hosts'"
    :refresh="sync"
    :loading="refreshing"
    :error="errors.find((x) => x.startsWith('监控'))"
  >
    <template #right
      ><button v-if="!pick" class="link" @click="router.push('/groups')">分组</button
      ><button v-if="!pick" class="back" aria-label="新建主机" @click="router.push('/host-edit')">
        <I name="plus" /></button
    ></template>
    <SessionBar v-if="!pick || pick === 'terminal'" />
    <label class="search"
      ><I name="search" :n="18" /><input
        type="search"
        v-model="search"
        aria-label="搜索主机名或地址"
        placeholder="搜索主机名或地址"
    /></label>
    <div class="tabs">
      <button
        v-for="f in ['全部', '在线', '告警', '离线', '过期']"
        class="tab"
        :class="{ on: filter === f }"
        :aria-pressed="filter === f"
        @click="filter = f"
      >
        <span>{{ f }}</span>
      </button>
    </div>
    <div class="stack">
      <button v-for="h in items" :key="h.hostId" class="card" @click="open(h)">
        <span class="between"
          ><span class="grow"
            ><strong>{{ h.name }}</strong> <small>{{ env(h) }}</small></span
          >
          <span v-if="h.openAlerts" class="badge red">{{ h.openAlerts }} 告警</span>
          <span :class="reachable(h) ? 'green' : h.status === 'offline' && !h.stale ? 'muted' : 'amber'"
            ><i class="dot" /> {{ pending.has(String(h.hostId)) ? '待确认指纹' : statusLabel(h) }}</span
          > </span
        ><small class="block">{{ h.address }}</small
        ><span class="sp block" />
        <span v-if="reachable(h)" class="grid">
          <span v-for="(k, i) in metrics" :class="(h[k] ?? 0) >= 90 ? 'red' : 'meter-' + k"
            ><span class="between" style="gap: 2px"
              ><small>{{ ['CPU', '内存', '磁盘'][i] }}</small
              ><b>{{ percent(h[k]) }}</b></span
            >
            <span class="bars block"
              ><i :style="{ width: Math.min(100, Math.max(0, h[k] ?? 0)) + '%' }" /></span
          ></span>
        </span>
        <span v-else class="sub"
          >{{ h.collectedAt ? '最近采集 ' + new Date(h.collectedAt).toLocaleString() : '暂无有效采样' }} ·
          当前指标不可用</span
        >
      </button>
      <div v-if="!refreshing && !items.length && fleet" class="empty">
        {{ fleet.total ? '没有匹配的主机' : '当前没有可见主机'
        }}<button v-if="fleet.total" class="btn full" @click="clearFilters">清空筛选</button>
      </div>
    </div>
  </Frame>
</template>

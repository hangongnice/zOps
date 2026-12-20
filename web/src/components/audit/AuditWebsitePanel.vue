<script setup lang="ts">
/**
 * 网站日志：平台托管站点的 nginx 访问与错误日志。
 *
 * <p>只覆盖平台自己建的站点（配置文件名带 aiops- 前缀）。
 * 手工在主机上配的站点读不到 —— 那是刻意的：能读任意 nginx 日志
 * 等于能读任意路径，和「只动自己建的东西」这条总规矩冲突。
 *
 * <p>用终端视图而不是表格：nginx 的日志行本身就是给人扫的，
 * 拆成列反而把一条请求的上下文拆散。
 */
import { computed, onMounted, ref, watch } from 'vue'
import { toErrorText } from '@/api/http'
import { getWebsiteLogs, listWebsites, type WebsiteSite } from '@/api/website'
import { listHosts, type Host } from '@/api/host'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelState from '@/components/panel/PanelState.vue'

const hosts = ref<Host[]>([])
const hostsLoading = ref(true)
const hostsError = ref('')
const hostId = ref<number | null>(null)
const sites = ref<WebsiteSite[]>([])
const siteName = ref('')
const logKind = ref<'access' | 'error'>('access')
const lines = ref<string[]>([])
const loading = ref(false)
const error = ref('')
const loaded = ref(false)
/** 站点列表与日志各一套请求：切换主机/站点后旧的迟到响应不能写回来。 */
const sitesError = ref('')
let sitesVersion = 0
let loadVersion = 0

const hint = computed(() => (loaded.value ? `最后 ${lines.value.length} 行` : ''))

/** 读站点列表：固定主机 + 序号，回来时主机已经换了就丢弃。 */
async function fetchSites(): Promise<WebsiteSite[] | null> {
  if (!hostId.value) return null
  const targetId = hostId.value
  const version = ++sitesVersion
  sitesError.value = ''
  try {
    const r = await listWebsites(targetId)
    if (version !== sitesVersion || hostId.value !== targetId) return null
    if (r.code !== 0) {
      sitesError.value = r.message || '读取站点列表失败'
      return []
    }
    return r.data?.sites || []
  } catch (e) {
    if (version !== sitesVersion || hostId.value !== targetId) return null
    if (version === sitesVersion && hostId.value === targetId) {
      sitesError.value = toErrorText(e, '读取站点列表失败')
    }
    return []
  }
}

/** 手动重读站点列表（失败后的重试入口）。 */
async function reloadSites() {
  const list = await fetchSites()
  if (list == null || hostId.value == null) return
  sites.value = list
  if (!list.some((s) => s.name === siteName.value)) {
    siteName.value = list[0]?.name ?? ''
  }
  if (siteName.value) void load()
}

async function load() {
  const targetId = hostId.value
  const site = siteName.value
  if (!targetId || !site) {
    lines.value = []
    loaded.value = false
    return
  }
  const version = ++loadVersion
  loading.value = true
  error.value = ''
  try {
    const r = await getWebsiteLogs(targetId, site, 500)
    if (version !== loadVersion || hostId.value !== targetId || siteName.value !== site) return
    if (r.code === 0) {
      lines.value = logKind.value === 'access' ? r.data.access : r.data.error
      loaded.value = true
    } else {
      error.value = r.message || '读取网站日志失败'
      lines.value = []
      loaded.value = true
    }
  } catch (e) {
    if (version !== loadVersion || hostId.value !== targetId || siteName.value !== site) return
    error.value = toErrorText(e, '读取网站日志失败')
    lines.value = []
    loaded.value = true
  } finally {
    if (version === loadVersion) loading.value = false
  }
}

watch([logKind], () => {
  void load()
})

watch(siteName, () => {
  void load()
})

watch(hostId, async () => {
  loadVersion += 1
  sitesVersion += 1
  loaded.value = false
  loading.value = false
  lines.value = []
  sites.value = []
  siteName.value = ''
  sitesError.value = ''
  const list = await fetchSites()
  if (list == null || hostId.value == null) return
  sites.value = list
  siteName.value = list[0]?.name ?? ''
  if (siteName.value) void load()
})

async function loadHosts() {
  hostsLoading.value = true
  hostsError.value = ''
  try {
    const h = await listHosts()
    if (h.code !== 0) {
      hostsError.value = h.message || '主机列表加载失败'
      return
    }
    hosts.value = h.data ?? []
    if (hosts.value.length && !hosts.value.some((host) => host.id === hostId.value)) hostId.value = hosts.value[0].id
  } catch (e) {
    hostsError.value = toErrorText(e, '主机列表加载失败')
  } finally {
    hostsLoading.value = false
  }
}

onMounted(loadHosts)
</script>

<template>
  <PanelState v-if="hostsLoading" kind="loading" title="正在读取主机列表…" />
  <PanelState
    v-else-if="hostsError"
    kind="error"
    title="主机列表加载失败"
    :message="hostsError"
    @retry="loadHosts"
  />
  <PanelState
    v-else-if="!hosts.length"
    kind="empty"
    title="暂无可管理的主机"
    sub="请先前往「主机管理」添加主机，再查看站点日志。"
  />

  <PanelCard v-else title="网站日志" :hint="hint" tight>
    <template #actions>
      <el-select v-model="hostId" style="width: 180px" placeholder="选择主机">
        <el-option v-for="h in hosts" :key="h.id" :label="h.name" :value="h.id" />
      </el-select>
      <el-select v-model="siteName" style="width: 200px" placeholder="选择站点">
        <el-option v-for="s in sites" :key="s.name" :label="s.name" :value="s.name" />
      </el-select>
      <el-select v-model="logKind" style="width: 130px">
        <el-option label="运行日志" value="access" />
        <el-option label="错误日志" value="error" />
      </el-select>
      <button class="sk-btn sk-btn-ghost" :disabled="loading || !siteName" @click="load">
        {{ loading ? '读取中…' : '刷新' }}
      </button>
    </template>

    <PanelState
      v-if="sitesError"
      kind="error"
      title="读取站点列表失败"
      :message="sitesError"
      @retry="reloadSites"
    />

    <PanelState
      v-else-if="!sites.length && hostId && !loading && !error"
      kind="empty"
      title="该主机暂无平台创建的站点"
      sub="到「网站」页建一个，访问日志与错误日志会自动按站点分文件。"
    />

    <PanelState
      v-else-if="error"
      kind="error"
      title="读取网站日志失败"
      :message="error"
      @retry="load"
    />

    <PanelState
      v-else-if="!loaded && !loading"
      kind="empty"
      title="尚未读取日志"
      sub="选好站点与日志类型后点「刷新」。"
    />

    <div v-else class="term" role="log">
      <template v-if="lines.length">
        <div v-for="(l, i) in lines" :key="i" class="term-row">{{ l }}</div>
      </template>
      <p v-else class="term-empty">
        {{ logKind === 'access' ? '该站点暂无访问记录。' : '该站点暂无错误日志。' }}
      </p>
    </div>
  </PanelCard>
</template>

<style scoped>
.term {
  max-height: 62vh;
  overflow: auto;
  padding: 10px 14px;
  background: var(--term-bg);
  border: 1px solid var(--term-border);
  border-radius: var(--r-sm);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 1.7;
  color: var(--term-text);
}

.term-row {
  white-space: pre-wrap;
  word-break: break-all;
}

.term-empty {
  margin: 0;
  color: var(--text-faint);
}
</style>

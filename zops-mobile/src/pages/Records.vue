<script setup lang="ts">
import { useRouter, useRoute } from 'vue-router'
import Frame from '../components/Frame.vue'
import { useListState } from '../lib/listState'
import Row from '../components/Row.vue'
import I from '../components/I.vue'
import { api, hostName, hosts, useLoad, tell } from '../lib/state'
import { executionResult } from '../lib/auditResult'
import { actions, controls, type Control } from '../lib/changes'
import { ask } from '../lib/ui'
import { useWrite, withLock } from '../lib/write'
import { same, when } from '../lib/rules'
import { routeId } from '../lib/entityId'
import type { AuditPageData, AuditDetail, InspectionRun, ContainerItem, ContainerLogs } from '../lib/models'
const route = useRoute(),
  router = useRouter(),
  q = route.query
const host = routeId(q.host),
  audit = routeId(q.audit),
  container = String(q.container || '')
const inspect = q.kind === 'inspect',
  containers = q.kind === 'containers'
const title = inspect
  ? '最近巡检'
  : containers
    ? container
      ? '容器日志'
      : '容器与服务'
    : audit
      ? '审计详情'
      : '操作审计'
const { page, keyword, term } = useListState({ page: 0, keyword: '', term: '' })
const { data, error, loading, refresh } = useLoad(async () => {
  const c = api()
  if (inspect) return { runs: await c.get<InspectionRun[]>('/inspections/latest') }
  if (containers && host) {
    const path = '/hosts/' + host + '/containers'
    if (container)
      return {
        log: await c.get<ContainerLogs>(path + '/' + encodeURIComponent(container) + '/logs?tail=200', 60000)
      }
    return {
      docker: await c.get<{ available: boolean; message: string; containers: ContainerItem[] }>(path, 60000)
    }
  }
  if (audit) return { record: await c.get<AuditDetail>('/audits/' + audit) }
  return {
    audit: await c.get<AuditPageData>(
      '/audits?size=20&page=' +
        page.value +
        (host ? '&hostId=' + host : '') +
        '&keyword=' +
        encodeURIComponent(term.value)
    )
  }
})
const { busy, run, error: controlError, commit, uncertain } = useWrite()
function control(v: ContainerItem, act: Control) {
  void run(async () => {
    if (!host || !controls(v.state).includes(act) || !/^[0-9a-f]{6,64}$/i.test(v.id))
      throw Error('无效的容器状态或标识，请刷新')
    const h = hosts.value.find((t) => same(t.id, host))
    if (!h?.canWriteManaged) throw Error('当前账号没有此主机的变更权限')
    const label = actions[act] + '容器'
    if (
      !(await ask(
        label + '？',
        h.name +
          ' · ' +
          (h.env || '未标环境') +
          '\n' +
          v.name +
          ' · ' +
          v.id +
          '\n镜像：' +
          v.image +
          '\n该操作会改变服务状态，可能影响正在处理的请求。',
        label,
        true
      ))
    )
      return
    const c = api(),
      base = '/hosts/' + host + '/containers'
    await withLock('HOST', host, label, async () => {
      const latest = await c.get<{ containers: ContainerItem[] }>(base, 60000)
      const target = latest.containers.find((x) => x.id === v.id)
      if (!target || target.name !== v.name || target.state !== v.state || target.image !== v.image)
        throw Error('容器已变化，请刷新后再确认')
      await commit(() => c.post(base + '/' + v.id + '/' + act, {}, 120000))
    })
    await refresh()
    tell(error.value ? '已收到操作回执，状态读取失败，请重新核对' : '已收到操作回执，容器列表已更新')
  })
}
function search() {
  term.value = keyword.value.trim()
  query(0)
}
function query(n: number) {
  page.value = n
  void refresh()
}
const status = { RUNNING: '运行中', NORMAL: '正常', ABNORMAL: '异常', FAILED: '失败', UNKNOWN: '待核对' }
</script>
<template>
  <Frame :title="title" :refresh="() => refresh()" :loading="loading || busy" :error="controlError || error">
    <template #right
      ><button class="link" v-if="inspect" @click="router.push('/inspections')">巡检编排</button></template
    >
    <div v-if="host" class="chip">{{ hostName(host) }} · #{{ host }}</div>
    <form v-if="!inspect && !containers && !audit" class="search" @submit.prevent="search">
      <I name="search" :n="17" /><input v-model="keyword" type="search" placeholder="搜索审计关键字" aria-label="审计关键字" /><button
        class="link"
      >
        查询
      </button>
    </form>
    <div class="sp" />
    <template v-if="data?.audit">
      <p v-if="!data.audit.items.length" class="empty">暂无匹配的审计记录</p>
      <div v-else class="card group">
        <Row
          v-for="a in data.audit.items"
          :key="a.id"
          :title="a.command || a.sourceLabel || '审计 #' + a.id"
          :sub="when(a.createdAt) + ' · ' + a.operator + ' · ' + executionResult(a)"
          @click="router.push('/records?audit=' + a.id)"
        />
      </div>
      <div class="between">
        <button class="link" :disabled="!page" @click="query(page - 1)">上一页</button
        ><small>共 {{ data.audit.total }} 条</small
        ><button class="link" :disabled="(page + 1) * 20 >= data.audit.total" @click="query(page + 1)">
          下一页
        </button>
      </div>
    </template>
    <div class="card audit-record" v-if="data?.record">
      <div class="between">
        <h2 class="form-title"><I name="scroll-text" />{{ executionResult(data.record) }}</h2>
        <small>#{{ data.record.id }}</small>
      </div>
      <div class="detail"><span>操作人</span><b>{{ data.record.operator || '—' }}</b></div>
      <div class="detail"><span>目标</span><span>{{ data.record.hostId ? hostName(data.record.hostId) : '平台操作' }}</span></div>
      <div class="detail"><span>来源</span><span>{{ data.record.sourceLabel || data.record.source || '—' }}</span></div>
      <div class="detail"><span>时间</span><span>{{ when(data.record.createdAt) }}</span></div>
      <div class="detail" v-if="Number.isFinite(data.record.durationMs) && data.record.durationMs >= 0">
        <span>耗时</span><span>{{ data.record.durationMs }} ms</span>
      </div>
      <pre class="log">{{ data.record.command }}</pre>
      <p v-if="data.record.rejectReason">{{ data.record.rejectReason }}</p>
      <details>
        <summary>执行输出</summary>
        <pre class="log">{{ data.record.stdout || '无标准输出' }}</pre>
        <template v-if="data.record.stderr">
          <p class="sub">标准错误</p>
          <pre class="log">{{ data.record.stderr }}</pre>
        </template>
      </details>
    </div>
    <div class="stack" v-if="data?.runs">
      <div class="card" v-for="r in data.runs" :key="r.id">
        <div class="between">
          <h3>{{ hostName(r.hostId) }}</h3>
          <span class="badge" :class="{ red: r.status === 'FAILED' || r.status === 'ABNORMAL' }">{{
            status[r.status]
          }}</span>
        </div>
        <small>{{ when(r.startedAt) }}</small>
        <p class="wrap">{{ r.summary || '未提供摘要' }}</p>
        <button v-if="r.sessionId" class="link" @click="router.push('/ai/' + r.sessionId)">
          查看关联会话
        </button>
      </div>
      <p class="empty" v-if="!data.runs.length">暂无巡检记录</p>
    </div>
    <div v-if="data?.docker" class="stack">
      <p v-if="!data.docker.available" class="empty">{{ data.docker.message || '容器服务不可用' }}</p>
      <p v-else-if="!data.docker.containers?.length" class="empty">暂无容器</p>
      <div v-for="v in data.docker.containers" :key="v.id" class="card">
        <Row
          icon="box"
          :title="v.name"
          :sub="v.image + ' · ' + v.status"
          @click="router.push({ path: '/records', query: { ...q, container: v.id } })"
          ><span class="badge" :class="{ green: v.state === 'running' }">{{ v.state }}</span></Row
        >
        <div class="actions" v-if="hosts.find((h) => same(h.id, host))?.canWriteManaged">
          <button
            class="link"
            :class="{ stop: act === 'stop', pause: act === 'pause' }"
            v-for="act in controls(v.state)"
            :key="act"
            :disabled="busy || uncertain"
            @click="control(v, act)"
          >
            {{ actions[act] }}
          </button>
        </div>
      </div>
    </div>
    <template v-if="data?.log"
      ><p class="sub">容器 {{ container }} · 最近 200 行</p>
      <pre class="log">{{ data.log.text || '暂无日志' }}</pre>
    </template>
  </Frame>
</template>

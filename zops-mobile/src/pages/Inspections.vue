<script setup lang="ts">
import { ref, computed } from 'vue'
import { useRoute, useRouter, onBeforeRouteLeave } from 'vue-router'
import Frame from '../components/Frame.vue'
import Row from '../components/Row.vue'
import { api, auth, hostName, hosts, useLoad, tell } from '../lib/state'
import { same, when } from '../lib/rules'
import { ask } from '../lib/ui'
import { newRequestId } from '../lib/requestId'
import { planBody, type Plan } from '../lib/changes'
import { useWrite, withLock } from '../lib/write'
import type { InspectionRun } from '../lib/models'
const router = useRouter(),
  id = String(useRoute().params.id || ''),
  creating = id === 'new'
const base = '/inspections/policies'
const f = ref({ name: '', cronExpr: '0 9 * * *', focus: '', enabled: 0, mailNotify: 0 })
const ids = ref<string[]>([]),
  filter = ref(''),
  done = ref(false),
  info = ref(''),
  since = ref(0)
const { commit, run, busy, uncertain, error } = useWrite()
const {
  data,
  loading,
  error: readError,
  refresh
} = useLoad(async () => {
  const list = await api().get<Plan[]>(base)
  const plan = list.find((v) => same(v.id, id))
  if (id && !creating && !plan) throw Error('策略已被删除或不可见')
  if (plan) {
    const { name, cronExpr, focus, enabled, mailNotify } = plan
    f.value = { name, cronExpr, focus, enabled, mailNotify }
    ids.value = plan.hostIds.split(',').filter(Boolean)
  }
  return { list, plan }
}, !creating)
const records = useLoad(
  () => api().get<InspectionRun[]>('/inspections/runs?policyId=' + id),
  !!id && !creating
)
const plan = computed(() => data.value?.plan)
const writable = computed(
  () => creating || (!!plan.value && plan.value.createdBy === auth.value?.me.username)
)
const visible = computed(() =>
  hosts.value.filter((h) => h.name.toLowerCase().includes(filter.value.trim().toLowerCase()))
)
const hidden = computed(() => ids.value.filter((i) => !hosts.value.some((h) => same(h.id, i))))
const payload = () => planBody({ ...f.value, hostIds: ids.value.join(',') })
const dirty = computed(() => {
  if (!writable.value) return false
  if (creating) return !!(f.value.name || f.value.focus || ids.value.length)
  try {
    return !!plan.value && JSON.stringify(payload()) !== JSON.stringify(planBody(plan.value))
  } catch {
    return true
  }
})
const results = { RUNNING: '运行中', NORMAL: '正常', ABNORMAL: '异常', FAILED: '失败', UNKNOWN: '待核对' }
onBeforeRouteLeave(
  () =>
    !auth.value ||
    busy.value ||
    done.value ||
    !dirty.value ||
    ask('放弃当前修改？', '表单修改尚未保存。', '放弃', true)
)
function perform(action: 'save' | 'run' | 'remove') {
  const labels = { save: '保存策略', run: '立即巡检', remove: '删除策略' }
  const label = labels[action]
  void run(async () => {
    if (!writable.value || hidden.value.length) throw Error('不能操作包含不可见主机的策略')
    const c = api(),
      body = payload(),
      old = plan.value
    const detail =
      body.name +
      '\n目标：' +
      ids.value.map((v) => hostName(v) + ' (#' + v + ')').join('、') +
      '\n' +
      body.focus
    const hint =
      action === 'run'
        ? '将使用当前账号模型额度立即发起巡检。'
        : action === 'remove'
          ? '删除后无法恢复。'
          : body.enabled
            ? '启用自动巡检，按服务端时区执行：' + body.cronExpr
            : '保存后策略处于停用状态。'
    if (!(await ask(label + '？', detail + '\n' + hint, label, action !== 'save' || !!body.enabled))) return
    if (creating) await commit(() => c.post(base, body, 30000, newRequestId()))
    else
      await withLock('INSPECTION', id, label, async () => {
        const current = (await c.get<Plan[]>(base)).find((x) => same(x.id, id))
        if (
          !current ||
          !old ||
          current.createdBy !== old.createdBy ||
          JSON.stringify(planBody(current)) !== JSON.stringify(planBody(old))
        )
          throw Error('策略已变化，请重新打开后核对')
        if (action === 'run') {
          const r = await commit(() => c.post<{ ok: boolean; acceptedAt?: number }>(base + '/' + id + '/run'))
          if (!r.ok) throw Error('未取得受理回执，请核对记录')
          since.value = r.acceptedAt || Date.now()
          info.value = '巡检已受理。请刷新下方记录核对执行结果。'
          await records.refresh()
        } else if (action === 'remove') await commit(() => c.remove(base + '/' + id))
        else await commit(() => c.put(base + '/' + id, body))
      })
    done.value = action !== 'run'
  }).then(() => {
    if (done.value && auth.value) router.back()
  })
}
</script>
<template>
  <Frame
    :title="!id ? '巡检编排' : creating ? '新建巡检策略' : '巡检策略'"
    :loading="loading || busy"
    :error="readError"
    :refresh="!id ? () => refresh() : undefined"
  >
    <template #right
      ><button v-if="!id" class="link" @click="router.push('/inspections/new')">新建策略</button></template
    >
    <template v-if="!id">
      <div class="head">
        <h2>AI 巡检</h2>
        <button class="link" @click="router.push('/records?kind=inspect')">最近结果</button>
      </div>
      <div class="card group">
        <Row
          v-for="p in data?.list"
          :key="p.id"
          icon="calendar-check"
          :title="p.name"
          :sub="p.hostIds.split(',').length + ' 台 · ' + p.cronExpr + ' · ' + p.createdBy"
          @click="router.push('/inspections/' + p.id)"
        >
          <span class="badge" :class="p.enabled ? 'green' : 'amber'">{{ p.enabled ? '启用' : '停用' }}</span>
        </Row>
        <p class="empty" v-if="data && !data.list.length">暂无巡检策略</p>
      </div>
    </template>
    <template v-if="creating || plan">
      <p v-if="!writable" class="chip">仅策略创建人可修改或执行。</p>
      <fieldset class="stack" :disabled="busy || uncertain || done || !writable">
        <div class="card stack">
          <label>策略名称<input maxlength="120" v-model="f.name" placeholder="例如 每日磁盘巡检" /></label>
          <label
            >巡检关注点<textarea rows="3" v-model="f.focus" placeholder="填写要检查的指标和判断条件" />
          </label>
        </div>
        <div class="card">
          <h3>目标主机 · 已选 {{ ids.length }} 台</h3>
          <input v-model="filter" type="search" aria-label="筛选目标主机" placeholder="按名称筛选" />
          <p v-if="hidden.length" class="chip warn">部分原主机不可见，已暂停编辑。请检查权限。</p>
          <div class="selection">
            <label class="check" v-for="h in visible" :key="h.id"
              ><input v-model="ids" type="checkbox" :value="String(h.id)" />{{ h.name
              }}<small>{{ h.env }} · #{{ h.id }}</small></label
            >
          </div>
        </div>
        <div class="card">
          <label>Cron 表达式<input v-model="f.cronExpr" maxlength="64" class="mono" /></label>
          <small>按服务端时区运行，支持五段或六段。</small>
          <div class="actions">
            <button class="link" @click="f.cronExpr = '0 * * * *'">每小时</button
            ><button class="link" @click="f.cronExpr = '0 9 * * *'">每天 09:00</button
            ><button class="link" @click="f.cronExpr = '0 9 * * 1-5'">工作日 09:00</button>
          </div>
          <label class="check"
            ><input v-model="f.enabled" type="checkbox" :true-value="1" :false-value="0" />启用定时巡检</label
          >
          <label class="check"
            ><input
              v-model="f.mailNotify"
              type="checkbox"
              :true-value="1"
              :false-value="0"
            />异常时额外发送邮件</label
          >
          <p v-if="plan?.nextPlannedAt" class="sub">原计划下次执行 · {{ when(plan.nextPlannedAt) }}</p>
        </div>
        <details v-if="plan && writable" class="card">
          <summary class="red">删除策略</summary>
          <button class="btn danger full" :disabled="dirty || !!hidden.length" @click="perform('remove')">
            删除这条策略
          </button>
        </details>
      </fieldset>
      <div v-if="info" class="chip" role="status">{{ info }}</div>
      <template v-if="plan">
        <div class="head">
          <h2>运行记录</h2>
          <button class="link" @click="records.refresh()" :disabled="records.loading.value">刷新记录</button>
        </div>
        <p class="chip bad" v-if="records.error.value">{{ records.error.value }}</p>
        <div class="card" v-for="r in records.data.value" :key="r.id">
          <div class="between">
            <b>{{ hostName(r.hostId) }}</b
            ><span class="badge">{{ results[r.status] }}</span>
          </div>
          <small>{{ when(r.startedAt) }}</small>
          <p>{{ r.summary }}</p>
          <button v-if="r.sessionId" class="link" @click="router.push('/ai/' + r.sessionId)">查看会话</button>
        </div>
        <p v-if="!records.loading.value && !records.data.value?.length" class="empty">暂无运行记录</p>
      </template>
    </template>
    <template #bottom v-if="id && writable">
      <div class="stack full">
        <p v-if="error" class="chip bad" role="alert">{{ error }}</p>
        <div class="actions">
          <button
            v-if="plan"
            class="btn"
            :disabled="!!since || busy || dirty || uncertain || !!hidden.length"
            @click="perform('run')"
          >
            立即运行
          </button>
          <button
            class="btn primary"
            :disabled="busy || uncertain || !dirty || !!hidden.length"
            @click="perform('save')"
          >
            保存策略
          </button>
        </div>
      </div>
    </template>
  </Frame>
</template>

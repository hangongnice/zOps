<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { auth, api, hosts, hostName, useLoad } from '../lib/state'
import { beforePageChange, withLock, useWrite } from '../lib/write'
import { routeId } from '../lib/entityId'
import { same, when } from '../lib/rules'
import { taskBody, sameTask, runLabels } from '../lib/ops'
import type { ScheduledTask, ScheduleRun, TaskRunView } from '../lib/opsModels'
import { ask } from '../lib/ui'
import Frame from '../components/Frame.vue'
import I from '../components/I.vue'
import Row from '../components/Row.vue'
const route = useRoute(),
  router = useRouter(),
  id = routeId(route.params.id)
const path = '/schedules',
  creating = route.params.id === 'new',
  runs = route.params.id === 'runs'
const form = ref({ name: '', groupName: '', command: '', hostId: '', enabled: 0, cronExpr: '0 9 * * *' })
const initialForm = JSON.stringify(form.value)
const q = ref(''),
  status = ref('全部'),
  done = ref(false)
const { run, busy, error: issue, commit, uncertain } = useWrite()
const { data, error, loading, refresh } = useLoad(async () => {
  if (runs) return { records: await api().get<TaskRunView[]>(path + '/runs') }
  const tasks = await api().get<ScheduledTask[]>(path)
  const task = tasks.find((v) => same(v.id, id))
  if (id && !task) throw Error('定时任务已移除或当前账号不可见')
  if (task)
    form.value = {
      name: task.name,
      groupName: task.groupName || '',
      command: task.command,
      hostId: String(task.hostId),
      enabled: task.enabled,
      cronExpr: task.cronExpr
    }
  return { tasks, task }
}, !creating)
const history = useLoad(() => api().get<ScheduleRun[]>(path + '/' + id + '/runs'), !!id)
const task = computed(() => data.value?.task)
const owner = computed(() => creating || (!!task.value && auth.value?.me.username === task.value.createdBy))
const title = creating ? '新建定时任务' : id ? '任务详情' : runs ? '执行记录' : '定时任务'
const selected = computed(() => hosts.value.find((h) => same(h.id, form.value.hostId)))
const dirty = computed(() => {
  if (creating) return JSON.stringify(form.value) !== initialForm
  if (!task.value) return false
  try {
    return JSON.stringify(taskBody(form.value)) !== JSON.stringify(taskBody(task.value))
  } catch {
    return true
  }
})
const matches = (...values: unknown[]) =>
  values.join(' ').toLowerCase().includes(q.value.trim().toLowerCase())
const items = computed(
  () =>
    data.value?.tasks?.filter(
      (t) =>
        matches(t.name, t.groupName, hostName(t.hostId)) &&
        (status.value === '全部' || (t.enabled ? '启用' : '停用') === status.value)
    ) || []
)
const records = computed(
  () =>
    data.value?.records?.filter(
      (t) =>
        matches(t.taskName, hostName(t.currentHostId)) &&
        (status.value === '全部' ||
          (status.value === '异常'
            ? ['UNKNOWN', 'FAILED', 'NOT_RUN'].includes(t.run.state)
            : t.run.state === 'SUCCESS'))
    ) || []
)
type Receipt = { success: boolean; uncertain?: boolean; result: string; runAt: string }
const receipt = ref<Receipt>()
beforePageChange(
  () =>
    !owner.value ||
    !dirty.value ||
    !auth.value ||
    busy.value ||
    done.value ||
    ask('放弃修改？', '尚未保存的任务配置会丢失。', '放弃', true)
)
function perform(action: 'run' | 'save' | 'delete') {
  void run(async () => {
    if (!owner.value || (!creating && !task.value) || (action !== 'save' && (creating || dirty.value))) return
    if (!selected.value && action !== 'delete') throw Error('目标主机不可用，请重新选择')
    const c = api(),
      original = task.value,
      body = taskBody(form.value)
    const label = { run: '立即执行', save: '保存任务', delete: '删除任务' }[action]
    const hint =
      action === 'run'
        ? '向目标主机提交一次只读任务。'
        : action === 'delete'
          ? '删除后不能恢复。'
          : body.enabled
            ? '开启定时执行 · ' + body.cronExpr
            : '保存为停用状态。'
    const detail =
      body.name +
      '\n' +
      hostName(body.hostId) +
      ' · #' +
      body.hostId +
      ' · ' +
      (selected.value?.env || '未标环境') +
      '\n\n' +
      body.command +
      '\n\n' +
      hint
    if (
      !(await ask(label + '？', detail, label, action === 'delete' || (action === 'save' && !!body.enabled)))
    )
      return
    if (creating) await commit(() => c.post(path, body))
    else if (id && original)
      await withLock('SCHEDULE', id, label, async () => {
        const latest = (await c.get<ScheduledTask[]>(path)).find((t) => same(t.id, id))
        if (!sameTask(original, latest)) throw Error('任务内容、目标或权限已变化，未提交。请返回重新打开。')
        if (action === 'delete') await commit(() => c.remove(path + '/' + id))
        else if (action === 'save') await commit(() => c.put(path + '/' + id, body))
        else {
          receipt.value = undefined
          const result = await commit(() => c.post<Receipt>(path + '/' + id + '/run', {}, 45000))
          if (typeof result?.success !== 'boolean' || result.uncertain) uncertain.value = true
          receipt.value = result
        }
      })
    if (action !== 'run') done.value = true
    else await history.refresh()
  }).then(() => {
    if (auth.value && done.value) router.back()
  })
}
</script>
<template>
  <Frame
    :title="title"
    :loading="busy || loading"
    :error="error"
    :refresh="!creating && !id ? () => refresh() : undefined"
  >
    <template #right
      ><button v-if="!id && !runs && !creating" class="link" @click="router.push('/schedules/new')">
        新建任务
      </button></template
    >
    <template v-if="!id && !creating">
      <label class="search"
        ><I name="search" /><input
          v-model="q"
          aria-label="检索任务"
          placeholder="搜索任务或主机"
          type="search"
      /></label>
      <div class="tabs state-switch">
        <button
          v-for="s in runs ? ['全部', '成功', '异常'] : ['全部', '启用', '停用']"
          class="tab"
          :class="{ on: s === status }"
          @click="status = s"
        >
          <span>{{ s }}</span>
        </button>
      </div>
      <div class="head">
        <h2>{{ runs ? '最近执行' : '只读任务' }}</h2>
        <button class="link" @click="router.replace(runs ? '/schedules' : '/schedules/runs')">
          {{ runs ? '任务列表' : '全部执行记录' }}
        </button>
      </div>
      <div class="card group" v-if="!runs">
        <Row
          v-for="v in items"
          :key="v.id"
          icon="clock-3"
          :title="v.name"
          :sub="hostName(v.hostId) + ' · ' + v.cronExpr"
          @click="router.push('/schedules/' + v.id)"
        >
          <span class="badge" :class="v.enabled ? 'green' : 'amber'">{{ v.enabled ? '启用' : '停用' }}</span>
        </Row>
      </div>
      <div v-else class="ops-list">
        <div class="card" v-for="r in records" :key="r.run.id">
          <div class="between">
            <b>{{ r.taskName }}</b
            ><span
              class="badge"
              :class="r.run.state === 'SUCCESS' ? 'green' : r.run.state === 'FAILED' ? 'red' : 'amber'"
              >{{ runLabels[r.run.state] }}</span
            >
          </div>
          <small>当前绑定 {{ hostName(r.currentHostId) }} · {{ when(r.run.startedAt) }}</small>
          <details>
            <summary>查看输出</summary>
            <pre class="trace">{{ r.run.result || '尚无输出' }}</pre>
          </details>
          <button class="link" @click="router.push('/schedules/' + r.taskId)">打开任务</button>
        </div>
      </div>
      <p v-if="data && !(runs ? records : items).length" class="empty">暂无匹配记录</p>
    </template>
    <template v-if="creating || task">
      <p class="chip" v-if="task && !owner">由 {{ task.createdBy }} 创建，仅创建人可修改和执行。</p>
      <fieldset :disabled="busy || uncertain || !owner" class="stack">
        <div class="card stack">
          <label>任务名称<input v-model="form.name" maxlength="120" /></label>
          <label>任务分组<input v-model="form.groupName" maxlength="64" placeholder="可选" /></label>
          <label
            >目标主机<select v-model="form.hostId">
              <option value="">请选择目标主机</option>
              <option v-if="task && !selected && same(form.hostId, task.hostId)" :value="form.hostId">
                原主机 #{{ task.hostId }} 不可用
              </option>
              <option v-for="h in hosts" :value="String(h.id)">
                {{ h.name }} · {{ h.env || '#' + h.id }}
              </option>
            </select></label
          >
          <label
            >只读命令<textarea
              class="mono"
              rows="3"
              v-model="form.command"
              maxlength="1000"
              spellcheck="false"
              autocapitalize="off"
              placeholder="填写要按计划执行的只读命令"
            />
          </label>
        </div>
        <div class="card">
          <label>Cron 表达式<input class="mono" v-model="form.cronExpr" maxlength="64" /></label>
          <small>按服务端时区执行，运行时由服务端验证只读权限。</small>
          <div class="actions">
            <button class="link cron-option" :aria-pressed="form.cronExpr === '0 * * * *'" @click="form.cronExpr = '0 * * * *'">每小时</button
            ><button class="link cron-option" :aria-pressed="form.cronExpr === '0 9 * * *'" @click="form.cronExpr = '0 9 * * *'">每天 09:00</button
            ><button class="link cron-option" :aria-pressed="form.cronExpr === '0 9 * * 1-5'" @click="form.cronExpr = '0 9 * * 1-5'">工作日 09:00</button>
          </div>
          <label class="check"
            ><input
              type="checkbox"
              v-model="form.enabled"
              :true-value="1"
              :false-value="0"
            />启用定时任务</label
          >
          <small v-if="task?.nextPlannedAt && !dirty">下次执行 · {{ when(task.nextPlannedAt) }}</small>
        </div>
        <details v-if="task && owner" class="card">
          <summary class="red">删除任务</summary>
          <button class="btn danger full" :disabled="dirty" @click="perform('delete')">删除此任务</button>
        </details>
      </fieldset>
      <div class="chip" :class="{ warn: uncertain }" v-if="receipt">
        {{ uncertain ? '结果待核对' : receipt.success ? '执行成功' : '执行失败' }} · {{ when(receipt.runAt) }}
      </div>
      <pre v-if="receipt?.result" class="trace">{{ receipt.result }}</pre>
      <template v-if="task">
        <div class="head">
          <h2>运行记录</h2>
          <button class="link" :disabled="busy || history.loading.value" @click="history.refresh()">
            刷新记录
          </button>
        </div>
        <p class="chip bad" v-if="history.error.value">{{ history.error.value }}</p>
        <div class="ops-list">
          <details v-for="r in history.data.value" class="card compact-card" :key="r.id">
            <summary>
              {{ r.trigger === 'MANUAL' ? '手动' : '定时' }} · {{ when(r.startedAt)
              }}<span class="badge">{{ runLabels[r.state] }}</span>
            </summary>
            <pre class="trace">{{ r.result || '无输出' }}</pre>
          </details>
          <p
            v-if="!history.loading.value && !history.error.value && !history.data.value?.length"
            class="empty"
          >
            尚无运行记录
          </p>
        </div>
      </template>
    </template>
    <template #bottom v-if="owner">
      <div class="stack full">
        <p v-if="issue" class="chip bad" role="alert">{{ issue }}</p>
        <div class="actions">
          <button
            class="btn"
            v-if="task"
            :disabled="uncertain || busy || dirty || !selected"
            @click="perform('run')"
          >
            立即执行
          </button>
          <button class="btn primary" :disabled="uncertain || busy || !dirty" @click="perform('save')">
            保存任务
          </button>
        </div>
      </div>
    </template>
  </Frame>
</template>

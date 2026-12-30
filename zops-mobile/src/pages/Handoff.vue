<script setup lang="ts">
import { ref, computed, watch, onScopeDispose } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Frame from '../components/Frame.vue'
import I from '../components/I.vue'
import { api, auth, useLoad, tell, team, teams } from '../lib/state'
import { beforePageChange, useWrite } from '../lib/write'
import { same, when } from '../lib/rules'
import { routeId } from '../lib/entityId'
import { ask, decide as dismiss } from '../lib/ui'
import type { HandoffItem, HandoffOptions } from '../lib/models'
const router = useRouter(),
  route = useRoute(),
  initial = route.fullPath,
  client = api(),
  user = auth.value!.me.id,
  id = routeId(route.params.id),
  sid = routeId(route.query.session),
  rid = routeId(route.query.report)
const recipient = ref(''),
  step = ref(''),
  proof = ref<string[]>([])
const { run, busy, error: problem, uncertain, commit } = useWrite()
let disposed = false
onScopeDispose(() => { disposed = true })
const current = () => !disposed && client.active && route.fullPath === initial
const states = { PENDING: '待接收', ACCEPTED: '待复核', REVIEWED: '已复核', CLOSED: '已关闭' }
const { data, error, loading, refresh } = useLoad(async () => {
  if (id) {
    const item = await client.get<HandoffItem>('/team-handoffs/' + id)
    if (!same(item?.id, id) || !Object.hasOwn(states, item.status) || !routeId(item.teamId) || !routeId(item.hostId))
      throw Error('交接记录与当前页面不匹配')
    return { item }
  }
  if (!sid || !rid) throw Error('报告信息不完整')
  return {
    options: await client.get<HandoffOptions>('/team-handoffs/options?sessionId=' + sid + '&reportId=' + rid)
  }
})
const options = computed(() => data.value?.options),
  item = computed(() => data.value?.item)
let submitted = false
let attempted: HandoffItem['status'] | undefined
beforePageChange(() =>
  !auth.value || !options.value || busy.value || submitted || uncertain.value ||
  (!recipient.value && !step.value.trim() && !proof.value.length) ||
  ask('放弃交接草稿？', '尚未发送的交接说明和证据选择将丢失。', '放弃', true)
)
watch(teams, (next, prior) => {
  const tid = options.value?.teamId ?? item.value?.teamId
  if (!auth.value || !tid || next.find(t => same(t.id, tid))?.myRole === prior.find(t => same(t.id, tid))?.myRole) return
  if (busy.value) dismiss(false)
  recipient.value = step.value = ''
  proof.value = []
  void refresh()
})
async function recheck() {
  if (busy.value || loading.value) return
  await refresh()
  if (!item.value) return
  problem.value = ''
  if (item.value.status === attempted || ['REVIEWED', 'CLOSED'].includes(item.value.status)) uncertain.value = false
}
function submit() {
  let destination = ''
  void run(async () => {
    const o = options.value,
      v = item.value
    if (uncertain.value || submitted) return
    if (o) {
      const person = o.recipients.find((t) => same(t.id, recipient.value))
      if (!person || !proof.value.length || proof.value.length > 10 || !step.value.trim())
        throw Error('请选择接班人、1 至 10 项证据并填写下一步')
      const ids = proof.value.filter((x) => o.evidence.some((e) => e.callId === x))
      if (ids.length !== proof.value.length) throw Error('候选证据已变化，请重新选择')
      if (
        !(await ask(
          '核对交接',
          o.hostName + ' → ' + person.username + '\n随附 ' + ids.length + ' 条证据\n' + step.value,
          '发送交接'
        ))
      )
        return
      if (!current() || options.value !== o) return
      const result = await commit(async () => {
        const receipt = await client.post<HandoffItem>('/team-handoffs', {
          sessionId: sid, reportId: rid, recipientId: person.id, evidenceCallIds: ids, nextStep: step.value.trim()
        })
        if (!routeId(receipt?.id) || !same(receipt.teamId, o.teamId) || !same(receipt.hostId, o.hostId) ||
            !same(receipt.recipientId, person.id) || !same(receipt.senderId, user) ||
            receipt.status !== 'PENDING') throw Error('交接回执不完整')
        return receipt
      })
      if (!current()) return
      if (options.value !== o) {
        uncertain.value = true
        return
      }
      submitted = true
      team.value = teams.value.find(t => same(t.id, o.teamId)) || team.value
      destination = '/handoff/' + result.id
    } else if (v && same(v.recipientId, user) && (v.status === 'PENDING' || v.status === 'ACCEPTED')) {
      const action = v.status === 'PENDING' ? 'accept' : 'review'
      if (
        !(await ask(action === 'accept' ? '接收此交接？' : '确认复核完成？', v.hostName + '\n' + v.nextStep))
      )
        return
      if (!current() || item.value !== v) return
      attempted = action === 'accept' ? 'ACCEPTED' : 'REVIEWED'
      const updated = await commit(async () => {
        const receipt = await client.post<HandoffItem>('/team-handoffs/' + id + '/' + action)
        if (!same(receipt?.id, id) || !same(receipt.teamId, v.teamId) || !same(receipt.hostId, v.hostId) ||
            !same(receipt.recipientId, user) || !same(receipt.senderId, v.senderId) ||
            receipt.status !== attempted) throw Error('交接状态待核对')
        return receipt
      })
      if (current() && item.value === v) data.value = { item: updated }
    }
  }).then(async () => {
    if (!current() || !destination) return
    if (!await router.replace(destination) && client.active && route.fullPath === destination) tell('交接已发出')
  })
}
</script>
<template>
  <Frame title="团队交接" :refresh="recheck" :loading="busy || loading" :error="problem || error">
    <p class="chip warn" v-if="uncertain && !busy">交接结果待核对，请到待办查看记录，勿重复提交。</p>
    <fieldset class="stack" v-if="options" :disabled="busy || uncertain">
      <div class="card">
        <h2 class="form-title"><I name="server" :n="18" />{{ options.hostName }}</h2>
        <p v-if="options.rootCause" class="wrap">{{ options.rootCause }}</p>
        <small>团队 · {{ teams.find((t) => same(t.id, options?.teamId))?.name || options.teamId }}</small>
      </div>
      <label
        >接班人<select v-model="recipient">
          <option value="">选择团队成员</option>
          <option v-for="t in options.recipients" :key="t.id" :value="t.id">
            {{ t.nickname && t.nickname !== t.username ? t.nickname + ' · ' + t.username : t.username }}
          </option>
        </select></label
      >
      <div class="card">
        <div class="between"><h3 class="form-title"><I name="file-text" :n="18" />随附证据</h3>
          <span class="badge">{{ proof.length }} / 10</span>
        </div>
        <div v-for="e in options.evidence" :key="e.callId" class="proof-row">
          <label class="check" :class="{ included: proof.includes(e.callId) }"><input v-model="proof" type="checkbox" :value="e.callId"
            :disabled="proof.length >= 10 && !proof.includes(e.callId)" /><span class="grow">{{ e.command }}</span></label>
          <details>
            <summary>核对输出</summary>
            <pre class="log">{{ [e.stdout, e.stderr].filter(Boolean).join('\n') || '暂无输出' }}</pre>
          </details>
        </div>
        <p v-if="!options.evidence.length">暂无可交接证据</p>
      </div>
      <label>下一步<textarea rows="4" v-model="step" maxlength="1000" placeholder="说明接班人需要复核的事项" /></label>
      <small v-if="step" class="step-length">{{ step.length }} / 1000</small>
    </fieldset>
    <div class="stack" v-if="item">
      <div class="card">
        <div class="between">
          <h2>{{ item.hostName }}</h2>
          <span class="badge">{{ states[item.status] }}</span>
        </div>
        <p>{{ item.senderName }} → {{ item.recipientName }} · {{ when(item.createdAt) }}</p>
        <p>{{ item.rootCause }}</p>
      </div>
      <div class="card">
        <h3>下一步</h3>
        <p class="wrap">{{ item.nextStep }}</p>
      </div>
      <details class="card" v-for="e in item.evidence">
        <summary>{{ e.command }}</summary>
        <pre class="log">{{ e.stdout }} {{ e.stderr }}</pre>
      </details>
    </div>
    <template #bottom>
      <button
        v-if="options"
        class="btn primary"
        @click="submit"
        :disabled="busy || uncertain || !options.evidence.length || !options.recipients.length"
      >
        核对交接
      </button>
      <button
        v-if="item && same(item.recipientId, auth?.me.id) && ['PENDING', 'ACCEPTED'].includes(item.status)"
        class="btn primary"
        :disabled="busy || uncertain"
        @click="submit"
      >
        {{ item.status === 'PENDING' ? '接收交接' : '复核完成' }}
      </button>
    </template>
  </Frame>
</template>

<style scoped>
.proof-row { margin-top: 8px; padding-top: 4px; border-top: 1px solid var(--line); }
.proof-row .check { gap: 10px; padding:6px 8px; border-radius:9px; }
.proof-row .included { background:var(--soft); color:var(--accent); }
.proof-row details { padding: 0; }
.proof-row summary { color: var(--accent); font-size: 13px; padding: 10px 0 10px 38px; min-height: 44px; }
.step-length { align-self: flex-end; margin-top: -10px; }
</style>

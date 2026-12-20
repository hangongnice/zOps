<script setup lang="ts">
import { ref, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Frame from '../components/Frame.vue'
import { api, auth, useAction, useLoad, tell, team, teams } from '../lib/state'
import { same, when } from '../lib/rules'
import { routeId } from '../lib/entityId'
import { ask } from '../lib/ui'
import type { HandoffItem, HandoffOptions } from '../lib/models'
const router = useRouter(),
  route = useRoute(),
  id = routeId(route.params.id),
  sid = routeId(route.query.session),
  rid = routeId(route.query.report)
const recipient = ref(''),
  step = ref(''),
  proof = ref<string[]>([]),
  sent = ref(false)
const { data, error, loading, refresh } = useLoad(async () => {
  if (id) return { item: await api().get<HandoffItem>('/team-handoffs/' + id) }
  if (!sid || !rid) throw Error('报告信息不完整')
  return {
    options: await api().get<HandoffOptions>('/team-handoffs/options?sessionId=' + sid + '&reportId=' + rid)
  }
})
const options = computed(() => data.value?.options),
  item = computed(() => data.value?.item)
const { run, busy, error: problem } = useAction()
const states = { PENDING: '待接收', ACCEPTED: '待复核', REVIEWED: '已复核', CLOSED: '已关闭' }
function submit() {
  void run(async () => {
    const o = options.value,
      v = item.value
    if (sent.value) return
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
      sent.value = true
      const result = await api().post<HandoffItem>('/team-handoffs', {
        sessionId: sid,
        reportId: rid,
        recipientId: person.id,
        evidenceCallIds: ids,
        nextStep: step.value.trim()
      })
      if (!routeId(result.id)) throw Error('交接回执不完整')
      team.value = teams.value.find((t) => same(t.id, o.teamId)) || team.value
      await router.replace('/handoff/' + result.id)
      tell('交接已发出')
    } else if (v) {
      const action = v.status === 'PENDING' ? 'accept' : 'review'
      if (
        !(await ask(action === 'accept' ? '接收此交接？' : '确认复核完成？', v.hostName + '\n' + v.nextStep))
      )
        return
      sent.value = true
      data.value = { item: await api().post<HandoffItem>('/team-handoffs/' + id + '/' + action) }
      sent.value = false
    }
  })
}
</script>
<template>
  <Frame title="团队交接" :refresh="() => refresh()" :loading="busy || loading" :error="problem || error">
    <p class="chip warn" v-if="sent && !busy">交接已提交，请到待办核对记录，勿重复提交。</p>
    <div class="stack" v-if="options">
      <div class="card">
        <h2>{{ options.hostName }}</h2>
        <p>{{ options.rootCause }}</p>
        <small>团队 · {{ teams.find((t) => same(t.id, options?.teamId))?.name || options.teamId }}</small>
      </div>
      <label
        >接班人<select v-model="recipient">
          <option value="">选择团队成员</option>
          <option v-for="t in options.recipients" :value="t.id">
            {{ t.nickname || t.username }} · {{ t.username }}
          </option>
        </select></label
      >
      <div class="card">
        <h3>随附证据 · {{ proof.length }} / 10</h3>
        <div v-for="e in options.evidence" :key="e.callId">
          <label class="check"
            ><input v-model="proof" type="checkbox" :value="e.callId" />{{ e.command }}</label
          >
          <details>
            <summary>核对输出</summary>
            <pre class="log">{{ e.stdout }} {{ e.stderr }}</pre>
          </details>
        </div>
        <p v-if="!options.evidence.length">暂无可交接证据</p>
      </div>
      <label
        >下一步<textarea rows="4" v-model="step" maxlength="1000" placeholder="说明接班人需要复核的事项" />
      </label>
    </div>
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
        :disabled="busy || sent || !options.evidence.length || !options.recipients.length"
      >
        核对交接
      </button>
      <button
        v-if="item && same(item.recipientId, auth?.me.id) && ['PENDING', 'ACCEPTED'].includes(item.status)"
        class="btn primary"
        :disabled="busy || sent"
        @click="submit"
      >
        {{ item.status === 'PENDING' ? '接收交接' : '复核完成' }}
      </button>
    </template>
  </Frame>
</template>

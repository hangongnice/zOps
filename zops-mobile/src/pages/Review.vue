<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import Frame from '../components/Frame.vue'
import { api, auth, sync, useAction, useLoad } from '../lib/state'
import { mayReview, same, when } from '../lib/rules'
import { ask } from '../lib/ui'
import type { Team, TeamApproval } from '../lib/models'
import { executionResult } from '../lib/auditResult'
const router = useRouter(),
  route = useRoute(),
  tid = String(route.params.tid),
  id = String(route.params.id)
const root = '/teams/' + tid + '/approvals',
  note = ref(''),
  uncertain = ref(false)
const { busy, error: problem, run } = useAction()
const { data, error, loading, refresh } = useLoad(async () => {
  const [list, teams] = await Promise.all([api().get<TeamApproval[]>(root), api().get<Team[]>('/teams/my')])
  const item = list.find((x) => same(x.id, id) && same(x.teamId, tid)),
    team = teams.find((t) => same(t.id, tid))
  if (!item || !team) throw Error('申请不存在或无权访问该团队')
  return { item, team }
})
const item = computed(() => data.value?.item)
const user = auth.value!.me.id
const can = computed(() => item.value && mayReview(item.value, user, tid, data.value?.team.myRole))
const labels = {
  PENDING: '待审批',
  APPROVED: '已批准',
  EXECUTING: '执行中',
  UNKNOWN: '结果未知',
  CANCELED: '已撤回',
  REJECTED: '已驳回',
  EXPIRED: '已过期'
}
const actions = { approve: '批准并执行', reject: '驳回申请', cancel: '撤回申请' }
function decide(action: keyof typeof actions) {
  void run(async () => {
    const v = item.value
    if (!v || v.status !== 'PENDING' || uncertain.value) return
    const detail = data.value!.team.name + ' · ' + v.hostName + ' · #' + v.id + '\n\n' + v.command
    if (
      !(await ask(
        actions[action] + '？',
        detail + (action === 'approve' ? '\n\n批准后平台将尝试立即执行，请核实目标及影响。' : ''),
        actions[action],
        action === 'approve'
      ))
    )
      return
    if (item.value !== v || (action !== 'cancel' && !mayReview(v, user, tid, data.value?.team.myRole)))
      throw Error('权限或申请状态已变化，请刷新')
    uncertain.value = true
    const result = await api().post<TeamApproval>(
      root + '/' + id + '/' + action,
      { note: note.value.trim() },
      90000
    )
    if (!same(result?.id, id) || !same(result?.teamId, tid) || result.status === 'PENDING')
      throw Error('回执不完整，请核对原申请')
    data.value = { item: result, team: data.value!.team }
    uncertain.value = false
    void sync()
  })
}
</script>
<template>
  <Frame title="审批详情" :refresh="() => refresh()" :loading="loading || busy" :error="problem || error">
    <div class="stack" v-if="item">
      <div class="card">
        <div class="between">
          <span class="badge" :class="item.risk === 'HIGH' ? 'red' : 'amber'">{{
            { LOW: '低风险', MEDIUM: '中风险', HIGH: '高风险' }[item.risk]
          }}</span
          ><span class="badge">{{ labels[item.status] }}</span>
        </div>
        <div class="sp" />
        <h2>{{ item.hostName }}</h2>
        <div
          class="detail"
          v-for="v in [
            ['团队', data?.team.name],
            ['申请人', item.applicant],
            ['申请单', '#' + id],
            ['有效期至', when(item.expiresAt)],
            ['审批人', item.reviewer || '—']
          ]"
        >
          <span>{{ v[0] }}</span
          ><span>{{ v[1] }}</span>
        </div>
        <div class="divide" />
        <p>申请原因</p>
        <p class="sub">{{ item.reason || '未填写' }}</p>
        <p v-if="item.riskReason" class="amber">{{ item.riskReason }}</p>
      </div>
      <div class="card">
        <h3>操作内容</h3>
        <div class="sm" />
        <pre class="log">{{ item.command }}</pre>
        <p v-if="item.status === 'PENDING'">批准后平台将尝试立即执行。请核对目标主机、命令和影响。</p>
        <template v-if="item.status === 'APPROVED'"
          ><p>{{ item.execError || executionResult({ allowed: true, exitCode: item.exitCode }) }}</p>
          <pre v-if="item.execOutput" class="log">{{ item.execOutput }}</pre>
        </template>
        <p v-if="item.reviewNote">审批备注 · {{ item.reviewNote }}</p>
      </div>
      <div class="chip warn" v-if="item.status === 'UNKNOWN' || uncertain">
        {{ busy ? '正在提交，请稍候' : '结果待核对，请刷新申请或查看执行记录，勿重复提交。' }}
      </div>
      <template v-else-if="item.status === 'PENDING'"
        ><p class="sub" v-if="same(item.applicantId, user)">本人不能审批自己的申请。</p>
        <label v-if="can">审批备注<textarea rows="2" maxlength="500" v-model="note" /></label
      ></template>
    </div>
    <template #bottom
      ><template v-if="item">
        <template v-if="can && !uncertain">
          <button class="btn" :disabled="busy" @click="decide('reject')">驳回</button>
          <button
            class="btn danger wide"
            :disabled="busy || !item.command?.trim()"
            @click="decide('approve')"
          >
            核对并批准
          </button>
        </template>
        <button
          v-else-if="item.status === 'PENDING' && same(user, item.applicantId) && !uncertain"
          class="btn"
          :disabled="busy"
          @click="decide('cancel')"
        >
          撤回申请
        </button>
        <button
          v-else
          class="btn primary"
          @click="
            router.push(item.auditId ? '/records?audit=' + item.auditId : '/records?host=' + item.hostId)
          "
        >
          {{ item.auditId ? '核对执行记录' : '按主机查询审计' }}
        </button>
      </template></template
    >
  </Frame>
</template>

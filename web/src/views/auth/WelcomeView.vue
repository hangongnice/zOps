<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import RIcon from '@/ridge/RIcon.vue'
import { useActiveTeam } from '@/composables/useActiveTeam'
import { setWelcomeHidden, useWelcomeHidden } from '@/utils/welcomePreference'
import { resourceChat } from '@/utils/resourceChat'
import { firstQuestion, instructions } from './welcomeGuide'
import { useWelcomeChecklist, type CheckStatus, type StepKey } from './useWelcomeChecklist'

const router = useRouter()
const { setActiveTeam } = useActiveTeam()
const hidden = useWelcomeHidden()
const preferenceMessage = ref('')
const { edition, enterprise, checking, identityError, refresh, snapshot, team, admin, readonly,
  pending, required, teamError, hosts, verified, steps } = useWelcomeChecklist()

const statusText: Record<CheckStatus, string> = {
  ok: '已完成', todo: '未完成', unknown: '暂时无法确认', pending: '审核中', blocked: '待入组',
}
const completed = computed(() => steps.value.filter(item => item.status === 'ok').length)
const percent = computed(() => steps.value.length ? Math.round(completed.value * 100 / steps.value.length) : 0)
const recommended = computed(() => steps.value.find(s => s.status !== 'ok'))
const selectedKey = ref<StepKey>()
const selected = computed(() => steps.value.find(s => s.key === selectedKey.value) ?? recommended.value)
const detail = computed(() => selected.value && instructions(selected.value.key, {
  shared: enterprise.value, admin: admin.value, readonly: readonly.value, joined: !!team.value,
  operator: team.value?.myRole === 'OPERATOR', pending: pending.value, free: snapshot.value?.free,
}))
const role = computed(() => {
  if (!enterprise.value || !snapshot.value) return ''
  const position = team.value?.myRole
  const teamRole = position === 'ADMIN' ? '组长' : position === 'OPERATOR' ? '组员' : position === 'READONLY' ? '只读成员' : ''
  return [admin.value ? '平台管理员' : '', team.value?.name, teamRole].filter(Boolean).join(' · ')
})
const heading = computed(() => {
  if (!enterprise.value) return '开始使用智维'
  if (admin.value) return '完成团队初始化'
  if (readonly.value) return '了解团队资源'
  return '开始团队协作'
})
const intro = computed(() => {
  if (readonly.value && admin.value) return '核对本组可见的资源，配置平台免费模型。'
  if (readonly.value) return '确认所属团队，了解共享主机的状态和负责人。'
  if (admin.value) return '建立运维组，邀请同事，并准备共享主机和平台模型。'
  if (enterprise.value) return '确认团队分工，连接共享主机，和运维助手一起排查问题。'
  return '接入一台 Linux 主机，验证连接，然后完成第一次 AI 诊断。'
})
const target = ref<number>()
const feedback = ref('')
watch([snapshot, team], () => {
  selectedKey.value = undefined
  target.value = verified.value[0]?.id
  feedback.value = ''
})
const chosenHost = computed(() => verified.value.find(h => h.id === target.value))
const prerequisite = computed(() => {
  const key = selected.value?.key
  if (!key || selected.value?.status === 'unknown') return
  if (enterprise.value && key !== 'team' && key !== 'model' && (!team.value || teamError.value)) return 'team'
  if (key === 'tested' && !hosts.value?.length) return 'host'
  if (key === 'diagnose') {
    if (!chosenHost.value) return hosts.value?.length ? 'tested' : 'host'
    if (!snapshot.value?.model) return 'model'
  }
})
const prerequisiteStep = computed(() => steps.value.find(s => s.key === prerequisite.value))
async function recheck() {
  feedback.value = ''
  await refresh()
  if (snapshot.value) feedback.value = pending.value ? '仍在等待组长审核' : '已更新进度'
}
function goModel() {
  void router.push({ name: admin.value ? 'models' : 'model-settings' })
}
function act() {
  const step = selected.value
  if (!step || checking.value) return
  if (prerequisite.value) {
    selectedKey.value = prerequisite.value
    return
  }
  if (step.status === 'unknown' || step.status === 'pending' || (step.key === 'team' && required.value)) {
    void recheck()
    return
  }
  if (team.value && enterprise.value) setActiveTeam(team.value.id)
  const scope = enterprise.value ? { scope: 'team' } : {}
  switch (step.key) {
    case 'team':
    case 'members': return router.push({ name: 'teams' })
    case 'host': return router.push({ name: 'hosts', query: readonly.value || step.status === 'ok' ? scope : { ...scope, action: 'add' } })
    case 'tested': return router.push({ name: 'hosts', query: { ...scope, action: 'test' } })
    case 'model': return goModel()
    case 'diagnose':
      if (chosenHost.value) return router.push(resourceChat({hostId: chosenHost.value.id}, firstQuestion, false))
  }
}
const actionText = computed(() => {
  if (prerequisiteStep.value) return '先查看「' + prerequisiteStep.value.label + '」'
  if (selected.value?.status === 'unknown') return '重试检查'
  if (selected.value?.key === 'team' && required.value) return '重新获取组别'
  if (selected.value?.status === 'ok' && selected.value.key === 'host') return '查看主机'
  return detail.value?.action
})
function finish() {
  void router.push({ name: admin.value ? 'platform' : readonly.value ? 'team-overview' : 'diagnose' })
}
function togglePreference() {
  if (!setWelcomeHidden(!hidden.value)) {
    preferenceMessage.value = '设置未保存，请确认浏览器允许保存本地数据后重试。'
    return
  }
  preferenceMessage.value = hidden.value ? '' : '已恢复快速上手入口及自动显示。'
  if (hidden.value) void router.replace({ name: admin.value ? 'platform' : 'overview' })
}

const shortcuts = computed(() => {
  const audit = ['audit', 'scroll-text', '日志审计', '按时间和操作人核对执行记录']
  const teams = ['teams', 'users-round', '团队管理', '查看邀请、成员和角色']
  const overview = ['overview', 'layout-dashboard', '运维总览', '查看主机状态与最近排查']
  if (admin.value) return [
    ['users', 'user-cog', '账号管理', '生成注册邀请码、管理账号'], teams,
    ['models', 'bot', '平台模型', '设置免费模型与用量限制'], ['platform', 'layout-dashboard', '平台总览', '了解平台使用情况'],
  ]
  if (readonly.value || teamError.value || (enterprise.value && !team.value)) return [
    teams, ['team-overview', 'layout-dashboard', '团队总览', '查看团队资源与协作情况'],
    ['notices', 'mail', '消息中心', '查看通知和处理记录'], overview,
  ]
  return [
    overview, enterprise.value ? teams : ['terminal', 'square-terminal', '交互终端', '选择主机并建立 SSH 会话'],
    ['schedules', 'calendar-clock', '计划任务', '设置周期性检查与执行时间'], audit,
  ]
})
</script>

<template>
  <div class="sk-page welcome-page">
    <div class="welcome-shell">
      <section v-if="identityError" class="sk-card waiting" role="alert">
        <RIcon name="cloud-off" :size="24" />
        <h1>暂时无法确认账号角色</h1>
        <p>未能读取账号信息。请检查网络，重试后再查看团队任务。</p>
        <button type="button" class="sk-btn" @click="recheck">重新检查</button>
      </section>
      <p v-else-if="!snapshot" class="sk-card waiting" role="status">
        {{ edition ? '正在检查账号和资源…' : '正在读取运行模式…' }}
      </p>
      <template v-else>
        <header class="sk-card guide-hero">
          <div class="rz-art" aria-hidden="true" />
          <div class="hero-caption">
            <RIcon name="book-open" :size="16" />
            {{ enterprise ? '团队版引导' : '个人版引导' }}
            <span v-if="role">{{ role }}</span>
          </div>
          <h1>{{ heading }}</h1>
          <p>{{ intro }}</p>
        </header>

        <div class="welcome-layout" :aria-busy="checking">
          <section class="sk-card checklist-box" aria-labelledby="checklist-title">
            <div class="check-head">
              <h2 id="checklist-title">准备清单</h2>
              <button type="button" class="guide-link refresh" :disabled="checking" @click="recheck">
                <RIcon name="refresh-cw" :size="14" />{{ checking ? '检查中…' : '重新检查' }}
              </button>
            </div>
            <div class="check-summary" role="status">
              <span>已完成 <b>{{ completed }} / {{ steps.length }}</b></span>
              <b>{{ percent }}%</b>
            </div>
            <div class="checklist-progress" role="progressbar" :aria-valuenow="percent" aria-valuemin="0" aria-valuemax="100" aria-label="初始化完成进度">
              <span class="checklist-progress-fill" :class="{ done: !recommended }" :style="{ width: percent + '%' }" />
            </div>
            <ol class="checklist" aria-label="准备清单">
              <li v-for="(item, index) in steps" :key="item.key" class="check-row"
                :class="[item.status, { current: selected?.key === item.key }]">
                <button type="button" class="step-select" :aria-pressed="item.key === selected?.key"
                  :aria-current="item.key === recommended?.key ? 'step' : undefined" aria-controls="guide-detail"
                  @click="selectedKey = item.key">
                  <span class="check-mark" aria-hidden="true">
                    <RIcon v-if="item.status === 'ok'" name="check" :size="16" />
                    <RIcon v-else-if="item.status === 'pending'" name="clock-3" :size="16" />
                    <RIcon v-else-if="item.status === 'unknown'" name="circle-alert" :size="16" />
                    <template v-else>{{ index + 1 }}</template>
                  </span>
                  <span class="check-copy">
                    <span class="check-label">{{ item.label }}</span>
                    <span class="check-state">{{ item.status === 'blocked' && admin ? '待建组' : statusText[item.status] }}</span>
                  </span>
                  <RIcon class="step-chevron" name="chevron-right" :size="16" />
                </button>
                <button v-if="item.key === 'model' && item.status === 'ok'" class="guide-link check-test"
                  type="button" :disabled="checking" @click="goModel">连通性需测试<RIcon name="arrow-up-right" :size="13" /></button>
              </li>
            </ol>
            <p class="back-note"><RIcon name="info" :size="15" />
              <span role="status">{{ feedback || (hidden ? '此账号已在当前浏览器隐藏快速上手。' : '返回「快速上手」会自动更新进度。') }}</span>
            </p>
          </section>

          <section id="guide-detail" class="sk-card guide-detail" aria-labelledby="detail-title">
            <article v-if="selected && detail" :key="selected.key" class="step-article">
              <header class="detail-head">
                <span class="detail-icon"><RIcon :name="detail.icon" :size="23" /></span>
                <div aria-live="polite">
                  <h2 id="detail-title">{{ detail.title }}</h2>
                  <p>{{ detail.summary }}</p>
                </div>
              </header>
              <p v-if="selected.status === 'unknown'" class="check-error" role="alert">
                暂时无法确认{{ teamError && selected.key !== 'model' ? '团队信息' : '此项进度' }}。请检查网络后重试。
              </p>
              <ol class="instructions" aria-label="操作步骤">
                <li v-for="([title, text], i) in detail.tasks" :key="title">
                  <span aria-hidden="true">{{ i + 1 }}</span>
                  <div><h3>{{ title }}</h3><p>{{ text }}</p></div>
                </li>
              </ol>
              <div v-if="selected.key === 'diagnose'" class="example">
                <label v-if="verified.length">诊断主机
                  <select v-model="target" aria-label="诊断主机">
                    <option v-for="h in verified" :key="h.id" :value="h.id">{{ h.name || '主机' }} · #{{ h.id }}</option>
                  </select>
                </label>
                <p>{{ firstQuestion }}</p>
              </div>
              <div class="criterion">
                <RIcon name="circle-check" :size="16" />
                <p><strong>完成条件</strong>{{ detail.criterion }}</p>
              </div>
              <details class="guide-help">
                <summary><RIcon name="circle-question-mark" :size="16" />{{ detail.problem }}<RIcon name="chevron-down" :size="15" /></summary>
                <p>{{ detail.remedy }}</p>
              </details>
              <footer class="detail-actions">
                <button type="button" class="sk-btn sk-btn-primary check-go" :disabled="checking" @click="act">
                  {{ actionText }}<RIcon :name="['unknown','pending'].includes(selected.status) ? 'refresh-cw' : 'arrow-right'" :size="16" />
                </button>
                <button v-if="pending && selected.key === 'team'" type="button" class="guide-link" @click="selectedKey = 'model'">先看模型设置</button>
                <button v-else-if="selected.key === 'members' && admin" type="button" class="guide-link" @click="router.push({name:'users'})">注册邀请码</button>
                <button v-if="selected.key !== recommended?.key" class="guide-link" type="button" @click="selectedKey = undefined">
                  {{ recommended ? '回到当前任务' : '查看完成结果' }}
                </button>
              </footer>
            </article>

            <div v-else class="completed">
              <RIcon name="badge-check" :size="46" />
              <h2 id="detail-title">准备清单已完成</h2>
              <p v-if="admin">已完成当前组的基础准备。前往平台总览查看账号、模型和用量。</p>
              <p v-else-if="readonly">现在可以前往团队总览，查看本组资源和成员分工。</p>
              <p v-else>你可以在运维助手中回看历史会话，或选择主机继续排查。</p>
              <button type="button" class="sk-btn sk-btn-primary enter-workspace" :disabled="checking" @click="finish">
                {{ admin ? '进入平台总览' : readonly ? '进入团队总览' : '进入工作台' }}<RIcon name="arrow-right" :size="16" />
              </button>
            </div>
          </section>
        </div>

        <section class="explore" aria-labelledby="explore-title">
          <h2 id="explore-title">常用入口</h2>
          <div class="shortcut-grid">
            <button v-for="[name, icon, label, description] in shortcuts" :key="name" class="sk-card shortcut-item" type="button" @click="router.push({ name })">
              <RIcon :name="icon" :size="19" />
              <span><strong>{{ label }}</strong><small>{{ description }}</small></span>
              <RIcon name="arrow-up-right" :size="15" />
            </button>
          </div>
        </section>

        <footer class="guide-footer">
          <p role="status">{{ preferenceMessage || (readonly && !admin ? '本组为只读权限。' : '模型连接测试会发起真实请求，可能消耗额度。') }}</p>
          <button v-if="recommended" type="button" class="guide-link skip" @click="finish">本次跳过</button>
          <button type="button" class="guide-link welcome-preference" :aria-describedby="hidden ? undefined : 'hide-info'" @click="togglePreference">
            {{ hidden ? '恢复快速上手入口' : '不再显示' }}
          </button>
          <span v-if="!hidden" id="hide-info">可在个人账号设置中恢复</span>
        </footer>
      </template>
    </div>
  </div>
</template>

<style scoped src="./welcomeGuide.css"></style>

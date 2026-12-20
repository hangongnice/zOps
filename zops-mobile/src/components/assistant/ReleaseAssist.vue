<script setup lang="ts">
import { computed, ref } from 'vue'
import { api, hostName, useLoad, useAction } from '../../lib/state'
import type { EntityId } from '../../lib/entityId'
import type { Releases } from '../../lib/opsModels'
import { same } from '../../lib/rules'
import { ask } from '../../lib/ui'
const props = defineProps<{ host: EntityId }>()
const emit = defineEmits<{ draft: [text: string] }>()
const instruction = ref(''),
  project = ref(''),
  result = ref('')
const { data, loading, error, refresh } = useLoad(() => api().get<Releases>('/releases?hostId=' + props.host))
const { busy, error: issue, run } = useAction()
const available = computed(
  () =>
    data.value?.projects.filter((p) =>
      data.value?.targets.some((t) => t.projectId === p.id && same(t.hostId, props.host))
    ) || []
)
function plan() {
  void run(async () => {
    const pid = project.value,
      text = instruction.value.trim()
    const p = available.value.find((x) => x.id === pid)
    if (!text || !p) return
    if (
      !(await ask(
        '生成上线草稿？',
        hostName(props.host) + ' · ' + p.name + '\n' + text + '\n仅生成草稿，不触发发布。',
        '生成草稿'
      ))
    )
      return
    result.value = ''
    const r = await api().post<{
      targetId: string | null
      packageId: string | null
      timing: 'NOW' | 'TIMER' | null
      date: string | null
      reason: string | null
      question: string | null
    }>('/releases/ai/draft', { hostId: props.host, projectId: pid, instruction: text }, 120000)
    const target = data.value?.targets.find(
      (t) => same(t.hostId, props.host) && t.projectId === pid && t.id === r.targetId
    )
    const pkg = data.value?.packages.find((v) => v.projectId === pid && v.id === r.packageId)
    if ((r.targetId && !target) || (r.packageId && !pkg)) throw Error('所选目标或版本不匹配，请重新核对')
    result.value = [
      '项目：' + p.name,
      '目标：' + (target?.name || '待确认'),
      '版本：' + (pkg?.version || '待确认'),
      '时间：' + (r.date || (r.timing === 'NOW' ? '立即' : '待确认')),
      r.reason,
      r.question
    ]
      .filter(Boolean)
      .join('\n')
  })
}
</script>
<template>
  <p>{{ hostName(host) }} · 仅生成上线计划，发布操作请在网页端核对。</p>
  <p v-if="loading">正在读取发布项目…</p>
  <button v-if="error" class="text-link" @click="refresh()">{{ error }} · 重试</button>
  <fieldset class="stack" v-else-if="available.length" :disabled="busy">
    <label
      >发布项目<select v-model="project" @change="result = ''">
        <option value="">选择已绑定的项目</option>
        <option v-for="p in available" :value="p.id">{{ p.name }}</option>
      </select></label
    >
    <label
      >上线要求<textarea
        rows="4"
        maxlength="1800"
        v-model="instruction"
        placeholder="填写目标环境、版本和时间"
        @input="result = ''"
      />
    </label>
    <button class="btn primary full" :disabled="!project || !instruction.trim()" @click="plan">
      {{ busy ? '生成中…' : 'AI 生成草稿' }}
    </button>
    <p v-if="issue" class="chip bad">{{ issue }}</p>
    <template v-if="result">
      <pre class="trace">{{ result }}</pre>
      <button
        class="btn full"
        @click="emit('draft', '请只读核对这份上线计划的前置条件、风险和回滚方案。\\n' + result)"
      >
        填入问题
      </button></template
    >
  </fieldset>
  <p v-else-if="!loading">该主机尚未绑定发布项目，可先用“项目上线”模板填写需求。</p>
</template>

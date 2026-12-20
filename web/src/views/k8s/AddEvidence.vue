<script setup lang="ts">
import { computed, ref } from 'vue'
import { addEvidence, createCase, listCases, type EvidenceInput } from '@/api/k8s'
import { toErrorText } from '@/api/http'
import { newRequestId } from '@/utils/requestId'
import type { Workload } from './kubeObjects'
import { dateLabel } from './kubeObjects'
import { useK8sRead } from './useK8sRead'
type EvidenceTarget = { kind: Workload['kind'] | 'jobs'; object: Workload['object'] }
const p = defineProps<{ id: number; namespace: string; workload: EvidenceTarget; evidence: EvidenceInput }>()
const emit = defineEmits<{ close: []; added: [number] }>()
const { data, error, loading, refresh } = useK8sRead(
  (signal) => listCases(p.id, p.namespace, signal),
  () => [p.id, p.namespace, p.workload.object.metadata.uid],
)
const matching = computed(
  () => data.value?.filter((c) => c.uid === p.workload.object.metadata.uid && c.kind === p.workload.kind) ?? [],
)
const choice = ref<number | null>(null),
  busy = ref(false),
  failure = ref('')
const minute = new Date()
minute.setMinutes(minute.getMinutes() - minute.getTimezoneOffset() - 30)
const start = ref(minute.toISOString().slice(0, 16)),
  requestId = newRequestId()
async function save() {
  if (busy.value) return
  busy.value = true
  failure.value = ''
  try {
    let id = choice.value ?? matching.value[0]?.id
    if (!id) {
      const date = new Date(start.value)
      if (!Number.isFinite(date.getTime()) || date.getTime() > Date.now()) throw Error('请选择有效的故障开始时间')
      const c = await createCase(p.id, {
        kind: p.workload.kind,
        uid: p.workload.object.metadata.uid,
        name: p.workload.object.metadata.name,
        namespace: p.namespace,
        requestId,
        windowStart: date.toISOString(),
      })
      id = c.id
      choice.value = id
    }
    const result = await addEvidence(p.id, id, p.evidence)
    emit('added', result.id)
  } catch (e) {
    failure.value = toErrorText(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <el-dialog
    :model-value="true"
    title="补充到排查"
    width="min(510px,94vw)"
    align-center
    :close-on-click-modal="false"
    :show-close="!busy"
    :close-on-press-escape="!busy"
    @close="emit('close')"
  >
    <div class="kube-page">
      <div class="k-form">
        <p>{{ namespace }} / {{ workload.object.metadata.name }} · {{ evidence.name }}</p>
        <p v-if="error || failure" role="alert" class="k-warn">
          {{ error || failure }}
          <button v-if="error" class="k-link" @click="refresh">重新读取</button>
        </p>
        <label>
          排查记录
          <select
            :value="choice ?? matching[0]?.id ?? 0"
            :disabled="busy || loading"
            @change="choice = Number(($event.target as HTMLSelectElement).value)"
          >
            <option v-for="c in matching" :key="c.id" :value="c.id">
              #{{ c.id }} · {{ dateLabel(c.windowStart) }}
            </option>
            <option :value="0">开始新的排查</option>
            <option v-if="choice && !matching.some((c) => c.id === choice)" :value="choice">
              刚创建的排查 #{{ choice }}
            </option>
          </select>
        </label>
        <label v-if="!(choice ?? matching[0]?.id)">
          故障开始时间
          <input v-model="start" type="datetime-local" :disabled="busy" />
        </label>
        <p class="k-meta">
          将读取{{
            evidence.kind === 'log'
              ? '所选日志第 ' + evidence.lineStart + '–' + evidence.lineEnd + ' 行'
              : evidence.kind === 'event'
                ? '这条事件'
                : '该 Pod 的状态'
          }}。材料保存在目标排查记录中。
        </p>
      </div>
    </div>
    <template #footer>
      <button class="sk-btn" :disabled="busy" @click="emit('close')">取消</button>
      <button class="sk-btn sk-btn-primary" :disabled="busy || loading || !!error" @click="save">
        {{ busy ? '正在添加…' : '添加并查看' }}
      </button>
    </template>
  </el-dialog>
</template>

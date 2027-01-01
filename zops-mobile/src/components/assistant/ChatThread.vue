<script setup lang="ts">
import { computed } from 'vue'
import BrandMark from '../BrandMark.vue'
import ExpertBadge from './ExpertBadge.vue'
import Answer from './Answer.vue'
import CodeBlock from './CodeBlock.vue'
import I from '../I.vue'
import { priorities, type Format } from '../../lib/assistant/runtime'
import type { MsgPayload } from '../../lib/assistant/sessionHistory'
import type { EntityId } from '../../lib/entityId'
import type { PendingCommandApproval } from '../../lib/models'
const p = defineProps<{
  turns: MsgPayload[]
  start: number
  end?: number
  last: number
  format: Format
  running: boolean
  pending?: PendingCommandApproval | null
  busy: boolean
  team: boolean
  host: string
  text: string
  step: string
  fallback: boolean
  elapsed: string
  readonly: boolean
}>()
defineEmits<{ later: []; draft: [text: string]; handoff: [id: EntityId]; decision: [a: 'yes' | 'no']; tools: [] }>()
const visible = computed(() => p.turns.slice(p.start, p.end))
const nTools = computed(() => p.turns.filter((t) => t.kind === 'tool').length)
const latest = computed(() => p.turns.filter(t => t.kind === 'me' || t.kind === 'ai').at(-1))
const preview = computed(() =>
  p.text && latest.value?.kind === 'ai' && latest.value.text.endsWith(p.text.trim()) ? '' : p.text
)
</script>
<template>
  <div class="chat-flow">
    <p class="ai-muted" v-if="!turns.length && !running && !pending">这条会话还没有消息。</p>
    <template v-for="(t, i) in visible" :key="(start + i) + '-' + t.kind"
      v-memo="[t, format, running, readonly, team, last, nTools]">
      <div v-if="t.kind === 'me'" class="my-msg" :id="'turn-' + (start + i)">{{ t.text }}</div>
      <div v-else-if="t.kind === 'ai' || t.kind === 'expert'" class="reply" :id="'turn-' + (start + i)">
        <ExpertBadge v-if="t.kind === 'expert'" :name="t.key || 'auto'" :size="27" />
        <BrandMark v-else :size="26" />
        <div class="grow">
          <b v-if="t.kind === 'expert'">{{ t.role }}</b>
          <Answer :text="t.text" @draft="$emit('draft', $event)" />
        </div>
      </div>
      <details
        v-else-if="t.kind === 'tool' && format !== 'compact'"
        class="tool-step"
        :id="'step-' + (start + i)"
        :open="format === 'detailed'"
      >
        <summary>
          <span class="tool-state" :class="t.cancelled || !t.done ? 'amber' : t.ok ? 'green' : 'red'"
            ><I :name="t.cancelled || !t.done ? 'clock-3' : t.ok ? 'circle-check' : 'circle-alert'" :n="16"
          /></span>
          <b class="cut grow">{{ t.purpose || t.name || '工具调用' }}</b
          ><span v-if="t.readOnly !== undefined" class="micro">{{ t.readOnly ? '只读' : '变更' }}</span>
          <small>{{
            t.cancelled
              ? '已取消'
              : !t.done
                ? running
                  ? '执行中'
                  : '未核实'
                : t.ok
                  ? '执行完成'
                  : t.exitCode == null || t.exitCode === -1
                    ? '待核对'
                    : '失败'
          }}</small>
          <I name="chevron-down" :n="14" />
        </summary>
        <div class="step-body">
          <div class="between">
            <small>{{ t.name }}</small
            ><small>退出码 {{ t.exitCode ?? '—' }} · {{ t.execMs }} ms</small>
          </div>
          <CodeBlock v-if="t.command" label="执行命令" :text="t.command" />
          <CodeBlock v-if="t.stdout || t.stderr || t.errorMessage" label="执行输出" output
            :text="[t.stdout, t.stderr, t.errorMessage].filter(Boolean).join('\n')" />
          <p v-for="r in t.hostOutcomes" :key="r.hostId">{{ r.name }} · {{ r.status }} {{ r.detail }}</p>
        </div>
      </details>
      <article v-else-if="t.kind === 'report'" class="conclusion" :id="'report-' + (start + i)">
        <div class="report-head">
          <h3>{{ start + i === last ? '最新排查报告' : '诊断结论' }}</h3>
          <span
            :class="t.report.severity === 'high' ? 'red' : t.report.severity === 'none' ? 'green' : 'amber'"
            ><i class="dot" />{{ priorities[t.report.severity] || '待核实' }}</span
          >
          <button v-if="nTools" class="text-link" @click="$emit('tools')">{{ nTools }} 条命令</button>
        </div>
        <h4><I name="file-search" :n="16" />原因分析</h4>
        <Answer :text="t.report.rootCause || '尚未形成明确结论'" @draft="$emit('draft', $event)" />
        <details class="evidence" :open="format === 'detailed'">
          <summary>查看证据<I name="chevron-down" :n="15" /></summary>
          <CodeBlock v-if="t.report.evidence" label="排查证据" :text="t.report.evidence" output />
          <small v-else>未提供证据</small>
        </details>
        <template v-if="t.report.recommend"
          ><h4><I name="wrench" :n="16" />建议下一步</h4>
          <Answer :text="t.report.recommend" @draft="$emit('draft', $event)"
        /></template>
        <details v-if="t.report.fixCommand || t.report.verify" class="evidence" :open="format === 'detailed'">
          <summary>建议命令与复查<I name="chevron-down" :n="15" /></summary>
          <CodeBlock v-if="t.report.fixCommand" label="建议命令" :text="t.report.fixCommand" />
          <CodeBlock v-if="t.report.verify" label="复查命令" :text="t.report.verify" />
          <p v-if="t.report.verifyExpected">{{ t.report.verifyExpected }}</p>
        </details>
        <div v-if="t.fixOutcome" class="chip">{{ t.fixOutcome.text }}</div>
        <button
          v-for="option in t.report.options"
          :key="option"
          class="ai-choice"
          :disabled="readonly"
          @click="$emit('draft', option)"
        >
          {{ option }}
        </button>
        <button
          v-if="team && t.reportId && t.report.severity !== 'none'"
          class="text-link transfer"
          @click="$emit('handoff', t.reportId)"
        >
          <I name="users-round" :n="16" />发起团队交接 <I name="arrow-right" :n="15" />
        </button>
      </article>
      <div v-else-if="t.kind === 'sys' || t.kind === 'error'" :class="['chip', { bad: t.kind === 'error' }]">
        {{ t.text }}
      </div>
      <small v-else-if="t.kind === 'memory-used'">引用了 {{ t.count }} 条运维经验</small>
      <details v-else-if="t.kind === 'memory-referenced'">
        <summary>关联经验 · {{ t.memories.length }}</summary>
        <p v-for="m in t.memories">{{ m.title }}</p>
      </details>
      <div v-if="t.kind === 'tool' && t.auditUnconfirmed" class="chip warn" role="status">
        审计记录写入未确认，请核对执行结果，勿重复执行。
      </div>
    </template>
    <button v-if="end != null" class="text-link full load-later" @click="$emit('later')">
      加载后续记录（剩余 {{ turns.length - end }} 条）<I name="chevron-down" :n="15" />
    </button>
    <div v-if="running && preview" class="reply">
      <BrandMark :size="26" />
      <div class="grow"><Answer streaming :text="preview" @draft="$emit('draft', $event)" /></div>
    </div>
    <div v-if="running" class="running-line" role="status">
      <span class="ai-pulse" /><b>{{ pending ? '等待操作确认' : step || '正在排查' }}</b
      ><small>{{ elapsed }}</small>
    </div>
    <small v-if="running && fallback">实时连接已中断，正在通过会话记录更新</small>
    <article class="conclusion decision" v-if="pending">
      <h3>等待执行确认</h3>
      <p>{{ pending.hostName || host }} · {{ pending.reason }}</p>
      <pre class="trace">{{ pending.command }}</pre>
      <div class="actions">
        <button class="btn" :disabled="busy" @click="$emit('decision', 'no')">拒绝</button
        ><button class="btn danger" :disabled="busy || !pending.command" @click="$emit('decision', 'yes')">
          核对并执行
        </button>
      </div>
    </article>
  </div>
</template>

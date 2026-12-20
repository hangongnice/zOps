<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { ElMessage } from '@/plugins/element-plus'
import { splitEvidenceLines, type Coverage, type ToolRef } from '@/utils/evidence'
import { isEmptyCommand, type DiagnosisReport } from '@/utils/report'

const props = defineProps<{
  report: DiagnosisReport

  reportId?: number
  fixExecuted?: boolean
  /** 修复与复查的结果：执行、复查、是否恢复分开表述 */
  fixOutcome?: { stage: string; text: string }
  /** 修复正在执行：禁用入口，防止确认等待期间重复提交写命令 */
  remediating?: boolean
  /** 本次会话执行过的命令，用于把证据行点回原始工具卡 */
  tools?: ToolRef[]
  /** 覆盖度：基于几条命令、几台主机、几条失败 */
  coverage?: Coverage
  /** 结论超时自动选择的剩余秒数；0 表示不显示 */
  autoChooseRemaining?: number
  /** 当前会话绑定的主机；为空时不允许一键执行修复 */
  hostId?: number | null
  canHandoff?: boolean
  /** 是否紧贴在同轮助手正文卡片下方，用于对齐卡片宽度与层次 */
  attached?: boolean
  /** 助手正文已完整给出结论时，隐藏重复的根因摘要段，仅保留核验与可执行操作 */
  hideSummary?: boolean
}>()

const emit = defineEmits<{
  (e: 'choose', option: string): void
  (e: 'locate', callId: string): void
  (e: 'remediate', payload: { command: string; verify: string }): void
  (e: 'handoff'): void
}>()

const evidenceLines = computed(() =>
  splitEvidenceLines(props.report.evidence, props.tools || []),
)

/** 「推断：」开头的行不计入核验统计——模型已主动声明它不是观测结果。 */
const evidenceStats = computed(() => {
  const observed = evidenceLines.value.filter((l) => !l.text.startsWith('推断'))
  const verified = observed.filter((l) => l.callId).length
  const ambiguous = observed.filter((l) => l.ambiguous).length
  return {
    total: observed.length,
    verified,
    ambiguous,
    unverified: observed.length - verified - ambiguous,
    inferred: evidenceLines.value.length - observed.length,
  }
})

const recommendedOption = computed(() => {
  const rec = (props.report.recommend || '').trim()
  if (!rec) return ''
  return props.report.options.find((o) => o.trim() === rec) || ''
})

function locate(line: { callId: string | null }) {
  if (line.callId) {
    emit('locate', line.callId)
  }
}

function isRecommended(option: string): boolean {
  const rec = (props.report.recommend || '').trim()
  return rec !== '' && rec === option.trim()
}

const localChosen = ref<string | null>(null)
const chosen = computed(() => props.report.selectedOption || localChosen.value)

function choose(option: string) {
  if (chosen.value) return
  localChosen.value = option
  emit('choose', option)
}

const SEVERITY = {
  high: { label: '高危', cls: 'danger' },
  medium: { label: '中危', cls: 'warn' },
  low: { label: '低危', cls: 'info' },
  none: { label: '无异常', cls: 'ok' },
  unknown: { label: '尚未判定', cls: 'unknown' },
} as const

const sev = computed(() => {
  const hit = SEVERITY[props.report.severity as keyof typeof SEVERITY]
  return hit || SEVERITY.unknown
})
const hasFix = computed(() => !isEmptyCommand(props.report.fixCommand))
const copied = ref(false)
let copyTimer: ReturnType<typeof setTimeout> | undefined
onBeforeUnmount(() => clearTimeout(copyTimer))

async function copyFix() {
  try {
    await navigator.clipboard.writeText(props.report.fixCommand)
    copied.value = true
    clearTimeout(copyTimer)
    copyTimer = setTimeout(() => (copied.value = false), 1500)
  } catch {
    ElMessage.error('复制失败，请手动复制')
  }
}
</script>

<template>
  <section class="card diagnosis-conclusion" :class="[sev.cls, { 'is-attached': attached, 'is-compact': hideSummary }]" aria-label="诊断结论">
    <header class="head">
      <h2 class="report-title">{{ hideSummary ? '核验与操作' : '诊断结论' }}</h2>
      <span class="sev-badge">{{ sev.label }}</span>
      <span class="review-state">待核对</span>
      <span v-if="coverage && coverage.commands > 0" class="coverage">
        {{ coverage.commands }} 条命令
        <template v-if="coverage.hosts > 1"> · {{ coverage.hosts }} 台主机</template>
        <template v-if="coverage.failures > 0"> · {{ coverage.failures }} 条失败</template>
      </span>
      <button v-if="canHandoff && reportId" class="handoff" @click="emit('handoff')">交给团队</button>
    </header>

    <p v-if="!hideSummary" class="root-cause">{{ report.rootCause || '模型未给出明确结论' }}</p>

    <div v-if="fixExecuted && !fixOutcome" class="banner ok" role="status">
      已记录修复尝试，请核对执行记录
    </div>
    <div v-if="fixOutcome" class="banner outcome" :class="fixOutcome.stage === 'verify_ok' ? 'ok' : 'bad'" role="status">
      {{ fixOutcome.text }}
    </div>

    <details v-if="evidenceLines.length" class="report-details">
      <summary>
        <span>证据</span>
        <span class="detail-meta">{{ evidenceStats.verified }} / {{ evidenceStats.total }} 已关联</span>
      </summary>
      <div class="detail-body evidence">
        <div v-for="(line, i) in evidenceLines" :key="i" class="evidence-line">
          <button v-if="line.callId" class="evidence-link" title="定位原始命令记录" @click="locate(line)">
            {{ line.text }}
          </button>
          <span v-else>
            {{ line.text }}
            <span v-if="line.text.startsWith('推断')" class="evidence-tag">推断</span>
            <span v-else-if="line.ambiguous" class="evidence-tag">无法唯一定位</span>
            <span v-else class="evidence-tag">未验证</span>
          </span>
        </div>
        <div class="evidence-audit">
          {{ evidenceStats.verified }} / {{ evidenceStats.total }} 条已关联命令（结论仍需核对）
          <template v-if="evidenceStats.inferred > 0"> · {{ evidenceStats.inferred }} 条明确标注为推断</template>
        </div>
      </div>
    </details>

    <details v-if="hasFix" class="report-details">
      <summary>修复命令</summary>
      <div class="detail-body">
        <pre class="cmd">{{ report.fixCommand }}</pre>
        <div class="command-actions">
          <button class="copy" @click="copyFix">{{ copied ? '已复制' : '复制命令' }}</button>
          <button v-if="hostId && reportId && !fixExecuted" class="remediate" :disabled="remediating"
            @click="emit('remediate', { command: report.fixCommand, verify: report.verify })">
            {{ remediating ? '执行中…' : '执行修复并复查' }}
          </button>
        </div>
      </div>
    </details>

    <section v-if="report.options?.length" class="options" aria-label="后续操作">
      <div class="opt-label">下一步</div>
      <div v-if="chosen" class="opt-chosen" role="status">已选择：{{ chosen }}</div>
      <div v-else class="opt-row">
        <button v-for="opt in report.options" :key="opt" class="opt" :class="{ recommended: isRecommended(opt) }" @click="choose(opt)">
          <span class="option-text">{{ opt }}<span v-if="report.optionDescriptions?.[opt]" class="option-description">{{ report.optionDescriptions[opt] }}</span></span>
          <span v-if="isRecommended(opt)" class="opt-badge">推荐</span>
          <svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.5" aria-hidden="true"><path d="m6 4 4 4-4 4" /></svg>
        </button>
      </div>
    </section>

    <div v-if="autoChooseRemaining && autoChooseRemaining > 0" class="auto-choose-hint" role="status">
      {{ autoChooseRemaining }} 秒后自动选择{{ recommendedOption ? '推荐项' : '方案' }}
    </div>

    <details v-if="report.verify || report.verifyExpected" class="report-details verification">
      <summary>复查与验收</summary>
      <div class="detail-body">
        <pre v-if="report.verify" class="cmd">{{ report.verify }}</pre>
        <p v-if="report.verifyExpected" class="verify-expected">{{ report.verifyExpected }}</p>
      </div>
    </details>
  </section>
</template>

<style scoped>
.card { flex:1; width:100%; box-sizing:border-box; min-width:0; padding:18px 20px; border:1px solid var(--card-border, var(--border)); border-radius:14px; background:var(--bg-card); box-shadow:0 2px 10px rgb(var(--shadow-color) / 0.04); }
.card.is-compact { padding:14px 18px; background:color-mix(in srgb, var(--bg-subtle) 50%, var(--bg-card)); }
.card.is-compact .report-details:first-of-type { margin-top:8px; padding-top:8px; border-top:1px solid var(--border); }
.card.is-compact .banner { margin-top:10px; }
.head { display:flex; align-items:center; flex-wrap:wrap; gap:8px; }
.report-title { margin:0 4px 0 0; font-size:14px; font-weight:600; line-height:24px; }
.sev-badge, .review-state, .coverage { font-size:12px; line-height:20px; }
.sev-badge { color:var(--text-muted); }
.sev-badge::before { content:''; display:inline-block; width:6px; height:6px; margin-right:6px; border-radius:50%; background:currentColor; vertical-align:middle; }
.danger .sev-badge { color:var(--danger-text, var(--danger)); }
.warn .sev-badge { color:var(--warn-text, var(--warn)); }
.ok .sev-badge { color:var(--success-text, var(--success)); }
.review-state, .coverage { color:var(--text-faint); }
.coverage { margin-left:auto; }
.handoff { margin-left:auto; padding:4px 10px; border:1px solid var(--border-strong); border-radius:var(--r-sm); background:var(--bg-card); color:var(--accent); cursor:pointer; }
.root-cause { margin:12px 0 16px; font-size:14px; line-height:1.8; color:var(--text); white-space:pre-wrap; overflow-wrap:anywhere; }
.report-details { margin-top:4px; }
.report-details summary { display:flex; align-items:center; gap:12px; min-height:32px; color:var(--text-muted); font-size:12px; cursor:pointer; list-style:none; }
.report-details summary::-webkit-details-marker { display:none; }
.report-details summary > span:first-child { flex:1; }
.report-details summary::after { content:''; flex:none; width:5px; height:5px; margin-left:auto; margin-right:4px; border-right:1px solid currentColor; border-bottom:1px solid currentColor; transform:rotate(-45deg); }
.report-details[open] summary::after { transform:rotate(45deg); }
.detail-meta { margin-left:auto; color:var(--text-faint); font-variant-numeric:tabular-nums; }
.detail-meta + * { flex:none; }
.detail-body { padding:8px 0 12px; }
.evidence { color:var(--text); font-size:13px; line-height:1.7; }
.evidence-line + .evidence-line { margin-top:8px; }
.evidence-link { padding:0; border:0; background:none; color:var(--accent); font:inherit; text-align:left; cursor:pointer; overflow-wrap:anywhere; }
.evidence-link:hover { text-decoration:underline; text-underline-offset:3px; }
.evidence-tag { margin-left:8px; color:var(--text-faint); font-size:12px; white-space:nowrap; }
.evidence-audit { margin-top:8px; color:var(--text-faint); font-size:12px; }
.cmd { margin:0; padding:12px; border:1px solid var(--border); border-radius:var(--r-sm); background:var(--bg-subtle); color:var(--text); font:12px/1.8 var(--font-mono); white-space:pre-wrap; overflow-wrap:anywhere; }
.command-actions { display:flex; justify-content:flex-end; flex-wrap:wrap; gap:8px; margin-top:8px; }
.copy, .remediate { min-height:28px; padding:4px 12px; border:1px solid var(--border-strong); border-radius:var(--r-sm); background:var(--bg-card); color:var(--text-muted); font-family:inherit; font-size:12px; line-height:1.5; cursor:pointer; }
.remediate { border-color:var(--accent); color:var(--accent); }
.copy:hover, .remediate:hover { background:var(--bg-hover); }
.remediate:disabled { opacity:.6; cursor:not-allowed; }
.options { margin-top:12px; padding-top:16px; border-top:1px solid var(--border); }
.opt-label { margin-bottom:8px; color:var(--text-muted); font-size:12px; }
.opt-row { display:flex; flex-direction:column; gap:8px; }
.opt { display:flex; align-items:center; gap:12px; width:100%; min-height:40px; padding:8px 12px; border:1px solid var(--border-strong); border-radius:var(--r-sm); background:var(--bg-card); color:var(--text); font-family:inherit; font-size:13px; line-height:1.6; text-align:left; cursor:pointer; }
.option-text { flex:1; min-width:0; overflow-wrap:anywhere; }
.opt svg { flex:none; color:var(--text-faint); }
.opt:hover { border-color:var(--accent); background:var(--bg-hover); }
.opt.recommended { border-color:var(--accent); }
.opt-badge { flex:none; font-size:12px; color:var(--accent); }
.opt-chosen, .auto-choose-hint { color:var(--text-muted); font-size:13px; line-height:1.7; overflow-wrap:anywhere; }
.auto-choose-hint { margin-top:8px; font-size:12px; }
.verification { margin-top:12px; }
.verify-expected { margin:8px 0 0; color:var(--text-muted); font-size:13px; line-height:1.7; overflow-wrap:anywhere; }
.banner { margin:0 0 12px; padding:8px 12px; border-radius:var(--r-sm); font-size:13px; line-height:1.7; }
.banner.ok { background:var(--success-soft); color:var(--success-text, var(--success)); }
.banner.bad { background:var(--danger-soft); color:var(--danger-text, var(--danger)); }
button:focus-visible, summary:focus-visible { outline:2px solid var(--accent); outline-offset:3px; }
.option-description { display:block; margin-top:4px; color:var(--text-muted); font-size:12px; font-weight:400; line-height:1.5; }
</style>

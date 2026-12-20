<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import RIcon from '@/ridge/RIcon.vue'
import ApprovalAiReviews from './ApprovalAiReviews.vue'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  saveApprovalAiPolicy,
  type ApprovalAiActionMode,
  type ApprovalAiEvaluationMode,
  type ApprovalAiPolicy,
  type ApprovalAiReview,
  type ApprovalRisk,
} from '@/api/approval'
import type { Host } from '@/api/host'

const props = defineProps<{
  teamId: number
  policy: ApprovalAiPolicy
  reviews: ApprovalAiReview[]
  hosts: Host[]
  reviewsError: string
  runningBatch: boolean
  pendingCount: number
}>()

const emit = defineEmits<{
  saved: [ApprovalAiPolicy]
  runBatch: []
  dirty: [boolean]
  saving: [boolean]
}>()

const form = reactive({
  enabled: false,
  evaluationMode: 'AI_WITH_POLICY' as ApprovalAiEvaluationMode,
  actionMode: 'AUTO_APPROVE_AND_ESCALATE' as ApprovalAiActionMode,
  scheduleCron: '0 */5 * * * *',
  activeHours: '0-24',
  maxAutoRisk: 'MEDIUM' as ApprovalRisk,
  policyPrompt: '',
  allowPatterns: '',
  blockPatterns: '',
  allowedHostIds: [] as number[],
  autoApproveVmQuota: false,
  vmQuotaRules: '',
  notifyOnAutoApprove: true,
  notifyOnEscalate: true,
})

const saving = ref(false)
const savedDraft = ref('')
const dirty = computed(() => JSON.stringify(form) !== savedDraft.value)
const customCron = ref(false)
const customHours = ref(false)
const locked = computed(() => saving.value || props.runningBatch)
const advisory = computed(() => form.actionMode === 'ADVISORY_ONLY')
const ruleOnly = computed(() => form.evaluationMode === 'RULE_ONLY')
let mounted = true
onBeforeUnmount(() => { mounted = false })

function hydrate(p: ApprovalAiPolicy) {
  form.enabled = !!p.enabled
  form.evaluationMode = p.evaluationMode || 'AI_WITH_POLICY'
  form.actionMode = p.actionMode || 'AUTO_APPROVE_AND_ESCALATE'
  form.scheduleCron = p.scheduleCron || '0 */5 * * * *'
  form.activeHours = p.activeHours || '0-24'
  form.maxAutoRisk = p.maxAutoRisk || 'MEDIUM'
  form.policyPrompt = p.policyPrompt || ''
  form.allowPatterns = p.allowPatterns || ''
  form.blockPatterns = p.blockPatterns || ''
  form.allowedHostIds = Array.isArray(p.allowedHostIds) ? [...p.allowedHostIds] : []
  form.autoApproveVmQuota = !!p.autoApproveVmQuota
  form.vmQuotaRules = p.vmQuotaRules || ''
  form.notifyOnAutoApprove = p.notifyOnAutoApprove !== false
  form.notifyOnEscalate = p.notifyOnEscalate !== false
  savedDraft.value = JSON.stringify(form)
  customCron.value = !CRON_PRESETS.some(preset => preset.cron === form.scheduleCron)
  customHours.value = !HOUR_PRESETS.some(preset => preset.value === form.activeHours)
}

const CRON_PRESETS = [
  { label: '每分钟', cron: '0 */1 * * * *' },
  { label: '每 5 分钟', cron: '0 */5 * * * *' },
  { label: '每 15 分钟', cron: '0 */15 * * * *' },
  { label: '每 30 分钟', cron: '0 */30 * * * *' },
  { label: '每小时整点', cron: '0 0 * * * *' },
]

const HOUR_PRESETS = [
  { label: '全天', value: '0-24' },
  { label: '工作时段 9–18 时', value: '9-18' },
  { label: '夜间 22–6 时', value: '22-6' },
]

const POLICY_PRESETS = [
  {
    label: '常规运维',
    evaluationMode: 'AI_WITH_POLICY' as ApprovalAiEvaluationMode,
    actionMode: 'AUTO_APPROVE_AND_ESCALATE' as ApprovalAiActionMode,
    maxAutoRisk: 'MEDIUM' as ApprovalRisk,
    policyPrompt: '允许常规可恢复运维操作自动放行：如校验并重载 Nginx、重启普通业务容器、清理 7 天以上过期日志。涉及删库、删除业务数据目录、修改防火墙/SSH 配置、停掉核心数据库或理由与命令不符的申请，必须立即暂停并反馈组长人工复核。',
    allowPatterns: 'nginx -t && systemctl reload nginx\ndocker restart *\njournalctl --vacuum-time=*',
    blockPatterns: 'rm -rf\ndrop database\ndrop table\niptables\nufw disable\nsystemctl stop mysql\nreboot',
  },
  {
    label: '命令白名单',
    evaluationMode: 'RULE_ONLY' as ApprovalAiEvaluationMode,
    actionMode: 'AUTO_APPROVE_AND_ESCALATE' as ApprovalAiActionMode,
    maxAutoRisk: 'MEDIUM' as ApprovalRisk,
    policyPrompt: '仅自动放行命中白名单规则的标准化运维命令，其余任何未列入白名单的命令一律暂停交由组长复核。',
    allowPatterns: 'nginx -t && systemctl reload nginx\nsystemctl reload nginx',
    blockPatterns: 'rm -rf\nmkfs\nreboot\nshutdown\nchmod -R 777',
  },
  {
    label: '仅预审',
    evaluationMode: 'AI_WITH_POLICY' as ApprovalAiEvaluationMode,
    actionMode: 'ADVISORY_ONLY' as ApprovalAiActionMode,
    maxAutoRisk: 'LOW' as ApprovalRisk,
    policyPrompt: 'AI 定时对所有待审高危操作做风险分析、影响范围拆解与回滚建议，不直接自动放行执行，全部汇总反馈组长做最终决定。',
    allowPatterns: '',
    blockPatterns: 'rm -rf\ndrop database\niptables\nreboot',
  },
]

watch(() => props.policy, hydrate, { immediate: true })
watch(dirty, value => emit('dirty', value))
watch(saving, value => emit('saving', value), { flush: 'sync' })

const frequency = computed(() => CRON_PRESETS.find(p => p.cron === props.policy.scheduleCron)?.label || props.policy.scheduleCron)
const timeWindow = computed(() => HOUR_PRESETS.find(p => p.value === props.policy.activeHours)?.label || props.policy.activeHours + ' 时')
const unavailableIds = computed(() => form.allowedHostIds.filter(id => !props.hosts.some(h => h.id === id)))

function applyPreset(event: Event) {
  const select = event.target as HTMLSelectElement
  const preset = POLICY_PRESETS[select.selectedIndex - 1]
  select.selectedIndex = 0
  if (!preset) return
  form.evaluationMode = preset.evaluationMode
  form.actionMode = preset.actionMode
  form.maxAutoRisk = preset.maxAutoRisk
  form.policyPrompt = preset.policyPrompt
  form.allowPatterns = preset.allowPatterns
  form.blockPatterns = preset.blockPatterns
  ElMessage.success(`已套用「${preset.label}」，保存后生效`)
}

function selectSchedule(event: Event, field: 'scheduleCron' | 'activeHours') {
  const value = (event.target as HTMLSelectElement).value
  if (field === 'scheduleCron') customCron.value = !value
  else customHours.value = !value
  if (value) form[field] = value
}

async function save() {
  if (locked.value) return
  saving.value = true
  try {
    const r = await saveApprovalAiPolicy(props.teamId, {
      ...form,
      scheduleCron: form.scheduleCron.trim(),
      activeHours: form.activeHours.trim(),
      allowedHostIds: [...form.allowedHostIds],
    })
    if (!mounted) return
    if (r.code !== 0 || !r.data || r.data.teamId !== props.teamId) {
      ElMessage.error(r.message || '保存 AI 自动审批策略失败')
      return
    }
    emit('saved', r.data)
    ElMessage.success('审批策略已保存')
  } catch (e) {
    if (mounted) ElMessage.error(toErrorText(e, '保存 AI 自动审批策略失败'))
  } finally {
    saving.value = false
  }
}

function scanTime(value: string) {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('zh-CN', {
    month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit'
  })
}
</script>

<template>
  <div class="ai-auto-wrap">
    <section class="sk-card" aria-label="当前运行状态">
      <div class="scan-overview">
        <div class="scan-status">
          <span class="schedule-symbol" :class="{ enabled: policy.enabled }"><RIcon name="calendar-clock" :size="22" /></span>
          <div>
            <h2>{{ policy.enabled ? '定时扫描已开启' : '定时扫描已关闭' }}</h2>
            <p>
              {{ policy.actionMode === 'ADVISORY_ONLY' ? '仅预审' : '合规自动放行' }}
              <template v-if="policy.enabled"> · {{ frequency }} · <span class="window">{{ timeWindow }}</span></template>
            </p>
          </div>
        </div>
        <div class="scan-result">
          <strong>{{ policy.lastRunSummary || '暂无扫描结果' }}</strong>
          <p>
            <span class="window">{{ policy.lastRunAt ? '上次扫描 ' + scanTime(policy.lastRunAt) : '尚未扫描' }}</span>
            <span v-if="policy.enabled && policy.nextRunAt" class="window">下次计划 {{ scanTime(policy.nextRunAt) }}</span>
          </p>
        </div>
        <div class="counter"><strong>{{ policy.totalAutoApproved }}</strong><span>累计放行</span></div>
        <div class="counter"><strong>{{ policy.totalEscalated }}</strong><span>累计转复核</span></div>
        <button type="button" class="sk-btn" :disabled="locked || dirty" @click="emit('runBatch')">
          <RIcon name="scan-search" :size="16" />
          {{ runningBatch ? '扫描中…' : '手动扫描' }}{{ !runningBatch && pendingCount ? ' (' + pendingCount + ')' : '' }}
        </button>
      </div>
    </section>

    <form class="sk-card" aria-label="AI 自动审批策略配置" @submit.prevent="save">
      <fieldset class="editor" :disabled="locked">
        <section class="rules">
          <header>
            <h2><RIcon name="shield-check" />审批规则</h2>
            <label class="template-menu">
              <RIcon name="layout-template" :size="15" />套用模板<RIcon name="chevron-down" :size="14" />
              <select aria-label="套用审批模板" @change="applyPreset">
                <option value="" disabled selected>套用模板</option>
                <option v-for="p in POLICY_PRESETS" :key="p.label">{{ p.label }}</option>
              </select>
            </label>
          </header>

          <div>
            <div class="modes">
              <label class="field">
                处理方式
                <select v-model="form.actionMode" name="actionMode">
                  <option value="AUTO_APPROVE_AND_ESCALATE">合规自动放行</option>
                  <option value="ADVISORY_ONLY">仅预审</option>
                </select>
              </label>
              <label class="field">
                判定方式
                <select v-model="form.evaluationMode" name="evaluationMode">
                  <option value="AI_WITH_POLICY">AI 结合规则</option>
                  <option value="RULE_ONLY">仅命令白名单</option>
                </select>
              </label>
              <label class="field">
                风险上限
                <select id="ai-max-risk" v-model="form.maxAutoRisk">
                  <option value="LOW">仅低风险</option>
                  <option value="MEDIUM">中风险及以下</option>
                  <option value="HIGH">含高危</option>
                </select>
              </label>
            </div>
            <p class="effect" :class="{ caution: !advisory && form.maxAutoRisk === 'HIGH' }" aria-live="polite">
              <RIcon :name="advisory ? 'user-check' : 'info'" :size="15"/>
              {{ advisory ? '只生成建议，所有申请仍需人工确认。' : '自动执行命令必须完整命中放行规则。未配置、超过风险上限或无法判定时转人工复核。' }}
            </p>
          </div>

          <label class="field" for="ai-policy-prompt">
            <span class="caption">AI 审批说明 <small>{{ ruleOnly ? '白名单模式下不使用' : form.policyPrompt.length + ' / 4000' }}</small></span>
            <textarea id="ai-policy-prompt" v-model="form.policyPrompt" rows="3" maxlength="4000" :disabled="ruleOnly"
              placeholder="例如，允许测试环境重载 Nginx，涉及生产数据库的申请交给组长复核。" />
          </label>
          <div>
            <div class="pair">
              <label class="field" for="ai-allow-patterns">
                <span class="caption"><RIcon name="circle-check" :size="16" />放行规则</span>
                <textarea id="ai-allow-patterns" v-model="form.allowPatterns" rows="4" class="mono" spellcheck="false"
                  maxlength="4000" placeholder="例如&#10;nginx -t && systemctl reload nginx&#10;docker restart *" />
              </label>
              <label class="field" for="ai-block-patterns">
                <span class="caption"><RIcon name="circle-pause" :size="16" />强制暂停规则</span>
                <textarea id="ai-block-patterns" v-model="form.blockPatterns" rows="4" class="mono" spellcheck="false"
                  maxlength="4000" placeholder="例如&#10;drop database&#10;reboot" />
              </label>
            </div>
            <p class="hint">每行一条完整命令，区分大小写。末尾 * 只匹配一个简单名称参数或等号后的名称。暂停规则按片段优先匹配。</p>
        <p v-if="policy.legacyOnlyMatches" class="hint" role="status">当前待审中有 {{ policy.legacyOnlyMatches }} 条只符合旧版片段匹配，按已保存规则将转人工复核。</p>
          </div>
        </section>

        <section class="settings">
          <header><h2><RIcon name="sliders-horizontal" />执行设置</h2></header>
          <div class="schedule">
            <div class="switch-row">
              <span class="caption">定时扫描</span>
              <button class="toggle" type="button" role="switch" aria-label="启用自动化定时审批"
                :aria-checked="form.enabled" @click="form.enabled = !form.enabled"><span /></button>
            </div>
            <div class="pair">
              <div class="field">
                <label for="schedule-frequency">扫描频率</label>
                <select id="schedule-frequency" :value="customCron ? '' : form.scheduleCron" @change="selectSchedule($event,'scheduleCron')">
                  <option v-for="p in CRON_PRESETS" :key="p.cron" :value="p.cron">{{ p.label }}</option>
                  <option value="">自定义 Cron</option>
                </select>
                <input v-if="customCron" id="ai-schedule-cron" v-model="form.scheduleCron" class="mono"
                  type="text" aria-label="Cron 表达式" required pattern=".*\S.*" placeholder="0 */5 * * * *" />
              </div>
              <div class="field">
                <label for="schedule-window">生效时段</label>
                <select id="schedule-window" :value="customHours ? '' : form.activeHours" @change="selectSchedule($event,'activeHours')">
                  <option v-for="p in HOUR_PRESETS" :key="p.value" :value="p.value">{{ p.label }}</option>
                  <option value="">自定义时段</option>
                </select>
                <input v-if="customHours" id="ai-active-hours" v-model="form.activeHours" type="text" required
                  pattern=".*\S.*" aria-label="自定义生效时段" placeholder="例如 9-18 或 22-6" />
              </div>
            </div>
          </div>

          <div class="host-scope">
            <div class="caption">主机范围<small>{{ form.allowedHostIds.length ? '已选 ' + form.allowedHostIds.length + ' 台' : '未勾选时包含全部共享主机' }}</small></div>
            <div v-if="hosts.length || unavailableIds.length" class="checks hosts">
              <label v-for="h in hosts" :key="h.id">
                <input v-model="form.allowedHostIds" type="checkbox" :value="h.id" />{{ h.name }}
              </label>
              <label v-for="id in unavailableIds" :key="id" class="caution">
                <input v-model="form.allowedHostIds" type="checkbox" :value="id" />未找到主机 #{{ id }}
              </label>
            </div>
            <p v-else class="hint">暂无共享主机</p>
          </div>

          <div class="quota">
            <div class="switch-row">
              <span class="caption">同时审批虚拟机额度</span>
              <button type="button" class="toggle" role="switch" aria-label="同时审批虚拟机额度"
                :aria-checked="form.autoApproveVmQuota" @click="form.autoApproveVmQuota = !form.autoApproveVmQuota"><span /></button>
            </div>
            <p v-if="form.autoApproveVmQuota && ruleOnly" class="hint">白名单模式下，额度申请转人工复核。</p>
            <label v-else-if="form.autoApproveVmQuota" class="field">
              额度审批规则
              <textarea id="ai-vm-quota-rules" v-model="form.vmQuotaRules" rows="3" maxlength="2000"
                placeholder="填写台数、CPU、内存和磁盘的额度上限及申请条件。" />
            </label>
          </div>

          <div>
            <div class="caption">站内通知</div>
            <div class="checks">
              <label><input v-model="form.notifyOnEscalate" type="checkbox" />暂停时通知组长</label>
              <label><input v-model="form.notifyOnAutoApprove" type="checkbox" />自动放行后通知</label>
            </div>
          </div>
        </section>
      </fieldset>

      <footer>
        <p><RIcon name="lock-keyhole" :size="15" />始终遵守双人复核和平台禁令<span v-if="policy.delegateAdminName">授权组长 {{ policy.delegateAdminName }}</span></p>
        <div class="save-actions">
          <template v-if="dirty">
            <small role="status">修改未保存</small>
            <button type="button" :disabled="locked" class="sk-btn" @click="hydrate(policy)">撤销修改</button>
          </template>
          <button type="submit" class="sk-btn sk-btn-primary" :disabled="locked">
            <RIcon name="save" :size="16"/>{{ saving ? '保存中…' : '保存策略' }}
          </button>
        </div>
      </footer>
    </form>

    <ApprovalAiReviews :reviews="reviews" :error="reviewsError" />
  </div>
</template>

<style scoped>
.ai-auto-wrap {
  display: grid; gap: 16px; grid-template-columns: minmax(0,1fr); min-width: 0;
  container: automation / inline-size; color: var(--text); font-size: 14px;
}
.ai-auto-wrap .sk-card { padding: 0; }
h2, p { margin: 0; }
h2, .caption, .template-menu, .scan-status, .effect, .save-actions, footer p, .checks, .checks label {
  display: flex; gap: 8px; align-items: center;
}
h2 { font-size: 16px; font-weight: 630; }
h2 .rz-i { color: var(--accent); }
p, small, .counter span { color: var(--text-muted); font-size: 13px; font-weight: 400; line-height: 1.6; }
.rz-i { flex-shrink: 0; }
.scan-overview {
  display: grid; grid-template-columns: minmax(210px,1fr) minmax(230px,1.4fr) auto auto auto;
  align-items: center; gap: clamp(18px,3cqw,52px); padding: 19px 24px;
  font-variant-numeric: tabular-nums; overflow-wrap: anywhere;
}
.scan-status { gap: 14px; }
.window { white-space: nowrap; }
.scan-status p, .scan-result p { margin-top: 4px; }
.schedule-symbol {
  display: grid; place-items: center; flex-shrink: 0; width: 42px; height: 42px;
  border-radius: 12px; background: var(--bg-subtle); color: var(--text-muted);
}
.schedule-symbol.enabled { background: var(--success-soft); color: var(--success); }
.scan-result { padding-left: clamp(14px,2cqw,30px); border-left: 1px solid var(--border); }
.scan-result p { display: flex; flex-wrap: wrap; column-gap: 14px; }
.scan-result strong { font-size: 14px; font-weight: 550; }
.counter { display: grid; gap: 2px; min-width: 65px; }
.counter strong { font-size: 23px; font-weight: 630; line-height: 1.2; }
.editor {
  display: grid; grid-template-columns: minmax(0,1.38fr) minmax(0,1fr);
  min-width: 0; margin: 0; padding: 0; border: 0;
}
.editor section { display: flex; flex-direction: column; gap: 18px; padding: 20px 24px; min-width: 0; }
.settings { border-left: 1px solid var(--border); }
.settings > div + div { padding-top: 15px; border-top: 1px solid var(--border-faint); }
header, .switch-row, footer { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
header { min-height: 31px; }
.template-menu { position: relative; color: var(--accent); font-size: 13px; gap: 5px; padding: 5px 7px; border-radius: 6px; }
.template-menu:hover, .template-menu:focus-within { background: var(--accent-soft); }
.template-menu:focus-within { outline: 2px solid var(--accent); }
.template-menu select { position: absolute; inset: 0; width: 100%; height: 100%; opacity: 0; cursor: pointer; }
.pair, .modes { display: grid; grid-template-columns: repeat(2,minmax(0,1fr)); gap: 14px; }
.modes { grid-template-columns: repeat(3,minmax(0,1fr)); }
.field { display: flex; flex-direction: column; gap: 7px; min-width: 0; }
.field, .caption { font-size: 14px; font-weight: 550; }
.caption { flex-wrap: wrap; gap: 4px 6px; }
.caption small { margin-left: auto; font-size: 12px; }
.field :is(input,textarea,select) {
  width: 100%; min-width: 0; box-sizing: border-box; border: 1px solid var(--border-strong);
  color: var(--text); background-color: var(--bg-input); border-radius: 8px;
  font: 400 14px/1.55 var(--font-sans); padding: 8px 11px; transition: border-color .16s, box-shadow .16s;
}
.field :is(input,select) { height: 37px; padding-block: 0; }
.field select { cursor: pointer; }
.field textarea { resize: vertical; }
.field .mono { font-family: var(--font-mono); font-size: 13px; }
.field :is(input,textarea)::placeholder { color: var(--text-faint); }
.field :is(input,textarea,select):focus { outline: none; border-color: var(--accent); box-shadow: 0 0 0 3px var(--accent-soft); }
.field :disabled { color: var(--text-muted); background: var(--bg-subtle); cursor: not-allowed; }
[for="ai-allow-patterns"] .rz-i { color: var(--success); }
[for="ai-block-patterns"] .rz-i { color: var(--danger); }
.hint, .effect, .checks { margin-top: 8px; }
.effect { align-items: flex-start; gap: 6px; }
.effect .rz-i { margin-top: 3px; color: var(--accent); }
.caution, .caution .rz-i, .save-actions small { color: var(--warn); }
.toggle {
  position: relative; padding: 0; border: 0; width: 40px; height: 23px; flex-shrink: 0;
  cursor: pointer; background: var(--border-strong); border-radius: 16px; transition: background .16s;
}
.toggle span {
  position: absolute; left: 3px; top: 3px; width: 17px; height: 17px; border-radius: 50%;
  background: var(--bg-card); box-shadow: 0 1px 3px rgb(0 0 0 / .14); transition: transform .18s;
}
.toggle[aria-checked=true] { background: var(--accent); }
.toggle[aria-checked=true] span { transform: translateX(17px); }
.schedule .pair, .quota .field { margin-top: 12px; }
.schedule .field { font-size: 13px; font-weight: 400; color: var(--text-muted); }
.checks { flex-wrap: wrap; gap: 6px 22px; }
.checks label { min-height: 25px; cursor: pointer; overflow-wrap: anywhere; font-size: 13px; }
.checks input { margin: 0; accent-color: var(--accent); width: 16px; height: 16px; flex-shrink: 0; }
.hosts { max-height: 118px; overflow: auto; padding: 3px; margin: 5px -3px -3px; }
footer { padding: 15px 24px; border-top: 1px solid var(--border); flex-wrap: wrap; }
footer p { flex-wrap: wrap; }
footer p span { padding-left: 12px; margin-left: 4px; border-left: 1px solid var(--border); overflow-wrap: anywhere; }
.save-actions { margin-left: auto; flex-wrap: wrap; justify-content: flex-end; }
button:focus-visible, .checks input:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
@container automation (max-width: 1000px) {
  .editor { grid-template-columns: minmax(0,1fr); }
  .settings { border-left: 0; border-top: 1px solid var(--border); }
  .scan-overview { gap: 16px; padding: 16px; }
}
@container automation (max-width: 840px) {
  .scan-overview { grid-template-columns: 1fr 1fr auto; }
  .scan-status { grid-column: 1 / 3; }
  .scan-result { border: 0; padding-left: 0; grid-area: 2 / 1 / 3 / 4; }
  .scan-overview .sk-btn { grid-area: 1 / 3; }
  .counter { display: flex; flex-direction: row-reverse; justify-content: flex-end; align-items: center; gap: 8px; }
  .counter strong { font-size: 18px; }
}
@container automation (max-width: 560px) {
  .editor section, footer { padding: 16px; gap: 16px; }
  .modes, .pair { grid-template-columns: minmax(0,1fr); }
  .schedule-symbol { display: none; }
  .scan-overview { grid-template-columns: 1fr auto; gap: 12px; }
  .scan-status { grid-column: 1; }
  .scan-result { grid-area: 2 / 1 / 3 / 3; }
  .scan-overview .sk-btn { grid-area: 1 / 2; }
  .scan-status p { text-wrap: balance; }
  .checks label, .field :is(input,select), .save-actions button, .template-menu { min-height: 40px; }
  .toggle::after { position: absolute; content: ""; inset: -10px -3px; }
  footer p span { padding-left: 0; margin-left: 0; border: none; }
}
</style>

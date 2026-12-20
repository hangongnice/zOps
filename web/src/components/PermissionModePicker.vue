<script setup lang="ts">
import { computed, ref } from 'vue'
import { panelStyleOf, useAnchoredDialog } from '@/composables/useAnchoredDialog'
import NavIcon from './NavIcon.vue'
import type { ApprovalModeOption, FullAutoAccessSummary } from '@/api/setting'


const props = defineProps<{
  modelValue: string
  modes: ApprovalModeOption[]
  /** 团队版全自动完全放行权限状态（用于展示「需管理员审批 / 审批中」或默认关闭说明）。 */
  fullAutoAccess?: FullAutoAccessSummary | null
  /**
   * 诊断会话固定只读：审批档位对写操作不起作用，置灰并说明原因，
   * 免得用户以为「选了全自动就能在诊断会话里改主机」。
   */
  locked?: boolean
}>()

const emit = defineEmits<{
  (e: 'pick', mode: string): void
  /** 诊断会话里点了模式：不直接改，交给上层引导用户切到部署 */
  (e: 'locked-click'): void
  (e: 'diagnose'): void
}>()

const anchor = ref<HTMLElement | null>(null)
const panel = ref<HTMLElement | null>(null)
const { open, toggle, position } = useAnchoredDialog(anchor, panel)
const panelStyle = computed(() => panelStyleOf(position))
const current = computed(() => props.modes.find(mode => mode.value === props.modelValue))

function pick(mode: string) {
  open.value = false
  emit('pick', mode)
}
</script>

<template>
  <span ref="anchor" class="perm-mode-picker">
    <button type="button" class="policy-trigger"
      :aria-label="locked ? '只读排查' : '执行策略 · ' + (current?.label || '选择策略')"
      :class="{ 'is-readonly': locked }" aria-haspopup="dialog" :aria-expanded="open" @click="toggle">
      <NavIcon name="terminal" :size="15" />
      <span v-if="locked">只读排查</span>
      <span v-else><span class="policy-prefix">执行策略 · </span>{{ current?.label || '选择策略' }}</span>
      <span class="chevron" aria-hidden="true"></span>
    </button>
    <Teleport to="body">
      <section v-if="open" ref="panel" class="policy-panel" role="dialog" aria-label="执行策略" :style="panelStyle">
        <header><NavIcon name="terminal" :size="17" /><h2>执行策略</h2></header>
        <template v-if="locked">
          <div class="readonly-rule">
            <strong>只读排查</strong>
            <p>允许查看状态、日志和配置。部署服务或发布项目需要切换到部署任务。</p>
          </div>
          <button type="button" class="deploy-link" autofocus @click="open = false; emit('locked-click')">切换到部署任务 <span aria-hidden="true">→</span></button>
        </template>
        <template v-else>
          <p v-if="!modes.length">暂无可选审批策略</p>
          <button v-for="m in modes" :key="m.value" type="button" class="policy-option" :aria-pressed="m.value === modelValue" @click="pick(m.value)">
            <span class="choice" aria-hidden="true"></span>
            <span class="option-copy">
              <span class="option-name">
                <span class="option-title">
                  {{ m.label }}
                  <span v-if="m.value === 'fullAuto' && fullAutoAccess && !fullAutoAccess.personalMode && !fullAutoAccess.allowed" class="approval-tag">
                    {{ fullAutoAccess.pendingRequest ? '审批中' : '需审批' }}
                  </span>
                </span>
                <small :class="{ caution: m.risk !== '低', danger: m.risk === '极高' }">{{ m.risk }}风险</small>
              </span>
              <span class="option-desc">{{ m.desc.replace(/\*\*/g, '') }}</span>
            </span>
          </button>
          <p v-if="fullAutoAccess && !fullAutoAccess.personalMode && !fullAutoAccess.teamEnabled" class="team-locked-tip">
            「全自动完全放行」在团队版默认关闭，需平台管理员在「用户权限」启用后按账号审批开放。
          </p>
          <button type="button" class="deploy-link" @click="open = false; emit('diagnose')">切换到只读排查 <span aria-hidden="true">→</span></button>
        </template>
      </section>
    </Teleport>
  </span>
</template>

<style scoped>
.perm-mode-picker { display: inline-flex; max-width: 100%; }
.policy-trigger, .deploy-link, .policy-option { font: inherit; cursor: pointer; }
.policy-trigger { display: inline-flex; align-items: center; gap: 7px; padding: 5px 9px; min-height: 30px; border: 1px solid var(--border); border-radius: 7px; background: var(--bg-card); color: var(--text); font-size: var(--fs-xs); }
.policy-trigger svg { color: var(--accent); }
.chevron { width: 6px; height: 6px; border: solid var(--text-muted); border-width: 0 1px 1px 0; transform: translateY(-1px) rotate(45deg); }
.policy-panel { position: fixed; z-index: 1200; box-sizing: border-box; width: min(366px, calc(100vw - 24px)); padding: 14px; border: 1px solid var(--border); border-radius: 14px; background: var(--bg-card); box-shadow: var(--shadow-lift); color: var(--text); }
.policy-panel header { display: flex; align-items: center; gap: 9px; color: var(--accent); margin: 2px 2px 12px; }
.policy-panel h2 { font-size: var(--fs-base); margin: 0; color: var(--text); }
.readonly-rule { border-radius: 9px; background: var(--accent-soft); padding: 12px; }
.readonly-rule strong { font-size: var(--fs-sm); }
.policy-panel p, .option-desc { color: var(--text-muted); font-size: var(--fs-xs); line-height: 1.6; }
.readonly-rule p { margin: 4px 0 0; }
.deploy-link { display: flex; justify-content: space-between; width: 100%; padding: 12px 3px 2px; border: 0; background: transparent; color: var(--accent); font-size: var(--fs-sm); }
.policy-option { width: 100%; display: flex; gap: 10px; padding: 10px; border: 1px solid transparent; background: transparent; border-radius: 8px; text-align: left; color: var(--text); }
.policy-option:hover, .policy-trigger:hover { background: var(--bg-hover); }
.policy-option[aria-pressed=true] { background: var(--accent-soft); border-color: var(--accent-border); }
.choice { flex: none; margin-top: 3px; border: 1px solid var(--border-strong); border-radius: 50%; width: 13px; height: 13px; box-sizing: border-box; }
[aria-pressed=true] .choice { border: 4px solid var(--accent); }
.option-copy { flex: 1; }
.option-name { display: flex; justify-content: space-between; align-items: center; gap: 6px; font-size: var(--fs-sm); font-weight: 600; }
.option-title { display: inline-flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.approval-tag { padding: 1px 6px; border-radius: 999px; background: var(--accent-soft); border: 1px solid var(--accent-border); color: var(--accent); font-size: 11px; font-weight: 500; }
.option-name small { font-size: var(--fs-2xs); font-weight: 500; color: var(--success-text, var(--success)); }
.option-name small.caution { color: var(--warn-text); }
.option-name small.danger { color: var(--danger-text); font-weight: 600; }
.option-desc { display: block; margin-top: 4px; }
.team-locked-tip { margin: 8px 4px 0; padding: 8px 10px; border-radius: 8px; background: var(--bg-subtle); color: var(--text-muted); font-size: var(--fs-2xs); line-height: 1.5; }
.policy-panel .preference-close { display: none; }
</style>

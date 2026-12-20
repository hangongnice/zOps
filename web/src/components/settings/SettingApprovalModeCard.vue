<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import MdContent from '@/components/MdContent.vue'
import PanelState from '@/components/panel/PanelState.vue'
import type { useSettingsApprovalMode } from '@/composables/useSettingsApprovalMode'
import RIcon from '@/ridge/RIcon.vue'

const props = defineProps<{ approval: ReturnType<typeof useSettingsApprovalMode> }>()
const comparison: Record<string, { write: string; guard: string }> = {
  default: { write: '按部署授权执行常规变更', guard: '删除文件、关机等危险操作需确认' },
  plan: { write: '只查询并给出方案', guard: '拒绝所有写操作' },
  dontAsk: { write: '只执行规则预先放行的变更', guard: '其余写操作直接拒绝，不弹窗' },
  auto: { write: 'AI 评估风险和本轮授权', guard: '高风险直接拒绝，指定操作仍需确认' },
  fullAuto: { write: '跳过 AI 自审与人工确认，危险变更也直接执行', guard: '所有可变更主机须开启「文件版本」自动保护' },
}
const accessNote = computed(() => {
  const access = props.approval.fullAutoAccess
  if (!access || access.personalMode || access.allowed) return ''
  return access.pendingRequest ? '审批中' : '需管理员审批'
})

// 申请或撤回权限后还要重新读取权限，在此期间也保持原来的选中项。
const choosing = ref('')
const busy = computed(() => Boolean(choosing.value) || props.approval.modeSaving)
const saveState = computed(() => {
  if (!busy.value) return '当前账号 · 选择后自动保存'
  return choosing.value === 'fullAuto' || choosing.value === 'auto' ? '正在处理选择…' : '正在保存…'
})
async function choose(value: string) {
  if (busy.value) return
  choosing.value = value
  try {
    await props.approval.pickMyMode(value)
  } finally {
    choosing.value = ''
    await nextTick()
    if (document.activeElement === document.body) {
      document.getElementById('policy-' + props.approval.approvalMode)?.focus({ preventScroll: true })
    }
  }
}
</script>

<template>
  <section class="approval-panel" aria-labelledby="approval-title">
    <header>
      <h2 id="approval-title">会话默认审批模式</h2>
      <span v-if="approval.modes.length && !approval.myModesError" class="save-state" role="status">
        <RIcon :name="busy ? 'clock-3' : 'cloud-check'" :size="16" />
        {{ saveState }}
      </span>
    </header>
    <PanelState v-if="approval.myModesError" kind="error" title="读取审批模式失败" :message="approval.myModesError" @retry="approval.reloadMyMode" />
    <PanelState v-else-if="!approval.modes.length" kind="loading" title="正在读取审批模式…" />
    <template v-else>
      <p id="policy-scope" class="scope">排查会话只读。部署会话按所选模式处理变更，仍受主机权限和命令规则限制。</p>
      <fieldset class="mode-options" :disabled="busy" :aria-busy="busy" aria-describedby="policy-scope">
        <legend>选择默认审批模式</legend>
        <div class="columns" aria-hidden="true">
          <span>审批模式</span><span>风险等级</span><span>部署变更</span><span>确认与拦截</span>
        </div>
        <label v-for="m in approval.modes" :key="m.value" class="mode-option" :class="{ selected: approval.approvalMode === m.value }">
          <span class="choice">
            <input
              :id="'policy-' + m.value"
              :key="busy ? 'pending' : approval.modeRenderKey"
              type="radio"
              name="myApprovalMode"
              :value="m.value"
              :checked="approval.approvalMode === m.value"
              :aria-label="m.label"
              :aria-describedby="`policy-note-${m.value} policy-risk-${m.value} policy-write-${m.value} policy-rules-${m.value}`"
              @change="choose(m.value)"
            />
            <span class="choice-label">
              <b>{{ m.label }}</b>
              <span :id="'policy-note-' + m.value" class="note">
                <small v-if="m.recommended === 'true'">推荐</small>
                <small v-if="m.value === 'fullAuto' && accessNote" class="approval-needed">{{ accessNote }}</small>
              </span>
            </span>
          </span>
          <span :id="'policy-risk-' + m.value" class="risk" :data-risk="m.risk">
            {{ m.risk ? m.risk + '风险' : '风险未知' }}
          </span>
          <span :id="'policy-write-' + m.value" class="write">{{ comparison[m.value]?.write ?? '—' }}</span>
          <span :id="'policy-rules-' + m.value" class="boundary">{{ comparison[m.value]?.guard ?? m.desc }}</span>
        </label>
      </fieldset>
      <p v-if="approval.protection && !approval.protection.ready" class="team-note protection-error" role="alert">
        {{ approval.approvalMode === 'fullAuto' ? '已保存全自动偏好，未受保护的主机会拦截写入。' : '暂不能启用全自动。' }}
        {{ approval.protection.message }}
        <RouterLink v-if="approval.protection.hostId" :to="{ name: 'versions', query: { hostId: approval.protection.hostId, from: 'approval' } }">去配置自动备份</RouterLink>
        <button type="button" class="link-btn" :disabled="busy" @click="approval.reloadMyMode">重新检查</button>
      </p>
      <p v-if="approval.fullAutoAccess && !approval.fullAutoAccess.personalMode && !approval.fullAutoAccess.teamEnabled" class="team-note">
        <RIcon name="lock-keyhole" :size="16" />
        团队版默认关闭「全自动完全放行」。平台管理员在「用户权限」启用后，还需按账号审批。
      </p>
      <footer>
        <p class="safeguard">
          <RIcon name="shield-check" :size="17" />
          所有模式都遵守「永不执行」规则，并拦截极端毁盘操作。
        </p>
        <details v-if="approval.currentMode" class="policy-notes">
          <summary>当前模式说明 · {{ approval.currentMode.label }} <RIcon name="chevron-down" :size="16" /></summary>
          <MdContent :text="approval.currentMode.desc" :interactive="false" />
        </details>
      </footer>
    </template>
  </section>
</template>

<style scoped>
.approval-panel {
  --pad: clamp(16px, 1.6vw, 24px);
  container: policy / inline-size;
  min-width: 0;
  padding: var(--pad);
  color: var(--text);
  background: var(--bg-card);
  border: 1px solid var(--border);
  border-radius: 16px;
  box-shadow: var(--rz-shadow);
  font-size: 14px;
  line-height: 1.55;
  overflow-wrap: anywhere;
}
header, .save-state, .choice, .choice-label, .policy-notes summary {
  display: flex;
  align-items: center;
  gap: 6px;
}
header { justify-content: space-between; flex-wrap: wrap; gap: 6px 16px; margin-bottom: 14px; }
h2, p { margin: 0; }
h2 { font-size: 18px; line-height: 1.45; }
.save-state, .scope, .columns, .safeguard, .team-note, .policy-notes { color: var(--text-muted); font-size: 13px; }
.scope { margin: -7px 0 20px; font-size: 14px; }
.mode-options {
  display: grid;
  gap: 6px;
  margin: 0;
  padding: 0;
  border: none;
  min-width: 0;
}
legend { position: absolute; clip-path: inset(50%); width: 1px; height: 1px; overflow: hidden; }
.columns, .mode-option {
  display: grid;
  grid-template-columns: minmax(154px, 1fr) 86px minmax(0, 1.12fr) minmax(0, 1.3fr);
  gap: 6px 16px;
  align-items: center;
  padding: 13px 16px;
  border: 1px solid transparent;
  border-radius: 12px;
}
.columns { font-weight: 500; padding-block: 8px; background: var(--bg-subtle); }
.mode-option {
  position: relative;
  isolation: isolate;
  min-height: 60px;
  border-color: var(--border-faint);
  cursor: pointer;
}
.mode-option::before {
  content: '';
  position: absolute;
  inset: 0;
  z-index: -1;
  border-radius: inherit;
  background: linear-gradient(115deg, var(--accent-soft), color-mix(in srgb, var(--accent-soft) 48%, var(--bg-card)));
  box-shadow: inset 0 1px 0 color-mix(in srgb, var(--bg-card) 90%, transparent);
  opacity: 0;
}
.mode-option.selected {
  border-color: color-mix(in srgb, var(--accent) 32%, var(--accent-border));
  box-shadow: 0 3px 10px color-mix(in srgb, var(--accent) 8%, transparent);
}
.mode-option.selected::before { opacity: 1; }
.mode-option.selected b { color: var(--accent); }
.mode-option:has(:focus-visible), .policy-notes summary:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.mode-options:disabled label { cursor: wait; }
.choice { gap: 10px; }
.choice input { flex: none; margin: 0; width: 17px; height: 17px; accent-color: var(--accent); cursor: inherit; }
.choice-label { flex-wrap: wrap; gap: 4px 8px; }
.choice b { font-size: 15px; }
.note:empty { display: none; }
.note small { display: block; color: var(--accent); font-size: 12px; }
.note .approval-needed { color: var(--warn-text); }
.risk {
  justify-self: start;
  padding: 2px 8px;
  border-radius: 7px;
  font-size: 12px;
  font-weight: 500;
  background: var(--bg-inset);
  color: var(--text-secondary);
}
.risk[data-risk="低"] { color: var(--success-text); background: var(--success-soft); }
.risk[data-risk="中"] { color: var(--warn-text); background: var(--warn-soft); }
.risk:is([data-risk="高"], [data-risk="极高"]) { color: var(--danger-text); background: var(--danger-soft); }
.boundary { color: var(--text-secondary); }
.team-note, .safeguard { display: flex; gap: 7px; align-items: flex-start; }
.team-note { margin-top: 12px; color: var(--warn-text); }
.team-note svg, .safeguard svg { flex: none; margin-top: 2px; }
footer { display: grid; gap: 6px; margin-top: 18px; padding-top: 14px; border-top: 1px solid var(--border); }
.policy-notes { min-width: 0; }
.policy-notes summary { width: fit-content; cursor: pointer; color: var(--accent); list-style: none; padding-block: 3px; }
.policy-notes summary::-webkit-details-marker { display: none; }
.policy-notes[open] summary { margin-bottom: 8px; }
.policy-notes[open] summary svg { transform: rotate(180deg); }
@media (hover: hover) {
  .mode-options:enabled .mode-option:not(.selected):hover { background-color: var(--bg-hover); border-color: var(--accent-border); }
  .policy-notes summary:hover { color: var(--accent-hover); }
}
[data-motion="comfort"] .mode-option {
  transition: background-color 170ms, border-color 180ms, box-shadow 180ms, transform 260ms var(--ease-return);
}
[data-motion="comfort"] .mode-option::before { transition: opacity 210ms var(--ui-ease); }
[data-motion="comfort"] .mode-options:enabled .mode-option:active { transform: scale(.995); transition-duration: 75ms; }
[data-motion="comfort"] .policy-notes summary svg { transition: transform 200ms var(--ui-ease); }
@container policy (max-width: 740px) {
  .columns { display: none; }
  .scope { margin: 0 0 14px; font-size: 13px; }
  .mode-options { gap: 9px; }
  .mode-option { grid-template-columns: minmax(0, 1fr) auto; padding: 13px; gap: 4px 8px; }
  .choice { align-items: flex-start; gap: 8px; }
  .choice input { margin-top: 3px; }
  .choice b { font-size: 14px; }
  .risk { align-self: start; }
  .write, .boundary { grid-column: 1 / -1; margin-inline-start: 25px; font-size: 13px; }
  .boundary { color: var(--text-muted); }
  footer { margin-top: 14px; }
}
.protection-error { flex-wrap:wrap; color:var(--warn); overflow-wrap:anywhere; }
.protection-error a { color:var(--accent); }
</style>

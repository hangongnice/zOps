<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'
import { useModalFocus } from '@/composables/useModalFocus'

const props = defineProps<{
  open: boolean
  title: string
  command: string
  callId?: string
  target?: string
  tool?: string

  guardReason: string

  warning?: string

  danger?: boolean
  risk?: string

  /** 请求已发出、等待后端确认：期间禁用按钮，避免重复提交 */
  busy?: boolean
}>()

const emit = defineEmits<{
  (e: 'approve'): void
  (e: 'reject', reason: string): void
  (e: 'dismiss'): void
}>()

const reason = ref('')
const dialog = ref<HTMLElement | null>(null)
const titleId = useId()
const reasonId = useId()
useModalFocus(() => props.open, dialog, dismiss)

const highRisk = computed(() => props.danger || props.risk === 'HIGH')
const remaining = ref(0)
let unlockAt = 0

// 切换到另一条审批、收到晚到的风险标记时重新计时。仍可立即拒绝或收起。
watch(
  () => [props.open, props.callId, props.command, props.target, highRisk.value] as const,
  ([open, callId, command, target], previous, cleanup) => {
    if (!open) return
    if (!previous?.[0] || previous[1] !== callId || previous[2] !== command || previous[3] !== target) reason.value = ''
    unlockAt = Date.now() + (highRisk.value ? 1500 : 300)
    let timer: number
    function tick() {
      remaining.value = Math.max(0, Math.ceil((unlockAt - Date.now()) / 100))
      if (remaining.value) timer = window.setTimeout(tick, 100)
    }
    tick()
    cleanup(() => window.clearTimeout(timer))
  }, { immediate: true }
)

function approve() {
  if (!props.open || props.busy || remaining.value || Date.now() < unlockAt) return
  emit('approve')
}

function reject() {
  if (props.busy) {
    return
  }
  emit('reject', reason.value.trim())
}

function dismiss() {
  if (props.busy) {
    return
  }
  emit('dismiss')
}

</script>

<template>
  <Teleport to="body">
    <div v-if="open" class="mask" @click.self="dismiss">
      <div ref="dialog" class="dialog" :class="{ danger: highRisk }" role="dialog" aria-modal="true" :aria-labelledby="titleId" tabindex="-1">
        <div class="dlg-head">
          <span class="badge">{{ risk === 'HIGH' ? 'AI 判定：高风险' : risk === 'MEDIUM' ? 'AI 判定：中风险' : risk === 'LOW' ? 'AI 判定：低风险' : '需要确认' }}</span>
          <h3 :id="titleId">{{ title }}</h3>
        </div>

        <div class="dlg-body">
          <div v-if="target" class="target"><strong>目标主机</strong> {{ target }}</div>
          <div class="lab">将要执行的命令<span v-if="tool"> · {{ tool }}</span></div>
          <pre class="cmd">{{ command }}</pre>

          <template v-if="guardReason">
            <div class="lab">被安全护栏拦截</div>
            <p class="guard">{{ guardReason }}</p>
          </template>

          <p v-if="warning" class="warn">{{ warning }}</p>

          <label class="lab" :for="reasonId">拒绝理由（可选）</label>
          <input
            :id="reasonId"
            v-model="reason"
            class="reason"
            type="text"
            maxlength="120"
            placeholder="例如：当前不宜重启服务 / 该变更会影响其他服务"
          />
          <p class="reason-hint">
            可说明拒绝原因，帮助后续诊断调整方案。
          </p>
        </div>

        <div class="dlg-foot">
          <button class="btn ghost" :disabled="busy" @click="dismiss">收起</button>
          <div class="spacer" />
          <button class="btn reject" :disabled="busy" @click="reject">
            {{ reason.trim() ? '拒绝并说明理由' : '拒绝' }}
          </button>
          <button class="btn approve" :disabled="busy" :aria-disabled="!!busy || remaining > 0" @click="approve">
            {{ busy ? '提交中…' : remaining ? '请核对 ' + (remaining / 10).toFixed(1) + 's' : '批准执行' }}
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.mask {
  position: fixed;
  inset: 0;
  background: rgba(16, 24, 40, 0.42);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 2000;
  /* 遮罩淡入（keyframes 在 theme.css） */
  animation: mask-fade-in var(--dur-base) var(--ease-out);
}

.dialog {
  width: 540px;
  max-width: 92vw;
  max-height: 88dvh;
  overscroll-behavior: contain;
  overflow-wrap: anywhere;
  overflow: auto;
  background: var(--bg-input);
  border-radius: var(--shell-radius);
  box-shadow: 0 24px 60px var(--el-mask-color);
  border-top: 3px solid var(--warn);
  /* 审批是安全关键交互：入场要「有分量」，落定不拖沓 */
  animation: dialog-in var(--dur-base) var(--ease-out) both;
}

@keyframes dialog-in {
  from {
    opacity: 0;
    transform: translateY(14px) scale(0.97);
  }
}

.dialog.danger {
  border-top-color: var(--danger);
}

.dlg-head {
  padding: 18px 20px 12px;
}

.badge {
  display: inline-block;
  background: var(--warn-soft);
  color: var(--warn-text);
  border-radius: 20px;
  padding: 2px 10px;
  font-size: var(--fs-xs);
  font-weight: 700;
  margin-bottom: 8px;
}

.danger .badge {
  background: var(--danger-soft);
  color: var(--danger-text);
}

.dlg-head h3 {
  margin: 0;
  font-size: 16px;
  color: var(--text);
  line-height: 1.5;
}

.dlg-body {
  padding: 0 20px 4px;
}

.lab {
  display: block;
  font-size: var(--fs-sm);
  font-weight: 700;
  letter-spacing: 0.6px;
  color: var(--text-faint);
  margin: 14px 0 7px;
}

.cmd {
  margin: 0;
  background: var(--term-bg);
  color: var(--term-key);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  border-radius: 8px;
  padding: 11px 13px;
  white-space: pre-wrap;
  word-break: break-all;
  line-height: 1.6;
}

.guard {
  margin: 0;
  background: var(--warn-soft);
  border: 1px solid var(--warn-border);
  border-radius: 8px;
  padding: 9px 12px;
  font-size: var(--fs-xs);
  color: var(--warn-text);
  line-height: 1.65;
}

.warn {
  margin: 12px 0 0;
  font-size: var(--fs-xs);
  color: var(--warn-text);
  line-height: 1.65;
}

.reason {
  width: 100%;
  border: 1px solid var(--border-strong);
  border-radius: 8px;
  padding: 9px 12px;
  font-size: var(--fs-sm);
  font-family: inherit;
  color: var(--text);
  background: var(--bg-input);
  outline: none;
  box-sizing: border-box;
  transition: border-color var(--dur-fast) var(--ease-out);
}

.reason:focus {
  border-color: var(--accent);
}

.reason-hint {
  margin: 7px 0 0;
  font-size: var(--fs-sm);
  color: var(--text-faint);
  line-height: 1.6;
}

.dlg-foot {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 16px 20px 18px;
}

.spacer {
  flex: 1;
}

.btn {
  border-radius: 9px;
  padding: 9px 17px;
  font-size: var(--fs-sm);
  font-weight: 600;
  cursor: pointer;
  font-family: inherit;
  border: 1px solid transparent;
  transition: background-color var(--dur-fast) var(--ease-out),
    border-color var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out),
    transform var(--dur-fast) var(--ease-out);
}

.btn:active {
  transform: scale(0.97);
}

.btn.ghost {
  background: transparent;
  border-color: var(--border-strong);
  color: var(--text-muted);
}

.btn.ghost:hover {
  background: var(--bg-hover);
}

.btn.reject {
  background: var(--bg-input);
  border-color: var(--danger-border);
  color: var(--danger-text);
}

.btn.reject:hover {
  background: var(--danger-soft);
}

.btn.approve {
  /* 解锁时前景和底色同时切换，避免深色模式在中间帧失去对比度。 */
  transition-property: transform, border-color;
  background: var(--inverse-bg);
  color: var(--inverse-fg);
}

.danger .btn.approve {
  background: var(--danger);
  color: var(--on-danger);
}
.target { margin-bottom:12px; padding:10px 12px; border-radius:8px; background:var(--bg-subtle); }
.target strong { margin-right:8px; }
.btn.approve { min-width: 116px; font-variant-numeric:tabular-nums; }
.btn.approve[aria-disabled=true] { background:var(--bg-subtle); color:var(--text-secondary); border-color:var(--border-strong); cursor:wait; }
.dlg-foot { flex-wrap:wrap; }
@media (max-width:480px) {
  .dlg-foot { padding:12px; gap:6px; }
  .dlg-foot .btn { padding:9px; }
  .dlg-foot .btn.approve { flex:1 0 100%; }
}
</style>

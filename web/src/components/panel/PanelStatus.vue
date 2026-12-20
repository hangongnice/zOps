<script setup lang="ts">
/**
 * 状态标签。
 *
 * <p>胶囊圆角 + 浅色底 + 同色细边 + 同色文字，不带前置圆点。
 * 后端各模块的状态词并不统一（docker 的 running/exited、libvirt 的 shut off、
 * 任务的 启用/停用、主机的 online/offline），映射统一收在 `statusText.ts` 一张总表，
 * 这里只负责渲染，避免同一种状态在不同页面出现三种颜色。
 *
 * <p>`clickable` 打开后标签本身可点（用于「点状态直接起停」的行内操作）。
 */
import { computed } from 'vue'
import { resolveStatus } from './statusText'

const props = withDefaults(
  defineProps<{
    status: string
    /** 自定义文案（默认按状态词给中文） */
    label?: string
    /** 用小一号字号（表格里默认是这个尺寸） */
    small?: boolean
    /** 可点击（行内操作） */
    clickable?: boolean
    /** 是否在文字前加一个同色圆点 */
    dot?: boolean
  }>(),
  { small: true, clickable: false, dot: false },
)

const emit = defineEmits<{ (e: 'click'): void }>()

const resolved = computed(() => resolveStatus(props.status))

const text = computed(() => props.label || resolved.value.text)
const tone = computed(() => resolved.value.tone)

function onClick() {
  if (props.clickable) emit('click')
}
</script>

<template>
  <component
    :is="clickable ? 'button' : 'span'"
    :type="clickable ? 'button' : undefined"
    class="p-status"
    :class="[`tone-${tone}`, { 'is-small': small, 'is-clickable': clickable }]"
    @click="onClick"
  >
    <span v-if="dot" class="p-status-dot" aria-hidden="true" />
    {{ text }}
  </component>
</template>

<style scoped>
.p-status {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 24px;
  padding: 0 9px;
  border: 1px solid transparent;
  border-radius: 999px;
  background: transparent;
  color: var(--text-muted);
  font-family: inherit;
  font-size: 13px;
  line-height: 1;
  white-space: nowrap;
  vertical-align: middle;
  transition:
    background-color var(--dur-fast) var(--ease-out),
    border-color var(--dur-fast) var(--ease-out),
    color var(--dur-fast) var(--ease-out),
    transform 120ms var(--ease-out);
}

.p-status.is-small {
  height: 22px;
  padding: 0 8px;
  font-size: 12px;
}

.p-status.is-clickable {
  cursor: pointer;
}

.p-status.is-clickable:hover {
  border-color: currentColor;
}

.p-status.is-clickable:active {
  transform: scale(0.96);
}

.p-status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
  flex: none;
}

/*
 * 浅底 + 细边 + 本色文字。底色用对应语义色的 soft，边框用 border，
 * 文字直接用语义色 —— 三者同色相，保证「一眼能分出轻重」又不刺眼。
 */
.tone-success {
  background: var(--success-soft);
  border-color: var(--success-border);
  color: var(--success-text, var(--success));
}

.tone-danger {
  background: var(--danger-soft);
  border-color: var(--danger-border);
  color: var(--danger-text, var(--danger));
}

.tone-warning {
  background: var(--warn-soft);
  border-color: var(--warn-border);
  color: var(--warn-text, var(--warn));
}

.tone-info {
  background: var(--bg-inset);
  border-color: var(--card-border);
  color: var(--text-muted);
}

.tone-neutral {
  background: var(--bg-inset);
  border-color: var(--card-border);
  color: var(--text-muted);
}
</style>

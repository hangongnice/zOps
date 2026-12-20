<script setup lang="ts">
import '@/styles/pages/panel.css'
/**
 * 页面内的状态占位：加载中 / 出错 / 没有数据 / 没有主机。
 *
 * <p>这几个分支原来在每个页面里各写一段 `<div class="state">…` + 重试按钮，
 * 文案与留白全靠抄。收成一个组件后，页面只声明"现在是哪种状态"。
 *
 * <p>状态类型：
 *   - `loading`  加载指示器 + 一句在做什么
 *   - `error`    红色，带重试按钮（`retry` 事件）
 *   - `empty`    走全站统一的 `EmptyState`
 *   - `blocked`  需要处理的实际阻碍，可带修复步骤
 *   - `info`     常规说明，如功能未开启
 */
import RIcon from '@/ridge/RIcon.vue'
import EmptyState from '@/components/EmptyState.vue'

import { useDelayedLoading } from '@/composables/useDelayedLoading'

const props = withDefaults(
  defineProps<{
    kind: 'loading' | 'error' | 'empty' | 'blocked' | 'info'
    title?: string
    icon?: string
    message?: string
    sub?: string
    /** blocked 时的修复步骤，一行一条 */
    tips?: string[]
    retryText?: string
    targetHost?: number | string | null
  }>(),
  { retryText: '重试' },
)

const showLoading = useDelayedLoading(() => props.kind === 'loading')

defineEmits<{ (e: 'retry'): void }>()
</script>

<template>
  <div v-if="kind === 'empty'" class="p-state p-state--empty">
    <EmptyState :icon="icon" :title="title" :sub="message ?? sub ?? ''">
      <slot />
    </EmptyState>
  </div>

  <div v-else-if="kind === 'loading'" class="p-state p-state--loading" :style="{ visibility: showLoading ? undefined : 'hidden' }" role="status">
    <div class="p-state-loading-head">
      <span class="state-beats" aria-hidden="true"><i/><i/><i/></span>
      <span>{{ title || message || '正在加载…' }}</span>
    </div>
    <div class="p-skeleton-lines" aria-hidden="true">
      <div class="p-skeleton-bar p-skeleton-bar--wide" />
      <div class="p-skeleton-bar p-skeleton-bar--mid" />
      <div class="p-skeleton-bar p-skeleton-bar--short" />
    </div>
  </div>

  <div v-else-if="kind === 'error'" class="p-state p-state--error" role="alert">
    <span class="state-glyph"><RIcon name="circle-alert" :size="23"/></span>
    <div class="p-state-main">
      <strong>{{ title || '加载失败' }}</strong>
      <p v-if="message">{{ message }}</p>
      <RouterLink v-if="targetHost && Number(targetHost)>0" class="rz-state-target" :to="{name:'host-detail',params:{id:String(targetHost)}}">
        <RIcon name="server" :size="15"/>查看主机详情<RIcon name="arrow-right" :size="14"/>
      </RouterLink>
    </div>
    <button type="button" class="sk-btn sk-btn-ghost" @click="$emit('retry')"><RIcon name="refresh-cw" :size="15"/>{{ retryText }}</button>
  </div>

  <div v-else class="p-state" :class="kind === 'info' ? 'p-state--info' : 'p-state--blocked'">
    <span class="state-glyph"><RIcon :name="kind==='info'?'info':'circle-alert'" :size="23"/></span>
    <div class="p-state-main">
      <strong>{{ title || '当前条件下不可用' }}</strong>
      <p v-if="message">{{ message }}</p>
      <ul v-if="tips?.length" class="p-state-tips">
        <li v-for="(t, i) in tips" :key="i">{{ t }}</li>
      </ul>
    </div>
    <slot />
  </div>
</template>

<style scoped>
.p-state {
  box-sizing: border-box;
  border-radius: 6px;
}

.p-state--empty {
  padding: 0;
}

.p-state--loading {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 24px 22px;
  border: 1px solid var(--card-border);
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
  color: var(--text-muted);
  font-size: 14px;
}

.p-state-loading-head {
  display: flex;
  align-items: center;
  gap: 10px;
}

.p-skeleton-lines {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.p-skeleton-bar {
  height: 12px;
  border-radius: 6px;
  background: linear-gradient(
    90deg,
    var(--bg-inset) 0%,
    var(--card-border) 48%,
    var(--bg-inset) 92%
  );
  background-size: 220% 100%;
  opacity: 0.72;
  animation: p-skeleton-shimmer 1.5s var(--ease-in-out, ease-in-out) infinite;
}

.p-skeleton-bar--wide { width: 92%; }
.p-skeleton-bar--mid { width: 70%; animation-delay: 120ms; }
.p-skeleton-bar--short { width: 46%; animation-delay: 240ms; }

@keyframes p-skeleton-shimmer {
  0% { background-position: 100% 0; }
  100% { background-position: -100% 0; }
}

.p-state-spin {
  width: 16px;
  height: 16px;
  border: 2px solid var(--border-strong);
  border-top-color: var(--accent);
  border-radius: 50%;
  animation: p-state-rotate 0.8s linear infinite;
  flex: none;
}

@keyframes p-state-rotate {
  to { transform: rotate(360deg); }
}

.p-state--error,
.p-state--info,
.p-state--blocked {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 20px;
  font-size: 14px;
}

.p-state--error {
  border: 1px solid var(--danger-border);
  background: var(--danger-soft);
  color: var(--danger-text, var(--danger));
}

.p-state--info {
  border: 1px solid var(--card-border);
  background: color-mix(in srgb, var(--bg-card) 58%, var(--accent-soft));
  color: var(--text-muted);
}

.p-state--blocked {
  border: 1px solid var(--warn-border);
  background: var(--warn-soft);
  color: var(--warn-text, var(--warn));
}

.p-state-main {
  min-width: 0;
}

.p-state-main strong {
  font-weight: 600;
}

.p-state-main p {
  margin: 6px 0 0;
  font-size: 13px;
  line-height: 1.65;
  overflow-wrap: anywhere;
}

.p-state-tips {
  margin: 8px 0 0;
  padding-left: 18px;
  font-size: 13px;
  line-height: 1.75;
}

.p-state--info .sk-btn,
.p-state--error .sk-btn,
.p-state--blocked .sk-btn {
  flex: none;
}
</style>

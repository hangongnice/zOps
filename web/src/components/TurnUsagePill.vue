<script setup lang="ts">
import { computed, ref } from 'vue'
import type { UsageStat } from '@/api/agent'
import { formatCacheHitPercent, formatExactTokens, formatTokens } from '@/utils/tokens'
import { panelStyleOf, useAnchoredDialog } from '@/composables/useAnchoredDialog'

const props = defineProps<{ usage: UsageStat }>()

const rootRef = ref<HTMLElement | null>(null)
const panelRef = ref<HTMLElement | null>(null)

const { open, toggle, position } = useAnchoredDialog(rootRef, panelRef)
const panelStyle = computed(() => panelStyleOf(position))

const hasUsage = computed(
  () => props.usage.promptTokens > 0 || props.usage.completionTokens > 0
)

const cachedTokens = computed(() => {
  if (props.usage.cachedTokens === undefined) return null
  return props.usage.cachedTokens
})

const reasoningTokens = computed(() => {
  if (props.usage.reasoningTokens === undefined) return null
  return props.usage.reasoningTokens
})

const cacheHit = computed(() =>
  cachedTokens.value === null
    ? null
    : formatCacheHitPercent(cachedTokens.value, props.usage.promptTokens)
)

const inputTokens = computed(() =>
  cachedTokens.value === null
    ? props.usage.promptTokens
    : props.usage.promptTokens - cachedTokens.value
)
</script>

<template>
  <span v-if="hasUsage" ref="rootRef" class="usage">
    <button
      type="button"
      class="pill"
      aria-haspopup="dialog"
      :aria-expanded="open"
      :aria-label="`本轮消耗 ${formatExactTokens(usage.totalTokens)} token`"
      title="本轮 token 用量 · 点开看明细"
      @click="toggle"
    >
      <svg class="icon" viewBox="0 0 16 16" width="13" height="13" aria-hidden="true">
        <ellipse cx="8" cy="4" rx="5.5" ry="2.2" />
        <path d="M2.5 4v8c0 1.2 2.46 2.2 5.5 2.2s5.5-1 5.5-2.2V4" />
        <path d="M2.5 8c0 1.2 2.46 2.2 5.5 2.2s5.5-1 5.5-2.2" />
      </svg>
      <span>消耗 {{ formatTokens(usage.totalTokens) }}</span>
    </button>

    <Teleport to="body">
      <div
        v-if="open"
        ref="panelRef"
        class="panel pop-in"
        role="dialog"
        aria-label="本轮 token 用量"
        :style="panelStyle"
      >
        <div class="head">
          <span class="head-label">本轮用量</span>
          <span class="head-value">{{ formatExactTokens(usage.totalTokens) }}</span>
        </div>

        <dl class="rows">
          <div v-if="usage.model" class="row">
            <dt>模型</dt>
            <dd>{{ usage.model }}</dd>
          </div>
          <div v-if="cacheHit !== null" class="row">
            <dt>缓存命中率</dt>
            <dd>{{ cacheHit }}%</dd>
          </div>
          <div class="row">
            <dt>输入</dt>
            <dd>{{ formatExactTokens(inputTokens) }}</dd>
          </div>
          <div v-if="cachedTokens !== null" class="row">
            <dt>缓存读取量</dt>
            <dd>{{ formatExactTokens(cachedTokens) }}</dd>
          </div>
          <div class="row">
            <dt>输出</dt>
            <dd>
              {{ formatExactTokens(usage.completionTokens) }}

              <span v-if="reasoningTokens !== null" class="reasoning">
                推理 {{ formatExactTokens(reasoningTokens) }}
              </span>
            </dd>
          </div>
        </dl>
      </div>
    </Teleport>
  </span>
</template>

<style scoped>
.usage {
  display: inline-flex;
  min-width: 0;
}

.pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 1px 8px;
  border: none;
  border-radius: var(--r-pill);
  background: transparent;
  color: var(--text-faint);
  font: inherit;
  font-size: var(--fs-xs);
  font-variant-numeric: tabular-nums;
  line-height: 20px;
  white-space: nowrap;
  cursor: pointer;
  transition: background var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

.pill:hover,
.pill[aria-expanded='true'] {
  background: var(--bg-hover);
  color: var(--text-muted);
}

.icon {
  flex: none;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.3;
  stroke-linecap: round;
}

.panel {
  position: fixed;
  z-index: 1100;
  box-sizing: border-box;
  width: min(300px, calc(100vw - 24px));
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: var(--r-lg);
  background: var(--bg-input);
  box-shadow: 0 8px 28px rgba(16, 24, 40, 0.1);
  font-size: var(--fs-xs);
  line-height: 20px;
  color: var(--text-muted);
  cursor: default;
}

.head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 8px;
  margin-bottom: 8px;
  border-bottom: 1px solid var(--border);
}

.head-label {
  font-weight: 600;
  color: var(--text);
}

.head-value {
  font-variant-numeric: tabular-nums;
  color: var(--text);
}

.rows {
  margin: 0;
}

.row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding: 2px 0;
}

.row dt {
  color: var(--text-muted);
  flex: none;
}

.row dd {
  margin: 0;
  min-width: 0;
  font-variant-numeric: tabular-nums;
  color: var(--text);
  text-align: right;

  overflow-wrap: anywhere;
}

.reasoning {
  margin-left: 6px;
  color: var(--text-faint);
}
</style>

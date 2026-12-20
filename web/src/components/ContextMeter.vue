<script setup lang="ts">
import { computed, ref } from 'vue'
import type { UsageStat } from '@/api/agent'
import { contextOccupancy, formatTokens } from '@/utils/tokens'
import { panelStyleOf, useAnchoredDialog } from '@/composables/useAnchoredDialog'

const props = defineProps<{ usage: UsageStat | null }>()


const rootRef = ref<HTMLElement | null>(null)
const panelRef = ref<HTMLElement | null>(null)

const { open, toggle, position } = useAnchoredDialog(rootRef, panelRef)
const panelStyle = computed(() => panelStyleOf(position))

const occupancy = computed(() =>
  props.usage ? contextOccupancy(props.usage.contextTokens, props.usage.contextWindow) : null
)

const breakdown = computed(() => {
  const u = props.usage
  if (!u) return null
  const rows = [
    { key: 'system', label: '系统提示词', value: u.systemTokens },
    { key: 'tools', label: '工具定义', value: u.toolsTokens },
    { key: 'messages', label: '会话消息', value: u.messageTokens },
  ]
  return { rows, total: rows.reduce((sum, r) => sum + r.value, 0) }
})

const segments = computed(() => {
  const occ = occupancy.value
  if (!occ) return []
  const bd = breakdown.value
  if (!bd || bd.total === 0) {
    return [{ key: 'total', width: occ.percent }]
  }
  return bd.rows
    .map((row) => ({ key: row.key, width: (occ.percent * row.value) / bd.total }))
    .filter((seg) => seg.width > 0)
})
</script>

<template>
  <span v-if="occupancy" ref="rootRef" class="ctx">
    <button
      type="button"
      class="pill"
      aria-haspopup="dialog"
      :aria-expanded="open"
      :aria-label="`上下文已用 ${occupancy.percent}%`"
      title="上下文占用 · 点开看构成"
      @click="toggle"
    >
      <span class="ctx-vessel" :class="{high:occupancy.percent>=80}" aria-hidden="true">
        <i :style="{transform:'scaleY('+Math.min(1, Math.max(0,occupancy.percent/100))+')'}"/>
      </span>
      <span class="pct">{{ occupancy.percent }}%</span>
    </button>

    <Teleport to="body">
      <div
        v-if="open"
        ref="panelRef"
        class="panel pop-in"
        role="dialog"
        aria-label="上下文占用"
        :style="panelStyle"
      >
        <div class="head">
          <span class="head-label">上下文已用</span>
          <span class="head-pct">{{ occupancy.percent }}%</span>
          <span class="head-figures">
            {{ formatTokens(occupancy.usedTokens) }} / {{ formatTokens(occupancy.contextWindow) }}
          </span>
        </div>

        <div class="bar">
          <div
            v-for="seg in segments"
            :key="seg.key"
            class="seg"
            :class="`seg-${seg.key}`"
            :style="{ width: `${seg.width}%` }"
          />
        </div>

        <dl v-if="breakdown && breakdown.total > 0" class="rows">
          <div v-for="row in breakdown.rows" :key="row.key" class="row">
            <dt>
              <span class="swatch" :class="`swatch-${row.key}`" aria-hidden="true" />
              {{ row.label }}
            </dt>

            <dd>~{{ formatTokens(row.value) }}</dd>
          </div>
        </dl>
        <p v-else class="hint">本轮暂无可拆分的构成数据。</p>
      </div>
    </Teleport>
  </span>
</template>

<style scoped>
.ctx {
  display: inline-flex;
  min-width: 0;
}

.pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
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

.ctx-vessel {display:block;position:relative;overflow:hidden;width:13px;height:18px;background:var(--bg-card);border:1.4px solid currentColor;border-radius:4px 4px 6px 6px;color:var(--accent)}
.ctx-vessel i {display:block;position:absolute;inset:1px;border-radius:3px;background:linear-gradient(140deg,var(--rz-blue),var(--rz-teal));transform-origin:bottom}
.ctx-vessel.high, .ctx-vessel.high + .pct{color:var(--rz-orange)}
.ctx-vessel.high i{background:var(--rz-orange)}
[data-motion=comfort] .ctx-vessel i{transition:transform .45s cubic-bezier(.2,.7,.3,1)}
.panel {
  position: fixed;
  z-index: 1100;
  box-sizing: border-box;
  width: min(272px, calc(100vw - 24px));
  padding: 12px;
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
  gap: 6px;
}

.head-label {
  color: var(--text-muted);
}

.head-pct {
  font-weight: 600;
  color: var(--text);
}

.head-figures {
  margin-left: auto;
  font-variant-numeric: tabular-nums;
  color: var(--text-muted);
}

.bar {
  display: flex;
  gap: 1px;
  margin: 10px 0 10px;
  height: 4px;
  border-radius: var(--r-pill);
  background: var(--bg-hover);
  overflow: hidden;
}

.seg {
  flex: none;
  min-width: 2px;
  height: 100%;
  background: var(--meter-system);
  transition: width var(--dur-slow) var(--ease-out);
}

.seg-total {
  background: var(--text-faint);
}

.seg-system {
  background: var(--meter-system);
}

.seg-tools {
  background: var(--meter-tools);
}

.seg-messages {
  background: var(--meter-messages);
}

.rows {
  margin: 0;
}

.row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 2px 0;
}

.row dt {
  display: inline-flex;
  align-items: center;
  color: var(--text-muted);
}

.row dd {
  margin: 0;
  font-variant-numeric: tabular-nums;
  color: var(--text);
}

.swatch {
  display: inline-block;
  margin-right: 6px;
  width: 8px;
  height: 8px;
  border-radius: 2px;
  flex: none;
}

.swatch-system {
  background: var(--meter-system);
}

.swatch-tools {
  background: var(--meter-tools);
}

.swatch-messages {
  background: var(--meter-messages);
}

.hint {
  margin: 0;
  color: var(--text-faint);
}
</style>

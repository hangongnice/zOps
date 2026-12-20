<script setup lang="ts">
import { computed } from 'vue'
import type { ContainerOverview } from '@/api/container'

const props = defineProps<{ snapshot: ContainerOverview; attention: number; mirrors: string; loading: boolean }>()
const emit = defineEmits<{
  navigate: [tab: 'containers' | 'compose' | 'images' | 'networks' | 'volumes' | 'setting']
  filter: [filter: '' | 'running' | 'attention']
  refresh: []
}>()
const resources = computed(() => [
  { tab: 'containers', name: '容器实例', count: props.snapshot.total, sub: `${props.snapshot.running} 运行中`, tone: 'accent' },
  { tab: 'compose', name: '编排项目', count: props.snapshot.composeList.length, sub: 'Compose 栈', tone: 'indigo' },
  { tab: 'images', name: '本地镜像', count: props.snapshot.images.length, sub: '镜像仓库', tone: 'teal' },
  { tab: 'networks', name: '容器网络', count: props.snapshot.networkList.length, sub: '虚拟网桥', tone: 'amber' },
  { tab: 'volumes', name: '存储卷', count: props.snapshot.volumeList.length, sub: '持久化卷', tone: 'slate' },
] as const)

const runningPercent = computed(() =>
  props.snapshot.total > 0 ? Math.min(100, Math.round((props.snapshot.running * 100) / props.snapshot.total)) : 0,
)
const ringCircumference = 2 * Math.PI * 38
const ringDash = computed(() => `${(ringCircumference * runningPercent.value) / 100} ${ringCircumference}`)

const labels: Record<string, string> = {
  images: '镜像',
  containers: '容器',
  'local volumes': '本地存储卷',
  'build cache': '构建缓存',
}
function bytes(value: string): number | null {
  const match = /^(\d+(?:\.\d+)?)\s*([kmgtpe]?)(i?)b(?:\s*\(\d+(?:\.\d+)?%\))?$/i.exec(value.trim())
  if (!match) return null
  const unit = ['', 'k', 'm', 'g', 't', 'p', 'e'].indexOf(match[2]!.toLowerCase())
  const n = Number(match[1]) * (match[3] ? 1024 : 1000) ** unit
  return Number.isFinite(n) ? n : null
}
function displaySize(value: string) {
  return !value?.trim() || /^(?:n\/a|--?)(?:\s|$)/i.test(value.trim()) ? '未知' : value
}
const disk = computed(() =>
  props.snapshot.disk.map(row => ({
    label: labels[row.type.trim().toLowerCase()] ?? row.type,
    size: displaySize(row.size),
    reclaimable: displaySize(row.reclaimable),
    usedBytes: bytes(row.size),
    freeBytes: bytes(row.reclaimable),
  })),
)
const largest = computed(() => Math.max(0, ...disk.value.map(d => d.usedBytes ?? 0)))
</script>

<template>
  <div class="engine-layout">
    <!-- 5 格资源总览卡片 -->
    <nav aria-label="Docker 资源入口" class="resource-strip">
      <button
        v-for="r in resources"
        :key="r.tab"
        type="button"
        class="resource-tile"
        :class="'tone-' + r.tone"
        @click="r.tab === 'containers' ? emit('filter', '') : emit('navigate', r.tab)"
      >
        <div class="tile-top">
          <span class="tile-name">{{ r.name }}</span>
          <span class="tile-arrow" aria-hidden="true">↗</span>
        </div>
        <strong class="tile-value">{{ r.count }}</strong>
        <span class="tile-sub">{{ r.sub }}</span>
      </button>
    </nav>

    <!-- 左侧：Docker 运行状态环形仪表盘 -->
    <section class="engine-panel activity">
      <header class="panel-head">
        <h2>Docker 运行概况</h2>
        <button type="button" class="link-btn" :disabled="loading" @click="emit('refresh')">刷新</button>
      </header>
      <div class="activity-main">
        <div class="ring-wrap" aria-hidden="true">
          <svg viewBox="0 0 92 92" class="ring-svg">
            <circle cx="46" cy="46" r="38" class="ring-track" />
            <circle
              cx="46"
              cy="46"
              r="38"
              class="ring-fill"
              :stroke-dasharray="ringDash"
              transform="rotate(-90 46 46)"
            />
          </svg>
          <div class="ring-center">
            <strong>{{ snapshot.running }}</strong>
            <span>/ {{ snapshot.total }}</span>
          </div>
        </div>
        <div class="activity-copy">
          <h3>{{ snapshot.hostName }}</h3>
          <div class="engine-badges">
            <span class="engine-chip is-live"><i aria-hidden="true" />运行正常</span>
            <span class="engine-chip">Docker {{ snapshot.dockerVersion || '版本未知' }}</span>
          </div>
          <div class="activity-links">
            <button type="button" @click="emit('filter', 'running')">运行中 <b>{{ snapshot.running }}</b></button>
            <button
              type="button"
              :class="{ attention: attention > 0 }"
              :disabled="attention === 0"
              @click="emit('filter', 'attention')"
            >
              需关注 <b>{{ attention }}</b>
            </button>
          </div>
        </div>
      </div>
      <div class="mirror">
        <div>
          <small>镜像加速源</small>
          <span>{{ mirrors }}</span>
        </div>
        <button type="button" class="link-btn" @click="emit('navigate', 'setting')">查看配置</button>
      </div>
    </section>

    <!-- 右侧：Docker 空间占用分析 -->
    <section class="engine-panel space">
      <header class="panel-head">
        <h2>空间使用分析</h2>
        <span v-if="disk.length" class="head-hint">按最大占用项对比</span>
      </header>
      <div v-if="disk.length" class="space-list">
        <div v-for="(row, index) in disk" :key="row.label + index" class="space-row">
          <div class="space-row-head">
            <strong>{{ row.label }}</strong>
            <div class="space-nums">
              <span class="space-used">{{ row.size }}</span>
              <span class="space-reclaim">可回收 {{ row.reclaimable }}</span>
            </div>
          </div>
          <div class="gauge" aria-hidden="true">
            <i
              v-if="row.usedBytes !== null && largest > 0"
              class="gauge-used"
              :style="{ width: (row.usedBytes / largest) * 100 + '%', minWidth: row.usedBytes > 0 ? '4px' : undefined }"
            >
              <em
                v-if="row.freeBytes !== null && row.usedBytes > 0"
                class="gauge-free"
                :style="{ width: Math.min(100, (row.freeBytes / row.usedBytes) * 100) + '%' }"
              />
            </i>
          </div>
        </div>
      </div>
      <p v-else class="space-empty">未能读取空间用量</p>
    </section>
  </div>
</template>

<style scoped>
.engine-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.35fr);
  gap: 12px;
  container-type: inline-size;
}

.resource-strip {
  grid-column: 1 / -1;
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
  overflow: hidden;
}

.resource-tile {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 16px 20px;
  border: 0;
  background: transparent;
  color: var(--text);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: background-color var(--dur-fast) var(--ease-out);
}

.resource-tile + .resource-tile {
  border-inline-start: 1px solid var(--border);
}

.resource-tile:hover {
  background: var(--bg-subtle);
}

.resource-tile:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -2px;
}

.tile-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.tile-name {
  font-size: var(--fs-xs);
  font-weight: var(--fw-medium);
  color: var(--text-muted);
}

.tile-arrow {
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  transition: transform var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

.resource-tile:hover .tile-arrow {
  color: var(--accent);
  transform: translate(2px, -2px);
}

.tile-value {
  font-size: 26px;
  font-weight: var(--fw-strong);
  font-variant-numeric: tabular-nums;
  line-height: 1.15;
  color: var(--text);
}

.resource-tile.tone-accent .tile-value {
  color: var(--accent);
}

.tile-sub {
  font-size: var(--fs-2xs);
  color: var(--text-faint);
}

.engine-panel {
  border: 1px solid var(--card-border);
  background: var(--bg-card);
  min-width: 0;
  padding: 18px 22px;
  border-radius: var(--r-md);
  box-shadow: var(--shadow-card);
  display: flex;
  flex-direction: column;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--border);
}

.panel-head h2 {
  margin: 0;
  font-size: var(--fs-base);
  font-weight: var(--fw-strong);
  color: var(--text);
}

.head-hint {
  font-size: var(--fs-2xs);
  color: var(--text-faint);
}

.activity-main {
  display: flex;
  align-items: center;
  gap: 22px;
  margin: 20px 0;
  flex-wrap: wrap;
}

.ring-wrap {
  position: relative;
  width: 88px;
  height: 88px;
  flex: none;
}

.ring-svg {
  width: 100%;
  height: 100%;
}

.ring-track {
  fill: none;
  stroke: var(--bg-inset);
  stroke-width: 7;
}

.ring-fill {
  fill: none;
  stroke: var(--accent);
  stroke-width: 7;
  stroke-linecap: round;
  transition: stroke-dasharray var(--dur-slow) var(--ease-out);
}

.ring-center {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: baseline;
  justify-content: center;
  gap: 2px;
  padding-top: 30px;
}

.ring-center strong {
  font-size: 22px;
  font-weight: var(--fw-strong);
  font-variant-numeric: tabular-nums;
  color: var(--text);
  line-height: 1;
}

.ring-center span {
  font-size: var(--fs-2xs);
  color: var(--text-faint);
  font-variant-numeric: tabular-nums;
}

.activity-copy {
  flex: 1;
  min-width: 160px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.activity-copy h3 {
  margin: 0;
  font-size: var(--fs-lg);
  font-weight: var(--fw-strong);
  color: var(--text);
}

.engine-badges {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
}

.engine-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-muted);
  font-size: var(--fs-xs);
}

.engine-chip.is-live {
  color: var(--success-text, var(--success));
  font-weight: var(--fw-medium);
}

.engine-chip.is-live i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--success);
}

.activity-links {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 2px;
}

.activity-links button {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  padding: 0 12px;
  border: 1px solid var(--border-strong);
  border-radius: var(--r-sm);
  background: var(--bg-card);
  color: var(--text);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
  transition: border-color var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out), background-color var(--dur-fast) var(--ease-out);
}

.activity-links button:hover:not(:disabled) {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}

.activity-links button:disabled {
  opacity: 0.5;
  cursor: default;
}

.activity-links button.attention {
  color: var(--warn-text, var(--warn));
  border-color: var(--warn-border);
  background: var(--warn-soft);
}

.mirror {
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px solid var(--border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.mirror > div {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.mirror small {
  font-size: var(--fs-2xs);
  color: var(--text-faint);
}

.mirror span {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  overflow-wrap: anywhere;
}

.space-list {
  display: flex;
  flex-direction: column;
  margin-top: 6px;
}

.space-row {
  display: flex;
  flex-direction: column;
  gap: 7px;
  padding-block: 12px;
}

.space-row + .space-row {
  border-top: 1px solid var(--border);
}

.space-row-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.space-row-head strong {
  font-size: var(--fs-sm);
  font-weight: var(--fw-medium);
  color: var(--text);
}

.space-nums {
  display: flex;
  align-items: baseline;
  gap: 10px;
  font-size: var(--fs-xs);
  font-variant-numeric: tabular-nums;
}

.space-used {
  font-weight: var(--fw-strong);
  color: var(--text);
}

.space-reclaim {
  color: var(--text-faint);
}

.gauge {
  height: 6px;
  border-radius: var(--r-pill);
  background: var(--bg-inset);
  overflow: hidden;
}

.gauge-used {
  height: 100%;
  border-radius: var(--r-pill);
  background: var(--accent);
  display: flex;
  justify-content: flex-end;
  transition: width var(--dur-base) var(--ease-out);
}

.gauge-free {
  height: 100%;
  background: color-mix(in srgb, var(--bg-card) 48%, transparent);
}

.space-empty {
  margin: 28px 0;
  color: var(--text-faint);
  font-size: var(--fs-sm);
  text-align: center;
}

@container (max-width: 820px) {
  .resource-strip {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .resource-tile:nth-child(4) {
    border-inline-start: 0;
  }
  .resource-tile:nth-child(n + 4) {
    border-top: 1px solid var(--border);
  }
  .engine-layout {
    grid-template-columns: minmax(0, 1fr);
  }
}

@container (max-width: 520px) {
  .resource-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .resource-tile:nth-child(odd) {
    border-inline-start: 0;
  }
  .resource-tile:nth-child(n + 3) {
    border-top: 1px solid var(--border);
  }
}


</style>

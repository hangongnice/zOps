<script setup lang="ts">
import I from './I.vue'
import { env } from '../lib/state'
import { toggleFavorite, unverified } from '../lib/hostPreferences'
import { percent, reachable, statusLabel, when } from '../lib/rules'
import type { HostSummary } from '../lib/models'

defineProps<{
  items: HostSummary | HostSummary[]
  dense: boolean
  pick: string
  snapshot: boolean
  favoriteIds: Set<string>
}>()
const emit = defineEmits<{ open: [host: HostSummary, action?: string] }>()
const metrics = ['cpu', 'mem', 'disk'] as const
</script>
<template>
  <div :class="Array.isArray(items) ? 'stack host-batch' : 'host-slot'">
  <article v-for="h in Array.isArray(items) ? items : [items]" :key="h.hostId" class="card host-card"
    :class="{ compact: !reachable(h) }"
    v-memo="[dense, h.name, h.address, h.status, h.stale, h.openAlerts, h.cpu, h.mem, h.disk,
      (!reachable(h) || snapshot) && h.collectedAt, snapshot, env(h),
      unverified.has(String(h.hostId)), favoriteIds.has(String(h.hostId))]">
    <button class="host-main" :disabled="snapshot" @click="emit('open', h)">
      <span class="between">
        <span v-if="!dense" class="iconbox" :class="{ muted: !reachable(h) || snapshot }"><I name="server" :n="19" /></span>
        <span class="grow">
          <strong dir="auto">{{ h.name }}</strong> <small class="env">{{ env(h) }}</small>
          <small class="block">{{ h.address }}</small>
        </span>
        <span class="host-state">
          <span :class="snapshot ? 'muted' : reachable(h) ? 'green' : h.status === 'offline' && !h.stale ? 'muted' : 'amber'">
            <i class="dot" /> {{ snapshot ? '快照' : unverified.has(String(h.hostId)) ? '待确认指纹' : statusLabel(h) }}
          </span>
          <span v-if="h.openAlerts" class="badge red">{{ h.openAlerts }} 告警</span>
        </span>
      </span>
      <span class="sp block" />
      <span v-if="reachable(h)" class="grid">
        <span v-for="(k, i) in metrics" :key="k" :class="(h[k] ?? 0) >= 90 ? 'red' : 'meter-' + k">
          <span class="between metric-value">
            <small>{{ ['CPU', '内存', '磁盘'][i] }}</small><b>{{ percent(h[k]) }}</b>
          </span>
          <span v-if="!dense" class="bars block"><i :style="{ width: Math.min(100, Math.max(0, h[k] ?? 0)) + '%' }" /></span>
        </span>
      </span>
      <span v-if="!reachable(h) || snapshot" class="sub">
        {{ h.collectedAt ? '最近采集 ' + when(h.collectedAt) : '暂无有效采样' }} ·
        {{ snapshot ? '当时' + statusLabel(h) : '当前指标不可用' }}
      </span>
    </button>
    <div v-if="!dense && !pick && !snapshot" class="host-actions">
      <button :aria-label="'终端 ' + h.name" :disabled="!reachable(h) || unverified.has(String(h.hostId))" @click="emit('open', h, 'terminal')">
        <I name="square-terminal" :n="16" />终端
      </button>
      <button :aria-label="'文件 ' + h.name" :disabled="!reachable(h) || unverified.has(String(h.hostId))" @click="emit('open', h, 'files')">
        <I name="folder-open" :n="16" />文件
      </button>
      <button :aria-label="'AI 排查 ' + h.name" :disabled="unverified.has(String(h.hostId))" @click="emit('open', h, 'ai')">
        <I name="sparkles" :n="16" />AI 排查
      </button>
      <button class="star" :aria-label="'收藏 ' + h.name" :aria-pressed="favoriteIds.has(String(h.hostId))"
        @click="toggleFavorite(String(h.hostId))">
        <I name="star" :n="18" />
      </button>
    </div>
  </article>
  </div>
</template>

<style scoped>
.host-slot { display: contents; }
.host-batch { contain: layout style; overflow-anchor: none; }
.host-batch[hidden], .host-batch:empty { display: none; }
.dense .host-batch { gap: 0; }
.card.host-card {
  padding: 0;
  overflow: hidden;
  contain: layout paint style;
  box-shadow: none;
  content-visibility: auto;
  contain-intrinsic-block-size: auto 156px;
}
.host-batch > .host-card:nth-child(-n+4), .host-slot > .host-card { content-visibility: visible; }
.host-card.compact { contain-intrinsic-block-size: auto 122px; }
.no-actions .host-card { contain-intrinsic-block-size: auto 111px; }
.no-actions .host-card.compact { contain-intrinsic-block-size: auto 77px; }
.host-main { width: 100%; padding: 13px 15px; }
.host-main:disabled { opacity: 1; }
.host-main .env { display:inline-block; max-width:100%; padding:1px 5px; border-radius:5px; background:var(--bg); overflow-wrap:anywhere; }
.host-main .sp { height: 9px; }
.host-main .metric-value { gap: 2px; }
.host-main .sub { display: block; margin-top: 4px; }
.host-state { display: grid; gap: 3px; justify-items: end; font-size: 12px; }
.host-actions { display: grid; grid-template-columns: 1fr 1fr 1.2fr 44px; margin: 0 12px; border-top: 1px solid var(--line); }
.host-actions button { display: flex; align-items: center; justify-content: center; color: var(--muted); gap: 5px; font-size: 13px; }
.host-actions button:nth-child(3) { color: var(--accent); }
.host-actions button { border-radius: 10px; }
.host-main .grow small.block { margin-top: 2px; font-variant-numeric: tabular-nums; }
.host-state > span:first-child { display: inline-flex; align-items: center; gap:5px; font-weight:600; }
.host-main .metric-value b { font-variant-numeric:tabular-nums; }
.host-main .grid > .red .metric-value b { color:var(--red); }
@media (max-width:360px) {
  .dense .metric-value { flex-wrap:wrap; }
  .host-main .metric-value b { font-size:13px; }
}
.host-actions button:active:not(:disabled), .host-main:active:not(:disabled) { background: var(--soft); }
/* 仅选中时绘制圆角底色，避免每行 SVG 在首帧生成裁剪蒙版。 */
.host-actions .star svg { overflow: visible; }
.host-actions .star[aria-pressed=true] svg {
  width: 32px;
  height: 32px;
  padding: 7px;
  border-radius: 10px;
  fill: currentColor;
  color: var(--amber);
  background: var(--sand);
}
.dense .host-card {
  border-radius: 0;
  box-shadow: none;
  contain-intrinsic-block-size: auto 86px;
}
.dense .host-card.compact { contain-intrinsic-block-size: auto 80px; }
.dense .host-batch .host-card:not(:first-child), .dense .host-item:not(.first) .host-card { border-top: 0; }
.dense .host-batch .host-card:first-child, .dense .host-item.first .host-card { border-top-left-radius: 16px; border-top-right-radius: 16px; }
.dense .host-batch .host-card:last-child, .dense .host-item.last .host-card { border-bottom-left-radius: 16px; border-bottom-right-radius: 16px; }
.dense .host-main { padding: 10px 13px; }
.dense .host-main .sp { height: 5px; }
.dense .host-main .sub { font-size: 12px; margin: 0; }
.dense strong { font-size: 15px; }
.dense .host-state { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; justify-content: flex-end; max-width: 46%; }
.dense .grid { font-size: 13px; gap: 16px; }
.dense .grid .between { justify-content: start; gap: 5px; }
.dense .grid b { font-weight: 600; }
.dense .grid > span:not(:first-child) { border-left: 1px solid var(--line); padding-left: 10px; }
@media (max-width: 360px) {
  .dense .grid { gap: 5px; }
  .dense .grid > span:not(:first-child) { padding-left: 5px; }
  .dense .host-main { padding-inline: 9px; }
}
@media (prefers-reduced-motion: no-preference) {
  .host-actions .star svg { transition: transform .14s ease-out; }
  .host-actions .star:active svg { transform: scale(.96); }
}
@media (max-width: 350px) {
  .host-main { padding: 12px; }
  .host-actions { margin: 0 6px; }
}
</style>

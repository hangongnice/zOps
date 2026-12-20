<script setup lang="ts">
import type { HostSummary } from '../../lib/models'
import { when, percent, reachable } from '../../lib/rules'
import I from '../I.vue'
defineProps<{ host?: HostSummary; label: string; multi?: boolean; loading: boolean }>()
defineEmits<{ refresh: []; open: [] }>()
const keys = ['cpu', 'mem', 'disk'] as const
</script>
<template>
  <section class="ai-section host-rings">
    <header>
      <h2>当前主机</h2>
      <button class="back" aria-label="刷新主机状态" :disabled="loading" @click="$emit('refresh')">
        <I name="refresh-cw" :n="16" />
      </button>
    </header>
    <button class="host-identity" @click="$emit('open')">
      <I name="server" /><span class="grow"
        ><strong>{{ label }}</strong
        ><small v-if="host" class="block">{{ host.address }}</small></span
      >
      <small v-if="host">{{
        host.stale
          ? '数据过期'
          : host.status === 'online'
            ? '在线'
            : host.status === 'offline'
              ? '离线'
              : '未知'
      }}</small
      ><I name="chevron-right" :n="16" />
    </button>
    <div class="gauges" v-if="host">
      <div v-for="(k, i) in keys" :key="k" :class="[k, { hot: reachable(host) && (host[k] ?? 0) >= 85 }]">
        <div class="gauge">
          <svg viewBox="0 0 68 68" aria-hidden="true" fill="none" stroke-width="5">
            <circle cx="34" cy="34" r="29" stroke="var(--ai-track)" />
            <circle
              v-if="reachable(host) && host[k] != null && host[k]! > 0"
              cx="34"
              cy="34"
              r="29"
              stroke="currentColor"
              stroke-linecap="round"
              pathLength="100"
              :stroke-dasharray="Math.min(100, host[k]!) + ' 100'"
              transform="rotate(-90 34 34)"
            /></svg
          ><strong>{{ reachable(host) ? percent(host[k]) : '—' }}</strong>
        </div>
        <span>{{ ['CPU', '内存', '磁盘'][i] }}</span>
      </div>
    </div>
    <p class="sub" v-if="host?.stale">最近采集 {{ when(host.collectedAt) }}</p>
    <p class="sub" v-if="multi">多机任务请分别查看各成员的状态。</p>
  </section>
</template>

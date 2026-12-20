<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{ ports: string; name: string }>()
const entries = computed(() => (props.ports || '').split(',').map(p => p.trim()).filter(Boolean))

interface Binding { label: string; scope: string; rank: number; family?: 'IPv4' | 'IPv6' }
function validPort(value: string) {
  if (!/^\d{1,5}(?:-\d{1,5})?$/.test(value)) return false
  const [first, last = first] = value.split('-').map(Number)
  return first! >= 1 && last! >= first! && last! <= 65535
}
function describe(raw: string): Binding {
  const unknown = { label: raw, scope: '原始值', rank: 2 }
  const match = /^(?:(.+)->)?([\d-]+)\/(tcp|udp|sctp)$/i.exec(raw)
  if (!match || !validPort(match[2]!)) return unknown
  const target = match[2] + '/' + match[3]!.toUpperCase()
  if (!match[1]) return { label: target, scope: '未发布', rank: 1 }
  const from = match[1], split = from.lastIndexOf(':'), port = from.slice(split + 1)
  if (!validPort(port)) return unknown
  const label = port + ' → ' + target
  if (split < 0) return { label, scope: '绑定地址未知', rank: 0 }
  const address = from.slice(0, split)
  let canonical: string
  if (address.includes(':')) {
    const literal = address.startsWith('[') && address.endsWith(']') ? address.slice(1, -1) : address
    if (!/^[0-9a-f:.]+$/i.test(literal)) return unknown
    try { canonical = new URL('http://[' + literal + ']').hostname } catch { return unknown }
  } else {
    const octets = address.split('.')
    if (octets.length !== 4 || !octets.every(s => /^\d{1,3}$/.test(s) && String(Number(s)) === s && Number(s) <= 255)) return unknown
    canonical = address
  }
  if (canonical === '0.0.0.0' || canonical === '[::]') {
    const family = canonical === '0.0.0.0' ? 'IPv4' : 'IPv6'
    return { label, scope: '全部 ' + family + ' 地址', rank: 0, family }
  }
  const loopback = canonical.startsWith('127.') || canonical === '[::1]'
  return { label, scope: loopback ? '本机 ' + canonical : canonical, rank: 0 }
}

const bindings = computed(() => {
  const groups = new Map<string, Binding>()
  for (const raw of entries.value) {
    const entry = describe(raw)
    const key = entry.family ? 'wildcard:' + entry.label : 'raw:' + raw
    const prev = groups.get(key)
    if (!prev) groups.set(key, entry)
    else if (entry.family && prev.family !== entry.family) prev.scope = '全部 IPv4 / IPv6 地址'
  }
  return [...groups.values()].sort((a, b) => a.rank - b.rank)
})
</script>

<template>
  <details v-if="bindings[0]" class="port-details">
    <summary :title="ports" :aria-label="name + ' 全部端口，' + bindings[0].label + '，' + bindings[0].scope + (bindings.length > 1 ? '，另有 ' + (bindings.length - 1) + ' 条映射' : '')">
      <code class="port-pill">{{ bindings[0].label }}</code>
      <span class="port-disclosure">
        <small class="port-scope">{{ bindings[0].scope }}</small>
        <b v-if="bindings.length > 1" class="port-more">+{{ bindings.length - 1 }}</b>
        <svg class="port-chevron" viewBox="0 0 16 16" width="12" height="12" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M4.5 6.5 8 10l3.5-3.5" />
        </svg>
      </span>
    </summary>
    <ul :aria-label="name + ' 原始端口映射'">
      <li v-for="(raw, i) in entries" :key="i"><code>{{ raw }}</code></li>
    </ul>
  </details>
  <span v-else class="port-empty">—</span>
</template>

<style scoped>
.port-details {
  min-width: 0;
  font-size: var(--fs-xs);
}

summary {
  display: inline-grid;
  max-width: 100%;
  grid-template-columns: minmax(0, 1fr);
  align-items: center;
  justify-items: start;
  gap: 2px;
  vertical-align: middle;
  list-style: none;
  cursor: pointer;
  color: var(--text);
  line-height: 1.5;
}

.port-disclosure {
  min-width: 0;
  max-width: 100%;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

summary::-webkit-details-marker {
  display: none;
}

summary::marker {
  display: none;
  content: '';
}

summary:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
  border-radius: var(--r-sm);
}

.port-pill {
  min-width: 0;
  font: 500 12px/1.55 var(--font-mono);
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
  white-space: normal;
  color: var(--text);
}

summary:hover .port-pill,
.port-details[open] .port-pill {
  color: var(--accent);
}

.port-scope {
  min-width: 0;
  overflow-wrap: anywhere;
  color: var(--text-muted);
  font-size: 12px;
  font-weight: 400;
}

.port-more {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 18px;
  padding: 0 6px;
  border-radius: var(--r-pill);
  background: var(--bg-subtle);
  border: 1px solid var(--border);
  color: var(--text-muted);
  font-size: var(--fs-3xs);
  font-weight: var(--fw-strong);
  font-variant-numeric: tabular-nums;
}

.port-chevron {
  color: var(--text-muted);
  flex: none;
  transition: transform var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

summary:hover .port-chevron {
  color: var(--accent);
}

.port-details[open] .port-chevron {
  transform: rotate(180deg);
  color: var(--accent);
}

.port-empty {
  color: var(--text-muted);
}

ul {
  margin: 6px 0 0;
  padding: 6px 10px;
  list-style: none;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
  max-height: 12rem;
  overflow: auto;
}

li {
  overflow-wrap: anywhere;
  line-height: 1.7;
}

li code {
  font-family: var(--font-mono);
  font-size: var(--fs-2xs);
  color: var(--text);
}


</style>

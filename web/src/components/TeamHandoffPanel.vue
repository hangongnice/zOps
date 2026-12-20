<script setup lang="ts">
import type { EntityId } from '@/utils/entityId'
import { ref, watch } from 'vue'
import { toErrorText } from '@/api/http'
import { listHandoffs, type HandoffItem } from '@/api/handoff'
import RIcon from '@/ridge/RIcon.vue'
import HandoffDetailDialog from './HandoffDetailDialog.vue'

const props = defineProps<{ teamId: EntityId | null }>()
const emit = defineEmits<{ pending: [count: number | null] }>()
const items = ref<HandoffItem[]>([])
const loading = ref(false)
const error = ref('')
const selected = ref<number | null>(null)
const open = ref(false)
let seq = 0
async function load() {
  const version = ++seq, teamId = props.teamId
  items.value = []; error.value = ''; emit('pending', null)
  loading.value = teamId != null
  if (teamId == null) return
  try {
    const resp = await listHandoffs(teamId)
    if (version !== seq || teamId !== props.teamId) return
    if (resp.code !== 0) { error.value = resp.message || '交接记录加载失败'; return }
    items.value = [...(resp.data || [])].sort((a,b) => Number(b.status === 'PENDING') - Number(a.status === 'PENDING'))
    emit('pending', items.value.filter(item => item.status === 'PENDING').length)
  } catch (e) { if (version === seq) error.value = toErrorText(e, '交接记录加载失败') }
  finally { if (version === seq) loading.value = false }
}
watch(() => props.teamId, () => { open.value = false; selected.value = null; void load() }, { immediate: true })
function show(id: number) { selected.value = id; open.value = true }
const status = (s: string) => ({ PENDING: '待接手', ACCEPTED: '已接手', REVIEWED: '已复核', CLOSED: '已关闭' } as Record<string, string>)[s] || s
function displayTime(value: string) {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '—' : date.toLocaleString('zh-CN', {
    month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit'
  })
}
</script>

<template>
  <section class="sk-card duty-section handoff-section">
    <header class="duty-heading">
      <h2>诊断交接 <span v-if="!loading && !error">{{ items.length }}</span></h2>
      <span v-if="items.length > 1" class="sort-note">待接手优先</span>
    </header>
    <div v-if="loading" class="duty-empty" role="status">正在读取交接记录…</div>
    <div v-else-if="error" role="alert" class="duty-empty">{{ error }} <el-button size="small" @click="load">重试</el-button></div>
    <p v-else-if="!items.length" class="duty-empty"><RIcon name="circle-check" />暂无交接记录</p>
    <div v-else class="handoff-list">
      <div class="handoff-line duty-labels" aria-hidden="true">
        <span>主机名称</span><span>发起人 / 接手人</span><span>发起时间</span><span>状态</span><span>操作</span>
      </div>
      <div v-for="item in items" :key="item.id" class="handoff-line duty-row">
        <b>{{ item.hostName }}</b>
        <span class="handoff-flow">{{ item.senderName }}<RIcon name="arrow-right" :size="14" />{{ item.recipientName }}</span>
        <time :datetime="item.createdAt">{{ displayTime(item.createdAt) }}</time>
        <span class="handoff-state" :data-status="item.status">{{ status(item.status) }}</span>
        <button type="button" class="duty-link" :aria-label="'查看 ' + item.hostName + ' 的交接记录'" @click="show(item.id)">查看</button>
      </div>
    </div>
    <HandoffDetailDialog v-model="open" :handoff-id="selected" @changed="load" />
  </section>
</template>

<style scoped>
.handoff-section { container: handoff / inline-size; }
.sort-note { font-size: 13px; color: var(--text-muted); }
.handoff-list { max-height: 310px; overflow: auto; }
.handoff-line {
  display: grid; grid-template-columns: 1fr 1.45fr 1fr 64px auto; align-items: center; gap: 12px;
  overflow-wrap: anywhere; font-variant-numeric: tabular-nums;
}
.handoff-line.duty-labels { position: sticky; top: 0; }
.handoff-flow .rz-i { margin: 0 6px; vertical-align: -2px; }
.handoff-state { width: fit-content; font-size: 12px; border-radius: 6px; padding: 3px 8px; background: var(--bg-subtle); }
[data-status="REVIEWED"] { color: var(--success); background: var(--success-soft); }
[data-status="PENDING"] { color: var(--warn); background: var(--warn-soft); }
[data-status="ACCEPTED"] { color: var(--accent); background: var(--accent-soft); }
@container handoff (max-width: 550px) {
  .handoff-line.duty-labels { display: none; }
  .handoff-line.duty-row { grid-template-columns: minmax(0,1fr) auto; gap: 6px; border-top: 1px solid var(--border-faint); }
  .handoff-state { grid-area: 1 / 2; }
  .handoff-line .duty-link { grid-column: 2; grid-row: 2 / 4; justify-self: end; }
}
</style>

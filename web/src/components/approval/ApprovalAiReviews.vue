<script setup lang="ts">
import { computed, ref } from 'vue'
import type { ApprovalAiReview } from '@/api/approval'
import RIcon from '@/ridge/RIcon.vue'

const props = defineProps<{ reviews: ApprovalAiReview[], error: string }>()
const reviewFilter = ref<'ALL' | 'AUTO_APPROVED' | 'ESCALATED'>('ALL')
const filters = [
  { value: 'ALL', label: '全部' },
  { value: 'AUTO_APPROVED', label: '自动放行' },
  { value: 'ESCALATED', label: '暂停或异常' },
] as const

const filteredReviews = computed(() => {
  if (reviewFilter.value === 'AUTO_APPROVED') {
    return props.reviews.filter((r) => r.actionTaken === 'AUTO_APPROVED')
  }
  if (reviewFilter.value === 'ESCALATED') {
    return props.reviews.filter((r) => r.actionTaken === 'ESCALATED_TO_LEADER' || r.actionTaken === 'FAILED')
  }
  return props.reviews
})

function fmtTime(iso?: string | null): string {
  if (!iso) return '—'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  return d.toLocaleString('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' })
}

function actionBadgeText(action: ApprovalAiReview['actionTaken']): string {
  if (action === 'AUTO_APPROVED') return '已自动放行'
  if (action === 'ESCALATED_TO_LEADER') return '转人工复核'
  if (action === 'FAILED') return '执行异常'
  return 'AI 预审建议'
}

function actionBadgeClass(action: ApprovalAiReview['actionTaken']): string {
  if (action === 'AUTO_APPROVED') return 'is-ok'
  if (action === 'ESCALATED_TO_LEADER' || action === 'FAILED') return 'is-warn'
  return 'is-info'
}

function triggerText(mode: string): string {
  if (mode === 'SCHEDULED') return '定时扫描'
  if (mode === 'BATCH_RUN') return '手动扫描'
  if (mode === 'MANUAL_AUTO_APPROVE') return 'AI 一键放行'
  return '单条 AI 评估'
}

function riskText(risk: string): string {
  if (risk === 'LOW') return '低风险'
  if (risk === 'HIGH') return '高危'
  if (risk === 'MEDIUM') return '中风险'
  return '待确认'
}
</script>

<template>
  <section class="sk-card review-log">
    <header>
      <h2><RIcon name="history" />审批记录<small v-if="!error && reviews.length">最近 {{ reviews.length }} 条</small></h2>
      <div v-if="!error && reviews.length" class="filters" role="group" aria-label="审批结果">
        <button v-for="item in filters" :key="item.value" :aria-pressed="reviewFilter === item.value"
          @click="reviewFilter = item.value">{{ item.label }}</button>
      </div>
    </header>
    <p v-if="error" class="empty" role="alert">{{ error }}</p>
    <p v-else-if="!reviews.length" class="empty"><RIcon name="file-clock" />暂无记录，完成扫描或单条评估后会显示在这里。</p>
    <p v-else-if="!filteredReviews.length" class="empty">
      最近 {{ reviews.length }} 条记录中没有匹配结果。
      <button @click="reviewFilter = 'ALL'">查看全部</button>
    </p>
    <article v-for="item in filteredReviews" v-else :key="item.id">
      <div class="entry">
        <span :class="actionBadgeClass(item.actionTaken)">{{ actionBadgeText(item.actionTaken) }}</span>
        <b>{{ item.targetType === 'VM_QUOTA' ? '虚拟机额度 #V' : '命令审批 #T' }}{{ item.targetId }}</b>
        <span>{{ riskText(item.aiRisk) }}</span>
        <span>{{ triggerText(item.triggerMode) }}</span>
        <time :datetime="item.createdAt">{{ fmtTime(item.createdAt) }}</time>
      </div>
      <p>{{ item.reason }}</p>
      <small v-if="item.matchedRule">匹配规则 · {{ item.matchedRule }}</small>
      <small v-if="item.suggestion">建议 · {{ item.suggestion }}</small>
    </article>
  </section>
</template>
<style scoped>
.review-log { padding: 0; overflow-wrap: anywhere; }
header, h2, .filters, .empty, .entry { display: flex; flex-wrap: wrap; align-items: center; gap: 9px; }
header { padding: 18px 24px; justify-content: space-between; }
h2 { font-weight: 630; font-size: 16px; margin: 0; }
h2 .rz-i, button { color: var(--accent); }
button { padding: 5px 10px; border: 0; font: inherit; background: none; cursor: pointer; border-radius: 6px; }
button:focus-visible { outline: 2px solid var(--accent); }
.filters { background: var(--bg-subtle); padding: 3px; gap: 2px; border-radius: 8px; }
.filters button { color: var(--text-muted); font-size: 13px; }
.filters button:hover, .filters button[aria-pressed=true] { color: var(--accent); }
.filters button[aria-pressed=true] { background: var(--bg-card); box-shadow: 0 1px 3px var(--border); font-weight: 600; }
.empty, .entry, small { color: var(--text-muted); font-size: 13px; font-weight: 400; }
.empty { justify-content: center; padding: 6px 16px 26px; margin: 0; }
.empty[role=alert] { color: var(--danger); }
article { border-top: 1px solid var(--border-faint); padding: 15px 24px; }
.entry { gap: 8px 16px; }
.entry b { color: var(--text); }
.entry span:first-child { border-radius: 6px; font-size: 12px; padding: 3px 8px; }
.is-info { color: var(--accent); background: var(--accent-soft); }
.is-ok { color: var(--success); background: var(--success-soft); }
.is-warn { color: var(--warn); background: var(--warn-soft); }
time { margin-left: auto; font-variant-numeric: tabular-nums; }
article p { margin: 8px 0 0; }
small { display: block; margin-top: 3px; }
@container automation (max-width: 560px) {
  header, article { padding: 16px; }
  .filters button { min-height: 38px; }
  time { margin-left: 0; }
}
</style>

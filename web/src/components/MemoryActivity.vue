<script setup lang="ts">
import { computed, ref } from 'vue'
import type { MemoryEvent, MemoryReview, UserMemoryItem } from '@/api/memory'
import MemoryEventList from './MemoryEventList.vue'
const props = defineProps<{ events: MemoryEvent[]; reviews: MemoryReview[]; preferences: UserMemoryItem[]; retrying: number | null }>()
defineEmits<{ select: [id: number]; create: []; retry: [id: number] }>()
const filters = [
  {title:'全部记录', actions:undefined},
  {title:'新增与修订', actions:['CREATED','REVISED','VERIFIED','ENABLED','DISABLED','BASELINE']},
  {title:'诊断与核对', actions:['REFERENCED','MATCHED','EXCLUDED','UNDETERMINED','REVIEWED']},
]
const filter = ref(0)
const matches = computed(() => props.events.filter(e => !filters[filter.value].actions || filters[filter.value].actions!.includes(e.action)).length)
const statusText: Record<string,string> = {
  PENDING:'复盘中', RECORDED:'经验已记录', NO_EVIDENCE:'缺少本轮可用回执', NO_LESSON:'未形成可复用经验',
  NO_SCOPE:'归属范围已变化', FAILED:'复盘失败', INTERRUPTED:'上次复盘中断',
}
</script>
<template>
  <div class="activity-layout">
    <section class="event-stream">
      <header class="stream-head">
        <h3>经验变更与引用</h3>
        <div v-if="events.length" class="filters" role="group" aria-label="按经验事件筛选">
          <button v-for="(f,i) in filters" :key="f.title" type="button" :aria-pressed="filter === i" @click="filter=i">{{ f.title }}</button>
        </div>
        <small v-if="events.length" class="stream-count">最近 {{ events.length }} 条</small>
      </header>
      <div class="stream-body">
        <template v-if="events.length">
          <MemoryEventList :events="events" :actions="filters[filter].actions" browse @select="$emit('select',$event)" />
          <p v-if="!matches" class="empty-note">当前记录中暂无此类事件</p>
        </template>
        <div v-else class="start">
          <p>尚无经验变更或引用记录。</p>
          <div class="start-actions">
            <button class="sk-btn sk-btn-primary" @click="$emit('create')">添加经验</button>
            <RouterLink class="link-btn" :to="{name:'diagnose',query:{new:'1',mode:'DIAGNOSE'}}">打开运维助手 ↗</RouterLink>
          </div>
        </div>
      </div>
    </section>
    <aside class="activity-aside">
      <section class="review-queue">
        <header class="aside-head"><h3>我的会话复盘</h3></header>
        <p v-if="!reviews.length" class="empty-note">尚无复盘回执。完成一次非巡检的运维对话后，这里会显示是否形成经验。</p>
        <div v-else class="aside-list">
          <article v-for="r in reviews" :key="r.id">
            <RouterLink :to="{name:'diagnose',query:{session:String(r.sessionId)}}">{{ r.title || '会话 ' + r.sessionId }}</RouterLink>
            <div class="review-meta">
              <time :datetime="r.at">{{ new Date(r.at).toLocaleString() }}</time>
              <span class="state" :class="{ positive:r.status === 'RECORDED', pending:r.retryable && r.status !== 'FAILED', failed:r.status === 'FAILED' }"><i aria-hidden="true" />{{ statusText[r.status] || r.status }}</span>
            </div>
            <button v-if="r.retryable" class="link-btn" :disabled="retrying != null" @click="$emit('retry',r.id)">重新复盘</button>
          </article>
        </div>
      </section>
      <section v-if="preferences.length" class="review-queue">
        <header class="aside-head"><h3>最近更新的环境与偏好</h3></header>
        <div class="aside-list">
          <article v-for="m in preferences" :key="m.id">
            <strong>{{ m.content }}</strong>
            <div class="review-meta">
              <time :datetime="m.updatedAt">{{ new Date(m.updatedAt).toLocaleString() }}</time>
              <span class="state" :class="{positive:m.enabled}"><i aria-hidden="true" />{{ m.enabled ? '已启用' : '已停用' }}</span>
            </div>
          </article>
        </div>
      </section>
    </aside>
  </div>
</template>
<style scoped>
.activity-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.65fr) minmax(300px, 1fr);
  align-items: stretch;
  gap: 12px;
  height: 100%;
  min-height: 0;
  color: var(--text);
  font-size: var(--fs-sm);
}

.event-stream,
.activity-aside {
  min-width: 0;
  min-height: 0;
}

.event-stream {
  display: flex;
  flex-direction: column;
}

.activity-aside {
  overflow-y: auto;
}

.event-stream,
.review-queue {
  border: 1px solid var(--card-border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
  overflow: hidden;
}

.stream-head,
.aside-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px 14px;
  padding: 12px 20px;
  border-bottom: 1px solid var(--border);
}

h3 {
  margin: 0;
  font-size: var(--fs-base);
  font-weight: var(--fw-strong);
  color: var(--text);
}

.stream-count {
  margin-inline-start: auto;
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  font-variant-numeric: tabular-nums;
}

.filters {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px;
  border: 1px solid var(--border);
  border-radius: var(--r-sm);
  background: var(--bg-subtle);
}

.filters button {
  height: 26px;
  padding: 0 10px;
  border: 0;
  border-radius: calc(var(--r-sm) - 2px);
  background: transparent;
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-2xs);
  font-weight: var(--fw-medium);
  cursor: pointer;
  transition: background-color var(--dur-fast) var(--ease-out), color var(--dur-fast) var(--ease-out);
}

.filters button:hover:not([aria-pressed='true']) {
  color: var(--text);
}

.filters button[aria-pressed='true'] {
  color: var(--accent);
  background: var(--bg-card);
  box-shadow: var(--shadow-card);
}

.stream-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 14px 20px;
}

.activity-aside {
  /* 用 flex 纵向流而不是 grid：grid 的 auto 行会把「最近更新的环境与偏好」
     压到比内容矮，多出来的部分被 overflow:hidden 裁掉且滚不到。
     flex + flex:none 让每张卡片按内容取高，超出时由 aside 自己滚。 */
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.activity-aside > .review-queue {
  flex: none;
}

.aside-list article {
  display: grid;
  gap: 6px;
  padding: 11px 20px;
  transition: background-color var(--dur-fast) var(--ease-out);
}

.aside-list article + article {
  border-top: 1px solid var(--border);
}

.aside-list article:hover {
  background: var(--bg-subtle);
}

.review-queue article a,
.review-queue article strong {
  font-size: var(--fs-sm);
  font-weight: var(--fw-medium);
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.review-queue article a {
  color: var(--accent);
  text-decoration: none;
}

.review-queue article a:hover {
  text-decoration: underline;
}

.review-meta,
.start-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 12px;
}

.review-meta {
  justify-content: space-between;
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  font-variant-numeric: tabular-nums;
}

.state {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--text-muted);
  font-weight: var(--fw-medium);
}

.state i {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--border-strong);
  flex: none;
}

.state.positive {
  color: var(--success-text, var(--success));
}

.state.positive i {
  background: var(--success);
}

.state.pending {
  color: var(--warn-text, var(--warn));
}

.state.pending i {
  background: var(--warn);
}

.state.failed {
  color: var(--danger-text, var(--danger));
}

.state.failed i {
  background: var(--danger);
}

.review-queue .link-btn {
  justify-self: start;
  margin-top: 2px;
}

.review-queue .link-btn:disabled {
  opacity: 0.55;
  cursor: wait;
}

.empty-note {
  margin: 0;
  padding: 20px;
  color: var(--text-muted);
  font-size: var(--fs-xs);
  line-height: 1.65;
}

.start {
  padding: 20px 8px;
}

.start p {
  margin: 0 0 12px;
  color: var(--text-muted);
  line-height: 1.65;
}

button:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

@container activity (max-width: 820px) {
  .activity-layout {
    grid-template-columns: minmax(0, 1fr);
  }
}


</style>

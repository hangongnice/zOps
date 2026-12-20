<script setup lang="ts">
import '@/styles/pages/panel.css'
/**
 * 分页条。
 *
 * <p>统一布局：左侧「共 N 条」，中间每页条数，右侧页码与跳页。
 * 默认只显示条数与页码（老页面行为不变）；传了 `sizes` / `showJump` 才出现
 * 每页条数与跳页框。
 */
import { computed, ref, watch } from 'vue'

const props = withDefaults(
  defineProps<{
    page: number
    pageSize: number
    total: number
    /** 页码按钮最多显示几个 */
    pagerCount?: number
    /** 可选的每页条数；传了才显示下拉 */
    sizes?: number[]
    /** 是否显示「前往 x 页」 */
    showJump?: boolean
    /** 没有数据时也显示分页条（列表页的空表也留着分页） */
    always?: boolean
  }>(),
  { pagerCount: 7, sizes: undefined, showJump: false, always: false },
)

const emit = defineEmits<{
  (e: 'update:page', v: number): void
  (e: 'update:pageSize', v: number): void
}>()

const pageCount = computed(() => Math.max(1, Math.ceil(props.total / props.pageSize)))

/** 返回页码数组，`null` 表示省略号。 */
const pages = computed<Array<number | null>>(() => {
  const count = pageCount.value
  const current = props.page + 1
  const max = Math.max(5, props.pagerCount)
  if (count <= max) return Array.from({ length: count }, (_, i) => i + 1)

  const half = Math.floor(max / 2)
  let start = Math.max(2, current - half)
  let end = Math.min(count - 1, start + max - 3)
  start = Math.max(2, end - (max - 3))

  const out: Array<number | null> = [1]
  if (start > 2) out.push(null)
  for (let i = start; i <= end; i++) out.push(i)
  if (end < count - 1) out.push(null)
  out.push(count)
  return out
})

function go(p: number) {
  const next = Math.min(Math.max(0, p), pageCount.value - 1)
  if (next !== props.page) emit('update:page', next)
}

function pickSize(e: Event) {
  const v = Number((e.target as HTMLSelectElement).value)
  if (Number.isFinite(v) && v > 0) emit('update:pageSize', v)
}

function gapAt(i: number) {
  const from = (pages.value[i-1] || 1) + 1
  const to = (pages.value[i+1] || pageCount.value) - 1
  const target = Math.floor((from+to)/2)
  return { target, label: '省略第 '+from+' 至 '+to+' 页，跳转至第 '+target+' 页' }
}

const jump = ref(props.page + 1)
watch(
  () => props.page,
  (p) => {
    jump.value = p + 1
  },
)

function goJump() {
  const n = Math.floor(Number(jump.value))
  if (!Number.isFinite(n) || n < 1) {
    jump.value = props.page + 1
    return
  }
  go(n - 1)
  jump.value = props.page + 1
}
</script>

<template>
  <div v-if="total > 0 || always" class="p-pager">
    <span class="p-pager-total">共 {{ total }} 条</span>

    <select v-if="sizes?.length" class="p-pager-size" :value="pageSize" @change="pickSize">
      <option v-for="s in sizes" :key="s" :value="s">{{ s }} 条/页</option>
    </select>

    <div class="p-pager-btns">
      <button type="button" class="p-pager-btn" :disabled="page <= 0" aria-label="上一页" @click="go(page - 1)">
        ‹
      </button>
      <template v-for="(p, i) in pages" :key="`${p ?? 'gap'}-${i}`">
        <button v-if="p === null" type="button" class="p-pager-gap" :title="gapAt(i).label" :aria-label="gapAt(i).label" @click="go(gapAt(i).target-1)">…</button>
        <button
          v-else
          type="button"
          class="p-pager-btn"
          :class="{ 'is-on': p === page + 1 }"
          :aria-current="p === page + 1 ? 'page' : undefined"
          @click="go(p - 1)"
        >{{ p }}</button>
      </template>
      <button
        type="button"
        class="p-pager-btn"
        :disabled="page >= pageCount - 1"
        aria-label="下一页"
        @click="go(page + 1)"
      >
        ›
      </button>
    </div>

    <span v-if="showJump" class="p-pager-jump">
      前往
      <input
        v-model="jump"
        class="p-pager-jump-input"
        type="number"
        min="1"
        :max="pageCount"
        aria-label="前往页码"
        @keydown.enter.prevent="goJump"
        @blur="goJump"
      >
      页
    </span>
  </div>
</template>

<style scoped>
.p-pager {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 16px;
  border-top: 1px solid var(--border);
  font-size: 14px;
  color: var(--text-muted);
}

.p-pager-total {
  margin-right: auto;
}

.p-pager-size {
  height: 32px;
  padding: 0 8px;
  border: 1px solid var(--border);
  border-radius: 4px;
  background: var(--bg-input);
  color: var(--text);
  font-family: inherit;
  font-size: 14px;
}

.p-pager-btns {
  display: flex;
  align-items: center;
  gap: 2px;
}

/* 页码是纯文字按钮，不画描边；当前页用主色字，不铺底色 */
.p-pager-btn {
  min-width: 32px;
  height: 32px;
  padding: 0 6px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--text-muted);
  font-family: inherit;
  font-size: 14px;
  line-height: 1;
  cursor: pointer;
  transition: color var(--dur-fast) var(--ease-out),
    background var(--dur-fast) var(--ease-out);
}

.p-pager-btn:hover:not(:disabled):not(.is-on) {
  color: var(--accent);
  background: var(--bg-hover);
}

.p-pager-btn.is-on {
  background: transparent;
  color: var(--accent);
  cursor: default;
}

.p-pager-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.p-pager-gap {
  padding: 0 2px;
  color: var(--text-faint);
}

.p-pager-jump {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.p-pager-jump-input {
  width: 52px;
  height: 32px;
  padding: 0 6px;
  border: 1px solid var(--border);
  border-radius: 4px;
  background: var(--bg-input);
  color: var(--text);
  font-family: inherit;
  font-size: 14px;
  text-align: center;
}
</style>

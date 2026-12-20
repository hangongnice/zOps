<script setup lang="ts">
/**
 * 系统日志：平台自身的运行日志。
 *
 * <p>一般日志页是「表格 + 分页」，这一页刻意做成终端：它是连续的时间流，
 * 表格的行高与分页只会把「刚才那三秒发生了什么」切碎。
 *
 * <p>没有「追踪」开关：日志是按需读取的，自动刷新会在你读一半时把内容换掉。
 * 需要看最新的就点刷新。
 */
import { computed, onMounted, ref } from 'vue'
import { toErrorText } from '@/api/http'
import { listAiopsLogFiles, readAiopsLog, type AiopsLogFile, type AiopsLogLine } from '@/api/panellog'
import { ElMessage } from '@/plugins/element-plus'
import PanelCard from '@/components/panel/PanelCard.vue'
import PanelSearch from '@/components/panel/PanelSearch.vue'
import PanelState from '@/components/panel/PanelState.vue'

const files = ref<AiopsLogFile[]>([])
const file = ref('')
const level = ref('')
const keyword = ref('')
const lines = ref<AiopsLogLine[]>([])
const total = ref(0)
const loading = ref(false)
const error = ref('')
const selected = ref<AiopsLogLine | null>(null)
const wrapLines = ref(false)

const errorCount = computed(() => lines.value.filter(l => ['ERROR', 'FATAL', 'CRITICAL'].includes((l.level || '').toUpperCase())).length)
const warnCount = computed(() => lines.value.filter(l => ['WARN', 'WARNING'].includes((l.level || '').toUpperCase())).length)

async function copyAll() {
  if (!lines.value.length) return
  try {
    await navigator.clipboard.writeText(lines.value.map(l => l.raw || `${l.time} ${l.level} ${l.logger} - ${l.message}`).join('\n'))
    ElMessage.success(`已复制 ${lines.value.length} 条日志`)
  } catch {
    ElMessage.error('复制失败，请检查浏览器剪贴板权限')
  }
}

const LEVLES = [
  { value: '', label: '全部级别' },
  { value: 'ERROR', label: '错误 Error' },
  { value: 'WARN', label: '警告 Warn' },
  { value: 'INFO', label: '信息 Info' },
  { value: 'DEBUG', label: '调试 Debug' },
]

/** 级别 → 行内颜色。CRITICAL 之类的自定义级别按「红色」处理。 */
function tone(level: string): string {
  const l = (level || '').toUpperCase()
  if (l === 'ERROR' || l === 'FATAL' || l === 'CRITICAL') return 'is-error'
  if (l === 'WARN' || l === 'WARNING') return 'is-warn'
  if (l === 'DEBUG' || l === 'TRACE') return 'is-debug'
  return ''
}

const hint = computed(() => {
  if (!files.value.length) return ''
  return `共 ${total.value} 条匹配，显示最近 ${lines.value.length} 条`
})

async function loadFiles() {
  try {
    const r = await listAiopsLogFiles()
    if (r.code === 0) {
      files.value = r.data || []
      if (!file.value && files.value.length) file.value = files.value[0].name
    }
  } catch {
    // 文件列表失败不阻塞主流程：直接用默认文件名试一次
  }
}

async function load() {
  loading.value = true
  error.value = ''
  try {
    const r = await readAiopsLog({
      file: file.value || undefined,
      keyword: keyword.value || undefined,
      level: level.value || undefined,
      limit: 500,
    })
    if (r.code === 0) {
      lines.value = r.data.items
      total.value = r.data.total
    } else {
      error.value = r.message || '读取系统日志失败'
      lines.value = []
    }
  } catch (e) {
    error.value = toErrorText(e, '读取系统日志失败')
    lines.value = []
  } finally {
    loading.value = false
  }
}

function apply() {
  void load()
}

function fmtSize(n: number): string {
  if (!n) return '0 B'
  if (n < 1024) return `${n} B`
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`
  return `${(n / 1024 / 1024).toFixed(1)} MB`
}

onMounted(async () => {
  await loadFiles()
  await load()
})
</script>

<template>
  <PanelCard title="系统日志" :hint="hint" tight>
    <template #actions>
      <el-select v-model="file" style="width: 220px" placeholder="日志文件" @change="apply">
        <el-option
          v-for="f in files" :key="f.name"
          :label="`${f.name}（${fmtSize(f.size)}）`" :value="f.name"
        />
      </el-select>
      <el-select v-model="level" style="width: 140px" @change="apply">
        <el-option v-for="l in LEVLES" :key="l.value" :label="l.label" :value="l.value" />
      </el-select>
      <PanelSearch v-model="keyword" placeholder="消息过滤" style="width: 220px" @search="apply" />
      <button class="sk-btn sk-btn-ghost" :disabled="loading" @click="apply">
        {{ loading ? '读取中…' : '刷新' }}
      </button>
    </template>

    <PanelState
      v-if="error"
      kind="error"
      title="读取系统日志失败"
      :message="error"
      @retry="load"
    />

    <PanelState
      v-else-if="!loading && !lines.length"
      kind="empty"
      title="无匹配的日志"
      sub="请调整级别或关键字后重试；该日志文件也可能尚无内容。"
    />

    <!-- 深色终端日志视图：头部状态条 + 行号 + 级别胶囊 -->
    <div v-else class="term-shell">
      <div class="term-toolbar">
        <div class="term-meta">
          <span class="term-file">{{ file || 'aiops.log' }}</span>
          <span class="term-stat">显示 {{ lines.length }} / {{ total }} 条</span>
          <span v-if="errorCount" class="term-pill is-error">ERROR {{ errorCount }}</span>
          <span v-if="warnCount" class="term-pill is-warn">WARN {{ warnCount }}</span>
        </div>
        <div class="term-tools">
          <button type="button" class="term-tool-btn" :class="{ on: wrapLines }" @click="wrapLines = !wrapLines">
            {{ wrapLines ? '已开启换行' : '自动换行' }}
          </button>
          <button type="button" class="term-tool-btn" :disabled="!lines.length" @click="copyAll">
            复制当前日志
          </button>
        </div>
      </div>
      <div class="term" :class="{ 'is-wrap': wrapLines }" role="log" aria-live="polite">
        <div
          v-for="(l, i) in lines"
          :key="i"
          class="term-row"
          :class="tone(l.level)"
          tabindex="0"
          @click="selected = l"
          @keydown.enter="selected = l"
        >
          <span class="t-idx" aria-hidden="true">{{ i + 1 }}</span>
          <span class="t-time">{{ l.time }}</span>
          <span class="t-level">{{ l.level }}</span>
          <span class="t-logger">{{ l.logger }}</span>
          <span class="t-msg">{{ l.message }}</span>
        </div>
      </div>
    </div>

    <el-dialog
      v-if="selected" v-model="selected"
      width="min(760px, 94vw)" append-to-body :title="`${selected.level} · ${selected.logger}`"
      @close="selected = null"
     align-center>
      <p class="d-label">时间</p>
      <p>{{ selected.time }} · 线程 {{ selected.thread }}</p>
      <p class="d-label">原文</p>
      <pre class="box">{{ selected.raw }}</pre>
    </el-dialog>
  </PanelCard>
</template>

<style scoped>
.term-shell {
  border: 1px solid var(--term-border);
  border-radius: var(--r-md);
  background: var(--term-bg);
  overflow: hidden;
  box-shadow: 0 4px 16px rgb(15 23 42 / 0.1);
}

.term-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
  padding: 9px 14px;
  background: var(--term-surface);
  border-bottom: 1px solid var(--term-border);
  font-size: 12px;
}

.term-meta,
.term-tools {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.term-file {
  font-family: var(--font-mono);
  font-weight: 600;
  color: var(--term-text);
}

.term-stat {
  color: var(--term-dim);
  font-variant-numeric: tabular-nums;
}

.term-pill {
  padding: 1px 7px;
  border-radius: 999px;
  font-family: var(--font-mono);
  font-size: 11px;
  font-weight: 600;
}

.term-pill.is-error {
  background: color-mix(in srgb, var(--term-err) 18%, transparent);
  color: var(--term-err);
}

.term-pill.is-warn {
  background: color-mix(in srgb, var(--term-warn) 18%, transparent);
  color: var(--term-warn);
}

.term-tool-btn {
  height: 26px;
  padding: 0 10px;
  border: 1px solid var(--term-control-border);
  border-radius: 5px;
  background: transparent;
  color: var(--term-text);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
  transition: border-color var(--dur-fast), background var(--dur-fast), color var(--dur-fast);
}

.term-tool-btn:hover:not(:disabled) {
  border-color: var(--term-accent);
  color: var(--term-accent);
}

.term-tool-btn.on {
  border-color: var(--term-accent);
  background: color-mix(in srgb, var(--term-accent) 16%, transparent);
  color: var(--term-key);
}

.term-tool-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.term {
  max-height: 60vh;
  overflow: auto;
  padding: 8px 0;
  background: var(--term-bg);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  line-height: 1.75;
}

.term-row {
  display: flex;
  align-items: baseline;
  gap: 10px;
  padding: 1px 14px;
  color: var(--term-text);
  white-space: nowrap;
  cursor: pointer;
}

.term.is-wrap .term-row {
  white-space: pre-wrap;
  word-break: break-word;
}

.term.is-wrap .t-msg {
  overflow: visible;
  text-overflow: clip;
}

.term-row:hover {
  background: rgba(255, 255, 255, 0.06);
}

.term-row:focus-visible {
  outline: 1px solid var(--accent);
  outline-offset: -1px;
}

.t-idx {
  flex: none;
  width: 34px;
  text-align: right;
  color: var(--term-faint);
  user-select: none;
  font-variant-numeric: tabular-nums;
}

.t-time {
  flex: none;
  color: var(--term-dim);
  font-variant-numeric: tabular-nums;
}

.t-level {
  flex: none;
  min-width: 48px;
  text-align: center;
  padding: 0 5px;
  border-radius: 4px;
  font-size: 11px;
  line-height: 1.5;
  font-weight: 600;
  background: color-mix(in srgb, var(--term-accent) 14%, transparent);
  color: var(--term-key);
}

.t-logger {
  flex: none;
  max-width: 210px;
  overflow: hidden;
  text-overflow: ellipsis;
  color: var(--term-key);
}

.t-msg {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
}

.term-row.is-error {
  background: rgba(248, 81, 73, 0.06);
}

.term-row.is-error .t-level {
  background: rgba(248, 81, 73, 0.2);
  color: var(--term-err);
}

.term-row.is-error .t-msg {
  color: var(--term-err);
}

.term-row.is-warn .t-level {
  background: rgba(210, 153, 34, 0.2);
  color: var(--term-warn);
}

.term-row.is-warn .t-msg {
  color: var(--term-warn);
}

.term-row.is-debug .t-level {
  background: rgba(139, 148, 158, 0.14);
  color: var(--term-dim);
}

.term-row.is-debug .t-msg {
  color: var(--term-dim);
}

.d-label {
  margin: 12px 0 4px;
  font-size: var(--fs-sm);
  color: var(--text-muted);
}

.box {
  margin: 0;
  padding: 12px;
  background: var(--bg-inset);
  border: 1px solid var(--border-faint);
  border-radius: var(--r-sm);
  font-size: var(--fs-xs);
  color: var(--text);
  white-space: pre-wrap;
  word-break: break-all;
  max-height: 60vh;
  overflow: auto;
}
</style>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { getScript, type ScriptItem } from '@/api/script'
import { toErrorText } from '@/api/http'
import { ElMessage } from '@/plugins/element-plus'
import RIcon from '@/ridge/RIcon.vue'

const props = defineProps<{ row: ScriptItem }>()
defineEmits<{ expand: [row: ScriptItem]; run: [row: ScriptItem]; ai: [row: ScriptItem] }>()
const detail = ref<ScriptItem | null>(null)
const error = ref('')
const retry = ref(0)

// 列表可能已经过期。切换行立即清空旧正文，只有当前这次读取可以更新预览。
watch([() => props.row, retry], async ([row], _, onCleanup) => {
  let active = true
  onCleanup(() => { active = false })
  detail.value = null
  error.value = ''
  try {
    const r = await getScript(row.id)
    if (r.code !== 0 || r.data?.id !== row.id) throw new Error(r.message || '脚本不可用')
    if (active) detail.value = r.data
  } catch (e) {
    if (active) error.value = toErrorText(e, '无法读取脚本')
  }
}, { immediate: true })

async function copy() {
  if (!detail.value) return
  try {
    await navigator.clipboard.writeText(detail.value.script)
    ElMessage.success('已复制脚本')
  } catch {
    ElMessage.warning('复制失败，请选中脚本内容手动复制')
  }
}
</script>

<template>
  <aside class="script-preview" aria-label="脚本预览">
    <header>
      <h2>脚本预览</h2>
      <button v-if="detail" aria-label="查看脚本全文" title="查看全文" @click="$emit('expand', detail)">
        <RIcon name="maximize-2" :size="16" />
      </button>
    </header>
    <div v-if="error" class="preview-message" role="alert">{{ error }}<button class="sk-btn" @click="retry++">重试</button></div>
    <div v-else-if="!detail" class="preview-message" role="status">正在读取脚本…</div>
    <div v-else class="preview-body">
      <div>
        <h3>{{ detail.name }}</h3>
        <p v-if="detail.description">{{ detail.description }}</p>
      </div>
      <div class="preview-code">
        <div class="code-tools">
          <RIcon name="terminal" :size="16" />Shell
          <button aria-label="复制脚本内容" title="复制" @click="copy"><RIcon name="copy" :size="15" /></button>
        </div>
        <pre :key="detail.id" tabindex="0" aria-label="脚本内容"><code>{{ detail.script }}</code></pre>
      </div>
      <dl>
        <div><dt>来源</dt><dd>{{ detail.isSystem ? '系统内置' : detail.teamId ? '团队共享' : '私有' }}</dd></div>
        <div><dt>分组</dt><dd>{{ detail.groupName || '未分组' }}</dd></div>
        <div><dt>创建时间</dt><dd>{{ detail.createdAt ? new Date(detail.createdAt).toLocaleString('zh-CN', { hour12: false }) : '—' }}</dd></div>
      </dl>
      <div class="preview-buttons">
        <button class="sk-btn" @click="$emit('ai', detail)"><RIcon name="sparkles" :size="16" />AI 脚本助手</button>
        <button class="sk-btn sk-btn-primary" @click="$emit('run', detail)"><RIcon name="play" :size="15" />执行脚本</button>
      </div>
    </div>
  </aside>
</template>

<style scoped>
.script-preview {
  position:sticky;top:16px;min-width:0;overflow:hidden;overflow-wrap:anywhere;
  background:var(--bg-card);border:1px solid var(--border);border-radius:16px;box-shadow:var(--rz-shadow);
}
header,.code-tools,.preview-buttons,dl div,button { display:flex;align-items:center;gap:8px }
header { height:67px;justify-content:space-between;padding:0 18px 0 22px;border-bottom:1px solid var(--border) }
h2,h3,p,dl,dd,pre { margin:0 }
h2,h3 { color:var(--text);font-size:16px;font-weight:620 }
h3 { font-size:19px;line-height:1.5 }
p { color:var(--text-muted);font-size:13px;margin-top:5px;line-height:1.6 }
header button,.code-tools button { justify-content:center;background:none;color:var(--text-muted);border:0;width:32px;height:32px;border-radius:8px;cursor:pointer }
header button:hover { background:var(--bg-hover);color:var(--accent) }
.preview-body,.preview-message { display:grid;grid-template-columns:minmax(0,1fr);gap:20px;padding:22px }
.preview-message { justify-items:start;font-size:14px;color:var(--text-muted) }
.preview-code { border-radius:11px;background:var(--term-bg);color:var(--term-text);overflow:hidden }
.code-tools { height:40px;padding:0 8px 0 15px;background:#ffffff08;border-bottom:1px solid #ffffff18;color:#bbcae2;font:500 12px var(--font-mono) }
.code-tools button { margin-left:auto;color:inherit }
.code-tools button:hover { color:white;background:#ffffff1f }
pre { min-height:82px;max-height:min(280px,35vh);padding:15px 16px;overflow:auto;white-space:pre-wrap;overflow-wrap:anywhere }
code { font:500 14px/1.7 var(--font-mono);color:#9ee9d2 }
dl { display:grid;gap:13px;font-size:13px }
dl div { align-items:baseline;justify-content:space-between }
dt { color:var(--text-muted);flex:none }
dd { color:var(--text);text-align:right;font-variant-numeric:tabular-nums }
.preview-buttons { border-top:1px solid var(--border);padding-top:18px;gap:10px }
.preview-buttons button { flex:1;justify-content:center;min-height:38px;white-space:nowrap }
</style>

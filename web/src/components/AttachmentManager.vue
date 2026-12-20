<script setup lang="ts">
import { workspacePath } from '@/utils/workspace'
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { listAttachments, deleteAttachment, retryAttachment, type AttachmentInfo } from '@/api/attachment'
import { formatBytes } from '@/composables/useChunkedUpload'
import { ElMessageBox } from '@/plugins/element-plus'
const emit = defineEmits<{ close: []; deleted: [id: number] }>()
const items = ref<AttachmentInfo[]>([]), page = ref(0), total = ref(0), used = ref(0), quota = ref(0)
const loading = ref(false), busy = ref(false), error = ref('')
let disposed = false, timer: ReturnType<typeof setTimeout> | undefined
const labels: Record<string, string> = { OK: 'AI 可读', STAGING: '等待恢复', PARSING: '等待或正在解析', FAILED: '解析失败', UNSUPPORTED: '仅保存原文件' }
async function load() {
  if (loading.value || disposed) return
  clearTimeout(timer)
  loading.value = true; error.value = ''
  try {
    const r = await listAttachments(page.value)
    if (r.code !== 0) throw new Error(r.message)
    if (disposed) return
    items.value = r.data.items; total.value = r.data.total; used.value = r.data.usedBytes; quota.value = r.data.quotaBytes
  } catch (e) { error.value = e instanceof Error ? e.message : '加载附件失败' }
  finally {
    loading.value = false
    if (!disposed && items.value.some(a => a.parseStatus === 'PARSING' || a.parseStatus === 'STAGING')) timer = setTimeout(load, 5000)
  }
}
async function remove(item: AttachmentInfo) {
  if (busy.value) return
  try { await ElMessageBox.confirm(`永久删除“${item.fileName}”？${item.bound ? '历史会话将无法再读取该附件。' : ''}`, '删除附件', { type: 'warning' }) }
  catch { return }
  busy.value = true
  try {
    const r = await deleteAttachment(item.id)
    if (r.code !== 0) throw new Error(r.message)
    emit('deleted', item.id)
    if (items.value.length === 1 && page.value > 0) page.value--
    await load()
  } catch (e) { error.value = e instanceof Error ? e.message : '删除失败' }
  finally { busy.value = false }
}
async function retry(item: AttachmentInfo) {
  busy.value = true
  try {
    const r = await retryAttachment(item.id)
    if (r.code !== 0) throw new Error(r.message)
    await load()
  } catch (e) { error.value = e instanceof Error ? e.message : '重试失败' }
  finally { busy.value = false }
}
async function turn(delta: number) { page.value += delta; await load() }
onMounted(load)
onBeforeUnmount(() => { disposed = true; clearTimeout(timer) })
</script>
<template>
  <el-dialog :model-value="true" title="附件" width="min(680px, 94vw)" append-to-body @close="emit('close')" align-center>
    <p>已用 {{ formatBytes(used) }} / {{ formatBytes(quota) }}</p>
    <p v-if="error" role="alert">{{ error }} <button type="button" @click="load">重试加载</button></p>
    <p v-if="busy" role="status">正在处理，请稍候…</p>
    <p v-if="loading" role="status">正在加载附件…</p>
    <p v-else-if="!items.length && !error">暂无已保存的附件。</p>
    <ul class="files" :aria-busy="loading">
      <li v-for="item in items" :key="item.id">
        <div class="description"><strong>{{ item.fileName }}</strong><span>{{ formatBytes(item.size) }} · {{ labels[item.parseStatus] || item.parseStatus }}</span></div>
        <div class="actions">
          <a :href="workspacePath(`/api/attachments/${item.id}/download`)" download>下载</a>
          <button v-if="item.parseStatus === 'FAILED'" :disabled="busy" @click="retry(item)">重新解析</button>
          <button :disabled="busy" @click="remove(item)">删除</button>
        </div>
      </li>
    </ul>
    <div class="pagination"><button :disabled="loading || page === 0" @click="turn(-1)">上一页</button><span>第 {{ page + 1 }} 页 · {{ total }} 个附件</span><button :disabled="loading || (page + 1) * 20 >= total" @click="turn(1)">下一页</button></div>
  </el-dialog>
</template>
<style scoped>
.files { padding:0; list-style:none; max-height:55vh; overflow:auto }
.files li { display:flex; gap:12px; justify-content:space-between; padding:14px 0; border-bottom:1px solid var(--border); flex-wrap:wrap }
.description { display:flex; flex-direction:column; gap:6px; min-width:0; overflow-wrap:anywhere }
.description span { color:var(--text-muted) }
.actions,.pagination { display:flex; gap:12px; align-items:center; flex-wrap:wrap }
button,a { min-height:32px; color:var(--text); font:inherit }
button { background:var(--bg-card); border:1px solid var(--border); border-radius:6px; padding:4px 10px; cursor:pointer }
button:focus-visible,a:focus-visible { outline:2px solid var(--accent); outline-offset:3px }
button:disabled { cursor:default; opacity:.5 }
</style>

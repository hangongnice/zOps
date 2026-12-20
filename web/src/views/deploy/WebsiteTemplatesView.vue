<script setup lang="ts">
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { listWebsiteTemplates, getWebsiteTemplate, saveWebsiteTemplate, deleteWebsiteTemplate, type WebsiteTemplate, type TemplateForm } from '@/api/websiteTemplates'
import { safeWebsitePreview, templateVariables, renderWebsiteTemplate } from '@/utils/websiteTemplate'
import ResourceHeading from '@/components/panel/ResourceHeading.vue'
import PanelCard from '@/components/panel/PanelCard.vue'
import EmptyState from '@/components/EmptyState.vue'
import PanelState from '@/components/panel/PanelState.vue'

const items = ref<WebsiteTemplate[]>([]), loading = ref(false), busy = ref(false), error = ref(''), keyword = ref('')
const page = ref(1), size = 20
const filtered = computed(() => items.value.filter(t => `${t.name} ${t.remark}`.toLowerCase().includes(keyword.value.trim().toLowerCase())))
const rows = computed(() => filtered.value.slice((page.value - 1) * size, page.value * size))
const editor = ref(false), preview = ref(false), editingId = ref<number | null>(null)
const starter = '<!doctype html>\n<html lang="zh-CN">\n<head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>{{title}}</title>\n<style>body{font-family:system-ui,sans-serif;max-width:800px;margin:64px auto;padding:24px;line-height:1.7;color:#172033}h1{font-size:36px}</style></head>\n<body><h1>{{title}}</h1><p>{{description}}</p></body>\n</html>'
const form = ref<TemplateForm>({ name: '', remark: '', html: starter })
const source = ref(''), values = ref<Record<string, string>>({}), outputName = ref('index')
const variables = computed(() => templateVariables(source.value))
const generated = computed(() => renderWebsiteTemplate(source.value, values.value))
const previewHtml = computed(() => preview.value ? safeWebsitePreview(generated.value) : '')
let generation = 0, alive = true
onBeforeUnmount(() => { alive = false; generation++ })
onMounted(load)
async function load() {
  const token = ++generation
  loading.value = true; error.value = ''
  try { const list = await listWebsiteTemplates(); if (token === generation) { items.value = list; page.value = Math.min(page.value, Math.max(1, Math.ceil(filtered.value.length / size))) } }
  catch (e) { if (token === generation) error.value = toErrorText(e, '读取模板失败') }
  finally { if (token === generation) loading.value = false }
}
function create() { editingId.value = null; form.value = { name: '', remark: '', html: starter }; editor.value = true }
async function open(row: WebsiteTemplate, mode: 'edit' | 'generate') {
  if (busy.value) return
  busy.value = true
  try {
    const item = await getWebsiteTemplate(row.id)
    if (!alive) return
    if (mode === 'edit') { editingId.value = item.id; form.value = { name: item.name, remark: item.remark, html: item.html || '' }; editor.value = true }
    else { source.value = item.html || ''; values.value = Object.fromEntries(templateVariables(source.value).map(key => [key, key === 'title' ? item.name : ''])); outputName.value = 'index'; preview.value = true }
  } catch (e) { if (alive) ElMessage.error(toErrorText(e, '读取模板失败')) }
  finally { if (alive) busy.value = false }
}
async function save() {
  if (busy.value) return
  if (!form.value.name.trim() || !form.value.html.trim()) { ElMessage.error('请填写名称和 HTML'); return }
  if (new TextEncoder().encode(form.value.html).length > 262144) { ElMessage.error('HTML 大小不能超过 256 KB'); return }
  busy.value = true
  try { await saveWebsiteTemplate(editingId.value, { ...form.value }); if (alive) { editor.value = false; ElMessage.success('模板已保存'); await load() } }
  catch (e) { if (alive) ElMessage.error(toErrorText(e, '保存模板失败')) }
  finally { if (alive) busy.value = false }
}
async function remove(row: WebsiteTemplate) {
  try { await ElMessageBox.confirm(`删除模板「${row.name}」？已经导出的网页不受影响。`, '删除模板', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }) } catch { return }
  if (!alive || busy.value) return
  busy.value = true
  try { await deleteWebsiteTemplate(row.id); if (alive) { ElMessage.success('模板已删除'); await load() } }
  catch (e) { if (alive) ElMessage.error(toErrorText(e, '删除模板失败')) }
  finally { if (alive) busy.value = false }
}
async function importHtml(event: Event) {
  const input = event.target as HTMLInputElement, file = input.files?.[0]
  if (!file) return
  if (file.size > 262144) { ElMessage.error('HTML 大小不能超过 256 KB'); input.value = ''; return }
  try { const html = await file.text(); if (alive && editor.value) form.value.html = html }
  catch { ElMessage.error('读取 HTML 文件失败') }
  input.value = ''
}
function download() {
  const url = URL.createObjectURL(new Blob([generated.value], { type: 'text/html;charset=utf-8' }))
  const link = document.createElement('a'); link.href = url
  link.download = (outputName.value.replace(/[^a-zA-Z0-9_-]/g, '').slice(0, 64) || 'index') + '.html'
  link.click(); window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}
</script>

<template>
  <div class="sk-page"><div class="sk-body template-body">
    <ResourceHeading title="网站模板"><template #meta>我的单文件 HTML 模板</template><template #actions><button class="sk-btn" :disabled="loading || busy" @click="load">刷新</button></template></ResourceHeading>
    <PanelState v-if="loading" kind="loading" title="正在加载模板…" />
    <PanelState v-else-if="error" kind="error" title="模板加载失败" :message="error" @retry="load" />
    <PanelCard v-else toolbar flush>
      <template #leading><button class="sk-btn sk-btn-primary" :disabled="busy" @click="create">创建模板</button></template>
      <template #actions><el-input v-model="keyword" placeholder="搜索名称 / 备注" aria-label="搜索模板" clearable @input="page = 1" /></template>
      <EmptyState v-if="!filtered.length" icon="file-code"
        :title="items.length ? '未找到匹配的模板' : '暂无网站模板'"
        :sub="items.length ? '可按模板名称或备注重新搜索。' : '点击「创建模板」后可以编写或导入 HTML 文件。'">
        <button v-if="items.length" class="sk-btn" @click="keyword = ''; page = 1">清除搜索</button>
      </EmptyState>
      <el-table v-else :data="rows">
        <el-table-column prop="name" label="名称" min-width="170" show-overflow-tooltip />
        <el-table-column label="类型" width="120"><template #default>单文件 HTML</template></el-table-column>
        <el-table-column prop="remark" label="备注" min-width="220" show-overflow-tooltip />
        <el-table-column label="更新时间" min-width="180"><template #default="{ row }">{{ new Date(row.updatedAt).toLocaleString() }}</template></el-table-column>
        <el-table-column label="操作" width="240"><template #default="{ row }"><div class="template-actions"><button class="link-btn" :disabled="busy" @click="open(row, 'generate')">生成网页</button><button class="link-btn" :disabled="busy" @click="open(row, 'edit')">编辑</button><button class="link-btn" :disabled="busy" @click="remove(row)">删除</button></div></template></el-table-column>
      </el-table>
      <div v-if="filtered.length > size" class="template-pagination"><el-pagination v-model:current-page="page" :page-size="size" :total="filtered.length" layout="total, prev, pager, next" /></div>
    </PanelCard>
    <el-dialog v-model="editor" :title="editingId ? '编辑模板' : '创建模板'" width="min(880px, 94vw)" :close-on-click-modal="false" :close-on-press-escape="!busy" :show-close="!busy" align-center append-to-body>
      <el-form label-position="top" :disabled="busy">
        <el-form-item label="名称" required><el-input v-model="form.name" maxlength="120" /></el-form-item>
        <el-form-item label="备注"><el-input v-model="form.remark" maxlength="500" /></el-form-item>
        <el-form-item label="导入 HTML 文件"><input type="file" accept=".html,.htm,text/html" aria-label="导入 HTML 文件" :disabled="busy" @change="importHtml" /></el-form-item>
        <el-form-item label="HTML 内容" required><el-input v-model="form.html" type="textarea" :rows="16" spellcheck="false" /></el-form-item>
        <p>用 <code v-pre>{{title}}</code> 这类占位符插入文本变量（字母开头，可含数字或下划线）。仅用于正文或普通文本属性，不用于脚本、样式和链接地址。</p>
      </el-form>
      <template #footer><el-button :disabled="busy" @click="editor = false">取消</el-button><el-button type="primary" :loading="busy" @click="save">保存模板</el-button></template>
    </el-dialog>
    <el-dialog v-model="preview" title="生成网页" width="min(1100px, 96vw)" align-center append-to-body destroy-on-close>
      <el-form label-position="top" class="template-variables"><el-form-item v-for="key in variables" :key="key" :label="key"><el-input v-model="values[key]" /></el-form-item><el-form-item label="导出文件名"><el-input v-model="outputName"><template #append>.html</template></el-input></el-form-item></el-form>
      <p>预览禁用脚本和外部资源；导出保留模板原文。下载后可通过文件管理上传至网站根目录，或打包为静态 ZIP 后进入项目发布。</p>
      <iframe v-if="preview" class="template-preview" title="模板网页预览" sandbox="" referrerpolicy="no-referrer" :srcdoc="previewHtml" />
      <template #footer><el-button @click="preview = false">关闭</el-button><el-button type="primary" @click="download">导出 HTML</el-button></template>
    </el-dialog>
  </div></div>
</template>

<style scoped>
.template-body { display: flex; flex-direction: column; gap: 16px; }
.template-actions { display: flex; gap: 14px; flex-wrap: wrap; }
.template-pagination { display: flex; justify-content: flex-end; padding: 16px; overflow: auto; }
.template-preview { width: 100%; height: 52vh; border: 1px solid var(--card-border); background: white; }
.template-variables { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(240px, 100%), 1fr)); gap: 0 16px; }
</style>

<script setup lang="ts">
import { toErrorText } from '@/api/http'
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import {
  createWorkspace,
  deleteWorkspace,
  listWorkspaces,
  renameWorkspace,
  type Workspace,
} from '@/api/workspace'

/**
 * 工作区切换器：主页面顶部，随时切换 / 新建 / 重命名 / 删除。
 *
 * <p>工作区只是会话分组，不影响主机与权限范围。
 */
const props = defineProps<{ modelValue: number | null }>()
const emit = defineEmits<{ (e: 'update:modelValue', v: number | null): void }>()

const open = ref(false)
const list = ref<Workspace[]>([])
const loading = ref(false)
const loadError = ref('')

const currentName = computed(() => {
  if (props.modelValue == null) return '未分组'
  return list.value.find((w) => w.id === props.modelValue)?.name || '未分组'
})

async function load() {
  loading.value = true
  loadError.value = ''
  try {
    const r = await listWorkspaces()
    if (r.code !== 0) {
      loadError.value = r.message || '加载工作区失败'
      return
    }
    list.value = r.data || []
  } catch (e) {
    loadError.value = toErrorText(e, '加载工作区失败')
  } finally {
    loading.value = false
  }
}

function pick(w: Workspace | null) {
  emit('update:modelValue', w ? w.id : null)
  open.value = false
}

async function createNew() {
  try {
    const r = await ElMessageBox.prompt('请输入工作区名称，例如「生产环境」「测试机群」', '新建工作区', {
      confirmButtonText: '创建',
      cancelButtonText: '取消',
      inputPlaceholder: '最多 32 个字',
      inputValidator: (v: string) => {
        const s = (v || '').trim()
        if (!s) return '名称不能为空'
        if (s.length > 32) return '最多 32 个字'
        return true
      },
    })
    const name = String(r.value || '').trim()
    const resp = await createWorkspace(name)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    await load()
    emit('update:modelValue', resp.data.id)
    open.value = false
    ElMessage.success('已切换至「' + name + '」')
  } catch {
    // 取消
  }
}

async function rename(w: Workspace) {
  try {
    const r = await ElMessageBox.prompt('请输入新名称', '重命名工作区', {
      confirmButtonText: '保存',
      cancelButtonText: '取消',
      inputValue: w.name,
    })
    const name = String(r.value || '').trim()
    if (!name || name === w.name) return
    const resp = await renameWorkspace(w.id, name)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    await load()
  } catch {
    // 取消
  }
}

async function remove(w: Workspace) {
  try {
    await ElMessageBox.confirm(
      `删除「${w.name}」仅取消分组，分组内的会话将移至「未分组」，不会被删除。`,
      '删除工作区',
      { confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning' },
    )
    const resp = await deleteWorkspace(w.id)
    if (resp.code !== 0) {
      ElMessage.error(resp.message)
      return
    }
    if (props.modelValue === w.id) emit('update:modelValue', null)
    await load()
  } catch {
    // 取消
  }
}

onMounted(load)
</script>

<template>
  <div class="ws-picker">
    <button class="ws-trigger" :class="{ open }" :aria-expanded="open" aria-haspopup="menu" title="会话分组" @click="open = !open" @keydown.esc="open = false">
      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" aria-hidden="true"><path d="M3 7V5h6l2 2h10v12H3z"/></svg>
      <span class="ws-name">{{ currentName }}</span>
      <span class="ws-caret" aria-hidden="true">⌄</span>
    </button>

    <div v-if="open" class="ws-menu" role="menu">
      <button class="ws-item" :class="{ on: modelValue == null }" @click="pick(null)">
        未分组
      </button>
      <div
        v-for="w in list"
        :key="w.id"
        class="ws-row"
        :class="{ on: modelValue === w.id }"
      >
        <button class="ws-item ws-item-main" @click="pick(w)">{{ w.name }}</button>
        <button class="ws-mini" title="重命名" aria-label="重命名工作区" @click.stop="rename(w)">✎</button>
        <button class="ws-mini ws-danger" title="删除" aria-label="删除工作区" @click.stop="remove(w)">✕</button>
      </div>
      <div class="ws-sep" />
      <button class="ws-item ws-new" @click="createNew">＋ 新建工作区</button>
      <p v-if="loading" class="ws-hint">加载中…</p>
      <p v-else-if="loadError" class="ws-hint ws-error" role="alert">
        {{ loadError }}
        <button class="ws-retry" type="button" @click="load">重试</button>
      </p>
    </div>
  </div>

  <div v-if="open" class="ws-mask" @click="open = false" />
</template>

<style scoped>
.ws-picker {
  position: relative;
  flex: none;
}

.ws-trigger {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 30px;
  padding: 0 12px;
  border: 1px solid var(--border);
  border-radius: var(--r-pill);
  background: var(--bg-input);
  color: var(--text-muted);
  font: inherit;
  font-size: var(--fs-xs);
  cursor: pointer;
}

.ws-trigger:hover,
.ws-trigger.open {
  background: var(--bg-hover);
  color: var(--text);
}

.ws-name {
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ws-caret {
  color: var(--text-faint);
}

.ws-error {
  color: var(--danger);
  white-space: normal;
}

.ws-retry {
  padding: 0 2px;
  border: 0;
  background: none;
  color: var(--accent);
  font: inherit;
  cursor: pointer;
}

.ws-mask {
  position: fixed;
  inset: 0;
  z-index: 900;
}

.ws-menu {
  position: absolute;
  top: 36px;
  left: 0;
  z-index: 901;
  width: 220px;
  padding: 6px;
  border: 1px solid var(--border);
  border-radius: var(--r-md);
  background: var(--bg-card);
  box-shadow: var(--shadow-lift);
}

.ws-item {
  display: block;
  width: 100%;
  padding: 8px 10px;
  border: none;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text);
  font: inherit;
  font-size: var(--fs-sm);
  text-align: left;
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ws-item:hover {
  background: var(--bg-hover);
}

.ws-item.on {
  color: var(--accent);
  background: var(--accent-soft);
}

.ws-row {
  display: flex;
  align-items: center;
  gap: 2px;
}

.ws-item-main {
  flex: 1;
  min-width: 0;
}

.ws-row.on .ws-item-main {
  color: var(--accent);
  background: var(--accent-soft);
}

.ws-mini {
  flex: none;
  width: 24px;
  height: 26px;
  border: none;
  border-radius: var(--r-sm);
  background: transparent;
  color: var(--text-faint);
  font-size: var(--fs-2xs);
  cursor: pointer;
  opacity: 0;
  transition: opacity var(--dur-fast) var(--ease-out);
}

.ws-row:hover .ws-mini {
  opacity: 1;
}

.ws-mini:hover {
  background: var(--bg-hover);
  color: var(--text);
}

.ws-mini.ws-danger:hover {
  color: var(--danger);
}

.ws-sep {
  height: 1px;
  margin: 6px 4px;
  background: var(--border);
}

.ws-new {
  color: var(--accent);
}

.ws-hint {
  margin: 4px 10px;
  color: var(--text-faint);
  font-size: var(--fs-xs);
}
</style>

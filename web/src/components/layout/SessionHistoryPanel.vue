<script setup lang="ts">
import { ref, watch, type CSSProperties } from 'vue'
import type { useSessionSidebar } from '@/composables/useSessionSidebar'

defineProps<{
  open: boolean
  sidebar: ReturnType<typeof useSessionSidebar>
  currentPage: string
  activeSessionId: number | null
  panelStyle: CSSProperties
}>()

const emit = defineEmits<{ 'panel-el': [el: HTMLElement | null] }>()

const panelEl = ref<HTMLElement | null>(null)
watch(panelEl, (el) => emit('panel-el', el), { flush: 'post' })
defineExpose({ panelEl })
</script>

<template>
  <div
    v-if="open"
    id="session-history-panel"
    ref="panelEl"
    class="group history-panel"
    :style="panelStyle"
    role="dialog"
    aria-label="历史会话"
  >
    <div class="group-head">
      <template v-if="sidebar.selectMode">
        <span class="sel-count">已选 {{ sidebar.selectedCount }} 项</span>
        <button class="sel-all" @click="sidebar.toggleSelectAll">
          {{ sidebar.allSelected ? '取消全选' : '全选' }}
        </button>
      </template>
      <template v-else>
        <span>历史会话 <span class="group-count">{{ sidebar.sessions.length }}</span></span>
        <button v-if="sidebar.sessions.length" type="button" class="sel-all history-batch"
          @click="sidebar.startBatch()">批量删除</button>
      </template>
    </div>
    <p v-if="!sidebar.sessions.length" class="history-empty">暂无历史会话</p>
    <div class="group-list">
      <div v-for="s in sidebar.visibleSessions" :key="s.id" class="history-session"
        @contextmenu="sidebar.openMenu($event, s)">
      <button type="button"
        class="row session-row"
        :class="{
          on: !sidebar.selectMode && currentPage === 'diagnose' && activeSessionId === s.id,
          picked: sidebar.selectMode && sidebar.selectedIds.has(s.id),
        }"
        :title="s.title"
        :role="sidebar.selectMode ? 'checkbox' : undefined"
        :aria-checked="sidebar.selectMode ? sidebar.selectedIds.has(s.id) : undefined"
        @click="sidebar.selectMode ? sidebar.toggleSelect(s.id) : sidebar.selectSession(s)"
      >
        <span v-if="sidebar.selectMode" class="pick" :class="{ on: sidebar.selectedIds.has(s.id) }" aria-hidden>
          <svg viewBox="0 0 12 12" width="10" height="10">
            <path
              d="M2.5 6.2l2.4 2.4 4.6-5"
              fill="none"
              stroke="currentColor"
              stroke-width="1.8"
              stroke-linecap="round"
              stroke-linejoin="round"
            />
          </svg>
        </span>
        <span v-if="s.running" class="run-dot" title="运行中" aria-label="运行中"></span>
        <span class="row-name">{{ s.title }}</span>
        <span class="row-time">{{ sidebar.relTime(s.updatedAt) }}</span>
      </button>
      <button v-if="!sidebar.selectMode" type="button" class="history-actions"
        :aria-label="`会话 ${s.title} 的操作`" aria-haspopup="menu"
        :aria-expanded="sidebar.menu?.session.id === s.id"
        @click="sidebar.openMenu($event, s, true)">⋯</button>
      </div>
      <button type="button"
        v-if="!sidebar.selectMode && sidebar.sessions.length > 8 && !sidebar.showAllSessions"
        class="row more"
        @click="sidebar.showAllSessions = true"
      >
        展开其余 {{ sidebar.sessions.length - 8 }} 个
      </button>
    </div>

    <div v-if="sidebar.selectMode" class="sel-bar">
      <button class="sel-del" :disabled="!sidebar.selectedCount" @click="sidebar.doBatchDelete">
        删除 {{ sidebar.selectedCount }} 项
      </button>
      <button class="sel-cancel" @click="sidebar.exitBatch">取消</button>
    </div>
  </div>
</template>

<style scoped>
.history-batch { min-height: 24px; }
.history-session { display: flex; align-items: center; }
.history-session .session-row { flex: 1; min-width: 0; }
.history-actions { flex: none; min-width: 32px; min-height: 32px; border: 0; border-radius: 6px; background: transparent; color: var(--text-muted); cursor: pointer; }
.history-actions:hover { background: var(--bg-hover); }
.history-actions:focus-visible { outline: 2px solid var(--accent); outline-offset: -2px; }
</style>
